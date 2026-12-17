// A guest in a plain browser joins a room through a relay's page (https://<relay>/r/<room>#...): no daemon of its own. The host
// is a daemon; the relay serves the page from the jar's folder of built files (ui/dist-guest). Checks that the page loads, the
// guest gets in and is listed, chat and reactions go both ways, a second guest and the host see each other, leaving works, and
// the room's key never goes to the relay (the page's requests are looked at).
// Needs PEERNEXUS_JAR (a jar built after `npm run build:guest`) and a built dist-guest/.
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19600);
const PASSWORD = 'guest e2e pw';
const work = mkdtempSync(join(tmpdir(), 'peernexus-guest-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const waitUntil = async (test, ms = 15000) => { const end = Date.now() + ms; while (Date.now() < end) { if (await test()) return true; await sleep(250); } return false; };

const relayArgs = ['-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)];
const relayEnv = { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64' };
if (process.env.GUEST_DIR) relayEnv.PEERNEXUS_RELAY_GUEST_DIRECTORY = process.env.GUEST_DIR;
procs.push(spawn('java', relayArgs, { stdio: 'inherit', env: relayEnv }));

const port = BASE, dir = join(work, 'Ada');
mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'));
const config = join(dir, 'config.json');
writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`http://127.0.0.1:${BASE + 92}`] }));
procs.push(spawn('java', ['-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], { stdio: 'ignore' }));
const host = { port, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };

async function api(method, path, body) {
  const res = await fetch(`http://127.0.0.1:${host.port}${path}`, { method, headers: { Authorization: host.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
const up = async (url) => { for (let i = 0; i < 120; i++) { try { if ((await fetch(url)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; };

let browser;
try {
  check(await up(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  check(await up(`http://127.0.0.1:${host.port}/health`), 'the host\'s daemon is up');
  let room;
  for (let i = 0; i < 20; i++) { try { room = await api('POST', '/api/rooms', { name: 'Guest night', displayName: 'Ada' }); break; } catch { await sleep(1000); } }
  check(!!room?.id, 'the host made a room');
  // the https link names the relay as the daemon knows it (ws://...); the page's own address is what the browser has to use
  const params = (room.httpsLink.split('#')[1] ?? '');
  const guestLink = `http://127.0.0.1:${BASE + 92}/r/${room.id}#${params}`;
  console.log(`  link: ${guestLink.replace(/k=[^&]+/, 'k=…')}`);

  const page404 = await fetch(`http://127.0.0.1:${BASE + 92}/guest/nope.js`);
  check(page404.status >= 400, 'a file that is not the page\'s is refused');
  const pageRes = await fetch(guestLink.split('#')[0]);
  check(pageRes.status === 200 && (pageRes.headers.get('content-type') ?? '').startsWith('text/html'), 'the relay serves the page at /r/<room>');
  check((pageRes.headers.get('content-security-policy') ?? '').includes("script-src 'self'"), 'the page comes with a content security policy');

  const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'];
  browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args }).catch(() => chromium.launch({ channel: 'chrome', headless: true, args }));
  const seen = [];
  async function guest(name) {
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1100, height: 800 } });
    const page = await ctx.newPage();
    page.on('console', (m) => { if (['error', 'warning'].includes(m.type())) console.log(`  [${name}] console ${m.type()}: ${m.text()}`); });
    page.on('pageerror', (e) => console.log(`  [${name}] page error: ${e.message}`));
    page.on('request', (r) => seen.push(r.url()));
    await page.goto(guestLink);
    await page.getByTestId('guest-name').fill(name);
    await page.getByTestId('guest-join').click();
    return page;
  }

  const bea = await guest('Bea');
  check(await bea.getByTestId('room-title').waitFor({ timeout: 30000 }).then(() => true).catch(async () => { console.log('  status:', await bea.getByTestId('guest-status').innerText().catch(() => '?')); return false; }), 'the guest joined the room');
  check(await waitUntil(async () => (await bea.getByTestId('member').count()) === 2), 'the guest sees two people in the room');
  check((await bea.getByTestId('room-title').innerText()) === 'Guest night', 'the guest sees the room\'s name');
  check(await waitUntil(async () => (await api('GET', '/api/rooms'))[0].members.some((m) => m.name === 'Bea' && m.present)), 'the host sees the guest');

  // the host's own page: the guest's words arrive there, and the host's words go from there
  const hctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  const hostPage = await hctx.newPage();
  hostPage.on('pageerror', (e) => console.log(`  [host] page error: ${e.message}`));
  await hostPage.addInitScript((pw) => { localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); }, PASSWORD);
  await hostPage.goto(`http://127.0.0.1:${host.port}/?ws=${host.port + 1}#/party`);
  await hostPage.getByLabel('Engine password').fill(PASSWORD).then(() => hostPage.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
  await hostPage.getByRole('textbox', { name: 'Message' }).waitFor({ timeout: 30000 });

  // chat both ways
  await bea.getByTestId('chat-input').fill('hello from the browser');
  await bea.getByTestId('chat-send').click();
  check(await hostPage.getByText('hello from the browser').first().waitFor({ timeout: 15000 }).then(() => true, () => false), 'the host receives the guest\'s chat message');
  await hostPage.getByRole('textbox', { name: 'Message' }).fill('hello from the host');
  await hostPage.getByRole('textbox', { name: 'Message' }).press('Enter');
  check(await waitUntil(async () => (await bea.getByTestId('chat-log').innerText()).includes('Ada: hello from the host')), 'the guest receives the host\'s chat message');

  // a second guest sees the first; chat reaches them through the host
  const cy = await guest('Cy');
  check(await waitUntil(async () => (await cy.getByTestId('member').count()) === 3, 30000), 'a second guest joins and sees three people');
  check(await waitUntil(async () => (await bea.getByTestId('member').count()) === 3), 'the first guest sees the second arrive');
  await cy.getByTestId('chat-input').fill('and from Cy');
  await cy.getByTestId('chat-send').click();
  check(await waitUntil(async () => (await bea.getByTestId('chat-log').innerText()).includes('Cy: and from Cy')), 'a guest\'s chat reaches the other guest');

  // reactions reach the host
  await bea.getByTestId('react').first().click();
  check(await hostPage.getByText('👍').first().waitFor({ timeout: 15000 }).then(() => true, () => false), 'the host receives the guest\'s reaction');

  // the key stays in the browser
  const key = (params.match(/k=([^&]+)/) ?? [])[1];
  check(!!key && !seen.some((u) => u.includes(key)), 'no request of the page carries the room key');

  await cy.getByTestId('guest-leave').click();
  check(await waitUntil(async () => (await bea.getByTestId('member').count()) === 2 || (await bea.locator('[data-testid=member].away').count()) === 1), 'when a guest leaves, the others see it');
  check((await cy.getByTestId('guest-message').innerText()).includes('You left'), 'the leaving guest is told');
} catch (e) { failed++; console.log('FAIL', e.stack ?? e.message); }
finally {
  await browser?.close().catch(() => {});
  for (const p of procs) p.kill();
  console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
  process.exit(failed ? 1 : 0);
}

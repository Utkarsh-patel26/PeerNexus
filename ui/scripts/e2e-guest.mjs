// A guest in a plain browser joins a room through a relay's page (https://<relay>/r/<room>#...): no daemon of its own. The host
// is a daemon; the relay serves the page from the jar's folder of built files (ui/dist-guest). Checks that the page loads, the
// guest gets in and is listed, chat and reactions go both ways, a second guest and the host see each other, leaving works, and
// the room's key never goes to the relay (the page's requests are looked at).
// Needs PEERNEXUS_JAR (a jar built after `npm run build:guest`) and a built dist-guest/.
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { launchBrowser, mediaPermissions, browserName } from './browsers.mjs';
import { root, themes } from './lib.mjs';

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
procs.push(spawn('java', relayArgs, { stdio: 'ignore', env: relayEnv, windowsHide: true }));

const port = BASE, dir = join(work, 'Ada');
mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'));
const config = join(dir, 'config.json');
writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`http://127.0.0.1:${BASE + 92}`] }));
const uiArgs = process.env.PEERNEXUS_TEST_PACKAGED_UI ? [] : ['--ui-dir', join(root, 'dist')];
procs.push(spawn('java', ['-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, ...uiArgs], { stdio: 'ignore', cwd: work, windowsHide: true }));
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

  const page404 = await fetch(`http://127.0.0.1:${BASE + 92}/guest/nope.js`);
  check(page404.status >= 400, 'a file that is not the page\'s is refused');
  const pageRes = await fetch(guestLink.split('#')[0]);
  check(pageRes.status === 200 && (pageRes.headers.get('content-type') ?? '').startsWith('text/html'), 'the relay serves the page at /r/<room>');
  check((pageRes.headers.get('content-security-policy') ?? '').includes("script-src 'self'"), 'the page comes with a content security policy');

  browser = await launchBrowser();
  console.log(`browser: ${browserName}`);
  const seen = [];
  const missing = [];
  function watchAssets(page) {
    page.on('response', r => { if (r.status() === 404) missing.push(new URL(r.url()).pathname); });
    page.on('console', m => { if (m.type() === 'error' && /\b404\b/.test(m.text())) missing.push(m.location().url ? new URL(m.location().url).pathname : m.text()); });
  }
  async function verifyIcon(page, path) {
    const ok = await page.evaluate(async expected => {
      const icon = document.querySelector('link[rel="icon"]');
      if (!icon || icon.href !== location.origin + expected) return false;
      const response = await fetch(icon.href);
      const image = new Image();
      image.src = icon.href;
      await image.decode();
      return response.ok && response.headers.get('content-type')?.split(';')[0] === 'image/svg+xml'
        && image.naturalWidth === 32 && image.naturalHeight === 32;
    }, path);
    check(ok, 'browser resolves and decodes ' + path + ' with the SVG content type');
  }
  async function guest(name) {
    const ctx = await browser.newContext({ permissions: mediaPermissions(), viewport: { width: 1100, height: 800 } });
    const page = await ctx.newPage();
    watchAssets(page);
    page.on('console', (m) => { if (['error', 'warning'].includes(m.type())) console.log(`  [${name}] console ${m.type()}: ${m.text()}`); });
    page.on('pageerror', (e) => console.log(`  [${name}] page error: ${e.message}`));
    page.on('request', (r) => seen.push(r.url()));
    await page.goto(guestLink);
    await verifyIcon(page, '/guest/favicon.svg');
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
  watchAssets(hostPage);
  hostPage.on('pageerror', (e) => console.log(`  [host] page error: ${e.message}`));
  await hostPage.addInitScript((pw) => { localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); }, PASSWORD);
  await hostPage.goto(`http://127.0.0.1:${host.port}/?ws=${host.port + 1}#/party`);
  await verifyIcon(hostPage, '/favicon.svg');
  await hostPage.getByLabel('Engine password').fill(PASSWORD, { timeout: 2000 }).then(() => hostPage.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
  await hostPage.getByRole('textbox', { name: 'Message' }).waitFor({ timeout: 30000 });

  // chat both ways
  const guestInput = bea.getByTestId('chat-input');
  const tooLong = '界'.repeat(340);
  await guestInput.fill(tooLong);
  await guestInput.press('Enter');
  check((await guestInput.inputValue()) === tooLong && (await bea.getByTestId('chat-send').innerText()) === 'Retry',
    'guest keeps a draft above the byte limit and can edit it');
  await bea.getByTestId('chat-input').fill('hello from the browser');
  await bea.getByTestId('chat-send').click();
  check(await hostPage.getByText('hello from the browser').first().waitFor({ timeout: 15000 }).then(() => true, () => false), 'the host receives the guest\'s chat message');
  await hostPage.getByRole('textbox', { name: 'Message' }).fill('hello from the host');
  await hostPage.getByRole('textbox', { name: 'Message' }).press('Enter');
  check(await waitUntil(async () => (await bea.getByTestId('chat-log').innerText()).includes('Ada: hello from the host')), 'the guest receives the host\'s chat message');

  // the guest can have the message before the host's own request is answered: that one must not be taken for the next
  await hostPage.getByText('Sending…', { exact: true }).waitFor({ state: 'hidden', timeout: 5000 });
  const input = hostPage.getByRole('textbox', { name: 'Message', exact: true });
  const send = hostPage.getByRole('button', { name: 'Send', exact: true });
  const retry = hostPage.locator('.chat-failure button').first();
  const requests = [];
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  await hostPage.route('**/api/rooms/*/say', async route => {
    requests.push(route.request().postDataJSON());
    if (requests.length === 1) {
      await gate;
      await route.fetch(); // The daemon committed the send, but the caller lost its response.
      return route.abort('connectionreset');
    }
    if (requests.length === 3) return route.abort('internetdisconnected');
    return route.continue();
  });
  await input.fill('lost reply');
  await input.press('Enter');
  await hostPage.getByText('Sending…', { exact: true }).waitFor({ timeout: 5000 });
  await input.fill('newer draft');
  await input.press('Enter');
  check(await send.isDisabled() && requests.length === 1, 'pending message blocks duplicate submission');
  release();
  await retry.waitFor({ timeout: 10000 });
  check(await input.inputValue() === 'newer draft', 'a lost reply does not replace newer typing');
  for (const theme of themes) {
    await hostPage.setViewportSize({ width: 1280, height: 900 });
    await hostPage.getByLabel('Theme', { exact: true }).selectOption(theme);
    await hostPage.setViewportSize({ width: 390, height: 800 });
    await hostPage.waitForFunction(id => document.documentElement.dataset.theme === id
      && document.documentElement.dataset.entrance === 'off', theme);
    const box = await retry.boundingBox();
    check(box && box.x >= 0 && box.x + box.width <= 391, 'retry fits at 390px in ' + theme);
  }
  await hostPage.setViewportSize({ width: 1280, height: 900 });
  await retry.click();
  await retry.waitFor({ state: 'hidden', timeout: 5000 });
  check(await waitUntil(async () => requests.length === 2 && !(await send.isDisabled()))
    && !!requests[0].messageId && requests[0].messageId === requests[1].messageId
    && await input.inputValue() === 'newer draft', 'retry keeps the original ID and the next draft');
  if (await retry.isVisible()) console.log('     the page says: ' + await hostPage.locator('.chat-failure').innerText(), requests.length, 'requests');
  await send.click();
  await retry.waitFor({ timeout: 5000 });
  check(await input.inputValue() === 'newer draft', 'disconnect restores untouched input');
  await retry.press('Enter');
  check(await waitUntil(async () => (await bea.getByTestId('chat-log').innerText()).includes('Ada: newer draft')),
    'keyboard retry delivers the restored message');
  check((await bea.getByTestId('chat-log').innerText()).split('Ada: lost reply').length === 2
    && requests.length === 4 && requests[2].messageId === requests[3].messageId, 'lost reply retry broadcasts once');
  await hostPage.unroute('**/api/rooms/*/say');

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
  await input.fill('old room draft');
  await guestInput.fill('guest draft');
  // the room ends exactly between the page asking for it and asking for its videos: the engine rightly says 404
  let ended = () => {}; const end = new Promise((r) => { ended = r; });
  let caught = () => {}; const held = new Promise((r) => { caught = r; });
  await hostPage.route(`**/api/rooms/${room.id}/videos`, async (route) => { caught(); await end; await route.continue(); });
  await Promise.race([held, sleep(10000)]);
  const late = hostPage.waitForResponse((r) => r.status() === 404 && r.url().endsWith(`/api/rooms/${room.id}/videos`), { timeout: 30000 }).then(() => true, () => false);
  await api('DELETE', '/api/rooms/' + room.id);
  ended();
  await api('POST', '/api/rooms', { name: 'Second room', displayName: 'Ada' });
  await hostPage.getByText(/Second room/i).first().waitFor({ timeout: 15000 });
  check(await input.inputValue() === '' && !await retry.isVisible(), 'a new room never inherits the previous draft');
  check(await waitUntil(async () => await bea.getByLabel('Unsent message').count() === 1)
    && await guestInput.inputValue() === 'guest draft', 'guest can copy unsent text after a host disconnect');
  const asked = await late;
  const unexpected = missing.filter((path) => !path.startsWith(`/api/rooms/${room.id}/`)); // of the room that has ended
  check(asked, 'the page asked about the room just as it ended, and went on to the new one');
  check(unexpected.length === 0, `host and guest pages reported no other browser 404s${unexpected.length ? ': ' + unexpected.join(', ') : ''}`);
} catch (e) { failed++; console.log('FAIL', e.stack ?? e.message); }
finally {
  await browser?.close().catch(() => {});
  for (const p of procs) p.kill();
  console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
  process.exit(failed ? 1 : 0);
}

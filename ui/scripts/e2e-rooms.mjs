// Who hosts a room, in real pages: two engines (Ada, Ben) and a browser guest (Cleo) in one room through a relay. Checks the
// room code (made, used to join, ended), the lock, the list of videos to share, a handover that is declined, taken back and
// accepted (the guest page follows the new host, the first host stays), and the host's engine vanishing. A third engine whose
// relay does not answer checks that hosting fails with a reason and that the network-only way is offered, never taken silently.
// A fourth joins
// last and has to host when only a browser guest has been there longer. Needs PEERNEXUS_JAR (a jar built after `npm run build:guest`) and a built dist/.
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { launchBrowser, browserName } from './browsers.mjs';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19700);
const PASSWORD = 'rooms e2e pw';
const work = mkdtempSync(join(tmpdir(), 'peernexus-rooms-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const waitUntil = async (test, ms = 20000) => { const end = Date.now() + ms; while (Date.now() < end) { try { if (await test()) return true; } catch { /* not yet */ } await sleep(250); } return false; };
const visible = (locator, ms = 20000) => locator.waitFor({ timeout: ms }).then(() => true, () => false);

procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
  stdio: 'ignore', windowsHide: true, env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64' }
}));

const engines = ['Ada', 'Ben', 'Dana', 'Eli'].map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl', 'Films'), { recursive: true });
  writeFileSync(join(dir, 'dl', 'Films', 'Big Night.mp4'), 'not a real video');
  writeFileSync(join(dir, 'dl', 'notes.txt'), 'not a video');
  const config = join(dir, 'config.json');
  // nothing listens on Dana's relay port
  writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, relays: [`http://127.0.0.1:${name === 'Dana' ? BASE + 99 : BASE + 92}`] }));
  const proc = spawn('java', ['-Xmx300m', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], {
    stdio: 'ignore', cwd: work, windowsHide: true, env: { ...process.env, PEERNEXUS_DATA_DIR: join(dir, 'data'), PEERNEXUS_SKIP_PROTOCOL_REGISTRATION: '1' }
  });
  procs.push(proc);
  return { name, port, proc };
});
const [ada, ben, dana, eli] = engines;

async function api(engine, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${engine.port}${path}`, { method, headers: { Authorization: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64'), 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
const roomOf = async (engine) => (await api(engine, 'GET', '/api/rooms'))[0];
const up = (url) => waitUntil(async () => (await fetch(url)).status === 200, 60000);

let browser;
try {
  const ready = await Promise.all([up(`http://127.0.0.1:${BASE + 91}/healthz`), ...engines.map((e) => up(`http://127.0.0.1:${e.port}/health`))]);
  check(ready.every(Boolean), 'the relay and four engines are up');
  browser = await launchBrowser();
  console.log(`browser: ${browserName}`);
  const open = async (engine) => {
    const page = await (await browser.newContext({ viewport: { width: 1280, height: 900 } })).newPage();
    page.on('pageerror', (e) => check(false, `[${engine.name}] page error: ${e.message}`));
    page.on('dialog', (d) => d.accept());
    page.setDefaultTimeout(10000);
    await page.addInitScript((pw) => { localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); }, PASSWORD);
    await page.goto(`http://127.0.0.1:${engine.port}/?ws=${engine.port + 1}#/party`);
    await page.getByLabel('Your name', { exact: true }).waitFor({ timeout: 30000 });
    return page;
  };
  const [a, b, d] = await Promise.all(engines.slice(0, 3).map(open));

  // hosting: the choice, and a relay that does not answer
  await waitUntil(async () => (await api(ada, 'GET', '/api/rooms/hosting')).relayConnected);
  check(await visible(a.getByTestId('mode-status').filter({ hasText: '127.0.0.1 (connected)' })), 'the page names the relay and says it is connected');
  await d.getByTestId('mode-internet').check();
  await d.getByRole('button', { name: 'Create the room' }).click();
  check(await visible(d.getByTestId('host-failed'), 40000), 'hosting through a relay that is down fails with a reason');
  check((await api(dana, 'GET', '/api/rooms')).length === 0, 'and no room was made some other way');
  if (await d.getByTestId('host-locally').count()) {
    let asked;
    // only what the page asks for is looked at: a party on the network would listen outside this computer
    await d.route('**/api/rooms', (route) => { if (route.request().method() !== 'POST') return route.continue(); asked = route.request().postDataJSON(); return route.fulfill({ status: 400, json: { success: false, error: 'stopped by the test' } }); });
    await d.getByTestId('host-locally').click();
    check(await waitUntil(() => asked?.mode === 'local' && asked.relay === undefined), 'the network-only way is offered and asked for only when chosen');
  } else {
    check(!!(await api(dana, 'GET', '/api/rooms/hosting')).localProblem, 'the network-only way is not offered where there is no local network');
  }

  // a computer with no local network and no relay: the page says what is missing
  await d.route('**/api/rooms/hosting', (route) => route.fulfill({ json: { success: true, data: { relay: null, relayConnected: false, localAddress: null, localProblem: 'Connect to Wi-Fi or Ethernet' } } }));
  await d.getByTestId('mode-local').check();
  check(await visible(d.getByTestId('mode-status').filter({ hasText: 'Connect to Wi-Fi or Ethernet' })), 'without a local network the page says so');
  await d.getByTestId('mode-internet').check();
  check(await visible(d.getByTestId('mode-status').filter({ hasText: 'No relay is set up' })), 'and without a relay it asks for one');
  await d.unroute('**/api/rooms/hosting');

  await a.getByLabel('Your name', { exact: true }).fill('Ada');
  await a.getByRole('button', { name: 'Create the room' }).click();
  check(await visible(a.getByTestId('make-code')), 'Ada hosts a room');

  // the code
  await a.getByTestId('make-code').click();
  check(await visible(a.getByTestId('room-code')), 'Ada gets a code');
  const code = (await a.getByTestId('room-code').innerText()).trim();
  await b.getByLabel('Your name', { exact: true }).fill('Ben');
  await b.getByLabel('Invite', { exact: true }).fill(code.split('@')[0].toLowerCase());
  await b.getByRole('button', { name: 'Join', exact: true }).click();
  check(await waitUntil(async () => (await roomOf(ada)).members.length === 2), 'Ben joins by the letters of the code alone');
  await a.getByTestId('end-code').click();
  check(await visible(a.getByTestId('make-code')), 'Ada ends the code');
  await d.getByLabel('Invite', { exact: true }).fill(code);
  await d.getByRole('button', { name: 'Join', exact: true }).click();
  check(await visible(d.getByTestId('join-failed').filter({ hasText: 'does not work' })), 'the ended code opens nothing, and the page says so');

  // a guest in a plain browser
  const room = await roomOf(ada);
  const guestLink = (link) => `http://127.0.0.1:${BASE + 92}/r/${room.id}#${link.split('#')[1]}`;
  const guest = async (name, link) => {
    const page = await (await browser.newContext()).newPage();
    page.on('pageerror', (e) => check(false, `[${name}] page error: ${e.message}`));
    await page.goto(guestLink(link));
    await page.getByTestId('guest-name').fill(name);
    await page.getByTestId('guest-join').click();
    return page;
  };
  const c = await guest('Cleo', room.httpsLink);
  check(await waitUntil(async () => (await c.getByTestId('member').count()) === 3), 'Cleo joins from a plain browser');
  const says = async (page, text) => { await page.getByRole('textbox', { name: 'Message', exact: true }).fill(text); await page.getByRole('textbox', { name: 'Message', exact: true }).press('Enter'); };
  const cleoHears = (text) => waitUntil(async () => (await c.getByTestId('chat-log').innerText()).includes(text));

  // the videos to choose from
  check(await visible(a.getByTestId('movie-list')), 'the host sees a list of videos');
  const options = await a.getByTestId('movie-list').locator('option').allInnerTexts();
  check(options.length === 1 && options[0].startsWith('Big Night.mp4'), 'with the video in the downloads folder and nothing else');
  await a.getByTestId('movie-list').selectOption({ index: 0 });
  check((await a.getByTestId('movie-path').inputValue()).endsWith('Big Night.mp4'), 'choosing it fills in its path');
  check((await b.getByTestId('movie-list').count()) === 0, 'a member who is not the host is not offered the list');

  // the handover
  const offer = async (name) => a.locator('.tile').filter({ hasText: name }).getByTestId('offer-host').first().click();
  await offer('Ben');
  check(await visible(b.getByTestId('host-offer')) && await visible(a.getByTestId('offer-waiting')), 'Ben is asked, and Ada sees that the answer is awaited');
  await b.getByTestId('decline-host').click();
  check(await waitUntil(async () => !(await roomOf(ada)).offeredTo) && (await roomOf(ada)).host, 'Ben declines and Ada stays the host');
  await offer('Ben');
  await b.getByTestId('host-offer').waitFor();
  await a.getByRole('button', { name: 'Take it back' }).click();
  check(await b.getByTestId('host-offer').waitFor({ state: 'hidden', timeout: 15000 }).then(() => true, () => false), 'an offer that is taken back disappears for Ben');
  await a.getByTestId('lock-room').click();
  await waitUntil(async () => (await roomOf(ben)).locked);
  await offer('Ben');
  await b.getByTestId('accept-host').click();
  check(await waitUntil(async () => (await roomOf(ben)).host && !(await roomOf(ada)).host && (await roomOf(ada)).connected), 'Ben accepts and is the host; Ada stays as a member');
  check(await waitUntil(async () => (await roomOf(ben)).members.filter((m) => m.present).length === 3), 'all three are in the room of the new host');
  await says(b, 'Ben hosts now');
  check(await cleoHears('Ben hosts now'), 'the browser guest followed to the new host');
  check(await visible(b.getByTestId('movie-list')) && await waitUntil(async () => (await a.getByTestId('movie-list').count()) === 0), 'the video list moved to the new host');
  const late = await guest('Eve', (await roomOf(ben)).httpsLink);
  check(await waitUntil(async () => /locked/i.test(await late.locator('body').innerText())), 'the room is still locked after the handover');

  // the host's computer is gone
  ben.proc.kill('SIGKILL');
  check(await waitUntil(async () => (await roomOf(ada)).host, 60000), 'when Ben\'s engine vanishes, Ada takes over');
  check(await waitUntil(async () => (await roomOf(ada)).members.some((m) => m.name === 'Cleo' && m.present), 45000), 'Cleo is back with Ada');
  await says(a, 'Ada again');
  check(await cleoHears('Ada again'), 'and the browser guest finds the room again');

  // the host leaves, and the member who has been there longest is a browser, which cannot host
  await api(ada, 'POST', `/api/rooms/${room.id}/moderate`, { action: 'unlock' });
  await api(eli, 'POST', '/api/rooms/join', { link: (await roomOf(ada)).link, displayName: 'Eli' });
  await waitUntil(async () => (await c.getByTestId('member').allInnerTexts()).some((t) => t.includes('Eli')));
  await api(ada, 'DELETE', `/api/rooms/${room.id}`);
  check(await waitUntil(async () => (await roomOf(eli)).host, 45000), 'Ada leaves and Eli hosts, though Cleo has been there longer');
  check(await waitUntil(async () => (await roomOf(eli)).members.some((m) => m.name === 'Cleo' && m.present), 45000), 'Cleo follows to Eli');
  await api(eli, 'DELETE', `/api/rooms/${room.id}`);
  check(await visible(c.getByText('nobody else here can run the room'), 10000), 'when only the browser guest is left it is told at once');
} catch (e) {
  check(false, `the run stopped: ${e.message}`);
} finally {
  await browser?.close().catch(() => {});
  for (const p of procs) p.kill('SIGKILL');
}
console.log(failed ? `${failed} checks failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

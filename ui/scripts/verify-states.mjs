// What every screen does when the engine is slow, has nothing, says no, answers nonsense, or is gone. The page is the real
// build (not the demo engine) and the engine is played by the test, so each state is exactly what the daemon could send.
// Checked on every screen: no uncaught error, no "undefined", "NaN" or "[object" on the page, and the right words for the state.
//   empty:   a valid answer with nothing in it     error:  HTTP 500 with a message     slow: the answer comes after 4 s
//   garbage: `{}` for everything                   down:   the connection is refused
import { desktop, launch, serve } from './lib.mjs';

const server = await serve();
const browser = await launch();
const failures = [];
const screens = ['dashboard', 'shares', 'party', 'network', 'settings', 'player', 'add', 'setup', 'torrent/aabbccddeeff00112233445566778899aabbccdd/overview', 'torrent/aabbccddeeff00112233445566778899aabbccdd/files'];
const states = ['empty', 'error', 'slow', 'garbage', 'down'];
const nothing = {
  '/api/torrents': [], '/api/shares': [], '/api/rooms': [],
  '/api/stats': { downloadRate: 0, uploadRate: 0, activeTorrents: 0, totalTorrents: 0, connectedPeers: 0, totalDownloaded: 0, totalUploaded: 0 },
  '/api/network': { ipv4: true, ipv6: false, publicAddresses: [], nat: 'UNKNOWN', natDescription: 'Not known', portMapping: null, carrierGradeNat: false, relay: null },
  '/api/settings': { downloadDirectory: '/downloads' },
  '/api/player': { state: 'IDLE' }
};

for (const state of states) {
  for (const screen of screens) {
    const where = `${state}/${screen.split('/')[0]}${screen.includes('files') ? '/files' : ''}`;
    const context = await browser.newContext({ viewport: desktop });
    await context.addInitScript(() => { localStorage.setItem('peernexus.dev', '1'); });
    const page = await context.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(e.message));
    await page.route('**/api/**', async (route) => {
      const path = new URL(route.request().url()).pathname.replace(/\/$/, '');
      if (state === 'down') return route.abort();
      if (state === 'error') return route.fulfill({ status: 500, contentType: 'application/json', body: '{"success":false,"error":"engine exploded"}' });
      if (state === 'slow') await new Promise((r) => setTimeout(r, 4000));
      const data = state === 'garbage' ? {} : (nothing[path] ?? (/\/(torrents|shares|rooms|peers)$/.test(path) ? [] : {}));
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ success: true, data }) });
    });
    await page.goto(`${server.base}#/${screen}`);
    await page.waitForTimeout(state === 'slow' ? 600 : 1800);
    const text = (await page.evaluate(() => document.body.innerText)).replace(/\s+/g, ' ');
    const bad = text.match(/\bundefined\b|\bNaN\b|\[object/);
    if (errors.length) failures.push(`${where}: uncaught error: ${errors[0]}`);
    if (bad) failures.push(`${where}: the page shows "${bad[0]}"`);
    if (state === 'down' && !/Engine disconnected|not reachable|reconnecting/i.test(text)) failures.push(`${where}: nothing says the engine is gone`);
    if (state === 'error' && !/engine exploded|waiting for the engine|Engine disconnected|couldn.t|could not|not found|failed|try again/i.test(text)) failures.push(`${where}: the engine's error is not shown`);
    if (state === 'slow' && text.trim().length < 40) failures.push(`${where}: the page is blank while it waits`);
    if (state === 'empty' && screen !== 'setup' && !/\bno\b|nothing|empty|yet|start|add|share|make|none|open a|Dashboard/i.test(text)) failures.push(`${where}: the empty page does not say it is empty`);
    await context.close();
  }
}

const storageContext = await browser.newContext({ viewport: desktop });
try {
  const page = await storageContext.newPage();
  const hash = 'aabbccddeeff00112233445566778899aabbccdd';
  const error = 'Storage error writing block 0:0: No space left on device';
  const row = {
    hash, name: 'Local fixture', size: 16384, downloaded: 0, uploaded: 0,
    downloadRate: 0, uploadRate: 0, progress: 0, state: 'ERROR', peers: 0, queuePosition: 1, error
  };
  await page.route('**/api/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    const data = path === '/api/torrents' ? [row] : (nothing[path] ?? {});
    return route.fulfill({ json: { success: true, data } });
  });
  await page.goto(`${server.base}#/dashboard`);
  await page.getByRole('img', { name: 'Download error' }).waitFor({ timeout: 5_000 });
  await page.goto(`${server.base}#/torrent/${hash}/overview`);
  await page.getByRole('alert').filter({ hasText: error }).waitFor({ timeout: 5_000 });
  await page.getByRole('button', { name: 'Resume' }).waitFor({ timeout: 5_000 });
} catch (e) {
  failures.push(`storage error: ${e.message}`);
} finally {
  await storageContext.close();
}

await browser.close();
server.close();
if (failures.length) {
  for (const f of [...new Set(failures)]) console.error(f);
  console.error(`${new Set(failures).size} state failure(s)`);
  process.exit(1);
}
console.log(`states: ok on ${screens.length} screens in ${states.length} states, including storage error recovery controls`);

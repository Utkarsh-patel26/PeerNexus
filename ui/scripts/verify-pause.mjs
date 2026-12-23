// Pause and Resume answer at once in every view: the button says what was asked, a second click asks nothing more, the view
// changes only when the engine confirms it, and a refusal puts the button back and says why.
import assert from 'node:assert/strict';
import { desktop, launch, serve } from './lib.mjs';

const server = await serve();
const browser = await launch();
const hash = 'a'.repeat(40);
const row = { hash, name: 'Film.mkv', size: 1000, progress: 0.4, state: 'DOWNLOADING', downloaded: 400, uploaded: 0, downloadRate: 0, uploadRate: 0, peers: 0 };
const detail = { hash, name: 'Film.mkv', size: 1000, running: true, files: [{ index: 0, path: 'Film.mkv', size: 1000, progress: 0.4, priority: 'NORMAL' }], pieces: { count: 1, bitfield: 'AA==' }, trackers: [{ url: 'http://dead.example/announce', state: 'FAILED', seeders: 0, leechers: 0, announces: 3, message: 'timed out' }] };
let state = 'DOWNLOADING';
let refuse = false;
let writes = [];
let release = () => {};
let gate = Promise.resolve();
const hold = () => { writes = []; gate = new Promise((r) => { release = r; }); };
try {
  const page = await browser.newPage({ viewport: desktop });
  page.setDefaultTimeout(8000);
  await page.addInitScript(() => localStorage.setItem('peernexus.setup', 'done'));
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (route.request().method() === 'POST') {
      writes.push(path);
      await gate;
      if (refuse) return route.fulfill({ status: 409, json: { success: false, error: 'the disk is still busy' } });
      state = /stop|pause-all/.test(path) ? 'STOPPED' : 'DOWNLOADING';
      return route.fulfill({ json: { success: true, data: {} } });
    }
    const data = path === '/api/torrents' ? [{ ...row, state, ...(state === 'ERROR' ? { error: 'Tracker said no' } : {}) }]
      : path === '/api/stats' ? { downloadRate: 0, uploadRate: 0, freeSpace: 1e9 }
      : path === '/api/player' ? { state: 'playing', hash, file: 'Film.mkv', backend: 'mpv', buffering: true, bufferPercent: 3, waitingFor: 'resume', positionMs: 1000, durationMs: 60000, volume: 80 }
      : path.endsWith('/peers') || path === '/api/rooms' || path === '/api/shares' ? [] : path === `/api/torrents/${hash}` ? { ...detail, running: state === 'DOWNLOADING' } : {};
    await route.fulfill({ json: { success: true, data } });
  });
  const button = (name) => page.getByRole('button', { name, exact: true });
  /** Click, see the answer at once, click again without effect, then let the engine answer. */
  async function asks(from, during, paths) {
    hold();
    await button(from).first().click();
    const waiting = button(during).first();
    await waiting.waitFor({ timeout: 1000 });
    assert.equal(await waiting.isDisabled(), true);
    await waiting.evaluate((b) => { b.click(); b.click(); });
    assert.deepEqual(writes, paths);
    release();
    await waiting.waitFor({ state: 'hidden' });
  }

  await page.goto(`${server.base}#/torrent/${hash}/overview`);
  await asks('Pause', 'Pausing...', [`/api/torrents/${hash}/stop`]);
  await button('Resume').waitFor();
  await asks('Resume', 'Resuming...', [`/api/torrents/${hash}/start`]);
  await button('Pause').waitFor();
  refuse = true;
  await asks('Pause', 'Pausing...', [`/api/torrents/${hash}/stop`]);
  await page.getByText('Pause: the disk is still busy').first().waitFor();
  await button('Pause').waitFor(); // still running, and the view says so
  refuse = false;

  // a tracker that fails is explained, not only counted
  await page.getByRole('tab', { name: 'Trackers' }).click();
  await page.getByText('0 working / 1 failed / 0 waiting').waitFor();
  await page.getByText('No tracker answers and nobody is connected yet.').waitFor();

  // what was asked on one page is known on the next
  hold();
  await button('Pause').click();
  await button('Pausing...').waitFor();
  await page.evaluate(() => { location.hash = '#/player'; });
  assert.equal(await button('Pausing...').isDisabled(), true);
  release();
  await button('Resume download').waitFor();
  await asks('Resume download', 'Resuming...', [`/api/torrents/${hash}/start`]);

  state = 'ERROR';
  await page.evaluate(() => { location.hash = '#/dashboard'; });
  await button('Resume').waitFor();
  await asks('Resume', 'Resuming...', [`/api/torrents/${hash}/start`]);

  hold();
  for (let i = 0; i < 2; i++) {
    await page.keyboard.press('Control+k');
    await page.getByRole('option', { name: /Pause all downloads/ }).or(page.getByRole('button', { name: /Pause all downloads/ })).first().click();
  }
  assert.deepEqual(writes, ['/api/torrents/pause-all']);
  release();
  await page.getByText('Paused', { exact: true }).first().waitFor();
  console.log('Pause and resume passed');
} finally {
  release();
  await browser.close();
  server.close();
}

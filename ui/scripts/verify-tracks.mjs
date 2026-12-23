// The audio and subtitle menus of the player page while a film waits for data, with the mouse and with the keyboard. The
// page and the engine are real; the player's answers come from here, so that the film waits for as long as the check needs.
// That the real mpv takes a track while it waits is checked by scripts/bench/seek_report.py.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { launch, uiDist } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
assert.ok(jar, 'PEERNEXUS_JAR must name the engine');
const work = mkdtempSync(join(tmpdir(), 'pn-tracks-'));
const port = Number(process.env.E2E_PORT || 19571);
const base = `http://127.0.0.1:${port}`;
const config = join(work, 'config.json');
writeFileSync(config, JSON.stringify({ port: port + 10, listenAddress: '127.0.0.1', stateDirectory: join(work, 'state'),
  downloadDirectory: join(work, 'downloads'), dhtEnabled: false, lsdEnabled: false, upnpEnabled: false, streamPort: port + 2 }));
const daemon = spawn('java', ['-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1),
  '--bind', '127.0.0.1', '--password', 'fixture', '--ui-dir', uiDist], { stdio: 'ignore', windowsHide: true, env: { ...process.env, PEERNEXUS_DATA_DIR: work } });
let browser;
try {
  for (let i = 0; i < 100; i++) {
    if (await fetch(base + '/health').then((r) => r.ok).catch(() => false)) break;
    await new Promise((r) => setTimeout(r, 300));
  }
  browser = await launch();
  const page = await browser.newPage();
  const film = { audio: 1, subtitle: -1, late: false, refuse: false, asked: [] };
  const track = (id, label, now) => ({ id, label, selected: id === now });
  const state = () => ({ state: 'playing', buffering: true, waitingFor: 'pieces', hash: 'a'.repeat(40), file: 'film.mkv', backend: 'mpv', positionMs: 1200000,
    durationMs: 2400000, volume: 100, muted: false, speed: 1, downloaded: [],
    audioTracks: film.late ? [track(1, 'English', film.audio), track(2, 'Hindi', film.audio)] : [],
    subtitleTracks: film.late ? [track(1, 'English', film.subtitle), track(2, 'Hindi', film.subtitle)] : [] });
  const reply = (route, body) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
  await page.route('**/api/player**', (route) => {
    const kind = /\/api\/player\/(audio|subtitle)$/.exec(route.request().url())?.[1];
    if (kind) {
      const { id } = route.request().postDataJSON();
      film.asked.push([kind, id]);
      if (film.refuse) return reply(route, { success: false, error: 'There is no such track' });
      film[kind] = id;
    }
    return reply(route, { success: true, data: state() });
  });
  await page.addInitScript(() => localStorage.setItem('peernexus.setup', '1'));
  await page.goto(`${base}/?ws=${port + 1}#/dashboard`);
  await page.getByLabel('Engine password').fill('fixture');
  await page.getByRole('button', { name: 'Unlock' }).click();
  await page.getByText('Add torrent', { exact: true }).first().waitFor();
  await page.evaluate(() => { location.hash = '#/player'; });
  const audio = page.getByLabel('Audio track'), subtitle = page.getByLabel('Subtitles', { exact: true });
  const shows = (menu, value, what) => assert.doesNotReject(page.waitForFunction(([e, v]) => e.value === v, [menu, value], { timeout: 4000 }), what);

  await audio.waitFor();
  assert.ok(await audio.isDisabled() && await subtitle.isDisabled(), 'nothing to choose before the film has told its tracks');
  film.late = true; // the tracks are known only now
  await page.waitForFunction(() => !document.querySelector('[aria-label="Audio track"]').disabled);
  const audioEl = await audio.elementHandle(), subtitleEl = await subtitle.elementHandle();
  await shows(audioEl, '1', 'the track in use is shown');
  await shows(subtitleEl, '-1', 'no subtitles are shown as off');

  await audio.selectOption('2');
  await shows(audioEl, '2', 'the audio track chosen with the mouse');
  await subtitle.selectOption('1');
  await shows(subtitleEl, '1', 'the subtitles chosen with the mouse');

  // the keyboard: the first arrow opens the list where the browser draws it in the page (older ones change the value at once),
  // the next ones move in it, Enter chooses. The refresh of the page every second must not disturb an open list.
  const focused = () => page.evaluate(() => { const e = document.activeElement; return e?.tagName === 'OPTION' ? `option ${e.value}` : e?.getAttribute('aria-label'); });
  const refreshed = async () => { for (let i = 0; i < 2; i++) await page.waitForResponse((r) => r.url().endsWith('/api/player')); await page.waitForTimeout(50); };
  await audio.focus();
  await page.keyboard.press('ArrowUp');
  assert.equal(await focused(), 'option 2', 'the arrow opens the list on the track in use');
  await page.keyboard.press('ArrowUp');
  await refreshed();
  assert.equal(await focused(), 'option 1', 'a refresh leaves the open list and the place in it alone');
  assert.equal(film.asked.length, 2, 'moving in the list chooses nothing yet');
  await page.keyboard.press('Enter');
  await shows(audioEl, '1', 'the audio track chosen with the keyboard');
  assert.equal(await focused(), 'Audio track', 'the focus is back on the menu');
  await page.keyboard.press('Tab');
  assert.equal(await focused(), 'Subtitles', 'Tab goes from audio to subtitles');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');
  await shows(subtitleEl, '2', 'the subtitles chosen with the keyboard');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('ArrowUp');
  await page.keyboard.press('Escape');
  assert.equal(await focused(), 'Subtitles', 'Escape closes the list and gives the focus back');
  await refreshed();
  await shows(subtitleEl, '2', 'Escape changes nothing');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Home');
  await page.keyboard.press('Enter');
  await shows(subtitleEl, '-1', 'subtitles off with the keyboard');
  assert.deepEqual(film.asked, [['audio', 2], ['subtitle', 1], ['audio', 1], ['subtitle', 2], ['subtitle', -1]], 'one request for each choice');

  film.refuse = true;
  await audio.selectOption('2');
  await page.getByText('There is no such track').first().waitFor();
  await shows(audioEl, '1', 'after a refusal the menu shows the track that is in use');
  console.log('player tracks: mouse, keyboard, late tracks and a refused choice, while the film waits: ok');
} finally {
  await browser?.close().catch(() => {});
  daemon.kill();
}

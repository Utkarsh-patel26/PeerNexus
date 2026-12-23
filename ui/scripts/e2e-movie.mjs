// A movie sent to a room: the host's page plays a video from the engine's folder and sends it through the LiveKit
// server in several sizes; two viewers watch it, one takes the low size and the other the high size, one leaves the
// stream to play its own copy, and a Matroska file with a codec the browser cannot play is made playable by FFmpeg.
// The picture is a colour that changes four times a second and says which quarter-second it is, so the delay between the
// host's picture and a viewer's can be measured (all on one computer, so one clock).
// Needs PEERNEXUS_JAR, a built dist/, ffmpeg on the PATH and LiveKit (docker-compose.livekit-test.yml).
import { createHmac } from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19500);
const NAMES = ['Ada', 'Bea', 'Cy'];
const N = NAMES.length;
const PASSWORD = 'movie e2e pw';
const SECRET = 'livekit-test-secret-of-at-least-32-characters';
const work = mkdtempSync(join(tmpdir(), 'peernexus-movie-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
/** Who is in a call on the media server, asked with its own key (which only the relay and the server have). */
async function inCall(name) {
  const part = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const now = Math.floor(Date.now() / 1000);
  const head = `${part({ alg: 'HS256', typ: 'JWT' })}.${part({ iss: 'peernexus', sub: 'check', nbf: now - 10, exp: now + 60, video: { roomAdmin: true, roomList: true, room: name } })}`;
  const token = `${head}.${createHmac('sha256', SECRET).update(head).digest('base64url')}`;
  const ask = async (method, body) => {
    const res = await fetch(`http://127.0.0.1:7880/twirp/livekit.RoomService/${method}`, { method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    if (!res.ok) throw new Error(`${method}: ${res.status} ${await res.text()}`); // an error must not pass for an empty call
    return res.json();
  };
  const known = ((await ask('ListRooms', {})).rooms ?? []).map((r) => r.name);
  return { known, people: known.includes(name) ? ((await ask('ListParticipants', { room: name })).participants ?? []).length : 0 };
}

// the movies: 12 colours, one every quarter of a second, with a steady tone; one MP4 the browser plays, one Matroska
// with MPEG-4 part 2 video and AC-3 sound that it does not
const colour = "geq=r='127*mod(mod(floor(T*4),12),3)':g='255*mod(floor(mod(floor(T*4),12)/3),2)':b='255*floor(mod(floor(T*4),12)/6)'";
const dlAda = join(work, 'Ada', 'dl');
mkdirSync(dlAda, { recursive: true });
function makeMovie(name, args) {
  const out = join(dlAda, name);
  const r = spawnSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `nullsrc=s=1280x720:r=25,${colour},format=yuv420p`, '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000', '-t', process.env.MOVIE_SECONDS ?? '90', ...args, out], { encoding: 'utf8' });
  if (r.status !== 0) { console.error('ffmpeg could not make the test movie:', r.status, r.signal, r.stderr || r.error); process.exit(2); }
  return out;
}
const mp4 = makeMovie('Colours.mp4', ['-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-c:a', 'aac']);
const srt = join(dlAda, 'Colours.srt');
writeFileSync(srt, Array.from({ length: 9 }, (_, n) => `${n + 1}\n00:00:${String(n * 10 + 1).padStart(2, '0')},000 --> 00:00:${String(n * 10 + 6).padStart(2, '0')},000\nLine ${n}\n`).join('\n'));
const mkv = makeMovie('Odd.mkv', ['-c:v', 'mpeg4', '-q:v', '3', '-g', '25', '-c:a', 'ac3']);

procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
  stdio: 'ignore', env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64', PEERNEXUS_RELAY_LIVE_KIT_URL: 'ws://127.0.0.1:7880', PEERNEXUS_RELAY_LIVE_KIT_KEY: 'peernexus', PEERNEXUS_RELAY_LIVE_KIT_SECRET: SECRET }
}));
const daemons = NAMES.map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'), { recursive: true });
  const config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`ws://127.0.0.1:${BASE + 92}`] }));
  procs.push(spawn('java', ['-Xmx200m', '-XX:+UseSerialGC', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], { stdio: 'ignore' }));
  return { name, port, ws: port + 1, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };
});
async function api(d, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${d.port}${path}`, { method, headers: { Authorization: d.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitFor(url) { for (let i = 0; i < 120; i++) { try { if ((await fetch(url)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }
async function until(fn, ms, step = 400) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return true; await sleep(step); } return false; }

let browser;
try {
  check(await waitFor(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  check(await waitFor('http://127.0.0.1:7880/'), 'the LiveKit server is up');
  for (const d of daemons) check(await waitFor(`http://127.0.0.1:${d.port}/health`), `${d.name}'s daemon is up`);
  const room = await api(daemons[0], 'POST', '/api/rooms', { name: 'Movie night', displayName: NAMES[0] });
  for (let i = 1; i < N; i++) for (let a = 0; ; a++) { try { await api(daemons[i], 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i] }); break; } catch (e) { if (a >= 10) throw e; await sleep(1500); } }
  for (let i = 0; i < 60; i++) { const r = await api(daemons[0], 'GET', '/api/rooms'); if (r[0]?.members.filter((m) => m.present).length === N) break; await sleep(500); }

  // only the host may share, and only from the allowed folders
  const outside = join(work, 'elsewhere.mp4'); writeFileSync(outside, 'x');
  const refused = await api(daemons[0], 'POST', `/api/rooms/${room.id}/movie`, { path: outside }).then(() => 'accepted', (e) => e.message);
  check(/downloads or shared/.test(refused), `a file outside the folders is refused ("${refused}")`);
  const guest = await api(daemons[1], 'POST', `/api/rooms/${room.id}/movie`, { path: mp4 }).then(() => 'accepted', (e) => e.message);
  check(/host/.test(guest), `a guest cannot share ("${guest}")`);

  const args = [...(process.env.BROWSER_LOG ? ['--enable-logging=stderr', '--v=0'] : []), '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--auto-select-desktop-capture-source=Entire screen', '--autoplay-policy=no-user-gesture-required'];
  browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args }).catch(() => chromium.launch({ channel: 'chrome', headless: true, args }));
  const pages = [];
  for (const d of daemons) {
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1280, height: 2200 } });
    const page = await ctx.newPage();
    page.on('console', (m) => { if (['error', 'warning'].includes(m.type()) && !/404|STUN|TURN|701/.test(m.text())) console.log(`  [${d.name}] console ${m.type()}: ${m.text().slice(0, 300)}`); });
    page.on('crash', () => console.log(`  [${d.name}] THE PAGE CRASHED at ${new Date().toISOString().slice(11, 19)}`));
    page.on('pageerror', (e) => console.log(`  [${d.name}] page error: ${e.message}`));
    await page.addInitScript(([pw]) => {
      localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw);
      // read the colour of a video many times a second, and note when it changes (the clock of this computer)
      window.__seen = [];
      window.__watch = (selector) => {
        const canvas = document.createElement('canvas'); canvas.width = 8; canvas.height = 8; const ctx = canvas.getContext('2d', { willReadFrequently: true });
        let last = -1;
        setInterval(() => {
          const v = document.querySelector(selector); if (!v || !v.videoWidth) return;
          ctx.drawImage(v, 0, 0, 8, 8); const [r, g, b] = ctx.getImageData(4, 4, 1, 1).data;
          const k = Math.round(r / 127) % 3 + 3 * (g > 127 ? 1 : 0) + 6 * (b > 127 ? 1 : 0);
          if (k !== last) { last = k; window.__seen.push([k, performance.timeOrigin + performance.now()]); }
        }, 20);
      };
    }, [PASSWORD]);
    await page.goto(`http://127.0.0.1:${d.port}/?ws=${d.ws}#/party`);
    await page.getByLabel('Engine password').fill(PASSWORD).then(() => page.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
    await page.getByTestId('join-call').waitFor({ timeout: 30000 });
    pages.push(page);
  }
  for (const p of pages) await p.getByTestId('join-call').click();
  const mode = (p) => p.evaluate(() => { const e = document.querySelector('[data-testid=call-mode]'); return e ? `${e.dataset.mode}:${e.dataset.count}` : ''; });
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)) === 'mesh:3'))).every(Boolean), 60000), 'three people are in a call on direct connections');

  const live = (p, sel) => p.evaluate((s) => { const v = document.querySelector(s); return !!v && v.videoWidth > 0 && !v.paused && v.readyState >= 2; }, sel);
  if (!process.env.ONLY_MKV) {
  // the host sends the MP4
  await pages[0].getByTestId('movie-path').fill(mp4);
  await pages[0].getByTestId('movie-share').click();
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)) === 'sfu:3'))).every(Boolean), 60000), 'a shared movie moves the call to the server for everyone (only three people)');
  check(await until(() => live(pages[0], '[data-testid=host-movie]'), 30000), 'the host\'s page plays the file');
  check(await until(async () => (await live(pages[1], '[data-testid=movie-view]')) && (await live(pages[2], '[data-testid=movie-view]')), 60000), 'both viewers see the movie playing');
  const title = await pages[1].getByTestId('movie-title').innerText();
  check(title === 'Colours.mp4', `the viewers are told what it is ("${title}")`);

  // a guest in a plain browser (no daemon): the relay's own page; it watches through the call server like the apps
  const gctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1100, height: 1400 } });
  const gpage = await gctx.newPage();
  gpage.on('console', (m) => { if (['error', 'warning'].includes(m.type()) && !/404|STUN|TURN|701/.test(m.text())) console.log(`  [Guest] console ${m.type()}: ${m.text().slice(0, 300)}`); });
  gpage.on('pageerror', (e) => console.log(`  [Guest] page error: ${e.message}`));
  await gpage.goto(`http://127.0.0.1:${BASE + 92}/r/${room.id}#${room.httpsLink.split('#')[1]}`);
  await gpage.getByTestId('guest-name').fill('Guest');
  await gpage.getByTestId('guest-join').click();
  check(await until(() => live(gpage, '[data-testid=movie-view]'), 60000), 'a guest in a browser sees the movie playing');
  check((await gpage.getByTestId('movie-title').innerText()) === 'Colours.mp4', 'the guest is told what it is');
  check(await until(async () => (await mode(pages[0])).startsWith('sfu:4'), 30000), 'the apps count the guest in the call');
  await gpage.getByTestId('join-call').click();
  check(await until(async () => (await gpage.locator('[data-testid=call-tile]').count()) >= 1, 30000), 'the guest\'s own camera shows in the guest\'s page');
  check(await until(() => pages[1].locator('[data-testid=call-tile]').filter({ hasText: 'Guest' }).count().then((n) => n >= 1), 30000), 'the apps see the guest\'s face in the call');

  // the delay between the host's picture and a viewer's
  for (const p of pages) await p.evaluate(() => window.__watch('[data-testid=host-movie]'));
  await pages[1].evaluate(() => { window.__seen = []; window.__watch('[data-testid=movie-view]'); });
  await pages[0].evaluate(() => { window.__seen = []; });
  await sleep(12000);
  const hostSeen = await pages[0].evaluate(() => window.__seen);
  const viewSeen = await pages[1].evaluate(() => window.__seen);
  console.log(`  colour changes seen in 12 s: host ${hostSeen.length}, viewer ${viewSeen.length}; host playing at ${await pages[0].evaluate(() => document.querySelector('[data-testid=host-movie]')?.currentTime)} s`);
  const delays = [];
  for (const [k, t] of viewSeen) { const before = hostSeen.filter(([hk, ht]) => hk === k && ht <= t); if (before.length) delays.push(t - before[before.length - 1][1]); }
  delays.sort((a, b) => a - b);
  const median = delays[Math.floor(delays.length / 2)];
  console.log(`  delay from the host's picture to a viewer's, ms: median ${Math.round(median)}, min ${Math.round(delays[0])}, max ${Math.round(delays[delays.length - 1])} (${delays.length} changes)`);
  check(delays.length >= 10 && median < 1500, `a viewer sees what the host plays within ${Math.round(median)} ms (median)`);

  // subtitles: the host picks a file, everyone gets the cues, each person can switch them off
  await pages[0].getByTestId('subs-path').fill(srt);
  await pages[0].getByTestId('subs-use').click();
  const cueOf = (p, id) => p.evaluate((t) => document.querySelector(`[data-testid=${t}]`)?.textContent ?? null, id);
  const gotCues = await until(async () => /^Line \d$/.test((await cueOf(pages[1], 'movie-cue')) ?? '') && /^Line \d$/.test((await cueOf(pages[2], 'movie-cue')) ?? ''), 25000, 250);
  if (!gotCues) console.log('  cues now:', await cueOf(pages[0], 'host-cue'), await cueOf(pages[1], 'movie-cue'), await cueOf(pages[2], 'movie-cue'), 'host error:', await pages[0].getByTestId('movie-error').innerText().catch(() => '(none)'));
  check(gotCues, 'the host chooses subtitles and both viewers see the line that is on screen');
  const sameLine = await until(async () => { const h = await cueOf(pages[0], 'host-cue'); return h !== null && h === (await cueOf(pages[1], 'movie-cue')); }, 25000, 100);
  check(sameLine, 'a viewer shows the same line as the host at the same moment');
  await pages[1].getByTestId('subs-toggle').uncheck();
  const hidden = await until(async () => (await cueOf(pages[1], 'movie-cue')) === null, 5000);
  const stillShown = await until(async () => (await cueOf(pages[2], 'movie-cue')) !== null, 8000, 100);
  check(hidden && stillShown, `${NAMES[1]} switches the subtitles off for themselves and ${NAMES[2]} still sees them`);
  check(await until(async () => /^Line \d$/.test((await cueOf(gpage, 'movie-cue')) ?? ''), 15000, 250), 'the guest in the browser sees the subtitle line too');
  // the guest leaves: the apps stop counting it, and when the movie ends the call can go back to direct connections
  await gpage.getByTestId('guest-leave').click();
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)) === 'sfu:3'))).every(Boolean), 30000), 'when the guest leaves, the apps count three again');

  // another guest is removed by the host during the call: its camera and microphone must be given back
  const rpage = await (await browser.newContext({ permissions: ['camera', 'microphone'] })).newPage();
  await rpage.addInitScript(() => {
    window.devices = [];
    const ask = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = async (what) => { const stream = await ask(what); window.devices.push(...stream.getTracks()); return stream; };
  });
  await rpage.goto(`http://127.0.0.1:${BASE + 92}/r/${room.id}#${room.httpsLink.split('#')[1]}`);
  await rpage.getByTestId('guest-name').fill('Removed');
  await rpage.getByTestId('guest-join').click();
  await rpage.getByTestId('join-call').click({ timeout: 60000 });
  const inUse = () => rpage.evaluate(() => window.devices.filter((t) => t.readyState === 'live').length);
  check(await until(async () => (await inUse()) >= 2, 30000), 'a second browser guest is in the call with camera and microphone');
  pages[0].once('dialog', (d) => d.accept());
  await pages[0].locator('.tile', { hasText: 'Removed' }).getByTestId('remove-member').click();
  check(await until(async () => (await inUse()) === 0, 20000), 'when the host removes that guest, its camera and microphone are given back');
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)) === 'sfu:3'))).every(Boolean), 30000), 'and the apps count three again');
  // the relay lets anybody into a call whose name they know, and the one who was removed knows the room's id
  check(await until(async () => (await inCall(room.id)).people === 0, 30000), 'nobody is left in the call the removed guest could still enter');
  let secret = null;
  check(await until(async () => { for (const name of (await inCall(room.id)).known) if (/^[0-9a-f]{32}$/.test(name) && (await inCall(name)).people === 3) secret = name; return secret !== null; }, 30000), 'the three apps are together in a call with a secret name');
  check(await until(async () => (await live(pages[1], '[data-testid=movie-view]')) && (await live(pages[2], '[data-testid=movie-view]')), 60000), 'and both viewers go on seeing the movie');

  // quality per person: one takes the low size, the other the high size
  await pages[1].getByTestId('movie-quality').selectOption('low');
  await pages[2].getByTestId('movie-quality').selectOption('high');
  const width = (p) => p.getByTestId('movie-stats').innerText().then((t) => Number((/^(\d+)×/.exec(t) ?? [])[1] ?? 0));
  const gotLow = await until(async () => { const w = await width(pages[1]); return w > 0 && w <= 700; }, 40000, 1000);
  const gotHigh = await until(async () => (await width(pages[2])) >= 1000, 40000, 1000);
  console.log(`  sizes now: ${NAMES[1]} (low) ${await pages[1].getByTestId('movie-stats').innerText()}, ${NAMES[2]} (high) ${await pages[2].getByTestId('movie-stats').innerText()}`);
  check(gotLow, `${NAMES[1]} asked for the low size and gets a small picture`);
  check(gotHigh, `${NAMES[2]} asked for the high size and gets the full picture`);
  const lowWidth = await width(pages[1]); const highWidth = await width(pages[2]);
  check(highWidth > lowWidth, `the two are on different sizes at the same moment (${lowWidth} and ${highWidth} wide)`);

  // hybrid: one leaves the stream to play their own copy; the other goes on
  await pages[2].getByTestId('movie-watch').uncheck();
  check(await until(async () => (await pages[2].getByTestId('movie-view').count()) === 0, 10000), `${NAMES[2]} leaves the stream (to play a copy of their own): the picture goes`);
  check(await live(pages[1], '[data-testid=movie-view]'), `${NAMES[1]} still watches the stream`);
  await pages[2].getByTestId('movie-watch').check();
  check(await until(() => live(pages[2], '[data-testid=movie-view]'), 30000), `${NAMES[2]} comes back to the stream`);

  // stop
  await pages[0].getByTestId('movie-stop').click();
  check(await until(async () => (await Promise.all(pages.slice(1).map((p) => p.getByTestId('movie-view').count()))).every((n) => n === 0), 20000), 'when the host stops, the viewers\' pictures go');
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)) === 'mesh:3'))).every(Boolean), 60000), 'and the call goes back to direct connections');

  }
  // a screen (here the fake one of the test browser) shared by the host: the others watch it as they watch a movie
  await pages[0].getByTestId('screen-share').click();
  check(await until(async () => (await Promise.all(pages.slice(1).map((p) => p.getByTestId('movie-title').innerText().catch(() => '')))).every((t) => t === 'Screen share'), 40000), 'the others are told a screen is being shared');
  check(await until(async () => (await live(pages[1], '[data-testid=movie-view]')) && (await live(pages[2], '[data-testid=movie-view]')), 60000), 'both viewers see the shared screen');
  check(await pages[0].getByTestId('subs-use').count() === 0, 'a shared screen has no subtitle or jump controls');
  await pages[0].getByTestId('movie-stop').click();
  check(await until(async () => (await Promise.all(pages.slice(1).map((p) => p.getByTestId('movie-view').count()))).every((n) => n === 0), 20000), 'when the host stops sharing, the pictures go');

  // a file the browser cannot play: FFmpeg makes it playable
  await pages[0].getByTestId('movie-path').fill(mkv);
  await pages[0].getByTestId('movie-share').click();
  await sleep(8000);
  console.log('  host state:', await pages[0].evaluate(() => ({ err: document.querySelector('[data-testid=movie-error]')?.textContent, title: document.querySelector('[data-testid=movie-title]')?.textContent, v: (() => { const v = document.querySelector('[data-testid=host-movie]'); return v && { src: v.currentSrc, err: v.error?.message, w: v.videoWidth, rs: v.readyState, paused: v.paused }; })() })).catch((e) => e.message));
  check(await until(async () => (await pages[0].getByText('made playable by FFmpeg').count()) > 0, 60000), 'a Matroska file with MPEG-4 and AC-3 is made playable by FFmpeg');
  check(await until(async () => (await live(pages[1], '[data-testid=movie-view]')) && (await live(pages[2], '[data-testid=movie-view]')), 60000), 'and the viewers see that one too');
  await pages[0].getByTestId('movie-stop').click();
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  await browser?.close().catch(() => {});
  for (const p of procs) p.kill();
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

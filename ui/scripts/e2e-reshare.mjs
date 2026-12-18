// A movie shared, stopped, and another one shared in the same call, again and again: every time the viewers must see
// the movie that is playing now, not the one before and not nothing. The movies are plain red, green, blue and
// yellow (with a little noise so that frames keep coming), so the colour of the viewer's picture says which movie it is.
// The shares follow each other in different ways: at once after the stop (the call is still moving back to direct
// connections), after the call went back to direct connections, and with a movie that needs FFmpeg (Matroska with
// MPEG-4 part 2 and AC-3).
// Needs PEERNEXUS_JAR, a built dist/, ffmpeg on the PATH and LiveKit (docker-compose.livekit-test.yml).
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync, openSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19700);
const NAMES = ['Ada', 'Bea', 'Cy'];
const N = NAMES.length;
const PASSWORD = 'reshare e2e pw';
const SECRET = 'livekit-test-secret-of-at-least-32-characters';
const work = mkdtempSync(join(tmpdir(), 'peernexus-reshare-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const dlAda = join(work, 'Ada', 'dl');
mkdirSync(dlAda, { recursive: true });
function makeMovie(name, colour, args) {
  const out = join(dlAda, name);
  const r = spawnSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `color=c=${colour}:s=1280x720:r=25,noise=alls=1:allf=t,format=yuv420p`, '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000', '-t', '120', ...args, out], { encoding: 'utf8' });
  if (r.status !== 0) { console.error('ffmpeg could not make the test movie:', r.status, r.signal, r.stderr || r.error); process.exit(2); }
  return out;
}
const h264 = ['-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-c:a', 'aac'];
// what each movie looks like: [file, expected red, green, blue]
const movies = [
  { file: makeMovie('Red.mp4', 'red', h264), title: 'Red.mp4', rgb: [255, 0, 0] },
  { file: makeMovie('Green.mp4', 'green', h264), title: 'Green.mp4', rgb: [0, 128, 0] },
  { file: makeMovie('Blue.mp4', 'blue', h264), title: 'Blue.mp4', rgb: [0, 0, 255] },
  { file: makeMovie('Yellow.mkv', 'yellow', ['-c:v', 'mpeg4', '-q:v', '3', '-g', '25', '-c:a', 'ac3']), title: 'Yellow.mkv', rgb: [255, 255, 0] },
  { file: makeMovie('Red2.mp4', 'red', h264), title: 'Red2.mp4', rgb: [255, 0, 0] }
];

function log(name) { const f = join(work, name + '.log'); return openSync(f, 'a'); }
procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
  stdio: ['ignore', log('relay'), log('relay')], env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64', PEERNEXUS_RELAY_LIVE_KIT_URL: 'ws://127.0.0.1:7880', PEERNEXUS_RELAY_LIVE_KIT_KEY: 'peernexus', PEERNEXUS_RELAY_LIVE_KIT_SECRET: SECRET }
}));
const daemons = NAMES.map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'), { recursive: true });
  const config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`ws://127.0.0.1:${BASE + 92}`] }));
  procs.push(spawn('java', ['-Xmx200m', '-XX:+UseSerialGC', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], { stdio: ['ignore', log(name), log(name)] }));
  return { name, port, ws: port + 1, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };
});
async function api(d, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${d.port}${path}`, { method, headers: { Authorization: d.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(60000) });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitFor(url) { for (let i = 0; i < 120; i++) { try { if ((await fetch(url)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }
async function until(fn, ms, step = 400) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return true; await sleep(step); } return false; }

let browser;
const pages = [];
/** The colour of the middle of the picture in a video element, or null while there is none. */
const colourOf = (p, sel) => p.evaluate((s) => {
  const v = document.querySelector(s);
  if (!v || !v.videoWidth || v.paused || v.readyState < 2) return null;
  const c = document.createElement('canvas'); c.width = 16; c.height = 16;
  const ctx = c.getContext('2d', { willReadFrequently: true });
  ctx.drawImage(v, 0, 0, 16, 16);
  const d = ctx.getImageData(0, 0, 16, 16).data;
  let r = 0, g = 0, b = 0;
  for (let i = 0; i < d.length; i += 4) { r += d[i]; g += d[i + 1]; b += d[i + 2]; }
  const n = d.length / 4;
  return [Math.round(r / n), Math.round(g / n), Math.round(b / n)];
}, sel);
const near = (a, b) => a && Math.abs(a[0] - b[0]) < 70 && Math.abs(a[1] - b[1]) < 70 && Math.abs(a[2] - b[2]) < 70;

/** What every page's connections are doing, for the log when a viewer does not get the picture. */
async function dump(why) {
  console.log(`  --- ${why}`);
  for (let i = 0; i < pages.length; i++) {
    const info = await pages[i].evaluate(async () => {
      const out = { mode: document.querySelector('[data-testid=call-mode]')?.dataset.mode, view: !!document.querySelector('[data-testid=movie-view]'), pcs: [] };
      for (const pc of window.__pcs ?? []) {
        if (pc.connectionState === 'closed') continue;
        const stats = [];
        (await pc.getStats()).forEach((s) => {
          if (s.type === 'outbound-rtp' && s.kind === 'video') stats.push(`out ${s.rid ?? '-'} ${s.frameWidth}x${s.frameHeight} frames=${s.framesEncoded} active=${s.active} limit=${s.qualityLimitationReason}`);
          if (s.type === 'inbound-rtp' && s.kind === 'video') stats.push(`in ${s.frameWidth}x${s.frameHeight} decoded=${s.framesDecoded}`);
        });
        const senders = pc.getSenders().filter((x) => x.track?.kind === 'video').map((x) => `${x.track.label.slice(0, 12)}[${(x.getParameters().encodings ?? []).map((e) => `${e.rid ?? '-'}:${e.active}:${e.scaleResolutionDownBy ?? 1}`).join(',')}]`);
        out.pcs.push(`${pc.connectionState} senders ${senders.join(' ')} ${stats.join('; ')}`);
      }
      return out;
    }).catch((e) => ({ error: String(e) }));
    console.log(`  [${NAMES[i]}]`, JSON.stringify(info).slice(0, 2500));
  }
}

try {
  check(await waitFor(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  check(await waitFor('http://127.0.0.1:7880/'), 'the LiveKit server is up');
  for (const d of daemons) check(await waitFor(`http://127.0.0.1:${d.port}/health`), `${d.name}'s daemon is up`);
  const room = await api(daemons[0], 'POST', '/api/rooms', { name: 'Reshare', displayName: NAMES[0] });
  for (let i = 1; i < N; i++) for (let a = 0; ; a++) { try { await api(daemons[i], 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i] }); break; } catch (e) { if (a >= 10) throw e; await sleep(1500); } }
  for (let i = 0; i < 60; i++) { const r = await api(daemons[0], 'GET', '/api/rooms'); if (r[0]?.members.filter((m) => m.present).length === N) break; await sleep(500); }

  const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'];
  browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args }).catch(() => chromium.launch({ channel: 'chrome', headless: true, args }));
  for (const d of daemons) {
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1280, height: 1400 } });
    const page = await ctx.newPage();
    page.on('console', (m) => { if (['error', 'warning'].includes(m.type()) && !/404|STUN|TURN|701/.test(m.text())) console.log(`  [${d.name}] console ${m.type()}: ${m.text().slice(0, /mismatch/.test(m.text()) ? 3000 : 300)}`); });
    page.on('pageerror', (e) => console.log(`  [${d.name}] page error: ${e.message}`));
    await page.addInitScript(([pw]) => {
      localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw);
      // keep every connection, so that the log can say what each one carries
      window.__pcs = [];
      const Original = window.RTCPeerConnection;
      window.RTCPeerConnection = class extends Original { constructor(...a) { super(...a); window.__pcs.push(this); } };
    }, [PASSWORD]);
    await page.goto(`http://127.0.0.1:${d.port}/?ws=${d.ws}#/party`);
    await page.getByLabel('Engine password').fill(PASSWORD).then(() => page.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
    await page.getByTestId('join-call').waitFor({ timeout: 30000 });
    pages.push(page);
  }
  for (const p of pages) await p.getByTestId('join-call').click();
  const mode = (p) => p.evaluate(() => { const e = document.querySelector('[data-testid=call-mode]'); return e ? `${e.dataset.mode}:${e.dataset.count}` : ''; });
  const all = async (m) => (await Promise.all(pages.map(async (p) => (await mode(p)) === m))).every(Boolean);
  check(await until(() => all('mesh:3'), 60000), 'three people are in a call on direct connections');

  // each movie in turn; how the next one follows the stop is the point of the test
  const follow = ['at once', 'at once', 'after the call is back on direct connections', 'at once', 'after the call is back on direct connections'];
  for (let n = Number(process.env.RESHARE_FROM ?? 0); n < Math.min(movies.length, Number(process.env.RESHARE_MOVIES ?? movies.length)); n++) {
    const m = movies[n];
    const label = `movie ${n + 1} (${m.title}, ${n === 0 ? 'the first' : follow[n - 1]})`;
    await pages[0].getByTestId('movie-path').fill(m.file);
    await pages[0].getByTestId('movie-share').click();
    check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)).startsWith('sfu:')))).every(Boolean), 60000), `${label}: the call moves to the server`);
    const hostSees = await until(async () => near(await colourOf(pages[0], '[data-testid=host-movie]'), m.rgb), 90000);
    check(hostSees, `${label}: the host's page plays it`);
    if (!hostSees) console.log('  host:', JSON.stringify(await pages[0].evaluate(() => { const v = document.querySelector('[data-testid=host-movie]'); return { error: document.querySelector('[data-testid=movie-error]')?.textContent, title: document.querySelector('[data-testid=movie-title]')?.textContent, video: v && { src: v.currentSrc, rs: v.readyState, w: v.videoWidth, paused: v.paused, t: v.currentTime, err: v.error?.message } }; })), 'colour', JSON.stringify(await colourOf(pages[0], '[data-testid=host-movie]')));
    // a viewer's page fetches the picture only while it is on screen
    for (const p of pages.slice(1)) await p.getByTestId('movie-view').scrollIntoViewIfNeeded({ timeout: 30000 }).catch(() => {});
    let seen = [null, null];
    const ok = await until(async () => {
      seen = [await colourOf(pages[1], '[data-testid=movie-view]'), await colourOf(pages[2], '[data-testid=movie-view]')];
      return near(seen[0], m.rgb) && near(seen[1], m.rgb);
    }, 60000);
    check(ok, `${label}: both viewers see it (${JSON.stringify(seen)} for ${JSON.stringify(m.rgb)})`);
    if (!ok || process.env.RESHARE_DEBUG) await dump(`${label} ${ok ? 'seen' : 'not seen'}`);
    const title = await pages[1].getByTestId('movie-title').innerText().catch(() => '');
    check(title === m.title, `${label}: the viewers are told what it is ("${title}")`);
    await pages[0].getByTestId('movie-stop').click();
    check(await until(async () => (await Promise.all(pages.slice(1).map((p) => p.getByTestId('movie-view').count()))).every((c) => c === 0), 30000), `${label}: the pictures go when the host stops`);
    if (n < movies.length - 1 && follow[n] !== 'at once') check(await until(() => all('mesh:3'), 60000), `${label}: the call goes back to direct connections`);
  }
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
  await dump('an error').catch(() => {});
} finally {
  await browser?.close().catch(() => {});
  await Promise.all(procs.map((p) => new Promise((done) => { if (p.exitCode !== null || p.signalCode) return done(); p.once('exit', done); p.kill(); setTimeout(done, 10000); })));
  if (failed) for (const n of ['Ada', 'Bea', 'Cy', 'relay']) { try { console.log(`--- ${n}.log (last 15 lines)\n` + readFileSync(join(work, n + '.log'), 'utf8').split('\n').slice(-15).join('\n')); } catch { /* none */ } }
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

// Slow links and pulled cables, with real network conditions: every participant runs in a Linux network namespace (its own
// engine and its own Chrome) joined to the servers (the call server and the relay, in the main namespace) by a virtual cable
// (scripts/netns/netns.sh), which is slowed down with tc netem and pulled with `ip link set down`.
//   1. Ada sends a movie and Bea and Cy watch it through the call server. Cy's cable is made slow: the server must send her
//      a smaller picture (a lower simulcast layer) than the one Bea gets, and keep it playing.
//   2. Cy's cable is pulled for 40 seconds (long enough for the call server and the relay to give the connection up) and put back: her picture and the room (chat both ways) must be back within a minute.
// Linux and root only (it is run with sudo in CI). Needs PEERNEXUS_JAR, dist/, ffmpeg, the LiveKit server (LIVEKIT_BIN, or
// livekit-server on the PATH) and Chrome (the one Playwright brings, or E2E_CHROME).
// Writes its numbers to NETNS_RESULTS (a JSON file) when that is set.
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync, openSync, readFileSync, chmodSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { fileURLToPath } from 'node:url';
import { root } from './lib.mjs';

if (process.platform !== 'linux' || process.getuid?.() !== 0) { console.error('e2e-netns needs Linux and root'); process.exit(2); }
const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const netns = fileURLToPath(new URL('../../scripts/netns/netns.sh', import.meta.url));
const livekitConfig = fileURLToPath(new URL('../../deploy/relay/livekit-netns.yaml', import.meta.url));
const RATE = process.env.NETNS_RATE ?? '1500kbit'; // the slow cable: what the cable can carry each way
const DELAY = process.env.NETNS_DELAY_MS ?? '60';
const LOSS = process.env.NETNS_LOSS ?? '1';
const OUTAGE_MS = Number(process.env.NETNS_OUTAGE_MS ?? 40000);
const MEDIA_BACK_S = Number(process.env.NETNS_MEDIA_BACK_S ?? 60);
const ROOM_BACK_S = Number(process.env.NETNS_ROOM_BACK_S ?? 60);
const LAYER_S = Number(process.env.NETNS_LAYER_S ?? 120);
const BASE = Number(process.env.E2E_PORT ?? 19900);
const NAMES = ['Ada', 'Bea', 'Cy'];
const lower = NAMES.map((n) => n.toLowerCase());
const wan = (i) => `10.200.0.${11 + i}`, mgmt = (i) => `10.201.0.${11 + i}`;
const PASSWORD = 'netns e2e pw';
const SECRET = 'livekit-test-secret-of-at-least-32-characters';
const work = mkdtempSync(join(tmpdir(), 'peernexus-netns-'));
const procs = [];
const results = {};
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const sh = (...args) => { const r = spawnSync(netns, args, { encoding: 'utf8' }); if (r.status !== 0) throw new Error(`netns.sh ${args.join(' ')}: ${r.stderr || r.stdout}`); return r.stdout; };
const log = (name) => openSync(join(work, name + '.log'), 'a');

// a movie with a lot going on, so that its full-size picture needs far more than the slow cable carries
mkdirSync(join(work, 'Ada', 'dl'), { recursive: true });
const movie = join(work, 'Ada', 'dl', 'Busy.mp4');
{
  const r = spawnSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=1280x720:r=25', '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000', '-t', '400', '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-b:v', '4M', '-c:a', 'aac', '-pix_fmt', 'yuv420p', movie], { encoding: 'utf8' });
  if (r.status !== 0) { console.error('ffmpeg could not make the test movie:', r.stderr || r.error); process.exit(2); }
}

// Chrome of each participant starts inside its namespace through a small script
const chromePath = process.env.E2E_CHROME ?? chromium.executablePath();
const wrappers = lower.map((n) => {
  const f = join(work, `chrome-${n}.sh`);
  writeFileSync(f, `#!/bin/sh\nexec ip netns exec pn-${n} "${chromePath}" "$@"\n`);
  chmodSync(f, 0o755);
  return f;
});

const inNs = (i, name, args, env = {}) => spawn('ip', ['netns', 'exec', `pn-${lower[i]}`, ...args], { stdio: ['ignore', log(name), log(name)], env: { ...process.env, ...env } });
async function api(i, method, path, body) {
  const res = await fetch(`http://${mgmt(i)}:${BASE + i * 10}${path}`, { method, headers: { Authorization: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64'), 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(30000) });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitFor(url) { for (let i = 0; i < 120; i++) { try { if ((await fetch(url, { signal: AbortSignal.timeout(2000) })).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }
async function until(fn, ms, step = 500) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return true; await sleep(step); } return false; }

const browsers = [];
const pages = [];
const width = (p) => p.evaluate(() => { const m = /(\d+)×(\d+)/.exec(document.querySelector('[data-testid=movie-stats]')?.textContent ?? ''); return m ? Number(m[1]) : 0; });
// frames shown, counted by the video element itself (the page's own counter starts again when the picture is attached anew)
const countFrames = () => {
  window.__frames = 0;
  setInterval(() => {
    const v = document.querySelector('[data-testid=movie-view]');
    if (!v || v.__counted) return;
    v.__counted = true;
    const tick = () => { window.__frames++; v.requestVideoFrameCallback(tick); };
    v.requestVideoFrameCallback(tick);
  }, 300);
};
const frames = (p) => p.evaluate(() => window.__frames ?? 0);
/** whether the picture is moving: at least two frames a second over three seconds */
async function moving(p) { const a = await frames(p); await sleep(3000); return (await frames(p)) > a + 6; }

try {
  sh('down');
  console.log(sh('up', ...lower).trim());
  procs.push(spawn(process.env.LIVEKIT_BIN ?? 'livekit-server', ['--config', livekitConfig], { stdio: ['ignore', log('livekit'), log('livekit')] }));
  // the relay asks the call server for its status as it starts: it must be up by then
  check(await waitFor('http://10.200.0.1:7880/'), 'the LiveKit server is up');
  procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '10.200.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
    stdio: ['ignore', log('relay'), log('relay')], env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64', PEERNEXUS_RELAY_LIVE_KIT_URL: 'ws://10.200.0.1:7880', PEERNEXUS_RELAY_LIVE_KIT_KEY: 'peernexus', PEERNEXUS_RELAY_LIVE_KIT_SECRET: SECRET }
  }));
  NAMES.forEach((name, i) => {
    const port = BASE + i * 10, dir = join(work, name);
    mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'), { recursive: true });
    const config = join(dir, 'config.json');
    writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`ws://10.200.0.1:${BASE + 92}`] }));
    procs.push(inNs(i, name, ['java', '-Xmx200m', '-XX:+UseSerialGC', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '0.0.0.0', '--password', PASSWORD, '--ui-dir', join(root, 'dist')]));
  });
  check(await waitFor(`http://10.200.0.1:${BASE + 91}/healthz`), 'the relay is up');
  for (const [i, name] of NAMES.entries()) check(await waitFor(`http://${mgmt(i)}:${BASE + i * 10}/health`), `${name}'s engine is up in its namespace`);
  const room = await api(0, 'POST', '/api/rooms', { name: 'Netns', displayName: NAMES[0] });
  for (let i = 1; i < NAMES.length; i++) for (let a = 0; ; a++) { try { await api(i, 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i] }); break; } catch (e) { if (a >= 10) throw e; await sleep(1500); } }
  const present = async () => (await api(0, 'GET', '/api/rooms'))[0]?.members.filter((m) => m.present).length ?? 0;
  check(await until(async () => (await present()) === NAMES.length, 30000), 'all three are in the room');

  const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'];
  for (const [i, name] of NAMES.entries()) {
    const browser = await chromium.launch({ executablePath: wrappers[i], headless: true, args });
    browsers.push(browser);
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1280, height: 1400 } });
    const page = await ctx.newPage();
    page.on('pageerror', (e) => console.log(`  [${name}] page error: ${e.message}`));
    await page.addInitScript(countFrames);
    await page.addInitScript(([pw]) => { localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); }, [PASSWORD]);
    await page.goto(`http://127.0.0.1:${BASE + i * 10}/?ws=${BASE + i * 10 + 1}#/party`);
    await page.getByLabel('Engine password').fill(PASSWORD).then(() => page.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
    await page.getByTestId('join-call').waitFor({ timeout: 30000 });
    pages.push(page);
  }
  for (const p of pages) await p.getByTestId('join-call').click();
  const mode = (p) => p.evaluate(() => { const e = document.querySelector('[data-testid=call-mode]'); return e ? `${e.dataset.mode}:${e.dataset.count}` : ''; });
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)).startsWith('mesh:')))).every(Boolean), 60000), 'three people are in a call');

  await pages[0].getByTestId('movie-path').fill(movie);
  await pages[0].getByTestId('movie-share').click();
  check(await until(async () => (await Promise.all(pages.map(async (p) => (await mode(p)).startsWith('sfu:')))).every(Boolean), 60000), 'the shared movie moves the call to the server');
  if (failed) console.log('  Ada\'s page says: ' + JSON.stringify(await pages[0].getByTestId('movie-error').innerText({ timeout: 2000 }).catch(() => '(no error shown)')) + ', modes ' + (await Promise.all(pages.map(mode))).join(' '));
  const scroll = async () => { for (const p of pages.slice(1)) await p.getByTestId('movie-view').scrollIntoViewIfNeeded({ timeout: 2000 }).catch(() => {}); };
  // both ask for the biggest picture (the automatic choice follows the size of the picture on screen, which is smaller)
  for (const p of pages.slice(1)) await p.getByTestId('movie-quality').selectOption('high');
  check(await until(async () => { await scroll(); return (await width(pages[1])) >= 1000 && (await width(pages[2])) >= 1000; }, 90000), 'both viewers start on the full-size picture (1280 wide)');

  // 1. a slow cable
  sh('shape', 'cy', RATE, DELAY, LOSS);
  console.log(`  Cy's cable now carries ${RATE} with ${DELAY} ms delay and ${LOSS} % loss each way`);
  const t0 = Date.now();
  let seen = 0;
  const lowered = await until(async () => { await scroll(); seen = await width(pages[2]); return seen > 0 && seen <= 640; }, LAYER_S * 1000, 1000);
  results.slowLayerWidth = seen; results.slowLayerAfterSeconds = Math.round((Date.now() - t0) / 1000);
  results.fastLayerWidth = await width(pages[1]);
  check(lowered, `the slow viewer gets a smaller picture (${seen} wide, after ${results.slowLayerAfterSeconds} s)`);
  check(results.fastLayerWidth >= 1000, `the viewer on a good cable keeps the full-size picture (${results.fastLayerWidth} wide)`);
  if (process.env.NETNS_DEBUG) for (let k = 0; k < 12; k++) { const a = await frames(pages[2]); await sleep(3000); console.log(`  [slow] t+${k * 3}s width ${await width(pages[2])} frames/s ${Math.round(((await frames(pages[2])) - a) / 3)} text ${await pages[2].getByTestId('movie-stats').innerText()}`); }
  // the picture stands still for a moment while the server changes its size, so give it a few looks
  check(await until(() => moving(pages[2]), 20000), 'the slow viewer\'s movie is still playing');
  // and when the cable is as good as it was, the picture may grow again (the server probes before it does: not a check)
  sh('unshape', 'cy');
  const t1 = Date.now();
  const grown = await until(async () => { await scroll(); return (await width(pages[2])) >= 1000; }, 90000, 1000);
  results.layerGrowsBackAfterSeconds = grown ? Math.round((Date.now() - t1) / 1000) : null;
  console.log(`  once the cable is good again the picture ${grown ? `is full-size after ${results.layerGrowsBackAfterSeconds} s` : 'stayed small for 90 s (the server grows it slowly)'}`);

  // 2. a pulled cable
  check(await until(() => moving(pages[2]), 20000), 'before the cable is pulled, Cy\'s picture is moving');
  sh('unplug', 'cy');
  console.log(`  Cy's cable pulled for ${OUTAGE_MS / 1000} s`);
  await sleep(OUTAGE_MS);
  const stalled = !(await moving(pages[2]));
  check(stalled, 'with the cable pulled Cy\'s picture stops (the test cuts the link for real)');
  sh('plug', 'cy');
  const t2 = Date.now();
  console.log('  the cable is back');
  let ok = false;
  for (let end = t2 + MEDIA_BACK_S * 1000; Date.now() < end && !ok;) { await scroll(); ok = await moving(pages[2]); }
  results.mediaBackAfterSeconds = ok ? Math.round((Date.now() - t2) / 1000) : null;
  check(ok, `Cy's picture is back within ${MEDIA_BACK_S} s (after ${results.mediaBackAfterSeconds} s)`);
  // the room: a message from Ada reaches Cy and one from Cy reaches Ada, sent after the cable is back
  const t3 = Date.now();
  const say = async (from, to, text) => {
    await pages[from].getByRole('textbox', { name: 'Message' }).fill(text);
    await pages[from].getByRole('textbox', { name: 'Message' }).press('Enter');
    return pages[to].getByText(text).first().waitFor({ timeout: 3000 }).then(() => true, () => false);
  };
  let toCy = false, toAda = false;
  for (let n = 0; Date.now() < t3 + ROOM_BACK_S * 1000 && !(toCy && toAda); n++) {
    if (!toCy) toCy = await say(0, 2, `to Cy ${n}`);
    if (!toAda) toAda = await say(2, 0, `to Ada ${n}`);
  }
  results.roomBackAfterSeconds = toCy && toAda ? Math.round((Date.now() - t2) / 1000) : null;
  check(toCy && toAda, `the room works both ways again within ${ROOM_BACK_S} s (after ${results.roomBackAfterSeconds} s)`);
  check(await until(async () => (await present()) === NAMES.length, 30000), 'all three are in the room again');
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  for (const b of browsers) await b.close().catch(() => {});
  await Promise.all(procs.map((p) => new Promise((done) => { if (p.exitCode !== null || p.signalCode) return done(); p.once('exit', done); p.kill(); setTimeout(done, 10000); })));
  try { sh('down'); } catch { /* nothing to remove */ }
  console.log('RESULTS ' + JSON.stringify(results));
  if (process.env.NETNS_RESULTS) writeFileSync(process.env.NETNS_RESULTS, JSON.stringify({ rate: RATE, delayMs: DELAY, lossPercent: LOSS, outageMs: OUTAGE_MS, ...results }, null, 2));
  if (failed) for (const n of ['Ada', 'Bea', 'Cy', 'relay', 'livekit']) { try { console.log(`--- ${n}.log (last 15 lines)\n` + readFileSync(join(work, n + '.log'), 'utf8').split('\n').slice(-15).join('\n')); } catch { /* none */ } }
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

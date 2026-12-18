// The movie goes down to 30 % of its volume while somebody talks, and comes back up when they stop, in the page of a viewer.
// Bea's microphone is a recording of a voice (tests/fixtures/voice.wav: a few seconds of someone talking, then silence, over
// and over), those of Ada and Cy are silent, so the one who talks is known. The movie is on the call server, so who talks
// comes from the server's speaker detection.
// Needs PEERNEXUS_JAR, a built dist/, ffmpeg on the PATH and LiveKit (docker-compose.livekit-test.yml).
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync, openSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { fileURLToPath } from 'node:url';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19800);
const NAMES = ['Ada', 'Bea', 'Cy'];
const N = NAMES.length;
const PASSWORD = 'duck e2e pw';
const SECRET = 'livekit-test-secret-of-at-least-32-characters';
const work = mkdtempSync(join(tmpdir(), 'peernexus-duck-'));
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
const movie = makeMovie('Quiet.mp4', 'red', h264);

// the microphones: a silent recording for two of them, the voice for Bea
function silentWav(seconds) {
  const rate = 16000, data = Buffer.alloc(rate * 2 * seconds), h = Buffer.alloc(44);
  h.write('RIFF', 0); h.writeUInt32LE(36 + data.length, 4); h.write('WAVEfmt ', 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
  h.writeUInt32LE(rate, 24); h.writeUInt32LE(rate * 2, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write('data', 36); h.writeUInt32LE(data.length, 40);
  return Buffer.concat([h, data]);
}
const silence = join(work, 'silence.wav');
writeFileSync(silence, silentWav(15));
const voice = fileURLToPath(new URL('../tests/fixtures/voice.wav', import.meta.url));
const mics = [silence, voice, silence];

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

const browsers = [];
const pages = [];

try {
  check(await waitFor(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  check(await waitFor('http://127.0.0.1:7880/'), 'the LiveKit server is up');
  for (const d of daemons) check(await waitFor(`http://127.0.0.1:${d.port}/health`), `${d.name}'s daemon is up`);
  const room = await api(daemons[0], 'POST', '/api/rooms', { name: 'Duck', displayName: NAMES[0] });
  for (let i = 1; i < N; i++) for (let a = 0; ; a++) { try { await api(daemons[i], 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i] }); break; } catch (e) { if (a >= 10) throw e; await sleep(1500); } }
  for (let i = 0; i < 60; i++) { const r = await api(daemons[0], 'GET', '/api/rooms'); if (r[0]?.members.filter((m) => m.present).length === N) break; await sleep(500); }

  // one browser for each, because a microphone recording is chosen when the browser starts
  for (const [i, d] of daemons.entries()) {
    const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required', `--use-file-for-fake-audio-capture=${mics[i]}`];
    const browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args }).catch(() => chromium.launch({ channel: 'chrome', headless: true, args })).catch(() => chromium.launch({ headless: true, args }));
    browsers.push(browser);
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1280, height: 1400 } });
    const page = await ctx.newPage();
    page.on('pageerror', (e) => console.log(`  [${d.name}] page error: ${e.message}`));
    await page.addInitScript(([pw]) => { localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); }, [PASSWORD]);
    await page.goto(`http://127.0.0.1:${d.port}/?ws=${d.ws}#/party`);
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
  const live = (p) => p.evaluate(() => { const v = document.querySelector('[data-testid=movie-view]'); return !!v && v.videoWidth > 0 && !v.paused; });
  // a viewer's page fetches the picture only while it is on screen
  check(await until(async () => {
    for (const p of pages.slice(1)) await p.getByTestId('movie-view').scrollIntoViewIfNeeded({ timeout: 2000 }).catch(() => {});
    return (await live(pages[1])) && (await live(pages[2]));
  }, 90000), 'both viewers see the movie playing');

  // watch Cy's movie volume, and whether Bea's tile says she is talking, for two turns of the recording (15 s each)
  await pages[2].evaluate(() => {
    window.__duck = [];
    setInterval(() => {
      const v = document.querySelector('[data-testid=movie-view]');
      const tile = [...document.querySelectorAll('[data-testid=call-tile]')].find((t) => t.dataset.name === 'Bea');
      window.__duck.push([Math.round(performance.now()), v ? Math.round(v.volume * 100) / 100 : null, !!tile && tile.classList.contains('speaking')]);
    }, 100);
  });
  await sleep(48000);
  const samples = await pages[2].evaluate(() => window.__duck);
  const volumes = samples.map((s) => s[1]).filter((v) => v !== null);
  const talking = samples.filter((s) => s[2]).length;
  console.log(`  ${samples.length} samples, Bea's tile said she was talking in ${talking}; lowest volume ${Math.min(...volumes)}, highest ${Math.max(...volumes)}`);
  check(talking > 10, 'the server reports Bea as speaking while her recording talks');
  check(Math.min(...volumes) <= 0.35, `the movie volume drops to about 30 % while she talks (lowest ${Math.min(...volumes)})`);
  // while she is not talking for a good while the volume is back to full
  let backUp = false;
  for (let i = 0; i < samples.length; i++) {
    if (samples[i][1] !== null && samples[i][1] <= 0.35) {
      for (let j = i; j < samples.length; j++) if (samples[j][1] >= 0.95) { backUp = true; break; }
      break;
    }
  }
  check(backUp, 'the volume comes back to full after she stops');
  // the drop follows her talking: when the volume is low, she talked within the last 2.5 seconds
  const low = samples.filter((s) => s[1] !== null && s[1] <= 0.35);
  const followed = low.filter((s) => samples.some((q) => q[2] && s[0] - q[0] >= 0 && s[0] - q[0] <= 2500)).length;
  check(low.length > 0 && followed / low.length > 0.9, `it is low only while she talks or just after (${followed} of ${low.length} low samples)`);
  // and Ada, who sends the movie, is not turned down by her own movie
  const hostVolume = await pages[0].evaluate(() => document.querySelector('[data-testid=host-movie]')?.volume ?? null);
  check(hostVolume === 1, `the host's own copy is not ducked (${hostVolume})`);
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  for (const b of browsers) await b.close().catch(() => {});
  await Promise.all(procs.map((p) => new Promise((done) => { if (p.exitCode !== null || p.signalCode) return done(); p.once('exit', done); p.kill(); setTimeout(done, 10000); })));
  if (failed) for (const n of ['Ada', 'Bea', 'Cy', 'relay']) { try { console.log(`--- ${n}.log (last 15 lines)\n` + readFileSync(join(work, n + '.log'), 'utf8').split('\n').slice(-15).join('\n')); } catch { /* none */ } }
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

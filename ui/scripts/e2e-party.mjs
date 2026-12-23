// The whole path in one test (P6): two engines and a relay, a share, a room, and a real download that streams into a real mpv.
// Ada shares a short video and starts a room; Bea joins; Ada attaches the share to the room. Bea's engine downloads it (from
// Ada, over the share's link, slower than the video plays, so that it is still arriving while it plays) and streams it into
// her mpv while Ada's engine plays it into hers. Ada presses play: the two players must keep in step, the video must play to
// its end on both, and what Bea downloaded must be the file Ada shared, byte for byte.
// Linux (mpv is started through a small script that gives it --vo=null --ao=null, so no screen or sound card is needed).
// Needs PEERNEXUS_JAR, a built dist/, ffmpeg and mpv (E2E_MPV names it when it is not on the PATH).
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync, openSync, readFileSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const mpvPath = process.env.E2E_MPV ?? spawnSync('sh', ['-c', 'command -v mpv'], { encoding: 'utf8' }).stdout.trim();
if (!mpvPath) { console.error('mpv is needed (install it, or set E2E_MPV)'); process.exit(2); }
const BASE = Number(process.env.E2E_PORT ?? 19600);
const SECONDS = Number(process.env.PARTY_SECONDS ?? 30);
const PASSWORD = 'party e2e pw';
const NAMES = ['Ada', 'Bea'];
const work = mkdtempSync(join(tmpdir(), 'peernexus-party-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (name) => openSync(join(work, name + '.log'), 'a');

// the video: SECONDS long, about 100 kB a second, the index at the front so that it can play while it arrives
const shareDir = join(work, 'Ada', 'share');
mkdirSync(shareDir, { recursive: true });
const video = join(shareDir, 'Party.mp4');
{
  const r = spawnSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=25', '-f', 'lavfi', '-i', 'sine=frequency=330:sample_rate=48000', '-t', String(SECONDS),
    '-c:v', 'libx264', '-preset', 'veryfast', '-b:v', '720k', '-maxrate', '800k', '-bufsize', '1600k', '-g', '25', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-b:a', '64k', '-movflags', '+faststart', video], { encoding: 'utf8' });
  if (r.status !== 0) { console.error('ffmpeg could not make the test video:', r.stderr || r.error); process.exit(2); }
}
const size = statSync(video).size;
const sha = (file) => createHash('sha256').update(readFileSync(file)).digest('hex');
const rate = Math.round((size / SECONDS) / 1024); // kB a second the video needs
const LIMIT = Math.max(50, Math.round(rate * 1.4)); // Bea's download is a little faster than the video plays
console.log(`  the video is ${(size / 1048576).toFixed(1)} MB for ${SECONDS} s (${rate} kB/s); Bea's download is limited to ${LIMIT} kB/s`);

// mpv draws and plays to nowhere: settings of its own, which works on every system
const mpvHome = join(work, 'mpv');
mkdirSync(mpvHome, { recursive: true });
writeFileSync(join(mpvHome, 'mpv.conf'), 'vo=null\nao=null\n');

procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
  stdio: ['ignore', log('relay'), log('relay')], env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64' }
}));
const daemons = NAMES.map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'), { recursive: true });
  const config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify({
    port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: true,
    streamPort: port + 2, sharedRoots: [shareDir, join(dir, 'dl')], relays: [`ws://127.0.0.1:${BASE + 92}`], ...(i === 1 ? { maxDownloadKBps: LIMIT } : {})
  }));
  procs.push(spawn('java', ['-Xmx300m', '-XX:+UseSerialGC', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], {
    stdio: ['ignore', log(name), log(name)], env: { ...process.env, PEERNEXUS_MPV: mpvPath, MPV_HOME: mpvHome }
  }));
  return { name, port, dir, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };
});
async function api(d, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${d.port}${path}`, { method, headers: { Authorization: d.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(60000) });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitFor(url) { for (let i = 0; i < 120; i++) { try { if ((await fetch(url)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }
async function until(fn, ms, step = 400) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return true; await sleep(step); } return false; }

const [ada, bea] = daemons;
try {
  check(await waitFor(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  for (const d of daemons) check(await waitFor(`http://127.0.0.1:${d.port}/health`), `${d.name}'s engine is up`);

  const share = await api(ada, 'POST', '/api/shares', { path: video });
  check(typeof share.link === 'string' && share.link.startsWith('peernexus://'), `Ada's share has a link (${String(share.link).slice(0, 40)}...)`);
  const room = await api(ada, 'POST', '/api/rooms', { name: 'Party', displayName: 'Ada' });
  for (let a = 0; ; a++) { try { await api(bea, 'POST', '/api/rooms/join', { link: room.link, displayName: 'Bea' }); break; } catch (e) { if (a >= 10) throw e; await sleep(1500); } }
  check(await until(async () => ((await api(ada, 'GET', '/api/rooms'))[0]?.members.filter((m) => m.present).length ?? 0) === 2, 30000), 'both are in the room');

  // a member's page opens the room's watch panel as soon as it is in the room (that is what makes its party): before the host attaches
  for (const d of daemons) await api(d, 'GET', `/api/rooms/${room.id}/watch`);
  check(await until(async () => (await api(bea, 'GET', `/api/rooms/${room.id}/watch`)).synced === true, 30000), 'Bea\'s clock is in step with the host\'s');
  await api(ada, 'POST', `/api/rooms/${room.id}/watch`, { locator: share.link, file: 0, title: 'Party' });
  const player = (d) => api(d, 'GET', '/api/player');
  const loaded = async (d) => { const p = await player(d); return ['paused', 'playing', 'buffering'].includes(p.state) && p.durationMs > 0; };
  check(await until(async () => (await loaded(ada)) && (await loaded(bea)), Number(process.env.PARTY_OPEN_MS ?? 120000), 500), 'both engines opened the video in mpv, paused at the start');
  if (failed) for (const d of daemons) console.log(`  ${d.name}: player ${JSON.stringify(await player(d)).slice(0, 300)}; torrents ${JSON.stringify(await api(d, 'GET', '/api/torrents')).slice(0, 400)}; watch ${JSON.stringify(await api(d, 'GET', `/api/rooms/${room.id}/watch`)).slice(0, 200)}`);
  const p0 = await player(bea);
  console.log(`  Bea's player: ${p0.state}, ${p0.backend}, duration ${p0.durationMs} ms, downloaded ranges ${JSON.stringify(p0.downloaded).slice(0, 80)}`);
  check(Math.abs(p0.durationMs - SECONDS * 1000) < 1500, `the duration is the video's (${p0.durationMs} ms)`);

  // play: sample both players every 250 ms until they have both ended
  const samples = [];
  let ended = false;
  const startedAt = Date.now();
  await api(ada, 'POST', `/api/rooms/${room.id}/watch/play`);
  while (Date.now() - startedAt < (SECONDS + 90) * 1000 && !ended) {
    const t = Date.now();
    const [a, b] = await Promise.all([player(ada), player(bea)]);
    samples.push({ t: t - startedAt, a: a.positionMs, b: b.positionMs, as: a.state, bs: b.state, bb: b.buffering });
    ended = a.state === 'ended' && b.state === 'ended';
    await sleep(250);
  }
  check(ended, `the video played to its end on both (after ${Math.round((Date.now() - startedAt) / 1000)} s)`);
  const last = samples.at(-1);
  console.log(`  last sample: Ada ${last.as} ${last.a} ms, Bea ${last.bs} ${last.b} ms`);
  check(samples.some((s) => s.as === 'playing' && s.bs === 'playing'), 'both were playing at the same time');
  // sync: while both play, how far apart are the two positions (each is read within a few milliseconds of the other)
  const both = samples.filter((s) => s.as === 'playing' && s.bs === 'playing' && s.a > 2000 && !s.bb);
  const skews = both.map((s) => Math.abs(s.a - s.b)).sort((x, y) => x - y);
  const p95 = skews.length ? skews[Math.floor(skews.length * 0.95)] : null;
  console.log(`  ${both.length} samples with both playing, skew median ${skews[Math.floor(skews.length / 2)]} ms, 95th percentile ${p95} ms, largest ${skews.at(-1)} ms`);
  check(both.length >= 10 && p95 !== null && p95 <= 1000, `the two players stay in step (95th percentile of the difference ${p95} ms, at most 1000)`);
  console.log(`  Bea waited for data in ${samples.filter((s) => s.bb).length} of ${samples.length} samples`);

  // the download completed, and is the file that was shared
  const torrents = await api(bea, 'GET', '/api/torrents');
  const mine = (Array.isArray(torrents) ? torrents : torrents.torrents ?? [])[0];
  console.log(`  Bea's torrent: ${JSON.stringify(mine).slice(0, 220)}`);
  const got = join(bea.dir, 'dl', 'Party.mp4');
  check(await until(async () => existsSync(got) && statSync(got).size === size, 60000), `Bea's copy has the size of the video (${existsSync(got) ? statSync(got).size : 'missing'} of ${size})`);
  check(existsSync(got) && sha(got) === sha(video), 'Bea\'s copy is the file Ada shared, byte for byte (SHA-256)');
  const snap = await api(bea, 'GET', `/api/rooms/${room.id}/watch`);
  check(snap.synced === true, `Bea's clock is in step with the room's (offset ${snap.clockOffsetMs} ms)`);
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  await Promise.all(procs.map((p) => new Promise((done) => { if (p.exitCode !== null || p.signalCode) return done(); p.once('exit', done); p.kill(); setTimeout(done, 10000); })));
  if (failed) for (const n of ['Ada', 'Bea', 'relay']) { try { console.log(`--- ${n}.log (last 25 lines)\n` + readFileSync(join(work, n + '.log'), 'utf8').split('\n').slice(-25).join('\n')); } catch { /* none */ } }
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

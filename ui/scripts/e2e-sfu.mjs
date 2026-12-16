// A call that outgrows the mesh: 6 people, each with their own daemon and headless Chromium (fake camera and microphone),
// a relay on the loopback that mints LiveKit tokens, and a LiveKit server (Docker, deploy/relay/docker-compose.livekit-test.yml).
// The first four are on direct connections; when the fifth and sixth join, everyone moves to the server without
// anyone's video going away for long, each browser sends the camera in several sizes (simulcast), and with a page size
// of 3 the members are shown in pages. Needs PEERNEXUS_JAR and a built dist/.
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const N = Number(process.env.PARTICIPANTS ?? 6);
const BASE = Number(process.env.E2E_PORT ?? 19300);
const NAMES = ['Ada', 'Bea', 'Cy', 'Dee', 'Eli', 'Fay', 'Gus', 'Hal'].slice(0, N);
const PASSWORD = 'sfu e2e pw';
const SECRET = 'livekit-test-secret-of-at-least-32-characters';
const work = mkdtempSync(join(tmpdir(), 'peernexus-sfu-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

procs.push(spawn('java', ['-Xmx200m', '-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)], {
  stdio: 'ignore', env: { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64', PEERNEXUS_RELAY_LIVE_KIT_URL: 'ws://127.0.0.1:7880', PEERNEXUS_RELAY_LIVE_KIT_KEY: 'peernexus', PEERNEXUS_RELAY_LIVE_KIT_SECRET: SECRET }
}));
const daemons = NAMES.map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'));
  const config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: [`ws://127.0.0.1:${BASE + 92}`] }));
  procs.push(spawn('java', ['-Xmx160m', '-XX:+UseSerialGC', '-jar', jar, 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], { stdio: 'ignore' }));
  return { name, port, ws: port + 1, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };
});
async function api(d, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${d.port}${path}`, { method, headers: { Authorization: d.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitFor(url, headers) { for (let i = 0; i < 120; i++) { try { if ((await fetch(url, { headers })).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }

let browser;
try {
  check(await waitFor(`http://127.0.0.1:${BASE + 91}/healthz`), 'the relay is up');
  check(await waitFor('http://127.0.0.1:7880/'), 'the LiveKit server is up');
  for (const d of daemons) check(await waitFor(`http://127.0.0.1:${d.port}/health`), `${d.name}'s daemon is up`);
  const room = await api(daemons[0], 'POST', '/api/rooms', { name: 'Big night', displayName: NAMES[0] });
  for (let i = 1; i < N; i++) {
    for (let attempt = 0; ; attempt++) {
      try { await api(daemons[i], 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i] }); break; }
      catch (e) { if (attempt >= 10) throw e; await sleep(1500); }
    }
  }
  for (let i = 0; i < 60; i++) { const r = await api(daemons[0], 'GET', '/api/rooms'); if (r[0]?.members.filter((m) => m.present).length === N) break; await sleep(500); }
  const sfu = await api(daemons[1], 'GET', `/api/rooms/${room.id}/sfu`);
  check(sfu.sfu?.url === 'ws://127.0.0.1:7880' && String(sfu.sfu?.token).split('.').length === 3, 'the engine gets a LiveKit address and token from the relay');

  // a steady voice-like tone for every fake microphone (the built-in fake only beeps now and then)
  const wav = join(work, 'tone.wav');
  { const rate = 48000, seconds = 4, n = rate * seconds, data = Buffer.alloc(n * 2);
    for (let i = 0; i < n; i++) data.writeInt16LE(Math.round(9000 * Math.sin(2 * Math.PI * 440 * i / rate) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 3 * i / rate))), i * 2);
    const head = Buffer.alloc(44); head.write('RIFF', 0); head.writeUInt32LE(36 + data.length, 4); head.write('WAVEfmt ', 8); head.writeUInt32LE(16, 16); head.writeUInt16LE(1, 20); head.writeUInt16LE(1, 22);
    head.writeUInt32LE(rate, 24); head.writeUInt32LE(rate * 2, 28); head.writeUInt16LE(2, 32); head.writeUInt16LE(16, 34); head.write('data', 36); head.writeUInt32LE(data.length, 40);
    writeFileSync(wav, Buffer.concat([head, data])); }
  const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', `--use-file-for-fake-audio-capture=${wav}`, '--autoplay-policy=no-user-gesture-required'];
  browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args }).catch(() => chromium.launch({ channel: 'chrome', headless: true, args }));
  const pages = [];
  for (const d of daemons) {
    const ctx = await browser.newContext({ permissions: ['camera', 'microphone'], viewport: { width: 1280, height: 2600 } });
    const page = await ctx.newPage();
    page.on('console', (m) => { if (['error', 'warning'].includes(m.type()) && !/404|STUN|TURN|701/.test(m.text())) console.log(`  [${d.name}] console ${m.type()}: ${m.text()}`); });
    page.on('pageerror', (e) => console.log(`  [${d.name}] page error: ${e.message}`));
    await page.addInitScript(([pw]) => {
      localStorage.setItem('peernexus.setup', '1'); sessionStorage.setItem('peernexus.pw', pw); localStorage.setItem('peernexus.callPageSize', '3');
      // keep every connection the page makes, so that its statistics can be read
      const Original = window.RTCPeerConnection; window.__pcs = [];
      window.RTCPeerConnection = function (...a) { const pc = new Original(...a); window.__pcs.push(pc); return pc; };
      window.RTCPeerConnection.prototype = Original.prototype;
      // how long, at the longest, was nobody else on screen with live video (a gap in what the person sees)
      window.__gap = { max: 0, since: 0, started: false };
      setInterval(() => {
        const tiles = [...document.querySelectorAll('[data-testid=call-tile]')].filter((t) => !/\(you\)/.test(t.innerText));
        const live = tiles.some((t) => { const v = t.querySelector('video'); return v && v.videoWidth > 0 && !v.paused; });
        const g = window.__gap, now = performance.now();
        if (live) { g.started = true; if (g.since) { g.max = Math.max(g.max, now - g.since); g.since = 0; } } else if (g.started && !g.since) g.since = now;
      }, 50);
    }, [PASSWORD]);
    await page.goto(`http://127.0.0.1:${d.port}/?ws=${d.ws}#/party`);
    await page.getByLabel('Engine password').fill(PASSWORD).then(() => page.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
    await page.getByTestId('join-call').waitFor({ timeout: 30000 });
    pages.push(page);
  }
  const mode = (p) => p.evaluate(() => { const e = document.querySelector('[data-testid=call-mode]'); return e ? `${e.dataset.mode}:${e.dataset.count}` : ''; });
  const liveTiles = (p) => p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].filter((t) => !/\(you\)/.test(t.innerText)).map((t) => { const v = t.querySelector('video'); return { name: t.dataset.name, live: !!v && v.videoWidth > 0 && !v.paused }; }));
  async function until(fn, ms, step = 500) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return true; await sleep(step); } return false; }

  // four join: direct connections
  for (let i = 0; i < 4; i++) await pages[i].getByTestId('join-call').click();
  check(await until(async () => (await Promise.all(pages.slice(0, 4).map(async (p) => { const m = await mode(p); const t = await liveTiles(p); return m === 'mesh:4' && t.length === 3 && t.every((x) => x.live); }))).every(Boolean), 60000), 'four people are on direct connections and all see each other');

  // the fifth joins: everyone moves to the server
  const t0 = Date.now();
  await pages[4].getByTestId('join-call').click();
  check(await until(async () => (await Promise.all(pages.slice(0, 5).map(async (p) => (await mode(p)) === 'sfu:5'))).every(Boolean), 60000), `with five people everyone moves to the call server (${Math.round((Date.now() - t0) / 100) / 10} s)`);
  if (N >= 6) { await pages[5].getByTestId('join-call').click(); }
  const total = Math.min(N, 6);
  check(await until(async () => (await Promise.all(pages.slice(0, total).map(async (p) => (await mode(p)) === `sfu:${total}`))).every(Boolean), 60000), `all ${total} are on the call server`);

  // with a page size of 3 each sees the first page live, then the second
  const live = (p, n) => liveTiles(p).then((t) => t.length === n && t.every((x) => x.live));
  const firstPageLive = await until(async () => (await Promise.all(pages.slice(0, total).map((p) => live(p, 3)))).every(Boolean), 60000);
  if (!firstPageLive) console.log('  Ada report', JSON.stringify(await pages[0].evaluate(() => window.__calls.report())));
  if (!firstPageLive) for (const [i, p] of pages.slice(0, 2).entries()) console.log(`  ${NAMES[i]} sees`, JSON.stringify(await p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => { const v = t.querySelector('video'); return { n: t.dataset.name, cam: t.dataset.cameraOff, cls: v?.className, w: v?.videoWidth, paused: v?.paused, rs: v?.readyState, tracks: v?.srcObject?.getTracks?.().map((x) => x.readyState + ':' + x.muted) }; }))));
  check(firstPageLive, 'every browser shows the first page (3 members) with live video');
  check((await pages[0].getByTestId('page-label').innerText()) === `Page 1 of ${Math.ceil((total - 1) / 3)}`, 'the page label says how many pages there are');
  await pages[0].getByTestId('page-next').click();
  check(await until(() => live(pages[0], total - 1 - 3), 30000), `the second page shows the other ${total - 1 - 3} with live video (fetched when the page is shown)`);
  await pages[0].getByTestId('page-prev').click();
  check(await until(() => live(pages[0], 3), 30000), 'back on the first page the video is live again');

  // simulcast: what each browser sends is several sizes of the camera
  const rids = await pages[1].evaluate(async () => {
    const found = new Set(); let widths = [];
    for (const pc of window.__pcs) { const stats = await pc.getStats(); stats.forEach((s) => { if (s.type === 'outbound-rtp' && s.kind === 'video') { found.add(s.rid ?? '-'); widths.push(s.frameWidth); } }); }
    return { rids: [...found], widths };
  });
  check(rids.rids.filter((r) => r !== '-').length >= 2, `the camera is sent in ${rids.rids.filter((r) => r !== '-').length} sizes (rids ${rids.rids.join(', ')}; widths ${rids.widths.join(', ')})`);

  // the size the receiver gets follows the size of the tile
  const received = await pages[2].evaluate(async () => {
    const widths = [];
    for (const pc of window.__pcs) { const stats = await pc.getStats(); stats.forEach((s) => { if (s.type === 'inbound-rtp' && s.kind === 'video' && s.frameWidth) widths.push(s.frameWidth); }); }
    return widths;
  });
  console.log(`  frame widths received by ${NAMES[2]} for small tiles: ${received.join(', ')}`);
  check(received.length > 0 && Math.max(...received) <= 640, 'small tiles get a small layer, not the full-size video');

  // the server says who is speaking (the fake microphone makes a tone), and the page shows it
  check(await until(async () => (await Promise.all(pages.slice(0, total).map((p) => p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].some((t) => !/\(you\)/.test(t.innerText) && t.dataset.speaking === 'true'))))).some(Boolean), 40000, 300), 'someone is shown as speaking (active speaker from the server)');

  // mute and chat still work in a call on the server
  await pages[0].getByTestId('toggle-mic').click();
  let seen = true;
  for (let i = 1; i < total; i++) {
    seen = seen && await until(() => pages[i].evaluate((n) => { const t = [...document.querySelectorAll('[data-testid=call-tile]')].find((x) => x.dataset.name === n); return !t || t.dataset.muted === 'true'; }, NAMES[0]), 15000, 300);
  }
  check(seen, 'mute is carried to everyone (or the tile is on another page)');
  await pages[1].getByRole('textbox', { name: 'Message' }).fill('hello big room');
  await pages[1].getByRole('textbox', { name: 'Message' }).press('Enter');
  let chatOk = true;
  for (let i = 0; i < total; i++) chatOk = chatOk && await pages[i].getByText('hello big room').first().waitFor({ timeout: 15000 }).then(() => true, () => false);
  check(chatOk, 'chat reaches everyone while the call runs on the server');

  // someone leaves and the call falls back to direct connections once it is small again
  for (let i = total - 1; i >= 3; i--) await pages[i].getByTestId('leave-call').click();
  check(await until(async () => (await Promise.all(pages.slice(0, 3).map(async (p) => (await mode(p)) === 'mesh:3'))).every(Boolean), 60000), 'with three left the call returns to direct connections');
  const backLive = await until(async () => (await Promise.all(pages.slice(0, 3).map((p) => live(p, 2)))).every(Boolean), 60000);
  if (!backLive) for (const [i, p] of pages.slice(0, 3).entries()) console.log(`  ${NAMES[i]} sees`, JSON.stringify(await p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => { const v = t.querySelector('video'); return { n: t.dataset.name, w: v?.videoWidth, paused: v?.paused, rs: v?.readyState, tracks: v?.srcObject?.getTracks?.().map((x) => x.kind + ':' + x.readyState + ':' + x.muted) }; }))));
  check(backLive, 'and the three see each other live again');

  const gaps = await Promise.all(pages.slice(0, 4).map((p) => p.evaluate(() => Math.round(window.__gap.max))));
  console.log(`  longest time without any live video of others, per browser (ms): ${gaps.join(', ')}`);
  check(Math.max(...gaps) < 3000, `nobody was without live video of the others for long during the moves (${Math.max(...gaps)} ms at most)`);
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  await browser?.close().catch(() => {});
  for (const p of procs) p.kill();
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

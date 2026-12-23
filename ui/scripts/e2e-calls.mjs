// A call between 3 or 4 people, each with their own daemon and their own headless Chromium with a fake camera and
// microphone, meeting through a relay on the loopback. Checks that everyone sees everyone, that mute and camera-off are
// seen by the others, that chat arrives, and that someone leaving disappears from the others' screens.
// LOCAL_PARTY=1 uses automatic hosting. LOCAL_MOVIE can name an MP4 to share.
// Needs PEERNEXUS_JAR (or PEERNEXUS_ENGINE for local parties) and a built dist/. PARTICIPANTS (3 or 4, default 3). With TURN_ONLY=1 every browser is limited to
// relayed candidates and the room's relay is given a TURN server (E2E_TURN_URL, E2E_TURN_SECRET): see docs/bench.
import { spawn } from 'node:child_process';
import { copyFileSync, mkdtempSync, mkdirSync, writeFileSync, existsSync, openSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { launchBrowser, mediaPermissions, browserName, patience } from './browsers.mjs';
import { root } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
const engine = process.env.PEERNEXUS_ENGINE;
if (engine && !existsSync(engine)) { console.error('PEERNEXUS_ENGINE must name the executable'); process.exit(2); }
if ((!engine || process.env.LOCAL_PARTY !== '1') && (!jar || !existsSync(jar))) {
  console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2);
}
const N = Number(process.env.PARTICIPANTS ?? 3);
const BASE = Number(process.env.E2E_PORT ?? 19100);
const LOCAL_PARTY = process.env.LOCAL_PARTY === '1';
const TURN_ONLY = process.env.TURN_ONLY === '1';
const NAMES = ['Ada', 'Bea', 'Cy', 'Dee'].slice(0, N);
const PASSWORD = 'calls e2e pw';
const work = mkdtempSync(join(tmpdir(), 'peernexus-calls-'));
const procs = [];
let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const relayArgs = ['-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(BASE + 90), '--udp-port', String(BASE + 90), '--http-port', String(BASE + 91), '--ws-port', String(BASE + 92)];
const relayEnv = { ...process.env, PEERNEXUS_RELAY_REGISTRATIONS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_CONNECTS_PER_IP_PER_MINUTE: '0', PEERNEXUS_RELAY_MAX_SESSIONS_PER_NODE: '64' };
if (TURN_ONLY) { relayEnv.PEERNEXUS_RELAY_TURN_URLS = process.env.E2E_TURN_URL; relayEnv.PEERNEXUS_RELAY_TURN_SECRET = process.env.E2E_TURN_SECRET; }
if (!LOCAL_PARTY) procs.push(spawn('java', relayArgs, { stdio: 'ignore', env: relayEnv }));

const daemons = NAMES.map((name, i) => {
  const port = BASE + i * 10, dir = join(work, name);
  mkdirSync(join(dir, 'state'), { recursive: true }); mkdirSync(join(dir, 'dl'));
  const config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify({ port: port + 5, listenAddress: '127.0.0.1', stateDirectory: join(dir, 'state'), downloadDirectory: join(dir, 'dl'), dhtEnabled: false, upnpEnabled: false, autoStart: false, streamPort: port + 2, sharedRoots: [dir], relays: LOCAL_PARTY ? [] : [`ws://127.0.0.1:${BASE + 92}`] }));
  const p = spawn(engine || 'java', [...(engine ? [] : ['-jar', jar]), 'serve', '--config', config, '--port', String(port), '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', join(root, 'dist')], { stdio: ['ignore', openSync(join(dir, 'daemon.log'), 'a'), openSync(join(dir, 'daemon.log'), 'a')] });
  procs.push(p);
  return { name, dir, port, ws: port + 1, auth: 'Basic ' + Buffer.from(`admin:${PASSWORD}`).toString('base64') };
});

async function api(d, method, path, body) {
  const res = await fetch(`http://127.0.0.1:${d.port}${path}`, { method, headers: { Authorization: d.auth, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const json = await res.json();
  if (!json.success) throw new Error(`${path}: ${json.error ?? res.status}`);
  return json.data ?? json;
}
async function waitUntil(test, ms = 15000) { const end = Date.now() + ms; while (Date.now() < end) { if (await test()) return true; await sleep(300); } return false; }
async function waitRelay() { for (let i = 0; i < 120; i++) { try { if ((await fetch(`http://127.0.0.1:${BASE + 91}/healthz`)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } return false; }
async function waitUp(d) { for (let i = 0; i < 120; i++) { try { if ((await fetch(`http://127.0.0.1:${d.port}/health`)).status === 200) return true; } catch { /* not yet */ } await sleep(500); } try { console.error(`--- ${d.name}'s daemon.log (last 40 lines)\n` + readFileSync(join(d.dir, 'daemon.log'), 'utf8').split('\n').slice(-40).join('\n')); } catch { /* no log */ } return false; }

let browser; // the first one; WebKit gets one browser for each participant (see below)
const browsers = [];
try {
  if (!LOCAL_PARTY) check(await waitRelay(), 'the relay is up');
  for (const d of daemons) check(await waitUp(d), `${d.name}'s daemon is up`);
  const room = await api(daemons[0], 'POST', '/api/rooms', { name: 'Call night', displayName: NAMES[0], autoHost: true });
  if (LOCAL_PARTY) check(room.localParty && room.link.startsWith('peernexus://room/'), 'automatic LAN party with a private app link');
  for (let i = 1; i < N; i++) {
    // the relay link of a daemon that has only just started can take a moment; joining is retried like a person would
    for (let attempt = 0; ; attempt++) {
      try { await api(daemons[i], 'POST', '/api/rooms/join', { link: room.link, displayName: NAMES[i], useInviteRelay: true }); break; }
      catch (e) { if (attempt >= 10) throw e; console.log(`  ${NAMES[i]} could not join yet (${e.message}); trying again`); await sleep(1500); }
    }
  }
  for (let i = 0; i < 40; i++) { const r = await api(daemons[0], 'GET', '/api/rooms'); if (r[0]?.members.filter((m) => m.present).length === N) break; await sleep(500); }
  check((await api(daemons[0], 'GET', '/api/rooms'))[0].members.filter((m) => m.present).length === N, `all ${N} are in the room`);

  if (TURN_ONLY) {
    const ice = await api(daemons[1], 'GET', `/api/rooms/${room.id}/ice`);
    check(ice.iceServers.length === 1 && ice.iceServers[0].urls.includes(process.env.E2E_TURN_URL), 'the engine hands the page the TURN server of the room\'s relay');
  }
  browser = await launchBrowser();
  console.log(`browser: ${browserName}`);
  const pages = [];
  for (const d of daemons) {
    // a WebKit page that crashes takes the whole browser with it, so each participant has a browser of their own there
    const own = pages.length === 0 || browserName !== 'webkit' ? browser : await launchBrowser();
    if (own !== browser) browsers.push(own);
    const ctx = await own.newContext({ permissions: mediaPermissions(), viewport: { width: 1280, height: 900 } });
    const page = await ctx.newPage();
    if (process.env.DEBUG_CALLS) page.on('response', (res) => {
      if (res.status() >= 400) console.log(`  [${d.name}] HTTP ${res.status()} ${new URL(res.url()).pathname}`);
    });
    page.on('crash', () => console.log(`  [${d.name}] the page crashed`));
    own.on('disconnected', () => console.log(`  [${d.name}] the browser went away`));
    page.on('console', (m) => {
      if (['error', 'warning'].includes(m.type()) || (process.env.DEBUG_CALLS && m.type() === 'debug')) {
        const url = m.location().url;
        const path = process.env.DEBUG_CALLS && URL.canParse(url) ? new URL(url).pathname : '';
        console.log(`  [${d.name}] console ${m.type()} ${path}: ${m.text()}`);
      }
    });
    page.on('pageerror', (e) => console.log(`  [${d.name}] page error: ${e.message}`));
    await page.addInitScript(([pw, relayOnly]) => { localStorage.setItem('peernexus.setup', '1'); if (relayOnly) localStorage.setItem('peernexus.callRelayOnly', '1'); sessionStorage.setItem('peernexus.pw', pw); }, [PASSWORD, TURN_ONLY]);
    // every camera and microphone track the page is given, to see that each one is given back
    await page.addInitScript(() => {
      window.devices = [];
      const ask = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      navigator.mediaDevices.getUserMedia = async (what) => { const stream = await ask(what); window.devices.push(...stream.getTracks()); return stream; };
    });
    await page.goto(`http://127.0.0.1:${d.port}/?ws=${d.ws}#/party`);
    await page.getByLabel('Engine password').fill(PASSWORD, { timeout: 1500 }).then(() => page.getByRole('button', { name: 'Unlock' }).click()).catch(() => {});
    await page.getByTestId('join-call').waitFor({ timeout: 30000 });
    pages.push(page);
  }
  check(true, 'every browser shows the room with a Join the call button');
  // one after the other, each in front: Firefox keeps the camera request of a window that is not in front waiting
  for (const page of pages) {
    await page.bringToFront();
    await page.getByTestId('join-call').click();
    await page.locator('[data-testid=call-tile]').first().waitFor({ timeout: 30000 }).catch(() => {});
  }

  // everyone sees N-1 other tiles with live video (a video element with a playing stream of non-zero size)
  async function allSeeAll(label) {
    const deadline = Date.now() + 60000; let last = '';
    while (Date.now() < deadline) {
      const states = await Promise.all(pages.map((p) => p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => { const v = t.querySelector('video'); return { name: t.dataset.name, playing: !!v && v.videoWidth > 0 && !v.paused }; }))));
      last = JSON.stringify(states.map((s) => s.map((t) => `${t.name}:${t.playing}`)));
      if (states.every((s) => s.length === N && s.filter((t) => t.playing).length >= N)) return true;
      await sleep(500);
    }
    console.log('  last state', last);
    for (const [i, pg] of pages.entries()) console.log(`  ${NAMES[i]} tiles:`, JSON.stringify(await pg.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => t.innerText.replace(/\s+/g, ' ') + ' | ' + t.dataset.detail))));
    console.log('  panel:', (await pages[0].locator('[data-testid=join-call]').count()) ? await pages[0].locator('.panel, section').first().innerText().catch(() => '') : 'joined');
    return false;
  }
  check(await allSeeAll('video'), `everyone sees everyone's live video (${N} people)`);

  if (TURN_ONLY) {
    // every connection must be using the TURN server, and the page must say so once it has measured it
    let allRelayed = false;
    for (let i = 0; i < 40 && !allRelayed; i++) {
      const routes = await Promise.all(pages.map((p) => p.evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => t.dataset.route).filter((r) => r !== undefined && r !== ''))));
      allRelayed = routes.every((r) => r.length === N - 1 && r.every((x) => x === 'relay'));
      if (!allRelayed) await sleep(1000);
    }
    check(allRelayed, 'every connection goes through the TURN server (relay candidates only)');
  }

  if (LOCAL_PARTY && process.env.LOCAL_MOVIE) {
    const movie = join(daemons[0].dir, 'dl', 'sample.mp4');
    copyFileSync(process.env.LOCAL_MOVIE, movie);
    await pages[0].getByTestId('movie-path').fill(movie);
    await pages[0].getByTestId('movie-share').click();
    for (const viewer of pages.slice(1)) {
      const live = await waitUntil(() => viewer.evaluate(() => {
        const video = document.querySelector('[data-testid=movie-view]');
        return video && video.currentTime > 0.2 && video.videoWidth === 320 &&
          video.srcObject?.getAudioTracks().some(t => !t.muted && t.readyState === 'live');
      }), 30000);
      check(live, 'viewer plays direct movie video and receives its audio track');
      if (!live) console.log('movie status', await pages[0].locator('[role=alert]').allTextContents());
    }
    await pages[0].getByTestId('movie-stop').click({ timeout: 5000 });
    check(await waitUntil(() => pages[1].getByTestId('movie-view').count().then(n => n === 0)),
      'stopping the movie leaves the call running');
  }

  // mute and camera off are seen by the others
  await pages[0].getByTestId('toggle-mic').click();
  await pages[0].getByTestId('toggle-camera').click();
  let seen = true;
  for (let i = 1; i < N; i++) {
    const tile = pages[i].locator(`[data-testid=call-tile][data-name="${NAMES[0]}"]`);
    seen = seen && await tile.locator('[data-testid=flag-muted]').waitFor({ timeout: 15000 }).then(() => true, () => false);
    seen = seen && await tile.locator('[data-testid=flag-camera-off]').waitFor({ timeout: 15000 }).then(() => true, () => false);
  }
  check(seen, `${NAMES[0]}'s mute and camera-off show on everyone else's screen`);

  // chat still arrives while the call runs
  await pages[1].getByRole('textbox', { name: 'Message' }).fill('hello from ' + NAMES[1]);
  await pages[1].getByRole('textbox', { name: 'Message' }).press('Enter');
  await sleep(2000);
  let chatOk = true;
  for (let i = 0; i < N; i++) {
    const got = await pages[i].getByText('hello from ' + NAMES[1]).first().waitFor({ timeout: 15000 }).then(() => true, () => false);
    if (!got) console.log(`  ${NAMES[i]} never saw the message; the chat list says:`, JSON.stringify(await pages[i].locator('ul.chat').innerText().catch(() => '(no list)')));
    chatOk = chatOk && got;
  }
  check(chatOk, 'chat reaches everyone during the call');

  // the last one leaves the call: the others lose that tile, the rest stay
  // E2E_CALLS_UNTIL=chat stops here (WebKit on a CI runner: the page of the host stops
  // answering when someone leaves; the whole test passes in WebKit on a computer of one's own)
  if (process.env.E2E_CALLS_UNTIL === 'chat') {
    console.log('  stopping after the chat on purpose (E2E_CALLS_UNTIL=chat)');
  } else {
  // WebKit on a busy runner never finds the button "stable" or attached for long (the tiles around it are laid out all
  // the time): there it is found and clicked in the same turn of the page
  const within = (promise, ms = 10000) => Promise.race([promise, new Promise((r) => setTimeout(() => r('(the window does not answer)'), ms))]);
  const leave = pages[N - 1].getByTestId('leave-call');
  if (browserName === 'chromium') await leave.click({ timeout: 30000 });
  else {
    // (the click is made after this call has returned: leaving closes every connection, which can keep a WebKit page busy
    // for a long time on a runner, and the others only need the goodbye that goes out first)
    await pages[N - 1].waitForFunction(() => { const b = document.querySelector('[data-testid=leave-call]'); if (!b) return false; setTimeout(() => b.click(), 0); return true; }, undefined, { timeout: 30000 * patience, polling: 100 }).catch(async (e) => {
      console.log(`  no leave button on ${NAMES[N - 1]}'s page:`, e.message.split('\n')[0], JSON.stringify(await within(pages[N - 1].evaluate(() => ({ url: location.href.replace(/#.*/, ''), ids: [...document.querySelectorAll('[data-testid]')].map((x) => x.dataset.testid).slice(0, 60), text: document.body.innerText.slice(0, 400) })).catch((x) => String(x)))));
    });
  }
  let gone = true;
  for (let i = 0; i < N - 1; i++) gone = gone && await pages[i].waitForFunction((n) => ![...document.querySelectorAll('[data-testid=call-tile]')].some((t) => t.dataset.name === n), NAMES[N - 1], { timeout: 15000 * patience, polling: 250 }).then(() => true, () => false);
  if (!gone) {
    for (let i = 0; i < N; i++) console.log(`  ${NAMES[i]} shows the tiles:`, JSON.stringify(await within(pages[i].evaluate(() => [...document.querySelectorAll('[data-testid=call-tile]')].map((t) => t.dataset.name)).catch((e) => String(e)))));
  }
  check(gone, `${NAMES[N - 1]} disappears from the others after leaving the call`);
  const devices = (page) => page.evaluate(() => ({ used: window.devices.length, live: window.devices.filter((t) => t.readyState === 'live').length }));
  if (browserName === 'chromium') {
    check(await waitUntil(async () => { const d = await devices(pages[N - 1]); return d.used >= 2 && d.live === 0; }), `${NAMES[N - 1]}'s camera and microphone are given back after leaving`);
    check((await devices(pages[0])).live >= 2, `${NAMES[0]}'s are still in use`);
  }

  // the host's powers: ask someone to mute, lock the room, remove someone
  if (!TURN_ONLY) {
    const bea = pages[0].locator('.tile', { hasText: NAMES[1] });
    await bea.getByTestId('ask-mute').click();
    check(await pages[1].getByTestId('muted-by-host').waitFor({ timeout: 15000 }).then(() => true, () => false), `${NAMES[1]} is told the host asked for a mute`);
    check(await pages[0].locator(`[data-testid=call-tile][data-name="${NAMES[1]}"] [data-testid=flag-muted]`).waitFor({ timeout: 15000 }).then(() => true, () => false), `and ${NAMES[1]}'s microphone shows as off to the host`);
    check(await pages[1].getByTestId('toggle-mic').getAttribute('aria-pressed') === 'true', `${NAMES[1]} can unmute again (the button is there, nothing is forced)`);
    check(await pages[1].getByTestId('ask-mute').count() === 0 && await pages[1].getByTestId('lock-room').count() === 0, 'a guest has no moderation buttons');

    // letting one person control playback, and taking it back
    const controls = (page) => api(daemons[page], 'GET', `/api/rooms/${room.id}/watch`).then((w) => w.canControl === true, () => false);
    check(!(await controls(1)), `${NAMES[1]} cannot control playback before the host allows it`);
    await bea.getByTestId('toggle-control').click();
    check(await bea.getByText('controls playback').waitFor({ timeout: 15000 }).then(() => true, () => false), `the host's list says ${NAMES[1]} controls playback`);
    check(await waitUntil(() => controls(1)), `${NAMES[1]}'s engine reports it may control playback`);
    check(!(await controls(2)), `${NAMES[2]} still may not`);
    await bea.getByTestId('toggle-control').click();
    check(await bea.getByText('controls playback').waitFor({ state: 'detached', timeout: 15000 }).then(() => true, () => false), 'taking control back clears the label');
    check(await waitUntil(async () => !(await controls(1))), `${NAMES[1]}'s engine reports it may not any more`);

    // the queue: a guest suggests, both vote, the host removes
    const item = (page) => page.getByTestId('queue-item').filter({ hasText: 'Night film' });
    await pages[1].getByTestId('queue-link').fill('magnet:?xt=urn:btih:' + '1'.repeat(40));
    await pages[1].getByTestId('queue-title').fill('Night film');
    await pages[1].getByTestId('queue-add').click();
    check(await item(pages[0]).getByText(`suggested by ${NAMES[1]}`).waitFor({ timeout: 15000 }).then(() => true, () => false), `${NAMES[0]} sees the video ${NAMES[1]} suggested`);
    check(await item(pages[1]).getByTestId('queue-vote').getAttribute('aria-pressed') === 'true', `${NAMES[1]}'s own suggestion carries a vote`);
    await item(pages[0]).getByTestId('queue-vote').click();
    check(await item(pages[1]).getByText('Voted · 2').waitFor({ timeout: 15000 }).then(() => true, () => false), `both votes show on ${NAMES[1]}'s screen`);
    check(await item(pages[1]).getByTestId('queue-remove').count() === 0, 'a guest has no remove button for the queue');
    await item(pages[0]).getByTestId('queue-remove').click();
    check(await item(pages[1]).waitFor({ state: 'detached', timeout: 15000 }).then(() => true, () => false), `the host removes it and it leaves ${NAMES[1]}'s list`);

    // a reaction at a moment of the video: seen live by the others, and again by someone who comes to the page later
    await api(daemons[0], 'POST', `/api/rooms/${room.id}/watch`, { locator: 'magnet:?xt=urn:btih:' + '2'.repeat(40), title: 'Reaction film' });
    await waitUntil(async () => (await api(daemons[1], 'GET', `/api/rooms/${room.id}/watch`).catch(() => ({}))).title === 'Reaction film');
    await pages[1].getByTestId('react').first().click();
    const sees = (page) => page.getByTestId('replay').getByText('👍').first().waitFor({ timeout: 15000 }).then(() => true, () => false);
    check(await sees(pages[0]), `${NAMES[0]} sees ${NAMES[1]}'s reaction at its moment`);
    check(await waitUntil(async () => (await api(daemons[2], 'GET', `/api/rooms/${room.id}/watch`)).reactions?.length === 1), `${NAMES[2]}'s engine keeps it for later`);
    await pages[2].reload({ waitUntil: 'domcontentloaded', timeout: 30000 * patience });
    check(await sees(pages[2]), `${NAMES[2]}, coming to the page afterwards, sees the reaction again at the same moment`);

    await pages[0].getByTestId('lock-room').click();
    check(await pages[0].waitForFunction(() => document.querySelector('[data-testid=lock-room]')?.getAttribute('aria-pressed') === 'true', null, { timeout: 10000 }).then(() => true, () => false), 'the host locks the room (the button shows it)');
    const refused = await api(daemons[0], 'GET', '/api/rooms').then((r) => r[0].locked === true);
    check(refused, 'the engine reports the room as locked');

    // whoever is removed during a call must not go on being recorded
    if (browserName === 'chromium') {
      await pages[N - 1].getByTestId('join-call').click();
      check(await waitUntil(async () => (await devices(pages[N - 1])).live >= 2, 20000), `${NAMES[N - 1]} is in the call again`);
    }
    const last = pages[0].locator('.tile', { hasText: NAMES[N - 1] });
    pages[0].once('dialog', (d) => d.accept());
    await last.getByTestId('remove-member').click();
    check(await pages[N - 1].getByText('Start a room').waitFor({ timeout: 20000 }).then(() => true, () => false), `${NAMES[N - 1]} is taken out of the room and sees the start page again`);
    if (browserName === 'chromium') check(await waitUntil(async () => (await devices(pages[N - 1])).live === 0), `${NAMES[N - 1]}'s camera and microphone are given back after the removal`);
    check(await pages[0].locator('.tile', { hasText: NAMES[N - 1] }).waitFor({ state: 'detached', timeout: 20000 }).then(() => true, () => false), `${NAMES[N - 1]} is gone from the host's list`);
  }
  }
} catch (e) {
  failed++; console.log('FAIL ' + (e.stack ?? e));
} finally {
  for (const b of browsers) await b.close().catch(() => {});
  await browser?.close().catch(() => {});
  // wait until they are really gone: the next run (4 people after 3) uses the same ports
  await Promise.all(procs.map((p) => new Promise((done) => { if (p.exitCode !== null || p.signalCode) return done(); p.once('exit', done); p.kill(); setTimeout(done, 10000); })));
}
console.log(failed ? `${failed} check(s) failed` : 'all checks passed');
process.exit(failed ? 1 : 0);

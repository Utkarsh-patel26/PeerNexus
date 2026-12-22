// The built interface against a real daemon, on the loopback only: the daemon serves the page, asks for a password,
// takes a .torrent file chosen in the browser, shows it on the dashboard, and saves a setting that is still there after a
// reload. Needs the daemon jar (PEERNEXUS_JAR, a path) and a built `dist/`; uses an installed Chrome or Edge.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { uiDist } from './lib.mjs';

const jar = process.env.PEERNEXUS_JAR;
if (!jar || !existsSync(jar)) { console.error('PEERNEXUS_JAR must name the daemon jar'); process.exit(2); }
const PORT = Number(process.env.E2E_PORT ?? 18480), WS = PORT + 1, STREAM = PORT + 2, PASSWORD = 'e2e pass/word?';
const work = mkdtempSync(join(tmpdir(), 'peernexus-e2e-'));
const state = join(work, 'state'), downloads = join(work, 'downloads');
mkdirSync(state); mkdirSync(downloads);
const config = join(work, 'config.json');
writeFileSync(config, JSON.stringify({
  port: PORT + 10, listenAddress: '127.0.0.1', stateDirectory: state, downloadDirectory: downloads, dhtEnabled: false,
  upnpEnabled: false, autoStart: false, streamPort: STREAM, sharedRoots: [work], relays: [`ws://127.0.0.1:${PORT + 22}`]
}));

// a single-file torrent: 3 pieces of 16 KiB, with no tracker, so nothing leaves this computer
const bencode = (v) => typeof v === 'number' ? Buffer.from(`i${v}e`) : Buffer.isBuffer(v) ? Buffer.concat([Buffer.from(`${v.length}:`), v])
  : typeof v === 'string' ? bencode(Buffer.from(v)) : Array.isArray(v) ? Buffer.concat([Buffer.from('l'), ...v.map(bencode), Buffer.from('e')])
  : Buffer.concat([Buffer.from('d'), ...Object.keys(v).sort().flatMap((k) => [bencode(k), bencode(v[k])]), Buffer.from('e')]);
const content = Buffer.alloc(3 * 16384, 7);
const pieces = Buffer.concat([0, 1, 2].map((i) => createHash('sha1').update(content.subarray(i * 16384, (i + 1) * 16384)).digest()));
const torrent = bencode({ announce: 'http://127.0.0.1:1/announce', info: { name: 'e2e-sample.bin', length: content.length, 'piece length': 16384, pieces } });
const torrentPath = join(work, 'e2e-sample.torrent');
writeFileSync(torrentPath, torrent);

const daemon = spawn('java', ['-jar', jar, 'serve', '--config', config, '--port', String(PORT), '--ws-port', String(WS),
  '--bind', '127.0.0.1', '--password', PASSWORD, '--ui-dir', uiDist], { stdio: ['ignore', 'pipe', 'pipe'] });
// a relay on the loopback for the watch-party room
const relay = spawn('java', ['-cp', jar, 'com.example.jtorrent.relay.RelayMain', '--bind', '127.0.0.1', '--tcp-port', String(PORT + 20),
  '--udp-port', String(PORT + 20), '--http-port', String(PORT + 21), '--ws-port', String(PORT + 22)], { stdio: 'ignore' });
let log = '';
let openedLog = '';
daemon.stdout.on('data', (d) => (log += d));
daemon.stderr.on('data', (d) => (log += d));

let failed = 0;
const check = (ok, what) => { if (!ok) failed++; console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };

async function waitUp() {
  for (let i = 0; i < 120; i++) {
    try { if ((await fetch(`http://127.0.0.1:${PORT}/health`)).status === 200) return true; } catch { /* not up yet */ }
    await new Promise((r) => setTimeout(r, 500));
  }
  return false;
}

let browser;
try {
  check(await waitUp(), 'the daemon is up');
  const base = `http://127.0.0.1:${PORT}`;
  check((await fetch(`${base}/`)).status === 200, 'it serves the page');
  check((await fetch(`${base}/api/stats`)).status === 401, 'the API asks for the password');
  check((await fetch(`${base}/api/stats`, { headers: { Origin: 'http://evil.example' } })).status === 403, 'a page from another site is refused');

  browser = await chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true }).catch(() => chromium.launch({ channel: 'chrome', headless: true }));
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const problems = [];
  page.on('pageerror', (e) => problems.push(e.message));
  page.on('console', (m) => { if (m.type() === 'error' && !/401|403/.test(m.text())) problems.push(m.text()); });
  await page.addInitScript(() => localStorage.setItem('peernexus.setup', '1'));

  await page.goto(`${base}/?ws=${WS}#/dashboard`);
  await page.getByLabel('Engine password').waitFor({ timeout: 15000 });
  check(true, 'without the password the page asks for it');
  await page.getByLabel('Engine password').fill('wrong');
  // Unlock replaces the form while the refresh is pending. Observe both replies
  // before checking the replacement and starting the next attempt.
  const rejected = ['/api/torrents', '/api/stats'].map((path) =>
    page.waitForResponse((r) => r.url() === base + path && r.request().headers().authorization !== undefined,
      { timeout: 15000 }));
  await page.getByRole('button', { name: 'Unlock' }).click();
  const replies = await Promise.all(rejected);
  await page.getByLabel('Engine password').waitFor({ timeout: 15000 });
  check(replies.every((r) => r.status() === 401) && await page.getByLabel('Engine password').isVisible(), 'a wrong password keeps asking');
  // A missing banner alone cannot distinguish a connected stream from a stopped one.
  const network = await page.context().newCDPSession(page);
  await network.send('Network.enable');
  let streamOpened = false;
  network.on('Network.webSocketHandshakeResponseReceived', ({ response }) => {
    if (response.status === 101) streamOpened = true;
  });
  await page.getByLabel('Engine password').fill(PASSWORD);
  await page.getByRole('button', { name: 'Unlock' }).click();
  await page.getByText('Nothing here yet', { exact: false }).first().waitFor({ timeout: 20000 }).catch(() => {});
  check(await page.getByLabel('Engine password').count() === 0, 'the right password unlocks the page');

  problems.length = 0; // the refused tries before the right password are expected
  // the event stream must be open with that password
  await page.waitForFunction(() => !document.body.innerText.toLowerCase().includes('reconnecting'), null, { timeout: 20000 });
  const deadline = Date.now() + 15000;
  while (!streamOpened && Date.now() < deadline) await new Promise((resolve) => setTimeout(resolve, 50));
  check(streamOpened, 'the event stream connects after unlock');
  await network.detach();

  // add the .torrent file through the sheet
  await page.goto(`${base}/?ws=${WS}#/add`);
  await page.getByRole('tab', { name: 'Torrent file' }).click();
  await page.locator('input[type=file]').setInputFiles(torrentPath);
  await page.getByRole('button', { name: 'Choose files' }).click();
  await page.getByText('e2e-sample.bin').first().waitFor({ timeout: 20000 });
  check(true, 'the file-choice sheet lists the file from the torrent');
  await page.getByRole('button', { name: 'Start download' }).click();
  await page.waitForFunction(() => /^#\/torrent\/[a-f0-9]{40}\/overview$/i.test(location.hash), null, { timeout: 20000 });
  await page.getByRole('button', { name: 'Pause', exact: true }).waitFor();
  await page.getByRole('tab', { name: 'Overview' }).waitFor();
  check(true, 'confirmation opens the active torrent overview');
  await page.goto(`${base}/?ws=${WS}#/dashboard`);
  await page.getByText('e2e-sample.bin').first().waitFor({ timeout: 20000 });
  check(true, 'the torrent is on the dashboard');

  // a setting saved from the page is still there after a reload
  await page.goto(`${base}/?ws=${WS}#/settings`);
  const limit = page.getByLabel('Download limit', { exact: false }).first();
  await limit.waitFor({ timeout: 15000 });
  await limit.fill('321');
  await page.getByRole('button', { name: 'Save' }).click();
  await page.getByText('Settings saved').first().waitFor({ timeout: 15000 });
  await page.reload();
  await page.getByLabel('Download limit', { exact: false }).first().waitFor({ timeout: 15000 });
  check(await page.getByLabel('Download limit', { exact: false }).first().inputValue() === '321', 'a saved setting is still there after a reload');

  // an invalid value comes back as a message under that field
  await page.getByLabel('Listening port').fill('99999');
  await page.getByRole('button', { name: 'Save' }).click();
  await page.getByRole('alert').first().waitFor({ timeout: 15000 });
  check(true, 'an invalid setting is explained next to its field');

  // share a file: a real peernexus:// link and a QR of it
  const shared = join(work, 'to-share.txt');
  writeFileSync(shared, 'hello from the e2e run\n'.repeat(500));
  await page.goto(`${base}/?ws=${WS}#/shares`);
  await page.locator('#share-path').fill(shared);
  await page.getByRole('button', { name: 'Create the link' }).click();
  await page.locator('[aria-label="Share link"]').waitFor({ timeout: 30000 });
  const shareLink = await page.locator('[aria-label="Share link"]').innerText();
  check(shareLink.startsWith('peernexus://'), `a real share link is shown (${shareLink.slice(0, 24)}…)`);
  check(await page.locator('[aria-label="QR code of the share link"]').count() > 0, 'a QR code of that link is shown');
  await page.getByRole('button', { name: 'Pause' }).first().click();
  await page.getByRole('button', { name: 'Resume' }).first().waitFor({ timeout: 15000 });
  check(true, 'a share can be paused');

  // a link opened by the system (a second start of the program, with only the link, next to config.json) reaches the open page as the "incoming link" prompt
  await page.goto(`${base}/?ws=${WS}#/dashboard`);
  await page.getByText('Add torrent').first().waitFor({ timeout: 15000 });
  const opened = spawn('java', ['-jar', jar, 'magnet:?xt=urn:btih:3a2f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1a&dn=Opened+From+Outside'], { cwd: work, stdio: ['ignore', 'pipe', 'pipe'] });
  opened.stdout.on('data', (d) => (openedLog += d)); opened.stderr.on('data', (d) => (openedLog += d));
  await page.getByText('Opened From Outside').first().waitFor({ timeout: 30000 });
  opened.kill();
  check(true, 'a link opened from outside shows the incoming-link prompt in the open page');
  await page.keyboard.press('Escape');

  // a watch-party room through a relay on the loopback: create it, chat, and see the invite
  await page.goto(`${base}/?ws=${WS}#/party`);
  await page.getByLabel('Room name').fill('E2E night');
  await page.getByLabel('Your name').fill('Tester');
  await page.getByRole('button', { name: 'Create the room' }).click();
  await page.getByText('Room · E2E night', { exact: false }).first().waitFor({ timeout: 30000 });
  check(true, 'a watch-party room is created through the relay');
  const say = page.getByRole('textbox').last();
  await say.fill('hello room');
  await say.press('Enter');
  await page.getByText('hello room').first().waitFor({ timeout: 20000 });
  check(true, 'a chat message appears in the room');

  check(problems.length === 0, `no script errors in the page${problems.length ? ': ' + problems.join(' | ') : ''}`);
} catch (e) {
  failed++;
  console.log('FAIL', e.message);
  const pg = browser?.contexts()[0]?.pages()[0];
  await pg?.screenshot({ path: join(work, 'fail.png') }).catch(() => {});
  console.log('second process said:', openedLog.slice(0, 600));
  console.log('screenshot', join(work, 'fail.png'));
  console.log('--- page ---', await pg?.evaluate(() => location.hash).catch(() => '?'));
  console.log(((await pg?.locator('body').innerText().catch(() => '')) ?? '').slice(0, 1500));
} finally {
  await browser?.close();
  daemon.kill();
  relay.kill();
  if (failed) console.log('--- daemon log ---\n' + log.split('\n').slice(-40).join('\n'));
}
console.log(failed ? `${failed} check(s) failed` : 'all e2e checks passed');
process.exit(failed ? 1 : 0);

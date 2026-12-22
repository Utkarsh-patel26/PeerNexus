// Real loopback daemon and UI. Intercept the last Play action to avoid launching a desktop player.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, writeFileSync, statfsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer as httpServer } from 'node:http';
import { createServer as tcpServer } from 'node:net';
import { once } from 'node:events';
import { launch, themes, uiDist } from './lib.mjs';

const bencode = (v) => typeof v === 'number' ? Buffer.from(`i${v}e`) : Buffer.isBuffer(v) ? Buffer.concat([Buffer.from(`${v.length}:`), v])
  : typeof v === 'string' ? bencode(Buffer.from(v)) : Array.isArray(v) ? Buffer.concat([Buffer.from('l'), ...v.map(bencode), Buffer.from('e')])
  : Buffer.concat([Buffer.from('d'), ...Object.keys(v).sort().flatMap((k) => [bencode(k), bencode(v[k])]), Buffer.from('e')]);
const jar = process.env.PEERNEXUS_JAR;
assert.ok(jar);
const work = mkdtempSync(join(tmpdir(), 'pn-episodes-'));
const port = Number(process.env.E2E_PORT || 19541);
const base = `http://127.0.0.1:${port}`;
const config = join(work, 'config.json');
writeFileSync(config, JSON.stringify({ port: port + 10, listenAddress: '127.0.0.1', stateDirectory: join(work, 'state'),
  downloadDirectory: join(work, 'downloads'), dhtEnabled: false, lsdEnabled: false, upnpEnabled: false, streamPort: port + 2 }));
const files = ['archive.zip', 'skip.mp4', 'one.mkv', 'audio.flac', 'two.MP4'].map((name, i) =>
  ({ path: [name], length: i < 2 ? 32768 : 16384 }));
const pieces = Buffer.concat(Array(7).fill(createHash('sha1').update(Buffer.alloc(16384, 5)).digest()));
const torrent = join(work, 'series.torrent');
// Two distinct endpoints on one loopback IP. Neither supplies payload.
const sockets = new Set();
async function stallPeer(id) {
  const server = tcpServer(socket => {
    sockets.add(socket);
    socket.on('error', () => socket.destroy());
    socket.on('close', () => sockets.delete(socket));
    let hello = Buffer.alloc(0);
    socket.on('data', chunk => {
      if (hello.length >= 68) return;
      hello = Buffer.concat([hello, chunk]);
      if (hello.length < 68) return;
      const reply = Buffer.from(hello.subarray(0, 68));
      reply.fill(0, 20, 28);
      reply.fill(id, 48);
      socket.write(Buffer.concat([reply, Buffer.from([0, 0, 0, 2, 5, 254, 0, 0, 0, 1, 1])]));
    });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return server;
}
const peers = await Promise.all([stallPeer(65), stallPeer(66)]);
const tracker = httpServer((_req, res) => {
  const endpoints = peers.map(peer => {
    const bytes = Buffer.from([127, 0, 0, 1, 0, 0]);
    bytes.writeUInt16BE(peer.address().port, 4);
    return bytes;
  });
  res.end(bencode({ interval: 1800, peers: Buffer.concat(endpoints) }));
});
tracker.listen(0, '127.0.0.1');
await once(tracker, 'listening');
writeFileSync(torrent, bencode({ announce: `http://127.0.0.1:${tracker.address().port}/announce`,
  info: { name: 'episodes', files, 'piece length': 16384, pieces, private: 1 } }));
const browser = await launch();
const daemon = spawn('java', ['-jar', jar, 'serve', '--config', config, '--port', String(port),
  '--ws-port', String(port + 1), '--bind', '127.0.0.1', '--password', 'fixture', '--ui-dir', uiDist],
  { stdio: 'ignore', windowsHide: true, env: { ...process.env, PEERNEXUS_DATA_DIR: work } });
try {
  for (let i = 0; i < 100; i++) {
    if (await fetch(base + '/health').then(r => r.ok).catch(() => false)) break;
    await new Promise(resolve => setTimeout(resolve, 300));
  }
  const page = await browser.newPage();
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.addInitScript(() => localStorage.setItem('peernexus.setup', '1'));
  await page.goto(base + '/?ws=' + (port + 1) + '#/dashboard');
  await page.getByLabel('Engine password').fill('fixture');
  await page.getByRole('button', { name: 'Unlock' }).click();
  await page.getByText('Add torrent', { exact: true }).first().waitFor();
  await page.evaluate(() => { location.hash = '#/settings'; });
  const field = page.getByLabel('Connections per torrent');
  const save = page.locator('.hero-actions').getByRole('button', { name: /\bSave\b/i });
  const settings = async patch => {
    const result = await fetch(base + '/api/settings', {
      method: patch ? 'PUT' : 'GET',
      headers: { Authorization: 'Basic ' + Buffer.from('admin:fixture').toString('base64'),
        'Content-Type': 'application/json' },
      body: JSON.stringify(patch)
    });
    const json = await result.json();
    assert.equal(json.success, true);
    return json.data;
  };
  await field.fill('174');
  await settings({ maxPeers: '173' });
  await save.press('Enter');
  const conflict = page.getByText(/An edited setting changed elsewhere/);
  await conflict.waitFor({ timeout: 5000 });
  assert.equal(await field.inputValue(), '174');
  assert.equal((await settings()).maxPeers, '173');
  for (const theme of themes) {
    await page.setViewportSize({ width: 1366, height: 820 });
    await page.getByLabel('Theme', { exact: true }).selectOption(theme);
    await page.setViewportSize({ width: 390, height: 800 });
    await page.waitForFunction(id => document.documentElement.dataset.theme === id
      && document.documentElement.dataset.entrance === 'off', theme);
    const bounds = await conflict.boundingBox();
    assert.ok(bounds && bounds.x >= 0 && bounds.x + bounds.width <= 391, theme);
  }
  await page.setViewportSize({ width: 1366, height: 820 });
  // The terminal theme adds brackets to button names.
  await page.locator('.hero-actions').getByRole('button', { name: /\bRevert\b/i }).click({ timeout: 5000 });
  await page.waitForFunction(() => document.querySelector('[aria-label="Connections per torrent"]')?.value === '173');
  await field.fill('174');
  await settings({ maxUploadKBps: '52' });
  await save.click();
  await page.getByText('Settings saved', { exact: true }).first().waitFor({ timeout: 5000 });
  const updated = await settings();
  assert.equal(updated.maxPeers, '174');
  assert.equal(updated.maxUploadKBps, '52');
  console.log('Settings conflict, preserved draft, six themes, reload and independent edits passed');
  await page.getByLabel('Theme', { exact: true }).selectOption(themes[0]);
  await page.evaluate(() => { location.hash = '#/add'; });
  await page.getByRole('tab', { name: 'Torrent file' }).click();
  await page.locator('input[type=file]').setInputFiles(torrent);
  const destination = join(process.env.PEERNEXUS_TEST_VOLUME
    ? mkdtempSync(join(process.env.PEERNEXUS_TEST_VOLUME, 'pn-destination-')) : work, 'custom location');
  await page.locator('#dest').fill(destination);
  const details = page.waitForResponse(r => /\/api\/torrents\/[a-f0-9]{40}$/.test(r.url()) && r.request().method() === 'GET');
  await page.getByRole('button', { name: 'Choose files' }).click();
  await page.locator('.destination bdi').waitFor();
  assert.ok(await page.locator('.destination bdi').textContent() === destination);
  const { data } = await (await details).json();
  const fs = statfsSync(destination);
  assert.ok(Math.abs(data.usableBytes - fs.bavail * fs.bsize) < 64 * 1024 * 1024);
  await page.getByText(/available at this location/).waitFor();
  await page.getByRole('checkbox', { name: /skip.mp4/ }).uncheck();
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  let confirmations = 0;
  let puts = 0;
  page.on('request', req => { if (req.method() === 'PUT' && req.url().includes('/files/')) puts++; });
  await page.route('**/files/confirm', async route => {
    assert.deepEqual(route.request().postDataJSON(), { expected: '22222', priorities: '20222' });
    if (++confirmations === 1) {
      await gate;
      return route.fulfill({ json: { success: false, error: 'Fixture storage failure' } });
    }
    return route.continue();
  });
  const start = page.getByRole('button', { name: 'Start download' });
  await start.click();
  const saving = page.getByRole('button', { name: 'Saving choices...' });
  await saving.waitFor();
  assert.ok(await saving.isDisabled());
  assert.ok(await page.getByRole('checkbox', { name: /skip.mp4/ }).isDisabled());
  release();
  await page.getByText('Fixture storage failure').waitFor();
  assert.equal(await page.getByRole('checkbox', { name: /skip.mp4/ }).isChecked(), false);
  await start.click();
  const picker = page.getByLabel('Choose video');
  await picker.waitFor();
  assert.equal(puts, 0);
  assert.equal(confirmations, 2);
  await page.locator('.location bdi').waitFor();
  assert.ok((await page.locator('.location bdi').textContent()).startsWith(destination));
  assert.deepEqual(await picker.locator('option').evaluateAll(nodes => nodes.map(n => n.value)), ['2', '4']);
  await page.getByRole('dialog').waitFor({ state: 'detached' });
  await picker.press('Space');
  await page.keyboard.press('End');
  await page.keyboard.press('Enter');
  assert.equal(await picker.inputValue(), '4');
  for (const theme of themes) {
    await page.getByLabel('Theme', { exact: true }).selectOption(theme);
    await page.setViewportSize({ width: 390, height: 800 });
    await page.waitForFunction(id => document.documentElement.dataset.theme === id
      && document.documentElement.dataset.entrance === 'off', theme);
    const box = await picker.boundingBox();
    console.log(theme, box);
    assert.ok(box && box.x >= 0 && box.x + box.width <= 391, theme);
    await page.setViewportSize({ width: 1366, height: 820 });
  }
  await page.getByRole('tab', { name: 'Files' }).click();
  await page.getByRole('tab', { name: 'Overview' }).click();
  await page.locator('.location bdi').waitFor();
  assert.ok((await page.locator('.location bdi').textContent()).startsWith(destination));
  await page.getByRole('tab', { name: 'Files' }).click();
  await page.getByRole('tab', { name: 'Peers' }).click();
  const drop = peer => page.getByRole('button', { name: 'Drop 127.0.0.1:' + peer.address().port, exact: true });
  await Promise.all(peers.map(peer => drop(peer).waitFor()));
  const disconnected = page.waitForResponse(r => r.url().endsWith('/peers/disconnect'));
  await drop(peers[0]).press('Enter');
  assert.equal((await (await disconnected).json()).data.disconnected, true);
  await drop(peers[0]).waitFor({ state: 'detached' });
  assert.ok(await drop(peers[1]).isVisible());
  page.once('dialog', dialog => dialog.accept());
  const banned = page.waitForResponse(r => r.url().endsWith('/peers/ban'));
  await page.getByRole('button', { name: 'Ban 127.0.0.1', exact: true }).click();
  const result = (await (await banned).json()).data;
  assert.ok(result.saved && result.closed >= 1);
  await drop(peers[1]).waitFor({ state: 'detached' });
  console.log('Real peer list, exact endpoint drop and persistent IP ban passed');
  await page.getByRole('tab', { name: 'Files' }).click();
  const priority = name => page.getByLabel(new RegExp('Priority of .*' + name));
  await priority('one.mkv').selectOption('SKIP');
  await picker.waitFor({ state: 'detached' });
  await priority('two.MP4').selectOption('SKIP');
  await page.getByRole('button', { name: 'Play audio' }).waitFor();
  await priority('audio.flac').selectOption('SKIP');
  await page.locator('#watch-reason').waitFor();
  const watch = page.getByRole('button', { name: 'Watch while it downloads' });
  assert.ok(await watch.isDisabled());
  await priority('two.MP4').selectOption('NORMAL');
  await page.locator('#watch-reason').waitFor({ state: 'detached' });
  await priority('one.mkv').selectOption('HIGH');
  await picker.selectOption('4');
  const requests = [];
  await page.route('**/api/player/play', route => {
    requests.push(route.request().postDataJSON().file);
    return route.fulfill({ json: requests.length === 1 ? { success: false, error: 'Retry fixture' }
      : { success: true, data: { state: 'loading' } }, status: requests.length === 1 ? 409 : 200 });
  });
  await watch.click();
  await watch.click();
  await page.waitForFunction(() => location.hash === '#/player');
  assert.deepEqual(requests, [4, 4]);
  assert.deepEqual(errors, []);
  console.log('Included episodes, keyboard, six themes, priority changes, audio, empty, retry and original index passed');
} finally {
  daemon.kill();
  tracker.close();
  for (const peer of peers) peer.close();
  for (const socket of sockets) socket.destroy();
  await browser.close();
}

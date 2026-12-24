import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer as httpServer } from 'node:http';
import { once } from 'node:events';
import { launch, themes, uiDist } from './lib.mjs';

const bencode = (v) => typeof v === 'number' ? Buffer.from(`i${v}e`) : Buffer.isBuffer(v) ? Buffer.concat([Buffer.from(`${v.length}:`), v])
  : typeof v === 'string' ? bencode(Buffer.from(v)) : Array.isArray(v) ? Buffer.concat([Buffer.from('l'), ...v.map(bencode), Buffer.from('e')])
  : Buffer.concat([Buffer.from('d'), ...Object.keys(v).sort().flatMap((k) => [bencode(k), bencode(v[k])]), Buffer.from('e')]);
const jar = process.env.PEERNEXUS_JAR;
assert.ok(jar);
const work = mkdtempSync(join(tmpdir(), 'pn-intake-'));
const port = Number(process.env.E2E_PORT || 19651);
const base = `http://127.0.0.1:${port}`;
const config = join(work, 'config.json');
writeFileSync(config, JSON.stringify({ port: port + 10, listenAddress: '127.0.0.1', stateDirectory: join(work, 'state'),
  downloadDirectory: join(work, 'downloads'), dhtEnabled: false, lsdEnabled: false, upnpEnabled: false, streamPort: port + 2 }));
const tracker = httpServer((_request, response) => response.end(bencode({ interval: 1800, peers: Buffer.alloc(0) })));
tracker.listen(0, '127.0.0.1');
await once(tracker, 'listening');
const fixture = name => bencode({ announce: `http://127.0.0.1:${tracker.address().port}/announce`,
  info: { name, private: 1, length: 16384, 'piece length': 16384,
    pieces: createHash('sha1').update(Buffer.alloc(16384)).digest() } }).toString('base64');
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

  page.setDefaultTimeout(8000);
  const send = (kind, batch) => page.evaluate(({ kind, batch }) => {
    const data = new DataTransfer();
    for (const [name, encoded] of batch) {
      data.items.add(new File([Uint8Array.from(atob(encoded), c => c.charCodeAt(0))], name));
    }
    const options = { bubbles: true, cancelable: true };
    document.activeElement.dispatchEvent(kind === 'paste'
      ? new ClipboardEvent(kind, { ...options, clipboardData: data })
      : new DragEvent(kind, { ...options, dataTransfer: data }));
  }, { kind, batch });
  const add = () => page.evaluate(() => { location.hash = '#/add'; });
  // The terminal theme wraps button captions in brackets.
  const button = name => page.locator('.add-sheet').getByRole('button', { name });
  const queue = async (...names) => {
    await page.getByText(names.length + ' queued', { exact: true }).waitFor();
    assert.deepEqual(await page.locator('.intake-list li b').allTextContents(), names);
  };
  const first = fixture('alpha.bin');
  const dest = join(work, 'chosen');
  await add();
  await page.locator('#dest').fill(dest);
  await page.locator('#lnk').fill('unfinished');
  await send('drop', [['other.txt', first], ['empty.torrent', ''], ['bad.torrent', 'YWJj'], ['a.torrent', first]]);
  await send('drop', [['again.torrent', first], ['b.torrent', fixture('beta.bin')]]);
  await send('paste', [['c.torrent', fixture('gamma.bin')], ['second-copy.torrent', first]]);
  await queue('bad.torrent', 'a.torrent', 'b.torrent', 'c.torrent');
  for (const msg of ['empty.torrent is empty', 'other.txt is not', 'again.torrent duplicates', 'second-copy.torrent duplicates']) {
    await page.locator('.intake-issues').getByText(msg).waitFor();
  }
  assert.equal(await page.locator('#lnk').inputValue(), 'unfinished');
  for (const theme of themes) {
    await page.setViewportSize({ width: 1366, height: 820 });
    // The page behind an open dialog is inert, so a person cannot reach this control: change it from the script.
    await page.getByLabel('Theme', { exact: true }).evaluate((select, value) => {
      select.value = value;
      select.dispatchEvent(new Event('change', { bubbles: true }));
    }, theme);
    await page.setViewportSize({ width: 390, height: 800 });
    await page.waitForFunction(id => document.documentElement.dataset.theme === id && document.documentElement.dataset.entrance === 'off', theme);
    assert.ok(await page.locator('.intake-list').evaluate(el => el.scrollWidth <= el.clientWidth && el.getBoundingClientRect().right <= innerWidth));
  }
  await button('Remove b.torrent from queue').press('Enter');
  await button('Close').click();
  await page.locator('.add-sheet').waitFor({ state: 'hidden' });
  await add();
  await queue('bad.torrent', 'a.torrent', 'c.torrent');
  assert.equal(await page.locator('#dest').inputValue(), dest);
  await button('Choose files').click();
  await page.locator('.add-sheet [role=alert]').filter({ hasText: 'bad.torrent' }).waitFor();
  await button('Remove bad.torrent from queue').click();
  for (const [file, payload] of [['a.torrent', 'alpha.bin'], ['c.torrent', 'gamma.bin']]) {
    await page.locator('.reviewing').getByText(file).waitFor();
    await button('Choose files').click();
    const chooser = page.getByRole('dialog', { name: 'Choose files' });
    await chooser.getByText(payload).first().waitFor();
    await chooser.getByRole('button', { name: 'Cancel' }).click();
    await chooser.waitFor({ state: 'hidden' });
  }
  await add();
  await page.locator('#lnk').waitFor();
  assert.equal(await page.locator('#lnk').inputValue(), 'unfinished');
  assert.equal(await page.locator('.intake-list').count(), 0);
  await page.evaluate(() => Object.defineProperty(navigator, 'clipboard', { value: {
    read: async () => ['one', 'two'].map(content => ({
      types: ['application/x-bittorrent'], getType: async () => new Blob([content])
    }))
  } }));
  await page.getByRole('tab', { name: 'Torrent file' }).click();
  await page.locator('.add-sheet .drop').click({ button: 'right' });
  await page.locator('.paste-menu').click();
  await queue('pasted-1.torrent', 'pasted-2.torrent');
  await button('Remove pasted-1.torrent from queue').click();
  await button('Remove pasted-2.torrent from queue').click();
  const original = Buffer.from(fixture('start.bin'), 'base64');
  const alternate = Buffer.from(original.toString('latin1').replace('/announce', '/tracker2'), 'latin1');
  await page.locator('.add-sheet input[type=file]').setInputFiles([
    { name: 'start.torrent', mimeType: 'application/x-bittorrent', buffer: original },
    { name: 'alternate.torrent', mimeType: 'application/x-bittorrent', buffer: alternate }
  ]);
  await queue('start.torrent', 'alternate.torrent');
  await button('Choose files').click();
  await button('Start download').click();
  await queue('alternate.torrent');
  await button('Choose files').click();
  await page.locator('.add-sheet [role=alert]').filter({ hasText: /alternate[.]torrent.*already/ }).waitFor();
  await button('Cancel').click();
  await page.locator('.add-sheet').waitFor({ state: 'hidden' });
  console.log('Two-item clipboard, multi-select browse, start, automatic advance and engine duplicate passed');
  assert.deepEqual(errors, []);
  console.log('Mixed drops, paste, duplicates, draft, navigation, six themes, keyboard removal, daemon rejection and chooser cancellation passed');
} finally {
  daemon.kill();
  tracker.close();
  await browser.close();
}

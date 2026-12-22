import assert from 'node:assert/strict';
import { desktop, launch, serve } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const page = await browser.newPage({ viewport: desktop });
  page.setDefaultTimeout(8000);
  const share = {
    id: 'a'.repeat(40), name: 'report.txt', path: '/report.txt', private: false, status: 'EXPIRED',
    maxCopies: 2, expiresAt: '2024-01-01T12:30:42Z', peers: [], totalBytes: 10, uploadRate: 0,
    finishedCount: 2, copiesDistributed: 0
  };
  const writes = [];
  let finishSave;
  const saveGate = new Promise(resolve => { finishSave = resolve; });
  const other = { ...share, id: 'b'.repeat(40), name: 'second.txt', status: 'SHARING' };
  const webLink = 'https://example.test/share/second';
  let rows = [share];
  let holdNextList = false;
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  let notify;
  const held = new Promise(resolve => { notify = resolve; });
  await page.addInitScript(() => Object.defineProperty(navigator, 'clipboard', {
    value: { writeText: async text => { window.copied = text; } }
  }));
  await page.route('**/api/**', async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname;
    if (path.startsWith('/api/shares/') && req.method() !== 'GET') {
      writes.push({ path, body: req.postData() ? req.postDataJSON() : null });
      if (path.endsWith('/terms')) await saveGate;
    }
    if (path === '/api/shares' && req.method() === 'POST') {
      rows = [share, other];
      return route.fulfill({ json: { success: true, data: { ...other, link: 'peernexus://s/second', webLink } } });
    }
    const data = path === '/api/shares' ? rows : ['/api/torrents', '/api/rooms'].includes(path) ? [] : {};
    if (path === '/api/shares' && holdNextList) {
      holdNextList = false;
      notify();
      await gate;
    }
    await route.fulfill({ json: { success: true, data } });
  });
  await page.goto(`${server.base}#/shares`);
  const copies = page.locator('#terms-copies');
  const save = page.getByRole('button', { name: 'Save terms' });
  await copies.fill('7');
  await page.locator('#terms-until').fill('2099-05-01T16:00');
  share.finishedCount = 3;
  await page.getByText(/3 got it/).first().waitFor();
  assert.equal(await copies.inputValue(), '7');
  assert.equal(await page.locator('#terms-until').inputValue(), '2099-05-01T16:00');
  await copies.fill('1.5');
  await save.click();
  await page.getByText(/Enter a whole number/).first().waitFor();
  assert.equal(writes.length, 0);
  await copies.fill('7');
  const saving = page.waitForRequest(req => req.url().endsWith('/terms'));
  await save.click();
  await saving;
  const busy = page.getByRole('button', { name: 'Saving…', exact: true });
  assert.equal(await busy.isDisabled(), true);
  await busy.evaluate(button => button.click());
  finishSave();
  await page.getByText('Terms saved').first().waitFor();
  await save.waitFor();
  assert.equal(await save.isEnabled(), true);
  assert.equal(writes.length, 1);
  assert.deepEqual(writes.shift(), { path: `/api/shares/${share.id}/terms`,
    body: { maxCopies: 7, expiresAt: '2099-05-01T16:00:00Z' } });
  const resume = page.getByRole('button', { name: 'Resume', exact: true });
  page.once('dialog', d => d.dismiss());
  await resume.click();
  assert.equal(writes.length, 0);
  page.once('dialog', d => d.accept());
  const resumed = page.waitForResponse(res => res.url().endsWith('/resume'));
  await resume.click();
  await resumed;
  assert.equal(writes.shift().path, `/api/shares/${share.id}/resume`);
  await page.locator('#export-to').fill('report.torrent');
  holdNextList = true;
  await Promise.race([held, page.waitForTimeout(7000).then(() => { throw Error('No list poll'); })]);
  await page.locator('#share-path').fill('/second.txt');
  await page.getByRole('switch', { name: 'Private share' }).click();
  await page.getByRole('button', { name: 'Create the link' }).click();
  const web = page.getByRole('button', { name: 'Copy web link' });
  await web.waitFor();
  assert.equal(await page.locator('#export-to').inputValue(), '');
  const stale = page.waitForResponse(res => res.url().endsWith('/api/shares'));
  release();
  await (await stale).finished();
  await web.click();
  assert.equal(await page.evaluate(() => window.copied), webLink);
  rows = [share];
  await page.getByText('second.txt', { exact: true }).waitFor({ state: 'hidden' });
  rows = [share, other];
  const second = page.getByRole('button', { name: 'second.txt', exact: true });
  await second.press('Enter');
  await page.getByText('Sharing limits for second.txt').waitFor();
  assert.equal(await second.getAttribute('aria-pressed'), 'true');
  assert.equal(await web.count(), 0);
  assert.equal(await page.locator('.link-box').count(), 0);
  await page.getByRole('button', { name: 'report.txt', exact: true }).press('Space');
  await page.getByText('Sharing limits for report.txt').waitFor();
  assert.equal(await second.getAttribute('aria-pressed'), 'false');
  console.log('Share controls passed');
} finally {
  await browser.close();
  server.close();
}

import assert from 'node:assert/strict';
import { chromium } from 'playwright-core';
import { launch, newPage, serve, desktop } from './lib.mjs';

const server = await serve();
const browser = await chromium.launch({ channel: 'chrome', headless: true }).catch(() => launch());
try {
  const { page, context } = await newPage(browser, desktop);
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.goto(server.base + '#/dashboard?demo=1');
  await page.waitForFunction(() => window.__peernexus?.loaded);
  page.setDefaultTimeout(8000);
  await page.evaluate(async () => {
    const app = window.__peernexus;
    const row = { ...app.torrents[0], name: 'Test magnet', size: 0, state: 'ERROR', error: 'File list timed out. Click Resume.' };
    const get = app.client.get.bind(app.client);
    const player = { state: 'playing', positionMs: 0, durationMs: 7200000, buffering: false };
    window.setBuffer = patch => Object.assign(player, patch);
    app.client.get = async path => {
      if (path === '/api/torrents') return [{ ...row }];
      if (path === '/api/player') return { ...player };
      const data = await get(path);
      return path === `/api/torrents/${row.hash}` ? { ...data, files: [] } : data;
    };
    app.client.post = async (path, body) => {
      if (path === '/api/player/seek') {
        window.setBuffer({ positionMs: body.positionMs, buffering: true, bufferPercent: 25, bufferEtaSeconds: 7 });
        return { ...player };
      }
      if (path !== `/api/torrents/${row.hash}/start`) throw new Error(path);
      Object.assign(row, { state: 'DOWNLOADING', error: undefined, metadataStatus: 'Retrying file list (1 of 2)' });
      return {};
    };
    await app.refresh();
  });
  await page.getByRole('link', { name: 'Test magnet' }).click();
  await page.getByRole('alert').filter({ hasText: 'Click Resume' }).waitFor();
  assert.ok(await page.getByRole('button', { name: 'Watch while it downloads' }).isDisabled());
  await page.getByRole('button', { name: 'Resume', exact: true }).click();
  await page.getByRole('status').filter({ hasText: 'Retrying file list' }).waitFor();
  await page.evaluate(() => { location.hash = '#/player'; });
  await page.getByRole('slider', { name: 'Seek', exact: true }).evaluate(slider => {
    slider.value = '0.5';
    slider.dispatchEvent(new Event('input', { bubbles: true }));
    slider.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await page.getByText('Loading 1:00:00').waitFor();
  await page.getByText(/about 7s remaining/).waitFor();
  await page.evaluate(() => window.setBuffer({ bufferEtaSeconds: undefined }));
  await page.getByText(/about 7s remaining/).waitFor({ state: 'hidden' });
  assert.ok(await page.getByText('Loading 1:00:00').isVisible());
  await page.evaluate(() => window.setBuffer({ buffering: false }));
  await page.getByText('Loading 1:00:00').waitFor({ state: 'hidden' });
  assert.deepEqual(errors, []);
  await context.close();
  console.log('Metadata recovery and seek feedback passed');
} finally {
  await browser.close();
  server.close();
}

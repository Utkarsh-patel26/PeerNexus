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
    window.seeks = [];
    window.setBuffer = patch => Object.assign(player, patch);
    app.client.get = async path => {
      if (path === '/api/torrents') return [{ ...row }];
      if (path === '/api/player') {
        const asked = { ...player };
        if (window.slowPoll) await new Promise(done => { window.answerPoll = done; });
        return asked;
      }
      const data = await get(path);
      return path === `/api/torrents/${row.hash}` ? { ...data, files: [] } : data;
    };
    app.client.post = async (path, body) => {
      if (path === '/api/player/seek') {
        window.seeks.push(Math.round(body.positionMs / 60000)); // the slider has 1000 steps
        if (window.slowSeeks) await new Promise(done => { window.answerSeek = done; });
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
  // jumps faster than the engine answers: it gets the first and the last, and the page shows the last all the time
  const slider = page.getByRole('slider', { name: 'Seek', exact: true });
  const shown = () => slider.evaluate(s => Math.round(Number(s.value) * 120));
  await page.evaluate(() => { window.seeks = []; window.slowSeeks = true; window.slowPoll = true; });
  await page.waitForFunction(() => window.answerPoll); // asked before the jumps, answered after them
  for (const minute of [10, 60, 65, 90, 120, 10, 30]) {
    await slider.evaluate((s, value) => {
      s.value = String(value);
      s.dispatchEvent(new Event('input', { bubbles: true }));
      s.dispatchEvent(new Event('change', { bubbles: true }));
    }, minute / 120);
    assert.equal(await shown(), minute);
  }
  await page.evaluate(() => { window.slowPoll = false; window.answerPoll(); });
  assert.equal(await shown(), 30, 'an old status moved the slider');
  await page.evaluate(() => window.answerSeek());
  await page.waitForFunction(() => window.seeks.length === 2);
  assert.equal(await shown(), 30, 'the answer to an old seek moved the slider');
  await page.evaluate(() => { window.slowSeeks = false; window.answerSeek(); });
  await page.getByText(/about 7s remaining|Buffer 25%/).waitFor();
  assert.deepEqual(await page.evaluate(() => window.seeks), [10, 30]);
  assert.equal(await shown(), 30);
  // the volume is the player's own, also when it was changed in its window; the reason for waiting is said
  await page.evaluate(() => window.setBuffer({ volume: 35, muted: true, buffering: true, waitingFor: 'peers', bufferEtaSeconds: undefined }));
  await page.getByText('No peers are connected. Looking for more.').waitFor();
  assert.equal(await page.getByRole('slider', { name: 'Volume' }).inputValue(), '35');
  assert.equal(await page.getByRole('button', { name: 'Mute' }).getAttribute('aria-pressed'), 'true');
  await page.evaluate(() => window.setBuffer({ waitingFor: 'resume', hash: window.__peernexus.torrents[0].hash }));
  await page.getByRole('button', { name: 'Resume download' }).waitFor();
  await page.evaluate(() => window.setBuffer({ buffering: false, state: 'paused' }));
  await page.getByText('· paused').waitFor();
  assert.deepEqual(errors, []);
  await context.close();
  console.log('Metadata recovery and seek feedback passed');
} finally {
  await browser.close();
  server.close();
}

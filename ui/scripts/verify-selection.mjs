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
  const theme = page.getByLabel('Theme', { exact: true });
  await theme.click();
  await page.getByRole('option', { name: 'Manga Panel' }).click();
  await page.waitForFunction(() => document.documentElement.dataset.theme === 'manga-panel');
  await theme.focus();
  await page.evaluate(() => {
    window.readySignals = 0;
    new MutationObserver(() => {
      if (document.title === 'Choose files | PeerNexus') window.readySignals++;
    }).observe(document.querySelector('title'), { subtree: true, characterData: true, childList: true });
    window.dispatchEvent(new Event('blur'));
  });
  await page.waitForFunction(() => document.documentElement.dataset.entrance === 'off');
  await page.evaluate(async () => {
    const app = window.__peernexus;
    const { hash } = await app.client.post('/api/torrents', { chooseFiles: true, input: 'magnet:?xt=urn:btih:' + 'b'.repeat(40) });
    app.waitForSelection(hash);
    await app.loadSelection([]);
    if (document.querySelector('[role=dialog]')) throw new Error('Opened before metadata');
    await app.refresh();
  });
  await page.waitForFunction(() => document.title === 'Choose files | PeerNexus');
  assert.equal(await page.getByRole('dialog').count(), 0);
  await page.evaluate(async () => {
    const app = window.__peernexus;
    const { hash } = await app.client.post('/api/torrents', { chooseFiles: true,
      input: 'magnet:?xt=urn:btih:' + 'c'.repeat(40) + '&dn=Second' });
    app.waitForSelection(hash);
    await app.refresh();
    await app.refresh();
    window.dispatchEvent(new Event('focus'));
  });
  assert.equal(await page.evaluate(() => window.readySignals), 1);
  await page.getByRole('dialog', { name: 'Choose files' }).waitFor();
  assert.equal(await page.getByText('Asking peers', { exact: false }).count(), 0);
  assert.ok(await page.evaluate(() => document.activeElement.matches('[role=dialog] input[type=checkbox]')));
  const priority = page.getByLabel(/^Priority of/).first();
  await priority.click();
  await page.getByRole('option', { name: 'High', exact: true }).click();
  assert.equal(await priority.inputValue(), 'HIGH');
  await page.evaluate(() => window.__peernexus.loadSelection([]));
  assert.equal(await priority.inputValue(), 'HIGH');
  const id = await page.evaluate(() => {
    const app = window.__peernexus;
    const post = app.client.post.bind(app.client);
    app.client.post = async (...args) => {
      const result = await post(...args);
      if (args[0].endsWith('/confirm')) await app.refresh();
      if (args[0].endsWith('/stop')) await new Promise(resolve => { window.releasePause = resolve; });
      return result;
    };
    return app.selection.hash;
  });
  await page.getByRole('button', { name: 'Start download' }).click();
  await page.waitForFunction(hash => location.hash === `#/torrent/${hash}/overview`, id);
  await page.getByRole('dialog', { name: 'Choose files' }).getByText('Second', { exact: true }).waitFor();
  assert.equal(await page.getByRole('dialog').count(), 1);
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await page.getByRole('dialog').waitFor({ state: 'detached' });
  assert.equal(await page.evaluate(() => document.querySelector('.app').inert), false);
  assert.equal(await page.evaluate(() => location.hash), `#/torrent/${id}/overview`);
  assert.equal(await page.getByText('Not found', { exact: true }).count(), 0);
  await page.getByText('2 of 3 working', { exact: true }).waitFor();
  await theme.focus();
  await page.evaluate(async () => {
    const app = window.__peernexus;
    const { hash } = await app.client.post('/api/torrents', { chooseFiles: true, input: 'magnet:?xt=urn:btih:' + 'd'.repeat(40) });
    app.waitForSelection(hash);
    await app.refresh();
  });
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await page.getByRole('dialog').waitFor({ state: 'detached' });
  assert.ok(await theme.evaluate(node => node === document.activeElement));
  await page.getByRole('button', { name: 'Pause', exact: true }).click();
  const pausing = page.getByRole('button', { name: 'Pausing...', exact: true });
  await pausing.waitFor({ timeout: 1500 });
  assert.ok(await pausing.isDisabled());
  await page.waitForFunction(() => typeof window.releasePause === 'function'); // the button answers before the request is on its way
  await page.evaluate(() => window.releasePause());
  await page.getByRole('button', { name: 'Resume', exact: true }).waitFor();
  await page.getByRole('tab', { name: 'Trackers' }).click();
  await page.getByText('2 working / 1 failed / 0 waiting').waitFor();
  await page.evaluate(() => {
    window.__peernexus.network = { ipv4: true, ipv6: false, publicAddresses: [], nat: 'UNKNOWN',
      portMapping: null, carrierGradeNat: false, relay: null, outcome: 'UNKNOWN', advice: [] };
    location.hash = '#/network';
  });
  await page.getByText('Inbound reachability unknown').waitFor();
  await page.getByText('Optional', { exact: true }).waitFor();
  assert.equal(await page.locator('.checks li.warn').count(), 0);
  assert.equal(await page.evaluate(() => document.documentElement.dataset.entrance), 'off');
  await theme.click();
  await page.getByRole('option').first().click();
  assert.notEqual(await theme.inputValue(), 'manga-panel');
  await page.goto(server.base + '#/player?demo=1');
  for (const [label, choice] of [['Audio track', 'Japanese 2.0'], ['Subtitles', 'Deutsch']]) {
    await page.getByLabel(label, { exact: true }).click();
    await page.getByRole('option', { name: choice, exact: true }).click();
  }
  assert.deepEqual(errors, []);
  await context.close();
  console.log('Background selection, mouse menus and focus restoration passed');
} finally {
  await browser.close();
  server.close();
}

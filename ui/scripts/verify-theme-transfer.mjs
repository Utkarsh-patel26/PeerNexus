import assert from 'node:assert/strict';
import { desktop, launch, newPage, open, serve, themes } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const { page } = await newPage(browser);
  await open(page, server.base, themes.at(-1), 'dashboard', { still: false, fx: 3 });
  const picker = page.getByLabel('Theme', { exact: true });
  const entrance = () => page.evaluate(() => document.documentElement.dataset.entrance);
  assert.equal(await entrance(), 'off');
  assert.ok(await page.evaluate(() => window.__peernexus.torrents.some(t => t.state === 'DOWNLOADING')));
  await page.evaluate(() => {
    window.starts = [];
    new MutationObserver(() => {
      if (document.documentElement.dataset.entrance === 'on') window.starts.push(document.documentElement.dataset.theme);
    }).observe(document.documentElement, { attributes: true, attributeFilter: ['data-entrance'] });
  });
  for (const id of themes) {
    await picker.selectOption(id);
    assert.equal(await entrance(), 'on', id);
    await page.evaluate(() => window.dispatchEvent(new Event('blur')));
    await page.waitForFunction(() => document.documentElement.dataset.entrance === 'off');
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await page.setViewportSize({ width: 950, height: 700 });
    await page.evaluate(async () => {
      for (const value of [true, false]) {
        Object.defineProperty(document, 'hidden', { configurable: true, value });
        document.dispatchEvent(new Event('visibilitychange'));
        await window.__peernexus.refresh();
      }
    });
    await page.setViewportSize(desktop);
    assert.equal(await entrance(), 'off', id);
  }
  assert.deepEqual(await page.evaluate(() => window.starts), themes);
  for (const id of themes) await picker.selectOption(id);
  assert.equal(await picker.inputValue(), themes.at(-1));
  await page.waitForFunction(() => document.documentElement.dataset.entrance === 'off');
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.waitForFunction(() => document.documentElement.dataset.motion === 'off');
  for (const id of themes) {
    await picker.selectOption(id);
    assert.equal(await entrance(), 'off', id);
  }
  const text = 'Your download is ready to open';
  await page.evaluate(text => window.__peernexus.toast('done', text, true), text);
  assert.equal(await page.locator('.toast .msg').last().textContent(), text);
} finally {
  await browser.close();
  server.close();
}

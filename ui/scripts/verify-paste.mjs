import assert from 'node:assert/strict';
import { newPage, launch, serve } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const { page, context } = await newPage(browser);
  page.setDefaultTimeout(6000);
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  // A private clipboard stub keeps the user's actual clipboard intact.
  await page.addInitScript(() => Object.defineProperty(navigator, 'clipboard', { value: {
    readText: async () => 'magnet:?xt=urn:btih:' + 'b'.repeat(40)
  }}));
  await page.goto(server.base + '#/add?demo=1');
  const input = page.locator('#lnk');
  await input.click({ button: 'right' });
  await page.locator('.paste-menu').click();
  assert.equal(await input.inputValue(), 'magnet:?xt=urn:btih:' + 'b'.repeat(40));
  await input.click({ button: 'right' });
  assert.equal(await page.evaluate(() => document.activeElement.id), 'lnk');
  await page.evaluate(() => {
    // Intercept before the default action so this test never touches the OS clipboard.
    window.addEventListener('keydown', function blockPaste(e) {
      if (e.ctrlKey && e.key.toLowerCase() === 'v') {
        e.preventDefault();
        window.removeEventListener('keydown', blockPaste);
      }
    });
  });
  await page.keyboard.press('Control+v');
  assert.equal(await page.locator('.paste-menu').count(), 0);
  await input.evaluate(el => {
    const data = new DataTransfer();
    data.items.add(new File(['fixture'], 'test.torrent'));
    el.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: data }));
  });
  await page.getByText('test.torrent', { exact: true }).waitFor();
  await page.evaluate(() => {
    const app = window.__peernexus;
    const get = app.client.get.bind(app.client);
    app.client.get = async path => path === '/api/rooms' ? [] : get(path);
    app.openLink('peernexus://room/invite-test');
  });
  await page.getByLabel('Invite', { exact: true }).waitFor();
  assert.equal(await page.locator('#jl').inputValue(), 'peernexus://room/invite-test');
  assert.deepEqual(errors, []);
  await context.close();
  console.log('Paste menu, focus, Ctrl+V dismissal, file paste event and room invite passed');
} finally {
  server.close();
  await browser.close();
}

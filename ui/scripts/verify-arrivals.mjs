import assert from 'node:assert/strict';
import { launch, newPage, open, serve, themes } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const { page } = await newPage(browser);
  await open(page, server.base, themes[0], 'add');
  const draft = page.locator('#lnk');
  await draft.fill('a draft still being edited');
  const dialog = page.getByRole('dialog');
  await page.evaluate(async () => {
    const app = window.__peernexus;
    const magnet = c => 'magnet:?xt=urn:btih:' + c.repeat(40) + '&dn=Item-' + c;
    const send = link => app.onEvent({ type: 'link', link });
    window.signals = [];
    new MutationObserver(() => window.signals.push(document.title))
      .observe(document.querySelector('title'), { childList: true, subtree: true, characterData: true });
    window.dispatchEvent(new Event('blur'));
    send(magnet('b'));
    send(magnet('b'));
    const { hash } = await app.client.post('/api/torrents', { input: magnet('c'), chooseFiles: true });
    app.waitForSelection(hash);
    await app.refresh();
    send('peernexus://room/invite-test');
    send(magnet('d'));
    send(magnet('b'));
    await app.refresh();
  });
  assert.equal(await draft.count(), 1, 'external event replaced Add');
  assert.equal(await draft.inputValue(), 'a draft still being edited');
  assert.equal(await dialog.count(), 1);
  assert.deepEqual(await page.evaluate(() => window.signals), ['Choose files | PeerNexus']);
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  assert.ok(await draft.evaluate(el => el === document.activeElement));
  await page.keyboard.press('Escape');
  for (const label of ['Item-b', 'Item-c', 'Watch party invitation', 'Item-d']) {
    await dialog.getByText(label, { exact: true }).first().waitFor({ timeout: 6000 });
    assert.equal(await dialog.count(), 1);
    assert.ok(await dialog.locator(':focus').count());
    await page.keyboard.press('Escape');
  }
  await dialog.waitFor({ state: 'hidden', timeout: 6000 });
  await page.getByRole('link', { name: 'Add torrent', exact: true }).first().click();
  assert.equal(await draft.inputValue(), 'a draft still being edited');
  await page.keyboard.press('Escape');
  await dialog.waitFor({ state: 'hidden' });
  await page.keyboard.press('Control+k');
  await page.getByRole('combobox', { name: /Find a command/ }).fill('shares');
  await page.evaluate(() => window.__peernexus.onEvent({ type: 'link', link: 'peernexus://room/second' }));
  assert.equal(await dialog.count(), 1);
  assert.equal(await page.locator('.palette input').inputValue(), 'shares');
  await page.keyboard.press('Escape');
  await dialog.getByText('Watch party invitation').waitFor({ timeout: 6000 });
  await page.evaluate(() => {
    const app = window.__peernexus;
    const get = app.client.get.bind(app.client);
    app.client.get = path => path === '/api/rooms' ? [] : get(path);
  });
  await page.getByRole('button', { name: 'Review invite' }).click();
  const invite = page.locator('#jl');
  await invite.waitFor({ timeout: 6000 });
  assert.equal(await invite.inputValue(), 'peernexus://room/second');
  await invite.fill('my unfinished code');
  await page.evaluate(() => window.__peernexus.onEvent({ type: 'link', link: 'peernexus://room/third' }));
  await page.getByRole('button', { name: 'Review invite' }).click();
  assert.equal(await invite.inputValue(), 'peernexus://room/third');
  await page.getByRole('button', { name: 'Restore previous invite' }).click({ timeout: 3000 });
  assert.equal(await invite.inputValue(), 'my unfinished code');
  console.log('Draft, title, focus, duplicate suppression and arrival order passed');
} finally {
  await browser.close();
  server.close();
}

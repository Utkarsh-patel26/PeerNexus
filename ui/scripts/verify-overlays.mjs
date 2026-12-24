import { desktop, launch, newPage, open, serve, themes } from './lib.mjs';
import assert from 'node:assert/strict';

const server = await serve();
const browser = await launch();
try {
  const { page } = await newPage(browser, desktop);
  for (const name of ['add', 'incoming']) {
    await open(page, server.base, themes[0], name);
    const dialog = page.getByRole('dialog');
    assert.ok(await dialog.locator(':focus').count(), name + ' initial focus');
    if (name === 'add') {
      const field = page.locator('#lnk');
      await field.click({ button: 'right' });
      await page.getByRole('button', { name: /Paste/ }).waitFor();
      await page.keyboard.press('Escape');
      assert.ok(await field.evaluate(el => el === document.activeElement), 'Paste lost its opener');
      assert.equal(await page.locator('.paste-menu').count(), 0);
    }
    await dialog.getByRole('button', { name: 'Close' }).focus();
    await page.keyboard.press('Shift+Tab');
    assert.ok(await dialog.locator(':focus').count(), name + ' reverse Tab escaped');
    await page.keyboard.press('Tab');
    await page.keyboard.press('Control+k');
    assert.equal(await page.locator('[role=dialog]').count(), 1, name + ' stacked palette');
    await page.keyboard.press('Escape');
    await dialog.waitFor({ state: 'hidden', timeout: 2000 });
  }
  await page.emulateMedia({ forcedColors: 'active' });
  await open(page, server.base, themes[0], 'dashboard');
  const theme = page.getByRole('combobox', { name: 'Theme', exact: true });
  await theme.focus();
  await page.keyboard.press('n');
  assert.equal(await theme.inputValue(), themes[1]);
  assert.ok(await page.getByRole('img', { name: 'Downloading' }).count());
  const add = page.getByRole('link', { name: 'Add torrent', exact: true }).first();
  await add.click();
  await page.getByRole('dialog').waitFor();
  await page.keyboard.press('Escape');
  await page.getByRole('dialog').waitFor({ state: 'hidden' });
  assert.ok(await add.evaluate(el => document.activeElement === el), 'Add opener lost focus');
  await page.locator('.palette-btn').click();
  // Chromium excludes inert subtrees from its accessibility tree even when role locators match them.
  const session = await page.context().newCDPSession(page);
  const { nodes } = await session.send('Accessibility.getFullAXTree');
  await session.detach();
  assert.ok(await page.locator('.app').evaluate(el => el.inert));
  assert.deepEqual(nodes.filter(n => n.role.value === 'combobox').map(n => n.name.value), ['Find a command or screen'],
    'Palette exposes background controls');
  await page.keyboard.press('Escape');
  assert.ok(await page.locator('.palette-btn:focus').count());
  await open(page, server.base, themes[0], 'toasts');
  const toast = page.locator('.toast').first();
  assert.equal(await toast.evaluate(el => getComputedStyle(el).pointerEvents), 'none');
  await toast.getByRole('button', { name: /^Dismiss:/ }).click();
  await open(page, server.base, themes[0], 'add-files');
  const priority = page.getByRole('combobox', { name: /^Priority of/ }).first();
  await priority.focus();
  await page.keyboard.press('h');
  assert.equal(await priority.inputValue(), 'HIGH');
  const hash = await page.evaluate(() => window.__peernexus.selection.hash);
  await page.keyboard.press('Escape');
  await page.getByRole('dialog').waitFor({ state: 'hidden', timeout: 2000 });
  await page.evaluate(hash => location.hash = '#/torrent/' + hash + '/overview', hash);
  await page.getByRole('button', { name: 'Choose files', exact: true }).click({ timeout: 3000 });
  await priority.waitFor({ timeout: 3000 });
} finally {
  await browser.close();
  server.close();
}

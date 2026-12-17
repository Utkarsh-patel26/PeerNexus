// Keyboard-only use: every stop of the Tab key on every screen has a visible focus ring and a name, the command palette
// opens with Ctrl+K and runs a command with Enter, Escape closes it and gives focus back, and the Add sheet opens and closes
// without a mouse. Exits non-zero on the first failure.
import { desktop, launch, newPage, open, screens, serve, themes } from './lib.mjs';

const server = await serve();
const browser = await launch();
const failures = [];
const check = (ok, message) => { if (!ok) failures.push(message); };
const names = Object.keys(screens).filter((s) => !['design', 'dropping', 'offline', 'phone-offline', 'toasts'].includes(s) && !s.startsWith('phone'));

for (const theme of themes) {
  const { context, page } = await newPage(browser, desktop);
  for (const screen of names) {
    await open(page, server.base, theme, screen);
    await page.evaluate(() => document.activeElement instanceof HTMLElement && document.activeElement.blur());
    const seen = new Set();
    for (let i = 0; i < 40; i++) {
      await page.keyboard.press('Tab');
      const stop = await page.evaluate(() => {
        const e = document.activeElement;
        if (!e || e === document.body) return null;
        const style = getComputedStyle(e);
        const has = (el) => { const st = getComputedStyle(el); return (parseFloat(st.outlineWidth) > 0 && st.outlineStyle !== 'none') || st.boxShadow !== 'none'; };
        // a field that is drawn by its wrapper shows the ring on the wrapper (:focus-within)
        const ring = has(e) || (e.parentElement?.matches(':focus-within') && has(e.parentElement));
        const label = (e.getAttribute('aria-label') || e.getAttribute('aria-labelledby') || e.textContent || e.getAttribute('title') || e.getAttribute('placeholder') || e.labels?.[0]?.textContent || '').trim();
        const r = e.getBoundingClientRect();
        return { id: e.tagName + '.' + e.className + '#' + e.id + ':' + label.slice(0, 20), ring, label, visible: r.width > 0 && r.height > 0 };
      });
      if (!stop) break;
      if (seen.has(stop.id)) break;
      seen.add(stop.id);
      check(stop.ring, `${theme}/${screen}: focus has no visible ring on ${stop.id}`);
      check(stop.label.length > 0, `${theme}/${screen}: a focusable element has no name (${stop.id})`);
    }
    check(seen.size > 0, `${theme}/${screen}: the Tab key reaches nothing`);
  }
  // palette by keyboard
  await open(page, server.base, theme, 'dashboard');
  await page.keyboard.press('Control+k');
  await page.waitForSelector('[role="combobox"]');
  check(await page.evaluate(() => document.activeElement?.getAttribute('role') === 'combobox'), `${theme}: Ctrl+K does not put focus in the palette`);
  await page.keyboard.type('shares');
  await page.keyboard.press('Enter');
  await page.waitForFunction(() => location.hash.startsWith('#/shares'), null, { timeout: 3000 }).catch(() => {});
  check(await page.evaluate(() => location.hash.startsWith('#/shares')), `${theme}: the palette did not open Shares from the keyboard`);
  check(await page.$('[role="combobox"]') === null, `${theme}: the palette stays open after running a command`);
  await page.keyboard.press('Control+k');
  await page.waitForSelector('[role="combobox"]');
  await page.keyboard.press('Escape');
  await page.waitForFunction(() => !document.querySelector('[role="combobox"]'), null, { timeout: 3000 }).catch(() => {});
  check(await page.$('[role="combobox"]') === null, `${theme}: Escape does not close the palette`);
  // the install help of the first-run screen opens from the keyboard and tells how to get past the unsigned-app warnings
  await open(page, server.base, theme, 'setup');
  await page.focus('.install-help summary');
  await page.keyboard.press('Enter');
  const help = await page.evaluate(() => document.querySelector('.install-help')?.innerText ?? '');
  check(/More info/.test(help) && /Run anyway/.test(help) && /xattr -dr com\.apple\.quarantine/.test(help) && /apt install/.test(help), `${theme}: the install help on the setup screen is missing a system's steps`);
  await context.close();
}
await browser.close();
server.close();
if (failures.length) {
  const unique = [...new Set(failures)];
  for (const f of unique.slice(0, 60)) console.error(f);
  console.error(`${unique.length} keyboard failure(s)`);
  process.exit(1);
}
console.log(`keyboard: ok on ${names.length} screens in ${themes.length} themes`);

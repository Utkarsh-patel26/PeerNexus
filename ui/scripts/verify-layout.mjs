// Checks that hold in every theme on every screen, in a real browser. Exits non-zero on the first failure.
//  1. a torrent name is one line with an ellipsis, never wrapped (Terminal included)
//  2. nothing makes the page scroll sideways (phone width included)
//  3. the theme's own display and body fonts are loaded, not a fallback
//  4. the QR code on the Shares screen decodes to the sample link
//  5. status pills and chips are never cut off, at any width
//  6. nothing in a hero's art is drawn under its buttons, and a toast never covers a hero, at every width
//  7. the sidebar keeps the section the person came from on the player and the torrent page
//  8. the command palette, the drop overlay, the disconnected banner and the incoming-link prompt work
import { PNG } from 'pngjs';
import jsQR from 'jsqr';
import { desktop, launch, newPage, open, screens, serve, themes } from './lib.mjs';

const SAMPLE = 'peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix#k=a1c9d4e07b2f&p=203.0.113.17:51000';
const server = await serve();
const browser = await launch();
const failures = [];
let checks = 0;
const check = (ok, message) => { checks++; if (!ok) failures.push(message); };

/** THEMES=a,b and SCREENS=x,y narrow a run (for trying a change); CI runs everything */
const onlyThemes = (process.env.THEMES ?? '').split(',').filter(Boolean);
const onlyScreens = (process.env.SCREENS ?? '').split(',').filter(Boolean);
for (const theme of themes) {
  if (onlyThemes.length && !onlyThemes.includes(theme)) continue;
  for (const [screen, [, viewport]] of Object.entries(screens)) {
    if (onlyScreens.length && !onlyScreens.includes(screen)) continue;
    const { context, page } = await newPage(browser, viewport ?? desktop);
    await open(page, server.base, theme, screen);
    const where = `${theme}/${screen}`;

    const names = await page.$$eval('.tname', (els) => els.map((e) => {
      const style = getComputedStyle(e);
      const line = parseFloat(style.lineHeight) || parseFloat(style.fontSize) * 1.3;
      return { text: e.textContent, height: e.getBoundingClientRect().height, line, nowrap: style.whiteSpace === 'nowrap', ellipsis: style.textOverflow === 'ellipsis', title: e.getAttribute('title') !== null || e.closest('[title]') !== null };
    }));
    for (const n of names) {
      check(n.nowrap && n.ellipsis, `${where}: "${n.text.slice(0, 30)}" is not nowrap + ellipsis`);
      check(n.height <= n.line * 1.6, `${where}: "${n.text.slice(0, 30)}" wraps (${n.height}px for a ${n.line}px line)`);
    }
    if (/party$/.test(screen)) check(await page.locator('.tile.member .btn').count() > 0, `${where}: the members and their buttons are on the screen`);
    // a member's picture never covers the buttons for that member
    const covered = await page.$$eval('.tile.member', (tiles) => tiles.flatMap((tile) => {
      const p = tile.querySelector('.avatar').getBoundingClientRect(), t = tile.getBoundingClientRect();
      return [...tile.querySelectorAll('.btn')].filter((b) => { const r = b.getBoundingClientRect(); return (r.left < p.right && p.left < r.right && r.top < p.bottom && p.top < r.bottom) || r.bottom > t.bottom; }).map((b) => b.textContent.trim());
    }));
    check(covered.length === 0, `${where}: member buttons covered or cut off: ${covered.join(', ')}`);
    // 5. pills are not cut off
    const cut = await page.$$eval('.chip, .status', (els) => els.filter((e) => e.offsetParent !== null && e.scrollWidth > e.clientWidth + 1).map((e) => e.textContent.trim().slice(0, 24)));
    check(cut.length === 0, `${where}: pill cut off: ${cut.join(', ')}`);
    const unnamed = await page.$$eval('.status', (els) => els.filter((e) => !e.getAttribute('aria-label')).length);
    check(unnamed === 0, `${where}: a status pill has no accessible name`);

    if (screen === 'dashboard' || screen === 'phone') {
      const long = names.find((n) => n.text.length > 60);
      check(long !== undefined, `${where}: the long sample name is on the screen`);
      const clipped = await page.$$eval('.torrents .tname', (els) => els.some((e) => e.scrollWidth > e.clientWidth));
      check(clipped, `${where}: the long name is cut with an ellipsis (it does not fit, as designed)`);
    }
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    const wide = overflow > 0 ? await page.evaluate(() => [...document.body.querySelectorAll('*')]
      .filter((e) => e.getBoundingClientRect().right > window.innerWidth + 0.5 && e.offsetParent !== null)
      .slice(0, 4).map((e) => `${e.tagName.toLowerCase()}.${String(e.className).split(' ')[0]} → ${Math.round(e.getBoundingClientRect().right)}px`)) : [];
    check(overflow <= 0, `${where}: page scrolls sideways by ${overflow}px${wide.length ? ' (' + wide.join(', ') + ')' : ''}`);

    if (screen === 'dashboard') {
      const fonts = await page.evaluate(async () => {
        const s = getComputedStyle(document.documentElement);
        const pick = (v) => s.getPropertyValue(v).split(',')[0].trim().replaceAll('"', '');
        const out = {};
        for (const [k, v] of [['display', '--font-display'], ['body', '--font-body']]) {
          const family = pick(v);
          await document.fonts.load(`16px "${family}"`);
          out[k] = { family, loaded: document.fonts.check(`16px "${family}"`) && [...document.fonts].some((f) => f.family.replaceAll('"', '') === family && f.status === 'loaded') };
        }
        return out;
      });
      for (const [k, f] of Object.entries(fonts)) check(f.loaded, `${where}: ${k} font "${f.family}" is not loaded`);
    }

    if (screen === 'dashboard') {
      const hits = (a, b) => a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;
      const raf = () => page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
      for (const width of [1440, 1100, 900, 720, 390]) {
        await page.setViewportSize({ width, height: width < 720 ? 844 : 900 });
        await page.evaluate(() => { const a = window.__peernexus; a.toasts = []; a.toast('done', 'Fedora-Workstation-Live-x86_64-41.iso finished', true); a.toast('error', 'Pause all: the engine said no', true); });
        await raf();
        const r = await page.evaluate(() => {
          const rect = (e) => { const b = e.getBoundingClientRect(); return { left: b.left, top: b.top, right: b.right, bottom: b.bottom }; };
          const buttons = [...document.querySelectorAll('.hero-actions .btn')].map(rect);
          const art = [...document.querySelectorAll('.hero-art .sign-layer g, .hero-art .burst, .hero-art .seal, .hero-art text')]
            .filter((e) => e.getBoundingClientRect().width > 0 && getComputedStyle(e.closest('svg')).display !== 'none' && Number(getComputedStyle(e.closest('.hero-art')).opacity) > 0.5).map(rect);
          return { buttons, art, hero: rect(document.querySelector('.hero')), toasts: [...document.querySelectorAll('.toast')].map(rect), copy: rect(document.querySelector('.hero-copy')) };
        });
        for (const b of r.buttons) for (const a of r.art) check(!hits(b, a), `${where} @${width}: a hero button is drawn over hero art`);
        for (const a of r.art) check(!hits(r.copy, a), `${where} @${width}: hero art is under the title`);
        for (const t of r.toasts) check(!hits(t, r.hero), `${where} @${width}: a toast covers the hero`);
        check(r.buttons.every((b) => b.right <= r.hero.right + 1), `${where} @${width}: hero buttons run out of the hero`);
      }
      await page.setViewportSize(viewport ?? desktop);
      await page.evaluate(() => { window.__peernexus.toasts = []; });

      // 7. the sidebar keeps the section the person came from
      const id = '01a3f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1';
      for (const [from, to, label] of [['shares', `torrent/${id}/files`, 'Shares'], ['party', 'player', 'Watch party'], ['network', `torrent/${id}/overview`, 'Network']]) {
        await page.evaluate((h) => { location.hash = '#/' + h; }, from);
        await page.waitForTimeout(150);
        await page.evaluate((h) => { location.hash = '#/' + h; }, to);
        await page.waitForTimeout(250);
        const current = await page.$eval('.nav a[aria-current="page"]', (e) => e.getAttribute('aria-label')).catch(() => null);
        check(current === label, `${where}: after ${from} -> ${to} the sidebar shows "${current}", not "${label}"`);
      }
      await page.evaluate(() => { location.hash = '#/dashboard'; });
      await page.waitForTimeout(150);

      // 8. palette
      await page.keyboard.press('Control+k');
      await page.waitForSelector('.palette');
      check(await page.evaluate(() => document.activeElement?.closest('.palette') !== null), `${where}: the palette does not take focus`);
      await page.keyboard.type('terminal');
      check((await page.$$('.palette [role=option]')).length === 1, `${where}: typing "terminal" does not leave one command`);
      await page.keyboard.press('Enter');
      await page.waitForTimeout(150);
      check((await page.evaluate(() => document.documentElement.dataset.theme)) === 'terminal', `${where}: the palette did not switch the theme`);
      check((await page.$('.palette')) === null, `${where}: the palette stays open after a command`);
      await page.keyboard.press('Control+k');
      await page.keyboard.press('Escape');
      check((await page.$('.palette')) === null, `${where}: Escape does not close the palette`);
      await page.evaluate((t) => { const s = document.querySelector('select.theme-pick'); s.value = t; s.dispatchEvent(new Event('change', { bubbles: true })); }, theme);

      // drag and drop
      await page.evaluate(() => { const dt = new DataTransfer(); dt.items.add(new File(['x'], 'a.torrent')); window.dispatchEvent(new DragEvent('dragenter', { dataTransfer: dt, bubbles: true, cancelable: true })); });
      check((await page.$('.dropzone')) !== null, `${where}: dragging a file over the window shows no drop overlay`);
      await page.evaluate(() => { window.dispatchEvent(new DragEvent('dragleave', { bubbles: true })); });
      check((await page.$('.dropzone')) === null, `${where}: the drop overlay stays after the drag leaves`);
    }
    if (screen === 'offline') {
      const t = await page.$eval('.banner', (e) => ({ role: e.getAttribute('role'), text: e.textContent })).catch(() => null);
      check(t?.role === 'alert' && /disconnected/i.test(t.text), `${where}: no "engine disconnected" banner`);
    }
    if (screen === 'incoming') {
      const t = await page.$eval('.incoming', (e) => e.textContent).catch(() => '');
      check(/Magnet link/.test(t) && /884 MB/.test(t) && /Choose files/.test(t), `${where}: the incoming-link prompt does not show what it is, its size and the next step`);
    }
    if (screen.startsWith('torrent-')) {
      const want = screen.slice(8);
      const sel = await page.$eval('[role=tab][aria-selected=true]', (e) => e.textContent.trim().toLowerCase()).catch(() => '');
      check(sel === want, `${where}: tab "${sel}" is selected, expected "${want}"`);
      check((await page.$('#tabpanel table')) !== null, `${where}: the ${want} view has no table`);
    }

    if (screen === 'shares') {
      const png = PNG.sync.read(await page.locator('svg.qr').screenshot());
      const result = jsQR(new Uint8ClampedArray(png.data), png.width, png.height);
      check(result?.data === SAMPLE, `${where}: the QR code on screen does not decode to the sample link (${result?.data ?? 'nothing'})`);
    }
    await context.close();
  }
}
await browser.close();
server.close();
console.log(`${checks} checks, ${failures.length} failed`);
for (const f of failures) console.log(' ✗ ' + f);
process.exit(failures.length ? 1 : 0);

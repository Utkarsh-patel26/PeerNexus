import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { launch, newPage, open, serve } from './lib.mjs';

const out = process.env.PN_SCREENSHOTS;
if (out) mkdirSync(out, { recursive: true });
const screens = ['dashboard', 'torrent', 'torrent-files', 'torrent-peers', 'torrent-trackers',
  'shares', 'party', 'network', 'settings', 'player', 'setup', 'add', 'add-files', 'incoming',
  'palette', 'empty-torrents', 'empty-shares', 'offline', 'toasts'];
const server = await serve();
const browser = await launch();
const failures = [];
try {
  for (const scale of [1, 1.25, 1.5, 2]) {
    const viewport = { width: 1440 / scale, height: 900 / scale };
    const { page, context } = await newPage(browser, viewport, { deviceScaleFactor: scale });
    for (const screen of screens) {
      await open(page, server.base, 'crimson-ink', screen);
      const name = scale * 100 + '-' + screen;
      if (out) await page.screenshot({ path: join(out, name + '.png') });
      if (screen === 'add-files') {
        await page.evaluate(() => {
          const app = window.__peernexus;
          const path = 'Folder/'.repeat(25) + 'final-cut.mp4';
          app.selection = { ...app.selection, files: app.selection.files.map(f => ({ ...f, path })) };
        });
        await page.waitForFunction(() => document.querySelector('[aria-label$="final-cut.mp4"]'));
        if (out) await page.screenshot({ path: join(out, name + '-long.png') });
      }
      const inspect = async () => {
        const issues = await page.evaluate(() => {
          const problems = [];
          if (document.documentElement.scrollWidth > innerWidth + 1) problems.push('page overflow');
          const root = document.querySelector('[role=dialog]') || document;
          const path = root.querySelector('.files-pick tbody td:nth-child(2)');
          if (path) {
            const label = path.firstElementChild || path;
            if (label.scrollWidth > label.clientWidth + 1 || label.clientWidth < 1) problems.push('file path truncated');
          }
          for (const el of root.querySelectorAll('button, a[href], textarea, input, select')) {
            const r = el.getBoundingClientRect();
            if (r.width < 3 || r.height < 3 || el.closest('.sr-only, [aria-hidden=true]')) continue;
            for (let p = el.parentElement; p && p !== document.body; p = p.parentElement) {
              const css = getComputedStyle(p), b = p.getBoundingClientRect();
              if ((css.overflowY === 'hidden' && (r.bottom > b.bottom + 2 || r.top < b.top - 2)) ||
                  (css.overflowX === 'hidden' && (r.right > b.right + 2 || r.left < b.left - 2))) {
                problems.push('clipped ' + (el.ariaLabel || el.innerText || el.id).slice(0, 28) + ' in ' + p.className);
              }
              if (css.position === 'fixed') break;
            }
          }
          return problems;
        });
        for (const issue of issues) failures.push(name + ' ' + page.viewportSize().width + ' ' + issue);
      };
      await inspect();
      await page.setViewportSize({ width: 360, height: 540 });
      await inspect();
      await page.setViewportSize(viewport);
      if (screen === 'settings') {
        const before = await page.evaluate(() => { scrollTo(0, 240); return scrollY; });
        await page.evaluate(() => window.__peernexus.refresh());
        if (before > 0 && await page.evaluate(() => scrollY) === 0) failures.push(name + ' lost scroll');
      }
    }
    await context.close();
  }
} finally {
  await browser.close();
  server.close();
}
if (failures.length) {
  console.error(failures.join('\n'));
  process.exitCode = 1;
} else console.log('Scaling and narrow resize passed on ' + screens.length + ' screens at four scales');

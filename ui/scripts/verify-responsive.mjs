// Every screen at 360, 768 and 1280 px in every theme: nothing scrolls sideways, and no two controls or headings lie on top of each other.
// An overlap is two visible controls (buttons, links, fields, switches, tabs) or two headings whose boxes cross by more than 2 px both ways,
// where neither contains the other and both are on the same layer (a fixed bar over the page is meant to cover it).
//   THEMES=terminal SCREENS=dashboard,settings WIDTHS=360 node scripts/verify-responsive.mjs
import { launch, screens, serve, themes, open } from './lib.mjs';

const widths = (process.env.WIDTHS ?? '360,768,1280').split(',').map(Number);
const heights = { 360: 740, 768: 1024, 1280: 800 };
const onlyThemes = (process.env.THEMES ?? '').split(',').filter(Boolean);
const names = (process.env.SCREENS ?? 'dashboard,shares,party,network,settings,torrent,torrent-files,torrent-peers,torrent-trackers,add,add-files,incoming,player,setup,design').split(',');

const server = await serve();
const browser = await launch();
const failures = [];
let pages = 0;
for (const theme of themes) {
  if (onlyThemes.length && !onlyThemes.includes(theme)) continue;
  for (const width of widths) {
    const context = await browser.newContext({ viewport: { width, height: heights[width] ?? 800 } });
    const page = await context.newPage();
    for (const screen of names) {
      await open(page, server.base, theme, screen);
      pages++;
      const found = await page.evaluate(() => {
        const problems = [];
        const doc = document.documentElement;
        if (doc.scrollWidth > doc.clientWidth + 1) problems.push(`scrolls sideways by ${doc.scrollWidth - doc.clientWidth} px`);
        const sel = 'button, a[href], input, select, textarea, [role=switch], [role=tab], [role=option], h1, h2, h3';
        const layer = (el) => { for (let e = el; e && e !== document.body; e = e.parentElement) { const p = getComputedStyle(e).position; if (p === 'fixed' || p === 'sticky') return 'fixed'; } return 'page'; };
        const clipped = (el) => { for (let e = el.parentElement; e; e = e.parentElement) { const o = getComputedStyle(e); if (o.overflow !== 'visible' && o.overflow !== '') { const r = e.getBoundingClientRect(); const b = el.getBoundingClientRect(); if (b.right < r.left || b.left > r.right || b.bottom < r.top || b.top > r.bottom) return true; } } return false; };
        // an open sheet covers the page on purpose: then only what is inside it is compared
        const sheet = document.querySelector('.sheet, [role=dialog]');
        const items = [...document.querySelectorAll(sel)].filter((el) => !sheet || sheet.contains(el)).map((el) => {
          const r = el.getBoundingClientRect(); const cs = getComputedStyle(el);
          return { el, r, ok: r.width > 2 && r.height > 2 && cs.visibility !== 'hidden' && cs.display !== 'none' && Number(cs.opacity) > 0.05 && !el.closest('[aria-hidden=true]') && !el.closest('.sr-only') && cs.clip !== 'rect(0px, 0px, 0px, 0px)' && !clipped(el) };
        }).filter((i) => i.ok);
        const label = (el) => `${el.tagName.toLowerCase()}${el.getAttribute('aria-label') ? `[${el.getAttribute('aria-label')}]` : ''}"${(el.textContent || el.value || '').trim().slice(0, 24)}"`;
        for (let i = 0; i < items.length; i++) for (let j = i + 1; j < items.length; j++) {
          const a = items[i], b = items[j];
          if (a.el.contains(b.el) || b.el.contains(a.el)) continue;
          if (layer(a.el) !== layer(b.el)) continue;
          const w = Math.min(a.r.right, b.r.right) - Math.max(a.r.left, b.r.left);
          const h = Math.min(a.r.bottom, b.r.bottom) - Math.max(a.r.top, b.r.top);
          if (w > 2 && h > 2) problems.push(`${label(a.el)} overlaps ${label(b.el)} (${Math.round(w)} x ${Math.round(h)} px)`);
        }
        return problems;
      });
      for (const p of found.slice(0, 6)) failures.push(`${theme} ${width}px ${screen}: ${p}`);
    }
    await context.close();
  }
}
await browser.close();
server.close();
if (failures.length) { for (const f of failures) console.error(f); console.error(`${failures.length} problem(s) on ${pages} pages`); process.exit(1); }
console.log(`responsive: ${pages} pages at ${widths.join(', ')} px, nothing overflows or overlaps`);

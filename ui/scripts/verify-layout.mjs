// Checks that hold in every theme on every screen, in a real browser. Exits non-zero on the first failure.
//  1. a torrent name is one line with an ellipsis, never wrapped (Terminal included)
//  2. nothing makes the page scroll sideways (phone width included)
//  3. the theme's own display and body fonts are loaded, not a fallback
//  4. the QR code on the Shares screen decodes to the sample link
import { PNG } from 'pngjs';
import jsQR from 'jsqr';
import { desktop, launch, newPage, open, screens, serve, themes } from './lib.mjs';

const SAMPLE = 'peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix#k=a1c9d4e07b2f&p=203.0.113.17:51000';
const server = await serve();
const browser = await launch();
const failures = [];
let checks = 0;
const check = (ok, message) => { checks++; if (!ok) failures.push(message); };

for (const theme of themes) {
  for (const [screen, [, viewport]] of Object.entries(screens)) {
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
    if (screen === 'dashboard' || screen === 'phone') {
      const long = names.find((n) => n.text.length > 60);
      check(long !== undefined, `${where}: the long sample name is on the screen`);
      const clipped = await page.$$eval('.torrents .tname', (els) => els.some((e) => e.scrollWidth > e.clientWidth));
      check(clipped, `${where}: the long name is cut with an ellipsis (it does not fit, as designed)`);
    }
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    check(overflow <= 0, `${where}: page scrolls sideways by ${overflow}px`);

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

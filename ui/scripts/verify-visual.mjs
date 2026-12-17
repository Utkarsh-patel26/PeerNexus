// Visual regression with a perceptual hash: every screen in every theme at its width is drawn (one still frame, the same
// way every time) and reduced to a 16 x 16 grey picture whose "difference hash" is 256 bits. A change that moves or removes
// a block of the page flips many bits; the anti-aliasing of one machine against another flips a few. The hashes are
// committed in tests/visual-baselines.json (13 KB, where the pictures would be 15 MB).
//   node scripts/verify-visual.mjs            compare with the baselines, fail when a page differs by more than the tolerance
//   node scripts/verify-visual.mjs --update   write the baselines (CI does it on request: the "Update visual baselines" run)
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { PNG } from 'pngjs';
import { desktop, fitToPage, launch, newPage, open, root, screens, serve, themes } from './lib.mjs';

const FILE = join(root, 'tests', 'visual-baselines.json');
const TOLERANCE = 38; // of 256 bits: about 15 %. Measured between this machine and the CI runner, see docs/ui/README
const update = process.argv.includes('--update');
const onlyThemes = (process.env.THEMES ?? '').split(',').filter(Boolean);
const onlyScreens = (process.env.SCREENS ?? '').split(',').filter(Boolean);

/** 17 x 16 box-averaged grey values, then a bit per neighbouring pair that gets darker to the right */
function hash(png) {
  const W = 17, H = 16;
  const grey = new Float64Array(W * H);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const x0 = Math.floor((x * png.width) / W), x1 = Math.max(x0 + 1, Math.floor(((x + 1) * png.width) / W));
    const y0 = Math.floor((y * png.height) / H), y1 = Math.max(y0 + 1, Math.floor(((y + 1) * png.height) / H));
    let sum = 0, n = 0;
    for (let yy = y0; yy < y1; yy += 3) for (let xx = x0; xx < x1; xx += 3) { const i = (yy * png.width + xx) * 4; sum += 0.299 * png.data[i] + 0.587 * png.data[i + 1] + 0.114 * png.data[i + 2]; n++; }
    grey[y * W + x] = sum / n;
  }
  let bits = '';
  for (let y = 0; y < H; y++) for (let x = 0; x < W - 1; x++) bits += grey[y * W + x] > grey[y * W + x + 1] ? '1' : '0';
  let hex = '';
  for (let i = 0; i < bits.length; i += 4) hex += parseInt(bits.slice(i, i + 4), 2).toString(16);
  return hex;
}
const distance = (a, b) => { let d = 0; for (let i = 0; i < a.length; i++) { let v = parseInt(a[i], 16) ^ parseInt(b[i], 16); while (v) { d += v & 1; v >>= 1; } } return d; };

const server = await serve();
const browser = await launch();
const baselines = existsSync(FILE) ? JSON.parse(readFileSync(FILE, 'utf8')) : {};
const found = {};
const failures = [];
let compared = 0;
for (const theme of themes) {
  if (onlyThemes.length && !onlyThemes.includes(theme)) continue;
  for (const [screen, [, viewport]] of Object.entries(screens)) {
    if (onlyScreens.length && !onlyScreens.includes(screen)) continue;
    const key = `${theme}/${screen}`;
    const { context, page } = await newPage(browser, viewport ?? desktop);
    await open(page, server.base, theme, screen);
    await fitToPage(page);
    const h = hash(PNG.sync.read(await page.screenshot({ fullPage: false })));
    found[key] = h;
    if (!update) {
      compared++;
      if (!baselines[key]) failures.push(`${key}: no baseline (run the "Update visual baselines" workflow and commit tests/visual-baselines.json)`);
      else if (distance(h, baselines[key]) > TOLERANCE) failures.push(`${key}: differs from its baseline by ${distance(h, baselines[key])} of 256 bits (tolerance ${TOLERANCE})`);
    }
    await context.close();
  }
}
await browser.close();
server.close();
if (update) {
  const merged = { ...baselines, ...found };
  writeFileSync(FILE, JSON.stringify(Object.fromEntries(Object.entries(merged).sort()), null, 1) + '\n');
  console.log(`visual: wrote ${Object.keys(found).length} baselines to tests/visual-baselines.json`);
} else if (failures.length) {
  for (const f of failures) console.error(f);
  console.error(`${failures.length} of ${compared} pages differ`);
  process.exit(1);
} else console.log(`visual: ${compared} pages within ${TOLERANCE} bits of their baselines`);

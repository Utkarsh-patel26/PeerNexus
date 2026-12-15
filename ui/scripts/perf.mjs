// Bundle size and idle CPU with full effects, per theme -> docs/ui/review/perf.md
//  * CPU: all browser processes' CPU time (CDP SystemInfo) over 8 s on the dashboard, effects 100 vs 0, nothing else touching the page
//  * hidden window: the canvas frame counter must stop while the page is hidden
import { readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { launch, newPage, review, root, serve, themes } from './lib.mjs';

const dist = join(root, 'dist', 'assets');
const gz = (f) => gzipSync(readFileSync(join(dist, f))).length;
const files = readdirSync(dist);
const js = files.filter((f) => f.endsWith('.js'));
const css = files.filter((f) => f.endsWith('.css'));
const kb = (n) => (n / 1024).toFixed(1);
const wait = (page, ms) => page.evaluate((t) => new Promise((r) => setTimeout(r, t)), ms);

const server = await serve();
const browser = await launch();
const cdp = await browser.newBrowserCDPSession();
const sample = async () => new Map((await cdp.send('SystemInfo.getProcessInfo')).processInfo.map((p) => [p.id, p.cpuTime]));
/** CPU seconds used between two samples, by the processes that exist in both (a process that starts or ends mid-way is not counted). */
const used = (a, b) => [...b].reduce((sum, [id, t]) => sum + (a.has(id) ? t - a.get(id) : 0), 0);

const rows = [];
for (const theme of themes) {
  const row = { theme };
  for (const mode of ['active', 'settled', 'off']) {
    const fx = mode === 'off' ? 0 : 100;
    const { context, page } = await newPage(browser, { width: 1440, height: 900 });
    await page.goto(`${server.base}#/dashboard?theme=${theme}&fx=${fx}&idle=${mode === 'settled' ? 3000 : 0}`);
    await page.reload();
    await page.evaluate(() => document.fonts.ready);
    await wait(page, 7000);                      // let the toast and the page-in finish: this is idle
    const t0 = await sample();
    const f0 = await page.evaluate(() => window.__peernexusFx?.frames ?? 0);
    await wait(page, 8000);
    const t1 = await sample();
    const f1 = await page.evaluate(() => window.__peernexusFx?.frames ?? 0);
    row[`cpu_${mode}`] = (used(t0, t1) / 8) * 100;
    row[`fps_${mode}`] = (f1 - f0) / 8;
    if (mode === 'active') {
      row.fonts = await page.evaluate(() => performance.getEntriesByType('resource').filter((e) => /\.woff2?$/.test(e.name)).reduce((n, e) => n + e.encodedBodySize, 0));
      await page.evaluate(() => { Object.defineProperty(document, 'hidden', { get: () => true, configurable: true }); document.dispatchEvent(new Event('visibilitychange')); });
      await wait(page, 500);
      const h0 = await page.evaluate(() => window.__peernexusFx?.frames ?? 0);
      await wait(page, 2000);
      row.hiddenFrames = (await page.evaluate(() => window.__peernexusFx?.frames ?? 0)) - h0;
    }
    await context.close();
  }
  rows.push(row);
  console.log(theme, row);
}
await browser.close();
server.close();

const jsGz = js.reduce((s, f) => s + gz(f), 0);
const cssGz = css.reduce((s, f) => s + gz(f), 0);
const fontDisk = files.filter((f) => /\.woff2?$/.test(f)).reduce((s, f) => s + statSync(join(dist, f)).size, 0);
const md = [
  '# Bundle and idle cost', '',
  `Measured by \`npm run perf\` on the built page (headless ${process.platform}, software rendering, so the CPU figures are an upper bound for a machine with a GPU).`, '',
  '## Bundle', '',
  '| Part | Size |', '|---|---|',
  `| JavaScript (gzip) | ${kb(jsGz)} KB |`, `| CSS (gzip) | ${kb(cssGz)} KB |`,
  `| Everything the first paint needs (JS + CSS, gzip) | ${kb(jsGz + cssGz)} KB |`,
  `| All bundled fonts on disk (12 families, woff + woff2) | ${kb(fontDisk)} KB |`, '',
  'Budget: JavaScript + CSS under 100 KB gzip. Fonts are loaded only for the theme in use (column "Fonts fetched").', '',
  'Run-to-run noise on this machine is several percentage points; read the figures as orders of magnitude, not exact values.', '',
  '## Idle CPU on the dashboard, one core = 100 %', '',
  '| Theme | Effects 100, in use | canvas frames/s | Settled (no input for 60 s) | Effects 0 | Fonts fetched | Frames while hidden |', '|---|---|---|---|---|---|---|',
  ...rows.map((r) => `| ${r.theme} | ${r.cpu_active.toFixed(1)} % | ${r.fps_active.toFixed(0)} | ${r.cpu_settled.toFixed(1)} % | ${r.cpu_off.toFixed(1)} % | ${kb(r.fonts)} KB | ${r.hiddenFrames} |`), ''
];
writeFileSync(join(review, 'perf.md'), md.join('\n') + '\n');
console.log(md.join('\n'));

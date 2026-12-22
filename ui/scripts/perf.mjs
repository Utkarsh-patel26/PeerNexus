// Bundle size and idle CPU with full effects, per theme.
//  * CPU: all browser processes' CPU time (CDP SystemInfo), median of three 4 s windows on the dashboard, effects 70 vs 0
//  * fails (exit 1) when any theme is over the budget at effects 70, in use or settled; no ambient animation may run while hidden
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { launch, newPage, serve, themes, uiDist } from './lib.mjs';

const dist = join(uiDist, 'assets');
const gz = (f) => gzipSync(readFileSync(join(dist, f))).length;
const files = readdirSync(dist);
const js = files.filter((f) => f.endsWith('.js'));
const css = files.filter((f) => f.endsWith('.css'));
const kb = (n) => (n / 1024).toFixed(1);
/** Ambient (infinite) animations that are actually running: zero when settled, hidden or switched off. */
const running = (page) => page.evaluate(() => document.getAnimations().filter((a) => a.playState === 'running' && a.effect?.getTiming().iterations === Infinity).length);
/** Budget: idle CPU with effects at 70, as a percentage of one core, for every theme. PERF_BUDGET overrides it (to prove the check fails). */
const BUDGET = Number(process.env.PERF_BUDGET ?? 3);
const wait = (page, ms) => page.evaluate((t) => new Promise((r) => setTimeout(r, t)), ms);

const server = await serve();
const browser = await launch();
const cdp = await browser.newBrowserCDPSession();
const sample = async () => new Map((await cdp.send('SystemInfo.getProcessInfo')).processInfo.map((p) => [p.id, p.cpuTime]));
/** CPU seconds used between two samples, by the processes that exist in both (a process that starts or ends mid-way is not counted). */
const used = (a, b) => [...b].reduce((sum, [id, t]) => sum + (a.has(id) ? t - a.get(id) : 0), 0);

const rows = [];
const initialAssets = new Set();
for (const theme of themes) {
  const row = { theme };
  for (const mode of ['active', 'settled', 'off']) {
    const fx = mode === 'off' ? 0 : 70;
    const { context, page } = await newPage(browser, { width: 1440, height: 900 });
    await page.goto(`${server.base}#/dashboard?theme=${theme}&fx=${fx}&demo=1&idle=${mode === 'settled' ? 3000 : 0}`);
    await page.reload();
    await page.evaluate(() => document.fonts.ready);
    await wait(page, 7000);                      // let the toast and the page-in finish: this is idle
    // Three 4 s windows; the median is the figure, so one noisy window (another process on the machine) does not decide
    const windows = [];
    for (let k = 0; k < 3; k++) {
      const t0 = await sample();
      await wait(page, 4000);
      windows.push((used(t0, await sample()) / 4) * 100);
    }
    row[`cpu_${mode}`] = windows.sort((x, y) => x - y)[1];
    row[`anim_${mode}`] = await running(page);
    if (mode === 'active') {
      const assets = await page.evaluate(() => performance.getEntriesByType('resource').map(e => new URL(e.name).pathname.split('/').pop()));
      for (const file of assets) initialAssets.add(file);
      row.fonts = await page.evaluate(() => performance.getEntriesByType('resource').filter((e) => /\.woff2?$/.test(e.name)).reduce((n, e) => n + e.encodedBodySize, 0));
      await page.evaluate(() => { Object.defineProperty(document, 'hidden', { get: () => true, configurable: true }); document.dispatchEvent(new Event('visibilitychange')); });
      await wait(page, 500);
      row.hiddenAnimations = await running(page);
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
const initialGz = [...js, ...css].filter(f => initialAssets.has(f)).reduce((s, f) => s + gz(f), 0);
const fontDisk = files.filter((f) => /\.woff2?$/.test(f)).reduce((s, f) => s + statSync(join(dist, f)).size, 0);
const md = [
  '# Bundle and idle cost', '',
  `Measured by \`npm run perf\` on the built page (${process.platform}, ${process.env.PERF_HEADED === "1" ? "headed" : "headless"}).`, '',
  '## Bundle', '',
  '| Part | Size |', '|---|---|',
  `| JavaScript (gzip) | ${kb(jsGz)} KB |`, `| CSS (gzip) | ${kb(cssGz)} KB |`,
  `| Dashboard JS + CSS fetched (gzip) | ${kb(initialGz)} KB |`,
  `| All bundled fonts on disk (12 families) | ${kb(fontDisk)} KB |`, '',
  'The dashboard budget is 100 KB gzip for JavaScript and CSS combined. Fonts are loaded only for the theme in use (column "Fonts fetched").', '',
  'Run-to-run noise on this machine is several percentage points; read the figures as orders of magnitude, not exact values.', '',
  '## Idle CPU on the dashboard, one core = 100 %', '',
  '| Theme | Effects 70, in use | ambient animations running | Settled | Effects 0 | Fonts fetched | Animations running while hidden |', '|---|---|---|---|---|---|---|',
  ...rows.map((r) => `| ${r.theme} | ${r.cpu_active.toFixed(1)} % | ${r.anim_active} | ${r.cpu_settled.toFixed(1)} % | ${r.cpu_off.toFixed(1)} % | ${kb(r.fonts)} KB | ${r.hiddenAnimations} |`), ''
];
console.log(md.join('\n'));

const over = rows.filter((r) => r.cpu_active > BUDGET || r.cpu_settled > BUDGET || r.hiddenAnimations > 0 || r.anim_off > 0);
if (over.length) {
  for (const r of over) console.error(`FAIL ${r.theme}: in use ${r.cpu_active.toFixed(1)} %, settled ${r.cpu_settled.toFixed(1)} % (budget ${BUDGET} %), running while hidden ${r.hiddenAnimations}`);
  process.exit(1);
}
console.log(`perf budget met: every theme at or below ${BUDGET} % of one core at effects 70`);

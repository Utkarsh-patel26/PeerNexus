// Shared by the screenshot, layout-check, clip and perf scripts: serve the built page on a local port and drive an installed Chrome or Edge.
import { createServer } from 'node:http';
import { existsSync, readFileSync } from 'node:fs';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

export const root = join(fileURLToPath(new URL('.', import.meta.url)), '..');
export const review = join(root, '..', 'docs', 'ui', 'review');
export const themes = ['crimson-ink', 'neon-district', 'sakura-dusk', 'manga-panel', 'blue-hour', 'terminal'];
/** name -> [hash route, viewport] */
const H1 = '01a3f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1'; // the first demo torrent
const MAGNET = 'magnet:?xt=urn:btih:3a2f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1a&dn=Big+Buck+Bunny+%282008%29+1080p&xl=926941184&tr=udp%3A%2F%2Ftracker.example.org%3A6969%2Fannounce&tr=https%3A%2F%2Ftracker2.example.org%2Fannounce';
const phone = { width: 390, height: 844 };
/** name -> [hash route (with its own parameters), viewport, a step to take once the page is up] */
export const screens = {
  dashboard: ['dashboard'], shares: ['shares'], party: ['party'], network: ['network'], settings: ['settings'],
  torrent: [`torrent/${H1}/overview`], 'torrent-files': [`torrent/${H1}/files`], 'torrent-peers': [`torrent/${H1}/peers`], 'torrent-trackers': [`torrent/${H1}/trackers`],
  add: ['add'], 'add-files': [`add?link=${encodeURIComponent(MAGNET)}`, undefined, 'files'], incoming: [`incoming?link=${encodeURIComponent(MAGNET)}`],
  player: ['player'], setup: ['setup'], 'empty-torrents': ['dashboard', undefined, 'empty'], 'empty-shares': ['shares', undefined, 'empty'],
  palette: ['dashboard', undefined, 'palette'], toasts: ['dashboard', undefined, 'toast'], offline: ['dashboard', undefined, 'offline'], dropping: ['dashboard', undefined, 'drop'],
  phone: ['dashboard', phone], 'phone-torrent': [`torrent/${H1}/overview`, phone], 'phone-files': [`torrent/${H1}/files`, phone], 'phone-peers': [`torrent/${H1}/peers`, phone],
  'phone-add': [`add?link=${encodeURIComponent(MAGNET)}`, phone], 'phone-player': ['player', phone], 'phone-shares': ['shares', phone], 'phone-party': ['party', phone],
  'phone-network': ['network', phone], 'phone-settings': ['settings', phone], 'phone-palette': ['dashboard', phone, 'palette'], 'phone-offline': ['dashboard', phone, 'offline'],
  design: ['design']
};

/** Extra URL parameters or a keystroke a screen needs, by its tag */
const steps = {
  // the sheet submits the link and leaves; the chooser opens when the file list is in
  files: { after: (page) => page.locator('.add-sheet input[type=checkbox]').first().waitFor() },
  empty: { params: { empty: '1' } }, toast: { params: { toast: '1' } }, offline: { params: { offline: '1' } },
  palette: { after: (page) => page.keyboard.press('Control+k') },
  drop: { after: (page) => page.evaluate(() => { window.__peernexus.dragging = true; }) }
};
export const desktop = { width: 1440, height: 900 };
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.woff': 'font/woff' };

// An isolated production build can be checked without replacing the desktop staging directory.
export const uiDist = process.env.PEERNEXUS_UI_DIST || join(root, 'dist');

export async function serve() {
  const dist = uiDist;
  const server = createServer((req, res) => {
    const path = normalize(join(dist, req.url === '/' ? 'index.html' : decodeURIComponent(req.url.split('?')[0])));
    if (!path.startsWith(dist) || !existsSync(path)) return res.writeHead(404).end();
    res.writeHead(200, { 'Content-Type': types[extname(path)] ?? 'application/octet-stream' }).end(readFileSync(path));
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  return { base: `http://127.0.0.1:${server.address().port}/`, close: () => server.close() };
}

/** PERF_HEADED=1 opens a real window, with the GPU compositing a user would have; the default is headless. */
export async function launch() {
  const headless = process.env.PERF_HEADED !== '1';
  for (const channel of ['msedge', 'chrome']) {
    try {
      return await chromium.launch({ channel, headless });
    } catch {
      // try the next installed browser
    }
  }
  throw new Error('no installed Chrome or Edge found');
}

/** Open a route in a theme. `still` draws one frame of the art and stops, so screenshots are the same every time. */
export async function open(page, base, theme, screen, { still = true, fx } = {}) {
  const [route, , tag] = screens[screen];
  const step = steps[tag] ?? {};
  const params = new URLSearchParams({ theme, demo: '1', ...(step.params ?? {}) });
  if (still) params.set('still', '1');
  if (fx !== undefined) params.set('fx', String(fx));
  // a full load each time: the parameters are read once at start, and some routes rewrite the address straight away
  await page.goto('about:blank');
  await page.goto(`${base}#/${route}${route.includes('?') ? '&' : '?'}${params}`);
  await page.waitForFunction((id) => document.documentElement.dataset.theme === id, theme);
  await page.evaluate(() => document.fonts.ready);
  // the demo engine answers from memory; give the first poll a moment, then do the step
  await page.waitForFunction(() => window.__peernexus && (window.__peernexus.loaded || window.__peernexus.connection !== 'online'), null, { timeout: 5000 }).catch(() => {});
  await frames(page);
  if (step.after) { await step.after(page); await frames(page); }
}

const frames = (page) => page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));

/** Grow the window to the whole page, so the fixed backdrop covers all of it in a full-page screenshot. */
export async function fitToPage(page) {
  const height = await page.evaluate(() => Math.max(document.documentElement.scrollHeight, window.innerHeight));
  const size = page.viewportSize();
  if (height > size.height) {
    await page.setViewportSize({ width: size.width, height });
    await frames(page);
  }
}

export async function newPage(browser, viewport = desktop, extra = {}) {
  const context = await browser.newContext({ viewport, deviceScaleFactor: 1, ...extra });
  await context.addInitScript(() => localStorage.setItem('peernexus.dev', '1'));
  return { context, page: await context.newPage() };
}

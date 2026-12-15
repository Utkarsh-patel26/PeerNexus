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
export const screens = {
  dashboard: ['dashboard'], torrent: ['torrent/a1'], shares: ['shares'], party: ['party'], network: ['network'], settings: ['settings'],
  add: ['add'], player: ['player'], setup: ['setup'], 'empty-torrents': ['empty-torrents'], 'empty-shares': ['empty-shares'],
  phone: ['dashboard', { width: 390, height: 844 }], design: ['design']
};
export const desktop = { width: 1440, height: 900 };
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.woff': 'font/woff' };

export async function serve() {
  const dist = join(root, 'dist');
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
  const [route] = screens[screen];
  const params = new URLSearchParams({ theme });
  if (still) params.set('still', '1');
  if (fx !== undefined) params.set('fx', String(fx));
  await page.goto(`${base}#/${route}?${params}`);
  await page.reload();
  await page.waitForFunction((id) => document.documentElement.dataset.theme === id, theme);
  await page.evaluate(() => document.fonts.ready);
  await frames(page);
}

export const frames = (page) => page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));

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

// Screenshots of every screen in every theme, for the design review: docs/ui/review/<theme>-<screen>.png
// Serves the built page (npm run build first) on a local port and drives an installed Chrome or Edge; no browser is
// downloaded and nothing leaves this machine.
import { createServer } from 'node:http';
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

const root = join(fileURLToPath(new URL('.', import.meta.url)), '..');
const dist = join(root, 'dist');
const out = join(root, '..', 'docs', 'ui', 'review');
const themes = ['crimson-ink', 'neon-district', 'sakura-dusk', 'manga-panel', 'blue-hour', 'terminal'];
const screens = ['dashboard', 'torrent', 'share', 'settings', 'design'];
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml' };

const server = createServer((req, res) => {
  const path = normalize(join(dist, req.url === '/' ? 'index.html' : req.url.split('?')[0]));
  if (!path.startsWith(dist) || !existsSync(path)) {
    res.writeHead(404).end();
    return;
  }
  res.writeHead(200, { 'Content-Type': types[extname(path)] ?? 'application/octet-stream' }).end(readFileSync(path));
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const base = `http://127.0.0.1:${server.address().port}/`;

const channels = ['msedge', 'chrome'];
let browser;
for (const channel of channels) {
  try {
    browser = await chromium.launch({ channel });
    break;
  } catch {
    // try the next installed browser
  }
}
if (!browser) throw new Error('no installed Chrome or Edge found');

mkdirSync(out, { recursive: true });
const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
for (const theme of themes) {
  for (const screen of screens) {
    await page.goto(`${base}#/${screen}?theme=${theme}`);
    await page.reload();
    await page.waitForFunction((id) => document.documentElement.dataset.theme === id, theme);
    await page.evaluate(() => document.fonts.ready);
    await page.screenshot({ path: join(out, `${theme}-${screen}.png`), fullPage: true });
    console.log(`${theme}-${screen}.png`);
  }
}
await browser.close();
server.close();

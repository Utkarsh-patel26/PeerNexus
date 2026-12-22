// Count actual demo transport reads while the page is visible, hidden and restored.
// Run with npm run build && node scripts/verify-visibility.mjs. Use --measure to collect a baseline.
import { launch, newPage, serve, screens, desktop } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  for (const screen of ['torrent', 'shares', 'player', 'party']) {
    const { context, page } = await newPage(browser, desktop);
    const errors = [];
    page.on('pageerror', e => errors.push(e.message));
    await page.goto(server.base + '#/' + screens[screen][0] + '?demo=1&still=1');
    await page.waitForFunction(() => window.__peernexus?.loaded);
    await page.waitForTimeout(500);
    await page.evaluate(() => {
      const client = window.__peernexus.client;
      const get = client.get.bind(client);
      window.reads = [];
      client.get = (path, ...rest) => {
        window.reads.push(path);
        return get(path, ...rest);
      };
      window.setHidden = hidden => {
        Object.defineProperty(document, 'hidden', { configurable: true, value: hidden });
        document.dispatchEvent(new Event('visibilitychange'));
      };
      window.setHidden(true);
    });
    await page.waitForTimeout(5500);
    const hidden = await page.evaluate(() => {
      const reads = window.reads.splice(0);
      window.setHidden(false);
      return reads;
    });
    await page.waitForTimeout(500);
    const restored = await page.evaluate(() => window.reads);
    console.log(JSON.stringify({ screen, hidden: hidden.length, restored: restored.length, errors }));
    if (errors.length || (!process.argv.includes('--measure') &&
        (hidden.length || !restored.includes('/api/torrents') || restored.length < 3))) process.exitCode = 1;
    await context.close();
  }
} finally {
  await browser.close();
  server.close();
}

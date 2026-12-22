// Measure actual dashboard refreshes with a constant queue and with one active row.
// The demo transport encodes and decodes each response just like an HTTP snapshot.
import { launch, newPage, serve, desktop } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const { page, context } = await newPage(browser, desktop);
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.goto(server.base + '#/dashboard?demo=1&still=1');
  await page.waitForFunction(() => window.__peernexus?.loaded);
  const samples = await page.evaluate(async () => {
    const app = window.__peernexus;
    const demo = app.picked.demo;
    const get = app.client.get.bind(app.client);
    let tick = 0;
    app.client.get = async (path, ...args) => {
      const data = await get(path, ...args);
      if (path === '/api/stats') data.uptime = ++tick;
      return data;
    };
    const seed = demo.state.rows[0];
    const samples = [];
    for (const size of [100, 1000]) {
      const rows = Array.from({ length: size }, (_, i) => ({
        ...seed, hash: i.toString(16).padStart(40, '0'), name: 'Fixture ' + i
      }));
      demo.state.rows = rows;
      await app.refresh();
      const height = () => document.querySelector('table.torrents').offsetHeight;
      if (!(height() > 0) || document.querySelectorAll('table.torrents tbody tr').length !== size)
        throw new Error('expected the complete queue');
      for (const active of [false, true]) {
        for (let trial = -2; trial < 9; trial++) {
          const before = app.torrents;
          if (active) rows[0].peers++;
          const start = performance.now();
          await app.refresh();
          height();
          const ms = performance.now() - start;
          if (app.torrents[0].peers !== rows[0].peers || app.stats.uptime !== tick)
            throw new Error('stale data');
          const reused = app.torrents.filter((row, i) => row === before[i]).length;
          if (trial >= 0) samples.push({ size, active, trial, ms: +ms.toFixed(2), reused });
        }
      }
    }
    return samples;
  });
  console.log(JSON.stringify(samples));
  if (errors.length) throw new Error(errors.join(', '));
  await context.close();
} finally {
  await browser.close();
  server.close();
}

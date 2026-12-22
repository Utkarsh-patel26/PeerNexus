import { serve, launch } from './lib.mjs';

// Count one-second UI intervals without changing the engine's reconnect timers.
const server = await serve();
const browser = await launch();
try {
  const page = await browser.newPage();
  await page.addInitScript(() => {
    const intervals = new Set();
    const start = window.setInterval.bind(window);
    const stop = window.clearInterval.bind(window);
    window.setInterval = (fn, delay, ...args) => {
      const id = start(fn, delay, ...args);
      if (delay === 1000) intervals.add(id);
      return id;
    };
    window.clearInterval = id => { intervals.delete(id); stop(id); };
    window.intervalCount = () => intervals.size;
  });
  await page.goto(server.base + '#/dashboard?demo=1&still=1');
  await page.waitForFunction(() => window.__peernexus?.loaded);
  const counts = await page.evaluate(async () => {
    const app = window.__peernexus;
    app.refresh = async () => {}; // Keep demo polling from overriding the simulated state.
    const results = [window.intervalCount()];
    for (const [connection, hidden] of [['reconnecting', false], ['reconnecting', true],
      ['reconnecting', false], ['online', false]]) {
      app.connection = connection;
      Object.defineProperty(document, 'hidden', { configurable: true, value: hidden });
      document.dispatchEvent(new Event('visibilitychange'));
      await new Promise(resolve => requestAnimationFrame(resolve));
      results.push(window.intervalCount());
    }
    return results;
  });
  console.log('online, reconnecting, hidden, restored, online', counts);
  if (counts.join() !== '0,1,0,1,0') process.exitCode = 1;
} finally {
  await browser.close();
  server.close();
}

// One short clip per theme showing its motion signature: docs/ui/review/motion-<theme>.mp4 (needs ffmpeg with libx264 and an installed Chrome or Edge).
// The page runs with full effects: the completion toast fires 1.4 s after the dashboard opens, then we hover and change page.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { launch, review, serve, themes } from './lib.mjs';

const only = process.argv.slice(2);
const server = await serve();
const browser = await launch();
mkdirSync(review, { recursive: true });
const wait = (page, ms) => page.evaluate((t) => new Promise((r) => setTimeout(r, t)), ms);

for (const theme of themes) {
  if (only.length && !only.includes(theme)) continue;
  const dir = mkdtempSync(join(tmpdir(), 'pn-clip-'));
  const context = await browser.newContext({ viewport: { width: 1100, height: 700 }, recordVideo: { dir, size: { width: 1100, height: 700 } } });
  await context.addInitScript(() => localStorage.setItem('peernexus.dev', '1'));
  const page = await context.newPage();
  await page.goto(`${server.base}#/dashboard?theme=${theme}&fx=100&demo=1`);
  await page.reload();
  await page.evaluate(() => document.fonts.ready);
  await wait(page, 2600);                                   // page-in motion, then the completion toast
  await page.hover('.nav a[href="#/shares"]');              // hover effect
  await wait(page, 600);
  await page.click('.nav a[href="#/shares"]');              // page transition
  await wait(page, 1900);
  await page.hover('.hero-actions .btn');
  await wait(page, 500);
  await page.click('.nav a[href="#/dashboard"]');
  await wait(page, 1900);
  await context.close();
  const webm = join(dir, readdirSync(dir).find((f) => f.endsWith('.webm')));
  const out = join(review, `motion-${theme}.mp4`);
  execFileSync('ffmpeg', ['-y', '-loglevel', 'error', '-i', webm, '-an', '-c:v', 'libx264', '-crf', '30', '-preset', 'slow', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', out]);
  rmSync(dir, { recursive: true, force: true });
  console.log(`motion-${theme}.mp4`);
}
await browser.close();
server.close();

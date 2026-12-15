// Screenshots of every screen in every theme: docs/ui/review/<theme>-<screen>.webp (npm run build first; needs ffmpeg to compress them).
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { desktop, fitToPage, launch, newPage, open, review, screens, serve, themes } from './lib.mjs';

const only = process.argv.slice(2);
const server = await serve();
/** SCREENS=dashboard,phone limits the run; the committed review set is `npm run screenshots:review` */
const wanted = (process.env.SCREENS ?? '').split(',').filter(Boolean);
const browser = await launch();
mkdirSync(review, { recursive: true });
const tmp = mkdtempSync(join(tmpdir(), 'pn-shot-'));
let count = 0;
for (const theme of themes) {
  if (only.length && !only.includes(theme)) continue;
  for (const [screen, [, viewport]] of Object.entries(screens)) {
    if (wanted.length && !wanted.includes(screen)) continue;
    const { context, page } = await newPage(browser, viewport ?? desktop);
    await open(page, server.base, theme, screen);
    await fitToPage(page);
    const png = join(tmp, `${theme}-${screen}.png`);
    await page.screenshot({ path: png });
    execFileSync('ffmpeg', ['-y', '-loglevel', 'error', '-i', png, '-c:v', 'libwebp', '-quality', '86', '-compression_level', '6', join(review, `${theme}-${screen}.webp`)]);
    await context.close();
    count++;
  }
}
rmSync(tmp, { recursive: true, force: true });
await browser.close();
server.close();
console.log(`${count} screenshots in docs/ui/review`);

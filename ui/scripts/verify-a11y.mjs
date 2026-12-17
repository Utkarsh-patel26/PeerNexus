// Accessibility check with axe-core on every screen in every theme (desktop and phone widths come from the screen list).
// Any violation fails the run; each is printed once with the rule, the elements and the theme/screen. Exits non-zero on a violation.
//   THEMES=a,b and SCREENS=x,y narrow a run; CI runs everything.
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { desktop, launch, newPage, open, screens, serve, themes } from './lib.mjs';

const require = createRequire(import.meta.url);
const axeSource = readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const server = await serve();
const browser = await launch();
const onlyThemes = (process.env.THEMES ?? '').split(',').filter(Boolean);
const onlyScreens = (process.env.SCREENS ?? '').split(',').filter(Boolean);
const found = new Map();
let runs = 0;

for (const theme of themes) {
  if (onlyThemes.length && !onlyThemes.includes(theme)) continue;
  for (const [screen, [, viewport]] of Object.entries(screens)) {
    if (onlyScreens.length && !onlyScreens.includes(screen)) continue;
    if (screen === 'design') continue; // the design page is a specimen sheet, not a screen of the app
    const { context, page } = await newPage(browser, viewport ?? desktop);
    await open(page, server.base, theme, screen);
    await page.evaluate(axeSource);
    const result = await page.evaluate(() => axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice'] } }));
    runs++;
    for (const v of result.violations) {
      const key = `${v.id}`;
      const entry = found.get(key) ?? { help: v.help, where: new Map() };
      for (const node of v.nodes) {
        const detail = node.any?.[0]?.message ?? '';
        const target = node.target.join(' ') + (v.id === 'color-contrast' ? ` — ${detail}` : '');
        const list = entry.where.get(target) ?? [];
        list.push(`${theme}/${screen}`);
        entry.where.set(target, list);
      }
      found.set(key, entry);
    }
    await context.close();
  }
}
await browser.close();
server.close();
if (found.size) {
  for (const [id, { help, where }] of found) {
    console.error(`\n${id}: ${help} (${where.size} element(s))`);
    for (const [target, at] of [...where].slice(0, 8)) console.error(`  ${target}\n    ${[...new Set(at)].slice(0, 4).join(', ')}${new Set(at).size > 4 ? ` … ${new Set(at).size} places` : ''}`);
  }
  console.error(`\n${found.size} kind(s) of accessibility violation in ${runs} page(s)`);
  process.exit(1);
}
console.log(`axe-core: 0 violations in ${runs} pages (${onlyThemes.length || themes.length} themes)`);

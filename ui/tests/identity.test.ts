import { describe, expect, it } from 'vitest';
import { existsSync, readFileSync } from 'node:fs';
import { DEFAULT_THEME, fontFamilies, themes } from '../src/lib/themes';

const distinct = <T>(values: T[]) => new Set(values).size === values.length;

describe('the six themes are different designs, not recolours', () => {
  it('each has its own look, art, chart, motion signature and display font', () => {
    for (const key of ['style', 'art', 'chart', 'motion'] as const) {
      expect(distinct(themes.map((t) => t[key])), key).toBe(true);
    }
    expect(distinct(themes.map((t) => t.fonts.display)), 'display font').toBe(true);
  });

  it('any two themes differ in at least six structural properties', () => {
    const props = (t: (typeof themes)[number]) => [t.style, t.art, t.chart, t.motion, t.fonts.display, t.fonts.body, t.radius, t.border, t.mode];
    for (let i = 0; i < themes.length; i++) {
      for (let j = i + 1; j < themes.length; j++) {
        const a = props(themes[i]);
        const b = props(themes[j]);
        const differing = a.filter((v, k) => v !== b[k]).length;
        expect(differing, `${themes[i].id} vs ${themes[j].id}`).toBeGreaterThanOrEqual(6);
      }
    }
  });

  it('Blue Hour and Manga Panel are the light themes; the other four are dark', () => {
    expect(themes.filter((t) => t.mode === 'light').map((t) => t.id).sort()).toEqual(['blue-hour', 'manga-panel']);
  });

  it('the default is Crimson Ink', () => {
    expect(DEFAULT_THEME).toBe('crimson-ink');
  });
});

describe('fonts', () => {
  const needed = new Set(themes.flatMap((t) => [t.fonts.displayFamily, t.fonts.bodyFamily, t.fonts.monoFamily]));

  it('every theme font is bundled from an installed package with an open licence', () => {
    for (const family of needed) {
      const pkg = fontFamilies[family];
      expect(pkg, `${family} has a package`).toBeTruthy();
      const manifest = `node_modules/@fontsource/${pkg}/package.json`;
      expect(existsSync(manifest), manifest).toBe(true);
      const license = JSON.parse(readFileSync(manifest, 'utf8')).license as string;
      expect(['OFL-1.1', 'Apache-2.0', 'MIT'], `${family}: ${license}`).toContain(license);
    }
  });

  it('the font stacks name the bundled family first, then a system fallback', () => {
    for (const t of themes) {
      expect(t.fonts.display.startsWith(`"${t.fonts.displayFamily}"`)).toBe(true);
      expect(t.fonts.body.startsWith(`"${t.fonts.bodyFamily}"`)).toBe(true);
    }
  });
});

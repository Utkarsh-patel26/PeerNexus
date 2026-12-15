import { describe, expect, it } from 'vitest';
import { contrast } from '../src/lib/contrast';
import { themes, themeById, DEFAULT_THEME } from '../src/lib/themes';

describe('the six themes', () => {
  it('are exactly the six named themes, each with a distinct look', () => {
    expect(themes.map((t) => t.name)).toEqual([
      'Crimson Ink', 'Neon District', 'Sakura Dusk', 'Manga Panel', 'Blue Hour', 'Terminal'
    ]);
    expect(new Set(themes.map((t) => t.id)).size).toBe(6);
    expect(new Set(themes.map((t) => t.colors.accent)).size).toBe(6);
    expect(new Set(themes.map((t) => t.colors.bg)).size).toBe(6);
  });

  it.each(themes)('$name: body text is easy to read on every surface (4.5:1 or better)', (theme) => {
    for (const surface of [theme.colors.bg, theme.colors.surface, theme.colors.surface2]) {
      expect(contrast(theme.colors.text, surface)).toBeGreaterThanOrEqual(4.5);
      expect(contrast(theme.colors.textMuted, surface)).toBeGreaterThanOrEqual(4.5);
    }
  });

  it.each(themes)('$name: the accent and the status colours can be read as text on the surfaces (4.5:1)', (theme) => {
    const c = theme.colors;
    for (const colour of [c.accent, c.success, c.warning, c.danger]) {
      expect(contrast(colour, c.bg)).toBeGreaterThanOrEqual(4.5);
      expect(contrast(colour, c.surface)).toBeGreaterThanOrEqual(4.5);
    }
  });

  it.each(themes)('$name: text on an accent button is readable (4.5:1)', (theme) => {
    expect(contrast(theme.colors.onAccent, theme.colors.accent)).toBeGreaterThanOrEqual(4.5);
  });

  it.each(themes)('$name: dividers show (1.5:1) and the lines that mark an input are clearly visible (3:1)', (theme) => {
    expect(contrast(theme.colors.line, theme.colors.surface)).toBeGreaterThanOrEqual(1.5);
    expect(contrast(theme.colors.lineStrong, theme.colors.surface)).toBeGreaterThanOrEqual(3);
  });

  it('look a theme up by id, and fall back to the default for an unknown one', () => {
    expect(themeById('terminal').name).toBe('Terminal');
    expect(themeById('nonsense').id).toBe(DEFAULT_THEME);
  });
});

/** The six themes. Original palettes and shapes; the CSS variables of the page are set from these. */
export interface Theme {
  id: string;
  name: string;
  tagline: string;
  mode: 'dark' | 'light';
  /** How the surfaces are drawn: decorations in app.css key off this. */
  style: 'brush' | 'glow' | 'soft' | 'panel' | 'twilight' | 'scan';
  fonts: { display: string; body: string; mono: string };
  radius: string;
  border: string;
  colors: {
    bg: string; surface: string; surface2: string;
    text: string; textMuted: string;
    accent: string; accent2: string; onAccent: string;
    success: string; warning: string; danger: string;
    line: string; lineStrong: string;
  };
}

const SANS = '"Segoe UI", "Helvetica Neue", Arial, system-ui, sans-serif';
const MONO = 'ui-monospace, "Cascadia Code", "SF Mono", Consolas, "Liberation Mono", monospace';
const SERIF = '"Iowan Old Style", "Palatino Linotype", Palatino, "Book Antiqua", Georgia, serif';
const ROUND = '"Trebuchet MS", "Avenir Next", "Segoe UI", system-ui, sans-serif';
const IMPACT = '"Arial Narrow", "Franklin Gothic Medium", "Segoe UI", Impact, sans-serif';

export const themes: Theme[] = [
  {
    id: 'crimson-ink', name: 'Crimson Ink', mode: 'dark', style: 'brush',
    tagline: 'Black ink, one red seal, heavy brush strokes.',
    fonts: { display: SERIF, body: SANS, mono: MONO }, radius: '3px', border: '1px',
    colors: {
      bg: '#0d0a0b', surface: '#171112', surface2: '#221819', text: '#f3ece4', textMuted: '#b9aca2',
      accent: '#ee3a50', accent2: '#f2b84b', onAccent: '#14090a', success: '#62c590', warning: '#f2b84b',
      danger: '#ff6b78', line: '#4a383b', lineStrong: '#7a5a5e'
    }
  },
  {
    id: 'neon-district', name: 'Neon District', mode: 'dark', style: 'glow',
    tagline: 'Rain on glass, signs in cyan and magenta.',
    fonts: { display: SANS, body: SANS, mono: MONO }, radius: '6px', border: '1px',
    colors: {
      bg: '#070818', surface: '#0f1030', surface2: '#171947', text: '#e8f0ff', textMuted: '#a3aedd',
      accent: '#19e3f5', accent2: '#ff4fae', onAccent: '#031318', success: '#3dffa0', warning: '#ffd84a',
      danger: '#ff6584', line: '#33388a', lineStrong: '#5961c8'
    }
  },
  {
    id: 'sakura-dusk', name: 'Sakura Dusk', mode: 'dark', style: 'soft',
    tagline: 'Plum evening, petals, rounded corners.',
    fonts: { display: ROUND, body: ROUND, mono: MONO }, radius: '14px', border: '1px',
    colors: {
      bg: '#1b1420', surface: '#261a2d', surface2: '#322239', text: '#fbeff2', textMuted: '#cdb0be',
      accent: '#f7a1c4', accent2: '#ffd9a8', onAccent: '#2a1220', success: '#a2e3b8', warning: '#ffd9a8',
      danger: '#ff94a8', line: '#58405f', lineStrong: '#8d6a96'
    }
  },
  {
    id: 'manga-panel', name: 'Manga Panel', mode: 'light', style: 'panel',
    tagline: 'Paper, black ink, halftone, a single red spot.',
    fonts: { display: IMPACT, body: SANS, mono: MONO }, radius: '0px', border: '2px',
    colors: {
      bg: '#f1ede3', surface: '#fffdf8', surface2: '#e8e2d3', text: '#111111', textMuted: '#4a4741',
      accent: '#c4121a', accent2: '#111111', onAccent: '#ffffff', success: '#17703f', warning: '#8f5400',
      danger: '#b00f16', line: '#bdb6a4', lineStrong: '#111111'
    }
  },
  {
    id: 'blue-hour', name: 'Blue Hour', mode: 'dark', style: 'twilight',
    tagline: 'The last blue light before the streetlamps.',
    fonts: { display: SANS, body: SANS, mono: MONO }, radius: '10px', border: '1px',
    colors: {
      bg: '#0a1228', surface: '#111c3a', surface2: '#1a284d', text: '#e6ecff', textMuted: '#a5b4e0',
      accent: '#82abff', accent2: '#c7abff', onAccent: '#08122b', success: '#6fdcb0', warning: '#ffcf7a',
      danger: '#ff93a4', line: '#314682', lineStrong: '#5873b8'
    }
  },
  {
    id: 'terminal', name: 'Terminal', mode: 'dark', style: 'scan',
    tagline: 'Phosphor green on black, monospace all the way.',
    fonts: { display: MONO, body: MONO, mono: MONO }, radius: '0px', border: '1px',
    colors: {
      bg: '#040704', surface: '#0a120a', surface2: '#101c10', text: '#c8ffd6', textMuted: '#79bd8e',
      accent: '#3cff7a', accent2: '#ffb000', onAccent: '#021206', success: '#3cff7a', warning: '#ffb000',
      danger: '#ff6b6b', line: '#2a4a31', lineStrong: '#3f8a52'
    }
  }
];

export const DEFAULT_THEME = 'crimson-ink';

export function themeById(id: string | null | undefined): Theme {
  return themes.find((t) => t.id === id) ?? themes.find((t) => t.id === DEFAULT_THEME)!;
}

/** The CSS custom properties of a theme, as they are put on the page's root element. */
export function cssVariables(theme: Theme): Record<string, string> {
  const c = theme.colors;
  return {
    '--bg': c.bg, '--surface': c.surface, '--surface2': c.surface2,
    '--text': c.text, '--muted': c.textMuted,
    '--accent': c.accent, '--accent2': c.accent2, '--on-accent': c.onAccent,
    '--success': c.success, '--warning': c.warning, '--danger': c.danger,
    '--line': c.line, '--line-strong': c.lineStrong,
    '--font-display': theme.fonts.display, '--font-body': theme.fonts.body, '--font-mono': theme.fonts.mono,
    '--radius': theme.radius, '--border': theme.border
  };
}

import { cssVariables, DEFAULT_THEME, themeById, type Theme } from './themes';

const KEY = 'peernexus.theme';

function initialId(): string {
  const fromUrl = new URLSearchParams(location.hash.split('?')[1] ?? location.search).get('theme');
  return fromUrl ?? localStorage.getItem(KEY) ?? DEFAULT_THEME;
}

class ThemeState {
  id = $state(initialId());
  current: Theme = $derived(themeById(this.id));

  entering = $state(false);
  private timer?: ReturnType<typeof setTimeout>;

  finishEntrance() {
    clearTimeout(this.timer);
    this.entering = false;
  }

  set(id: string) {
    if (this.id === themeById(id).id) return;
    this.finishEntrance();
    this.entering = true;
    this.timer = setTimeout(() => this.finishEntrance(), 2200);
    this.id = themeById(id).id;
    localStorage.setItem(KEY, this.id);
  }

  /** Put the theme on the page: its colours as CSS variables, its style and mode as attributes. */
  apply() {
    const root = document.documentElement;
    for (const [name, value] of Object.entries(cssVariables(this.current))) {
      root.style.setProperty(name, value);
    }
    root.dataset.entrance = this.entering ? 'on' : 'off';
    root.dataset.style = this.current.style;
    root.dataset.art = this.current.art;
    root.dataset.chart = this.current.chart;
    root.dataset.motionKind = this.current.motion;
    root.dataset.mode = this.current.mode;
    root.dataset.theme = this.current.id;
    root.style.colorScheme = this.current.mode;
  }
}

export const theme = new ThemeState();

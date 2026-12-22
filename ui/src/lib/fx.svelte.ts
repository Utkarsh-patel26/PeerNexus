import { clampLevel, DEFAULT_LEVEL, idleAfterMs, motionOn, scale } from './effects';

const KEY = 'peernexus.fx';
const params = () => new URLSearchParams(location.hash.split('?')[1] ?? '');

function initialLevel(): number {
  const fromUrl = params().get('fx');
  if (fromUrl !== null) return clampLevel(Number(fromUrl));
  const stored = localStorage.getItem(KEY);
  return stored === null ? DEFAULT_LEVEL : clampLevel(Number(stored));
}

/** The effects slider, the reduced-motion request and the window's visibility, and the one answer they give: may anything move. */
class Fx {
  level = $state(initialLevel());
  reduced = $state(matchMedia('(prefers-reduced-motion: reduce)').matches);
  hidden = $state(document.hidden);
  /** Ambient art rests after a short pause in input and resumes on interaction. */
  idle = $state(false);
  /** A window that is not in front does not animate either. */
  focused = $state(document.hasFocus());
  /** `still` draws one frame and stops: used for screenshots. */
  still = $state(params().has('still'));
  motion = $derived(!this.still && motionOn({ level: this.level, reduced: this.reduced, hidden: this.hidden || !this.focused, idle: this.idle }));
  strength = $derived(scale(this.level));
  private listeners = new Map<string, Set<(detail: { x: number; y: number }) => void>>();

  constructor() {
    matchMedia('(prefers-reduced-motion: reduce)').addEventListener('change', (e) => (this.reduced = e.matches));
    document.addEventListener('visibilitychange', () => (this.hidden = document.hidden));
    window.addEventListener('focus', () => (this.focused = true));
    window.addEventListener('blur', () => (this.focused = false));
    const after = idleAfterMs(params().get('idle'));
    let timer: ReturnType<typeof setTimeout> | undefined;
    const wake = () => {
      if (this.idle) this.idle = false;
      clearTimeout(timer);
      if (Number.isFinite(after)) timer = setTimeout(() => (this.idle = true), after);
    };
    for (const type of ['pointermove', 'pointerdown', 'keydown', 'wheel', 'touchstart']) window.addEventListener(type, wake, { passive: true });
    wake();
  }

  set(level: number) {
    this.level = clampLevel(level);
    localStorage.setItem(KEY, String(this.level));
  }

  on(name: string, fn: (detail: { x: number; y: number }) => void) {
    if (!this.listeners.has(name)) this.listeners.set(name, new Set());
    this.listeners.get(name)!.add(fn);
    return () => this.listeners.get(name)!.delete(fn);
  }

  emit(name: string, detail: { x: number; y: number }) {
    this.listeners.get(name)?.forEach((fn) => fn(detail));
  }

  apply() {
    const root = document.documentElement;
    root.dataset.motion = this.motion ? 'on' : 'off';
    root.style.setProperty('--fx', String(this.strength));
  }
}

export const fx = new Fx();

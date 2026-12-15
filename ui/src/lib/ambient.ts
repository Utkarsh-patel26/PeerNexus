import { rng } from './art';

/**
 * All ambient motion (rain, petals, clouds, sign flicker, the terminal cursor) is driven from one timer at two
 * updates a second that moves a few layers (the large ones, rain and petals, once a second; clouds every two) with `transform`/`opacity`. There are no looping CSS animations: a running CSS
 * animation keeps the browser ticking at 60 Hz even when it changes rarely, which cost 4 to 30 % of a core in the measurements.
 */
export const AMBIENT_TICK_MS = 500;

/** Where a layer is at time t (seconds): it covers (dx, dy) once every `cycle` seconds, which is one tile, so the loop is exact. */
export function cyclePosition(t: number, cycle: number, dx: number, dy: number): { x: number; y: number } {
  const f = (((t % cycle) + cycle) % cycle) / cycle;
  return { x: dx * f || 0, y: dy * f || 0 };
}

/** The brightness of a neon sign on a tick: usually 1, now and then a short dip. Deterministic for a given tick and seed. */
export function flickerOpacity(tick: number, seed: number): number {
  const slot = Math.floor(tick / 2);
  const r = rng(slot * 7919 + seed * 104729)();
  if (r < 0.045) return 0.25;
  if (r < 0.075) return 0.6;
  return 1;
}

/** Start the timer; the returned function stops it. Elements are found by data attributes on every tick, so layers may come and go. */
export function startAmbient(): () => void {
  let tick = 0;
  const lastOpacity = new WeakMap<Element, number>();
  const step = () => {
    tick++;
    const t = performance.now() / 1000;
    for (const el of document.querySelectorAll<HTMLElement>('[data-cycle]')) {
      if (tick % Number(el.dataset.every ?? 1) !== 0) continue; // slow layers (clouds) move every few ticks: fewer frames
      const { x, y } = cyclePosition(t, Number(el.dataset.cycle), Number(el.dataset.dx ?? 0), Number(el.dataset.dy ?? 0));
      el.style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0)`;
    }
    for (const el of document.querySelectorAll<HTMLElement>('[data-flicker]')) {
      const o = flickerOpacity(tick, Number(el.dataset.flicker));
      if (lastOpacity.get(el) !== o) { lastOpacity.set(el, o); el.style.opacity = String(o); }
    }
    if (tick % 2 === 0 && document.documentElement.dataset.style === 'scan') for (const el of document.querySelectorAll<HTMLElement>('[data-cursor]')) el.dataset.cursor = el.dataset.cursor === 'on' ? 'off' : 'on';
  };
  const timer = setInterval(step, AMBIENT_TICK_MS);
  return () => clearInterval(timer);
}

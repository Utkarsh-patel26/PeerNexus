/** The effects slider and the rules for when anything may move. Pure functions, so they are tested without a browser. */
export const DEFAULT_LEVEL = 70;

export function clampLevel(value: number): number {
  if (!Number.isFinite(value)) return DEFAULT_LEVEL;
  return Math.min(100, Math.max(0, Math.round(value)));
}

/** 0..1 */
export function scale(level: number): number {
  return clampLevel(level) / 100;
}

/** Ambient art settles after this long without input; any movement wakes it. `idle=0` in the address switches the rule off, `idle=3000` shortens it (used by the benchmark). */
export const IDLE_MS = 60_000;
export function idleAfterMs(param: string | null): number {
  if (param === null) return IDLE_MS;
  const n = Number(param);
  if (!Number.isFinite(n) || n < 0) return IDLE_MS;
  return n === 0 ? Infinity : n;
}

/** Animation runs only with the slider above zero, no request for reduced motion, a visible window, and a user who is there. */
export function motionOn(state: { level: number; reduced: boolean; hidden: boolean; idle?: boolean }): boolean {
  return clampLevel(state.level) > 0 && !state.reduced && !state.hidden && !state.idle;
}

/** How many particles (raindrops, petals) to keep alive: proportional to the slider, never over the cap. */
export function particleCount(level: number, cap: number): number {
  return Math.min(cap, Math.round(cap * scale(level)));
}

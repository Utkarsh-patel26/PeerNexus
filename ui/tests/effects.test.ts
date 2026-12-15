import { describe, expect, it } from 'vitest';
import { clampLevel, idleAfterMs, motionOn, particleCount, scale } from '../src/lib/effects';

describe('effects', () => {
  it('motion is on only with a level above zero, no reduced-motion request, and a visible window', () => {
    expect(motionOn({ level: 60, reduced: false, hidden: false })).toBe(true);
    expect(motionOn({ level: 0, reduced: false, hidden: false })).toBe(false);
    expect(motionOn({ level: 100, reduced: true, hidden: false })).toBe(false);
    expect(motionOn({ level: 100, reduced: false, hidden: true })).toBe(false);
  });

  it('ambient motion stops when the user has been idle, and wakes with any input', () => {
    expect(motionOn({ level: 100, reduced: false, hidden: false, idle: true })).toBe(false);
    expect(motionOn({ level: 100, reduced: false, hidden: false, idle: false })).toBe(true);
    expect(idleAfterMs(null)).toBe(60_000);
    expect(idleAfterMs('3000')).toBe(3000);
    expect(idleAfterMs('0')).toBe(Infinity);   // idle=0 turns the rule off (clips, benchmarks)
    expect(idleAfterMs('nonsense')).toBe(60_000);
  });

  it('the slider is clamped to 0 to 100 and a bad value counts as the default', () => {
    expect(clampLevel(-5)).toBe(0);
    expect(clampLevel(250)).toBe(100);
    expect(clampLevel(Number.NaN)).toBe(70);
    expect(clampLevel(41.6)).toBe(42);
  });

  it('the particle count follows the slider and never passes the cap', () => {
    expect(particleCount(0, 80)).toBe(0);
    expect(particleCount(100, 80)).toBe(80);
    expect(particleCount(50, 80)).toBe(40);
    for (let level = 0; level <= 100; level++) expect(particleCount(level, 80)).toBeLessThanOrEqual(80);
  });

  it('scale maps the slider to 0..1', () => {
    expect(scale(0)).toBe(0);
    expect(scale(100)).toBe(1);
    expect(scale(25)).toBeCloseTo(0.25);
  });
});

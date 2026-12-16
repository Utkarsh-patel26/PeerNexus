import { describe, expect, it } from 'vitest';
import { AMBIENT_TICK_MS, cyclePosition, flickerOpacity } from '../src/lib/ambient';

describe('ambient motion', () => {
  it('ticks at most 30 times a second, and at 2 by default', () => {
    expect(AMBIENT_TICK_MS).toBeGreaterThanOrEqual(1000 / 30);
    expect(AMBIENT_TICK_MS).toBe(500);
  });

  it('a layer shifted by one whole tile per cycle loops exactly', () => {
    const at = (t: number) => cyclePosition(t, 4, -240, 1200);
    expect(at(0)).toEqual({ x: 0, y: 0 });
    expect(at(4).x).toBeCloseTo(0);
    expect(at(4).y).toBeCloseTo(0);
    expect(at(2).x).toBeCloseTo(-120);
    expect(at(2).y).toBeCloseTo(600);
    expect(at(9).y).toBeCloseTo(at(1).y);
  });

  it('never moves further than one tile, so no layer can run out of picture', () => {
    for (let t = 0; t < 100; t += 0.37) {
      const p = cyclePosition(t, 26, 640, 640);
      expect(Math.abs(p.x)).toBeLessThanOrEqual(640);
      expect(Math.abs(p.y)).toBeLessThanOrEqual(640);
    }
  });

  it('a sign flickers: mostly lit, sometimes dim, the same every time for the same tick', () => {
    const values = Array.from({ length: 300 }, (_, tick) => flickerOpacity(tick, 3));
    expect(values.filter((v) => v === 1).length).toBeGreaterThan(300 * 0.8);
    expect(values.some((v) => v < 0.6)).toBe(true);
    expect(values).toEqual(Array.from({ length: 300 }, (_, tick) => flickerOpacity(tick, 3)));
    expect(Array.from({ length: 300 }, (_, tick) => flickerOpacity(tick, 4))).not.toEqual(values);
  });
});

import { describe, expect, it } from 'vitest';
import { DUCK_TO, easeVolume, othersSpeaking, targetVolume } from '../src/lib/calls/duck';

describe('ducking the movie while someone talks', () => {
  it('drops to a fraction of the chosen volume only while somebody speaks and only when switched on', () => {
    expect(targetVolume(0.8, false, true)).toBe(0.8);
    expect(targetVolume(0.8, true, true)).toBeCloseTo(0.8 * DUCK_TO);
    expect(targetVolume(0.8, true, false)).toBe(0.8);
    expect(targetVolume(2, false, true)).toBe(1);
    expect(targetVolume(-1, true, true)).toBe(0);
  });
  it('slides down quickly and back up slowly, and lands exactly on the target', () => {
    let v = 1; const down: number[] = [];
    while (v !== 0.3) { v = easeVolume(v, 0.3); down.push(v); if (down.length > 50) throw new Error('never arrives'); }
    let w = 0.3; let ups = 0;
    while (w !== 1) { w = easeVolume(w, 1); ups++; if (ups > 100) throw new Error('never arrives'); }
    expect(down.length).toBeLessThan(ups);
    expect(down[down.length - 1]).toBe(0.3);
  });
  it('does not count the sender of the movie, whose own sound is not somebody talking', () => {
    expect(othersSpeaking({ host: true }, false, 'host')).toBe(false);
    expect(othersSpeaking({ host: true, bea: true }, false, 'host')).toBe(true);
    expect(othersSpeaking({}, true, 'host')).toBe(true);
    expect(othersSpeaking({ bea: false }, false, null)).toBe(false);
  });
});

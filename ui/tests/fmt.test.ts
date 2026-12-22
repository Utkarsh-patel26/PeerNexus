import { describe, expect, it } from 'vitest';
import { bytes, clock, eta, percent, rate, recipientProgress, shortHash } from '../src/lib/fmt';

describe('number formatting', () => {
  it('converts recipient percentages to bar ratios without rounding the label down', () => {
    for (let n = 0; n <= 100; n++) {
      expect(recipientProgress(n)).toEqual({ ratio: n / 100, label: `${n}%` });
    }
  });
  it('bytes use binary units with sensible digits', () => {
    expect(bytes(0)).toBe('0 B');
    expect(bytes(202)).toBe('202 B');
    expect(bytes(1536)).toBe('1.5 KB');
    expect(bytes(884 * 1024 * 1024)).toBe('884 MB');
    expect(bytes(3.8 * 1024 ** 3)).toBe('3.80 GB');
    expect(bytes(-1)).toBe('—');
  });
  it('rates add /s', () => {
    expect(rate(0)).toBe('0 B/s');
    expect(rate(9.8 * 1024 * 1024)).toBe('9.8 MB/s');
  });
  it('eta says when it is unknown, and reads like a person would', () => {
    expect(eta(0, 100)).toBe('—');
    expect(eta(100, 0)).toBe('—');
    expect(eta(1e15, 1)).toBe('—');
    expect(eta(600 * 1024, 10 * 1024)).toBe('1 min');
    expect(eta(5 * 1024, 1024)).toBe('5 s');
    expect(eta(7500 * 1024, 1024)).toBe('2h 5m');
  });
  it('percent never shows 100 until it is finished', () => {
    expect(percent(0.9996)).toBe('99%');
    expect(percent(1)).toBe('100%');
    expect(percent(0.004)).toBe('0%');
  });
  it('short hash keeps the ends', () => {
    expect(shortHash('3a2f9c1111111111111111111111111111b8e1aa')).toBe('3a2f9c…e1aa');
    expect(shortHash('abc')).toBe('abc');
  });
  it('clock reads like a player', () => {
    expect(clock(0)).toBe('0:00');
    expect(clock(372_000)).toBe('6:12');
    expect(clock(3_729_000)).toBe('1:02:09');
    expect(clock(-5)).toBe('0:00');
  });
});

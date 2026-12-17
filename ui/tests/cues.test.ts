import { describe, expect, it } from 'vitest';
import { cueAt, parseVtt } from '../src/lib/calls/cues';

const vtt = 'WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nFirst line\n\n00:00:05.500 --> 00:00:08.000 align:start\nSecond <i>line</i>\nover two rows\n\n1:02:03.004 --> 1:02:05.999\nLate &amp; &lt;odd&gt;\n';

describe('subtitle lines for the room', () => {
  it('reads the cues, drops tags and settings, and keeps rows', () => {
    const cues = parseVtt(vtt);
    expect(cues).toHaveLength(3);
    expect(cues[1]).toEqual({ start: 5.5, end: 8, text: 'Second line\nover two rows' });
    expect(cues[2].start).toBeCloseTo(3723.004);
    expect(cues[2].text).toBe('Late & <odd>');
  });
  it('finds the line on screen at any moment, and none between lines', () => {
    const cues = parseVtt(vtt);
    expect(cueAt(cues, 0.5)).toBeNull();
    expect(cueAt(cues, 1)).toBe('First line');
    expect(cueAt(cues, 3.999)).toBe('First line');
    expect(cueAt(cues, 4)).toBeNull();
    expect(cueAt(cues, 6)).toContain('Second line');
    expect(cueAt(cues, 99999)).toBeNull();
  });
  it('lets the later line win when two overlap, and ignores nonsense', () => {
    const cues = parseVtt('WEBVTT\n\n00:00:01.000 --> 00:00:09.000\nlong\n\n00:00:02.000 --> 00:00:03.000\nshort\n');
    expect(cueAt(cues, 2.5)).toBe('short');
    expect(cueAt(cues, 5)).toBe('long');
    expect(parseVtt('nonsense')).toEqual([]);
    expect(parseVtt('WEBVTT\n\nbad --> worse\ntext\n')).toEqual([]);
  });
});

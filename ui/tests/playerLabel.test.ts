import { describe, expect, it } from 'vitest';
import { playerLabel, playerLine } from '../src/lib/playerLabel';
import type { PlayerState } from '../src/lib/engine/types';

const at = (over: Partial<PlayerState>) => playerLabel({ file: 'Film.mkv', backend: 'mpv', ...over } as PlayerState);

describe('what the player page says', () => {
  it('tells the six states apart', () => {
    expect(playerLabel(null).chip).toBe('idle');
    const chips = (['idle', 'loading', 'playing', 'paused', 'ended', 'failed'] as PlayerState['state'][]).map((state) => at({ state }).chip);
    expect(chips).toEqual(['idle', 'opening', 'playing', 'paused', 'finished', 'failed']);
  });
  it('says buffering only while something should be playing', () => {
    expect(at({ state: 'playing', buffering: true, bufferPercent: 41.6 })).toMatchObject({ chip: 'buffering', doing: 'buffering 42%' });
    for (const state of ['paused', 'ended', 'failed'] as PlayerState['state'][]) expect(at({ state, buffering: true }).chip).not.toBe('buffering');
  });
  it('never says Playing when it is not', () => {
    for (const state of ['idle', 'loading', 'paused', 'ended', 'failed'] as PlayerState['state'][]) expect(at({ state }).picture).not.toMatch(/^Playing/);
  });
});

describe('what the dashboard says about the film of a download', () => {
  const line = (over: Partial<PlayerState>) => playerLine({ positionMs: 3_900_000, ...over } as PlayerState);
  it('names the chosen scene while it waits, and what it waits for', () => {
    expect(line({ state: 'playing', buffering: true, bufferPercent: 41.6 })).toBe('Loading 1:05:00: buffer 42%');
    expect(line({ state: 'playing', buffering: true, waitingFor: 'peers' } as Partial<PlayerState>)).toContain('No peers are connected');
  });
  it('says nothing when nothing is on the screen', () => {
    expect(playerLine(null)).toBeNull();
    for (const state of ['idle', 'ended', 'failed'] as PlayerState['state'][]) expect(line({ state })).toBeNull();
    expect(line({ state: 'paused', buffering: true })).toBe('Paused at 1:05:00');
  });
});

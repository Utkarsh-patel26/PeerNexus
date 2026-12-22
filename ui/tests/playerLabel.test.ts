import { describe, expect, it } from 'vitest';
import { playerLabel } from '../src/lib/playerLabel';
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

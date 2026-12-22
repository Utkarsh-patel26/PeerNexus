import type { PlayerState } from './engine/types';

export interface PlayerLabel { chip: string; tone: 'ok' | 'warn' | 'bad' | 'mute'; doing: string; picture: string }

/** What the player page says about the player, from what the engine last reported and nothing else. */
export function playerLabel(p: PlayerState | null): PlayerLabel {
  const file = p?.file ?? 'the video';
  switch (p?.state) {
    case 'failed': return { chip: 'failed', tone: 'bad', doing: 'stopped with an error', picture: `${file} could not be played` };
    case 'ended': return { chip: 'finished', tone: 'mute', doing: 'finished', picture: `${file} has finished` };
    case 'loading': return { chip: 'opening', tone: 'warn', doing: 'opening', picture: `Opening ${file}` };
    // somebody who paused is not waiting for anything, whatever the buffer does meanwhile
    case 'paused': return { chip: 'paused', tone: 'mute', doing: 'paused', picture: `${file} is paused` };
    case 'playing': return p.buffering
      ? { chip: 'buffering', tone: 'warn', doing: `buffering ${Math.round(p.bufferPercent ?? 0)}%`, picture: `Waiting for ${file}` }
      : { chip: 'playing', tone: 'ok', doing: 'playing', picture: `Playing ${file} in ${p.backend ?? 'the player'}` };
    default: return p?.buffering
      ? { chip: 'buffering', tone: 'warn', doing: `buffering ${Math.round(p.bufferPercent ?? 0)}%`, picture: `Waiting for ${file}` }
      : { chip: 'idle', tone: 'mute', doing: 'idle', picture: 'Nothing is playing' };
  }
}

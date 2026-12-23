import type { PlayerState } from './engine/types';
import { clock } from './fmt';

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

/** Why a film waits, when more of the same waiting would not help. */
export function waitingReason(p: PlayerState | null): string | undefined {
  return ({ resume: 'The download is paused.', peers: 'No peers are connected. Looking for more.', pieces: 'Nobody who is connected has this part yet. Looking for more.' } as Record<string, string>)[p?.waitingFor ?? ''];
}

/** One line about the film of a download, for lists; null when nothing of it is on the screen. */
export function playerLine(p: PlayerState | null): string | null {
  const at = clock(p?.positionMs ?? 0);
  switch (p?.state) {
    case 'loading': return 'Opening the video';
    case 'paused': return `Paused at ${at}`;
    case 'playing': return p.buffering ? `Loading ${at}: ${waitingReason(p) ?? `buffer ${Math.round(p.bufferPercent ?? 0)}%`}` : `Playing at ${at}`;
    default: return null;
  }
}

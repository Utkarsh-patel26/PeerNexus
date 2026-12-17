/** How loud the movie plays while somebody talks: a fraction of what the person chose (the setting is "how much it drops"). */
export const DUCK_TO = 0.3;

/** The volume the movie should have now. */
export function targetVolume(chosen: number, someoneSpeaks: boolean, duckingOn: boolean): number {
  const base = Math.min(1, Math.max(0, chosen));
  return duckingOn && someoneSpeaks ? base * DUCK_TO : base;
}

/** One small step towards the target, so the volume slides instead of jumping (down quickly, back up slowly). */
export function easeVolume(current: number, target: number): number {
  const step = target < current ? 0.25 : 0.05;
  return Math.abs(target - current) <= step ? target : current + Math.sign(target - current) * step;
}

/** Whether anyone but the one sending the movie is talking (the movie's own sound must not duck itself). */
export function othersSpeaking(speaking: Record<string, boolean>, localSpeaking: boolean, sender: string | null): boolean {
  return localSpeaking || Object.entries(speaking).some(([id, on]) => on && id !== sender);
}

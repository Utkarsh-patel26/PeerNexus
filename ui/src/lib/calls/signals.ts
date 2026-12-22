/** What call members say to each other over the room channel (end to end encrypted by the engine). */
export type SignalMessage =
  /** `reply`: an answer to someone's hello, which is not answered again */
  | { k: 'hello'; name: string; muted: boolean; cameraOff: boolean; reply?: boolean; server?: boolean }
  | { k: 'desc'; description: RTCSessionDescriptionInit; movieStream?: string }
  | { k: 'cand'; candidates: RTCIceCandidateInit[] }
  | { k: 'state'; muted: boolean; cameraOff: boolean }
  /** The host starts (on) or stops sharing a movie: it then goes through the call server, to everyone */
  | { k: 'movie'; on: boolean; title?: string }
  /** The subtitle line on screen in the shared movie, or none */
  | { k: 'cue'; text: string | null }
  | { k: 'bye' };

export const encodeSignal = (message: SignalMessage): string => JSON.stringify(message);

/** Parse what arrived; anything that is not a call message gives null (the room carries other things too). */
export function decodeSignal(text: string): SignalMessage | null {
  let value: unknown;
  try { value = JSON.parse(text); } catch { return null; }
  if (typeof value !== 'object' || value === null) return null;
  const m = value as Record<string, unknown>;
  switch (m.k) {
    case 'hello': return typeof m.name === 'string' ? { k: 'hello', name: m.name.slice(0, 40), muted: m.muted === true, cameraOff: m.cameraOff === true, ...(m.reply === true ? { reply: true } : {}), ...(m.server === true ? { server: true } : {}) } : null;
    case 'desc': {
      const d = m.description as { type?: unknown; sdp?: unknown } | undefined;
      return d && (d.type === 'offer' || d.type === 'answer' || d.type === 'pranswer' || d.type === 'rollback') && (typeof d.sdp === 'string' || d.sdp === undefined)
        ? { k: 'desc', description: d as RTCSessionDescriptionInit,
            ...(typeof m.movieStream === 'string' && m.movieStream.length <= 128 ? { movieStream: m.movieStream } : {}) } : null;
    }
    case 'cand': return Array.isArray(m.candidates) ? { k: 'cand', candidates: m.candidates.filter((c): c is RTCIceCandidateInit => typeof c === 'object' && c !== null) } : null;
    case 'state': return { k: 'state', muted: m.muted === true, cameraOff: m.cameraOff === true };
    case 'movie': return typeof m.on === 'boolean' ? { k: 'movie', on: m.on, ...(typeof m.title === 'string' ? { title: m.title.slice(0, 120) } : {}) } : null;
    case 'cue': return m.text === null ? { k: 'cue', text: null } : typeof m.text === 'string' ? { k: 'cue', text: m.text.slice(0, 500) } : null;
    case 'bye': return { k: 'bye' };
    default: return null;
  }
}

/** Of two members, the one whose id sorts later is "polite": it gives way when both send an offer at once. */
export const isPolite = (me: string, other: string): boolean => me > other;

/** Network candidates arrive in bursts; sending each alone would flood the room channel, so they leave in groups. */
export class CandidateBatcher {
  private pending: RTCIceCandidateInit[] = [];
  private timer: ReturnType<typeof setTimeout> | null = null;
  constructor(private readonly flush: (candidates: RTCIceCandidateInit[]) => void, private readonly waitMs = 80, private readonly max = 12) {}
  add(candidate: RTCIceCandidateInit) {
    this.pending.push(candidate);
    if (this.pending.length >= this.max) return this.now();
    this.timer ??= setTimeout(() => this.now(), this.waitMs);
  }
  now() {
    if (this.timer) { clearTimeout(this.timer); this.timer = null; }
    if (!this.pending.length) return;
    const out = this.pending; this.pending = [];
    this.flush(out);
  }
  stop() { if (this.timer) clearTimeout(this.timer); this.timer = null; this.pending = []; }
}

export type Quality = 'good' | 'fair' | 'poor' | 'unknown';

/** From the round trip time (ms) and the share of packets lost (0 to 1). */
export function qualityOf(rttMs: number | null, lossShare: number | null): Quality {
  if (rttMs === null && lossShare === null) return 'unknown';
  if ((rttMs ?? 0) > 400 || (lossShare ?? 0) > 0.08) return 'poor';
  if ((rttMs ?? 0) > 150 || (lossShare ?? 0) > 0.02) return 'fair';
  return 'good';
}

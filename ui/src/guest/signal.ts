import { text, utf8 } from './bytes';

/** The call's signals in the room (type 100): the engine's CallSignal, cut into pieces that fit a room message. */
export const CALL_SIGNAL_TYPE = 100;
const PIECE_CHARS = 1400;
const MAX_PIECES = 60_000 / PIECE_CHARS + 2;
const MAX_WAITING = 8;

export interface Signal { to: string; data: string }

export function packSignal(to: string, data: string, id: number): Uint8Array[] {
  const count = Math.max(1, Math.ceil(data.length / PIECE_CHARS));
  const out: Uint8Array[] = [];
  for (let p = 0; p < count; p++) out.push(utf8.encode(JSON.stringify({ t: to, i: id, p, n: count, d: data.slice(p * PIECE_CHARS, (p + 1) * PIECE_CHARS) })));
  return out;
}

/** Puts the pieces of signals back together, a sender at a time, in any order. */
export class Reassembler {
  private pending = new Map<string, { to: string; parts: (string | null)[]; have: number }>();

  accept(sender: string, body: Uint8Array): Signal | null {
    let piece: Record<string, unknown>;
    try { piece = JSON.parse(text(body)) as Record<string, unknown>; } catch { return null; }
    if (typeof piece !== 'object' || piece === null) return null;
    const { t, i, p, n, d } = piece;
    if (typeof t !== 'string' || typeof i !== 'number' || typeof p !== 'number' || typeof n !== 'number' || typeof d !== 'string') return null;
    if (n < 1 || n > MAX_PIECES || p < 0 || p >= n || d.length > PIECE_CHARS) return null;
    const key = `${sender}/${i}`;
    let waiting = this.pending.get(key);
    if (!waiting) {
      waiting = { to: t, parts: new Array<string | null>(n).fill(null), have: 0 };
      this.pending.set(key, waiting);
      const mine = [...this.pending.keys()].filter((k) => k.startsWith(sender + '/'));
      while (mine.length > MAX_WAITING) this.pending.delete(mine.shift()!);
    } else if (waiting.parts.length !== n) return null;
    if (waiting.parts[p] === null) { waiting.parts[p] = d; waiting.have++; }
    if (waiting.have < n) return null;
    this.pending.delete(key);
    return { to: waiting.to, data: waiting.parts.join('') };
  }
}

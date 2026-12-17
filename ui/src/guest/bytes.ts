/** Small helpers for the byte strings of the protocol. */

export const utf8 = new TextEncoder();
const decoder = new TextDecoder('utf-8', { fatal: false });
export const text = (b: Uint8Array): string => decoder.decode(b);

export function concat(...parts: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) { out.set(p, at); at += p.length; }
  return out;
}

export function equal(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

export const hex = (b: Uint8Array): string => [...b].map((x) => x.toString(16).padStart(2, '0')).join('');

export function u64(n: bigint): Uint8Array {
  const out = new Uint8Array(8);
  new DataView(out.buffer).setBigUint64(0, n, false);
  return out;
}

export function u32(n: number): Uint8Array {
  const out = new Uint8Array(4);
  new DataView(out.buffer).setUint32(0, n, false);
  return out;
}

export const random = (n: number): Uint8Array => crypto.getRandomValues(new Uint8Array(n));

const ALPHABET = 'abcdefghijklmnopqrstuvwxyz234567';

/** RFC 4648 base32, lower case, no padding: the form of node ids, room ids and keys in links. */
export function base32Encode(data: Uint8Array): string {
  let out = '', buffer = 0, bits = 0;
  for (const byte of data) {
    buffer = (buffer << 8) | byte; bits += 8;
    while (bits >= 5) { out += ALPHABET[(buffer >> (bits - 5)) & 31]; bits -= 5; }
    buffer &= (1 << bits) - 1;
  }
  if (bits > 0) out += ALPHABET[(buffer << (5 - bits)) & 31];
  return out;
}

export function base32Decode(value: string): Uint8Array {
  const out: number[] = [];
  let buffer = 0, bits = 0;
  for (const ch of value.toLowerCase()) {
    const v = ALPHABET.indexOf(ch);
    if (v < 0) throw new Error('not base32');
    buffer = (buffer << 5) | v; bits += 5;
    if (bits >= 8) { out.push((buffer >> (bits - 8)) & 255); bits -= 8; }
    buffer &= (1 << bits) - 1;
  }
  return Uint8Array.from(out);
}

/** What an incoming link is, worked out on this machine before anything is added. */
export type Incoming =
  | { kind: 'magnet'; hash: string; name: string | null; size: number | null; trackers: number; raw: string }
  | { kind: 'peernexus'; id: string; peers: number; encrypted: boolean; raw: string }
  | { kind: 'torrent-url'; name: string; host: string; raw: string };

const B32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32ToHex(text: string): string | null {
  let bits = '';
  for (const ch of text.toUpperCase()) {
    const i = B32.indexOf(ch);
    if (i < 0) return null;
    bits += i.toString(2).padStart(5, '0');
  }
  let hex = '';
  for (let i = 0; i + 4 <= bits.length && hex.length < 40; i += 4) hex += parseInt(bits.slice(i, i + 4), 2).toString(16);
  return hex.length === 40 ? hex : null;
}

function magnet(raw: string): Incoming | null {
  let params: URLSearchParams;
  try { params = new URL(raw).searchParams; } catch { return null; }
  const xt = params.getAll('xt').find((x) => x.toLowerCase().startsWith('urn:btih:'));
  if (!xt) return null;
  const id = xt.slice(9);
  const hash = /^[0-9a-fA-F]{40}$/.test(id) ? id.toLowerCase() : /^[A-Za-z2-7]{32}$/.test(id) ? base32ToHex(id) : null;
  if (!hash) return null;
  const xl = Number(params.get('xl'));
  return { kind: 'magnet', hash, name: params.get('dn') || null, size: Number.isFinite(xl) && xl > 0 ? xl : null, trackers: params.getAll('tr').length, raw };
}

function share(raw: string): Incoming | null {
  const m = /^peernexus:\/\/s\/([a-z2-7]{20,64})(?:#(.*))?$/i.exec(raw);
  if (!m) return null;
  const frag = new URLSearchParams(m[2] ?? '');
  const peers = (frag.get('p') ?? '').split(',').filter(Boolean).length;
  return { kind: 'peernexus', id: m[1].toLowerCase(), peers, encrypted: frag.has('k'), raw };
}

function torrentUrl(raw: string): Incoming | null {
  let u: URL;
  try { u = new URL(raw); } catch { return null; }
  if (u.protocol !== 'http:' && u.protocol !== 'https:') return null;
  const name = decodeURIComponent(u.pathname.split('/').pop() ?? '');
  return name.toLowerCase().endsWith('.torrent') ? { kind: 'torrent-url', name, host: u.host, raw } : null;
}

/** Find and read a link in text that was pasted, dropped or passed on the command line; null when it is not one this app opens. */
export function parseLink(text: string): Incoming | null {
  const found = /(magnet:\?\S+|peernexus:\/\/\S+|https?:\/\/\S+)/i.exec(text.trim());
  if (!found) return null;
  const raw = found[1];
  return magnet(raw) ?? share(raw) ?? torrentUrl(raw);
}

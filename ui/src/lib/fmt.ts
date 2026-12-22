/** Sizes, rates and times as people read them. Binary units; the digits shrink as the number grows. */
const UNITS = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];

export function bytes(n: number): string {
  if (!Number.isFinite(n) || n < 0) return '—';
  let v = n;
  let u = 0;
  while (v >= 1024 && u < UNITS.length - 1) { v /= 1024; u++; }
  if (u === 0) return `${Math.round(v)} B`;
  const digits = v >= 100 ? 0 : v >= 10 ? 1 : 2;
  const text = v.toFixed(digits);
  // 884 MB, 9.8 MB, 3.80 GB: drop a trailing zero only where the unit is small (MB and below read better as 9.8)
  return `${u <= 2 && digits === 2 ? String(Number(text)).replace(/^(\d)$/, '$1.0') : text} ${UNITS[u]}`;
}

export const rate = (n: number): string => `${bytes(n)}/s`;

/** Time left from the bytes remaining and the current rate; unknown (an em dash) when there is nothing to wait for or no progress. */
export function eta(remaining: number, perSecond: number): string {
  if (!(remaining > 0) || !(perSecond > 0)) return '—';
  const s = remaining / perSecond;
  if (s > 99 * 86400) return '—';
  if (s < 60) return `${Math.max(1, Math.round(s))} s`;
  if (s < 3600) return `${Math.round(s / 60)} min`;
  if (s < 86400) { const h = Math.floor(s / 3600); return `${h}h ${Math.round((s - h * 3600) / 60)}m`; }
  const d = Math.floor(s / 86400);
  return `${d}d ${Math.round((s - d * 86400) / 3600)}h`;
}

/** Share recipients arrive as whole percentages, while progress bars use a ratio. */
export function recipientProgress(value: number) {
  const whole = Math.max(0, Math.min(100, value));
  return { ratio: whole / 100, label: `${whole}%` };
}

/** Whole percent; 100 only when it really is finished. */
export function percent(ratio: number): string {
  const r = Math.max(0, Math.min(1, ratio));
  return `${r >= 1 ? 100 : Math.min(99, Math.floor(r * 100))}%`;
}

export function shortHash(hash: string): string {
  return hash.length <= 14 ? hash : `${hash.slice(0, 6)}…${hash.slice(-4)}`;
}

/** A position in a video: 12:47, or 1:02:09 for long ones. Milliseconds in. */
export function clock(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) return '0:00';
  const total = Math.floor(ms / 1000);
  const h = Math.floor(total / 3600), m = Math.floor((total % 3600) / 60), s = total % 60;
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`;
}

/** Subtitles for the shared movie. The picture reaches viewers as a live stream with no film time of its own, so the host
 *  works out which line is on screen from its own position and sends just that line, whenever it changes. */
export interface Cue { start: number; end: number; text: string }

const time = (s: string) => { const m = /^(?:(\d+):)?(\d{1,2}):(\d{2})\.(\d{3})$/.exec(s.trim()); return m ? (Number(m[1] ?? 0) * 3600 + Number(m[2]) * 60 + Number(m[3]) + Number(m[4]) / 1000) : NaN; };

/** The cues of a WebVTT text, in order of start. The simple tags of SubRip are dropped, because the line is shown as text. */
export function parseVtt(vtt: string): Cue[] {
  const cues: Cue[] = [];
  for (const block of vtt.replace(/\r\n?/g, '\n').split(/\n{2,}/)) {
    const lines = block.split('\n');
    const at = lines.findIndex((l) => l.includes('-->'));
    if (at < 0) continue;
    const [a, b] = lines[at].split('-->');
    const start = time(a); const end = time(b.trim().split(/\s+/)[0] ?? '');
    const text = lines.slice(at + 1).join('\n').replace(/<\/?[a-z][^>]*>/gi, '').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&').trim();
    if (Number.isFinite(start) && Number.isFinite(end) && text) cues.push({ start, end, text: text.slice(0, 500) });
  }
  return cues.sort((x, y) => x.start - y.start);
}

/** The text on screen at a moment, or null. When cues overlap the later one wins. */
export function cueAt(cues: Cue[], seconds: number): string | null {
  let found: Cue | null = null;
  for (const c of cues) { if (c.start > seconds) break; if (seconds < c.end) found = c; }
  return found?.text ?? null;
}

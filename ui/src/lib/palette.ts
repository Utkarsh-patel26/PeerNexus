/** Rank commands for what was typed: every word must appear; earlier and tighter matches first. Pure, so it is tested. */
export interface Command { id: string; label: string; hint?: string; group: string; keywords?: string }

export function rank<T extends Command>(commands: T[], query: string): T[] {
  const words = query.toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return commands;
  const scored: { c: T; score: number }[] = [];
  for (const c of commands) {
    const label = c.label.toLowerCase();
    const hay = `${label} ${c.group.toLowerCase()} ${(c.keywords ?? '').toLowerCase()}`;
    let score = 0;
    let ok = true;
    for (const w of words) {
      const at = hay.indexOf(w);
      if (at < 0) { ok = false; break; }
      score += label.startsWith(w) ? 0 : label.split(/\s+/).some((x) => x.startsWith(w)) ? 1 : at < label.length ? 2 : 3;
    }
    if (ok) scored.push({ c, score });
  }
  return scored.sort((a, b) => a.score - b.score).map((s) => s.c);
}

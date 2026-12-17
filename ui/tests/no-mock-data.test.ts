import { describe, expect, it } from 'vitest';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';

/**
 * Screens and components show what the engine says. The in-page demo (?demo=1, used by /design and the layout checks) lives in
 * one place, engine/demo.ts, and only the store may import it; no screen imports mock, fixture or demo data.
 */
const SRC = join(__dirname, '..', 'src');

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(ts|svelte)$/.test(name)) out.push(p);
  }
  return out;
}

const IMPORT = /import[^;]*?from\s+['"]([^'"]+)['"]/g;
const BAD = /(^|\/)(demo|mock|mocks|fixture|fixtures|sample-data)(\.|\/|$)/i;

describe('no mock data in the UI', () => {
  const files = walk(SRC).filter((f) => !relative(SRC, f).replace(/\\/g, '/').startsWith('guest/'));

  it('only the store imports the demo transport', () => {
    const importers = files
      .filter((f) => [...readFileSync(f, 'utf-8').matchAll(IMPORT)].some((m) => BAD.test(m[1])))
      .map((f) => relative(SRC, f).replace(/\\/g, '/'));
    expect(importers).toEqual(['lib/store.svelte.ts']);
  });

  it('no screen or component has a hard-coded list of torrents, peers or rooms', () => {
    const suspects = files
      .filter((f) => /screens\/|components\//.test(f.replace(/\\/g, '/')))
      .filter((f) => /\b(const|let)\s+(torrents|peers|rooms|shares|files)\s*(:[^=]+)?=\s*\[\s*\{/.test(readFileSync(f, 'utf-8')))
      .map((f) => relative(SRC, f).replace(/\\/g, '/'));
    expect(suspects).toEqual([]);
  });
});

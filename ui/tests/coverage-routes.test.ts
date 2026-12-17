import { describe, expect, it } from 'vitest';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

/**
 * Every engine endpoint is used by the UI or is on the list of "internal or CLI only" with a reason
 * (tests/internal-routes.json). A new route that nothing uses fails here.
 */
const ROOT = join(__dirname, '..', '..');
const ROUTER = join(ROOT, 'src/main/java/com/example/jtorrent/web/RestRouter.java');

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(ts|svelte)$/.test(name)) out.push(p);
  }
  return out;
}

function routes(): { method: string; path: string }[] {
  const text = readFileSync(ROUTER, 'utf-8');
  return [...text.matchAll(/register\("([A-Z]+)", "([^"]+)"/g)].map((m) => ({ method: m[1], path: m[2] }));
}

/**
 * The paths the UI writes. A ${...} is one parameter (*); a choice between two words (a ? 'x' : 'y') gives both paths; the
 * two variables that name the action in the path (what, kind) match any word (@).
 */
function uiPaths(): string[] {
  const found = new Set<string>();
  for (const file of walk(join(ROOT, 'ui/src'))) {
    const text = readFileSync(file, 'utf-8');
    for (const m of text.matchAll(/\/api\/(?:\$\{[^}]*\}|[^'"`\s)\\])*/g)) {
      let variants = [m[0]];
      for (;;) {
        const next: string[] = [];
        let changed = false;
        for (const v of variants) {
          const e = v.match(/\$\{([^}]*)\}/);
          if (!e) { next.push(v); continue; }
          changed = true;
          const choice = e[1].match(/\?\s*'([^']*)'\s*:\s*'([^']*)'/);
          if (choice) { next.push(v.replace(e[0], choice[1]), v.replace(e[0], choice[2])); }
          else if (e[1] === 'what' || e[1] === 'kind') { next.push(v.replace(e[0], '@')); }
          else { next.push(v.replace(e[0], '*')); }
        }
        variants = next;
        if (!changed) break;
      }
      variants.forEach((v) => found.add(v));
    }
  }
  return [...found];
}

function matches(route: string, used: string): boolean {
  const a = route.split('/');
  const b = used.split('/');
  if (a.length !== b.length) return false;
  return a.every((seg, i) => seg === b[i] || (seg.startsWith('{') && b[i] === '*') || b[i] === '@');
}

describe('engine endpoints are used by the UI', () => {
  const allow: Record<string, string> = JSON.parse(readFileSync(join(__dirname, 'internal-routes.json'), 'utf-8'));
  const used = uiPaths();

  it('finds the routes', () => {
    expect(routes().length).toBeGreaterThan(60);
  });

  it('every route is used by the UI or listed with a reason', () => {
    const unused = routes()
      .map((r) => `${r.method} ${r.path}`)
      .filter((key) => {
        const path = key.split(' ')[1];
        return !used.some((u) => matches(path, u)) && !(key in allow);
      });
    expect(unused).toEqual([]);
  });

  it('every listed route exists and has a real reason', () => {
    const all = new Set(routes().map((r) => `${r.method} ${r.path}`));
    for (const [key, reason] of Object.entries(allow)) {
      expect(all.has(key), `${key} is not a route any more`).toBe(true);
      expect(reason.length, `${key} needs a reason`).toBeGreaterThan(15);
    }
  });

  it('a listed route that the UI does use is taken off the list', () => {
    const stale = Object.keys(allow).filter((key) => used.some((u) => matches(key.split(' ')[1], u)));
    expect(stale).toEqual([]);
  });
});

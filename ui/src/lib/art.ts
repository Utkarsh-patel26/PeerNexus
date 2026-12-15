/** Seeded generators for the background art, so every render (and every screenshot) draws the same picture. */
export function rng(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** An ink splatter: a ragged blob plus flung droplets, as SVG path data. */
export function splatter(rand: () => number, cx: number, cy: number, r: number): string {
  const points = 22;
  let d = '';
  for (let i = 0; i < points; i++) {
    const angle = (i / points) * Math.PI * 2;
    const spike = i % 3 === 0 ? 1.5 + rand() * 0.9 : 0.78 + rand() * 0.5;
    const x = cx + Math.cos(angle) * r * spike;
    const y = cy + Math.sin(angle) * r * spike;
    d += `${i ? 'L' : 'M'}${x.toFixed(1)},${y.toFixed(1)}`;
  }
  d += 'Z';
  const drops = 9 + Math.floor(rand() * 8);
  for (let i = 0; i < drops; i++) {
    const angle = rand() * Math.PI * 2;
    const dist = r * (1.7 + rand() * 2.6);
    const dr = r * (0.05 + rand() * 0.16);
    const x = cx + Math.cos(angle) * dist;
    const y = cy + Math.sin(angle) * dist;
    d += `M${(x - dr).toFixed(1)},${y.toFixed(1)}a${dr.toFixed(1)},${dr.toFixed(1)} 0 1 0 ${(dr * 2).toFixed(1)},0a${dr.toFixed(1)},${dr.toFixed(1)} 0 1 0 ${(-dr * 2).toFixed(1)},0`;
  }
  return d;
}

/** A dry-brush stroke: many thin bristle lines that start together and break up towards the end. */
export function dryBrush(rand: () => number, x: number, y: number, length: number, thickness: number, bristles = 46): string {
  let d = '';
  for (let i = 0; i < bristles; i++) {
    const offset = (i / bristles) * thickness - thickness / 2;
    const reach = length * (0.55 + rand() * 0.45);
    const start = rand() * length * 0.06;
    const wobble = (rand() - 0.5) * thickness * 0.12;
    d += `M${(x + start).toFixed(1)},${(y + offset).toFixed(1)}q${(reach / 2).toFixed(1)},${wobble.toFixed(1)} ${reach.toFixed(1)},${(wobble * 2 + (rand() - 0.5) * 3).toFixed(1)}`;
  }
  return d;
}

export interface Building { x: number; w: number; h: number; windows: { x: number; y: number; lit: number }[]; sign?: number }

/** A skyline of buildings with window grids; `lit` picks a neon colour (0 none, 1 cyan, 2 magenta, 3 amber). */
export function skyline(rand: () => number, width: number, minH: number, maxH: number, litChance: number): Building[] {
  const out: Building[] = [];
  let x = -20;
  while (x < width) {
    const w = 40 + rand() * 90;
    const h = minH + rand() * (maxH - minH);
    const windows: Building['windows'] = [];
    for (let wy = 14; wy < h - 10; wy += 13) {
      for (let wx = 8; wx < w - 12; wx += 12) {
        if (rand() < 0.5) windows.push({ x: wx, y: wy, lit: rand() < litChance ? 1 + Math.floor(rand() * 3) : 0 });
      }
    }
    out.push({ x, w, h, windows, sign: rand() < 0.22 ? Math.floor(rand() * 3) : undefined });
    x += w + 2 + rand() * 8;
  }
  return out;
}

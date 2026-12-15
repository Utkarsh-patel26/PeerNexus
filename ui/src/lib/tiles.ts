import { rng } from './art';
import { particleCount } from './effects';

/**
 * Ambient art is drawn once into a tile and then only moved: a CSS transform or opacity animation on a layer the browser keeps
 * on the GPU. Nothing is redrawn per frame, which is what made the old canvas loops cost a fifth of a core.
 */
export const CAPS = { rain: 90, petals: 14, clouds: 7, burst: 40 };

function canvas(w: number, h: number) {
  const c = document.createElement('canvas');
  c.width = w;
  c.height = h;
  return { c, g: c.getContext('2d')! };
}

/**
 * A rain tile that repeats seamlessly when shifted by (-W, +H): streaks lean by W/H, so moving a layer by that vector
 * once per cycle is an exact loop. Each streak is drawn again one tile away on every side so none is cut at an edge.
 */
export const RAIN = { w: 240, h: 1200 };
export function rainTile(seed: number, level: number, color: string, alpha: number, long: number): string {
  const { w, h } = RAIN;
  const { c, g } = canvas(w, h);
  const rand = rng(seed);
  const n = particleCount(level, CAPS.rain);
  const lean = w / h;
  g.strokeStyle = color;
  g.lineCap = 'round';
  for (let i = 0; i < n; i++) {
    const x = rand() * w;
    const y = rand() * h;
    const len = long * (0.5 + rand());
    g.globalAlpha = alpha * (0.4 + rand() * 0.6);
    g.lineWidth = 1 + rand() * 0.8;
    for (const dx of [-w, 0, w]) {
      for (const dy of [-h, 0, h]) {
        g.beginPath();
        g.moveTo(x + dx, y + dy);
        g.lineTo(x + dx - len * lean, y + dy - len);
        g.stroke();
      }
    }
  }
  return c.toDataURL('image/png');
}

/** Petals on a square tile, wrapped so it repeats. */
export const PETALS = 640;
export function petalTile(seed: number, level: number, colors: [string, string]): string {
  const { c, g } = canvas(PETALS, PETALS);
  const rand = rng(seed);
  const n = particleCount(level, CAPS.petals);
  for (let i = 0; i < n; i++) {
    const x = rand() * PETALS;
    const y = rand() * PETALS;
    const size = 5 + rand() * 7;
    const rot = rand() * Math.PI * 2;
    g.fillStyle = size > 8 ? colors[1] : colors[0];
    g.globalAlpha = 0.45 + rand() * 0.45;
    for (const dx of [-PETALS, 0, PETALS]) {
      for (const dy of [-PETALS, 0, PETALS]) {
        g.save();
        g.translate(x + dx, y + dy);
        g.rotate(rot);
        g.beginPath();
        g.moveTo(0, -size);
        g.quadraticCurveTo(size * 0.95, -size * 0.25, 0, size);
        g.quadraticCurveTo(-size * 0.95, -size * 0.25, 0, -size);
        g.fill();
        g.restore();
      }
    }
  }
  return c.toDataURL('image/png');
}

/** A horizontal strip of soft clouds that repeats seamlessly sideways. */
export const CLOUD = { w: 1600, h: 300 };
export function cloudStrip(seed: number, level: number, scale: number): string {
  const { w, h } = CLOUD;
  const { c, g } = canvas(w, h);
  const rand = rng(seed);
  const n = Math.max(1, particleCount(level, CAPS.clouds));
  for (let k = 0; k < n; k++) {
    const cx = rand() * w;
    const cy = h * (0.3 + rand() * 0.4);
    const puffs = 7 + Math.floor(rand() * 4);
    for (let i = 0; i < puffs; i++) {
      const x = cx + (i - puffs / 2) * 34 * scale + rand() * 14;
      const y = cy - Math.sin((i / (puffs - 1)) * Math.PI) * 26 * scale + rand() * 12;
      const r = (34 + rand() * 30) * scale;
      for (const dx of [-w, 0, w]) {
        const grad = g.createRadialGradient(x + dx, y, 0, x + dx, y, r);
        grad.addColorStop(0, 'rgba(255,255,255,0.95)');
        grad.addColorStop(0.55, 'rgba(255,255,255,0.45)');
        grad.addColorStop(1, 'rgba(255,255,255,0)');
        g.fillStyle = grad;
        g.fillRect(x + dx - r, y - r, r * 2, r * 2);
      }
    }
  }
  return c.toDataURL('image/png');
}

import { describe, expect, it } from 'vitest';
import jsQR from 'jsqr';
import { qrModules, SAMPLE_LINK } from '../src/lib/qr';

/** Draw the modules as black on white pixels, the way a camera would see them, with the quiet zone round them. */
function render(modules: boolean[][], scale = 6, quiet = 4) {
  const size = (modules.length + quiet * 2) * scale;
  const data = new Uint8ClampedArray(size * size * 4).fill(255);
  modules.forEach((row, y) =>
    row.forEach((on, x) => {
      if (!on) return;
      for (let dy = 0; dy < scale; dy++)
        for (let dx = 0; dx < scale; dx++) {
          const i = (((y + quiet) * scale + dy) * size + (x + quiet) * scale + dx) * 4;
          data[i] = data[i + 1] = data[i + 2] = 0;
        }
    })
  );
  return { data, size };
}

describe('QR code', () => {
  it('a decoder reads the sample link back exactly', () => {
    const { data, size } = render(qrModules(SAMPLE_LINK));
    expect(jsQR(data, size, size)?.data).toBe(SAMPLE_LINK);
  });

  it('is square and has the three finder patterns', () => {
    const m = qrModules(SAMPLE_LINK);
    expect(m.every((row) => row.length === m.length)).toBe(true);
    const n = m.length;
    for (const [x, y] of [[0, 0], [n - 7, 0], [0, n - 7]]) {
      expect(m[y][x] && m[y][x + 6] && m[y + 6][x] && m[y + 6][x + 6]).toBe(true);
    }
  });

  it('the sample link is short enough to scan from a screen', () => {
    expect(SAMPLE_LINK.length).toBeLessThan(140);
    expect(qrModules(SAMPLE_LINK).length).toBeLessThanOrEqual(49);
  });
});

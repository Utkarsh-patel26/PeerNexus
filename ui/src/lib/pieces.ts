/** The daemon's piece map ("1011…") as cells for the picture: 2 is complete, 1 is being fetched now, 0 is missing. */
export function pieceCells(bitfield: string, running: boolean, max = 240): number[] {
  const n = bitfield.length;
  if (!n) return [];
  const out: number[] = [];
  const cells = Math.min(n, max);
  for (let c = 0; c < cells; c++) {
    const from = Math.floor((c * n) / cells);
    const to = Math.max(from + 1, Math.floor(((c + 1) * n) / cells));
    let have = 0;
    for (let i = from; i < to; i++) if (bitfield[i] === '1') have++;
    out.push(have === to - from ? 2 : have > 0 ? 1 : 0);
  }
  if (running) {
    // the first gap after the finished block is what the engine is fetching
    let i = out.indexOf(0);
    for (let k = 0; i >= 0 && k < 4 && i + k < out.length; k++) if (out[i + k] === 0) out[i + k] = 1;
  }
  return out;
}

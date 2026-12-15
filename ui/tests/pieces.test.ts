import { describe, expect, it } from 'vitest';
import { pieceCells } from '../src/lib/pieces';

describe('piece map cells', () => {
  it('one cell per piece when there are few', () => {
    expect(pieceCells('1100', false)).toEqual([2, 2, 0, 0]);
  });
  it('groups many pieces into a bounded number of cells, partly done ones are "fetching"', () => {
    const cells = pieceCells('1'.repeat(10) + '10' + '0'.repeat(8), false, 5);
    expect(cells).toEqual([2, 2, 1, 0, 0]);
  });
  it('marks the first gap as being fetched only while running', () => {
    expect(pieceCells('11000000', true)).toEqual([2, 2, 1, 1, 1, 1, 0, 0]);
    expect(pieceCells('11000000', false)).toEqual([2, 2, 0, 0, 0, 0, 0, 0]);
  });
  it('an empty map is empty', () => {
    expect(pieceCells('', true)).toEqual([]);
  });
});

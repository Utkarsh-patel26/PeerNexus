import { expect, test } from 'vitest';
import { encodeSelection } from '../src/lib/fileSelection';
import type { FileEntry } from '../src/lib/engine/types';

function file(index: number): FileEntry {
  return { index, path: String(index), priority: 'NORMAL', size: 12, progress: 0 };
}

test.each([1, 1000, 100000])('selection of %i keeps original indices and freezes the snapshot', count => {
  const files = Array.from({ length: count }, (_, i) => file(count - i - 1));
  const payload = encodeSelection(files, (_, i) => i ? 'SKIP' : 'HIGH');
  files[0].priority = 'LOW';
  expect(payload).toBe('0'.repeat(count - 1) + '3');
});

test('rejects duplicate, missing, out-of-range and fractional indices', () => {
  for (const indices of [[0, 0], [1], [-1], [1.1], [0, 2]]) {
    expect(() => encodeSelection(indices.map(file))).toThrow('Invalid file list');
  }
});

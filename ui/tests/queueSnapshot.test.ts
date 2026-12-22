import { expect, it, vi } from 'vitest';
import type { TorrentRow } from '../src/lib/engine/types';
import { queueSnapshot, serialRefresh } from '../src/lib/queueSnapshot';

const row: TorrentRow = {
  hash: 'a', name: 'First', size: 123, downloaded: 40, uploaded: 9, downloadRate: 4,
  uploadRate: 0, progress: 0.3, state: 'DOWNLOADING', peers: 2, queuePosition: 1
};

it('retains the array while idle and detects each updated field', () => {
  const before = [row];
  expect(queueSnapshot(before, [{ ...row }])).toBe(before);
  for (const [key, value] of Object.entries(row)) {
    const change = { ...row, [key]: typeof value === 'number' ? value + 1 : 'different' };
    const next = queueSnapshot(before, [change]);
    expect(next).not.toBe(before);
    expect(next[0]).toBe(change);
  }
});

it('preserves order, insertion and removal without redrawing unchanged peers', () => {
  const other = { ...row, hash: 'b' };
  const added = { ...row, hash: 'c' };
  const before = [row, other];
  const next = queueSnapshot(before, [{ ...other }, added, { ...row }]);
  expect(next[0]).toBe(other);
  expect(next[1]).toBe(added);
  expect(next[2]).toBe(row);
  expect(queueSnapshot(next, [])).toEqual([]);
  expect(before).toEqual([row, other]);
});

it('replaces an error row when its explanation changes', () => {
  const before: TorrentRow[] = [{ ...row, state: 'ERROR', error: 'Destination unavailable' }];
  const changed: TorrentRow = { ...before[0], error: 'No space left on device' };
  expect(queueSnapshot(before, [changed])[0]).toBe(changed);
});

it('runs one trailing refresh after a burst and accepts more events after an error', async () => {
  let release!: () => void;
  const read = vi.fn(async () => {}).mockImplementationOnce(() => new Promise<void>(resolve => { release = resolve; }));
  const refresh = serialRefresh(read);
  const first = refresh();
  for (let i = 0; i < 50; i++) expect(refresh()).toBe(first);
  expect(read).toHaveBeenCalledTimes(1);
  release();
  await first;
  expect(read).toHaveBeenCalledTimes(2);
  read.mockRejectedValueOnce(new Error('offline'));
  await expect(refresh()).rejects.toThrow('offline');
  await refresh();
  expect(read).toHaveBeenCalledTimes(4);
});

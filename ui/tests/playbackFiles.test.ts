import { expect, test } from 'vitest';
import type { FileEntry } from '../src/lib/engine/types';
import { playbackFiles } from '../src/lib/playbackFiles';

const media = (index: number, size: number, media?: FileEntry['media'], priority: FileEntry['priority'] = 'NORMAL'): FileEntry =>
  ({ index, path: String(index), size, media, priority, progress: 0 });

test('episodes retain torrent order and original indices despite larger excluded files', () => {
  const series = [media(2, 20, 'video'), media(5, 30, 'video')];
  expect(playbackFiles([media(0, 100), media(1, 90, 'video', 'SKIP'), series[0],
    media(3, 60, 'audio'), media(4, 0, 'video'), series[1]])).toEqual(series);
  expect(playbackFiles([series[0]])).toEqual([series[0]]);
});

test('audio fallback requires included, nonempty files and known metadata', () => {
  const audio = media(9, 20, 'audio');
  expect(playbackFiles([media(0, 70, 'video', 'SKIP'), audio])).toEqual([audio]);
  expect(playbackFiles([media(0, 0, 'video'), media(1, 100), media(2, 20, 'audio', 'SKIP')])).toEqual([]);
  expect(playbackFiles([])).toEqual([]);
});

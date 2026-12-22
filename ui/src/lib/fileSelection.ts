import type { FileEntry, Priority } from './engine/types';

const digit: Record<Priority, string> = { SKIP: '0', LOW: '1', NORMAL: '2', HIGH: '3' };

// Index by torrent position even if the file list is displayed in a different order.
export function encodeSelection(files: FileEntry[], choose = (file: FileEntry, _row: number) => file.priority) {
  if (!files.length || files.length > 500_000) throw new Error('Choose from 1 to 500,000 files.');
  const levels = new Array<string>(files.length);
  files.forEach((file, row) => {
    const index = file.index;
    if (!Number.isInteger(index) || index < 0 || index >= files.length || levels[index] !== undefined) {
      throw new Error('Invalid file list. Refresh the download before choosing files.');
    }
    const level = digit[choose(file, row)];
    if (level === undefined) throw new Error('Invalid file priority.');
    levels[index] = level;
  });
  return levels.join('');
}

import type { FileEntry } from './engine/types';

export function playbackFiles(files: FileEntry[]) {
  const available = files.filter(file => file.media && file.priority !== 'SKIP' && file.size > 0);
  const videos = available.filter(file => file.media === 'video');
  return videos.length ? videos : available;
}

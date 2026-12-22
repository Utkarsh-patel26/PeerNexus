import { visiblePoll } from '../visiblePoll';

/** The receiver can disappear while WebRTC statistics are being collected. */
export function watchMovieStats(
  read: () => Promise<{ width: number; height: number } | null>,
  show: (resolution: string) => void,
) {
  let disposed = false;
  const stop = visiblePoll(async () => {
    const frame = await read().catch(() => null);
    if (!disposed) show(frame?.width && frame.height ? `${frame.width}×${frame.height}` : '');
  }, 1500);
  return () => {
    disposed = true;
    stop();
  };
}

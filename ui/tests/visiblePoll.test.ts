import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { visiblePoll } from '../src/lib/visiblePoll';
import { watchMovieStats } from '../src/lib/calls/movieStats';

it('suspends receiver stats, recovers from a lost frame and ignores obsolete results', async () => {
  hide(true);
  const show = vi.fn();
  let finish!: (value: { width: number; height: number }) => void;
  const read = vi.fn()
    .mockRejectedValueOnce(new Error('receiver changed'))
    .mockResolvedValueOnce({ width: 1280, height: 720 })
    .mockImplementation(() => new Promise(resolve => { finish = resolve; }));
  const stop = watchMovieStats(read, show);
  await vi.advanceTimersByTimeAsync(5000);
  expect(read).not.toHaveBeenCalled();
  hide(false);
  await vi.advanceTimersByTimeAsync(1500);
  expect(show.mock.calls).toEqual([[''], ['1280×720']]);
  await vi.advanceTimersByTimeAsync(6000);
  expect(read).toHaveBeenCalledTimes(3);
  stop();
  finish({ width: 640, height: 480 });
  await vi.advanceTimersByTimeAsync(5000);
  expect(show).toHaveBeenCalledTimes(2);
  expect(vi.getTimerCount()).toBe(0);
});

function hide(hidden: boolean) {
  Object.defineProperty(document, 'hidden', { value: hidden, configurable: true });
  document.dispatchEvent(new Event('visibilitychange'));
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal('document', new EventTarget());
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

it('starts only when visible, suspends immediately and reloads on return', async () => {
  hide(true);
  const load = vi.fn(async () => {});
  const stop = visiblePoll(load, () => 1500);
  await vi.advanceTimersByTimeAsync(60000);
  expect(load).not.toHaveBeenCalled();
  hide(false);
  await vi.advanceTimersByTimeAsync(1500);
  expect(load).toHaveBeenCalledTimes(2);
  hide(true);
  await vi.advanceTimersByTimeAsync(60000);
  expect(load).toHaveBeenCalledTimes(2);
  hide(false);
  expect(load).toHaveBeenCalledTimes(3);
  stop();
  hide(true);
  hide(false);
  await vi.advanceTimersByTimeAsync(60000);
  expect(load).toHaveBeenCalledTimes(3);
  expect(vi.getTimerCount()).toBe(0);
});

it('coalesces restores during a slow read and never reschedules after teardown', async () => {
  let finish!: () => void;
  const load = vi.fn(() => new Promise<void>(resolve => { finish = resolve; }));
  const stop = visiblePoll(load, 1000);
  hide(true);
  hide(false);
  hide(true);
  hide(false);
  await vi.advanceTimersByTimeAsync(5000);
  expect(load).toHaveBeenCalledTimes(1);
  finish();
  await vi.advanceTimersByTimeAsync(1);
  expect(load).toHaveBeenCalledTimes(2);
  stop();
  finish();
  await vi.advanceTimersByTimeAsync(5000);
  expect(vi.getTimerCount()).toBe(0);
  expect(load).toHaveBeenCalledTimes(2);
});

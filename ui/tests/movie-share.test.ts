import { beforeEach, describe, expect, it, vi } from 'vitest';

// Stopping a movie while it is still being prepared: nothing of it may reach the room afterwards.
const requests: string[] = [];
let answerPost: (movie: unknown) => void = () => {};
vi.mock('../src/lib/store.svelte', () => ({ app: { client: {
  post: (path: string) => { requests.push(`POST ${path}`); return new Promise((ok) => { answerPost = (movie) => ok({ movie }); }); },
  del: async (path: string) => { requests.push(`DELETE ${path}`); }
} } }));
let moveTo: (next: unknown) => void = () => {};
let server: unknown = null;
const publisher = { sent: [] as unknown[], async publishMovie(s: unknown) { this.sent.push(s); }, async unpublishMovie() { this.sent.length = 0; }, async addMovieTrack() { /* no */ } };
vi.mock('../src/lib/calls/calls.svelte', () => ({ calls: { announceMovie: () => {}, announceCue: () => {}, whenServer: async () => server, directPublisher: publisher, onServer: (w: (next: unknown) => void) => { moveTo = w; return () => {}; } } }));

const track = { getSettings: () => ({ width: 640, height: 360 }), stop: vi.fn(), addEventListener: () => {} };
const stream = { getVideoTracks: () => [track], getTracks: () => [track], addEventListener: () => {} };
let startPlaying: () => void = () => {};
const video = { style: {}, dataset: {}, readyState: 4, videoWidth: 640, videoHeight: 360, src: '', addEventListener: () => {}, removeAttribute: () => {}, load: () => {}, pause: () => {}, play: () => new Promise<void>((ok) => { startPlaying = ok; }), captureStream: () => stream };
vi.stubGlobal('document', { createElement: () => video });
const { hostMovie } = await import('../src/lib/calls/movie.svelte');

const settle = () => new Promise((r) => setTimeout(r, 20));
const movie = { name: 'Film.mp4', url: '/movie/t', mp4: '/movie/t.mp4', ffmpeg: true };
beforeEach(async () => { await hostMovie.stop(); requests.length = 0; publisher.sent.length = 0; server = null; });

describe('sharing a movie', () => {
  it('is sent when nothing stops it', async () => {
    const done = hostMovie.share('r', 'Film.mp4');
    answerPost(movie); await settle(); startPlaying(); await done;
    expect(hostMovie.sharing).toBe(true);
    expect(hostMovie.busy).toBe(false);
    expect(publisher.sent).toHaveLength(1);
  });

  it('stays stopped when it is stopped before the video starts', async () => {
    const done = hostMovie.share('r', 'Film.mp4');
    answerPost(movie); await settle();
    await hostMovie.stop();
    startPlaying(); await done;
    expect(hostMovie.sharing).toBe(false);
    expect(hostMovie.error).toBeNull();
    expect(publisher.sent).toHaveLength(0);
  });

  it('closes the link that the engine makes after the stop', async () => {
    const done = hostMovie.share('r', 'Film.mp4');
    await hostMovie.stop();
    requests.length = 0;
    answerPost(movie); await done;
    expect(requests).toEqual(['DELETE /api/rooms/r/movie']);
    expect(hostMovie.sharing).toBe(false);
  });

  /** A media server that refuses the first few times. */
  const media = (refusals: number) => ({ asked: 0, sent: [] as unknown[], async publishMovie(x: unknown) { if (this.asked++ < refusals) throw new Error('not ready'); this.sent.push(x); }, async unpublishMovie() { this.sent.length = 0; }, async addMovieTrack() { /* no */ } });
  const sharing = async () => { server = media(0); const done = hostMovie.share('r', 'Film.mp4'); answerPost(movie); await settle(); startPlaying(); await done; vi.useFakeTimers(); };

  it('is sent to the server the call moves to, also when that takes a second try', async () => {
    await sharing();
    try {
      const next = media(1); moveTo(next); await vi.advanceTimersByTimeAsync(1100);
      expect(next.sent).toHaveLength(1); expect(hostMovie.error).toBeNull(); expect(hostMovie.unsent).toBe(false);
    } finally { vi.useRealTimers(); }
  });

  it('says that nobody sees it when it cannot be sent there, and sends it when the host asks again', async () => {
    await sharing();
    try {
      const next = media(3); moveTo(next); await vi.advanceTimersByTimeAsync(10000);
      expect(next.asked).toBe(3); // and no more by itself
      expect(hostMovie.error).toContain('cannot see'); expect(hostMovie.unsent).toBe(true); expect(hostMovie.sharing).toBe(true);
      await hostMovie.sendAgain();
      expect(next.sent).toHaveLength(1); expect(hostMovie.error).toBeNull(); expect(hostMovie.unsent).toBe(false);
    } finally { vi.useRealTimers(); }
  });

  it('is not sent again once it was stopped', async () => {
    await sharing();
    try {
      const next = media(1); moveTo(next); await vi.advanceTimersByTimeAsync(100);
      await hostMovie.stop(); await vi.advanceTimersByTimeAsync(5000);
      expect(next.asked).toBe(1); expect(hostMovie.error).toBeNull();
    } finally { vi.useRealTimers(); }
  });
});

import { beforeEach, describe, expect, it, vi } from 'vitest';

// Stopping a movie while it is still being prepared: nothing of it may reach the room afterwards.
const requests: string[] = [];
let answerPost: (movie: unknown) => void = () => {};
vi.mock('../src/lib/store.svelte', () => ({ app: { client: {
  post: (path: string) => { requests.push(`POST ${path}`); return new Promise((ok) => { answerPost = (movie) => ok({ movie }); }); },
  del: async (path: string) => { requests.push(`DELETE ${path}`); }
} } }));
const publisher = { sent: [] as unknown[], async publishMovie(s: unknown) { this.sent.push(s); }, async unpublishMovie() { this.sent.length = 0; }, async addMovieTrack() { /* no */ } };
vi.mock('../src/lib/calls/calls.svelte', () => ({ calls: { announceMovie: () => {}, announceCue: () => {}, whenServer: async () => null, directPublisher: publisher, onServer: () => () => {} } }));

const track = { getSettings: () => ({ width: 640, height: 360 }), stop: vi.fn(), addEventListener: () => {} };
const stream = { getVideoTracks: () => [track], getTracks: () => [track], addEventListener: () => {} };
let startPlaying: () => void = () => {};
const video = { style: {}, dataset: {}, readyState: 4, videoWidth: 640, videoHeight: 360, src: '', addEventListener: () => {}, removeAttribute: () => {}, load: () => {}, pause: () => {}, play: () => new Promise<void>((ok) => { startPlaying = ok; }), captureStream: () => stream };
vi.stubGlobal('document', { createElement: () => video });
const { hostMovie } = await import('../src/lib/calls/movie.svelte');

const settle = () => new Promise((r) => setTimeout(r, 20));
const movie = { name: 'Film.mp4', url: '/movie/t', mp4: '/movie/t.mp4', ffmpeg: true };
beforeEach(async () => { await hostMovie.stop(); requests.length = 0; publisher.sent.length = 0; });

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
});

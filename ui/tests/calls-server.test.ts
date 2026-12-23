import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

// The call's moves between direct connections and the server, which a shared movie depends on: a movie shared at once after
// another one was stopped must not be lost with the server that the call is letting go of.
vi.mock('../src/lib/store.svelte', () => ({ app: { client: { get: async () => ({ sfu: { url: 'ws://server', token: 't' } }), post: async () => ({}), onEvent: () => () => {} } } }));
const servers: FakeServer[] = [];
class FakeServer {
  peers = new Map(); connected = true; disconnected = false; published: unknown[] = [];
  constructor() { servers.push(this); }
  async connect() { /* connected */ }
  disconnect() { this.disconnected = true; this.connected = false; }
  async setMuted() { /* no */ }
  async setCameraOff() { /* no */ }
  setVisible() { /* no */ }
  setWatching() { /* no */ }
  async publishMovie(stream: unknown) { this.published.push(stream); }
}
vi.mock('../src/lib/calls/sfu', () => ({ SfuCall: FakeServer }));

vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {}, removeItem: () => {} });
const { calls } = await import('../src/lib/calls/calls.svelte');
type Inside = { mesh: unknown; sfu: FakeServer | null; mode: 'mesh' | 'sfu'; inCall: boolean; roomId: string; rethink(): Promise<void> };
const inside = calls as unknown as Inside;

/** The part of a mesh that deciding about the server looks at. */
function fakeMesh(over: Partial<{ size: number; movie: unknown; hasServerOnly: boolean }> = {}) {
  const mesh = { size: 3, movie: null as unknown, hasServerOnly: false, present: new Map(), peers: new Map(), inCall: true, muted: false, cameraOff: false, cue: null, linksOn: true, setLinks(on: boolean) { mesh.linksOn = on; }, measure: async () => {}, ...over };
  return mesh;
}

beforeEach(() => { vi.useFakeTimers(); servers.length = 0; inside.inCall = true; inside.roomId = 'r'; });
afterEach(() => { vi.useRealTimers(); inside.mesh = null; inside.sfu = null; inside.mode = 'mesh'; });

describe('letting go of the server when the call is small again', () => {
  it('lets it go when nothing needs it, after the direct connections had time to come up', async () => {
    const server = new FakeServer(); const mesh = fakeMesh();
    inside.mesh = mesh; inside.sfu = server; inside.mode = 'sfu';
    const done = inside.rethink();
    await vi.advanceTimersByTimeAsync(1600);
    await done;
    expect(server.disconnected).toBe(true);
    expect(inside.mode).toBe('mesh');
  });

  it('stays on the server when a movie is shared while the direct connections come up', async () => {
    const server = new FakeServer(); const mesh = fakeMesh();
    inside.mesh = mesh; inside.sfu = server; inside.mode = 'sfu';
    const done = inside.rethink();
    await vi.advanceTimersByTimeAsync(500);
    mesh.movie = { from: 'me', title: 'Next.mp4' }; // the host shares the next movie in the middle of it
    await vi.advanceTimersByTimeAsync(1200);
    await done;
    expect(server.disconnected).toBe(false);
    expect(inside.mode).toBe('sfu');
    expect(inside.sfu).toBe(server);
    expect(mesh.linksOn).toBe(false); // and the direct links that were brought back are closed again
  });

  it('stays on the server when someone who can only use the server arrives in that time', async () => {
    const server = new FakeServer(); const mesh = fakeMesh();
    inside.mesh = mesh; inside.sfu = server; inside.mode = 'sfu';
    const done = inside.rethink();
    await vi.advanceTimersByTimeAsync(300);
    mesh.hasServerOnly = true;
    await vi.advanceTimersByTimeAsync(1500);
    await done;
    expect(server.disconnected).toBe(false);
    expect(inside.mode).toBe('sfu');
  });
});

describe('waiting for a server to send through', () => {
  it('gives the server the call is on, and tells watchers when the call connects to a new one', async () => {
    const mesh = fakeMesh({ size: 6 });
    inside.mesh = mesh; inside.sfu = null; inside.mode = 'mesh';
    const told: unknown[] = [];
    const stop = calls.onServer((s) => told.push(s));
    const wait = calls.whenServer(5000);
    await vi.advanceTimersByTimeAsync(10);
    await inside.rethink();
    await vi.advanceTimersByTimeAsync(300);
    expect(await wait).toBe(servers[0]);
    expect(servers).toHaveLength(1);
    expect(told).toEqual([servers[0]]);
    expect(await calls.whenServer(1000)).toBe(servers[0]);
    stop();
  });

  it('gives nothing when there is no server in the time given', async () => {
    inside.mesh = fakeMesh(); inside.sfu = null; inside.mode = 'mesh';
    const wait = calls.whenServer(1000);
    await vi.advanceTimersByTimeAsync(1500);
    expect(await wait).toBeNull();
  });
});

describe('a call whose name changed, because someone was removed or the room was locked', () => {
  const moving = calls as unknown as Inside & { moved: boolean; muted: boolean };
  it('goes to the new one and lets go of the old one', async () => {
    const old = new FakeServer(); inside.mesh = fakeMesh({ size: 6 }); inside.sfu = old; inside.mode = 'sfu';
    moving.moved = true;
    await inside.rethink();
    expect(old.disconnected).toBe(true);
    expect(inside.sfu).toBe(servers[1]); expect(servers[1].connected).toBe(true); expect(inside.mode).toBe('sfu');
    await inside.rethink();
    expect(servers).toHaveLength(2); // once
  });
  it('does not stay on the old one when the new one cannot be reached', async () => {
    const old = new FakeServer(); const mesh = fakeMesh({ size: 6 }); inside.mesh = mesh; inside.sfu = old; inside.mode = 'sfu';
    const connect = vi.spyOn(FakeServer.prototype, 'connect').mockRejectedValueOnce(new Error('away'));
    moving.moved = true;
    await inside.rethink();
    expect(old.disconnected).toBe(true); expect(mesh.linksOn).toBe(true); expect(inside.mode).toBe('mesh');
    connect.mockRestore();
    await vi.advanceTimersByTimeAsync(1100); // and it tries again
    expect(inside.mode).toBe('sfu'); expect(mesh.linksOn).toBe(false);
  });
});

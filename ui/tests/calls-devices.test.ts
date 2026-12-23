import { beforeEach, describe, expect, it, vi } from 'vitest';

// The camera and the microphone of a call: one works without the other, a change reaches everybody, and nothing stays on.
vi.mock('../src/lib/store.svelte', () => ({ app: { client: { get: async () => ({ sfu: {} }), post: async () => ({}), onEvent: () => () => {} } } }));

class FakeTrack { enabled = true; stopped = false; constructor(readonly kind: string, readonly id: string) {} stop() { this.stopped = true; } getSettings() { return {}; } }
class FakeStream {
  constructor(private tracks: FakeTrack[] = []) {}
  getTracks() { return [...this.tracks]; }
  getAudioTracks() { return this.tracks.filter((t) => t.kind === 'audio'); }
  getVideoTracks() { return this.tracks.filter((t) => t.kind === 'video'); }
  addTrack(t: FakeTrack) { this.tracks.push(t); }
  removeTrack(t: FakeTrack) { this.tracks = this.tracks.filter((x) => x !== t); }
}
const has = { audio: true, video: true };
let problem = 'NotFoundError';
let gate: Promise<void> | null = null;
const made: FakeTrack[] = [];
const getUserMedia = async (wants: Record<string, unknown>) => {
  await gate;
  const kinds = (['audio', 'video'] as const).filter((k) => wants[k]);
  if (kinds.some((k) => !has[k])) throw Object.assign(new Error('no'), { name: problem });
  const tracks = kinds.map((k) => new FakeTrack(k, `${k}${made.length}`));
  made.push(...tracks);
  return new FakeStream(tracks);
};
vi.stubGlobal('MediaStream', FakeStream);
vi.stubGlobal('RTCPeerConnection', class {});
vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {}, removeItem: () => {} });
vi.stubGlobal('navigator', { userAgent: 'Chrome/140', mediaDevices: { getUserMedia, enumerateDevices: async () => [] } });
const { calls } = await import('../src/lib/calls/calls.svelte');
const tracks = (kind: string) => (calls.local as unknown as FakeStream | null)?.getTracks().filter((t) => t.kind === kind) ?? [];
const settle = () => new Promise((r) => setTimeout(r, 10));

beforeEach(() => { calls.leave(); calls.error = null; calls.audioId = ''; calls.videoId = ''; made.length = 0; has.audio = has.video = true; gate = null; problem = 'NotFoundError'; });

describe('joining a call', () => {
  it('goes in with the microphone when there is no camera, and says so', async () => {
    has.video = false;
    await calls.join('r', 'me', 'Ada');
    expect(tracks('audio')).toHaveLength(1);
    expect(calls.muted).toBe(false);
    expect(calls.cameraOff).toBe(true);
    expect(calls.error).toContain('The camera could not be used: none was found. The others can hear you.');
  });
  it('goes in with the camera when the microphone is refused', async () => {
    has.audio = false; problem = 'NotAllowedError';
    await calls.join('r', 'me', 'Ada');
    expect(tracks('video')).toHaveLength(1);
    expect(calls.muted).toBe(true);
    expect(calls.error).toContain('not hear you');
  });
  it('lets a person listen when both are refused', async () => {
    has.audio = has.video = false; problem = 'NotAllowedError';
    await calls.join('r', 'me', 'Ada');
    expect(calls.inCall).toBe(true);
    expect(calls.local).toBeNull();
    expect(calls.error).toContain('it is not allowed');
  });
});

describe('changing a device during a call', () => {
  it('turns on a camera that came later', async () => {
    has.video = false;
    await calls.join('r', 'me', 'Ada');
    has.video = true;
    calls.toggleCamera(); await settle();
    expect(tracks('video')).toHaveLength(1);
    expect(calls.cameraOff).toBe(false);
    expect(calls.error).toBeNull();
  });
  it('sends the new microphone through the call server too', async () => {
    await calls.join('r', 'me', 'Ada');
    const sent: unknown[] = [];
    (calls as unknown as { sfu: unknown }).sfu = { peers: new Map(), replaceTrack: async (_k: string, t: unknown) => { sent.push(t); }, disconnect: () => {}, setMuted: async () => {}, setCameraOff: async () => {} };
    const old = tracks('audio')[0];
    await calls.pick('audio', 'usb');
    expect(old.stopped).toBe(true);
    expect(sent).toEqual(tracks('audio'));
    expect(sent[0]).not.toBe(old);
  });
  it('keeps the one that works when the other does not open', async () => {
    await calls.join('r', 'me', 'Ada');
    const old = tracks('audio')[0];
    has.audio = false; problem = 'NotReadableError';
    await calls.pick('audio', 'usb');
    expect(tracks('audio')).toEqual([old]);
    expect(old.stopped).toBe(false);
    expect(calls.audioId).toBe('');
    expect(calls.error).toContain('another program is using it');
  });
  it('turns off a device that opens after the call was left', async () => {
    await calls.join('r', 'me', 'Ada');
    let open = () => {}; gate = new Promise((r) => { open = r; });
    const picking = calls.pick('audio', 'usb');
    calls.leave(); open(); await picking;
    expect(made.every((t) => t.stopped)).toBe(true);
  });
});

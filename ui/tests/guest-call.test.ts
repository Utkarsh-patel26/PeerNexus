import { beforeEach, describe, expect, it, vi } from 'vitest';
import { GuestCall } from '../src/guest/call';
import type { GuestRoom } from '../src/guest/room';

// Whoever is out of the room, by choice or not, must not go on being recorded, also when the browser was still asking.
class Track { stopped = false; stop() { this.stopped = true; } attach() {} }
const opened: Track[] = [];
let asking: Array<() => void> = [];
let hold = false;
class Participant {
  trackPublications = new Map<string, { track: Track }>();
  private async enable(kind: string, on: boolean) {
    if (!on) { this.trackPublications.get(kind)?.track.stop(); this.trackPublications.delete(kind); return; }
    if (hold) await new Promise<void>((r) => asking.push(r));
    const track = new Track(); opened.push(track); this.trackPublications.set(kind, { track });
  }
  setMicrophoneEnabled(on: boolean) { return this.enable('microphone', on); }
  setCameraEnabled(on: boolean) { return this.enable('camera', on); }
  getTrackPublication(kind: string) { return this.trackPublications.get(kind); }
}
class FakeRoom {
  static made: FakeRoom[] = [];
  connected = false; remoteParticipants = new Map(); localParticipant = new Participant();
  constructor() { FakeRoom.made.push(this); }
  on() {} async connect() { this.connected = true; } async disconnect() { this.connected = false; }
}
vi.mock('livekit-client', () => ({ Room: FakeRoom, RoomEvent: {}, Track: { Source: { Camera: 'camera', Microphone: 'microphone' } } }));

const element = () => ({ style: {}, setAttribute() {}, append() {}, remove() {} });
const events = { tiles() {}, movie() {}, cue() {}, status() {}, attach: () => element() as unknown as HTMLElement };
const make = () => new GuestCall({ relayUrl: 'http://relay.example', myNodeIdText: 'me', link: { idText: 'room' }, sendToAll() { throw new Error('The room connection is closed.'); } } as unknown as GuestRoom, 'Bea', events, element() as unknown as HTMLElement);
const turn = () => new Promise((r) => setTimeout(r));

describe('the call of a guest in a browser', () => {
  beforeEach(() => {
    opened.length = 0; asking = []; hold = false; FakeRoom.made.length = 0;
    vi.stubGlobal('location', { origin: 'http://page.example' });
    vi.stubGlobal('document', { documentElement: { dataset: {} }, createElement: element, body: { append() {} } });
    vi.stubGlobal('fetch', async () => ({ ok: true, json: async () => ({ url: 'ws://call.example', token: 't' }) }));
  });
  const started = async () => { const call = make(); (call as unknown as { hello(): void }).hello = () => {}; await call.start(); return call; };

  it('gives the camera and the microphone back when the room is closed, even if the room no longer takes a goodbye', async () => {
    const call = await started(); await call.join();
    expect(opened).toHaveLength(2);
    call.stop();
    expect(opened.every((t) => t.stopped)).toBe(true); expect(FakeRoom.made[0].connected).toBe(false);
  });
  it('gives back a microphone that is ready only after the guest was removed, and does not ask for the camera', async () => {
    const call = await started(); hold = true;
    const joining = call.join(); await turn();
    call.stop(); asking.forEach((answer) => answer()); await joining;
    expect(opened).toHaveLength(1); expect(opened[0].stopped).toBe(true);
  });
  it('does not connect to the call server when the room closed while it was being looked up', async () => {
    const call = make(); const starting = call.start(); call.stop();
    expect(await starting).toBe(false); expect(FakeRoom.made).toHaveLength(0);
  });
});

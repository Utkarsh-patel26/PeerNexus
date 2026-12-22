import { describe, expect, it } from 'vitest';
import { CallMesh, type Signaller } from '../src/lib/calls/mesh';
import { CandidateBatcher, decodeSignal, encodeSignal, isPolite, qualityOf, type SignalMessage } from '../src/lib/calls/signals';

class FakeStream { constructor(public tracks: FakeTrack[] = []) {} getTracks() { return this.tracks; } getAudioTracks() { return this.tracks.filter((t) => t.kind === 'audio'); } getVideoTracks() { return this.tracks.filter((t) => t.kind === 'video'); } addTrack(t: FakeTrack) { this.tracks.push(t); } removeTrack(t: FakeTrack) { this.tracks = this.tracks.filter((x) => x !== t); } }
class FakeTrack { enabled = true; stopped = false; constructor(public kind: 'audio' | 'video', public id = `${kind}-${Math.random().toString(36).slice(2, 6)}`) {} stop() { this.stopped = true; } }
(globalThis as unknown as { MediaStream: unknown }).MediaStream = FakeStream;

/** Enough of an RTCPeerConnection to run the negotiation: the states, the descriptions and the events. */
class FakePC {
  signalingState = 'stable'; connectionState = 'new'; iceConnectionState = 'new';
  localDescription: { type: string; sdp: string } | null = null; remoteDescription: { type: string; sdp: string } | null = null;
  onicecandidate: ((e: { candidate: unknown }) => void) | null = null; onnegotiationneeded: (() => void) | null = null;
  ontrack: ((e: { streams: FakeStream[]; track: FakeTrack }) => void) | null = null; onconnectionstatechange: (() => void) | null = null; oniceconnectionstatechange: (() => void) | null = null;
  added: FakeTrack[] = []; candidates: unknown[] = []; closed = false; offersMade = 0;
  /** Tracks that the last description already covers: a browser only asks to negotiate again for what it does not */
  covered = new Set<string>();
  addTrack(track: FakeTrack) { this.added.push(track); queueMicrotask(() => { if (this.signalingState === 'stable' && this.added.some((t) => !this.covered.has(t.id))) this.onnegotiationneeded?.(); }); return { track } as unknown as RTCRtpSender; }
  getSenders() { return []; } getTransceivers() { return []; }
  async setLocalDescription() {
    for (const t of this.added) this.covered.add(t.id);
    if (this.signalingState === 'have-remote-offer') { this.localDescription = { type: 'answer', sdp: JSON.stringify(this.added.map((t) => t.id)) }; this.signalingState = 'stable'; this.connectionState = 'connected'; this.onconnectionstatechange?.(); }
    else { this.offersMade++; this.localDescription = { type: 'offer', sdp: JSON.stringify(this.added.map((t) => t.id)) }; this.signalingState = 'have-local-offer'; }
  }
  async setRemoteDescription(d: { type: string; sdp?: string }) {
    if (d.type === 'offer' && this.signalingState === 'have-local-offer') { this.signalingState = 'stable'; this.localDescription = null; } // the browser rolls the polite side back by itself
    this.remoteDescription = { type: d.type, sdp: d.sdp ?? '[]' };
    this.signalingState = d.type === 'offer' ? 'have-remote-offer' : 'stable';
    if (d.type === 'answer') { this.connectionState = 'connected'; this.onconnectionstatechange?.(); }
    for (const id of JSON.parse(d.sdp ?? '[]') as string[]) this.ontrack?.({ streams: [new FakeStream([new FakeTrack('video', id)])], track: new FakeTrack('video', id) });
  }
  restarts = 0;
  /** A browser asks to negotiate again after this, and the next offer starts the connection over */
  restartIce() { this.restarts++; queueMicrotask(() => { if (this.signalingState === 'stable') this.onnegotiationneeded?.(); }); }
  async addIceCandidate(c: unknown) { this.candidates.push(c); }
  async getStats() { return new Map(); }
  close() { this.closed = true; }
}

/** Members who reach each other through an in-memory room; messages are delivered one after another. */
function room(ids: string[]) {
  const meshes = new Map<string, CallMesh>(); const pcs = new Map<string, FakePC[]>(); const log: { from: string; to: string; m: SignalMessage }[] = [];
  const queue: (() => Promise<void>)[] = []; let running = false;
  const pump = async () => { if (running) return; running = true; while (queue.length) await queue.shift()!(); running = false; };
  for (const id of ids) {
    const signaller: Signaller = {
      send(to, m) {
        log.push({ from: id, to, m });
        const targets = to === '*' ? ids.filter((x) => x !== id) : [to];
        for (const t of targets) queue.push(async () => { await meshes.get(t)?.handle(id, JSON.parse(encodeSignal(m))); });
        void pump();
      }
    };
    meshes.set(id, new CallMesh(id, signaller, { batchMs: 5, createPeer: () => { const pc = new FakePC(); pcs.set(id, [...(pcs.get(id) ?? []), pc]); return pc as unknown as RTCPeerConnection; } }));
  }
  const settle = async () => { for (let i = 0; i < 20; i++) await new Promise((r) => setTimeout(r, 5)); };
  return { meshes, pcs, log, settle };
}
const media = () => new FakeStream([new FakeTrack('audio'), new FakeTrack('video')]) as unknown as MediaStream;

describe('call signals', () => {
  it('round-trips every message and refuses what is not a call message', () => {
    const all: SignalMessage[] = [{ k: 'hello', name: 'Ada', muted: true, cameraOff: false }, { k: 'desc', description: { type: 'offer', sdp: 'v=0' } }, { k: 'cand', candidates: [{ candidate: 'c' }] }, { k: 'state', muted: false, cameraOff: true }, { k: 'bye' }];
    all.push({ k: 'desc', description: { type: 'offer', sdp: 'v=0' }, movieStream: 'movie-123' });
    for (const m of all) expect(decodeSignal(encodeSignal(m))).toEqual(m);
    for (const bad of ['', 'nope', '{}', '{"k":"x"}', '[1]', 'null', '{"k":"desc","description":{"type":"weird"}}']) expect(decodeSignal(bad)).toBeNull();
  });
  it('of two members exactly one is polite', () => { expect(isPolite('b', 'a')).toBe(true); expect(isPolite('a', 'b')).toBe(false); });
  it('sends candidates in groups, not one by one', async () => {
    const out: unknown[][] = []; const batcher = new CandidateBatcher((c) => out.push(c), 10, 100);
    for (let i = 0; i < 7; i++) batcher.add({ candidate: String(i) });
    expect(out).toHaveLength(0); await new Promise((r) => setTimeout(r, 30));
    expect(out).toHaveLength(1); expect(out[0]).toHaveLength(7);
  });
  it('rates a connection from its round trip and loss', () => {
    expect(qualityOf(40, 0)).toBe('good'); expect(qualityOf(200, 0)).toBe('fair'); expect(qualityOf(40, 0.05)).toBe('fair');
    expect(qualityOf(500, 0)).toBe('poor'); expect(qualityOf(40, 0.2)).toBe('poor'); expect(qualityOf(null, null)).toBe('unknown');
  });
});

describe('a call between members', () => {
  it('shows each member the others once they have joined, with their names', async () => {
    const { meshes, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); await settle();
    meshes.get('b')!.join(media(), 'Bea'); await settle();
    for (const [me, other, name] of [['a', 'b', 'Bea'], ['b', 'a', 'Ada']] as const) {
      const view = meshes.get(me)!.peers.get(other)!;
      expect(view.stream, `${me} sees ${other}`).not.toBeNull(); expect(view.name).toBe(name); expect(view.connection).toBe('connected');
    }
  });

  it('settles when two members join at the very same moment (both offer)', async () => {
    const { meshes, pcs, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    expect(meshes.get('a')!.peers.get('b')!.stream).not.toBeNull(); expect(meshes.get('b')!.peers.get('a')!.stream).not.toBeNull();
    expect(pcs.get('a')).toHaveLength(1); expect(pcs.get('b')).toHaveLength(1);
  });

  it('joins four members into a full mesh', async () => {
    const ids = ['a', 'b', 'c', 'd']; const { meshes, settle } = room(ids);
    for (const id of ids) { meshes.get(id)!.join(media(), id.toUpperCase()); await settle(); }
    for (const id of ids) expect([...meshes.get(id)!.peers.keys()].sort(), id).toEqual(ids.filter((x) => x !== id));
    for (const id of ids) for (const view of meshes.get(id)!.peers.values()) expect(view.stream, `${id} sees ${view.id}`).not.toBeNull();
  });

  it('shows mute and camera off to the others', async () => {
    const { meshes, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('a')!.setMuted(true); meshes.get('a')!.setCameraOff(true); await settle();
    const seen = meshes.get('b')!.peers.get('a')!;
    expect(seen.muted).toBe(true); expect(seen.cameraOff).toBe(true);
    meshes.get('a')!.setMuted(false); await settle();
    expect(meshes.get('b')!.peers.get('a')!.muted).toBe(false);
  });

  it('really turns the microphone off, not only a label', () => {
    const { meshes } = room(['a']); const stream = media();
    meshes.get('a')!.join(stream, 'Ada'); meshes.get('a')!.setMuted(true);
    expect(stream.getAudioTracks()[0].enabled).toBe(false); expect(stream.getVideoTracks()[0].enabled).toBe(true);
  });

  it('forgets a member who says bye and closes the link', async () => {
    const { meshes, pcs, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('b')!.leave(); await settle();
    expect(meshes.get('a')!.peers.has('b')).toBe(false); expect(pcs.get('a')![0].closed).toBe(true); expect(meshes.get('b')!.inCall).toBe(false);
  });

  it('stops the camera and microphone when the member leaves', () => {
    const { meshes } = room(['a']); const stream = media();
    meshes.get('a')!.join(stream, 'Ada'); meshes.get('a')!.leave();
    expect(stream.getTracks().every((t) => (t as unknown as FakeTrack).stopped)).toBe(true);
  });

  it('ignores signals while not in the call, and ones from itself', async () => {
    const { meshes, pcs, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); await settle();
    expect(pcs.get('b') ?? []).toHaveLength(0);
    meshes.get('a')!.receive('a', encodeSignal({ k: 'hello', name: 'me', muted: false, cameraOff: false }));
    expect(meshes.get('a')!.peers.size).toBe(0);
  });

  it('keeps candidates that come before the description until it arrives', async () => {
    const { meshes, pcs } = room(['a', 'b']);
    meshes.get('b')!.join(media(), 'Bea');
    await meshes.get('b')!.handle('a', { k: 'cand', candidates: [{ candidate: 'early' }] });
    expect(pcs.get('b')![0].candidates).toHaveLength(0);
    await meshes.get('b')!.handle('a', { k: 'desc', description: { type: 'offer', sdp: '[]' } });
    expect(pcs.get('b')![0].candidates).toEqual([{ candidate: 'early' }]);
  });

  it('does not flood the room: a few messages per member, not one per candidate', async () => {
    const { meshes, log, settle } = room(['a', 'b', 'c']);
    for (const id of ['a', 'b', 'c']) meshes.get(id)!.join(media(), id);
    await settle();
    expect(log.length).toBeLessThan(40);
  });
});

describe('calls that outgrow the mesh', () => {
  it('counts who is in the call, links or not', async () => {
    const ids = ['a', 'b', 'c', 'd', 'e']; const { meshes, settle } = room(ids);
    for (const id of ids) { meshes.get(id)!.join(media(), id.toUpperCase()); await settle(); }
    for (const id of ids) expect(meshes.get(id)!.size, id).toBe(5);
    meshes.get('e')!.leave(); await settle();
    for (const id of ['a', 'b', 'c', 'd']) expect(meshes.get(id)!.size, id).toBe(4);
  });

  it('closes every link when the media moves to a server, and still follows who joins and leaves', async () => {
    const ids = ['a', 'b', 'c']; const { meshes, pcs, settle } = room(ids);
    for (const id of ids) { meshes.get(id)!.join(media(), id.toUpperCase()); await settle(); }
    expect(meshes.get('a')!.peers.size).toBe(2);
    meshes.get('a')!.setLinks(false);
    expect(meshes.get('a')!.peers.size).toBe(0); expect(pcs.get('a')!.every((pc) => pc.closed)).toBe(true);
    expect(meshes.get('a')!.size).toBe(3);
    meshes.get('c')!.leave(); await settle();
    expect(meshes.get('a')!.size).toBe(2); expect(meshes.get('a')!.peers.size).toBe(0);
    // a signal for a link that was closed is not answered with a new link
    await meshes.get('a')!.handle('b', { k: 'desc', description: { type: 'offer', sdp: '[]' } });
    expect(meshes.get('a')!.peers.size).toBe(0);
  });

  it('brings the links back when the call shrinks again', async () => {
    const ids = ['a', 'b', 'c']; const { meshes, settle } = room(ids);
    for (const id of ids) { meshes.get(id)!.join(media(), id.toUpperCase()); await settle(); }
    for (const id of ids) meshes.get(id)!.setLinks(false);
    for (const id of ids) meshes.get(id)!.setLinks(true);
    await settle();
    for (const id of ids) for (const view of meshes.get(id)!.peers.values()) expect(view.stream, `${id} sees ${view.id}`).not.toBeNull();
  });

  it('connects again when the members bring their links back at different moments', async () => {
    const ids = ['a', 'b', 'c']; const { meshes, settle } = room(ids);
    for (const id of ids) { meshes.get(id)!.join(media(), id.toUpperCase()); await settle(); }
    for (const id of ids) meshes.get(id)!.setLinks(false);
    // the first brings its links back, and its offers reach members who have not yet: those are dropped
    meshes.get('a')!.setLinks(true); await settle();
    meshes.get('b')!.setLinks(true); await settle();
    meshes.get('c')!.setLinks(true); await settle();
    for (const id of ids) for (const view of meshes.get(id)!.peers.values()) expect(view.stream, `${id} sees ${view.id}`).not.toBeNull();
  });

  it('tells everyone about a shared movie, and a member who comes later too', async () => {
    const { meshes, settle } = room(['a', 'b', 'c']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('a')!.announceMovie('Big Film'); await settle();
    expect(meshes.get('b')!.movie).toEqual({ from: 'a', title: 'Big Film' });
    meshes.get('c')!.join(media(), 'Cy'); await settle();
    expect(meshes.get('c')!.movie).toEqual({ from: 'a', title: 'Big Film' });
    meshes.get('a')!.announceMovie(null); await settle();
    expect(meshes.get('b')!.movie).toBeNull(); expect(meshes.get('c')!.movie).toBeNull();
  });

  it('passes the subtitle line to everyone, also to those who join later, and only from the one sharing the movie', async () => {
    const { meshes, settle } = room(['a', 'b', 'c']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('a')!.announceMovie('Film'); meshes.get('a')!.announceCue('Hello there'); await settle();
    expect(meshes.get('b')!.cue).toBe('Hello there');
    meshes.get('c')!.join(media(), 'Cy'); await settle();
    expect(meshes.get('c')!.cue).toBe('Hello there');
    // a member who is not sharing cannot change them
    meshes.get('b')!.announceCue('FAKE'); await settle();
    expect(meshes.get('c')!.cue).toBe('Hello there');
    meshes.get('a')!.announceMovie(null); await settle();
    expect(meshes.get('b')!.cue).toBeNull(); expect(meshes.get('c')!.cue).toBeNull();
  });

  it('forgets the movie when the host leaves', async () => {
    const { meshes, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('a')!.announceMovie('Film'); await settle();
    meshes.get('a')!.leave(); await settle();
    expect(meshes.get('b')!.movie).toBeNull();
  });

  it('starts a connection over when the network drops it, and the call carries on', async () => {
    const { meshes, pcs, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    const pc = pcs.get('a')![0]; const before = pc.offersMade;

    pc.iceConnectionState = 'failed'; pc.oniceconnectionstatechange?.(); await settle();

    expect(pc.restarts).toBe(1);
    expect(pc.offersMade).toBe(before + 1);
    expect(pcs.get('a')).toHaveLength(1); // the same connection, not a new one
    expect(meshes.get('a')!.size).toBe(2);
  });

  it('carries mute and camera state of members that have no link', async () => {
    const { meshes, settle } = room(['a', 'b']);
    meshes.get('a')!.join(media(), 'Ada'); meshes.get('b')!.join(media(), 'Bea'); await settle();
    meshes.get('a')!.setLinks(false); meshes.get('b')!.setMuted(true); await settle();
    expect(meshes.get('a')!.present.get('b')!.muted).toBe(true);
  });
});

import type { Room as LkRoom, RemoteParticipant, RemoteTrack, RemoteTrackPublication } from 'livekit-client';
import { base32Encode } from './bytes';
import type { GuestRoom, Member } from './room';
import { CALL_SIGNAL_TYPE, Reassembler, packSignal } from './signal';

export interface Tile { id: string; name: string; muted: boolean; cameraOff: boolean; local: boolean }

export interface CallEvents {
  tiles(tiles: Tile[]): void;
  /** the video the host shares (null: none) and what it is called */
  movie(shared: { title: string } | null): void;
  cue(text: string | null): void;
  status(text: string): void;
  /** where a tile's video goes: called when its element is made */
  attach(id: string): HTMLElement;
}

interface Known { name: string; muted: boolean; cameraOff: boolean }

/**
 * The guest's side of the room's call: through the room's LiveKit server, since a browser cannot be in the mesh of direct
 * connections the apps make. The guest tells the room it is there (a hello that says "server only"), so the apps move the
 * call to the server, and watches whatever is published: faces as tiles, and the shared video (with its sound) on the stage.
 */
export class GuestCall {
  private lk: LkRoom | null = null;
  private sdk: typeof import('livekit-client') | null = null;
  private reassembler = new Reassembler();
  private known = new Map<string, Known>();
  private signalId = 0;
  private joined = false;
  private over = false;
  private muted = false;
  private cameraOff = false;
  private movieOn = false;
  private movieEl: HTMLVideoElement;
  private audioHost = document.createElement('div');

  constructor(private readonly room: GuestRoom, private readonly name: string, private readonly events: CallEvents, readonly stage: HTMLElement) {
    this.movieEl = document.createElement('video');
    this.movieEl.setAttribute('data-testid', 'movie-view');
    this.movieEl.autoplay = true; this.movieEl.playsInline = true;
    this.audioHost.style.display = 'none';
    document.body.append(this.audioHost);
  }

  get available() { return this.lk !== null; }
  get inCall() { return this.joined; }

  /** The relay's answer: where the call server is and a token for this guest. Null when the relay has none. */
  private async token(): Promise<{ url: string; token: string } | null> {
    const base = this.room.relayUrl.replace(/\/+$/, '').replace(/^ws/, 'http');
    if (document.documentElement.dataset.livekit === 'off' && new URL(base).origin === location.origin) return null;
    const answer = await fetch(`${base}/livekit/${this.at}/${this.room.myNodeIdText}`, { cache: 'no-store' }).catch(() => null);
    if (!answer || !answer.ok) return null;
    const body = (await answer.json()) as { url?: string; token?: string };
    return body.url && body.token ? { url: body.url, token: body.token } : null;
  }

  /** Connect to the call server (to watch and listen) and tell the room. */
  async start(): Promise<boolean> {
    const lk = await this.connect();
    if (!lk) return false;
    this.hello(false);
    this.refresh();
    void this.follow(); // the name may have changed while this was connecting
    return true;
  }

  /** The name of the call this page is in, or on its way to. */
  private at = '';

  private async connect(): Promise<LkRoom | null> {
    this.at = this.room.callName;
    const info = await this.token();
    if (this.over) return null;
    if (!info) { this.events.status('This relay has no call server, so calls and shared videos are not available in the browser.'); return null; }
    const sdk = await import('livekit-client');
    if (this.over) return null;
    this.sdk = sdk;
    const { Room, RoomEvent } = sdk;
    const lk = new Room({ adaptiveStream: true, dynacast: true });
    this.lk = lk;
    const here = () => this.lk === lk;
    lk.on(RoomEvent.TrackSubscribed, (track, pub, p) => { if (here()) this.subscribed(track, pub, p); });
    lk.on(RoomEvent.TrackUnsubscribed, (track, pub, p) => { if (here()) this.unsubscribed(track, pub, p); });
    for (const e of [RoomEvent.ParticipantConnected, RoomEvent.ParticipantDisconnected, RoomEvent.TrackMuted, RoomEvent.TrackUnmuted, RoomEvent.TrackPublished, RoomEvent.TrackUnpublished, RoomEvent.LocalTrackPublished, RoomEvent.LocalTrackUnpublished]) lk.on(e, () => this.refresh());
    await lk.connect(info.url, info.token, { autoSubscribe: true });
    if (this.over) { void lk.disconnect(); return null; }
    for (const p of lk.remoteParticipants.values()) for (const pub of p.trackPublications.values()) if (pub.track) this.subscribed(pub.track as RemoteTrack, pub as RemoteTrackPublication, p);
    return lk;
  }

  private following = false;

  /** Someone was removed, or the room was locked: the call goes on under a name they do not know, with the same camera and microphone. */
  async follow(): Promise<void> {
    if (this.following || !this.lk) return;
    this.following = true;
    try {
      for (let failures = 0; !this.over && this.lk && this.at !== this.room.callName;) {
        const old: LkRoom = this.lk;
        for (const p of old.remoteParticipants.values()) for (const pub of p.trackPublications.values()) if (pub.track) this.unsubscribed(pub.track as RemoteTrack, pub as RemoteTrackPublication, p);
        const mine = [...old.localParticipant.trackPublications.values()].flatMap((pub) => (pub.track ? [{ track: pub.track, source: pub.source }] : []));
        for (const { track } of mine) await old.localParticipant.unpublishTrack(track, false).catch(() => {});
        await old.disconnect(false); // out of the old call first: nobody stays where someone who was removed can listen
        const stopMine = () => mine.forEach(({ track }) => track.stop());
        try {
          const lk = await this.connect();
          if (!lk) { if (!this.over) throw new Error('the relay gave no way in'); stopMine(); return; }
          for (const { track, source } of mine) { if (!this.joined) { track.stop(); continue; } await lk.localParticipant.publishTrack(track, { source }); }
          if (this.over) { stopMine(); return; }
          failures = 0;
          this.attachLocal();
          this.hello(false);
          this.refresh();
        } catch (e) {
          stopMine();
          if (this.over) return;
          this.joined = false; // the devices are given back; the person can join again
          this.at = '';
          if (++failures >= 5) { this.events.status(`The call server could not be reached (${(e as Error).message}). Open the invitation again to join the call.`); return; }
          await new Promise((r) => setTimeout(r, 1000 * failures));
        }
      }
    } finally { this.following = false; }
  }

  private hello(reply: boolean) {
    this.send('*', { k: 'hello', name: this.name, muted: this.muted, cameraOff: this.cameraOff || !this.joined, server: true, ...(reply ? { reply: true } : {}) });
  }

  private send(to: string, message: Record<string, unknown>) {
    for (const piece of packSignal(to, JSON.stringify(message), ++this.signalId)) this.room.sendToAll(CALL_SIGNAL_TYPE, piece);
  }

  /** A message of the room: the call's signals say who is in the call, what is shared and the subtitle line. */
  onRoomMessage(from: Member | null, type: number, body: Uint8Array) {
    if (type !== CALL_SIGNAL_TYPE || !from) return;
    const id = base32Encode(from.nodeId);
    const whole = this.reassembler.accept(id, body);
    if (!whole || !(whole.to === '*' || whole.to === this.room.myNodeIdText)) return;
    let m: Record<string, unknown>;
    try { m = JSON.parse(whole.data) as Record<string, unknown>; } catch { return; }
    switch (m.k) {
      case 'hello':
        this.known.set(id, { name: String(m.name ?? '').slice(0, 40), muted: m.muted === true, cameraOff: m.cameraOff === true });
        if (m.reply !== true && this.lk) this.hello(true);
        break;
      case 'state': { const k = this.known.get(id); if (k) { k.muted = m.muted === true; k.cameraOff = m.cameraOff === true; } break; }
      case 'bye': this.known.delete(id); break;
      case 'movie':
        if (m.on === true) { this.movieFrom = id; this.movieTitle = String(m.title ?? 'Shared video').slice(0, 120); this.events.movie({ title: this.movieTitle }); } else if (id === this.movieFrom) { this.movieFrom = null; this.movieTitle = null; this.events.cue(null); if (!this.movieOn) this.events.movie(null); }
        break;
      case 'cue': if (id === this.movieFrom) this.events.cue(typeof m.text === 'string' ? m.text.slice(0, 500) : null); break; // only the one sharing sets the subtitles
      default: break;
    }
    this.refresh();
  }

  private movieTitle: string | null = null;
  private movieFrom: string | null = null;

  private subscribed(track: RemoteTrack, pub: RemoteTrackPublication, p: RemoteParticipant) {
    const { Track } = this.sdk!;
    if (pub.source === Track.Source.ScreenShare) {
      this.movieOn = true;
      this.stage.append(this.movieEl);
      track.attach(this.movieEl);
      this.events.movie({ title: this.movieTitle ?? 'Shared video' });
      return;
    }
    if (pub.source === Track.Source.ScreenShareAudio) { const a = track.attach(); this.audioHost.append(a); return; }
    if (track.kind === Track.Kind.Audio) { const a = track.attach(); a.setAttribute('data-who', p.identity); this.audioHost.append(a); return; }
    if (track.kind === Track.Kind.Video) track.attach(this.events.attach(p.identity) as HTMLVideoElement);
    this.refresh();
  }

  private unsubscribed(track: RemoteTrack, pub: RemoteTrackPublication, p: RemoteParticipant) {
    const { Track } = this.sdk!;
    if (pub.source === Track.Source.ScreenShare) {
      track.detach(this.movieEl); this.movieEl.remove(); this.movieOn = false;
      this.events.movie(this.movieTitle ? { title: this.movieTitle } : null);
      return;
    }
    track.detach().forEach((el) => el.remove());
    void p;
    this.refresh();
  }

  private refresh() {
    const lk = this.lk;
    if (!lk) return;
    const tiles: Tile[] = [];
    if (this.joined) tiles.push({ id: this.room.myNodeIdText, name: this.name, muted: this.muted, cameraOff: this.cameraOff, local: true });
    for (const p of lk.remoteParticipants.values()) {
      const camera = [...p.videoTrackPublications.values()].find((t) => t.source === this.sdk!.Track.Source.Camera);
      const mic = [...p.audioTrackPublications.values()].find((t) => t.source === this.sdk!.Track.Source.Microphone);
      if (!camera && !mic) continue; // someone who only watches
      const known = this.known.get(p.identity);
      tiles.push({ id: p.identity, name: known?.name ?? p.identity.slice(0, 6), muted: !mic || mic.isMuted, cameraOff: !camera || camera.isMuted, local: false });
    }
    this.events.tiles(tiles);
  }

  /** Put the camera and microphone in the call. A guest without a camera still gets in with the microphone. */
  async join() {
    const lk = this.lk;
    if (!lk) return;
    this.joined = true;
    this.muted = false; this.cameraOff = false;
    const left = () => !this.joined || this.over;
    await lk.localParticipant.setMicrophoneEnabled(true).catch(() => { this.muted = true; this.events.status('The microphone could not be used.'); });
    if (left()) { this.release(lk); return; }
    await lk.localParticipant.setCameraEnabled(true).catch(() => { this.cameraOff = true; this.events.status('The camera could not be used.'); });
    if (left()) { this.release(lk); return; }
    this.attachLocal();
    this.hello(false);
    this.refresh();
  }

  /** A device can be ready only after the guest left or was removed (the browser was still asking): it must not stay on. */
  private release(lk: LkRoom) {
    for (const pub of lk.localParticipant.trackPublications.values()) pub.track?.stop();
  }

  private attachLocal() {
    const { Track } = this.sdk!;
    const pub = this.lk?.localParticipant.getTrackPublication(Track.Source.Camera);
    if (pub?.track) pub.track.attach(this.events.attach(this.room.myNodeIdText) as HTMLVideoElement);
  }

  async setMuted(on: boolean) { const lk = this.lk; this.muted = on; await lk?.localParticipant.setMicrophoneEnabled(!on); if (lk && this.over) { this.release(lk); return; } this.send('*', { k: 'state', muted: this.muted, cameraOff: this.cameraOff }); this.refresh(); }
  async setCameraOff(on: boolean) { const lk = this.lk; this.cameraOff = on; await lk?.localParticipant.setCameraEnabled(!on); if (lk && this.over) { this.release(lk); return; } if (!on) this.attachLocal(); this.send('*', { k: 'state', muted: this.muted, cameraOff: this.cameraOff }); this.refresh(); }

  async leaveCall() {
    if (!this.joined) return;
    this.joined = false;
    await this.lk?.localParticipant.setCameraEnabled(false).catch(() => {});
    await this.lk?.localParticipant.setMicrophoneEnabled(false).catch(() => {});
    this.hello(false);
    this.refresh();
  }

  /** The guest is out of the room, by choice or not: nothing is recorded or played any more. */
  stop() {
    if (this.over) return;
    this.over = true;
    if (this.joined) { try { this.send('*', { k: 'bye' }); } catch { /* the room is closed already */ } }
    this.joined = false;
    const lk = this.lk;
    this.lk = null;
    if (lk) { this.release(lk); void lk.disconnect(); }
    this.movieEl.remove();
    this.audioHost.remove();
  }
}

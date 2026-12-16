import type { Room, RemoteParticipant, RemoteTrackPublication, Participant } from 'livekit-client';
import type { PeerView } from './mesh';

/** One call through a LiveKit server, for calls with more people than a mesh can carry. */
export class SfuCall {
  readonly peers = new Map<string, PeerView>();
  private room: Room | null = null;
  private sdk: typeof import('livekit-client') | null = null;
  private visible: Set<string> | null = null;
  private audio = document.createElement('div');
  /** The video elements showing each member: a track that arrives later is attached to them */
  private elements = new Map<string, Set<HTMLVideoElement>>();
  private published: { audio: unknown; video: unknown } = { audio: null, video: null };

  constructor(private readonly onChange: () => void, private readonly nameOf: (id: string) => string) {
    this.audio.style.display = 'none';
    document.body.appendChild(this.audio);
  }

  get connected() { return this.room?.state === 'connected'; }
  get serverRoom() { return this.room; }

  /** Join with the camera and microphone tracks of a stream (the same ones the mesh used), sending several layers of the video. */
  async connect(url: string, token: string, local: MediaStream | null) {
    this.sdk = await import('livekit-client');
    const { Room: LkRoom, RoomEvent, VideoPresets, Track } = this.sdk;
    const room = new LkRoom({
      adaptiveStream: true,
      dynacast: true,
      stopLocalTrackOnUnpublish: false,
      publishDefaults: { simulcast: true, videoSimulcastLayers: [VideoPresets.h180, VideoPresets.h360], stopMicTrackOnMute: false }
    });
    this.room = room;
    room.on(RoomEvent.ParticipantConnected, (p) => { this.add(p); this.onChange(); });
    room.on(RoomEvent.ParticipantDisconnected, (p) => { this.peers.delete(p.identity); this.onChange(); });
    room.on(RoomEvent.TrackPublished, (pub, p) => { this.subscribeRule(pub, p.identity); });
    room.on(RoomEvent.TrackSubscribed, (track, _pub, p) => {
      if (track.kind === Track.Kind.Audio) { const el = track.attach(); el.dataset.who = p.identity; this.audio.appendChild(el); }
      if (track.kind === Track.Kind.Video) for (const el of this.elements.get(p.identity) ?? []) track.attach(el);
      this.update(p); this.onChange();
    });
    room.on(RoomEvent.TrackUnsubscribed, (track, _pub, p) => {
      if (track.kind === Track.Kind.Video) for (const el of this.elements.get(p.identity) ?? []) track.detach(el);
      else track.detach().forEach((el) => el.remove());
      this.update(p); this.onChange();
    });
    room.on(RoomEvent.TrackMuted, (_pub, p) => { this.update(p); this.onChange(); });
    room.on(RoomEvent.TrackUnmuted, (_pub, p) => { this.update(p); this.onChange(); });
    room.on(RoomEvent.ConnectionQualityChanged, (_q, p) => { this.update(p); this.onChange(); });
    room.on(RoomEvent.ActiveSpeakersChanged, (speakers) => {
      const ids = new Set(speakers.map((s) => s.identity));
      for (const [id, view] of this.peers) view.speaking = ids.has(id);
      this.onChange();
    });
    // we choose which videos to fetch (those on the page shown); audio is always fetched
    await room.connect(url, token, { autoSubscribe: false });
    for (const p of room.remoteParticipants.values()) this.add(p);
    if (local) {
      for (const track of local.getTracks()) {
        const kind = track.kind as 'audio' | 'video';
        const pub = await room.localParticipant.publishTrack(track, kind === 'video'
          ? { source: Track.Source.Camera, simulcast: true, name: 'camera' }
          : { source: Track.Source.Microphone, name: 'microphone' });
        this.published[kind] = pub;
      }
    }
    this.onChange();
  }

  private add(p: RemoteParticipant) {
    const id = p.identity;
    const view: PeerView = {
      id, name: this.nameOf(id), stream: null, muted: false, cameraOff: true, connection: 'connected', quality: 'unknown',
      speaking: false, rttMs: null, detail: 'through the server', route: '',
      attach: (el) => {
        const set = this.elements.get(id) ?? new Set();
        set.add(el); this.elements.set(id, set);
        this.videoOf(p)?.videoTrack?.attach(el);
        return () => { set.delete(el); this.videoOf(p)?.videoTrack?.detach(el); };
      }
    };
    this.peers.set(id, view);
    for (const pub of p.trackPublications.values()) this.subscribeRule(pub, id);
    this.update(p);
  }

  private videoOf(p: Participant): RemoteTrackPublication | undefined {
    return [...p.trackPublications.values()].find((t) => t.kind === 'video') as RemoteTrackPublication | undefined;
  }

  private subscribeRule(pub: RemoteTrackPublication, id: string) {
    const want = pub.kind === 'audio' || this.visible === null || this.visible.has(id);
    if (pub.isSubscribed !== want) pub.setSubscribed(want);
  }

  /** Fetch video only for the members who are on the page shown (null: everyone). */
  setVisible(ids: Set<string> | null) {
    this.visible = ids;
    const room = this.room;
    if (!room) return;
    for (const p of room.remoteParticipants.values()) for (const pub of p.trackPublications.values()) this.subscribeRule(pub as RemoteTrackPublication, p.identity);
  }

  private update(p: Participant) {
    const view = this.peers.get(p.identity);
    if (!view) return;
    const audio = [...p.trackPublications.values()].find((t) => t.kind === 'audio');
    const video = this.videoOf(p as RemoteParticipant);
    view.name = this.nameOf(p.identity);
    view.muted = !audio || audio.isMuted;
    view.cameraOff = !video || video.isMuted;
    view.quality = ({ excellent: 'good', good: 'good', poor: 'poor', lost: 'poor' } as Record<string, PeerView['quality']>)[String(p.connectionQuality)] ?? 'unknown';
    view.stream = video?.videoTrack ? new MediaStream([video.videoTrack.mediaStreamTrack]) : null;
  }

  /** Names can arrive after the media does. */
  refreshNames() { for (const [id, view] of this.peers) view.name = this.nameOf(id); }

  async setMuted(muted: boolean) { await this.toggle('audio', muted); }

  async setCameraOff(off: boolean) { await this.toggle('video', off); }

  private async toggle(kind: 'audio' | 'video', off: boolean) {
    const pub = this.published[kind] as { mute(): Promise<unknown>; unmute(): Promise<unknown> } | null;
    if (pub) await (off ? pub.mute() : pub.unmute()).catch(() => {});
  }

  disconnect() {
    // false: do not stop the camera and microphone, the direct connections (or the next join) go on using them
    void this.room?.disconnect(false);
    this.room = null;
    this.peers.clear();
    this.audio.remove();
  }
}

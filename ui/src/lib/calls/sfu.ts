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
  /** Whether this member takes the shared movie from the server (false: plays its own copy instead) */
  private watching = true;
  private movieEls = new Set<HTMLVideoElement>();
  private movieVideo: RemoteTrackPublication | null = null;
  private movieSender: string | null = null;
  private movieLocal: unknown[] = [];
  private movieSent = new Set<string>();
  private movieLayers: import('livekit-client').VideoPreset[] = [];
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
    room.on(RoomEvent.TrackSubscribed, (track, pub, p) => {
      if (pub.source === Track.Source.ScreenShare) {
        this.movieVideo = pub as RemoteTrackPublication; this.movieSender = p.identity;
        for (const el of this.movieEls) track.attach(el);
        this.onChange();
        return;
      }
      if (track.kind === Track.Kind.Audio) { const el = track.attach(); el.dataset.who = p.identity; this.audio.appendChild(el); }
      if (track.kind === Track.Kind.Video) for (const el of this.elements.get(p.identity) ?? []) track.attach(el);
      this.update(p); this.onChange();
    });
    room.on(RoomEvent.TrackUnsubscribed, (track, pub, p) => {
      if (pub.source === Track.Source.ScreenShare) {
        for (const el of this.movieEls) track.detach(el);
        if (this.movieVideo === pub) { this.movieVideo = null; this.movieSender = null; }
        this.onChange();
        return;
      }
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
    for (const track of local?.getTracks() ?? []) await this.publishLocal(track);
    this.onChange();
  }

  private async publishLocal(track: MediaStreamTrack) {
    if (!this.room || !this.sdk) return;
    const { Track } = this.sdk;
    const kind = track.kind as 'audio' | 'video';
    this.published[kind] = await this.room.localParticipant.publishTrack(track, kind === 'video'
      ? { source: Track.Source.Camera, simulcast: true, name: 'camera' }
      : { source: Track.Source.Microphone, name: 'microphone' });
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
    return [...p.trackPublications.values()].find((t) => t.kind === 'video' && t.source === 'camera') as RemoteTrackPublication | undefined;
  }

  private subscribeRule(pub: RemoteTrackPublication, id: string) {
    const isMovie = pub.source === 'screen_share' || pub.source === 'screen_share_audio';
    const want = isMovie ? this.watching : pub.kind === 'audio' || this.visible === null || this.visible.has(id);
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
    const audio = [...p.trackPublications.values()].find((t) => t.kind === 'audio' && t.source === 'microphone');
    const video = this.videoOf(p as RemoteParticipant);
    view.name = this.nameOf(p.identity);
    view.muted = !audio || audio.isMuted;
    view.cameraOff = !video || video.isMuted;
    view.quality = ({ excellent: 'good', good: 'good', poor: 'poor', lost: 'poor' } as Record<string, PeerView['quality']>)[String(p.connectionQuality)] ?? 'unknown';
    view.stream = video?.videoTrack ? new MediaStream([video.videoTrack.mediaStreamTrack]) : null;
  }

  /** Show the shared movie in a video element; the SDK picks the layer to fetch by the size of the element. */
  attachMovie(el: HTMLVideoElement): () => void {
    this.movieEls.add(el);
    this.movieVideo?.videoTrack?.attach(el);
    return () => { this.movieEls.delete(el); this.movieVideo?.videoTrack?.detach(el); };
  }

  get movieFrom() { return this.movieSender; }

  /** Take the shared movie from the server (true) or leave it and play a local copy (false). */
  setWatching(on: boolean) {
    this.watching = on;
    const room = this.room;
    if (!room) return;
    for (const p of room.remoteParticipants.values()) for (const pub of p.trackPublications.values()) this.subscribeRule(pub as RemoteTrackPublication, p.identity);
  }

  /** The size to fetch: 'auto' follows the size of the picture on screen, the others ask for a layer. */
  setMovieQuality(quality: 'auto' | 'high' | 'medium' | 'low', el?: HTMLVideoElement) {
    const pub = this.movieVideo;
    if (!pub || !this.sdk) return;
    const { VideoQuality } = this.sdk;
    if (quality === 'auto') {
      const ratio = window.devicePixelRatio || 1;
      pub.setVideoDimensions({ width: Math.max(2, Math.round((el?.clientWidth ?? 640) * ratio)), height: Math.max(2, Math.round((el?.clientHeight ?? 360) * ratio)) });
    } else pub.setVideoQuality({ high: VideoQuality.HIGH, medium: VideoQuality.MEDIUM, low: VideoQuality.LOW }[quality]);
  }

  /** What the viewer is getting: the size of the layer, from the browser's statistics. */
  async movieStats(): Promise<{ width: number; height: number; fps: number } | null> {
    const track = this.movieVideo?.videoTrack as { getReceiverStats?: () => Promise<{ frameWidth?: number; frameHeight?: number; framesPerSecond?: number } | undefined> } | undefined;
    if (!track) return null;
    const stats = await track.getReceiverStats?.();
    return stats ? { width: stats.frameWidth ?? 0, height: stats.frameHeight ?? 0, fps: stats.framesPerSecond ?? 0 } : null;
  }

  /** The host sends the movie, which the page is playing, as a screen-share-like track in three sizes. */
  async publishMovie(stream: MediaStream) {
    const room = this.room;
    if (!room || !this.sdk) throw new Error('not connected to the call server');
    const { Track, VideoPresets } = this.sdk;
    await this.unpublishMovie();
    // three sizes: the picture as it is, and two smaller ones that suit its height
    const height = stream.getVideoTracks()[0]?.getSettings().height ?? 720;
    this.movieLayers = height >= 1000 ? [VideoPresets.h360, VideoPresets.h720] : [VideoPresets.h360];
    for (const track of stream.getTracks()) await this.addMovieTrack(track);
  }

  /** Send one more track of the movie (the sound can turn up after the picture); one already sent is left alone. */
  async addMovieTrack(track: MediaStreamTrack) {
    const room = this.room;
    if (!room || !this.sdk) throw new Error('not connected to the call server');
    if (this.movieSent.has(track.id)) return;
    const { Track } = this.sdk;
    this.movieSent.add(track.id);
    const pub = await room.localParticipant.publishTrack(track, track.kind === 'video'
      ? { source: Track.Source.ScreenShare, name: 'movie', simulcast: true, videoSimulcastLayers: this.movieLayers, videoCodec: 'vp8' }
      : { source: Track.Source.ScreenShareAudio, name: 'movie-audio' });
    this.movieLocal.push(pub);
  }

  async unpublishMovie() {
    const room = this.room;
    for (const pub of this.movieLocal as { track?: import('livekit-client').LocalTrack }[]) {
      if (room && pub.track) await room.localParticipant.unpublishTrack(pub.track, false).catch(() => {});
    }
    this.movieLocal = [];
    this.movieSent.clear();
  }

  /** Names can arrive after the media does. */
  refreshNames() { for (const [id, view] of this.peers) view.name = this.nameOf(id); }

  /** Send another camera or microphone; the first one of its kind is published. */
  async replaceTrack(kind: 'audio' | 'video', track: MediaStreamTrack) {
    const sent = (this.published[kind] as { track?: import('livekit-client').LocalTrack } | null)?.track;
    if (sent) await sent.replaceTrack(track, true);
    else await this.publishLocal(track);
  }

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

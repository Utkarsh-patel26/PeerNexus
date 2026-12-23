import { callsUnsupported } from './support';
import { app } from '../store.svelte';
import { CallMesh, type PeerView, type Signaller } from './mesh';
import { encodeSignal } from './signals';
import { watchSpeaking } from './levels';
import { SfuCall } from './sfu';

/** More members than this and the call moves to the server; at or below SHRINK it comes back to direct connections. */
const MESH_MAX = 4;
const SHRINK_TO = 3;
const PAGE_SIZE = 6;
/** How many tiles a page holds; the test setting makes paging show up with few people */
const pageSize = () => Number(localStorage.getItem('peernexus.callPageSize')) || PAGE_SIZE;

type Layout = 'grid' | 'speaker' | 'beside';
interface Devices { audio: MediaDeviceInfo[]; video: MediaDeviceInfo[] }

/** The call of the room on this screen: the media, the mesh and what the panel shows. */
/** Why a camera or microphone did not open, for a person. */
export function deviceProblem(e: unknown): string {
  switch ((e as DOMException)?.name) {
    case 'NotAllowedError': case 'SecurityError': return 'it is not allowed; allow it for PeerNexus in the browser and in the privacy settings of the system';
    case 'NotFoundError': case 'OverconstrainedError': return 'none was found';
    case 'NotReadableError': case 'AbortError': return 'another program is using it';
    default: return (e as Error)?.message || 'it did not start';
  }
}

class Calls {
  inCall = $state(false);
  muted = $state(false);
  cameraOff = $state(false);
  layout = $state<Layout>('grid');
  error = $state<string | null>(null);
  peers = $state<PeerView[]>([]);
  local = $state<MediaStream | null>(null);
  localSpeaking = $state(false);
  speaking = $state<Record<string, boolean>>({});
  devices = $state<Devices>({ audio: [], video: [] });
  audioId = $state('');
  videoId = $state('');
  pinned = $state<string | null>(null);
  /** 'mesh': direct connections; 'sfu': through the room's LiveKit server */
  mode = $state<'mesh' | 'sfu'>('mesh');
  page = $state(0);
  count = $state(1);
  /** Said once when the call outgrows the mesh and the relay has no server to move to */
  sfuMissing = $state(false);
  /** The host asked for the microphone to be turned off (shown until the person turns it on again) */
  mutedByHost = $state(false);
  /** The movie the host shares with the room, if any (known whether or not we are in the call) */
  movie = $state<{ from: string; title: string } | null>(null);
  watching = $state(true);
  /** The subtitle line on screen in the shared movie, when the host chose subtitles */
  cue = $state<string | null>(null);
  /** The browser cannot make calls (no camera API), or it is the Linux webview, which has no WebRTC worth using */
  unsupported = $state<string | null>(null);

  private mesh: CallMesh | null = null;
  // state, so that what reads `server` (the movie's quality and picture) is drawn again when the call moves
  private sfu = $state.raw<SfuCall | null>(null);
  private switching = false;
  /** The room gave its call another name (someone was removed, or the room was locked): the call goes there */
  private moved = false;
  private sfuRetry: ReturnType<typeof setTimeout> | null = null;
  private sfuRetryAttempt = 0;
  private callGeneration = 0;
  private roomId = '';
  private stops = new Map<string, () => void>();
  private stopLocal: (() => void) | null = null;
  private off: (() => void) | null = null;
  private measuring: ReturnType<typeof setInterval> | null = null;
  private chain: Promise<unknown> = Promise.resolve();
  private ice: RTCIceServer[] = [];

  /** Why calls cannot work here, or null. */
  check(): string | null {
    return callsUnsupported(navigator.userAgent, typeof RTCPeerConnection !== 'undefined' && !!navigator.mediaDevices?.getUserMedia);
  }

  private signaller(): Signaller {
    return {
      send: (to, message) => {
        const roomId = this.roomId;
        // one at a time and in order: a description must not overtake the hello before it
        this.chain = this.chain.then(() => app.client.post(`/api/rooms/${roomId}/signal`, { to, data: encodeSignal(message) })).catch((e) => console.warn(`call: signal ${message.k} to ${to.slice(0, 6)} not sent: ${(e as Error).message}`));
      }
    };
  }

  private refresh() {
    const mesh = this.mesh;
    if (!mesh) return;
    this.count = mesh.size;
    this.movie = mesh.movie ? { ...mesh.movie } : null;
    this.cue = mesh.cue;
    this.peers = [...(this.mode === 'sfu' && this.sfu ? this.sfu.peers : mesh.peers).values()].map((p) => ({ ...p }));
    if (this.mode === 'sfu') this.applyPage();
    void this.rethink();
    this.inCall = mesh.inCall;
    this.muted = mesh.muted;
    this.cameraOff = mesh.cameraOff;
    for (const p of this.peers) {
      if (this.mode === 'mesh' && p.stream && !this.stops.has(p.id)) this.stops.set(p.id, watchSpeaking(p.stream, (s) => { this.speaking = { ...this.speaking, [p.id]: s }; }));
    }
    for (const [id, stop] of [...this.stops]) if (!mesh.peers.has(id) || this.mode === 'sfu') { stop(); this.stops.delete(id); const { [id]: _gone, ...rest } = this.speaking; this.speaking = rest; }
  }

  async listDevices() {
    try {
      const all = await navigator.mediaDevices.enumerateDevices();
      this.devices = { audio: all.filter((d) => d.kind === 'audioinput'), video: all.filter((d) => d.kind === 'videoinput') };
    } catch { /* the list stays as it was */ }
  }

  private wanted(kind: 'audio' | 'video'): MediaTrackConstraints {
    const id = kind === 'audio' ? this.audioId : this.videoId;
    return { ...(id ? { deviceId: { exact: id } } : {}), ...(kind === 'audio' ? { echoCancellation: true, noiseSuppression: true } : { width: { ideal: 640 }, height: { ideal: 360 } }) };
  }

  /** The camera and the microphone, or the one of them that there is: without a camera a person can still talk. */
  private async media(): Promise<MediaStream | null> {
    const ask = (kinds: ('audio' | 'video')[]) => navigator.mediaDevices.getUserMedia(Object.fromEntries(kinds.map((k) => [k, this.wanted(k)])));
    let why = '';
    try { return await ask(['audio', 'video']); } catch (e) { why = deviceProblem(e); }
    try { const only = await ask(['audio']); this.error = `The camera could not be used: ${why}. The others can hear you.`; return only; } catch (e) { why = deviceProblem(e); }
    try { const only = await ask(['video']); this.error = `The microphone could not be used: ${why}. The others can see you but not hear you.`; return only; } catch (e) { why = deviceProblem(e); }
    this.error = `The camera and microphone could not be used: ${why}. You can still watch and listen.`;
    return null;
  }

  async join(roomId: string, myNodeId: string, name: string, iceServers: RTCIceServer[] = []) {
    const generation = ++this.callGeneration;
    this.switching = false;
    this.unsupported = this.check();
    if (this.unsupported) return;
    this.error = null;
    if (this.sfuRetry) clearTimeout(this.sfuRetry);
    this.sfuRetry = null;
    this.sfuRetryAttempt = 0;
    this.roomId = roomId;
    const local = await this.media();
    if (generation !== this.callGeneration) { local?.getTracks().forEach((track) => track.stop()); return; }
    this.local = local;
    await this.listDevices();
    if (generation !== this.callGeneration) {
      local?.getTracks().forEach((track) => track.stop());
      if (this.local === local) this.local = null;
      return;
    }
    this.ice = iceServers;
    this.mesh = new CallMesh(myNodeId, this.signaller(), { iceServers, iceTransportPolicy: localStorage.getItem('peernexus.callRelayOnly') === '1' ? 'relay' : 'all', onChange: () => this.refresh() });
    this.off?.();
    this.off = app.client.onEvent((e) => {
      if (e.type !== 'room' || e.room !== this.roomId) return;
      if (e.event === 'signal' && typeof e.from === 'string' && typeof e.data === 'string') this.mesh?.receive(e.from, e.data);
      if (e.event === 'call-moved') { this.moved = true; void this.rethink(); }
      if (e.event === 'left' && typeof e.nodeId === 'string') this.mesh?.forget(e.nodeId);
      // the host asked this member to mute: it is a request, so the microphone can be turned on again
      if (e.event === 'moderation' && e.action === 'mute' && !this.muted) { this.toggleMute(); this.mutedByHost = true; }
    });
    this.mesh.join(local, name);
    // what is not there is off, for the others as well
    if (local && !local.getAudioTracks().length) this.mesh.setMuted(true);
    if (local && !local.getVideoTracks().length) this.mesh.setCameraOff(true);
    if (local) this.stopLocal = watchSpeaking(local, (s) => { this.localSpeaking = s; });
    this.measuring = setInterval(() => void this.mesh?.measure(), 3000);
    this.refresh();
  }

  leave() {
    this.callGeneration++;
    this.switching = false;
    if (this.sfuRetry) clearTimeout(this.sfuRetry);
    this.sfuRetry = null;
    this.sfuRetryAttempt = 0;
    this.sfu?.disconnect(); this.sfu = null; this.mode = 'mesh'; this.page = 0; this.sfuMissing = false;
    this.mesh?.leave();
    this.off?.(); this.off = null;
    this.stopLocal?.(); this.stopLocal = null;
    for (const stop of this.stops.values()) stop();
    this.stops.clear();
    if (this.measuring) clearInterval(this.measuring);
    this.measuring = null;
    this.local = null; this.peers = []; this.inCall = false; this.speaking = {}; this.localSpeaking = false;
    this.mesh = null;
  }

  toggleMute() {
    this.mutedByHost = false;
    if (this.muted && !this.local?.getAudioTracks().length) { void this.open('audio'); return; }
    const next = !this.muted; this.mesh?.setMuted(next); void this.sfu?.setMuted(next);
  }
  toggleCamera() {
    if (this.cameraOff && !this.local?.getVideoTracks().length) { void this.open('video'); return; }
    const next = !this.cameraOff; this.mesh?.setCameraOff(next); void this.sfu?.setCameraOff(next);
  }

  /** Turn on a device that was not there when the call was joined: it may be plugged in or allowed by now. */
  private async open(kind: 'audio' | 'video') {
    if (!await this.use(kind)) return;
    if (kind === 'audio') { this.mesh?.setMuted(false); void this.sfu?.setMuted(false); }
    else { this.mesh?.setCameraOff(false); void this.sfu?.setCameraOff(false); }
  }

  async pick(kind: 'audio' | 'video', deviceId: string) {
    const before = kind === 'audio' ? this.audioId : this.videoId;
    if (kind === 'audio') this.audioId = deviceId; else this.videoId = deviceId;
    if (await this.use(kind)) return;
    if (kind === 'audio') this.audioId = before; else this.videoId = before; // the one that worked goes on
  }

  /** Open the chosen device and send it to everybody, over whatever carries the call now. */
  private async use(kind: 'audio' | 'video'): Promise<boolean> {
    const generation = this.callGeneration;
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ [kind]: this.wanted(kind) });
      const track = stream.getTracks()[0];
      if (generation !== this.callGeneration || !this.mesh) { track.stop(); return false; } // the call was left meanwhile
      this.local = await this.mesh.replaceTrack(kind, track);
      await this.sfu?.replaceTrack(kind, track);
      this.error = null;
      if (kind === 'audio') { this.stopLocal?.(); this.stopLocal = watchSpeaking(this.local, (s) => { this.localSpeaking = s; }); }
      return true;
    } catch (e) {
      if (generation === this.callGeneration) this.error = `That ${kind === 'audio' ? 'microphone' : 'camera'} could not be used: ${deviceProblem(e)}.`;
      return false;
    }
  }

  /** Move to the server when the call has outgrown the mesh, and back when it has shrunk. Connect first, then let go (no gap). */
  private async rethink() {
    if (this.switching || this.sfuRetry || !this.mesh || !this.inCall) return;
    const generation = this.callGeneration;
    const size = this.mesh.size;
    // Prefer a media server for movies when available. Browser-only guests require one.
    const wantServer = size > MESH_MAX || !!this.mesh.movie || this.mesh.hasServerOnly;
    const before = this.mode === 'sfu' && this.moved ? this.sfu : null;
    if (before || (this.mode === 'mesh' && wantServer && !this.sfuMissing)) {
      const mesh = this.mesh;
      if (!mesh) return;
      this.switching = true;
      this.moved = false;
      let connecting: SfuCall | null = null;
      try {
        const info = (await app.client.get<{ sfu: { url?: string; token?: string } }>(`/api/rooms/${this.roomId}/sfu`)).sfu;
        if (generation !== this.callGeneration || this.mesh !== mesh || !this.inCall) return;
        if (!info?.url || !info.token) { if (before) throw new Error('the relay gave no way in'); this.sfuMissing = true; return; }
        connecting = new SfuCall(() => this.refresh(), (id) => mesh.present.get(id)?.name ?? id.slice(0, 6));
        connecting.setWatching(this.watching);
        await connecting.connect(info.url, info.token, this.local);
        if (generation !== this.callGeneration || this.mesh !== mesh || !this.inCall) return;
        if (this.muted) await connecting.setMuted(true);
        if (this.cameraOff) await connecting.setCameraOff(true);
        if (generation !== this.callGeneration || this.mesh !== mesh || !this.inCall) return;
        const established = connecting;
        this.sfu = established;
        before?.disconnect();
        connecting = null;
        this.sfuRetryAttempt = 0;
        this.mode = 'sfu';
        this.applyPage();
        mesh.setLinks(false);
        for (const watcher of [...this.serverWatchers]) watcher(established);
      } catch (e) {
        connecting?.disconnect();
        connecting = null;
        if (generation === this.callGeneration) {
          this.error = `Could not move the call to the server (${(e as Error).message}); staying with direct connections.`;
          this.sfu?.disconnect(); this.sfu = null;
          if (before) { this.mode = 'mesh'; mesh.setLinks(true); } // nobody stays where someone who was removed can listen
          const wait = Math.min(30000, 1000 * 2 ** Math.min(this.sfuRetryAttempt++, 5));
          this.sfuRetry = setTimeout(() => { this.sfuRetry = null; void this.rethink(); }, wait);
        }
      } finally {
        connecting?.disconnect();
        if (generation === this.callGeneration) { this.switching = false; this.refresh(); }
      }
    } else if (this.mode === 'sfu' && size <= SHRINK_TO && !this.mesh.movie && !this.mesh.hasServerOnly) {
      const mesh = this.mesh;
      if (!mesh) return;
      this.switching = true;
      try {
        mesh.setLinks(true);
        await new Promise((r) => setTimeout(r, 1500)); // let the direct connections come up before the server is let go
        if (generation !== this.callGeneration || this.mesh !== mesh || !this.inCall) return;
        // in that time the host may have shared another movie, or someone who needs the server may have come: stay on it
        // (letting it go now would take the new movie's publication with it)
        if (mesh.movie || mesh.hasServerOnly || mesh.size > SHRINK_TO) { mesh.setLinks(false); return; }
        this.sfu?.disconnect(); this.sfu = null;
        this.mode = 'mesh';
        this.page = 0;
      } finally {
        if (generation === this.callGeneration) { this.switching = false; this.refresh(); }
      }
    }
  }

  /** What the call looks like from here, for diagnosis */
  report() {
    const room = this.sfu?.serverRoom;
    return {
      mode: this.mode, count: this.count, page: this.page,
      peers: this.peers.map((p) => ({ id: p.id.slice(0, 4), name: p.name, attach: !!p.attach, cameraOff: p.cameraOff })),
      server: room ? [...room.remoteParticipants.values()].map((p) => ({ id: p.identity.slice(0, 4), tracks: [...p.trackPublications.values()].map((t) => `${t.kind}:${t.isSubscribed ? 'sub' : 'unsub'}:${t.isMuted ? 'muted' : 'on'}:${(t as { videoTrack?: unknown }).videoTrack ? 'track' : 'none'}`) })) : []
    };
  }

  /** The host says what it shares (or nothing); everyone's page then moves to the server and back. */
  announceMovie(title: string | null) { this.mesh?.announceMovie(title); }

  /** The host says which subtitle line is on screen. */
  announceCue(text: string | null) { this.mesh?.announceCue(text); }

  /** Wait for a configured media server or a confirmed direct-only call. */
  async whenServer(ms = 40000): Promise<SfuCall | null> {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      if (this.mode === 'sfu' && this.sfu?.connected) return this.sfu;
      if (this.sfuMissing) return null;
      await new Promise((r) => setTimeout(r, 200));
    }
    return null;
  }

  private serverWatchers = new Set<(sfu: SfuCall) => void>();
  /** Told each time the call connects to the server anew (what was sent through the one before is gone). */
  onServer(watcher: (sfu: SfuCall) => void): () => void {
    this.serverWatchers.add(watcher);
    return () => { this.serverWatchers.delete(watcher); };
  }

  get directPublisher(): CallMesh | null {
    return this.mode === 'mesh' && this.sfuMissing && this.inCall ? this.mesh : null;
  }

  get server(): SfuCall | null { return this.sfu; }

  setWatching(on: boolean) { this.watching = on; this.sfu?.setWatching(on); }

  get pages(): number { return Math.max(1, Math.ceil(this.peers.length / pageSize())); }
  /** The members on the page shown (everyone, when the call is small) */
  get shown(): PeerView[] {
    if (this.peers.length <= pageSize()) return this.peers;
    // the ones speaking come first, so that whoever talks is always on the first page
    const sorted = [...this.peers].sort((a, b) => Number(b.speaking || !!this.speaking[b.id]) - Number(a.speaking || !!this.speaking[a.id]));
    return sorted.slice(this.page * pageSize(), (this.page + 1) * pageSize());
  }
  setPage(page: number) { this.page = Math.min(Math.max(0, page), this.pages - 1); this.applyPage(); }
  /** Fetch video only for the page shown. */
  applyPage() { this.sfu?.setVisible(this.peers.length <= pageSize() ? null : new Set(this.shown.map((p) => p.id))); }

  /** Who is shown large in the speaker layout: the one pinned, else the one speaking, else the first. */
  get featured(): string | null {
    if (this.pinned && this.peers.some((p) => p.id === this.pinned)) return this.pinned;
    const talking = this.peers.find((p) => p.speaking || this.speaking[p.id]);
    return talking?.id ?? this.peers[0]?.id ?? null;
  }
}

export const calls = new Calls();
// for looking at a call from the browser's console (and from the tests): window.__calls.report()
if (typeof window !== 'undefined') (window as unknown as { __calls: Calls }).__calls = calls;

import { app } from '../store.svelte';
import { CallMesh, type PeerView, type Signaller } from './mesh';
import { encodeSignal } from './signals';
import { watchSpeaking } from './levels';

export type Layout = 'grid' | 'speaker' | 'beside';
export interface Devices { audio: MediaDeviceInfo[]; video: MediaDeviceInfo[] }

/** The call of the room on this screen: the media, the mesh and what the panel shows. */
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
  /** The browser cannot make calls (no camera API), or it is the Linux webview, which has no WebRTC worth using */
  unsupported = $state<string | null>(null);

  private mesh: CallMesh | null = null;
  private roomId = '';
  private stops = new Map<string, () => void>();
  private stopLocal: (() => void) | null = null;
  private off: (() => void) | null = null;
  private measuring: ReturnType<typeof setInterval> | null = null;
  private chain: Promise<unknown> = Promise.resolve();

  /** Why calls cannot work here, or null. */
  check(): string | null {
    if (typeof RTCPeerConnection === 'undefined' || !navigator.mediaDevices?.getUserMedia) {
      return 'This browser cannot make calls. Open the room in a recent Chrome, Edge, Firefox or Safari.';
    }
    if (/Linux/.test(navigator.userAgent) && /WebKit/.test(navigator.userAgent) && !/Chrome|Chromium|Firefox/.test(navigator.userAgent)) {
      return 'Calls do not work well in this window on Linux. Open the room in your web browser instead.';
    }
    return null;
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
    this.peers = [...mesh.peers.values()].map((p) => ({ ...p }));
    this.inCall = mesh.inCall;
    this.muted = mesh.muted;
    this.cameraOff = mesh.cameraOff;
    for (const p of this.peers) {
      if (p.stream && !this.stops.has(p.id)) this.stops.set(p.id, watchSpeaking(p.stream, (s) => { this.speaking = { ...this.speaking, [p.id]: s }; }));
    }
    for (const [id, stop] of [...this.stops]) if (!mesh.peers.has(id)) { stop(); this.stops.delete(id); const { [id]: _gone, ...rest } = this.speaking; this.speaking = rest; }
  }

  async listDevices() {
    try {
      const all = await navigator.mediaDevices.enumerateDevices();
      this.devices = { audio: all.filter((d) => d.kind === 'audioinput'), video: all.filter((d) => d.kind === 'videoinput') };
    } catch { /* the list stays as it was */ }
  }

  private async media(): Promise<MediaStream | null> {
    try {
      return await navigator.mediaDevices.getUserMedia({
        audio: this.audioId ? { deviceId: { exact: this.audioId }, echoCancellation: true, noiseSuppression: true } : { echoCancellation: true, noiseSuppression: true },
        video: this.videoId ? { deviceId: { exact: this.videoId }, width: { ideal: 640 }, height: { ideal: 360 } } : { width: { ideal: 640 }, height: { ideal: 360 } }
      });
    } catch (e) {
      this.error = `The camera and microphone could not be used (${(e as Error).name}). You can still watch and listen.`;
      return null;
    }
  }

  async join(roomId: string, myNodeId: string, name: string, iceServers: RTCIceServer[] = []) {
    this.unsupported = this.check();
    if (this.unsupported) return;
    this.error = null;
    this.roomId = roomId;
    const local = await this.media();
    this.local = local;
    await this.listDevices();
    this.mesh = new CallMesh(myNodeId, this.signaller(), { iceServers, iceTransportPolicy: localStorage.getItem('peernexus.callRelayOnly') === '1' ? 'relay' : 'all', onChange: () => this.refresh() });
    this.off?.();
    this.off = app.client.onEvent((e) => {
      if (e.type !== 'room' || e.room !== this.roomId) return;
      if (e.event === 'signal' && typeof e.from === 'string' && typeof e.data === 'string') this.mesh?.receive(e.from, e.data);
      if (e.event === 'left' && typeof e.nodeId === 'string') this.mesh?.forget(e.nodeId);
    });
    this.mesh.join(local, name);
    if (local) this.stopLocal = watchSpeaking(local, (s) => { this.localSpeaking = s; });
    this.measuring = setInterval(() => void this.mesh?.measure(), 3000);
    this.refresh();
  }

  leave() {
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

  toggleMute() { this.mesh?.setMuted(!this.muted); }
  toggleCamera() { this.mesh?.setCameraOff(!this.cameraOff); }

  async pick(kind: 'audio' | 'video', deviceId: string) {
    if (kind === 'audio') this.audioId = deviceId; else this.videoId = deviceId;
    try {
      const stream = await navigator.mediaDevices.getUserMedia(kind === 'audio' ? { audio: { deviceId: { exact: deviceId } } } : { video: { deviceId: { exact: deviceId } } });
      await this.mesh?.replaceTrack(kind, stream.getTracks()[0]);
    } catch (e) { this.error = `That device could not be used (${(e as Error).name}).`; }
  }

  /** Who is shown large in the speaker layout: the one pinned, else the one speaking, else the first. */
  get featured(): string | null {
    if (this.pinned && this.peers.some((p) => p.id === this.pinned)) return this.pinned;
    const talking = this.peers.find((p) => this.speaking[p.id]);
    return talking?.id ?? this.peers[0]?.id ?? null;
  }
}

export const calls = new Calls();

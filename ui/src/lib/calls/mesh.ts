import { CandidateBatcher, decodeSignal, encodeSignal, isPolite, qualityOf, type Quality, type SignalMessage } from './signals';

/** Where signals go: the engine sends them to one member (or `*` for all) through the room, encrypted. */
export interface Signaller { send(to: string, message: SignalMessage): void }

export interface PeerView {
  id: string; name: string; stream: MediaStream | null;
  muted: boolean; cameraOff: boolean; connection: RTCPeerConnectionState | 'new';
  quality: Quality; speaking: boolean; rttMs: number | null;
  movieStream?: MediaStream;
  /** For the tooltip: where the negotiation stands */
  detail: string;
  /** 'relay' when the media goes through a TURN server, 'direct' when it goes straight, '' until known */
  route: 'relay' | 'direct' | '';
  /** With a SFU: show the video through the SDK, which picks the layer to fetch by the size it is shown at */
  attach?: (el: HTMLVideoElement) => () => void;
}

export interface MeshOptions {
  iceServers?: RTCIceServer[];
  /** 'relay': use only paths through the TURN server (hides this computer's address from the others) */
  iceTransportPolicy?: RTCIceTransportPolicy;
  /** For tests: make something that behaves like an RTCPeerConnection. */
  createPeer?: (config: RTCConfiguration) => RTCPeerConnection;
  onChange?: () => void;
  batchMs?: number;
}

interface Link {
  pc: RTCPeerConnection; polite: boolean; makingOffer: boolean; ignoreOffer: boolean;
  batcher: CandidateBatcher; early: RTCIceCandidateInit[]; view: PeerView;
  /** The tracks added for the peer, so that they can be swapped when a device changes. */
  senders: RTCRtpSender[];
  movieSenders: RTCRtpSender[];
  remoteMovieId?: string;
  /** Whether our tracks are on this connection yet */
  attached: boolean;
}

/**
 * A call between several members, each joined to each (a mesh): the right size for up to about four people.
 * Negotiation follows the "perfect negotiation" pattern, so that two members offering at once do not get stuck.
 */
export class CallMesh {
  readonly peers = new Map<string, PeerView>();
  /** Everyone who has said hello and not left, whether or not there is a media link to them (with a SFU there is none) */
  readonly present = new Map<string, { name: string; muted: boolean; cameraOff: boolean; server?: boolean }>();
  private linksOn = true;
  /** What the host shares, if anything (known to everyone through the room channel) */
  movie: { from: string; title: string } | null = null;
  private myMovie: string | null = null;
  private sharedStream: MediaStream | null = null;

  /** Movie tracks have independent senders so mute and camera controls only affect the call. */
  async publishMovie(stream: MediaStream) {
    if (this.sharedStream !== stream) await this.unpublishMovie();
    this.sharedStream = stream;
    for (const link of this.links.values()) this.attachMovie(link);
  }

  async addMovieTrack(track: MediaStreamTrack) {
    if (!this.sharedStream?.getTracks().includes(track)) return;
    for (const link of this.links.values()) this.attachMovie(link);
  }

  private attachMovie(link: Link) {
    if (!this.sharedStream || !link.attached) return;
    for (const track of this.sharedStream.getTracks()) {
      if (!link.movieSenders.some(sender => sender.track === track)) {
        link.movieSenders.push(link.pc.addTrack(track, this.sharedStream));
      }
    }
  }

  async unpublishMovie() {
    this.sharedStream = null;
    for (const link of this.links.values()) {
      for (const sender of link.movieSenders.splice(0)) link.pc.removeTrack(sender);
    }
  }
  /** The subtitle line on screen in the shared movie, from whoever shares it */
  cue: string | null = null;
  private myCue: string | null = null;
  private readonly links = new Map<string, Link>();
  private local: MediaStream | null = null;
  private joined = false;
  private name = '';
  muted = false;
  cameraOff = false;

  constructor(readonly me: string, private readonly signaller: Signaller, private readonly options: MeshOptions = {}) {}

  get inCall() { return this.joined; }
  /** How many are in the call, this member included */
  get size() { return this.present.size + (this.joined ? 1 : 0); }
  /** Whether someone is in the call who can only be reached through the server (a guest in a browser): the call then goes there */
  get hasServerOnly() { for (const p of this.present.values()) if (p.server) return true; return false; }

  /** With a SFU the media goes through the server: close every link and make no new ones, but keep track of who is in the call. */
  setLinks(on: boolean) {
    this.linksOn = on;
    if (!on) for (const id of [...this.links.keys()]) this.drop(id);
    else {
      for (const [id, who] of this.present) { if (who.server) continue; const link = this.link(id); link.view.name = who.name; }
      // an offer that came while our links were off was dropped: say again who we are, so that the offering side offers again
      if (this.joined) this.signaller.send('*', { k: 'hello', name: this.name, muted: this.muted, cameraOff: this.cameraOff, reply: true });
    }
    this.changed();
  }
  get linksEnabled() { return this.linksOn; }
  private changed() { this.options.onChange?.(); }

  /** The host says that a movie is (or is no longer) shared. */
  announceMovie(title: string | null) {
    this.myMovie = title;
    if (title === null) { this.myCue = null; this.cue = null; }
    this.movie = title === null ? null : { from: this.me, title };
    if (this.joined) this.signaller.send('*', { k: 'movie', on: title !== null, ...(title !== null ? { title } : {}) });
    this.changed();
  }

  /** The host says which subtitle line is on screen now (null: none). */
  announceCue(text: string | null) {
    if (text === this.myCue) return;
    this.myCue = text;
    this.cue = text;
    if (this.joined) this.signaller.send('*', { k: 'cue', text });
    this.changed();
  }

  /** Join the call with the given media (null: listen only) and tell everyone. */
  join(local: MediaStream | null, name: string) {
    this.local = local;
    this.name = name;
    this.joined = true;
    this.apply();
    this.signaller.send('*', { k: 'hello', name, muted: this.muted, cameraOff: this.cameraOff });
    this.changed();
  }

  leave() {
    if (!this.joined) return;
    this.signaller.send('*', { k: 'bye' });
    for (const id of [...this.links.keys()]) this.drop(id);
    this.sharedStream = null;
    this.movie = null;
    this.present.clear();
    this.local?.getTracks().forEach((t) => t.stop());
    this.local = null;
    this.joined = false;
    this.changed();
  }

  /** What arrived from the room for this call; `text` is the signal as the engine delivered it. */
  receive(from: string, text: string) {
    const message = decodeSignal(text);
    if (message && from !== this.me) void this.handle(from, message);
  }

  async handle(from: string, message: SignalMessage) {
    if (message.k === 'bye') {
      this.drop(from); this.present.delete(from);
      if (this.movie?.from === from) this.movie = null;
      this.changed(); return;
    }
    if (message.k === 'movie') { this.movie = message.on ? { from, title: message.title ?? 'Movie' } : null; if (!message.on) this.cue = null; this.changed(); return; }
    // only the one sharing the movie may set its subtitles
    if (message.k === 'cue') { if (this.movie?.from === from) { this.cue = message.text; this.changed(); } return; }
    if (!this.joined) return; // not in the call: signals are not for us
    if (message.k === 'hello') {
      this.present.set(from, { name: message.name, muted: message.muted, cameraOff: message.cameraOff, ...(message.server ? { server: true } : {}) });
      // someone who comes in while a movie is shared must hear of it
      if (this.myMovie !== null && !message.reply) {
        this.signaller.send(from, { k: 'movie', on: true, title: this.myMovie });
        if (this.myCue !== null) this.signaller.send(from, { k: 'cue', text: this.myCue });
      }
      if (this.linksOn && !message.server) {
        const link = this.link(from);
        link.view.name = message.name; link.view.muted = message.muted; link.view.cameraOff = message.cameraOff;
        // the link exists but nothing has come of it (our offer, or theirs, was lost while one side had links off): offer again
        if (!link.polite && !link.pc.remoteDescription && link.attached && !link.makingOffer) void this.offer(link);
      }
      // someone who joined after us does not know us yet: tell them who we are (once)
      if (!message.reply) this.signaller.send(from, { k: 'hello', name: this.name, muted: this.muted, cameraOff: this.cameraOff, reply: true });
      this.changed();
      return;
    }
    if (message.k === 'state') {
      const known = this.present.get(from);
      if (known) { known.muted = message.muted; known.cameraOff = message.cameraOff; }
      const view = this.peers.get(from);
      if (view) { view.muted = message.muted; view.cameraOff = message.cameraOff; }
      this.changed();
      return;
    }
    if (!this.linksOn) return; // the media goes through the server: descriptions and candidates are not for us
    const link = this.link(from);
    if (message.k === 'desc') await this.onDescription(link, message.description, message.movieStream);
    else await this.onCandidates(link, message.candidates);
  }

  private async onDescription(link: Link, description: RTCSessionDescriptionInit, movieStream?: string) {
    const { pc } = link;
    if (description.type === 'answer' && pc.signalingState === 'stable') return; // an answer to an offer that is no longer open
    const collision = description.type === 'offer' && (link.makingOffer || pc.signalingState !== 'stable');
    link.ignoreOffer = !link.polite && collision;
    if (link.ignoreOffer) return;
    try {
      link.remoteMovieId = movieStream;
      if (link.view.movieStream?.id !== movieStream) link.view.movieStream = undefined;
      await pc.setRemoteDescription(description);
      if (description.type === 'offer' && !link.attached) this.attachTracks(link);
      for (const c of link.early.splice(0)) await pc.addIceCandidate(c).catch(() => {});
      if (description.type === 'offer') {
        await pc.setLocalDescription();
        this.signaller.send(link.view.id, { k: 'desc', description: { type: pc.localDescription!.type, sdp: pc.localDescription!.sdp },
          ...(this.sharedStream ? { movieStream: this.sharedStream.id } : {}) });
      }
    } catch (e) { console.warn(`call: could not apply ${description.type} from ${link.view.id.slice(0, 6)}: ${(e as Error).message}`); }
  }

  private async onCandidates(link: Link, candidates: RTCIceCandidateInit[]) {
    for (const c of candidates) {
      if (!link.pc.remoteDescription) { link.early.push(c); continue; }
      try { await link.pc.addIceCandidate(c); } catch { if (!link.ignoreOffer) { /* a candidate for a description we replaced */ } }
    }
  }

  /** The link to a member, made the first time it is needed. */
  private link(id: string): Link {
    const known = this.links.get(id);
    if (known) return known;
    const config: RTCConfiguration = { iceServers: this.options.iceServers ?? [], iceTransportPolicy: this.options.iceTransportPolicy ?? 'all' };
    const pc = this.options.createPeer ? this.options.createPeer(config) : new RTCPeerConnection(config);
    const view: PeerView = { id, name: id.slice(0, 6), stream: null, muted: false, cameraOff: false, connection: 'new', quality: 'unknown', speaking: false, rttMs: null, detail: '', route: '' };
    const link: Link = {
      pc, polite: isPolite(this.me, id), makingOffer: false, ignoreOffer: false, early: [], view, senders: [], movieSenders: [], attached: false,
      batcher: new CandidateBatcher((candidates) => this.signaller.send(id, { k: 'cand', candidates }), this.options.batchMs ?? 80)
    };
    this.links.set(id, link);
    this.peers.set(id, view);
    pc.onicecandidate = ({ candidate }) => { if (candidate) link.batcher.add({ candidate: candidate.candidate, sdpMid: candidate.sdpMid, sdpMLineIndex: candidate.sdpMLineIndex, usernameFragment: candidate.usernameFragment }); else link.batcher.now(); };
    pc.onicecandidateerror = (e) => { const x = e as RTCPeerConnectionIceErrorEvent; if (x.errorCode >= 300) console.warn(`call: the server ${x.url} said ${x.errorCode} ${x.errorText}`); };
    pc.onnegotiationneeded = () => { void this.offer(link); };
    pc.ontrack = ({ streams, track }) => {
      if (link.remoteMovieId && streams[0]?.id === link.remoteMovieId) link.view.movieStream = streams[0];
      else view.stream = streams[0] ?? view.stream ?? new MediaStream([track]);
      this.changed();
    };
    const detail = () => { view.detail = `signaling ${pc.signalingState}, ice ${pc.iceConnectionState}, gathering ${pc.iceGatheringState}`; this.changed(); };
    pc.onconnectionstatechange = () => { view.connection = pc.connectionState; detail(); };
    pc.onsignalingstatechange = detail;
    pc.onicegatheringstatechange = detail;
    pc.oniceconnectionstatechange = () => { if (pc.iceConnectionState === 'failed') pc.restartIce?.(); detail(); };
    // The first offer always comes from the impolite side, so that two members who meet never offer at once (which
    // browsers resolve by rolling back, and which left some connections without candidates). The polite side adds its
    // own tracks when that offer arrives, onto the connections the offer made.
    if (!link.polite) this.attachTracks(link);
    return link;
  }

  private async offer(link: Link) {
    const { pc } = link; const id = link.view.id;
    try {
      link.makingOffer = true;
      await pc.setLocalDescription();
      this.signaller.send(id, { k: 'desc', description: { type: pc.localDescription!.type, sdp: pc.localDescription!.sdp },
          ...(this.sharedStream ? { movieStream: this.sharedStream.id } : {}) });
    } catch (e) { console.warn(`call: could not offer to ${id.slice(0, 6)}: ${(e as Error).message}`); } finally { link.makingOffer = false; }
  }

  private attachTracks(link: Link) {
    link.attached = true;
    this.attachMovie(link);
    if (!this.local) {
      // listen only: still ask for what the other sends
      if (!link.pc.getTransceivers?.().length) { link.pc.addTransceiver?.('audio', { direction: 'recvonly' }); link.pc.addTransceiver?.('video', { direction: 'recvonly' }); }
      return;
    }
    for (const track of this.local.getTracks()) link.senders.push(link.pc.addTrack(track, this.local));
  }

  /** Make links to everyone already known (used after joining with a hello from them). */
  private apply() {
    for (const link of this.links.values()) if (!link.polite) this.attachTracks(link);
  }

  setMuted(muted: boolean) {
    this.muted = muted;
    this.local?.getAudioTracks().forEach((t) => (t.enabled = !muted));
    this.announce();
  }

  setCameraOff(off: boolean) {
    this.cameraOff = off;
    this.local?.getVideoTracks().forEach((t) => (t.enabled = !off));
    this.announce();
  }

  private announce() {
    if (this.joined) this.signaller.send('*', { k: 'state', muted: this.muted, cameraOff: this.cameraOff });
    this.changed();
  }

  /** Use another microphone or camera without ending the call. */
  async replaceTrack(kind: 'audio' | 'video', track: MediaStreamTrack): Promise<MediaStream> {
    const local = this.local ??= new MediaStream();
    const old = local.getTracks().filter((t) => t.kind === kind);
    for (const t of old) { local.removeTrack(t); t.stop(); }
    local.addTrack(track);
    track.enabled = kind === 'audio' ? !this.muted : !this.cameraOff;
    for (const link of this.links.values()) {
      const sender = link.senders.find((s) => s.track?.kind === kind); // never the sender of a movie
      if (sender) await sender.replaceTrack(track);
      else link.senders.push(link.pc.addTrack(track, local));
    }
    this.changed();
    return local;
  }

  /** Read the connection quality of everyone from the browser's own statistics. */
  async measure() {
    for (const link of this.links.values()) {
      try {
        const report = await link.pc.getStats();
        let rtt: number | null = null; let lost = 0; let received = 0; let route: PeerView['route'] = '';
        report.forEach((s: Record<string, unknown>) => {
          if (s.type === 'candidate-pair' && (s.nominated || s.state === 'succeeded') && typeof s.currentRoundTripTime === 'number') {
            rtt = (s.currentRoundTripTime as number) * 1000;
            const local = report.get(String(s.localCandidateId)) as Record<string, unknown> | undefined;
            const remote = report.get(String(s.remoteCandidateId)) as Record<string, unknown> | undefined;
            route = local?.candidateType === 'relay' || remote?.candidateType === 'relay' ? 'relay' : 'direct';
          }
          if (s.type === 'inbound-rtp') { lost += Number(s.packetsLost ?? 0); received += Number(s.packetsReceived ?? 0); }
        });
        link.view.rttMs = rtt;
        link.view.route = route;
        link.view.quality = qualityOf(rtt, received + lost > 0 ? Math.max(0, lost) / (received + lost) : null);
      } catch { /* the link ended while it was measured */ }
    }
    this.changed();
  }

  private drop(id: string) {
    const link = this.links.get(id);
    if (!link) return;
    link.batcher.stop();
    link.pc.onicecandidate = link.pc.onnegotiationneeded = link.pc.ontrack = link.pc.onconnectionstatechange = link.pc.onsignalingstatechange = link.pc.onicegatheringstatechange = link.pc.oniceconnectionstatechange = null;
    link.pc.close();
    this.links.delete(id);
    this.peers.delete(id);
  }

  /** A member left the room altogether. */
  forget(id: string) { this.drop(id); this.present.delete(id); if (this.movie?.from === id) this.movie = null; this.changed(); }

  encode = encodeSignal;
}

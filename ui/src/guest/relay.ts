import { concat, u32, u64, utf8 } from './bytes';
import type { GuestIdentity } from './identity';

const HELLO = 1, CHALLENGE = 2, AUTH = 3, WELCOME = 4, ERROR = 5, CONNECT = 6, SESSION = 10, DATA = 11, CLOSE = 12, PING = 13, PONG = 14, SHUTDOWN = 15;
const VERSION = 1;
const MAX_FRAME = 70_000;
const CHUNK = 60_000;

/** The address of a relay's WebSocket from the https/http address that is in a link. */
export function relaySocketUrl(relay: string): string {
  const url = new URL(relay);
  const path = url.pathname.replace(/\/+$/, '');
  return `${url.protocol === 'https:' ? 'wss:' : 'ws:'}//${url.host}${path && path !== '/' ? path : '/relay'}`;
}

export interface Session {
  isOpen(): boolean;
  send(data: Uint8Array): void;
  close(): void;
  onData: (data: Uint8Array) => void;
  onClose: (reason: string) => void;
}

/** One connection to a relay, as a node: signs in with the guest's key, and opens sessions to other nodes through it. */
export class RelayConnection {
  private socket!: WebSocket;
  private inbox: Uint8Array = new Uint8Array(0);
  private requests = 0n;
  private waiting = new Map<bigint, { ok: (s: Session) => void; fail: (e: Error) => void }>();
  private sessions = new Map<bigint, SessionImpl>();
  private ready!: { ok: () => void; fail: (e: Error) => void };
  private ping: ReturnType<typeof setInterval> | null = null;
  private challenge: Uint8Array | null = null;
  onClose: (reason: string) => void = () => {};

  constructor(private readonly me: GuestIdentity) {}

  connect(url: string): Promise<void> {
    return new Promise<void>((ok, fail) => {
      this.ready = { ok, fail };
      const socket = new WebSocket(url);
      socket.binaryType = 'arraybuffer';
      this.socket = socket;
      socket.onopen = () => this.write(HELLO, concat(Uint8Array.of(VERSION), this.me.nodeId));
      socket.onmessage = (event) => { try { this.receive(new Uint8Array(event.data as ArrayBuffer)); } catch (e) { this.fail(e as Error); } };
      socket.onerror = () => this.fail(new Error('The relay could not be reached.'));
      socket.onclose = () => this.fail(new Error('The relay connection ended.'));
    });
  }

  private fail(error: Error) {
    this.ready?.fail(error);
    if (this.ping) { clearInterval(this.ping); this.ping = null; }
    for (const w of this.waiting.values()) w.fail(error);
    this.waiting.clear();
    for (const s of this.sessions.values()) s.ended(error.message);
    this.sessions.clear();
    try { this.socket.close(); } catch { /* already closed */ }
    this.onClose(error.message);
  }

  close() { this.fail(new Error('closed')); }

  private write(type: number, payload: Uint8Array) {
    if (this.socket.readyState !== WebSocket.OPEN) return;
    this.socket.send(concat(u32(1 + payload.length), Uint8Array.of(type), payload));
  }

  private receive(chunk: Uint8Array) {
    this.inbox = concat(this.inbox, chunk);
    for (;;) {
      if (this.inbox.length < 4) return;
      const length = new DataView(this.inbox.buffer, this.inbox.byteOffset).getUint32(0, false);
      if (length < 1 || length > MAX_FRAME) throw new Error('The relay sent a frame that is not allowed.');
      if (this.inbox.length < 4 + length) return;
      const type = this.inbox[4];
      const payload = this.inbox.slice(5, 4 + length);
      this.inbox = this.inbox.slice(4 + length);
      this.handle(type, payload);
    }
  }

  private handle(type: number, p: Uint8Array) {
    const view = new DataView(p.buffer, p.byteOffset, p.byteLength);
    switch (type) {
      case CHALLENGE: {
        this.challenge = p;
        const message = concat(utf8.encode('peernexus-relay-v1'), p, this.me.nodeId);
        this.write(AUTH, this.me.sign(message));
        break;
      }
      case WELCOME:
        this.ping = setInterval(() => this.write(PING, new Uint8Array(0)), 15_000);
        this.ready.ok();
        break;
      case ERROR: {
        const code = p[0];
        const requestId = view.getBigUint64(1, false);
        const message = new TextDecoder().decode(p.subarray(9));
        const w = this.waiting.get(requestId);
        if (w) { this.waiting.delete(requestId); w.fail(new Error(message === 'unavailable' ? 'The host is not reachable through this relay.' : message)); }
        else if (this.challenge === null || code === 2) this.fail(new Error(message || 'The relay refused the connection.'));
        break;
      }
      case SESSION: {
        const id = view.getBigUint64(0, false);
        const requestId = view.getBigUint64(8, false);
        const session = new SessionImpl(this, id);
        this.sessions.set(id, session);
        const w = this.waiting.get(requestId);
        if (w) { this.waiting.delete(requestId); w.ok(session); } else session.close();
        break;
      }
      case DATA: this.sessions.get(view.getBigUint64(0, false))?.deliver(p.slice(8)); break;
      case CLOSE: { const s = this.sessions.get(view.getBigUint64(0, false)); if (s) { this.sessions.delete(s.id); s.ended('the host closed the connection'); } break; }
      case PING: this.write(PONG, new Uint8Array(0)); break;
      case SHUTDOWN: this.fail(new Error('The relay is shutting down.')); break;
      default: break;
    }
  }

  /** Ask the relay for a session to another node; `tag` says what for. */
  open(target: Uint8Array, tag: Uint8Array, timeoutMs = 15_000): Promise<Session> {
    if (target.length !== 32 || tag.length !== 32) throw new Error('A node id and a tag are 32 bytes each.');
    const requestId = ++this.requests;
    return new Promise<Session>((ok, fail) => {
      const timer = setTimeout(() => { this.waiting.delete(requestId); fail(new Error('The host is not reachable through this relay.')); }, timeoutMs);
      this.waiting.set(requestId, { ok: (s) => { clearTimeout(timer); ok(s); }, fail: (e) => { clearTimeout(timer); fail(e); } });
      this.write(CONNECT, concat(target, tag, u64(requestId)));
    });
  }

  isOpen(id: bigint) { return this.socket.readyState === WebSocket.OPEN && this.sessions.has(id); }
  sendData(id: bigint, data: Uint8Array) {
    for (let from = 0; from < data.length; from += CHUNK) this.write(DATA, concat(u64(id), data.subarray(from, from + CHUNK)));
  }
  sendClose(id: bigint) { this.write(CLOSE, u64(id)); this.sessions.delete(id); }
}

class SessionImpl implements Session {
  onData: (d: Uint8Array) => void = () => {};
  onClose: (r: string) => void = () => {};
  private closedWith: string | null = null;
  constructor(private readonly relay: RelayConnection, readonly id: bigint) {}
  isOpen() { return this.relay.isOpen(this.id); }
  send(data: Uint8Array) { this.relay.sendData(this.id, data); }
  close() { this.relay.sendClose(this.id); this.ended('closed'); }
  deliver(data: Uint8Array) { this.onData(data); }
  ended(reason: string) { if (this.closedWith === null) { this.closedWith = reason; this.onClose(reason); } }
}


import { gcm } from '@noble/ciphers/aes.js';
import { ed25519 } from '@noble/curves/ed25519.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { base32Encode, concat, equal, hex, random, text, u32, u64, utf8 } from './bytes';
import type { GuestIdentity } from './identity';
import { staticKeyOf } from './identity';
import type { RoomLink } from './link';
import { Handshake, type NoiseChannel } from './noise';
import { RelayConnection, relaySocketUrl } from './relay';

// the kinds of frame on a connection, and the types of message (the engine's Room)
const K_HELLO = 1, K_BROADCAST = 2, K_TO_HOST = 3, K_RELAYED = 4, K_DIRECT = 5;
const T = { HELLO: 1, MEMBERS: 2, ERROR: 3, PING: 4, PONG: 5, LEAVE: 6, HANDOFF: 7, REMOVED: 8, CHAT: 64, REACT: 65 } as const;
const FIRST_EXTENSION_TYPE = 96;
const MAX_FRAME = 8192;
const MARKER = utf8.encode('PNXROOM1');

export interface Member { id: string; nodeId: Uint8Array; name: string; present: boolean; host: boolean; order: bigint }

export interface RoomEvents {
  members(members: Member[], roomName: string): void;
  chat(from: Member | null, text: string, at: number): void;
  react(from: Member | null, emoji: string, at: number): void;
  /** a message of a feature (type 96 and up); `direct` when the host sent it to this node alone */
  message(from: Member | null, type: number, body: Uint8Array, direct: boolean): void;
  notice(text: string): void;
  closed(reason: string): void;
}

/** What a node asks a relay for to reach a room's host (it says what the session is for without giving the room away). */
export function roomTag(roomId: Uint8Array): Uint8Array {
  return concat(MARKER, sha256(concat(utf8.encode('peernexus-room-tag'), roomId)).subarray(0, 24));
}

/**
 * The guest's side of a room: it reaches the host through the relay, speaks the engine's encrypted connection and room
 * protocol (sealed with the room key, signed with the guest's key), and gives chat, reactions, members and the messages of
 * features. Everything between this page and the host is end to end encrypted; the relay sees bytes it cannot read.
 */
export class GuestRoom {
  members = new Map<string, Member>();
  roomName = '';
  hostId = '';
  private relay: RelayConnection | null = null;
  private channel: NoiseChannel | null = null;
  private session: import('./relay').Session | null = null;
  private inbox: Uint8Array = new Uint8Array(0);
  private counter = 0n;
  private last = new Map<string, bigint>();
  private timer: ReturnType<typeof setInterval> | null = null;
  private done = false;
  private leaving = false;
  private welcomed: { ok: () => void; fail: (e: Error) => void } | null = null;

  constructor(readonly link: RoomLink, readonly me: GuestIdentity, private readonly events: RoomEvents) {}

  get myId(): string { return hex(this.me.nodeId); }
  get myNodeIdText(): string { return base32Encode(this.me.nodeId); }
  get relayUrl(): string { return this.link.relays[0]; }

  /** Connect, say hello and wait for the list of members. Rejects with a sentence for the person when the room cannot be joined. */
  async join(name: string): Promise<void> {
    const relay = new RelayConnection(this.me);
    this.relay = relay;
    relay.onClose = (reason) => this.end(reason);
    let lastError: Error = new Error('The relay could not be reached.');
    let connected = false;
    for (const url of this.link.relays) {
      try { await relay.connect(relaySocketUrl(url)); connected = true; break; } catch (e) { lastError = e as Error; }
    }
    if (!connected) throw lastError;
    const session = await relay.open(this.link.host, roomTag(this.link.roomId));
    this.session = session;
    const handshake = new Handshake(this.me, this.link.host, staticKeyOf(this.link.host));
    const welcome = new Promise<void>((ok, fail) => { this.welcomed = { ok, fail }; });
    let opened = false;
    session.onClose = (reason) => this.end(reason);
    (session as unknown as { onData: (d: Uint8Array) => void }).onData = (data) => {
      try {
        if (!opened) {
          const done = handshake.finish(data);
          if (!done) return;
          opened = true;
          this.channel = done.channel;
          this.sendFrame(K_HELLO, T.HELLO, concat(Uint8Array.of(1), utf8.encode(name.slice(0, 40))));
          if (done.rest.length) this.onPlain(done.channel.open(done.rest));
        } else {
          this.onPlain(this.channel!.open(data));
        }
      } catch (e) { this.welcomed?.fail(e as Error); this.end((e as Error).message); }
    };
    session.send(handshake.first);
    const timeout = setTimeout(() => this.welcomed?.fail(new Error('The host did not answer.')), 15_000);
    try { await welcome; } finally { clearTimeout(timeout); }
    this.timer = setInterval(() => this.sendFrame(K_TO_HOST, T.PING, new Uint8Array(0)), 10_000);
  }

  private onPlain(bytes: Uint8Array) {
    if (!bytes.length) return;
    this.inbox = concat(this.inbox, bytes);
    for (;;) {
      if (this.inbox.length < 4) return;
      const length = new DataView(this.inbox.buffer, this.inbox.byteOffset).getUint32(0, false);
      if (length < 1 || length > MAX_FRAME) throw new Error('The host sent a frame that is not allowed.');
      if (this.inbox.length < 4 + length) return;
      const kind = this.inbox[4];
      const body = this.inbox.slice(5, 4 + length);
      this.inbox = this.inbox.slice(4 + length);
      this.handle(kind, body);
    }
  }

  private handle(kind: number, body: Uint8Array) {
    if (kind !== K_RELAYED && kind !== K_DIRECT) throw new Error('The host sent a frame only a member may send.');
    const opened = this.openEnvelope(body);
    if (!opened) throw new Error('The host sent a message that is not sealed with the room key.');
    const key = hex(opened.sender);
    if ((this.last.get(key) ?? -1n) >= opened.counter) return; // a copy of something that has been seen
    this.last.set(key, opened.counter);
    if (kind === K_RELAYED) {
      if (opened.type >= T.CHAT) this.deliver(opened);
      return;
    }
    if (!equal(opened.sender, this.link.host) && this.hostId && hex(opened.sender) !== this.hostId) throw new Error('A message that only the host may send came from another node.');
    switch (opened.type) {
      case T.MEMBERS: this.applyMembers(opened.body); this.welcomed?.ok(); this.welcomed = null; break;
      case T.ERROR: {
        const message = text(opened.body.subarray(1));
        if (this.welcomed) { this.welcomed.fail(new Error(message)); this.welcomed = null; } else this.events.notice(message);
        break;
      }
      case T.REMOVED: this.end('The host removed you from the room.'); break;
      case T.HANDOFF: case T.PONG: break;
      default:
        if (opened.type >= FIRST_EXTENSION_TYPE) this.events.message(this.memberOf(opened.sender), opened.type, opened.body, true);
    }
  }

  private deliver(m: { sender: Uint8Array; type: number; body: Uint8Array }) {
    const from = this.memberOf(m.sender);
    if (m.type === T.CHAT) this.events.chat(from, text(m.body), Date.now());
    else if (m.type === T.REACT) this.events.react(from, text(m.body), Date.now());
    else if (m.type >= FIRST_EXTENSION_TYPE) this.events.message(from, m.type, m.body, false);
  }

  private memberOf(nodeId: Uint8Array): Member | null { return this.members.get(hex(nodeId)) ?? null; }

  private applyMembers(body: Uint8Array) {
    const view = new DataView(body.buffer, body.byteOffset, body.byteLength);
    let at = 8; // epoch
    const host = body.slice(at, at + 32); at += 32;
    const nameLength = body[at++];
    const roomName = text(body.subarray(at, at + nameLength)); at += nameLength;
    const count = view.getUint16(at, false); at += 2;
    if (count > 1024) throw new Error('The list of members is too long.');
    const next = new Map<string, Member>();
    for (let i = 0; i < count; i++) {
      const nodeId = body.slice(at, at + 32); at += 32;
      const order = view.getBigUint64(at, false); at += 8;
      const present = body[at++] !== 0;
      const n = body[at++];
      const name = text(body.subarray(at, at + n)); at += n;
      next.set(hex(nodeId), { id: hex(nodeId), nodeId, name, present, host: equal(nodeId, host), order });
    }
    this.hostId = hex(host);
    if (nameLength > 0) this.roomName = roomName;
    this.members = next;
    this.events.members([...next.values()].sort((a, b) => (a.order < b.order ? -1 : 1)), this.roomName);
  }

  // ---- sending ------------------------------------------------------------------------------------------------

  private seal(type: number, body: Uint8Array): Uint8Array {
    this.counter = this.counter + 1n > BigInt(Date.now()) ? this.counter + 1n : BigInt(Date.now());
    const sender = this.me.nodeId;
    const counter = u64(this.counter);
    const signature = ed25519.sign(this.signedPart(sender, counter, type, body), this.me.seed);
    const nonce = random(12);
    const sealed = gcm(this.link.key, nonce, concat(this.link.roomId, sender, counter)).encrypt(concat(Uint8Array.of(type), signature, body));
    return concat(sender, counter, nonce, sealed);
  }

  private signedPart(sender: Uint8Array, counter: Uint8Array, type: number, body: Uint8Array): Uint8Array {
    return concat(utf8.encode('peernexus-room-message'), this.link.roomId, sender, counter, Uint8Array.of(type), body);
  }

  private openEnvelope(envelope: Uint8Array): { sender: Uint8Array; counter: bigint; type: number; body: Uint8Array } | null {
    if (envelope.length < 32 + 8 + 12 + 1 + 64 + 16) return null;
    const sender = envelope.slice(0, 32);
    const counterBytes = envelope.slice(32, 40);
    const nonce = envelope.slice(40, 52);
    let plain: Uint8Array;
    try { plain = gcm(this.link.key, nonce, concat(this.link.roomId, sender, counterBytes)).decrypt(envelope.slice(52)); } catch { return null; }
    if (plain.length < 65) return null;
    const type = plain[0];
    const signature = plain.slice(1, 65);
    const body = plain.slice(65);
    try { if (!ed25519.verify(signature, this.signedPart(sender, counterBytes, type, body), sender)) return null; } catch { return null; }
    return { sender, counter: new DataView(counterBytes.buffer).getBigUint64(0, false), type, body };
  }

  private sendFrame(kind: number, type: number, body: Uint8Array) {
    if (!this.channel || !this.session || this.done) return;
    const envelope = this.seal(type, body);
    this.session.send(this.channel.seal(concat(u32(1 + envelope.length), Uint8Array.of(kind), envelope)));
  }

  sendChat(message: string) {
    if (!this.channel || !this.session?.isOpen() || this.done || this.leaving) throw new Error('The room connection is closed.');
    const bytes = utf8.encode(message);
    if (bytes.length > 1000) throw new Error('Shorten your message to 1,000 UTF-8 bytes and retry.');
    this.sendFrame(K_BROADCAST, T.CHAT, bytes);
  }
  sendReaction(emoji: string) { this.sendFrame(K_BROADCAST, T.REACT, utf8.encode(emoji)); }
  /** A message of a feature, to everyone in the room. */
  sendToAll(type: number, body: Uint8Array) { this.sendFrame(K_BROADCAST, type, body); }
  /** A message of a feature, to the host only. */
  sendToHost(type: number, body: Uint8Array) { this.sendFrame(K_TO_HOST, type, body); }

  leave() {
    if (!this.done) { this.leaving = true; this.sendFrame(K_TO_HOST, T.LEAVE, new Uint8Array(0)); }
    setTimeout(() => this.end('left'), 100);
  }

  private end(reason: string) {
    if (this.done) return;
    this.done = true;
    if (this.timer) clearInterval(this.timer);
    this.welcomed?.fail(new Error(reason));
    try { this.session?.close(); } catch { /* gone */ }
    try { this.relay?.close(); } catch { /* gone */ }
    this.events.closed(this.leaving ? 'left' : reason);
  }
}

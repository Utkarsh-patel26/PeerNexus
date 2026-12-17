import { chacha20poly1305 } from '@noble/ciphers/chacha.js';
import { x25519 } from '@noble/curves/ed25519.js';
import { hmac } from '@noble/hashes/hmac.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { concat, equal, random, utf8 } from './bytes';

/**
 * Noise_IK_25519_ChaChaPoly_SHA256 as the initiator, and the transport records that follow: what PeerNexus nodes speak to
 * each other (see NoiseChannel in the engine). The prologue and the records are the engine's own.
 */

const PROTOCOL = 'Noise_IK_25519_ChaChaPoly_SHA256';
const PROLOGUE = concat(utf8.encode('peernexus-noise-v1'), Uint8Array.of(0x49)); // 'I'
const MAGIC = Uint8Array.of(0x50, 0x4e, 0x58, 0x4e); // "PNXN"
const MAX_NONCE = 0xffffffffffffffffn;
export const MAX_DATA = 65535 - 16 - 1;

class Cipher {
  private key: Uint8Array | null = null;
  nonce = 0n;
  init(key: Uint8Array | null) { this.key = key; this.nonce = 0n; }
  get has() { return this.key !== null; }
  private box(n: bigint, ad: Uint8Array) {
    const iv = new Uint8Array(12);
    new DataView(iv.buffer).setBigUint64(4, n, true);
    return chacha20poly1305(this.key!, iv, ad);
  }
  encrypt(ad: Uint8Array, plain: Uint8Array): Uint8Array {
    if (!this.key) return plain;
    if (this.nonce === MAX_NONCE) throw new Error('The nonce is used up');
    const out = this.box(this.nonce, ad).encrypt(plain);
    this.nonce++;
    return out;
  }
  decrypt(ad: Uint8Array, data: Uint8Array): Uint8Array {
    if (!this.key) return data;
    if (this.nonce === MAX_NONCE) throw new Error('The nonce is used up');
    const out = this.box(this.nonce, ad).decrypt(data);
    this.nonce++;
    return out;
  }
  rekey() { this.key = this.box(MAX_NONCE, new Uint8Array(0)).encrypt(new Uint8Array(32)).slice(0, 32); }
}

function hkdf(ck: Uint8Array, ikm: Uint8Array): [Uint8Array, Uint8Array] {
  const temp = hmac(sha256, ck, ikm);
  const first = hmac(sha256, temp, Uint8Array.of(1));
  const second = hmac(sha256, temp, concat(first, Uint8Array.of(2)));
  return [first, second];
}

class Symmetric {
  h: Uint8Array;
  ck: Uint8Array;
  cipher = new Cipher();
  constructor() {
    const name = utf8.encode(PROTOCOL);
    this.h = name.length <= 32 ? concat(name, new Uint8Array(32 - name.length)) : sha256(name);
    this.ck = this.h;
  }
  mixHash(data: Uint8Array) { this.h = sha256(concat(this.h, data)); }
  mixKey(ikm: Uint8Array) { const [ck, k] = hkdf(this.ck, ikm); this.ck = ck; this.cipher.init(k); }
  encryptAndHash(plain: Uint8Array) { const out = this.cipher.encrypt(this.h, plain); this.mixHash(out); return out; }
  decryptAndHash(data: Uint8Array) { const out = this.cipher.decrypt(this.h, data); this.mixHash(data); return out; }
}

/** The key pair of the handshake, as a node id (Ed25519) maps to one (as libsodium does). */
export interface StaticKeys { priv: Uint8Array; pub: Uint8Array; nodeId: Uint8Array }

/**
 * An open channel: `seal` turns bytes into records to send, `open` takes bytes that arrived and returns the plain bytes that
 * are complete so far.
 */
export class NoiseChannel {
  private inbox: Uint8Array = new Uint8Array(0);
  private sentBytes = 0;
  private sentAt = Date.now();
  constructor(private readonly send: Cipher, private readonly receive: Cipher, readonly remoteNodeId: Uint8Array) {}

  seal(data: Uint8Array): Uint8Array {
    const records: Uint8Array[] = [];
    for (let from = 0; from < data.length || (from === 0 && data.length === 0); from += MAX_DATA) {
      const chunk = data.subarray(from, Math.min(data.length, from + MAX_DATA));
      records.push(frame(this.send.encrypt(new Uint8Array(0), concat(Uint8Array.of(0), chunk))));
      this.sentBytes += chunk.length + 1;
      if (this.sentBytes >= 256 * 1024 * 1024 || Date.now() - this.sentAt >= 3_600_000) {
        records.push(frame(this.send.encrypt(new Uint8Array(0), Uint8Array.of(1))));
        this.send.rekey();
        this.sentBytes = 0; this.sentAt = Date.now();
      }
      if (data.length === 0) break;
    }
    return concat(...records);
  }

  open(chunk: Uint8Array): Uint8Array {
    this.inbox = concat(this.inbox, chunk);
    const out: Uint8Array[] = [];
    for (;;) {
      if (this.inbox.length < 2) break;
      const length = (this.inbox[0] << 8) | this.inbox[1];
      if (this.inbox.length < 2 + length) break;
      const record = this.inbox.subarray(2, 2 + length);
      this.inbox = this.inbox.slice(2 + length);
      const plain = this.receive.decrypt(new Uint8Array(0), record);
      if (plain.length === 0 || (plain[0] !== 0 && plain[0] !== 1)) throw new Error('An unknown record arrived');
      if (plain[0] === 1) this.receive.rekey(); else out.push(plain.subarray(1));
    }
    return concat(...out);
  }
}

const frame = (message: Uint8Array): Uint8Array => concat(Uint8Array.of(message.length >>> 8, message.length & 255), message);

/** The first bytes to send: the magic, the pattern, and the framed first message. Call `finish` with the answer. */
export class Handshake {
  private readonly s = new Symmetric();
  private readonly e = (() => { const priv = random(32); return { priv, pub: x25519.getPublicKey(priv) }; })();
  private inbox: Uint8Array = new Uint8Array(0);
  readonly first: Uint8Array;
  private readonly rs: Uint8Array;

  constructor(private readonly me: StaticKeys, private readonly hostNodeId: Uint8Array, hostStatic: Uint8Array) {
    this.rs = hostStatic;
    this.s.mixHash(PROLOGUE);
    this.s.mixHash(hostStatic);
    // -> e, es, s, ss  (the payload is this side's NodeId)
    this.s.mixHash(this.e.pub);
    this.s.mixKey(x25519.getSharedSecret(this.e.priv, this.rs));
    const encryptedStatic = this.s.encryptAndHash(me.pub);
    this.s.mixKey(x25519.getSharedSecret(me.priv, this.rs));
    const payload = this.s.encryptAndHash(me.nodeId);
    this.first = concat(MAGIC, Uint8Array.of(0x49), frame(concat(this.e.pub, encryptedStatic, payload)));
  }

  /** Feed bytes that arrived; returns the open channel once the host's answer is complete, else null. */
  finish(chunk: Uint8Array): { channel: NoiseChannel; rest: Uint8Array } | null {
    this.inbox = concat(this.inbox, chunk);
    if (this.inbox.length < 2) return null;
    const length = (this.inbox[0] << 8) | this.inbox[1];
    if (length > 1024) throw new Error('The host answered with a handshake message that is too long');
    if (this.inbox.length < 2 + length) return null;
    const message = this.inbox.subarray(2, 2 + length);
    const rest = this.inbox.slice(2 + length);
    // <- e, ee, se
    const re = message.subarray(0, 32);
    this.s.mixHash(re);
    this.s.mixKey(x25519.getSharedSecret(this.e.priv, re));
    this.s.mixKey(x25519.getSharedSecret(this.me.priv, re));
    const payload = this.s.decryptAndHash(message.subarray(32));
    if (!equal(payload, this.hostNodeId)) throw new Error('The other side is not the host named in the link');
    const [c1, c2] = hkdf(this.s.ck, new Uint8Array(0));
    const send = new Cipher(), receive = new Cipher();
    send.init(c1); receive.init(c2);
    return { channel: new NoiseChannel(send, receive, payload), rest };
  }
}

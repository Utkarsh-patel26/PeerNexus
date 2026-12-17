import { ed25519, x25519 } from '@noble/curves/ed25519.js';
import { sha512 } from '@noble/hashes/sha2.js';
import { random } from './bytes';
import type { StaticKeys } from './noise';

/** A browser guest is a node with a key of its own, made when the page opens and gone when it closes. */
export interface GuestIdentity extends StaticKeys {
  seed: Uint8Array;
  sign(message: Uint8Array): Uint8Array;
}

export function newIdentity(): GuestIdentity {
  const seed = random(32);
  const nodeId = ed25519.getPublicKey(seed);
  // as libsodium's crypto_sign_ed25519_sk_to_curve25519: the first half of SHA-512 of the seed
  const priv = sha512(seed).slice(0, 32);
  return { seed, nodeId, priv, pub: x25519.getPublicKey(priv), sign: (m) => ed25519.sign(m, seed) };
}

/** The static key a node id stands for (the Montgomery form of its Ed25519 key). */
export const staticKeyOf = (nodeId: Uint8Array): Uint8Array => ed25519.utils.toMontgomery(nodeId);

# Security: which cryptography protects what

This page says what each algorithm in PeerNexus is for, so that a scanner's "weak algorithm" finding can be read
against what the code does with it.

## What protects your data and your identity

| Where | Algorithm | What it protects |
|---|---|---|
| Encrypted connections between PeerNexus nodes (`noise/`) | Noise `IK` and `XX` patterns: X25519 key agreement, ChaCha20-Poly1305 encryption, SHA-256 and HMAC-SHA-256 inside Noise | Everything two nodes send each other after the handshake: secrecy, integrity, and that each side is the node it says it is |
| Node identity (`identity/`) | Ed25519 signatures; X25519 keys derived from the Ed25519 key (SHA-512 of the seed, as libsodium does) | The node's id is its public key; signatures prove who sent a message |
| Rooms (`room/`) | AES-256-GCM with the room, the sender and a counter as associated data; Ed25519 signatures on each message | What is said in a room, and who said it |
| Private shares (`share/PrivateCipher`) | AES-256-GCM over fixed chunks, a key per file derived with HKDF-SHA-256 | The contents of a private share |
| Web interface login (`web/WebCredentials`) | PBKDF2 with HMAC-SHA-256 (salted, 120,000 iterations) for the stored password; random session tokens | The password, if the file that holds it is read |
| Call server tokens (`relay/LiveKitTokens`) | HMAC-SHA-256 | Who may join a call on the LiveKit server |
| Random values | `java.security.SecureRandom` | Keys, nonces, salts, tokens |

## Where SHA-1 is used, and why that is not a weakness

SHA-1 is broken for one job: resisting someone who builds two different inputs with the same hash on purpose.
PeerNexus does not use it for that job. Every use below is either **fixed by a protocol that other software
depends on** (so it cannot change without breaking compatibility) or a **checksum against accidental damage**.

| Where | What SHA-1 does | Why it is fine here |
|---|---|---|
| Piece hashes (`storage/DiskManager`, `PieceVerifier`, `share/ShareRepair`, `metadata/TorrentCreator`) | Tell whether a downloaded piece is the one the torrent lists (BEP 3) | Defined by the BitTorrent protocol; it detects damage and wrong data. Pieces are not trusted because of the hash alone: peers are not trusted, and a torrent's identity is what you chose to add |
| Info-hash (`parser/TorrentFile`, `metadata/MetadataFetcher`) | The name of a torrent: SHA-1 of its info dictionary (BEP 3, BEP 9) | An identifier, not a secret and not a signature |
| DHT item names (`dht/MutableItem`) | `target = SHA-1(public key + salt)` (BEP 44) | Only names the item. The content is protected by an Ed25519 signature |
| Message Stream Encryption (`encryption/MessageStreamEncryption`) | Key derivation and info-hash matching in the handshake the protocol specifies | This layer hides BitTorrent traffic from simple filters. It is obfuscation and PeerNexus does not count on it for secrecy (use the Noise connections above) |
| WebSocket handshake (`relay/WebSocketSocket`, `web/WebSocketStatsPublisher`) | The `Sec-WebSocket-Accept` value (RFC 6455) | Fixed by the standard; not a security measure |
| TURN credentials (`relay/TurnCredentials`) | HMAC-SHA-1, as the TURN REST scheme (coturn `--use-auth-secret`) defines | HMAC does not need collision resistance, so HMAC-SHA-1 stays sound. The secret stays on the relay's side |

The DHT announce token (BEP 5) is a value only we check, so it uses HMAC-SHA-256 with a secret that rotates, not SHA-1.

Nothing else in the code uses MD5, DES, RC4, ECB mode or SHA-1 for a password, a signature or a key.

## Reporting a problem

Open a private security advisory on the repository (Security tab, "Report a vulnerability"), or contact the
maintainer. Please do not open a public issue for a vulnerability.

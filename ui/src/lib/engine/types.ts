/** The shapes the daemon answers with (README, "REST API"). Numbers are bytes and bytes per second. */
export type TorrentState = 'DOWNLOADING' | 'COMPLETED' | 'STOPPED' | 'QUEUED' | 'AWAITING_FILES' | 'ERROR';

export interface TorrentRow {
  hash: string; name: string; size: number; downloaded: number; uploaded: number;
  downloadRate: number; uploadRate: number; progress: number; state: TorrentState; peers: number; queuePosition: number;
  metadataStatus?: string;
  error?: string;
}

export interface Stats {
  totalTorrents: number; activeTorrents: number; seedingTorrents: number; totalDownloaded: number; totalUploaded: number;
  downloadRate: number; uploadRate: number; totalPeers: number; shareRatio: number; uptime: number;
  memoryUsed: number; memoryMax: number; freeSpace: number;
}

export type Priority = 'SKIP' | 'LOW' | 'NORMAL' | 'HIGH';
export interface FileEntry { media?: 'audio' | 'video'; /** zeros between files, not a file of the user's */ padding?: boolean; index: number; path: string; size: number; progress: number; priority: Priority }
interface Tracker { url: string; state: 'OK' | 'FAILED' | 'NOT_CONTACTED'; seeders: number; leechers: number; peers: number; announces: number; message: string | null }
export interface Detail {
  hash: string; name: string; awaitingFiles?: boolean; contentDirectory?: string; usableBytes?: number; spaceError?: string; running: boolean; complete: boolean; files: FileEntry[]; trackers: Tracker[];
  connectingPeers?: number; waitingPeers?: number;
  pieces: { total: number; completed: number; bitfield: string };
}
export interface PeerRow {
  ip?: string; port?: number; address: string; client: string; downloadRate: number; uploadRate: number; downloaded: number; uploaded: number;
  isSeeder: boolean; isChoking: boolean; isInterested: boolean; via: string;
}

export interface Share {
  id: string; name: string; path: string; status: string; totalBytes: number; uploadRate: number; totalUploaded: number;
  copiesDistributed: number; finishedCount: number; availability: number; safeToGoOffline: boolean; private: boolean;
  expiresAt: string | null; maxCopies: number; peers: { address: string; via: string; uploadRate: number; percent: number }[];
  link?: string; webLink?: string;
}

export interface NetworkReport {
  ipv4: boolean; ipv6: boolean; publicAddresses: string[]; nat: string; natDescription: string; mappingDestinations: string[];
  portMapping: string | null; carrierGradeNat: boolean; carrierGradeReason: string | null;
  relay: { endpoint: string; reachable: boolean; latencyMillis: number } | null; outcome: string; outcomeText: string; advice: string[];
}

interface Member { nodeId: string; name: string; order: number; present: boolean; host: boolean; me: boolean }
export interface ChatLine { room: string; event: string; from?: string; nodeId?: string; text?: string; at?: number; emoji?: string }
/** How this node could host a party now (GET /api/rooms/hosting). */
export interface Hosting { relay: string | null; relayConnected: boolean; localAddress: string | null; localProblem: string | null }
/** A video the host can send (GET /api/rooms/{id}/videos). */
export interface SharableVideo { path: string; name: string; folder: string; size: number; finished: boolean }
export interface Room { localParty?: boolean; connected?: boolean; offeredTo?: string | null; code?: string | null; codeExpiresAt?: number | null; id: string; name: string; host: boolean; locked?: boolean; epoch: number; closed: boolean; link: string; httpsLink: string; members: Member[]; messages: ChatLine[] }

export interface PlayerState {
  state: string; file?: string | null; hash?: string | null; fileIndex?: number; backend?: string; note?: string | null;
  positionMs?: number; durationMs?: number; buffering?: boolean; bufferPercent?: number; bufferEtaSeconds?: number; waitingFor?: string | null; volume?: number | null; muted?: boolean; speed?: number; downloaded?: unknown;
  audioTracks?: { id: number; label: string; selected?: boolean }[]; subtitleTracks?: { id: number; label: string; selected?: boolean }[]; error?: string | null;
}

/** The settings form of the daemon: every value is a string or a boolean, as the settings dialog always had it. */
export type Settings = Record<string, string | boolean>;

/** A frame on the WebSocket (port 8081). */
export type EngineEvent =
  | { type: 'stats'; hash: string; [key: string]: unknown }
  | { type: 'state'; hash: string; oldStatus: string; newStatus: string }
  | { type: 'dht'; nodes: number; queriesPerSecond: number; peers: number }
  | { type: 'torrent'; event: string; hash: string }
  | { type: 'room'; room: string; event: string; [key: string]: unknown }
  /** A link the system opened (a clicked peernexus:// or magnet link): the page shows what it is first. */
  | { type: 'link'; link: string };

export type Connection = 'connecting' | 'online' | 'reconnecting' | 'locked';

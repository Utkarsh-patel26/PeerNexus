import { rng } from '../art';
import type { Transport } from './client';
import type { ChatLine, Detail, EngineEvent, FileEntry, NetworkReport, PeerRow, PlayerState, Room, Settings, Share, Stats, TorrentRow } from './types';

/**
 * A stand-in daemon that lives in the page, answering the same REST routes with the same JSON as the real one. It is for the design
 * review, the screenshots and the layout checks, which need the same data every time; the app talks to the real daemon unless the
 * address has `?demo=1`. Names are legal, public downloads; every figure is made up.
 */
const MiB = 1024 ** 2;
const GiB = 1024 ** 3;
const hash = (n: number) => (n.toString(16).padStart(2, '0') + 'a3f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1').slice(0, 40);

const base: TorrentRow[] = [
  { hash: hash(1), name: 'ubuntu-24.04.5-live-server-amd64.iso', size: 3.8 * GiB, downloaded: 0.64 * 3.8 * GiB, uploaded: 0.07 * 3.8 * GiB, downloadRate: 9.8 * MiB, uploadRate: 412 * 1024, progress: 0.64, state: 'DOWNLOADING', peers: 57, queuePosition: 1 },
  { hash: hash(2), name: 'debian-12.8.0-amd64-netinst.iso', size: 632 * MiB, downloaded: 632 * MiB, uploaded: 1.5 * GiB, downloadRate: 0, uploadRate: 1.2 * MiB, progress: 1, state: 'COMPLETED', peers: 18, queuePosition: 2 },
  { hash: hash(3), name: 'Fedora-Workstation-Live-x86_64-41.iso', size: 2.28 * GiB, downloaded: 0.27 * 2.28 * GiB, uploaded: 40 * MiB, downloadRate: 3.1 * MiB, uploadRate: 88 * 1024, progress: 0.27, state: 'DOWNLOADING', peers: 23, queuePosition: 3 },
  { hash: hash(4), name: 'Big Buck Bunny (2008) 1080p', size: 884 * MiB, downloaded: 884 * MiB, uploaded: 946 * MiB, downloadRate: 0, uploadRate: 640 * 1024, progress: 1, state: 'COMPLETED', peers: 9, queuePosition: 4 },
  { hash: hash(5), name: 'archlinux-2025.01.01-x86_64.iso', size: 1.19 * GiB, downloaded: 0.82 * 1.19 * GiB, uploaded: 0, downloadRate: 0, uploadRate: 0, progress: 0.82, state: 'STOPPED', peers: 0, queuePosition: 5 },
  { hash: hash(7), name: 'Public.Domain.Film.Collection.1080p.Remastered.Edition.With.Extras.Disc.One.Of.Three.Restored.Subtitles.Multi', size: 14.6 * GiB, downloaded: 0.12 * 14.6 * GiB, uploaded: 0, downloadRate: 1.4 * MiB, uploadRate: 0, progress: 0.12, state: 'DOWNLOADING', peers: 12, queuePosition: 6 },
  { hash: hash(6), name: 'Sintel (2010) 4K', size: 1.97 * GiB, downloaded: 0.05 * 1.97 * GiB, uploaded: 0, downloadRate: 0, uploadRate: 0, progress: 0.05, state: 'QUEUED', peers: 0, queuePosition: 7 }
];

const peerRows: PeerRow[] = [
  ['185.125.190.58:51413', 'qB 4.6.5', 1.4 * MiB, 0, true, 'TCP'], ['91.189.91.38:6881', 'TR 4.0.5', 980 * 1024, 12 * 1024, true, 'TCP'],
  ['[2001:db8:7a::19]:6881', 'UT 3.5.5', 2.2 * MiB, 0, true, 'uTP'], ['203.0.113.44:51000', 'PN 1.0.0', 640 * 1024, 88 * 1024, false, 'TCP'],
  ['198.51.100.23:6881', 'DE 2.1.0', 410 * 1024, 4 * 1024, false, 'uTP'], ['192.0.2.77:51413', 'LT 2.0.9', 0, 0, false, 'TCP']
].map(([address, client, d, u, seeder, via]) => ({ address, client,
  ip: String(address).slice(0, String(address).lastIndexOf(':')).replace(/[\[\]]/g, ''),
  port: Number(String(address).split(':').pop()), downloadRate: d, uploadRate: u, downloaded: (d as number) * 90, uploaded: (u as number) * 30, isSeeder: seeder, isChoking: d === 0, isInterested: true, via }) as PeerRow);

/** Which pieces are done: a fixed pattern, with the finished ones mostly at the front like a real download. */
function bitfield(total: number, ratio: number): string {
  const rand = rng(total * 31 + Math.round(ratio * 100));
  let out = '';
  for (let i = 0; i < total; i++) out += i / total < ratio - 0.04 ? '1' : i / total < ratio + 0.12 && rand() < 0.45 ? '1' : '0';
  return out;
}

const settings: Settings = {
  port: '51413', maxPeers: '200', connectionTimeoutSeconds: '10', upnpEnabled: true, maxUploadKBps: '0', maxDownloadKBps: '0', uploadSlots: '4',
  dhtEnabled: true, dhtPort: '6881', bootstrapNodes: '', downloadDirectory: 'D:\\Downloads\\PeerNexus', stateDirectory: 'D:\\PeerNexus\\state',
  autoStart: true, seedAfterComplete: true, logLevel: 'INFO', logFile: '', pieceTimeoutSeconds: '30', requestQueueSize: '16', streamPort: '8082',
  encryption: 'enabled', maxActiveDownloads: '3', maxActiveSeeds: '5', maxActiveTorrents: '8', checkForUpdates: false
};

const network: NetworkReport = {
  ipv4: true, ipv6: true, publicAddresses: ['203.0.113.17', '2001:db8:7a::19'], nat: 'FULL_CONE', natDescription: 'Full cone: any peer can reach you once you have sent a packet',
  mappingDestinations: ['router (UPnP)'], portMapping: 'UPnP', carrierGradeNat: false, carrierGradeReason: null,
  relay: { endpoint: 'https://relay.example.net', reachable: true, latencyMillis: 38 }, outcome: 'DIRECT_LIKELY', outcomeText: 'Peers can connect to you directly.',
  advice: ['Nothing to fix: direct connections work, so downloads and shares should be fast.']
};

const SAMPLE = 'peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix#k=a1c9d4e07b2f&p=203.0.113.17:51000';
const shares: Share[] = [
  { id: '7r46ftl7js6hnqcokre3534jwfucgnix', name: 'Holiday-2025-photos', path: 'D:\\Pictures\\Holiday-2025', status: 'SHARING', totalBytes: 1.84 * GiB, uploadRate: 2.4 * MiB, totalUploaded: 5.1 * GiB, copiesDistributed: 2.8, finishedCount: 2, availability: 1, safeToGoOffline: false, private: true, expiresAt: null, maxCopies: 0, peers: [{ address: '198.51.100.9:51000', via: 'TCP', uploadRate: 1.6 * MiB, percent: 62 }, { address: '203.0.113.60:51000', via: 'uTP', uploadRate: 0.8 * MiB, percent: 31 }], link: SAMPLE, webLink: 'https://relay.example.net/s/7r46ftl7js6hnqcokre3534jwfucgnix' },
  { id: 'b5t2ft17js6hnqcokre3534jwfucgnix', name: 'Band-demo-tape.flac', path: 'D:\\Music\\Demo', status: 'SHARING', totalBytes: 312 * MiB, uploadRate: 0, totalUploaded: 312 * MiB, copiesDistributed: 1, finishedCount: 1, availability: 1, safeToGoOffline: true, private: false, expiresAt: '2030-01-01T00:00:00Z', maxCopies: 3, peers: [], link: SAMPLE, webLink: 'https://relay.example.net/s/b5t2' }
];

const chat: ChatLine[] = [
  { room: 'r1', event: 'chat', from: 'Mika', nodeId: 'n2', text: 'Starting in a minute, getting tea', at: 1 },
  { room: 'r1', event: 'chat', from: 'You', nodeId: 'n1', text: 'Ready when you are', at: 2 },
  { room: 'r1', event: 'chat', from: 'Jun', nodeId: 'n3', text: 'Subtitles are on the English track', at: 3 },
  { room: 'r1', event: 'reaction', from: 'Mika', nodeId: 'n2', emoji: '🎉', at: 4 }
];
const room: Room = {
  id: 'r1', name: 'Friday film night', host: true, epoch: 3, closed: false, link: 'peernexus://room/r1#k=55aa', httpsLink: 'https://relay.example.net/r/r1',
  members: [{ nodeId: 'n1', name: 'You', order: 0, present: true, host: true, me: true }, { nodeId: 'n2', name: 'Mika', order: 1, present: true, host: false, me: false }, { nodeId: 'n3', name: 'Jun', order: 2, present: true, host: false, me: false }, { nodeId: 'n4', name: 'Aiko', order: 3, present: false, host: false, me: false }],
  messages: chat
};

const player: PlayerState = {
  state: 'playing', file: 'Big Buck Bunny (2008) 1080p.mkv', hash: hash(4), fileIndex: 0, backend: 'mpv', note: null, positionMs: 372_000, durationMs: 596_000,
  buffering: false, bufferPercent: 100, volume: 80, muted: false, speed: 1, downloaded: [[0, 1]], audioTracks: [{ id: 1, label: 'English 5.1', selected: true }, { id: 2, label: 'Japanese 2.0' }],
  subtitleTracks: [{ id: 0, label: 'Off' }, { id: 1, label: 'English', selected: true }, { id: 2, label: 'Deutsch' }], error: null
};

function filesFor(row: TorrentRow): FileEntry[] {
  if (row.hash === hash(1)) return [
    { index: 0, path: 'ubuntu-24.04.5-live-server-amd64.iso', size: row.size - 1035, progress: 0.64, priority: 'NORMAL' },
    { index: 1, path: 'SHA256SUMS', size: 202, progress: 1, priority: 'NORMAL' }, { index: 2, path: 'SHA256SUMS.gpg', size: 833, progress: 1, priority: 'NORMAL' }];
  return [{ index: 0, media: row.size > GiB ? 'video' : undefined, path: row.name + (row.size > GiB ? '.mkv' : '.iso'), size: row.size, progress: row.progress, priority: 'NORMAL' }];
}

export interface DemoState { rows: TorrentRow[]; settings: Settings; shares: Share[]; room: Room; player: PlayerState; priorities: Record<string, Record<number, string>>; pending: Record<string, boolean> }

/** A stand-in daemon. `connected` can be switched to show the "engine disconnected" state in screenshots and tests. */
export function demoTransport(opts: { locked?: boolean } = {}): Transport & { state: DemoState; connected: boolean; emit: (e: EngineEvent) => void } {
  const destinations = new Map<string, string>();
  const banned = new Set<string>();
  const dropped = new Set<string>();
  const visiblePeers = (hash: string) => peerRows.filter(p => !banned.has(p.ip!) && !dropped.has(hash + p.address));
  const state: DemoState = { rows: structuredClone(base), settings: structuredClone(settings), shares: structuredClone(shares), room: structuredClone(room), player: structuredClone(player), priorities: {}, pending: {} };
  const sentChats = new Map<string, string>();
  const handlers = new Set<(e: EngineEvent) => void>();
  const t = {
    state, connected: true,
    emit: (e: EngineEvent) => handlers.forEach((h) => h(e)),
    async fetch(url: string, init: RequestInit = {}): Promise<Response> {
      if (!t.connected) throw new TypeError('Failed to fetch');
      const path = new URL(url, 'http://demo.invalid').pathname;
      const method = (init.method ?? 'GET').toUpperCase();
      const body = init.body ? JSON.parse(String(init.body)) : {};
      if (opts.locked && !(init.headers as Record<string, string> | undefined)?.Authorization) return new Response('', { status: 401 });
      const ok = (data: unknown) => new Response(JSON.stringify({ success: true, data }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      const bad = (error: string, extra: object = {}) => new Response(JSON.stringify({ success: false, error, ...extra }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      const route = `${method} ${path}`;
      const m = (re: RegExp) => re.exec(path);
      const row = (h: string) => state.rows.find((r) => r.hash === h);

      if (route === 'GET /api/torrents') return ok(state.rows);
      if (route === 'POST /api/torrents') {
        const link = String(body.link ?? body.input ?? '');
        const h = (/btih:([0-9a-f]{40})/i.exec(link)?.[1] ?? hash(state.rows.length + 20)).toLowerCase();
        const name = decodeURIComponent((/dn=([^&]+)/.exec(link)?.[1] ?? 'New download').replace(/\+/g, ' '));
        destinations.set(h, String(body.outputDir || state.settings.downloadDirectory));
        state.rows.push({ hash: h, name, size: 1.4 * GiB, downloaded: 0, uploaded: 0, downloadRate: 0, uploadRate: 0, progress: 0, state: body.chooseFiles ? 'AWAITING_FILES' : 'DOWNLOADING', peers: 0, queuePosition: state.rows.length + 1 });
        return ok({ hash: h, status: 'added' });
      }
      if (route === 'GET /api/stats') {
        const down = state.rows.reduce((s, r) => s + r.downloadRate, 0), up = state.rows.reduce((s, r) => s + r.uploadRate, 0);
        const stats: Stats = { totalTorrents: state.rows.length, activeTorrents: state.rows.filter((r) => r.state === 'DOWNLOADING').length, seedingTorrents: state.rows.filter((r) => r.state === 'COMPLETED').length, totalDownloaded: 41.2 * GiB, totalUploaded: 34.6 * GiB, downloadRate: down, uploadRate: up, totalPeers: state.rows.reduce((s, r) => s + r.peers, 0), shareRatio: 0.84, uptime: 3 * 3600_000, memoryUsed: 180 * MiB, memoryMax: 1024 * MiB, freeSpace: 412 * GiB };
        return ok(stats);
      }
      if (route === 'POST /api/torrents/pause-all') { state.rows.forEach((r) => { if (r.state === 'DOWNLOADING' || r.state === 'COMPLETED') { r.state = 'STOPPED'; r.downloadRate = r.uploadRate = 0; } }); return ok({ paused: state.rows.length }); }
      if (route === 'POST /api/torrents/resume-all') { state.rows.forEach((r) => { if (r.state === 'STOPPED') r.state = r.progress >= 1 ? 'COMPLETED' : 'DOWNLOADING'; }); return ok({ resumed: state.rows.length }); }
      let g: RegExpExecArray | null;
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})$/i))) {
        const r = row(g[1].toLowerCase());
        if (!r) return bad('Torrent not found');
        if (method === 'DELETE') { state.rows = state.rows.filter((x) => x !== r); return ok({ hash: r.hash, status: 'removed' }); }
        const total = Math.max(1, Math.round(r.size / MiB / (r.size > 8 * GiB ? 8 : 1)));
        const cells = Math.min(total, 180);
        const detail: Detail = {
          awaitingFiles: r.state === 'AWAITING_FILES',
          contentDirectory: destinations.get(r.hash) ?? String(state.settings.downloadDirectory),
          hash: r.hash, name: r.name, running: r.state === 'DOWNLOADING', complete: r.progress >= 1,
          files: filesFor(r).map((f) => ({ ...f, priority: (state.priorities[r.hash]?.[f.index] as FileEntry['priority']) ?? f.priority })),
          trackers: [
            { url: 'udp://tracker.example.org:6969/announce', state: 'OK', seeders: 412, leechers: 38, peers: 50, announces: 14, message: null },
            { url: 'https://tracker2.example.org/announce', state: 'OK', seeders: 220, leechers: 12, peers: 31, announces: 9, message: null },
            { url: 'udp://old.example.net:1337/announce', state: 'FAILED', seeders: 0, leechers: 0, peers: 0, announces: 3, message: 'No answer within 15 s' }
          ],
          pieces: { total: cells, completed: Math.round(cells * r.progress), bitfield: bitfield(cells, r.progress) }
        };
        return ok(detail);
      }
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/(start|stop)$/i))) { const r = row(g[1].toLowerCase()); if (!r) return bad('Torrent not found'); r.state = g[2] === 'stop' ? 'STOPPED' : r.progress >= 1 ? 'COMPLETED' : 'DOWNLOADING'; if (g[2] === 'stop') r.downloadRate = r.uploadRate = 0; return ok({ hash: r.hash, status: g[2] }); }
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/peers(?:\/(ban|disconnect))?$/i))) {
        const peers = visiblePeers(g[1]);
        if (method === 'GET') return ok({ hash: g[1], count: peers.length, peers });
        if (g[2] === 'ban') {
          banned.add(body.ip);
          return ok({ saved: true, closed: peers.filter(p => p.ip === body.ip).length });
        }
        const peer = peers.find(p => p.ip === body.ip && p.port === body.port);
        if (peer) dropped.add(g[1] + peer.address);
        return ok({ disconnected: !!peer });
      }
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/reveal$/i))) return ok({ path: String(state.settings.downloadDirectory) });
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/files\/confirm$/i))) {
        const r = row(g[1].toLowerCase());
        if (!r) return bad('Torrent not found');
        if (body.priorities) {
          const levels = ['SKIP', 'LOW', 'NORMAL', 'HIGH'];
          state.priorities[r.hash] = Object.fromEntries(Array.from(String(body.priorities), (v, i) => [i, levels[Number(v)]]));
        }
        r.state = 'DOWNLOADING';
        return ok({ hash: g[1], status: 'confirmed' });
      }
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/files\/(\d+)$/i)) && method === 'PUT') { (state.priorities[g[1].toLowerCase()] ??= {})[Number(g[2])] = body.priority; return ok({ index: Number(g[2]), priority: body.priority }); }
      if ((g = m(/^\/api\/torrents\/([0-9a-f]{40})\/queue$/i))) return ok({ hash: g[1], queue: state.rows.map((r) => r.hash) });
      if (route === 'GET /api/settings') return ok(state.settings);
      if (route === 'PUT /api/settings') {
        const expected = body.expected;
        delete body.expected;
        if (expected && Object.keys(body).some(k => expected[k] !== state.settings[k] && body[k] !== state.settings[k])) {
          return bad('An edited setting changed elsewhere. Revert to load the latest settings before editing again.');
        }
        const errors: Record<string, string> = {};
        for (const [k, v] of Object.entries(body)) { if (!(k in state.settings)) return bad(`Unknown setting: ${k}`); if ((k === 'port' || k === 'dhtPort' || k === 'streamPort') && !(Number(v) >= 1 && Number(v) <= 65535)) errors[k] = 'Use a port from 1 to 65535'; }
        if (Object.keys(errors).length) return bad('Some settings are invalid', { errors });
        Object.assign(state.settings, body);
        return ok({ ok: true, message: 'Settings saved' });
      }
      if (route === 'GET /api/network' || route === 'POST /api/network/check') return ok(network);
      if (route === 'GET /api/shares') return ok(state.shares);
      if (route === 'POST /api/shares') { const s: Share = { ...state.shares[0], id: hash(state.shares.length + 40).replace(/[0-9]/g, 'a'), name: String(body.path ?? 'share').split(/[\\/]/).pop() ?? 'share', path: String(body.path), private: !!body.private, peers: [], uploadRate: 0, totalUploaded: 0, copiesDistributed: 0, finishedCount: 0, status: 'SHARING' }; state.shares.push(s); return ok(s); }
      if ((g = m(/^\/api\/shares\/([a-z0-9]+)(?:\/(pause|resume|terms))?$/))) {
        const s = state.shares.find((x) => x.id === g![1]);
        if (!s) return bad('No such share');
        if (method === 'DELETE') { state.shares = state.shares.filter((x) => x !== s); return ok({ removed: s.id }); }
        if (g[2] === 'pause') s.status = 'PAUSED'; else if (g[2] === 'resume') s.status = 'SHARING';
        else if (g[2] === 'terms') { s.expiresAt = body.expiresAt ?? null; s.maxCopies = body.maxCopies ?? 0; }
        return ok(s);
      }
      if (route === 'GET /api/rooms') return ok([state.room]);
      if (route === 'GET /api/rooms/hosting') return ok({ relay: 'relay.example.net', relayConnected: true, localAddress: '192.168.1.20', localProblem: null });
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)\/videos$/))) return ok({ videos: [
        { path: 'D:\\Downloads\\PeerNexus\\Big Buck Bunny (2008) 1080p.mkv', name: 'Big Buck Bunny (2008) 1080p.mkv', folder: 'PeerNexus', size: 884 * MiB, finished: true },
        { path: 'D:\\Downloads\\PeerNexus\\Sintel (2010) 4K.mkv', name: 'Sintel (2010) 4K.mkv', folder: 'PeerNexus', size: 1.97 * GiB, finished: false }] });
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)\/code$/))) {
        state.room.code = method === 'DELETE' ? null : 'K7QF-2MXA-7TRC@relay.example.net';
        state.room.codeExpiresAt = state.room.code ? Date.now() + 600_000 : null;
        return ok(state.room);
      }
      if (route === 'POST /api/rooms' || route === 'POST /api/rooms/join') return ok(state.room);
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)$/))) return method === 'DELETE' ? ok({ left: true }) : ok(state.room);
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)\/say$/))) {
        const key = g[1] + '/' + body.messageId;
        if (body.messageId && sentChats.has(key)) return sentChats.get(key) === body.text ? ok({ sent: true }) : bad('Message ID already used');
        if (body.messageId) sentChats.set(key, body.text);
        if (sentChats.size > 512) sentChats.delete(sentChats.keys().next().value!);
        state.room.messages.push({ room: g[1], event: 'chat', from: 'You', nodeId: 'n1', text: String(body.text), at: Date.now() });
        return ok({ sent: true });
      }
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)\/react$/))) return ok({ sent: true });
      if ((g = m(/^\/api\/rooms\/([a-z0-9]+)\/watch(?:\/(\w+))?$/))) return ok({ state: 'playing', positionMs: 372_000, speed: 1, synced: true, clockOffsetMs: 12, policy: 'host', hash: hash(4), file: 0 });
      if (route === 'GET /api/player') return ok(state.player);
      if ((g = m(/^\/api\/player\/(\w+)$/))) {
        if (g[1] === 'pause') state.player.state = 'paused'; else if (g[1] === 'resume') state.player.state = 'playing'; else if (g[1] === 'stop') state.player.state = 'idle';
        else if (g[1] === 'seek') state.player.positionMs = Number(body.positionMs);
        return ok(state.player);
      }
      if (route === 'GET /api/diagnostics' || route === 'GET /api/metrics') return ok({});
      return bad('Not found');
    },
    socket(_url: string, on: { open: () => void; message: (e: EngineEvent) => void; close: () => void }) {
      // like the real stream: it does not open while the engine is away
      queueMicrotask(() => (t.connected ? on.open() : on.close()));
      handlers.add(on.message);
      return () => { handlers.delete(on.message); };
    }
  };
  return t;
}

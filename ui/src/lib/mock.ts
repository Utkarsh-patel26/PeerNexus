/** Made-up figures for the static mockups: the real engine is not connected yet. Only legal, public torrents are named. */
export interface MockTorrent {
  id: string; name: string; size: string; progress: number; status: 'downloading' | 'seeding' | 'paused' | 'checking';
  down: string; up: string; peers: number; seeds: number; eta: string; ratio: string;
}

export const torrents: MockTorrent[] = [
  { id: 'a1', name: 'ubuntu-24.04.5-live-server-amd64.iso', size: '3.80 GB', progress: 0.64, status: 'downloading', down: '9.8 MB/s', up: '412 KB/s', peers: 57, seeds: 41, eta: '2 min', ratio: '0.11' },
  { id: 'b2', name: 'debian-12.8.0-amd64-netinst.iso', size: '632 MB', progress: 1, status: 'seeding', down: '0 B/s', up: '1.2 MB/s', peers: 18, seeds: 0, eta: '—', ratio: '2.41' },
  { id: 'c3', name: 'Fedora-Workstation-Live-x86_64-41.iso', size: '2.28 GB', progress: 0.27, status: 'downloading', down: '3.1 MB/s', up: '88 KB/s', peers: 23, seeds: 19, eta: '9 min', ratio: '0.02' },
  { id: 'd4', name: 'Big Buck Bunny (2008) 1080p', size: '884 MB', progress: 1, status: 'seeding', down: '0 B/s', up: '640 KB/s', peers: 9, seeds: 0, eta: '—', ratio: '1.07' },
  { id: 'e5', name: 'archlinux-2025.01.01-x86_64.iso', size: '1.19 GB', progress: 0.82, status: 'paused', down: '0 B/s', up: '0 B/s', peers: 0, seeds: 0, eta: '—', ratio: '0.00' },
  { id: 'g7', name: 'Public.Domain.Film.Collection.1080p.Remastered.Edition.With.Extras.Disc.One.Of.Three.Restored.Subtitles.Multi', size: '14.6 GB', progress: 0.12, status: 'downloading', down: '1.4 MB/s', up: '0 B/s', peers: 12, seeds: 9, eta: '2h 10m', ratio: '0.00' },
  { id: 'f6', name: 'Sintel (2010) 4K', size: '1.97 GB', progress: 0.05, status: 'checking', down: '0 B/s', up: '0 B/s', peers: 0, seeds: 0, eta: '—', ratio: '0.00' }
];

export const speedHistory = {
  down: [1.2, 2.4, 4.8, 7.1, 9.0, 9.6, 9.8, 9.7, 9.9, 9.5, 9.8, 9.9, 9.7, 9.8, 9.6, 9.9, 9.8, 9.7, 9.9, 9.8],
  up: [0.1, 0.1, 0.2, 0.3, 0.3, 0.4, 0.4, 0.5, 0.4, 0.4, 0.5, 0.4, 0.4, 0.5, 0.4, 0.4, 0.5, 0.4, 0.4, 0.4]
};

export const files = [
  { path: 'ubuntu-24.04.5-live-server-amd64.iso', size: '3.80 GB', progress: 0.64, priority: 'Normal' },
  { path: 'SHA256SUMS', size: '202 B', progress: 1, priority: 'Normal' },
  { path: 'SHA256SUMS.gpg', size: '833 B', progress: 1, priority: 'Normal' }
];

export const peers = [
  { address: '185.125.190.58:51413', client: 'qBittorrent 4.6', flags: 'U D E', progress: 1, down: '1.4 MB/s', up: '0 B/s', via: 'TCP' },
  { address: '91.189.91.38:6881', client: 'Transmission 4.0', flags: 'U D', progress: 1, down: '980 KB/s', up: '12 KB/s', via: 'TCP' },
  { address: '203.0.113.17:51000', client: 'PeerNexus 1.0', flags: 'U D E', progress: 0.93, down: '740 KB/s', up: '210 KB/s', via: 'uTP' },
  { address: '198.51.100.4:6889', client: 'libtorrent 2.0', flags: 'u d', progress: 0.41, down: '0 B/s', up: '96 KB/s', via: 'TCP' },
  { address: '[2001:db8::7]:6881', client: 'Deluge 2.1', flags: 'U D E', progress: 1, down: '560 KB/s', up: '0 B/s', via: 'TCP' }
];

/** A piece map: 0 missing, 1 downloading, 2 complete. Deterministic, so the screenshots do not change. */
export function pieceMap(count = 240, progress = 0.64): number[] {
  const cells: number[] = [];
  for (let i = 0; i < count; i++) {
    const position = i / count;
    const noise = ((i * 7919) % 97) / 97;
    cells.push(position < progress - 0.04 ? 2 : position < progress + 0.03 ? (noise > 0.45 ? 1 : 2) : noise > 0.93 ? 2 : 0);
  }
  return cells;
}

export const recipients = [
  { name: 'Mika (laptop)', state: 'downloading', progress: 0.72, since: '3 min ago' },
  { name: 'Anonymous link', state: 'waiting', progress: 0, since: 'not opened yet' },
  { name: 'Jonas (phone)', state: 'done', progress: 1, since: 'yesterday' }
];

export const chat = [
  { who: 'Mika', me: false, text: 'ready when you are', at: '21:02' },
  { who: 'You', me: true, text: 'starting in 10 seconds, I paused at 00:00', at: '21:02' },
  { who: 'Jonas', me: false, text: 'phone is a bit behind, 0.2 s', at: '21:03' },
  { who: 'Mika', me: false, text: 'fine here', at: '21:03' },
  { who: 'You', me: true, text: 'resyncing everyone now', at: '21:03' }
];

export const tiles = [
  { name: 'You (host)', initials: 'YO', offset: '0 ms', state: 'in sync' },
  { name: 'Mika', initials: 'MI', offset: '+38 ms', state: 'in sync' },
  { name: 'Jonas (phone)', initials: 'JO', offset: '+190 ms', state: 'catching up' },
  { name: 'Aiko', initials: 'AI', offset: '-62 ms', state: 'in sync' }
];

export const checks = [
  { name: 'Listening port 6881', detail: 'reachable from outside (TCP and uTP)', state: 'ok' },
  { name: 'NAT', detail: 'port mapping worked through your router (UPnP)', state: 'ok' },
  { name: 'DHT', detail: '312 nodes in the routing table, last lookup 0.9 s', state: 'ok' },
  { name: 'Trackers', detail: '5 of 6 answered in under 2 s; one timed out', state: 'warn' },
  { name: 'Encryption', detail: '92% of peers use an encrypted connection', state: 'ok' },
  { name: 'Disk', detail: 'writes 410 MB/s, 412 GB free on D:', state: 'ok' },
  { name: 'Relay', detail: 'none set: a share needs a direct connection', state: 'warn' }
];

export const filesAdd = [
  { path: 'ubuntu-24.04.5-live-server-amd64.iso', size: '3.80 GB', on: true },
  { path: 'SHA256SUMS', size: '202 B', on: true },
  { path: 'SHA256SUMS.gpg', size: '833 B', on: true },
  { path: 'extras/README.txt', size: '4 KB', on: false },
  { path: 'extras/screenshots/installer-01.png', size: '1.2 MB', on: false }
];

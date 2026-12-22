import type { TorrentRow } from './engine/types';

function sameRow(a: TorrentRow, b: TorrentRow) {
  return a.hash === b.hash && a.state === b.state && a.progress === b.progress &&
    a.downloadRate === b.downloadRate && a.uploadRate === b.uploadRate && a.peers === b.peers &&
    a.downloaded === b.downloaded && a.uploaded === b.uploaded && a.queuePosition === b.queuePosition &&
    a.size === b.size && a.name === b.name && a.error === b.error && a.metadataStatus === b.metadataStatus;
}

/** Reuse unchanged rows in a fresh API response. The usual case keeps the same queue order. */
export function queueSnapshot(previous: TorrentRow[], incoming: TorrentRow[]): TorrentRow[] {
  let changed = previous.length !== incoming.length;
  let byHash: Map<string, TorrentRow> | undefined;
  for (let i = 0; i < incoming.length; i++) {
    const row = incoming[i];
    let old: TorrentRow | undefined = previous[i];
    if (old?.hash !== row.hash) {
      changed = true;
      byHash ??= new Map(previous.map(item => [item.hash, item]));
      old = byHash.get(row.hash);
    }
    if (old && sameRow(old, row)) incoming[i] = old;
    else changed = true;
  }
  return changed ? incoming : previous;
}

/** A burst of events during one read needs one fresh snapshot after it finishes. */
export function serialRefresh(load: () => Promise<void>): () => Promise<void> {
  let active: Promise<void> | undefined;
  let pending = false;
  async function run() {
    try {
      do {
        pending = false;
        await load();
      } while (pending);
    } finally {
      active = undefined;
    }
  }
  return () => {
    if (active) pending = true;
    else active = run();
    return active;
  };
}

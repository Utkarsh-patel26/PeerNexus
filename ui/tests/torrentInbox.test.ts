import { expect, test } from 'vitest';
import { TorrentInbox } from '../src/lib/torrentInbox.svelte';

test('overlapping batches preserve order and compare bytes independently of names', async () => {
  const inbox = new TorrentInbox();
  const a = new File(['aa'], 'a.torrent');
  const b = new File(['bb'], 'a.torrent');
  const copy = new File(['aa'], 'copy.TORRENT');
  await Promise.all([inbox.add([a, b]), inbox.add([copy])]);
  expect(inbox.files).toHaveLength(2);
  expect(inbox.files[0]).toBe(a);
  expect(inbox.files[1]).toBe(b);
  expect(inbox.issues).toEqual(['copy.TORRENT duplicates a.torrent in the queue']);
  inbox.remove(a);
  await inbox.add([copy]);
  expect(inbox.files[0]).toBe(b);
  expect(inbox.files[1]).toBe(copy);
  expect(inbox.checking).toBe(0);
});

test('bad items do not block good files or advance an unrelated selection', async () => {
  const inbox = new TorrentInbox();
  const good = new File(['ok'], 'ok.torrent');
  await inbox.add([new File([], 'empty.torrent'), new File(['hi'], 'other.txt'),
    new File([new Uint8Array(4194305)], 'large.torrent'), good]);
  expect(inbox.issues).toHaveLength(3);
  expect(inbox.files).toEqual([good]);
  inbox.continueAfter = 'first';
  expect(inbox.advance('other')).toBe(false);
  expect(inbox.advance('first')).toBe(true);
  expect(inbox.advance('first')).toBe(false);
});

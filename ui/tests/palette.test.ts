import { describe, expect, it } from 'vitest';
import { rank, type Command } from '../src/lib/palette';

const cmds: Command[] = [
  { id: 'go-dashboard', label: 'Go to Dashboard', group: 'Go' },
  { id: 'go-shares', label: 'Go to Shares', group: 'Go', keywords: 'upload send' },
  { id: 'theme-neon', label: 'Neon District', group: 'Theme' },
  { id: 'theme-sakura', label: 'Sakura Dusk', group: 'Theme' },
  { id: 'add', label: 'Add torrent or magnet link', group: 'Torrents' },
  { id: 'pause', label: 'Pause all downloads', group: 'Torrents' }
];

describe('command palette ranking', () => {
  it('shows everything for an empty query, in the given order', () => {
    expect(rank(cmds, '  ').map((c) => c.id)).toEqual(cmds.map((c) => c.id));
  });
  it('needs every word to match', () => {
    expect(rank(cmds, 'go shares').map((c) => c.id)).toEqual(['go-shares']);
    expect(rank(cmds, 'zzz')).toEqual([]);
  });
  it('puts a label that starts with the word before one that only contains it', () => {
    expect(rank(cmds, 'pa').map((c) => c.id)[0]).toBe('pause');
    expect(rank(cmds, 'theme n').map((c) => c.id)[0]).toBe('theme-neon');
  });
  it('finds a command by its keywords', () => {
    expect(rank(cmds, 'upload').map((c) => c.id)).toEqual(['go-shares']);
  });
  it('is not case sensitive', () => {
    expect(rank(cmds, 'MAGNET').map((c) => c.id)).toEqual(['add']);
  });
});

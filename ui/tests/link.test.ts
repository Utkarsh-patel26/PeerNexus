import { describe, expect, it } from 'vitest';
import { parseLink } from '../src/lib/link';

const HASH = '3a2f9c1111111111111111111111111111b8e1aa';

describe('incoming links', () => {
  it('reads a magnet link: hash, name, size and trackers', () => {
    const l = parseLink(`magnet:?xt=urn:btih:${HASH}&dn=Big+Buck+Bunny&xl=926941184&tr=${encodeURIComponent('udp://tracker.example.org:6969/announce')}&tr=${encodeURIComponent('https://t2.example.org/a')}`);
    expect(l).toMatchObject({ kind: 'magnet', hash: HASH, name: 'Big Buck Bunny', size: 926941184, trackers: 2 });
  });
  it('reads a magnet link without a name or size', () => {
    expect(parseLink(`magnet:?xt=urn:btih:${HASH}`)).toMatchObject({ kind: 'magnet', hash: HASH, name: null, size: null, trackers: 0 });
  });
  it('accepts a base32 hash and turns it into hex', () => {
    const l = parseLink('magnet:?xt=urn:btih:HIXZYEIRCEIRCEIRCEIRCEIRCEIRCEIR');
    expect(l?.kind).toBe('magnet');
    expect((l as { hash: string }).hash).toMatch(/^[0-9a-f]{40}$/);
  });
  it('reads a peernexus share link and counts the peer hints', () => {
    const l = parseLink('peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix#k=a1c9d4e07b2f&p=203.0.113.17:51000,198.51.100.9:51000');
    expect(l).toMatchObject({ kind: 'peernexus', id: '7r46ftl7js6hnqcokre3534jwfucgnix', peers: 2, encrypted: true });
  });
  it('reads a web address of a .torrent file', () => {
    expect(parseLink('https://releases.example.org/pub/x.iso.torrent')).toMatchObject({ kind: 'torrent-url', name: 'x.iso.torrent' });
  });
  it('rejects anything else, including a script', () => {
    expect(parseLink('hello')).toBeNull();
    expect(parseLink('javascript:alert(1)')).toBeNull();
    expect(parseLink('magnet:?dn=nohash')).toBeNull();
    expect(parseLink('https://example.org/page.html')).toBeNull();
  });
  it('trims, and finds a link inside pasted text', () => {
    expect(parseLink(`  magnet:?xt=urn:btih:${HASH}  \n`)?.kind).toBe('magnet');
    expect(parseLink(`Here you go: magnet:?xt=urn:btih:${HASH}&dn=x thanks`)?.kind).toBe('magnet');
  });
});

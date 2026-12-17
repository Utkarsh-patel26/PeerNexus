import { describe, expect, it } from 'vitest';
import { base32Decode, base32Encode, concat } from '../src/guest/bytes';
import { newIdentity, staticKeyOf } from '../src/guest/identity';
import { parseRoomLink } from '../src/guest/link';
import { Reassembler, packSignal } from '../src/guest/signal';
import { roomTag } from '../src/guest/room';
import { relaySocketUrl } from '../src/guest/relay';

const bytes = (n: number, from = 0) => Uint8Array.from({ length: n }, (_, i) => (i + from) & 255);

describe('base32 (the form of ids and keys in links)', () => {
  it('round-trips every length', () => { for (let n = 0; n < 40; n++) expect(base32Decode(base32Encode(bytes(n)))).toEqual(bytes(n)); });
  it('is the lower case RFC 4648 alphabet without padding', () => { expect(base32Encode(new TextEncoder().encode('foobar'))).toBe('mzxw6ytboi'); });
  it('refuses a character outside the alphabet', () => { expect(() => base32Decode('abc1')).toThrow(); });
});

describe('room links', () => {
  const id = base32Encode(bytes(16)), host = base32Encode(bytes(32, 7)), key = base32Encode(bytes(32, 99));
  it('reads the https form the engine writes', () => {
    const link = parseRoomLink(`https://relay.example.org/r/${id}#n=${host}&r=https%3A%2F%2Frelay.example.org&k=${key}&dn=Movie%20night`);
    expect(link.roomId).toEqual(bytes(16)); expect(link.host).toEqual(bytes(32, 7)); expect(link.key).toEqual(bytes(32, 99));
    expect(link.relays).toEqual(['https://relay.example.org']); expect(link.name).toBe('Movie night'); expect(link.idText).toBe(id);
  });
  it('uses the page\'s own relay when the link names none', () => {
    expect(parseRoomLink(`https://relay.example.org/r/${id}#n=${host}&k=${key}`).relays).toEqual(['https://relay.example.org']);
  });
  it('says what is wrong with a link that was cut', () => {
    expect(() => parseRoomLink(`https://relay.example.org/r/${id}`)).toThrow(/no host/);
    expect(() => parseRoomLink(`https://relay.example.org/r/${id}#n=${host}`)).toThrow(/no room key/);
    expect(() => parseRoomLink(`https://relay.example.org/x/${id}#n=${host}&k=${key}`)).toThrow(/not a room link/);
    expect(() => parseRoomLink(`https://relay.example.org/r/${id}#n=abc&k=${key}`)).toThrow(/wrong length/);
  });
});

describe('the guest\'s identity', () => {
  it('has a node id whose static key is the one it handshakes with', () => {
    const me = newIdentity();
    expect(me.nodeId).toHaveLength(32);
    expect(staticKeyOf(me.nodeId)).toEqual(me.pub); // the host derives this from the node id; both must agree
  });
  it('is new every time', () => { expect(newIdentity().nodeId).not.toEqual(newIdentity().nodeId); });
});

describe('what a room tag and a relay address look like', () => {
  it('starts with the room marker and is 32 bytes', () => {
    const tag = roomTag(bytes(16));
    expect(tag).toHaveLength(32); expect(new TextDecoder().decode(tag.slice(0, 8))).toBe('PNXROOM1');
  });
  it('turns the page\'s address into the relay\'s WebSocket', () => {
    expect(relaySocketUrl('https://relay.example.org')).toBe('wss://relay.example.org/relay');
    expect(relaySocketUrl('http://127.0.0.1:19692')).toBe('ws://127.0.0.1:19692/relay');
    expect(relaySocketUrl('https://example.org/relay/')).toBe('wss://example.org/relay');
  });
});

describe('call signals in the room', () => {
  it('are cut into pieces that fit a message and put together in any order', () => {
    const data = JSON.stringify({ k: 'desc', sdp: 'v=0\r\n'.repeat(1200) });
    const pieces = packSignal('*', data, 7);
    expect(pieces.length).toBeGreaterThan(2);
    for (const p of pieces) expect(p.length).toBeLessThanOrEqual(4000);
    const r = new Reassembler();
    let whole = null;
    for (const p of [...pieces].reverse()) whole = r.accept('someone', p) ?? whole;
    expect(whole).toEqual({ to: '*', data });
  });
  it('ignore a piece that makes no sense', () => {
    const r = new Reassembler();
    expect(r.accept('x', new TextEncoder().encode('not json'))).toBeNull();
    expect(r.accept('x', new TextEncoder().encode(JSON.stringify({ t: '*', i: 1, p: 5, n: 2, d: 'x' })))).toBeNull();
  });
  it('are kept apart by sender', () => {
    const r = new Reassembler();
    const [a0, a1] = packSignal('*', 'a'.repeat(2000), 1);
    const [b0, b1] = packSignal('*', 'b'.repeat(2000), 1);
    expect(r.accept('A', a0)).toBeNull(); expect(r.accept('B', b0)).toBeNull();
    expect(r.accept('B', b1)?.data).toBe('b'.repeat(2000)); expect(r.accept('A', a1)?.data).toBe('a'.repeat(2000));
  });
});

describe('bytes', () => { it('concat joins', () => { expect(concat(Uint8Array.of(1), Uint8Array.of(2, 3))).toEqual(Uint8Array.of(1, 2, 3)); }); });

import { base32Decode } from './bytes';

export interface RoomLink {
  roomId: Uint8Array;
  idText: string;
  host: Uint8Array;
  key: Uint8Array;
  relays: string[];
  name: string | null;
}

/** Parse the https form of a room link: https://relay/r/<id>#n=<host>&k=<key>&r=<relay>... (everything after # stays in the browser). */
export function parseRoomLink(href: string): RoomLink {
  const url = new URL(href);
  const match = /^\/r\/([a-z2-7]+)\/?$/i.exec(url.pathname);
  if (!match) throw new Error('This is not a room link (expected /r/<room>).');
  const params = new URLSearchParams(url.hash.replace(/^#/, ''));
  const decode = (value: string | null, length: number, what: string): Uint8Array => {
    if (!value) throw new Error(`The link has no ${what}; copy it whole, including the part after #.`);
    let bytes: Uint8Array;
    try { bytes = base32Decode(value); } catch { throw new Error(`The ${what} in the link is damaged.`); }
    if (bytes.length !== length) throw new Error(`The ${what} in the link has the wrong length.`);
    return bytes;
  };
  const relays = params.getAll('r').filter((r) => /^https?:\/\//i.test(r));
  if (!relays.length) relays.push(url.origin); // the page's own relay
  return {
    roomId: decode(match[1], 16, 'room id'), idText: match[1].toLowerCase(),
    host: decode(params.get('n'), 32, 'host'), key: decode(params.get('k'), 32, 'room key'),
    relays, name: params.get('dn')
  };
}

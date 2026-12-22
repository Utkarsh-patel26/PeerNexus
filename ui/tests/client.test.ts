import { describe, expect, it, vi } from 'vitest';
import { ApiError, backoffMs, Client, type Transport } from '../src/lib/engine/client';
import type { Connection, EngineEvent } from '../src/lib/engine/types';

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** A transport the test steers: answers from a queue, and lets the test open and close the "socket". */
function fake() {
  const calls: { url: string; init?: RequestInit }[] = [];
  const answers: (Response | Error)[] = [];
  let sock: { open: () => void; message: (e: EngineEvent) => void; close: () => void } | null = null;
  let sockets = 0;
  const protocols: string[][] = [];
  const transport: Transport = {
    async fetch(url, init) {
      calls.push({ url, init });
      const a = answers.shift();
      if (a instanceof Error) throw a;
      return a ?? json({ success: true, data: null });
    },
    socket(_url, on, offered) { sock = on; sockets++; protocols.push(offered ?? []); return () => { sock = null; }; }
  };
  const timers: { fn: () => void; ms: number }[] = [];
  const clock = {
    set: ((fn: () => void, ms: number) => { timers.push({ fn, ms }); return timers.length; }) as unknown as typeof setTimeout,
    clear: (() => {}) as unknown as typeof clearTimeout
  };
  return { transport, calls, answers, timers, clock, socket: () => sock!, sockets: () => sockets, protocols };
}

describe('engine client', () => {
  it('reports the remaining delay after a hidden interval and clears it on manual retry', () => {
    const clock = vi.spyOn(performance, 'now').mockReturnValue(100);
    try {
      const f = fake();
      const c = new Client({ wsUrl: 'ws://x/', transport: f.transport, timers: f.clock });
      c.connect();
      c.attempt = 4;
      f.socket().close();
      expect(c.nextRetryIn).toBe(8);
      clock.mockReturnValue(6250);
      expect(c.nextRetryIn).toBe(2);
      c.retryNow();
      expect(c.nextRetryIn).toBe(0);
      f.socket().close();
      c.close();
      expect(c.nextRetryIn).toBe(0);
    } finally {
      clock.mockRestore();
    }
  });

  it('unwraps the data of a successful answer and sends the path as given', async () => {
    const f = fake();
    f.answers.push(json({ success: true, data: { totalTorrents: 3 } }));
    const c = new Client({ base: 'http://127.0.0.1:8080/', transport: f.transport });
    expect(await c.get('/api/stats')).toEqual({ totalTorrents: 3 });
    expect(f.calls[0].url).toBe('http://127.0.0.1:8080/api/stats');
    expect(c.connection).toBe('online');
  });

  it('throws the daemon\'s message, and which settings were invalid', async () => {
    const f = fake();
    f.answers.push(json({ success: false, error: 'Some settings are invalid', errors: { port: 'Use 1 to 65535' } }, 200));
    const c = new Client({ transport: f.transport });
    const err = (await c.put('/api/settings', { port: '0' }).catch((e) => e)) as ApiError;
    expect(err).toBeInstanceOf(ApiError);
    expect(err.message).toBe('Some settings are invalid');
    expect(err.fields).toEqual({ port: 'Use 1 to 65535' });
  });

  it('sends HTTP Basic only once a password is set, never the password in the URL', async () => {
    const f = fake();
    const c = new Client({ transport: f.transport });
    await c.get('/api/stats');
    expect((f.calls[0].init!.headers as Record<string, string>).Authorization).toBeUndefined();
    c.setPassword('s3cret');
    await c.get('/api/stats');
    expect((f.calls[1].init!.headers as Record<string, string>).Authorization).toBe(`Basic ${btoa('admin:s3cret')}`);
    expect(f.calls[1].url).not.toContain('s3cret');
  });

  it('a 401 locks the connection and asks for a password; setting one unlocks it', async () => {
    const f = fake();
    f.answers.push(new Response('', { status: 401 }));
    const c = new Client({ transport: f.transport });
    const seen: Connection[] = [];
    c.onConnection((s) => seen.push(s));
    await expect(c.get('/api/stats')).rejects.toMatchObject({ status: 401 });
    expect(c.connection).toBe('locked');
    c.setPassword('x');
    expect(c.connection).toBe('connecting');
    expect(seen).toEqual(['locked', 'connecting']);
  });

  it('keeps the unlock form on a late stream close and resumes events after HTTP accepts the password', async () => {
    const f = fake();
    const c = new Client({ wsUrl: 'ws://x:8081/', transport: f.transport, timers: f.clock });
    c.connect();
    const rejected = f.socket();
    f.answers.push(new Response('', { status: 401 }), new Response('', { status: 401 }));
    await expect(c.get('/api/stats')).rejects.toMatchObject({ status: 401 });
    rejected.close();
    expect(c.connection).toBe('locked');
    expect(f.timers).toHaveLength(0);
    c.setPassword('wrong');
    await expect(c.get('/api/stats')).rejects.toMatchObject({ status: 401 });
    expect(c.connection).toBe('locked');
    expect(f.sockets()).toBe(1);
    c.setPassword('accepted');
    await Promise.all([c.get('/api/stats'), c.get('/api/torrents')]);
    expect(f.sockets()).toBe(2);
    expect(f.protocols[1]).toHaveLength(1);
    expect(c.connection).toBe('online');
  });

  it('ignores a delayed refusal from an earlier unlock attempt', async () => {
    const f = fake();
    const c = new Client({ transport: f.transport });
    f.answers.push(new Response('', { status: 401 }));
    const pending = c.get('/api/stats');
    c.setPassword('next');
    await expect(pending).rejects.toMatchObject({ status: 401 });
    expect(c.connection).toBe('connecting');
  });

  it('an unreachable engine means "reconnecting", and the next good answer means "online"', async () => {
    const f = fake();
    f.answers.push(new TypeError('Failed to fetch'));
    const c = new Client({ transport: f.transport });
    await expect(c.get('/api/stats')).rejects.toMatchObject({ status: 0 });
    expect(c.connection).toBe('reconnecting');
    await c.get('/api/stats');
    expect(c.connection).toBe('online');
  });

  it('the wait before each new try grows and stops at 8 s', () => {
    expect([0, 1, 2, 3, 4, 5, 9].map(backoffMs)).toEqual([500, 1000, 2000, 4000, 8000, 8000, 8000]);
  });

  it('reopens the stream after it ends, waiting longer each time, and resets once it works', () => {
    const f = fake();
    const c = new Client({ wsUrl: 'ws://x:8081/', transport: f.transport, timers: f.clock });
    c.connect();
    f.socket().open();
    expect(c.connection).toBe('online');
    f.socket().close();
    expect(c.connection).toBe('reconnecting');
    expect(f.timers.at(-1)!.ms).toBe(500);
    f.timers.at(-1)!.fn();
    expect(f.sockets()).toBe(2);
    f.socket().close();
    expect(f.timers.at(-1)!.ms).toBe(1000);
    f.timers.at(-1)!.fn();
    f.socket().open();
    expect(c.connection).toBe('online');
    f.socket().close();
    expect(f.timers.at(-1)!.ms).toBe(500);
  });

  it('sends the password to the event stream as a sub-protocol, since a page cannot add a header to a WebSocket', () => {
    const f = fake();
    const c = new Client({ wsUrl: 'ws://x:8081/', transport: f.transport, timers: f.clock });
    c.connect();
    expect(f.protocols[0]).toEqual([]);
    c.close();
    c.setPassword('p/w?é');
    c.connect();
    // admin:p/w?é in base64url, no padding
    const bytes = new TextEncoder().encode('admin:p/w?é');
    const expected = btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    expect(f.protocols[1]).toEqual(['pn-basic.' + expected]);
  });

  it('passes frames to listeners and stops trying after close()', () => {
    const f = fake();
    const c = new Client({ wsUrl: 'ws://x:8081/', transport: f.transport, timers: f.clock });
    const got: EngineEvent[] = [];
    c.onEvent((e) => got.push(e));
    c.connect();
    f.socket().message({ type: 'dht', nodes: 3, queriesPerSecond: 1, peers: 2 });
    expect(got).toHaveLength(1);
    const sock = f.socket();
    c.close();
    sock?.close?.();
    expect(f.timers).toHaveLength(0);
  });
});

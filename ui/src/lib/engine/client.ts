import type { Connection, EngineEvent } from './types';

/** An error the daemon reported (`success: false`) or a failed request. `fields` names invalid settings, when it said which. */
export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly fields: Record<string, string> = {}) { super(message); }
}

export interface Transport {
  fetch: (url: string, init?: RequestInit) => Promise<Response>;
  /** Open the event stream; returns a function that closes it. `onClose` runs when the stream ends for any reason. */
  socket: (url: string, on: { open: () => void; message: (e: EngineEvent) => void; close: () => void }, protocols?: string[]) => () => void;
}

export const browserTransport: Transport = {
  fetch: (url, init) => fetch(url, init),
  socket(url, on, protocols) {
    const ws = protocols?.length ? new WebSocket(url, protocols) : new WebSocket(url);
    ws.onopen = () => on.open();
    ws.onmessage = (m) => { try { on.message(JSON.parse(String(m.data))); } catch { /* a frame that is not JSON is ignored */ } };
    ws.onclose = () => on.close();
    ws.onerror = () => ws.close();
    return () => { ws.onclose = null; ws.close(); };
  }
};

/** Wait before the next attempt: 0.5 s, 1 s, 2 s, 4 s, then every 8 s. */
export const backoffMs = (attempt: number): number => Math.min(8000, 500 * 2 ** Math.max(0, attempt));

export interface ClientOptions { base?: string; wsUrl?: string; transport?: Transport; timers?: { set: typeof setTimeout; clear: typeof clearTimeout } }

export class Client {
  connection: Connection = 'connecting';
  attempt = 0;
  /** Seconds until the next try, for the "reconnecting" banner. */
  private listeners = new Set<(c: Connection) => void>();
  private events = new Set<(e: EngineEvent) => void>();
  private auth: string | null = null;
  /** What the event stream sends in place of a header: `pn-basic.` and user:password in base64url (UTF-8). */
  private streamToken: string | null = null;
  private closeSocket: (() => void) | null = null;
  private retry: ReturnType<typeof setTimeout> | null = null;
  private stopped = true;
  readonly base: string;
  readonly wsUrl: string | null;
  private readonly transport: Transport;
  private readonly timers: { set: typeof setTimeout; clear: typeof clearTimeout };

  constructor(opts: ClientOptions = {}) {
    this.base = (opts.base ?? '').replace(/\/$/, '');
    this.wsUrl = opts.wsUrl ?? null;
    this.transport = opts.transport ?? browserTransport;
    this.timers = opts.timers ?? { set: setTimeout.bind(globalThis) as typeof setTimeout, clear: clearTimeout.bind(globalThis) as typeof clearTimeout };
  }

  onConnection(fn: (c: Connection) => void): () => void { this.listeners.add(fn); return () => this.listeners.delete(fn); }
  onEvent(fn: (e: EngineEvent) => void): () => void { this.events.add(fn); return () => this.events.delete(fn); }

  private set(c: Connection) {
    if (this.connection === c) return;
    this.connection = c;
    for (const fn of this.listeners) fn(c);
  }

  /** Sign in: the daemon wants HTTP Basic (user "admin"); an empty password means it asks for nothing. */
  setPassword(password: string) {
    const bytes = new TextEncoder().encode(`admin:${password}`);
    const binary = String.fromCharCode(...bytes);
    this.auth = password ? `Basic ${btoa(binary)}` : null;
    this.streamToken = password ? `pn-basic.${btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')}` : null;
    if (this.connection === 'locked') this.set('connecting');
  }

  async request<T>(method: string, path: string, body?: unknown): Promise<T> {
    const headers: Record<string, string> = {};
    if (this.auth) headers.Authorization = this.auth;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    let res: Response;
    try {
      res = await this.transport.fetch(this.base + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    } catch {
      this.lost();
      throw new ApiError('The engine is not reachable', 0);
    }
    if (res.status === 401) {
      this.set('locked');
      throw new ApiError('The engine asks for a password', 401);
    }
    let json: { success?: boolean; data?: T; error?: string; errors?: Record<string, string> };
    try { json = await res.json(); } catch { throw new ApiError(`Unexpected answer (${res.status})`, res.status); }
    this.ok();
    if (json.success === false || !res.ok) throw new ApiError(json.error ?? `Request failed (${res.status})`, res.status, json.errors ?? {});
    return json.data as T;
  }

  get = <T>(path: string) => this.request<T>('GET', path);
  post = <T>(path: string, body: unknown = {}) => this.request<T>('POST', path, body);
  put = <T>(path: string, body: unknown = {}) => this.request<T>('PUT', path, body);
  del = <T>(path: string) => this.request<T>('DELETE', path);

  private ok() {
    this.attempt = 0;
    if (this.connection !== 'online') this.set('online');
  }

  private lost() {
    if (this.connection !== 'reconnecting') this.set('reconnecting');
  }

  /** Seconds the banner shows until the next attempt. */
  nextRetryIn = 0;

  /** Open the event stream and keep it open: when it ends, say so and try again after a growing wait. */
  connect() {
    this.stopped = false;
    if (!this.wsUrl || this.closeSocket) return;
    this.closeSocket = this.transport.socket(this.wsUrl, {
      open: () => { this.ok(); },
      message: (e) => { for (const fn of this.events) fn(e); },
      close: () => {
        this.closeSocket = null;
        if (this.stopped) return;
        this.lost();
        const wait = backoffMs(this.attempt++);
        this.nextRetryIn = Math.ceil(wait / 1000);
        this.retry = this.timers.set(() => { this.retry = null; this.connect(); }, wait);
      }
    }, this.streamToken ? [this.streamToken] : []);
  }

  /** Try again right now (the banner's button). */
  retryNow() {
    if (this.retry) { this.timers.clear(this.retry); this.retry = null; }
    this.closeSocket?.();
    this.closeSocket = null;
    this.connect();
  }

  close() {
    this.stopped = true;
    if (this.retry) this.timers.clear(this.retry);
    this.closeSocket?.();
    this.closeSocket = null;
  }
}

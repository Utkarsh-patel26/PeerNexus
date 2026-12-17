import { Client } from './engine/client';
import { demoTransport } from './engine/demo';
import type { Connection, Detail, EngineEvent, NetworkReport, PeerRow, PlayerState, Room, Settings, Share, Stats, TorrentRow } from './engine/types';
import { parseLink, type Incoming } from './link';
import { fx } from './fx.svelte';

type ToastKind = 'done' | 'info' | 'error';
interface Toast { id: number; kind: ToastKind; text: string; sticky: boolean }

/** Where the engine is: the same origin that served this page, `?engine=` / the saved address, or the in-page demo (`?demo=1`). */
function pick() {
  const q = new URLSearchParams(location.search);
  const h = new URLSearchParams(location.hash.split('?')[1] ?? '');
  const param = (k: string) => q.get(k) ?? h.get(k);
  const demo = param('demo') === '1';
  if (demo) {
    const transport = demoTransport({ locked: param('locked') === '1' });
    if (param('empty') === '1') { transport.state.rows = []; transport.state.shares = []; }
    if (param('offline') === '1') transport.connected = false;
    return { client: new Client({ wsUrl: 'demo://events', transport }), demo: transport };
  }
  const saved = q.get('engine') ?? localStorage.getItem('peernexus.engine');
  const base = saved ?? '';
  const host = base ? new URL(base).hostname : location.hostname;
  const client = new Client({ base, wsUrl: `${location.protocol === 'https:' ? 'wss' : 'ws'}://${host}:${q.get('ws') ?? '8081'}/` });
  // a password typed earlier in this tab is used from the first request, before any screen asks for anything
  const pw = sessionStorage.getItem('peernexus.pw');
  if (pw) client.setPassword(pw);
  return { client, demo: null };
}

class App {
  readonly picked = pick();
  readonly client = this.picked.client;
  readonly isDemo = this.picked.demo !== null;
  connection = $state<Connection>('connecting');
  torrents = $state<TorrentRow[]>([]);
  stats = $state<Stats | null>(null);
  down = $state<number[]>([]);
  up = $state<number[]>([]);
  loaded = $state(false);
  settings = $state<Settings | null>(null);
  network = $state<NetworkReport | null>(null);
  shares = $state<Share[]>([]);
  room = $state<Room | null>(null);
  player = $state<PlayerState | null>(null);
  toasts = $state<Toast[]>([]);
  paletteOpen = $state(false);
  dragging = $state(false);
  incoming = $state<Incoming | null>(null);
  /** A .torrent file dropped on the window, waiting for the add sheet. */
  pendingFile = $state<File | null>(null);
  query = $state('');
  retryIn = $state(0);
  /** The screen the person came from, so the sidebar keeps its place on the player and the torrent page. */
  section = $state('dashboard');
  private seq = 0;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private last = '';

  constructor() {
    if (this.isDemo) {
      (window as unknown as { __peernexus: App }).__peernexus = this;
      const h = new URLSearchParams(location.hash.split('?')[1] ?? '');
      if (h.get('toast') === '1') queueMicrotask(() => { this.toast('done', 'Fedora-Workstation-Live-x86_64-41.iso finished', true); this.toast('error', 'Pause all: the engine said no', true); });
    }
    this.client.onConnection((c) => {
      const was = this.connection;
      this.connection = c;
      if (c === 'online' && was === 'reconnecting') { this.toast('info', 'Engine is back'); void this.refresh(); }
      if (c === 'reconnecting' && was === 'online') this.toast('error', 'Engine disconnected, reconnecting…', true);
    });
    this.client.onEvent((e) => this.onEvent(e));
  }

  /** Start talking to the engine; returns a function that stops. */
  start(): () => void {
    this.client.connect();
    // Every 1.5 s while someone is looking; every 5 s when the window is hidden or nobody has touched it for a minute
    const loop = async () => { await this.refresh(); this.timer = setTimeout(loop, document.hidden || fx.idle ? 5000 : 1500); };
    void loop();
    const countdown = setInterval(() => { if (this.connection === 'reconnecting' && this.retryIn > 0) this.retryIn--; else if (this.connection === 'reconnecting') this.retryIn = this.client.nextRetryIn; }, 1000);
    return () => { this.client.close(); if (this.timer) clearTimeout(this.timer); clearInterval(countdown); };
  }

  async refresh() {
    try {
      const [torrents, stats] = await Promise.all([this.client.get<TorrentRow[]>('/api/torrents'), this.client.get<Stats>('/api/stats')]);
      // an answer that is not the engine's (a proxy's page, an older engine) is a failure, not a list
      if (!Array.isArray(torrents) || !stats || typeof stats !== 'object') throw new Error('The engine answered something else than a list of torrents');
      // Nothing is written when nothing changed, so a quiet engine costs the window nothing to draw
      const key = JSON.stringify([torrents, stats]);
      if (key === this.last && this.loaded) return;
      this.last = key;
      this.torrents = torrents;
      this.stats = stats;
      if (this.isDemo && !this.down.length) {
        // the design review has no minute of history to show, so it starts from a believable ramp
        const ramp = (v: number) => Array.from({ length: 19 }, (_, i) => v * Math.min(1, 0.12 + i / 7) * (0.96 + ((i * 37) % 7) / 90));
        this.down = ramp(stats.downloadRate);
        this.up = ramp(stats.uploadRate);
      }
      this.down = [...this.down, stats.downloadRate].slice(-60);
      this.up = [...this.up, stats.uploadRate].slice(-60);
      this.loaded = true;
    } catch { /* the connection state already says what is wrong */ }
  }

  private onEvent(e: EngineEvent) {
    if (e.type === 'state' && e.newStatus === 'COMPLETED') {
      const t = this.torrents.find((x) => x.hash === e.hash);
      // a share of your own is complete from the start: that is not news
      if (!this.shares.some((x) => x.id === e.hash)) this.toast('done', `${t?.name ?? 'A download'} finished`);
      void this.refresh();
    } else if (e.type === 'link') this.openLink(e.link);
    else if (e.type === 'torrent') void this.refresh();
  }

  toast(kind: ToastKind, text: string, sticky = false) {
    const id = ++this.seq;
    this.toasts = [...this.toasts.filter((t) => t.text !== text), { id, kind, text, sticky }].slice(-4);
    if (!sticky) setTimeout(() => this.dismiss(id), 4800);
    return id;
  }
  dismiss(id: number) { this.toasts = this.toasts.filter((t) => t.id !== id); }
  dismissSticky() { this.toasts = this.toasts.filter((t) => !t.sticky); }

  /** A link arrived (pasted, dropped, opened from outside): show what it is before anything is added. */
  openLink(text: string): boolean {
    const found = parseLink(text);
    if (!found) { this.toast('error', 'That is not a magnet, share link or .torrent address'); return false; }
    this.incoming = found;
    return true;
  }

  // Calls the screens make; each one tells the person what happened.
  async act<T>(label: string, run: () => Promise<T>): Promise<T | undefined> {
    try { const r = await run(); void this.refresh(); return r; } catch (e) { this.toast('error', `${label}: ${(e as Error).message}`); return undefined; }
  }
  detail = (hash: string) => this.client.get<Detail>(`/api/torrents/${hash}`);
  peers = (hash: string) => this.client.get<{ peers: PeerRow[] }>(`/api/torrents/${hash}/peers`).then((r) => r.peers);
}

export const app = new App();

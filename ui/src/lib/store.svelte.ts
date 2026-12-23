import { Client } from './engine/client';
import { RoomDrafts } from './chatDraft.svelte';
import { TorrentInbox } from './torrentInbox.svelte';
import { demoTransport } from './engine/demo';
import type { Connection, Detail, EngineEvent, NetworkReport, PeerRow, PlayerState, Room, Settings, Share, Stats, TorrentRow } from './engine/types';
import { parseLink, type Incoming } from './link';
import { queueSnapshot, serialRefresh } from './queueSnapshot';
import { visiblePoll } from './visiblePoll';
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
  torrents = $state.raw<TorrentRow[]>([]);
  stats = $state<Stats | null>(null);
  down = $state<number[]>([]);
  up = $state<number[]>([]);
  loaded = $state(false);
  settings = $state<Settings | null>(null);
  network = $state<NetworkReport | null>(null);
  shares = $state<Share[]>([]);
  room = $state<Room | null>(null);
  readonly drafts = new RoomDrafts();
  player = $state<PlayerState | null>(null);
  toasts = $state<Toast[]>([]);
  paletteOpen = $state(false);
  dragging = $state(false);
  incoming = $state<Incoming | null>(null);
  partyInvite = $state('');
  pendingInvite = $state('');
  joinDraft = $state('');
  earlierInvites = $state<string[]>([]);
  // File details are fetched one at a time. Keep the order in which prompts became ready.
  arrivals = $state<Array<{ kind: 'files'; hash: string } | { kind: 'link'; raw: string }>>([]);

  enqueueLink(text: string) {
    const raw = text.trim();
    if (!raw || raw === this.incoming?.raw || raw === this.pendingInvite || raw === this.partyInvite ||
        this.arrivals.some(item => item.kind === 'link' && item.raw === raw)) return;
    this.arrivals.push({ kind: 'link', raw });
  }

  presentLink(raw: string) {
    this.arrivals.shift();
    if (raw.toLowerCase().startsWith('peernexus://room/')) this.pendingInvite = raw;
    else this.openLink(raw);
  }
  /** Ready file selection survives navigation while other torrents fetch metadata. */
  selection = $state.raw<Detail | null>(null);
  private pendingSelection = new Map<string, number>();
  private dismissed = new Set<string>();
  private selectionTimer?: ReturnType<typeof setTimeout>;

  /** What was asked of a torrent ('*' for all of them) and is not confirmed yet: every view shows the same, and asks once. */
  changing = $state<Record<string, 'Pausing...' | 'Resuming...'>>({});

  async change(hash: string, pause: boolean, needsFiles = false): Promise<boolean> {
    if (this.changing[hash]) return false;
    this.changing[hash] = pause ? 'Pausing...' : 'Resuming...';
    try {
      if (hash === '*') await this.client.post(pause ? '/api/torrents/pause-all' : '/api/torrents/resume-all');
      else await this.client.post(`/api/torrents/${hash}/${pause ? 'stop' : 'start'}`);
      if (!pause && needsFiles) this.waitForSelection(hash);
      return true;
    } catch (error) {
      this.toast('error', `${pause ? 'Pause' : 'Resume'}${hash === '*' ? ' all' : ''}: ${(error as Error).message}`);
      return false;
    } finally {
      await this.refresh(); // the engine's answer, not the wish, is what the views show next
      delete this.changing[hash];
    }
  }

  resume(hash: string, needsFiles: boolean) { return this.change(hash, false, needsFiles); }

  waitForSelection(hash: string) {
    this.dismissed.delete(hash);
    // A dashboard request already in flight may predate this addition.
    this.pendingSelection.set(hash, Date.now());
    void this.refresh();
    this.checkBackground();
  }

  private checkBackground() {
    if (this.selectionTimer || !this.pendingSelection.size) return;
    this.selectionTimer = setTimeout(async () => {
      this.selectionTimer = undefined;
      if (document.hidden) await this.refresh();
      this.checkBackground();
    }, 2000);
  }

  selectionDone(hash: string) {
    this.pendingSelection.delete(hash);
    this.dismissed.add(hash);
    this.arrivals = this.arrivals.filter(item => item.kind !== 'files' || item.hash !== hash);
    if (this.selection?.hash === hash) this.selection = null;
  }

  async loadSelection(rows: TorrentRow[]) {
    for (const [hash, added] of this.pendingSelection) {
      if (Date.now() - added > 10000 && !rows.some(r => r.hash === hash)) this.pendingSelection.delete(hash);
    }
    for (const hash of this.dismissed) {
      if (!rows.some(r => r.hash === hash && r.state === 'AWAITING_FILES')) this.dismissed.delete(hash);
    }
    const open = this.selection;
    if (open && !rows.some(r => r.hash === open.hash && r.state === 'AWAITING_FILES')) {
      // A list response can predate confirmation or addition. Keep local edits through transient failures.
      try {
        const latest = await this.detail(open.hash);
        if (this.selection === open && latest.awaitingFiles === false) this.selection = null;
      } catch (error) {
        const removed = (error as { status?: number }).status === 404 || (error as Error).message === 'Torrent not found';
        if (this.selection === open && removed) this.selection = null;
      }
    }
    const waiting = new Set(rows.filter(r => r.state === 'AWAITING_FILES' && !this.dismissed.has(r.hash)).map(r => r.hash));
    if (this.selection) waiting.add(this.selection.hash);
    const keep = this.arrivals.filter(item => item.kind === 'link' || waiting.has(item.hash));
    if (keep.length !== this.arrivals.length) this.arrivals = keep;
    const queued = new Set(keep.flatMap(item => item.kind === 'files' ? [item.hash] : []));
    for (const row of rows) {
      if (row.state === 'ERROR' || row.state === 'COMPLETED' ||
          (row.state === 'STOPPED' && Date.now() - (this.pendingSelection.get(row.hash) ?? 0) > 10000)) {
        this.pendingSelection.delete(row.hash);
      }
      if (row.state !== 'AWAITING_FILES' || this.dismissed.has(row.hash)) continue;
      if (!queued.has(row.hash)) {
        this.arrivals.push({ kind: 'files', hash: row.hash });
      }
      if (this.selection) { this.pendingSelection.delete(row.hash); continue; }
      const next = this.arrivals.find(item => item.kind === 'files');
      if (next?.hash !== row.hash) continue;
      try {
        const detail = await this.detail(row.hash);
        if (detail.awaitingFiles !== false && detail.files.length && !this.selection && !this.dismissed.has(row.hash)) {
          this.selection = detail;
          this.pendingSelection.delete(row.hash);
        } else if (!this.selection) {
          this.arrivals = this.arrivals.filter(item => item.kind !== 'files' || item.hash !== row.hash);
        }
      } catch {
        // A failed detail read must not block other arrivals. Retry on the next refresh.
        this.arrivals = this.arrivals.filter(item => item.kind !== 'files' || item.hash !== row.hash);
      }
    }
  }

  readonly inbox = new TorrentInbox();

  receiveFiles(files: File[]) {
    if (!files.length) return;
    void this.inbox.add(files);
    if (location.hash.startsWith('#/add')) return;
    if (this.incoming || this.pendingInvite || this.selection || this.paletteOpen) {
      this.toast('info', 'Open Add torrent to review the dropped files.');
    } else {
      location.hash = '#/add';
    }
  }
  query = $state('');
  /** The screen the person came from, so the sidebar keeps its place on the player and the torrent page. */
  section = $state('dashboard');
  private seq = 0;
  private lastStats = '';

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
    // Events still arrive in the background. Only the periodic view refresh sleeps.
    const stopPolling = visiblePoll(() => this.refresh(), () => fx.idle ? 5000 : 1500);
    return () => { this.pendingSelection.clear(); clearTimeout(this.selectionTimer); this.client.close(); stopPolling(); };
  }

  readonly refresh = serialRefresh(async () => {
    try {
      const [torrents, stats] = await Promise.all([this.client.get<TorrentRow[]>('/api/torrents'), this.client.get<Stats>('/api/stats')]);
      // an answer that is not the engine's (a proxy's page, an older engine) is a failure, not a list
      if (!Array.isArray(torrents) || !stats || typeof stats !== 'object') throw new Error('The engine answered something else than a list of torrents');
      // Nothing is written when nothing changed, so a quiet engine costs the window nothing to draw
      await this.loadSelection(torrents);
      const rows = queueSnapshot(this.torrents, torrents);
      const key = JSON.stringify(stats);
      if (rows === this.torrents && key === this.lastStats && this.loaded) return;
      if (rows !== this.torrents) this.torrents = rows;
      if (key !== this.lastStats) {
        this.lastStats = key;
        this.stats = stats;
      }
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
  });

  private onEvent(e: EngineEvent) {
    if (e.type === 'state' && e.newStatus === 'COMPLETED') {
      const t = this.torrents.find((x) => x.hash === e.hash);
      // a share of your own is complete from the start: that is not news
      if (!this.shares.some((x) => x.id === e.hash)) this.toast('done', `${t?.name ?? 'A download'} finished`);
      void this.refresh();
    } else if (e.type === 'link') this.enqueueLink(e.link);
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
    if (/^peernexus:\/\/room\//i.test(text.trim())) {
      this.partyInvite = text.trim();
      this.incoming = null;
      location.hash = '#/party';
      return false; // callers only navigate to the download prompt for torrent links
    }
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

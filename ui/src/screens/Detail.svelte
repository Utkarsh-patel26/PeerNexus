<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import PieceMap from '../lib/components/PieceMap.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import Status from '../lib/components/Status.svelte';
  import { visiblePoll } from '../lib/visiblePoll';
  import { app } from '../lib/store.svelte';
  import { bytes, eta, percent, rate, shortHash } from '../lib/fmt';
  import { playbackFiles } from '../lib/playbackFiles';
  import { pieceCells } from '../lib/pieces';
  import type { Detail, PeerRow, Priority } from '../lib/engine/types';

  let { id = '', tab = 'overview', back = '#/dashboard' }: { id?: string; tab?: string; back?: string } = $props();
  const tabs = [['overview', 'Overview'], ['files', 'Files'], ['peers', 'Peers'], ['trackers', 'Trackers']] as const;
  const t = $derived(app.torrents.find((x) => x.hash === id));
  let detail = $state<Detail | null>(null);
  let peerList = $state<PeerRow[]>([]);
  let missing = $state(false);
  let loadError = $state('');
  let selected = $state<{ hash: string; index: number }>();
  let saving = $state(false);
  let starting = $state(false);
  let revision = 0;
  let active = false;
  const trackerCounts = $derived({
    ok: detail?.trackers.filter(tr => tr.state === 'OK').length ?? 0,
    failed: detail?.trackers.filter(tr => tr.state === 'FAILED').length ?? 0,
    waiting: detail?.trackers.filter(tr => tr.state === 'NOT_CONTACTED').length ?? 0
  });

  $effect(() => {
    const hash = id;
    missing = false;
    loadError = '';
    detail = null;
    peerList = [];
    const showPeers = tab === 'peers';
    let alive = true;
    let misses = 0;
    active = true;
    const load = async () => {
      try {
        const version = revision;
        const d = await app.detail(hash);
        if (!alive || version !== revision) return;
        if (!d || !Array.isArray(d.files) || !d.pieces) throw new Error('The engine answered something else than a torrent');
        detail = d; misses = 0; missing = false; loadError = '';
        if (showPeers) {
          const peers = await app.peers(hash).catch(() => null);
          if (alive && peers) peerList = peers;
          else if (alive) loadError = 'Peer information is temporarily unavailable. Retrying...';
        }
      } catch (e) {
        if (!alive) return;
        const absent = (e as { status?: number }).status === 404 || (e as Error).message === 'Torrent not found';
        misses = absent ? misses + 1 : 0;
        missing = misses >= 2;
        loadError = 'Could not refresh torrent details. Retrying...';
      }
    };
    const stop = visiblePoll(load, 2000);
    return () => { alive = false; active = false; stop(); };
  });

  const cells = $derived(detail ? pieceCells(detail.pieces.bitfield, detail.running) : []);
  const title = $derived(t?.name ?? detail?.name ?? shortHash(id));
  const flags = (p: PeerRow) => [p.isSeeder ? 'S' : '', p.isChoking ? 'C' : 'U', p.isInterested ? 'I' : ''].filter(Boolean).join(' ');
  const running = $derived(t ? t.state === 'DOWNLOADING' || (t.state === 'COMPLETED' && detail?.running) : false);

  const files = $derived((detail?.files ?? []).filter((f) => !f.padding));
  const choices = $derived(playbackFiles(detail?.files ?? []));
  const current = $derived((selected?.hash === id && choices.find(f => f.index === selected?.index)) || choices[0]);
  const reason = $derived(t?.state === 'AWAITING_FILES' ? 'Finish choosing files before playing.'
    : !detail?.files.length || t?.metadataStatus ? 'Playback needs the file list.'
    : !current ? 'Include a video or audio file in Files to play it.' : '');
  const canWatch = $derived(!reason && !saving && !starting && !!current);
  const pending = $derived(app.changing[id] ?? '');
  async function toggle() {
    const hash = id;
    const pause = !!running;
    const done = await app.change(hash, pause, !t?.size);
    if (done && id === hash && detail && t?.state === 'COMPLETED') detail = { ...detail, running: !pause };
  }
  const move = (where: 'top' | 'up' | 'down' | 'bottom') => app.act('Queue', async () => { await app.client.post(`/api/torrents/${id}/queue`, { move: where }); await app.refresh(); });
  async function remove() {
    if (!confirm(`Remove “${title}” from the list? The files stay on disk.`)) return;
    if (await app.act('Remove', () => app.client.del(`/api/torrents/${id}`))) { app.toast('info', `Removed ${title}`); location.hash = back; }
  }
  let peerAction = $state('');
  async function changePeer(peer: PeerRow, ban: boolean) {
    if (peerAction || !peer.ip || !peer.port) return;
    if (ban && !confirm(`Ban ${peer.ip} across all downloads and save it for future sessions?`)) return;
    const hash = id;
    peerAction = peer.address;
    try {
      if (ban) {
        const result = await app.client.post<{ closed: number; saved: boolean }>(`/api/torrents/${hash}/peers/ban`, { ip: peer.ip });
        const message = `Banned ${peer.ip} across all downloads. Connections closed: ${result.closed}.`;
        app.toast(result.saved ? 'info' : 'error', result.saved ? message : `${message} Could not save the ban for restart.`);
      } else {
        const result = await app.client.post<{ disconnected: boolean }>(`/api/torrents/${hash}/peers/disconnect`, { ip: peer.ip, port: peer.port });
        app.toast(result.disconnected ? 'info' : 'error', result.disconnected
          ? `Disconnected ${peer.address}` : `No active connection closed for ${peer.address}. It may have already left.`);
      }
      const peers = await app.peers(hash).catch(() => null);
      if (peers && active && hash === id && tab === 'peers') peerList = peers;
    } catch (error) {
      app.toast('error', (error as Error).message);
    } finally {
      peerAction = '';
    }
  }
  let revealing = $state(false);
  async function reveal(index?: number) {
    if (revealing) return;
    revealing = true;
    try {
      await app.act('Show in folder', () => app.client.post(`/api/torrents/${id}/reveal`, index == null ? {} : { index }));
    } finally {
      revealing = false;
    }
  }
  async function watch() {
    if (!canWatch) return;
    const hash = id;
    const file = current.index;
    starting = true;
    try {
      const result = await app.act('Play', () => app.client.post('/api/player/play', { hash, file }));
      if (result && active && hash === id) location.hash = '#/player';
    } finally {
      starting = false;
    }
  }
  async function setPriority(index: number, input: HTMLSelectElement) {
    if (saving || starting) return;
    const priority = input.value as Priority;
    const hash = id;
    saving = true;
    revision++;
    try {
      await app.client.put(`/api/torrents/${hash}/files/${index}`, { priority });
      if (hash === id && detail) {
        detail = { ...detail, files: detail.files.map(f => f.index === index ? { ...f, priority } : f) };
      }
    } catch (error) {
      input.value = detail?.files.find(f => f.index === index)?.priority ?? 'NORMAL';
      app.toast('error', (error as Error).message);
    } finally {
      revision++;
      saving = false;
    }
  }
</script>

{#if missing && app.loaded && !t}
  <Hero title="Not found" kicker={shortHash(id)} sub="This torrent is not in the list any more." sfx="?">
    {#snippet actions()}<a class="btn primary" href={back}>Back</a>{/snippet}
  </Hero>
{:else}
  <Hero {title} kicker={t?.metadataStatus ?? (t && !t.size && !detail?.files.length ? 'File list unavailable' : t ? `${bytes(t.size)} · ${detail ? files.length : '…'} file${files.length === 1 ? '' : 's'}` : '')} sub={shortHash(id)} sfx={t ? percent(t.progress) : '…'}>
    {#snippet actions()}
      <a class="btn" href={back} aria-label="Back to the list"><Icon name="collapse" size={14} /> Back</a>
      {#if t?.state === 'AWAITING_FILES'}
        <button class="btn primary" onclick={() => app.waitForSelection(id)}>Choose files</button>
      {:else if t}<button class="btn" onclick={toggle} disabled={!!pending} aria-busy={!!pending}><Icon name={pending ? 'clock' : running ? 'pause' : 'play'} size={14} /> {pending || (running ? 'Pause' : 'Resume')}</button>{/if}
      <button class="btn" onclick={remove}><Icon name="trash" size={14} /> Remove</button>
      {#if choices.length > 1}
        <select class="input media-choice" aria-label={current.media === 'audio' ? 'Choose audio file' : 'Choose video'}
          value={String(current.index)} disabled={starting || saving}
          onchange={e => selected = { hash: id, index: Number(e.currentTarget.value) }}>
          {#each choices as file (file.index)}<option value={String(file.index)}>{file.path}</option>{/each}
        </select>
      {/if}
      <button class="btn primary" onclick={watch} disabled={!canWatch} aria-busy={starting}
        aria-describedby={reason ? 'watch-reason' : undefined}>
        <Icon name="play" size={14} /> {starting ? 'Opening player...' : current?.media === 'audio' ? 'Play audio' : 'Watch while it downloads'}
      </button>
      {#if reason}<span id="watch-reason" role="status">{reason}</span>{/if}
    {/snippet}
  </Hero>

  {#if loadError}<p role="status">{loadError}</p>{/if}
  {#if t}
    {#if t.error}
      <Panel><p role="alert">{t.error}</p></Panel>
    {:else if t.metadataStatus}
      <Panel><p role="status" class="buffering">{t.metadataStatus}</p></Panel>
    {:else if t.state === 'STOPPED' && !t.size && !detail?.files.length}
      <Panel><p role="status">The file list hasn't loaded. Click Resume to try finding peers again.</p></Panel>
    {/if}
    <Panel>
      <div class="row spread wrap">
        <div class="stat"><div class="label">Progress</div><div class="value">{percent(t.progress)}</div></div>
        <div class="stat"><div class="label">Down</div><div class="value">{rate(t.downloadRate)}</div></div>
        <div class="stat"><div class="label">Up</div><div class="value">{rate(t.uploadRate)}</div></div>
        <div class="stat"><div class="label">Peers</div><div class="value">{t.peers}</div></div>
        <div class="stat"><div class="label">Left</div><div class="value">{eta(t.size - t.downloaded, t.downloadRate)}</div></div>
      </div>
      <Bar value={t.progress} active={t.state === 'DOWNLOADING'} tone={t.state === 'COMPLETED' ? 'done' : t.state === 'STOPPED' ? 'paused' : ''} />
    </Panel>
  {/if}

  <div class="tabs" role="tablist" aria-label="Torrent">
    {#each tabs as [slug, label]}<a role="tab" href={`#/torrent/${id}/${slug}`} aria-selected={tab === slug} aria-controls="tabpanel">{label}</a>{/each}
  </div>

  <div id="tabpanel" role="tabpanel" aria-label={tab} class="tabview stack">
    {#if tab === 'files'}
      <Panel title="Files">
        {#snippet actions()}<span class="muted">{files.length} files</span>{/snippet}
        <table class="fixed">
          <colgroup><col /><col style="width:96px" /><col style="width:120px" /></colgroup>
          <thead><tr><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
          <tbody>
            {#each files as f (f.index)}
              <tr><td><div class="file-line"><div class="tname" title={f.path}>{f.path}</div>
                <button class="btn small ghost" aria-label={`Show ${f.path} in its folder`} title="Show in folder" disabled={revealing || f.progress <= 0} onclick={() => reveal(f.index)}><Icon name="files" size={14} /></button></div><Bar value={f.progress} tone={f.progress >= 1 ? 'done' : f.priority === 'SKIP' ? 'paused' : ''} /></td><td class="num">{bytes(f.size)}</td>
                <td><select class="input compact" aria-label={`Priority of ${f.path}`} value={f.priority} disabled={starting || saving} onchange={(e) => setPriority(f.index, e.currentTarget)}>
                  <option value="NORMAL">Medium</option><option value="HIGH">High</option><option value="LOW">Low</option><option value="SKIP">Skip</option></select></td></tr>
            {/each}
          </tbody>
        </table>
      </Panel>
    {:else if tab === 'peers'}
      <Panel title="Peers">
        {#snippet actions()}<Chip tone="ok">{peerList.length} connected</Chip>{#if detail?.connectingPeers != null}<Chip>{detail.connectingPeers} connecting</Chip><Chip>{detail.waitingPeers ?? 0} queued</Chip>{/if}{/snippet}
        <p class="muted">Only live connections are listed. Queued addresses are tried when there is room; many are offline.</p>
        <div class="table-scroll"><table class="fixed peers">
          <colgroup><col style="width:28%" /><col /><col style="width:76px" /><col style="width:110px" /><col style="width:110px" /><col style="width:126px" /><col style="width:166px" /></colgroup>
          <thead><tr><th>Address</th><th>Client</th><th>Flags</th><th class="num">Down</th><th class="num">Up</th><th>Via</th><th><span class="visually-hidden">Actions</span></th></tr></thead>
          <tbody>
            {#each peerList as p (p.address)}
              <tr><td class="mono"><span class="tname" title={p.address}>{p.address}</span></td><td><span class="tname">{p.client}</span></td><td class="mono" title="S seeder, C choking you, U unchoked, I interested">{flags(p)}</td>
                <td class="num">{rate(p.downloadRate)}</td><td class="num">{rate(p.uploadRate)}</td><td><Chip tone={p.via === 'TCP' ? 'info' : 'warn'}>{p.via}</Chip></td>
                <td>
                  {#if p.ip && p.port}
                    <span class="row" aria-busy={peerAction === p.address}>
                      <button class="btn small" aria-label={`Drop ${p.address}`} disabled={!!peerAction} onclick={() => changePeer(p, false)}>Drop</button>
                      <button class="btn small ghost" aria-label={`Ban ${p.ip}`} disabled={!!peerAction} onclick={() => changePeer(p, true)}>Ban</button>
                      {#if peerAction === p.address}<span role="status">Working...</span>{/if}
                    </span>
                  {:else}<span class="muted">IP unavailable</span>{/if}
                </td></tr>
            {:else}<tr><td colspan="7" class="muted">No peers connected right now.</td></tr>{/each}
          </tbody>
        </table></div>
      </Panel>
    {:else if tab === 'trackers'}
      <Panel title="Trackers">
        {#snippet actions()}<span class="muted">{trackerCounts.ok} working / {trackerCounts.failed} failed / {trackerCounts.waiting} waiting</span>{/snippet}
        <p class="muted" style="margin:0" data-testid="tracker-help">{!detail ? '' : trackerCounts.ok || !trackerCounts.failed ? 'Trackers only help to find people who have the files. One that works is enough.' : peerList.length ? 'No tracker answers right now. The download goes on with the people already found.' : 'No tracker answers and nobody is connected yet. PeerNexus keeps asking, and looks in other ways where the torrent allows it.'}</p>
        <div class="table-scroll"><table class="fixed trackers">
          <colgroup><col /><col style="width:122px" /><col style="width:84px" /><col style="width:84px" /><col style="width:90px" /></colgroup>
          <thead><tr><th>Address</th><th>State</th><th class="num">Seeds</th><th class="num">Leechers</th><th class="num">Announces</th></tr></thead>
          <tbody>
            {#each detail?.trackers ?? [] as tr (tr.url)}
              <tr><td><div class="tname mono" title={tr.url}>{tr.url}</div>{#if tr.message}<div class="muted sub">{tr.message}</div>{/if}</td>
                <td><Chip tone={tr.state === 'OK' ? 'ok' : tr.state === 'FAILED' ? 'bad' : 'mute'}>{tr.state === 'OK' ? 'Working' : tr.state === 'FAILED' ? 'Failed' : 'Waiting'}</Chip></td>
                <td class="num">{tr.seeders}</td><td class="num">{tr.leechers}</td><td class="num">{tr.announces}</td></tr>
            {:else}<tr><td colspan="5" class="muted">No trackers are listed for this torrent.</td></tr>{/each}
          </tbody>
        </table></div>
      </Panel>
    {:else}
      <div class="grid cols-2">
        <Panel title="Pieces">
          {#snippet actions()}<span class="muted">{detail ? `${detail.pieces?.completed ?? 0} of ${detail.pieces?.total ?? 0} pieces` : ''}</span>{/snippet}
          <PieceMap {cells} />
          <div class="row muted legend wrap"><span class="k-have">have</span><span class="k-get">downloading</span><span class="k-miss">missing</span></div>
        </Panel>
        <Panel title="Summary">
          <table class="kv"><tbody>
            <tr><td class="muted">State</td><td>{#if t}<Status state={t.state} metadataStatus={t.metadataStatus} />{/if}</td></tr>
            <tr><td class="muted">Fingerprint</td><td class="mono"><span class="tname" title={id}>{id}</span></td></tr>
            <tr><td class="muted">Save location</td><td class="location"><bdi>{detail?.contentDirectory || 'Location unavailable'}</bdi>
              <div><button class="btn small ghost" disabled={revealing || !detail?.contentDirectory} onclick={() => reveal()}>Open folder</button></div></td></tr>
            <tr><td class="muted">Downloaded</td><td class="mono">{bytes(t?.downloaded ?? 0)} of {bytes(t?.size ?? 0)}</td></tr>
            <tr><td class="muted">Uploaded</td><td class="mono">{bytes(t?.uploaded ?? 0)}</td></tr>
            <tr><td class="muted">Queue</td><td class="mono">#{t?.queuePosition ?? '—'}
              <span class="row wrap" role="group" aria-label="Move in the queue"><button class="btn small ghost" onclick={() => move('top')}>Top</button><button class="btn small ghost" onclick={() => move('up')}>Up</button><button class="btn small ghost" onclick={() => move('down')}>Down</button><button class="btn small ghost" onclick={() => move('bottom')}>Bottom</button></span></td></tr>
            <tr><td class="muted">Trackers</td><td class="mono">{detail ? `${trackerCounts.ok} of ${detail.trackers.length} working` : '—'}</td></tr>
          </tbody></table>
        </Panel>
      </div>
    {/if}
  </div>
{/if}

<style>
  .file-line { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
  .file-line .tname { min-width: 0; }
  .file-line .btn { flex: none; }
  .location { overflow-wrap: anywhere; white-space: normal; user-select: text; }
  .media-choice { width: min(22rem, 100%); min-width: 0; text-overflow: ellipsis; }
  #watch-reason { font-size: .9rem; overflow-wrap: anywhere; }
  .table-scroll { position: relative; contain: paint; min-width: 0; max-width: 100%; overflow-x: auto; }
  .trackers { min-width: 620px; }
  @media (min-width: 961px) { .peers { min-width: 1010px; } }
  .kv [role="group"] { gap: 5px; margin-top: 6px; }
</style>

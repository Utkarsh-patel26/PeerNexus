<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import PieceMap from '../lib/components/PieceMap.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import Status from '../lib/components/Status.svelte';
  import { app } from '../lib/store.svelte';
  import { bytes, eta, percent, rate, shortHash } from '../lib/fmt';
  import { pieceCells } from '../lib/pieces';
  import type { Detail, PeerRow, Priority } from '../lib/engine/types';

  let { id = '', tab = 'overview', back = '#/dashboard' }: { id?: string; tab?: string; back?: string } = $props();
  const tabs = [['overview', 'Overview'], ['files', 'Files'], ['peers', 'Peers'], ['trackers', 'Trackers']] as const;
  const t = $derived(app.torrents.find((x) => x.hash === id));
  let detail = $state<Detail | null>(null);
  let peerList = $state<PeerRow[]>([]);
  let missing = $state(false);

  $effect(() => {
    const hash = id;
    let alive = true;
    const load = async () => {
      try {
        const d = await app.detail(hash);
        if (!alive) return;
        if (!d || !Array.isArray(d.files) || !d.pieces) throw new Error('The engine answered something else than a torrent');
        detail = d; missing = false;
        if (tab === 'peers' || tab === 'overview') peerList = await app.peers(hash);
      } catch (e) { if (alive && (e as { status?: number }).status !== 0) missing = true; }
    };
    void load();
    const timer = setInterval(load, 2000);
    return () => { alive = false; clearInterval(timer); };
  });

  const cells = $derived(detail ? pieceCells(detail.pieces.bitfield, detail.running) : []);
  const title = $derived(t?.name ?? detail?.name ?? shortHash(id));
  const flags = (p: PeerRow) => [p.isSeeder ? 'S' : '', p.isChoking ? 'C' : 'U', p.isInterested ? 'I' : ''].filter(Boolean).join(' ');
  const running = $derived(t ? t.state === 'DOWNLOADING' || (t.state === 'COMPLETED' && detail?.running) : false);

  const toggle = () => app.act(running ? 'Pause' : 'Resume', () => app.client.post(`/api/torrents/${id}/${running ? 'stop' : 'start'}`));
  const move = (where: 'top' | 'up' | 'down' | 'bottom') => app.act('Queue', async () => { await app.client.post(`/api/torrents/${id}/queue`, { move: where }); await app.refresh(); });
  async function remove() {
    if (!confirm(`Remove “${title}” from the list? The files stay on disk.`)) return;
    if (await app.act('Remove', () => app.client.del(`/api/torrents/${id}`))) { app.toast('info', `Removed ${title}`); location.hash = back; }
  }
  async function dropPeer(address: string) {
    if (await app.act('Disconnect', () => app.client.post(`/api/torrents/${id}/peers/disconnect`, { address }))) { app.toast('info', `Disconnected ${address}`); peerList = await app.peers(id); }
  }
  async function banPeer(address: string) {
    const ip = address.replace(/:\d+$/, '');
    if (!confirm(`Ban ${ip}? Every connection from it is closed, for all torrents, and it is refused from now on.`)) return;
    if (await app.act('Ban', () => app.client.post(`/api/torrents/${id}/peers/ban`, { ip }))) { app.toast('info', `Banned ${ip}`); peerList = await app.peers(id); }
  }
  async function watch() {
    if (!detail) return;
    const biggest = detail.files.reduce((a, b) => (b.size > a.size ? b : a), detail.files[0]);
    if (await app.act('Play', () => app.client.post('/api/player/play', { hash: id, file: biggest.index }))) location.hash = '#/player';
  }
  const setPriority = (index: number, priority: Priority) => app.act('Priority', async () => { await app.client.put(`/api/torrents/${id}/files/${index}`, { priority }); if (detail) detail = { ...detail, files: detail.files.map((f) => (f.index === index ? { ...f, priority } : f)) }; });
</script>

{#if missing && !t}
  <Hero title="Not found" kicker={shortHash(id)} sub="This torrent is not in the list any more." sfx="?">
    {#snippet actions()}<a class="btn primary" href={back}>Back</a>{/snippet}
  </Hero>
{:else}
  <Hero {title} kicker={t ? `${bytes(t.size)} · ${detail ? detail.files.length : '…'} file${detail?.files.length === 1 ? '' : 's'}` : ''} sub={shortHash(id)} sfx={t ? percent(t.progress) : '…'}>
    {#snippet actions()}
      <a class="btn" href={back} aria-label="Back to the list"><Icon name="collapse" size={14} /> Back</a>
      {#if t}<button class="btn" onclick={toggle}><Icon name={running ? 'pause' : 'play'} size={14} /> {running ? 'Pause' : 'Resume'}</button>{/if}
      <button class="btn" onclick={remove}><Icon name="trash" size={14} /> Remove</button>
      <button class="btn primary" onclick={watch} disabled={!detail}><Icon name="play" size={14} /> Watch while it downloads</button>
    {/snippet}
  </Hero>

  {#if t}
    <Panel>
      <div class="row spread">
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
        {#snippet actions()}<span class="muted">{detail?.files.length ?? 0} files</span>{/snippet}
        <table class="fixed">
          <colgroup><col /><col style="width:96px" /><col style="width:120px" /></colgroup>
          <thead><tr><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
          <tbody>
            {#each detail?.files ?? [] as f (f.index)}
              <tr><td><div class="tname" title={f.path}>{f.path}</div><Bar value={f.progress} tone={f.progress >= 1 ? 'done' : f.priority === 'SKIP' ? 'paused' : ''} /></td><td class="num">{bytes(f.size)}</td>
                <td><select class="input compact" aria-label={`Priority of ${f.path}`} value={f.priority} onchange={(e) => setPriority(f.index, e.currentTarget.value as Priority)}>
                  <option value="NORMAL">Normal</option><option value="HIGH">High</option><option value="LOW">Low</option><option value="SKIP">Skip</option></select></td></tr>
            {/each}
          </tbody>
        </table>
      </Panel>
    {:else if tab === 'peers'}
      <Panel title="Peers">
        {#snippet actions()}<Chip tone="ok">{peerList.length} connected</Chip><Chip>TCP first, uTP when needed</Chip>{/snippet}
        <table class="fixed peers">
          <colgroup><col style="width:28%" /><col /><col style="width:76px" /><col style="width:110px" /><col style="width:110px" /><col style="width:70px" /><col style="width:150px" /></colgroup>
          <thead><tr><th>Address</th><th>Client</th><th>Flags</th><th class="num">Down</th><th class="num">Up</th><th>Via</th><th><span class="visually-hidden">Actions</span></th></tr></thead>
          <tbody>
            {#each peerList as p (p.address)}
              <tr><td class="mono"><span class="tname" title={p.address}>{p.address}</span></td><td><span class="tname">{p.client}</span></td><td class="mono" title="S seeder, C choking you, U unchoked, I interested">{flags(p)}</td>
                <td class="num">{rate(p.downloadRate)}</td><td class="num">{rate(p.uploadRate)}</td><td><Chip tone={p.via === 'TCP' ? 'info' : 'warn'}>{p.via}</Chip></td>
                <td><span class="row"><button class="btn small" aria-label={`Drop ${p.address}`} onclick={() => dropPeer(p.address)}>Drop</button><button class="btn small ghost" aria-label={`Ban ${p.address.replace(/:\d+$/, '')}`} onclick={() => banPeer(p.address)}>Ban</button></span></td></tr>
            {:else}<tr><td colspan="7" class="muted">No peers connected right now.</td></tr>{/each}
          </tbody>
        </table>
      </Panel>
    {:else if tab === 'trackers'}
      <Panel title="Trackers">
        {#snippet actions()}<span class="muted">{detail?.trackers.length ?? 0} listed</span>{/snippet}
        <table class="fixed trackers">
          <colgroup><col /><col style="width:104px" /><col style="width:84px" /><col style="width:84px" /><col style="width:90px" /></colgroup>
          <thead><tr><th>Address</th><th>State</th><th class="num">Seeds</th><th class="num">Leechers</th><th class="num">Announces</th></tr></thead>
          <tbody>
            {#each detail?.trackers ?? [] as tr (tr.url)}
              <tr><td><div class="tname mono" title={tr.url}>{tr.url}</div>{#if tr.message}<div class="muted sub">{tr.message}</div>{/if}</td>
                <td><Chip tone={tr.state === 'WORKING' ? 'ok' : tr.state === 'ERROR' ? 'bad' : 'mute'}>{tr.state.toLowerCase()}</Chip></td>
                <td class="num">{tr.seeders}</td><td class="num">{tr.leechers}</td><td class="num">{tr.announces}</td></tr>
            {:else}<tr><td colspan="5" class="muted">This torrent lists no trackers; peers are found through the DHT.</td></tr>{/each}
          </tbody>
        </table>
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
            <tr><td class="muted">State</td><td>{#if t}<Status state={t.state} />{/if}</td></tr>
            <tr><td class="muted">Fingerprint</td><td class="mono"><span class="tname" title={id}>{id}</span></td></tr>
            <tr><td class="muted">Downloaded</td><td class="mono">{bytes(t?.downloaded ?? 0)} of {bytes(t?.size ?? 0)}</td></tr>
            <tr><td class="muted">Uploaded</td><td class="mono">{bytes(t?.uploaded ?? 0)}</td></tr>
            <tr><td class="muted">Queue</td><td class="mono">#{t?.queuePosition ?? '—'}
              <span class="row" role="group" aria-label="Move in the queue"><button class="btn small ghost" onclick={() => move('top')}>Top</button><button class="btn small ghost" onclick={() => move('up')}>Up</button><button class="btn small ghost" onclick={() => move('down')}>Down</button><button class="btn small ghost" onclick={() => move('bottom')}>Bottom</button></span></td></tr>
            <tr><td class="muted">Trackers</td><td class="mono">{detail ? `${detail.trackers.filter((x) => x.state === 'WORKING').length} of ${detail.trackers.length} working` : '—'}</td></tr>
          </tbody></table>
        </Panel>
      </div>
    {/if}
  </div>
{/if}

<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Spark from '../lib/components/Spark.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import Status from '../lib/components/Status.svelte';
  import Empty from './Empty.svelte';
  import { app } from '../lib/store.svelte';
  import { bytes, eta, percent, rate } from '../lib/fmt';
  import { visiblePoll } from '../lib/visiblePoll';
  import { playerLine } from '../lib/playerLabel';
  import type { PlayerState } from '../lib/engine/types';

  const filters = [['all', 'All'], ['down', 'Downloading'], ['done', 'Complete'], ['stopped', 'Paused']] as const;
  let filter = $state<(typeof filters)[number][0]>('all');
  const q = $derived(app.query.trim().toLowerCase());
  const list = $derived(
    !q && filter === 'all' ? app.torrents : app.torrents.filter((t) => {
      if (q && !t.name.toLowerCase().includes(q)) return false;
      return filter === 'all' || (filter === 'down' && (t.state === 'DOWNLOADING' || t.state === 'QUEUED')) || (filter === 'done' && t.state === 'COMPLETED') || (filter === 'stopped' && (t.state === 'STOPPED' || t.state === 'ERROR'));
    })
  );
  const s = $derived(app.stats);
  $effect(() => visiblePoll(async () => {
    try { app.player = await app.client.get<PlayerState>('/api/player'); } catch { /* the banner says the engine is away */ }
  }, 2000));
  const film = $derived(playerLine(app.player));
  const mb = (a: number[]) => a.map((v) => v / 1024 ** 2);
  const peak = $derived(Math.max(0, ...app.down));
</script>

{#if app.loaded && app.torrents.length === 0}
  <Empty kind="torrents" />
{:else}
  <Hero title="Dashboard" kicker={s ? `${s.activeTorrents} downloading · ${s.seedingTorrents} complete · ${s.totalTorrents} torrents` : 'Waiting for the engine'} sub={s ? `${rate(s.downloadRate)} down, ${rate(s.uploadRate)} up, ${s.totalPeers} peers.` : ''} sfx="GO!">
    {#snippet actions()}<a class="btn" href="#/add"><Icon name="link" size={16} /> Add magnet</a><a class="btn primary" href="#/add"><Icon name="plus" size={16} /> Add torrent{#if app.inbox.files.length} ({app.inbox.files.length} queued){/if}</a>{/snippet}
  </Hero>

  <div class="grid cols-4">
    <Panel><div class="stat"><div class="label">Download</div><div class="value">{rate(s?.downloadRate ?? 0)}</div><div class="sub">peak {rate(peak)} this minute</div></div></Panel>
    <Panel><div class="stat"><div class="label">Upload</div><div class="value">{rate(s?.uploadRate ?? 0)}</div><div class="sub">ratio {s?.shareRatio ?? 0} overall</div></div></Panel>
    <Panel><div class="stat"><div class="label">Peers</div><div class="value">{s?.totalPeers ?? 0}</div><div class="sub">in {s?.activeTorrents ?? 0} downloading</div></div></Panel>
    <Panel><div class="stat"><div class="label">Disk free</div><div class="value">{s && s.freeSpace >= 0 ? bytes(s.freeSpace) : '—'}</div><div class="sub">where downloads are saved</div></div></Panel>
  </div>

  <div class="grid cols-2">
    <Panel title="Torrents">
      {#snippet actions()}<span class="row filters" role="group" aria-label="Show">{#each filters as [id, label]}<button class="chip-btn" class:on={filter === id} aria-pressed={filter === id} onclick={() => (filter = id)}>{label}</button>{/each}</span>{/snippet}
      <table class="fixed torrents">
        <colgroup><col class="c-name" /><col class="c-prog" /><col class="c-num" /><col class="c-num" /><col class="c-peers" /><col class="c-status" /></colgroup>
        <thead><tr><th>Name</th><th>Progress</th><th class="num">Down</th><th class="num">Up</th><th class="num peers-col">Peers</th><th>Status</th></tr></thead>
        <tbody>
          {#each list as t, i (t.hash)}
            <tr class:sel={i === 0} class="link" onclick={() => (location.hash = `#/torrent/${t.hash}/overview`)}>
              <td><a class="tname" href={`#/torrent/${t.hash}/overview`} title={t.name}>{t.name}</a><div class="muted sub">{#if t.error || t.metadataStatus}{t.error ?? t.metadataStatus}{:else if !t.size && t.state === 'STOPPED'}Resume to get the file list{:else}{bytes(t.size)} · ratio {t.downloaded ? (t.uploaded / t.downloaded).toFixed(2) : '0.00'}{/if}</div>{#if film && app.player?.hash === t.hash}<a class="sub" data-testid="now-playing" href="#/player" onclick={(e) => e.stopPropagation()}>{film}</a>{/if}</td>
              <td>
                <Bar value={t.progress} active={t.state === 'DOWNLOADING'} tone={t.state === 'COMPLETED' ? 'done' : t.state === 'STOPPED' ? 'paused' : ''} />
                <div class="muted sub">{percent(t.progress)} · {eta(t.size - t.downloaded, t.downloadRate)}</div>
              </td>
              <td class="num">{rate(t.downloadRate)}</td><td class="num">{rate(t.uploadRate)}</td><td class="num peers-col">{t.peers}</td>
              <td><Status state={t.state} metadataStatus={t.metadataStatus} />
                {#if t.state === 'ERROR' || (!t.size && t.state === 'STOPPED')}
                  <button class="btn small" disabled={!!app.changing[t.hash]} aria-busy={!!app.changing[t.hash]} onclick={(e) => { e.stopPropagation(); void app.resume(t.hash, !t.size); }}>{app.changing[t.hash] ?? 'Resume'}</button>
                {/if}</td>
            </tr>
          {:else}
            <tr><td colspan="6" class="muted">{!app.loaded ? 'Waiting for the engine…' : app.query ? `Nothing called “${app.query}”.` : 'Nothing in this view.'}</td></tr>
          {/each}
        </tbody>
      </table>
    </Panel>
    <div class="stack">
      <Panel title="Speed, last minute">
        <Spark down={mb(app.down)} up={mb(app.up)} />
        <div class="row muted legend"><span class="k-down">down</span><span class="k-up">up</span></div>
      </Panel>
      <Panel title="Reachability">
        {#if app.network}
          <div class="row wrap"><Chip tone={app.network.outcome === 'DIRECT' ? 'ok' : 'warn'}>{app.network.outcomeText}</Chip></div>
        {/if}
        <p class="muted" style="margin:0">Open the <a href="#/network">network check</a> for the details.</p>
      </Panel>
    </div>
  </div>
{/if}

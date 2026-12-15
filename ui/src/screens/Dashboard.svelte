<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Spark from '../lib/components/Spark.svelte';
  import { torrents, speedHistory } from '../lib/mock';

  const tone = { downloading: 'info', seeding: 'ok', paused: 'mute', checking: 'warn' } as const;
</script>

<div class="page-head">
  <div><h1>Dashboard</h1><p>2 downloading · 2 seeding · 6 torrents</p></div>
  <div class="row"><button class="btn">Add magnet</button><button class="btn primary">＋ Add torrent</button></div>
</div>

<div class="grid cols-4">
  <Panel><div class="stat"><div class="label">Download</div><div class="value">13.0 MB/s</div><div class="sub">peak 14.2 MB/s today</div></div></Panel>
  <Panel><div class="stat"><div class="label">Upload</div><div class="value">2.3 MB/s</div><div class="sub">ratio 0.84 overall</div></div></Panel>
  <Panel><div class="stat"><div class="label">Peers</div><div class="value">107</div><div class="sub">of 500 · 61 seeds</div></div></Panel>
  <Panel><div class="stat"><div class="label">Disk free</div><div class="value">412 GB</div><div class="sub">writes keep up: 0.8 ms avg</div></div></Panel>
</div>

<div class="grid cols-2">
  <Panel title="Torrents">
    {#snippet actions()}<span class="row"><Chip tone="info">All</Chip><Chip>Downloading</Chip><Chip>Seeding</Chip><Chip>Paused</Chip></span>{/snippet}
    <table>
      <thead><tr><th>Name</th><th>Progress</th><th class="num">Down</th><th class="num">Up</th><th class="num">Peers</th><th>Status</th></tr></thead>
      <tbody>
        {#each torrents as t, i}
          <tr class:sel={i === 0}>
            <td><div class="name">{t.name}</div><div class="muted">{t.size} · ratio {t.ratio}</div></td>
            <td style="min-width:150px">
              <Bar value={t.progress} tone={t.status === 'seeding' ? 'done' : t.status === 'paused' ? 'paused' : ''} />
              <div class="muted">{Math.round(t.progress * 100)}% · {t.eta}</div>
            </td>
            <td class="num">{t.down}</td><td class="num">{t.up}</td><td class="num">{t.peers}</td>
            <td><Chip tone={tone[t.status]}>{t.status}</Chip></td>
          </tr>
        {/each}
      </tbody>
    </table>
  </Panel>
  <div class="stack">
    <Panel title="Speed, last minute">
      <Spark down={speedHistory.down} up={speedHistory.up} />
      <div class="row muted"><span style="color:var(--accent)">━ down</span><span style="color:var(--accent2)">━ up</span></div>
    </Panel>
    <Panel title="Reachability">
      <div class="row"><Chip tone="ok">Direct connections</Chip><Chip tone="ok">uTP + TCP</Chip></div>
      <p class="muted" style="margin:0">Your node can be reached from outside, so peers can connect to you. Run <code>peernexus doctor</code> for details.</p>
    </Panel>
  </div>
</div>

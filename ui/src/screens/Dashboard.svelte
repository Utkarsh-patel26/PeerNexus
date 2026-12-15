<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Spark from '../lib/components/Spark.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import Toast from '../lib/components/Toast.svelte';
  import { torrents, speedHistory } from '../lib/mock';

  const tone = { downloading: 'info', seeding: 'ok', paused: 'mute', checking: 'warn' } as const;
</script>

<Hero title="Dashboard" kicker="2 downloading · 2 seeding · 7 torrents" sub="13.0 MB/s down, 2.3 MB/s up, 107 peers." sfx="GO!">
  {#snippet actions()}<a class="btn" href="#/add"><Icon name="link" size={16} /> Add magnet</a><a class="btn primary" href="#/add"><Icon name="plus" size={16} /> Add torrent</a>{/snippet}
</Hero>

<div class="grid cols-4">
  <Panel><div class="stat"><div class="label">Download</div><div class="value">13.0 MB/s</div><div class="sub">peak 14.2 MB/s today</div></div></Panel>
  <Panel><div class="stat"><div class="label">Upload</div><div class="value">2.3 MB/s</div><div class="sub">ratio 0.84 overall</div></div></Panel>
  <Panel><div class="stat"><div class="label">Peers</div><div class="value">107</div><div class="sub">of 500 · 61 seeds</div></div></Panel>
  <Panel><div class="stat"><div class="label">Disk free</div><div class="value">412 GB</div><div class="sub">writes keep up: 0.8 ms</div></div></Panel>
</div>

<div class="grid cols-2">
  <Panel title="Torrents">
    {#snippet actions()}<span class="row filters"><Chip tone="info">All</Chip><Chip>Downloading</Chip><Chip>Seeding</Chip><Chip>Paused</Chip></span>{/snippet}
    <table class="fixed torrents">
      <colgroup><col class="c-name" /><col class="c-prog" /><col class="c-num" /><col class="c-num" /><col class="c-peers" /><col class="c-status" /></colgroup>
      <thead><tr><th>Name</th><th>Progress</th><th class="num">Down</th><th class="num">Up</th><th class="num peers-col">Peers</th><th>Status</th></tr></thead>
      <tbody>
        {#each torrents as t, i}
          <tr class:sel={i === 0} class="link" onclick={() => (location.hash = `#/torrent/${t.id}`)}>
            <td><a class="tname" href={`#/torrent/${t.id}`} title={t.name}>{t.name}</a><div class="muted sub">{t.size} · ratio {t.ratio}</div></td>
            <td>
              <Bar value={t.progress} active={t.status === 'downloading'} tone={t.status === 'seeding' ? 'done' : t.status === 'paused' ? 'paused' : ''} />
              <div class="muted sub">{Math.round(t.progress * 100)}% · {t.eta}</div>
            </td>
            <td class="num">{t.down}</td><td class="num">{t.up}</td><td class="num peers-col">{t.peers}</td>
            <td><Chip tone={tone[t.status]}>{t.status}</Chip></td>
          </tr>
        {/each}
      </tbody>
    </table>
  </Panel>
  <div class="stack">
    <Panel title="Speed, last minute">
      <Spark down={speedHistory.down} up={speedHistory.up} />
      <div class="row muted legend"><span class="k-down">down</span><span class="k-up">up</span></div>
    </Panel>
    <Panel title="Reachability">
      <div class="row wrap"><Chip tone="ok">Direct connections</Chip><Chip tone="ok">uTP + TCP</Chip></div>
      <p class="muted" style="margin:0">Peers can connect to you. <a href="#/network">Open the network check</a> for details.</p>
    </Panel>
  </div>
</div>
<Toast />

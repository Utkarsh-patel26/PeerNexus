<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import PieceMap from '../lib/components/PieceMap.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { files, peers, pieceMap, torrents } from '../lib/mock';

  let { id = 'a1' }: { id?: string } = $props();
  const t = $derived(torrents.find((x) => x.id === id) ?? torrents[0]);
  const cells = pieceMap(180, 0.64);
  let tab = $state('Overview');
  const tabs = ['Overview', 'Files', 'Peers', 'Trackers'];
</script>

<Hero title={t.name.length > 34 ? t.name.slice(0, 31) + '…' : t.name} kicker={`${t.size} · 3 files · added today 09:41`} sub="3a2f9c…b8e1" sfx="64%">
  {#snippet actions()}<button class="btn">Pause</button><button class="btn">Open folder</button><a class="btn primary" href="#/player"><Icon name="play" size={14} /> Watch while it downloads</a>{/snippet}
</Hero>

<Panel>
  <div class="row spread">
    <div class="stat"><div class="label">Progress</div><div class="value">{Math.round(t.progress * 100)}%</div></div>
    <div class="stat"><div class="label">Down</div><div class="value">{t.down}</div></div>
    <div class="stat"><div class="label">Up</div><div class="value">{t.up}</div></div>
    <div class="stat"><div class="label">Peers</div><div class="value">{t.peers}</div><div class="sub">{t.seeds} seeds</div></div>
    <div class="stat"><div class="label">Left</div><div class="value">{t.eta}</div></div>
  </div>
  <Bar value={t.progress} active />
</Panel>

<div class="tabs" role="tablist">
  {#each tabs as name}<button role="tab" aria-selected={tab === name} onclick={() => (tab = name)}>{name}</button>{/each}
</div>

<div class="grid cols-2">
  <Panel title="Pieces">
    {#snippet actions()}<span class="muted">180 pieces · 1 MiB each</span>{/snippet}
    <PieceMap {cells} />
    <div class="row muted legend wrap"><span class="k-have">have</span><span class="k-get">downloading</span><span class="k-miss">missing</span></div>
  </Panel>
  <Panel title="Files">
    <table class="fixed">
      <colgroup><col /><col style="width:92px" /><col style="width:84px" /></colgroup>
      <thead><tr><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
      <tbody>
        {#each files as f}
          <tr><td><div class="tname" title={f.path}>{f.path}</div><Bar value={f.progress} tone={f.progress === 1 ? 'done' : ''} /></td><td class="num">{f.size}</td><td>{f.priority}</td></tr>
        {/each}
      </tbody>
    </table>
  </Panel>
</div>

<Panel title="Peers">
  {#snippet actions()}<Chip tone="ok">57 connected</Chip><Chip>TCP first, uTP when needed</Chip>{/snippet}
  <table class="fixed">
    <colgroup><col style="width:25%" /><col /><col style="width:80px" /><col style="width:140px" /><col style="width:110px" /><col style="width:100px" /><col style="width:70px" /></colgroup>
    <thead><tr><th>Address</th><th>Client</th><th>Flags</th><th>Has</th><th class="num">Down</th><th class="num">Up</th><th>Via</th></tr></thead>
    <tbody>
      {#each peers as p}
        <tr><td class="mono"><span class="tname" title={p.address}>{p.address}</span></td><td><span class="tname">{p.client}</span></td><td class="mono">{p.flags}</td>
          <td><Bar value={p.progress} tone={p.progress === 1 ? 'done' : ''} /></td>
          <td class="num">{p.down}</td><td class="num">{p.up}</td><td><Chip tone={p.via === 'TCP' ? 'info' : 'warn'}>{p.via}</Chip></td></tr>
      {/each}
    </tbody>
  </table>
</Panel>

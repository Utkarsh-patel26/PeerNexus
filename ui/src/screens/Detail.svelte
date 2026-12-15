<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import { files, peers, pieceMap, torrents } from '../lib/mock';

  const t = torrents[0];
  const cells = pieceMap();
  let tab = $state('Overview');
  const tabs = ['Overview', 'Files', 'Peers', 'Trackers'];
</script>

<div class="page-head">
  <div>
    <h1>{t.name}</h1>
    <p>{t.size} · 3 files · added today 09:41 · <span class="mono">3a2f…b8e1</span></p>
  </div>
  <div class="row"><button class="btn">Pause</button><button class="btn">Open folder</button><button class="btn primary">▶ Watch while it downloads</button></div>
</div>

<Panel>
  <div class="row" style="justify-content:space-between"><div class="stat"><div class="label">Progress</div><div class="value">64%</div></div>
    <div class="stat"><div class="label">Down</div><div class="value">{t.down}</div></div>
    <div class="stat"><div class="label">Up</div><div class="value">{t.up}</div></div>
    <div class="stat"><div class="label">Peers</div><div class="value">{t.peers}</div><div class="sub">{t.seeds} seeds</div></div>
    <div class="stat"><div class="label">Left</div><div class="value">{t.eta}</div></div></div>
  <Bar value={t.progress} />
</Panel>

<div class="tabs" role="tablist">
  {#each tabs as name}<button role="tab" aria-selected={tab === name} onclick={() => (tab = name)}>{name}</button>{/each}
</div>

<div class="grid cols-2">
  <Panel title="Pieces">
    {#snippet actions()}<span class="muted">240 pieces · 1 MiB each</span>{/snippet}
    <div class="pieces" role="img" aria-label="Piece map: 64% of the pieces are complete">
      {#each cells as c}<i class={c === 2 ? 'c' : c === 1 ? 'd' : ''}></i>{/each}
    </div>
    <div class="row muted"><span style="color:var(--accent)">■ have</span><span style="color:var(--accent2)">■ downloading</span><span>□ missing</span></div>
  </Panel>
  <Panel title="Files">
    <table>
      <thead><tr><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
      <tbody>
        {#each files as f}
          <tr><td><div class="name">{f.path}</div><Bar value={f.progress} tone={f.progress === 1 ? 'done' : ''} /></td><td class="num">{f.size}</td><td>{f.priority}</td></tr>
        {/each}
      </tbody>
    </table>
  </Panel>
</div>

<Panel title="Peers">
  {#snippet actions()}<Chip tone="ok">57 connected</Chip><Chip>TCP first, uTP when needed</Chip>{/snippet}
  <table>
    <thead><tr><th>Address</th><th>Client</th><th>Flags</th><th>Has</th><th class="num">Down</th><th class="num">Up</th><th>Via</th></tr></thead>
    <tbody>
      {#each peers as p}
        <tr><td class="mono">{p.address}</td><td>{p.client}</td><td class="mono">{p.flags}</td>
          <td style="min-width:110px"><Bar value={p.progress} tone={p.progress === 1 ? 'done' : ''} /></td>
          <td class="num">{p.down}</td><td class="num">{p.up}</td><td><Chip tone={p.via === 'TCP' ? 'info' : 'warn'}>{p.via}</Chip></td></tr>
      {/each}
    </tbody>
  </table>
</Panel>

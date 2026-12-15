<script lang="ts">
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { filesAdd } from '../lib/mock';

  let checked = $state(filesAdd.map((f) => f.on));
  let source = $state('Torrent file');
  const sources = ['Torrent file', 'Magnet link', 'Web address'];
</script>

<div class="scrim">
  <div class="sheet" role="dialog" aria-modal="true" aria-label="Add torrent">
    <header class="sheet-head"><h2>Add torrent</h2><a class="btn small ghost" href="#/dashboard" aria-label="Close"><Icon name="x" size={14} /></a></header>
    <div class="tabs" role="tablist">{#each sources as s}<button role="tab" aria-selected={source === s} onclick={() => (source = s)}>{s}</button>{/each}</div>
    <div class="drop"><Icon name="down" size={26} /><div><b>ubuntu-24.04.5-live-server-amd64.iso.torrent</b><div class="muted">read: 3 files, 3.80 GB, 6 trackers · <span class="mono">3a2f9c…b8e1</span></div></div><button class="btn small">Change</button></div>
    <div class="field-row"><label for="dest">Save to</label><div class="row"><input id="dest" class="input" style="flex:1" value="D:\Downloads\PeerNexus" /><button class="btn small"><Icon name="folder" size={14} /> Browse</button></div></div>
    <h3>Choose files <span class="muted">· {checked.filter(Boolean).length} of {filesAdd.length} selected · 3.80 GB</span></h3>
    <table class="fixed files-pick">
      <colgroup><col style="width:36px" /><col /><col style="width:92px" /><col style="width:130px" /></colgroup>
      <thead><tr><th></th><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
      <tbody>
        {#each filesAdd as f, i}
          <tr><td><input type="checkbox" bind:checked={checked[i]} aria-label={`Download ${f.path}`} /></td>
            <td><span class="tname" title={f.path}>{f.path}</span></td><td class="num">{f.size}</td>
            <td><select class="input compact" aria-label="Priority"><option>Normal</option><option>High</option><option>Low</option></select></td></tr>
        {/each}
      </tbody>
    </table>
    <div class="row wrap"><Chip tone="info">Start right away</Chip><Chip>Sequential for streaming: off</Chip><Chip tone="ok">412 GB free</Chip></div>
    <footer class="sheet-foot"><a class="btn" href="#/dashboard">Cancel</a><a class="btn primary" href="#/dashboard"><Icon name="down" size={16} /> Start download</a></footer>
  </div>
</div>

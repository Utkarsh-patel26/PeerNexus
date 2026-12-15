<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import { recipients } from '../lib/mock';

  let priv = $state(true);
  const tone = { downloading: 'info', waiting: 'mute', done: 'ok' } as const;
</script>

<div class="page-head">
  <div><h1>Share</h1><p>Give someone a link. They need nothing but this app, and the file goes straight from your computer to theirs.</p></div>
</div>

<div class="grid cols-2e">
  <Panel title="New share">
    <div class="stack">
      <div class="row"><div class="input" style="flex:1">holiday photos/  <span class="muted">· 142 files · 1.4 GB</span></div><button class="btn">Choose…</button></div>
      <div class="row">
        <button class="switch" class:on={priv} role="switch" aria-checked={priv} aria-label="Private share" onclick={() => (priv = !priv)}></button>
        <div><b>Private</b> — encrypted; only someone holding the whole link can read it. <span class="muted">The key is in the link and is never sent to a tracker.</span></div>
      </div>
      <div class="row wrap"><Chip tone="ok">Direct connection likely</Chip><Chip>Relay as a fallback</Chip><Chip tone="info">Stops when you press stop</Chip></div>
      <button class="btn primary">Create the link</button>
    </div>
  </Panel>

  <Panel title="Your link">
    <div class="link-box">peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix?n=kwp3xrbvytx45ph4iza7jl7huuu2u6qw&amp;k=a1c9…&amp;p=203.0.113.17:51000</div>
    <div class="row">
      <div class="qr" role="img" aria-label="QR code of the link"></div>
      <div class="stack">
        <button class="btn primary">Copy link</button>
        <button class="btn">Show QR full size</button>
        <span class="muted">Anyone with this link can download until you stop sharing.</span>
      </div>
    </div>
  </Panel>
</div>

<div class="grid cols-2e">
  <Panel title="Who is getting it">
    <table>
      <thead><tr><th>Recipient</th><th>Progress</th><th>State</th></tr></thead>
      <tbody>
        {#each recipients as r}
          <tr><td><div class="name">{r.name}</div><div class="muted">{r.since}</div></td>
            <td style="min-width:140px"><Bar value={r.progress} tone={r.progress === 1 ? 'done' : ''} /></td>
            <td><Chip tone={tone[r.state as keyof typeof tone]}>{r.state}</Chip></td></tr>
        {/each}
      </tbody>
    </table>
  </Panel>
  <Panel title="Watch party">
    <p style="margin:0">Press play together. Everyone's video stays within a fraction of a second, even while it is still downloading.</p>
    <div class="row wrap"><Chip tone="ok">Host · you</Chip><Chip>3 in the room</Chip><Chip tone="info">spread under 0.2 s</Chip></div>
    <div class="row"><button class="btn primary">Open a room</button><button class="btn">Join with a link</button></div>
  </Panel>
</div>

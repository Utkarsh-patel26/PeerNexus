<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Qr from '../lib/components/Qr.svelte';
  import { recipients } from '../lib/mock';
  import { SAMPLE_LINK } from '../lib/qr';

  let priv = $state(true);
  const tone = { downloading: 'info', waiting: 'mute', done: 'ok' } as const;
</script>

<Hero title="Shares" kicker="Private links, straight from your computer" sub="They need nothing but this app." sfx="SEND">
  {#snippet actions()}<button class="btn primary">New share</button>{/snippet}
</Hero>

<div class="grid cols-2e">
  <Panel title="New share">
    <div class="stack">
      <div class="row"><div class="input grow"><span class="tname" title="holiday photos/">holiday photos/</span></div><button class="btn">Choose…</button></div>
      <div class="muted">142 files · 1.4 GB</div>
      <div class="row">
        <button class="switch" class:on={priv} role="switch" aria-checked={priv} aria-label="Private share" onclick={() => (priv = !priv)}></button>
        <div><b>Private</b> — encrypted; only someone holding the whole link can read it. <span class="muted">The key is in the link, never sent to a tracker.</span></div>
      </div>
      <div class="row wrap"><Chip tone="ok">Direct connection likely</Chip><Chip>Relay as a fallback</Chip><Chip tone="info">Stops when you press stop</Chip></div>
      <button class="btn primary">Create the link</button>
    </div>
  </Panel>

  <Panel title="Your link">
    <div class="link-box">{SAMPLE_LINK}</div>
    <div class="row start">
      <Qr text={SAMPLE_LINK} label="QR code of the share link" />
      <div class="stack">
        <button class="btn primary">Copy link</button>
        <button class="btn">Show QR full size</button>
        <span class="muted">Anyone with this link can download until you stop sharing.</span>
      </div>
    </div>
  </Panel>
</div>

<Panel title="Who is getting it">
  <table class="fixed">
    <colgroup><col /><col style="width:30%" /><col style="width:130px" /></colgroup>
    <thead><tr><th>Recipient</th><th>Progress</th><th>State</th></tr></thead>
    <tbody>
      {#each recipients as r}
        <tr><td><div class="tname">{r.name}</div><div class="muted sub">{r.since}</div></td>
          <td><Bar value={r.progress} active={r.state === 'downloading'} tone={r.progress === 1 ? 'done' : ''} /></td>
          <td><Chip tone={tone[r.state as keyof typeof tone]}>{r.state}</Chip></td></tr>
      {/each}
    </tbody>
  </table>
</Panel>

<script lang="ts">
  import { modal } from '../modal';
  import { app } from '../store.svelte';
  import { bytes, shortHash } from '../fmt';
  import Icon from './Icon.svelte';

  const l = $derived(app.incoming);
  const title = $derived(!l ? '' : l.kind === 'magnet' ? 'Magnet link' : l.kind === 'peernexus' ? 'PeerNexus share' : '.torrent address');
  function add() {
    if (!l) return;
    app.incoming = null;
    location.hash = `#/add?link=${encodeURIComponent(l.raw)}`;
  }
  function close() {
    app.incoming = null;
    app.pendingInvite = '';
    if (location.hash.startsWith('#/incoming')) location.hash = '#/dashboard';
  }

  function reviewInvite() {
    const invite = app.pendingInvite;
    app.pendingInvite = '';
    app.openLink(invite);
  }
</script>


{#if app.pendingInvite}
  <div class="scrim" role="presentation">
    <div use:modal={close} class="sheet incoming" role="dialog" aria-modal="true" aria-label="Watch party invitation">
      <h2>Watch party invitation</h2>
      <p>Review the invite in Watch party. You choose whether to join.</p>
      <footer class="sheet-foot">
        <button class="btn" onclick={close}>Not now</button>
        <button class="btn primary" onclick={reviewInvite}>Review invite</button>
      </footer>
    </div>
  </div>
{:else if l}
  <div class="scrim" role="presentation">
    <div use:modal={close} class="sheet incoming" role="dialog" aria-modal="true" aria-label="A link was opened">
      <div class="sheet-head"><h2>A link was opened</h2><button class="btn small ghost" aria-label="Close" onclick={close}><Icon name="x" size={14} /></button></div>
      <dl class="facts">
        <dt>What</dt><dd><span class="chip info">{title}</span> {#if l.kind === 'peernexus'}{l.encrypted ? 'private, end-to-end encrypted' : 'public'}{/if}</dd>
        {#if l.kind === 'magnet'}
          <dt>Name</dt><dd class="tname" title={l.name ?? ''}>{l.name ?? 'No name in the link; it comes with the file list'}</dd>
          <dt>Size</dt><dd>{l.size ? bytes(l.size) : 'Not in the link; shown with the file list'}</dd>
          <dt>Fingerprint</dt><dd class="mono">{shortHash(l.hash)}</dd>
          <dt>Trackers</dt><dd>{l.trackers ? `${l.trackers} listed` : 'none listed, peers are found through the DHT'}</dd>
        {:else if l.kind === 'peernexus'}
          <dt>Share</dt><dd class="mono">{l.id.slice(0, 8)}…{l.id.slice(-4)}</dd>
          <dt>From</dt><dd>{l.peers ? `${l.peers} address${l.peers === 1 ? '' : 'es'} in the link` : 'found through the relay'}</dd>
          <dt>Size</dt><dd>Shown with the file list</dd>
        {:else}
          <dt>Name</dt><dd class="tname" title={l.name}>{l.name}</dd>
          <dt>From</dt><dd>{l.host}</dd>
          <dt>Size</dt><dd>Shown with the file list</dd>
        {/if}
      </dl>
      <p class="muted">Nothing is downloaded yet. Next you choose which files you want, and where to save them.</p>
      <footer class="sheet-foot"><button class="btn" onclick={close}>Not now</button><button class="btn primary" onclick={add}><Icon name="files" size={16} /> Choose files</button></footer>
    </div>
  </div>
{/if}

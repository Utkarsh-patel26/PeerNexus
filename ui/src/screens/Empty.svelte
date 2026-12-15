<script lang="ts">
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';

  let { kind }: { kind: 'torrents' | 'shares' } = $props();
</script>

<Hero title={kind === 'torrents' ? 'Dashboard' : 'Shares'} kicker={kind === 'torrents' ? '0 torrents' : '0 shares'} sub={kind === 'torrents' ? 'Nothing here yet.' : 'You are not sharing anything.'} sfx="…" />

<section class="panel empty">
  <svg class="empty-art" viewBox="0 0 240 160" aria-hidden="true">
    {#if kind === 'torrents'}
      <path d="M40,70 L120,28 L200,70 V130 H40Z" fill="none" stroke="var(--line-strong)" stroke-width="3" stroke-linejoin="round" />
      <path d="M40,70 L120,108 L200,70 M120,108 V130" fill="none" stroke="var(--line-strong)" stroke-width="3" stroke-linejoin="round" />
      <g class="spin-slow"><circle cx="120" cy="64" r="18" fill="var(--accent)" opacity="0.85" /><path d="M120,54 V74 M112,66 L120,74 L128,66" stroke="var(--on-accent)" stroke-width="3.4" fill="none" stroke-linecap="round" stroke-linejoin="round" /></g>
    {:else}
      <circle cx="70" cy="86" r="24" fill="none" stroke="var(--line-strong)" stroke-width="3" /><circle cx="170" cy="50" r="18" fill="none" stroke="var(--line-strong)" stroke-width="3" /><circle cx="170" cy="120" r="18" fill="none" stroke="var(--line-strong)" stroke-width="3" />
      <path d="M92,76 L154,56 M92,96 L154,114" stroke="var(--accent)" stroke-width="3" stroke-dasharray="6 7" fill="none" stroke-linecap="round" />
      <circle cx="70" cy="86" r="9" fill="var(--accent)" />
    {/if}
  </svg>
  <h2>{kind === 'torrents' ? 'No torrents yet' : 'Nothing shared yet'}</h2>
  <p class="muted">{kind === 'torrents' ? 'Add a .torrent file, paste a magnet link, or drop a file here.' : 'Choose a file or folder and PeerNexus makes a link. The receiver needs only this app.'}</p>
  <div class="row">
    {#if kind === 'torrents'}<a class="btn primary" href="#/add"><Icon name="plus" size={16} /> Add torrent</a><a class="btn" href="#/add"><Icon name="link" size={16} /> Paste magnet</a>
    {:else}<a class="btn primary" href="#/shares"><Icon name="shares" size={16} /> Share a file</a><a class="btn" href="#/shares">Open a link someone sent</a>{/if}
  </div>
</section>

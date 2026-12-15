<script lang="ts">
  import type { Snippet } from 'svelte';
  import { theme } from '../theme.svelte';
  import { themes } from '../themes';

  let { route, children }: { route: string; children: Snippet } = $props();

  const items = [
    { id: 'dashboard', label: 'Dashboard', ico: '◧' },
    { id: 'torrent', label: 'Torrent', ico: '▤' },
    { id: 'share', label: 'Share', ico: '⇪' },
    { id: 'settings', label: 'Settings', ico: '⚙' },
    { id: 'design', label: 'Design', ico: '✦' }
  ];
</script>

<div class="app">
  <aside class="side">
    <div class="brand"><span class="mark">P</span> PeerNexus</div>
    <nav class="nav" aria-label="Main">
      {#each items as item}
        <a href={`#/${item.id}`} aria-current={route === item.id ? 'page' : undefined}>
          <span class="ico">{item.ico}</span>{item.label}
        </a>
      {/each}
    </nav>
    <div class="foot">Mockup · no engine connected<br />v1.0.0-preview</div>
  </aside>
  <div>
    <header class="top">
      <label class="search"><span aria-hidden="true">⌕</span><input placeholder="Search torrents, files, peers" aria-label="Search" /></label>
      <span class="spacer"></span>
      <span class="speed"><span>▼ <b>13.0 MB/s</b></span><span>▲ <b>2.3 MB/s</b></span></span>
      <select class="theme-pick" aria-label="Theme" value={theme.id} onchange={(e) => theme.set(e.currentTarget.value)}>
        {#each themes as t}<option value={t.id}>{t.name}</option>{/each}
      </select>
    </header>
    <main class="main">{@render children()}</main>
  </div>
</div>

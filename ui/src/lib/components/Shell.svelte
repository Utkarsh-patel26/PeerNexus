<script lang="ts">
  import type { Snippet } from 'svelte';
  import { theme } from '../theme.svelte';
  import { fx } from '../fx.svelte';
  import { app } from '../store.svelte';
  import { themes } from '../themes';
  import { rate } from '../fmt';
  import Backdrop from './Backdrop.svelte';
  import Banner from './Banner.svelte';
  import Icon from './Icon.svelte';

  let { route, nav, children }: { route: string; nav: string; children: Snippet } = $props();

  const items = [
    { id: 'dashboard', label: 'Dashboard' },
    { id: 'shares', label: 'Shares' },
    { id: 'party', label: 'Watch party' },
    { id: 'network', label: 'Network' },
    { id: 'settings', label: 'Settings' }
  ];
  let collapsed = $state(localStorage.getItem('peernexus.collapsed') === '1');
  function toggle() {
    collapsed = !collapsed;
    localStorage.setItem('peernexus.collapsed', collapsed ? '1' : '0');
  }
  const wipe = $derived(fx.motion && theme.current.motion === 'ink-wipe');
  const status = $derived(
    app.connection === 'online' ? (app.isDemo ? 'Design preview, demo data' : 'Engine connected')
      : app.connection === 'reconnecting' ? 'Engine disconnected'
      : app.connection === 'locked' ? 'Engine locked' : 'Connecting…'
  );
</script>

<Backdrop />
<div class="app" class:collapsed>
  <aside class="side">
    <div class="brand"><span class="mark" aria-hidden="true">P</span><span class="label">PeerNexus</span></div>
    <nav class="nav" aria-label="Main">
      {#each items as item}
        <a href={`#/${item.id}`} title={item.label} aria-label={item.label} aria-current={nav === item.id ? 'page' : undefined}>
          <Icon name={item.id} /><span class="label">{item.label}</span>
        </a>
      {/each}
    </nav>
    <button class="collapse" onclick={toggle} aria-label={collapsed ? 'Expand the sidebar' : 'Collapse the sidebar'} title={collapsed ? 'Expand' : 'Collapse'}>
      <Icon name={collapsed ? 'expand' : 'collapse'} /><span class="label">Collapse</span>
    </button>
    <div class="foot label conn {app.connection}" role="status"><span class="dot" aria-hidden="true"></span>{status}</div>
  </aside>
  <div class="col">
    <header class="top">
      <a class="brand phone-brand" href="#/dashboard" aria-label="PeerNexus, dashboard"><span class="mark" aria-hidden="true">P</span><span>PeerNexus</span></a>
      <label class="search"><Icon name="search" size={16} /><input placeholder="Search torrents" aria-label="Search torrents" bind:value={app.query} onfocus={() => { if (!location.hash.startsWith('#/dashboard') && location.hash !== '' ) location.hash = '#/dashboard'; }} /></label>
      <button class="btn small palette-btn" onclick={() => (app.paletteOpen = true)} aria-label="Open the command palette" title="Command palette (Ctrl+K)"><Icon name="cmd" size={14} /><kbd>Ctrl K</kbd></button>
      <span class="spacer"></span>
      <span class="speed"><span><Icon name="down" size={14} /> <b>{rate(app.stats?.downloadRate ?? 0)}</b></span><span><Icon name="up" size={14} /> <b>{rate(app.stats?.uploadRate ?? 0)}</b></span></span>
      <label class="fx" title="Effects: 0 turns every animation off"><span>FX</span>
        <input type="range" min="0" max="100" value={fx.level} oninput={(e) => fx.set(Number(e.currentTarget.value))} aria-label="Effects level" />
        <output>{fx.reduced ? 'off' : fx.level}</output></label>
      <select class="theme-pick" aria-label="Theme" value={theme.id} onchange={(e) => theme.set(e.currentTarget.value)}>
        {#each themes as t}<option value={t.id}>{t.name}</option>{/each}
      </select>
    </header>
    <Banner />
    {#key route}
      {#if wipe}<div class="wipe" aria-hidden="true"></div>{/if}
      <main class="main page">{@render children()}</main>
    {/key}
  </div>
  <nav class="tabbar" aria-label="Main (phone)">
    {#each items as item}
      <a href={`#/${item.id}`} aria-label={item.label} aria-current={nav === item.id ? 'page' : undefined}><Icon name={item.id} size={22} /><span>{item.label.split(' ')[0]}</span></a>
    {/each}
  </nav>
</div>

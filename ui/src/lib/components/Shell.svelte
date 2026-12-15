<script lang="ts">
  import type { Snippet } from 'svelte';
  import { theme } from '../theme.svelte';
  import { fx } from '../fx.svelte';
  import { themes } from '../themes';
  import Backdrop from './Backdrop.svelte';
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
</script>

<Backdrop />
<div class="app" class:collapsed>
  <aside class="side">
    <div class="brand"><span class="mark">P</span><span class="label">PeerNexus</span></div>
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
    <div class="foot label">Design preview<br />no engine connected</div>
  </aside>
  <div class="col">
    <header class="top">
      <label class="search"><Icon name="search" size={16} /><input placeholder="Search torrents, files, peers" aria-label="Search" /></label>
      <span class="spacer"></span>
      <span class="speed"><span><Icon name="down" size={14} /> <b>13.0 MB/s</b></span><span><Icon name="up" size={14} /> <b>2.3 MB/s</b></span></span>
      <label class="fx" title="Effects: 0 turns every animation off"><span>FX</span>
        <input type="range" min="0" max="100" value={fx.level} oninput={(e) => fx.set(Number(e.currentTarget.value))} aria-label="Effects level" />
        <output>{fx.reduced ? 'off' : fx.level}</output></label>
      <select class="theme-pick" aria-label="Theme" value={theme.id} onchange={(e) => theme.set(e.currentTarget.value)}>
        {#each themes as t}<option value={t.id}>{t.name}</option>{/each}
      </select>
    </header>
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

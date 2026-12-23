<script lang="ts">
  import './lib/fonts';
  import Shell from './lib/components/Shell.svelte';
  import Backdrop from './lib/components/Backdrop.svelte';
  import Dashboard from './screens/Dashboard.svelte';
  import Detail from './screens/Detail.svelte';
  import AddSheet from './screens/AddSheet.svelte';
  import Player from './screens/Player.svelte';
  import Shares from './screens/Shares.svelte';
  import Network from './screens/Network.svelte';
  import Settings from './screens/Settings.svelte';
  import Setup from './screens/Setup.svelte';
  import Banner from './lib/components/Banner.svelte';
  import Empty from './screens/Empty.svelte';
  import { theme } from './lib/theme.svelte';
  import { fx } from './lib/fx.svelte';
  import { untrack } from 'svelte';
  import { startAmbient } from './lib/ambient';
  import { app } from './lib/store.svelte';
  import DropOverlay from './lib/components/DropOverlay.svelte';
  import Palette from './lib/components/Palette.svelte';
  import ToastHost from './lib/components/ToastHost.svelte';
  import PasteMenu from './lib/components/PasteMenu.svelte';
  import Incoming from './lib/components/Incoming.svelte';

  const SECTIONS = ['dashboard', 'shares', 'party', 'network', 'settings'];

  /** `#/torrent/<hash>/files`, `#/add?link=…`, ... ; the design guide is a developer route, not in the navigation and not in a release build. */
  function parse() {
    const [path, query = ''] = location.hash.replace(/^#\/?/, '').split('?');
    const [name, arg, sub] = path.split('/');
    const dev = import.meta.env.DEV || localStorage.getItem('peernexus.dev') === '1';
    return { name: name === 'design' && !dev ? 'dashboard' : name || 'dashboard', arg, sub, params: new URLSearchParams(query) };
  }

  let current = $state(parse());
  $effect(() => theme.apply());
  $effect(() => { if (theme.entering && !fx.motion) theme.finishEntrance(); });
  $effect(() => fx.apply());
  $effect(() => (fx.motion ? startAmbient() : undefined));
  $effect(() => app.start());
  $effect(() => {
    const onHash = () => {
      theme.finishEntrance();
      current = parse();
      // The sidebar keeps the section the person came from while they look at one torrent or the player
      if (SECTIONS.includes(current.name)) app.section = current.name;
    };
    untrack(onHash);
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  });
  // A link handed over from outside (the shell, a browser handler): show what it is before adding anything
  $effect(() => { if (current.name === 'incoming' && link) untrack(() => app.enqueueLink(link)); });
  $effect(() => { const q = new URLSearchParams(location.search).get('link'); if (q) { history.replaceState(null, '', location.pathname); location.hash = `#/incoming?link=${encodeURIComponent(q)}`; } });
  // First run: ask three questions once
  $effect(() => { if (!app.isDemo && !localStorage.getItem('peernexus.setup') && app.loaded && app.torrents.length === 0 && current.name === 'dashboard') location.hash = '#/setup'; });

  const nav = $derived(
    SECTIONS.includes(current.name) ? current.name
    : ({ 'empty-torrents': 'dashboard', 'empty-shares': 'shares', design: 'none' } as Record<string, string>)[current.name] ?? app.section
  );
  let showing = $state('');
  $effect(() => {
    const ready = app.selection?.hash;
    if (!ready || showing !== ready) showing = '';
    if (showing || !fx.focused || fx.hidden || app.paletteOpen || app.incoming || app.pendingInvite ||
        current.name === 'add' || current.name === 'setup' || location.hash.startsWith('#/add')) return;
    const next = app.arrivals[0];
    if (next?.kind === 'link') untrack(() => app.presentLink(next.raw));
    else if (ready) showing = ready;
  });
  // Keep the title stable while hidden. The desktop shell flashes its taskbar icon on a title change.
  const attention = $derived((fx.hidden || !fx.focused) && app.arrivals.some(item => item.kind === 'link' || item.hash !== showing));
  $effect(() => {
    if (!attention) return;
    const previous = document.title;
    document.title = 'Choose files | PeerNexus';
    return () => { document.title = previous; };
  });
  const link = $derived(current.params.get('link') ?? '');
</script>

<DropOverlay />
<Palette />
<ToastHost />
<Incoming />
<PasteMenu />
{#if current.name === 'add'}{#key link}<AddSheet {link} />{/key}{/if}
{#if app.selection && showing === app.selection.hash}
  {#key app.selection.hash}<AddSheet ready={app.selection} />{/key}
{/if}

{#if current.name === 'setup'}
  <Backdrop />
  <Banner />
  <Setup />
{:else}
  <Shell route={current.name === 'add' ? 'dashboard' : current.name + (current.arg ?? '')} {nav}>
    {#if current.name === 'torrent'}<Detail id={current.arg} tab={current.sub ?? 'overview'} back={`#/${app.section}`} />
    {:else if current.name === 'incoming'}<Dashboard />
    {:else if current.name === 'player'}<Player />
    {:else if current.name === 'shares'}<Shares />
    {:else if current.name === 'party'}
      {#await import('./screens/Party.svelte')}
        <p role="status">Loading view...</p>
      {:then module}
        <module.default />
      {:catch}
        <p role="alert">This view could not load. <button onclick={() => location.reload()}>Reload</button></p>
      {/await}
    {:else if current.name === 'network'}<Network />
    {:else if current.name === 'settings'}<Settings />
    {:else if current.name === 'empty-torrents'}<Empty kind="torrents" />
    {:else if current.name === 'empty-shares'}<Empty kind="shares" />
    {:else if current.name === 'design'}
      {#await import('./screens/Design.svelte')}
        <p role="status">Loading view...</p>
      {:then module}
        <module.default />
      {:catch}
        <p role="alert">This view could not load. <button onclick={() => location.reload()}>Reload</button></p>
      {/await}
    {:else}<Dashboard />{/if}
  </Shell>
{/if}

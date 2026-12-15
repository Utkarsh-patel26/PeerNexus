<script lang="ts">
  import './lib/fonts';
  import Shell from './lib/components/Shell.svelte';
  import Backdrop from './lib/components/Backdrop.svelte';
  import Dashboard from './screens/Dashboard.svelte';
  import Detail from './screens/Detail.svelte';
  import AddSheet from './screens/AddSheet.svelte';
  import Player from './screens/Player.svelte';
  import Shares from './screens/Shares.svelte';
  import Party from './screens/Party.svelte';
  import Network from './screens/Network.svelte';
  import Settings from './screens/Settings.svelte';
  import Setup from './screens/Setup.svelte';
  import Empty from './screens/Empty.svelte';
  import Design from './screens/Design.svelte';
  import { theme } from './lib/theme.svelte';
  import { fx } from './lib/fx.svelte';
  import { startAmbient } from './lib/ambient';

  /** `#/torrent/a1`, `#/add`, ... ; the design guide is a developer route, not in the navigation and not in a release build. */
  function parse() {
    const [path] = location.hash.replace(/^#\/?/, '').split('?');
    const [name, arg] = path.split('/');
    const dev = import.meta.env.DEV || localStorage.getItem('peernexus.dev') === '1';
    return { name: name === 'design' && !dev ? 'dashboard' : name || 'dashboard', arg };
  }

  let current = $state(parse());
  $effect(() => theme.apply());
  $effect(() => fx.apply());
  $effect(() => (fx.motion ? startAmbient() : undefined));
  $effect(() => {
    const onHash = () => (current = parse());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  });

  const nav = $derived(
    ({ torrent: 'dashboard', add: 'dashboard', player: 'dashboard', 'empty-torrents': 'dashboard', 'empty-shares': 'shares', design: 'none' } as Record<string, string>)[current.name] ?? current.name
  );
</script>

{#if current.name === 'setup'}
  <Backdrop />
  <Setup />
{:else}
  <Shell route={current.name + (current.arg ?? '')} {nav}>
    {#if current.name === 'torrent'}<Detail id={current.arg} />
    {:else if current.name === 'add'}<Dashboard /><AddSheet />
    {:else if current.name === 'player'}<Player />
    {:else if current.name === 'shares'}<Shares />
    {:else if current.name === 'party'}<Party />
    {:else if current.name === 'network'}<Network />
    {:else if current.name === 'settings'}<Settings />
    {:else if current.name === 'empty-torrents'}<Empty kind="torrents" />
    {:else if current.name === 'empty-shares'}<Empty kind="shares" />
    {:else if current.name === 'design'}<Design />
    {:else}<Dashboard />{/if}
  </Shell>
{/if}

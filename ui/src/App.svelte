<script lang="ts">
  import Shell from './lib/components/Shell.svelte';
  import Dashboard from './screens/Dashboard.svelte';
  import Detail from './screens/Detail.svelte';
  import Share from './screens/Share.svelte';
  import Settings from './screens/Settings.svelte';
  import Design from './screens/Design.svelte';
  import { theme } from './lib/theme.svelte';

  const screens = { dashboard: Dashboard, torrent: Detail, share: Share, settings: Settings, design: Design } as const;
  type Route = keyof typeof screens;

  function parse(): Route {
    const name = location.hash.replace(/^#\/?/, '').split('?')[0];
    return (name in screens ? name : 'dashboard') as Route;
  }

  let route = $state<Route>(parse());
  $effect(() => theme.apply());
  $effect(() => {
    const onHash = () => (route = parse());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  });
  const Screen = $derived(screens[route]);
</script>

<Shell {route}><Screen /></Shell>

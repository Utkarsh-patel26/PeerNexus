<script lang="ts">
  import { onMount } from 'svelte';
  import Panel from '../lib/components/Panel.svelte';
  import ThemeCards from '../lib/components/ThemeCards.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import InstallHelp from '../lib/components/InstallHelp.svelte';
  import { app } from '../lib/store.svelte';
  import { bytes } from '../lib/fmt';

  let folder = $state(String(app.settings?.downloadDirectory ?? ''));
  let failure = $state('');
  async function loadFolder() {
    failure = '';
    try {
      const x = await app.client.get<Record<string, string>>('/api/settings');
      app.settings = x;
      folder ||= String(x.downloadDirectory ?? '');
    } catch (e) { failure = (e as Error).message; }
  }
  onMount(() => { if (!folder) void loadFolder(); });
  async function finish() {
    // never go on with a folder nobody has seen
    if (!folder.trim()) { app.toast('error', 'Enter a download folder to continue'); return; }
    if (folder && folder !== app.settings?.downloadDirectory) {
      try { await app.client.put('/api/settings', { downloadDirectory: folder }); } catch (e) { app.toast('error', (e as Error).message); return; }
    }
    localStorage.setItem('peernexus.setup', 'done');
    location.hash = '#/dashboard';
  }
</script>

<main class="setup page">
  <div class="setup-head">
    <div class="brand big"><span class="mark">P</span><span>PeerNexus</span></div>
    <h1 class="hero-title"><span>Set up PeerNexus</span></h1>
    <ol class="steps" aria-label="Steps"><li class="now">1 Folder</li><li>2 Relay</li><li>3 Look</li></ol>
  </div>
  <Panel title="1 · Where downloads go">
    <div class="row"><input class="input grow" bind:value={folder} aria-label="Download folder" /></div>
    {#if failure}<div class="row wrap" role="alert" data-testid="folder-failed"><span>The current folder could not be read: {failure}</span><button class="btn" onclick={loadFolder}>Try again</button></div>{/if}
    <p class="muted" style="margin:0">{app.stats && app.stats.freeSpace >= 0 ? `${bytes(app.stats.freeSpace)} free on this drive. ` : ''}You can change it for any single torrent.</p>
  </Panel>
  <Panel title="2 · Relay (optional)">
    <p style="margin:0">You can skip this step. Direct sharing and watch parties work when your network allows incoming connections. If a friend cannot connect, check the <a href="#/network">network page</a> for relay options.</p>
  </Panel>
  <Panel title="3 · Pick a look">
    <ThemeCards />
  </Panel>
  <InstallHelp />
  <div class="row end wrap"><button class="btn primary" onclick={finish}><Icon name="check" size={16} /> Start using PeerNexus</button></div>
</main>

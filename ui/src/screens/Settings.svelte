<script lang="ts">
  import { onMount } from 'svelte';
  import Panel from '../lib/components/Panel.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import ThemeCards from '../lib/components/ThemeCards.svelte';
  import InstallHelp from '../lib/components/InstallHelp.svelte';
  import { fx } from '../lib/fx.svelte';
  import { app } from '../lib/store.svelte';
  import { ApiError } from '../lib/engine/client';
  import type { Settings } from '../lib/engine/types';

  let saved = $state<Settings | null>(null);
  let form = $state<Settings>({});
  let errors = $state<Record<string, string>>({});
  let busy = $state(false);
  let saving = $state(false);
  let failure = $state('');

  async function load() {
    if (busy) return;
    busy = true;
    try { await reload(); } finally { busy = false; }
  }
  async function reload() {
    failure = '';
    try { const s = await app.client.get<Settings>('/api/settings'); saved = s; form = { ...s }; app.settings = s; errors = {}; }
    catch (e) { failure = `Could not load settings. ${(e as Error).message}`; }
  }
  onMount(() => { void load(); });

  const changed = $derived(saved ? Object.keys(form).filter((k) => form[k] !== saved![k]) : []);
  async function save() {
    if (busy || !saved || !changed.length) return;
    busy = true; saving = true; errors = {}; failure = '';
    const patch = Object.fromEntries(changed.map((k) => [k, form[k]]));
    const expected = Object.fromEntries(changed.map((k) => [k, saved![k]]));
    try {
      await app.client.put('/api/settings', { ...patch, expected });
      app.toast('done', 'Settings saved');
      await reload();
    } catch (e) {
      if (e instanceof ApiError) errors = e.fields;
      failure = (e as Error).message;
    } finally {
      busy = false; saving = false;
    }
  }
  let blocklistPath = $state('');
  async function importBlocklist() {
    if (!blocklistPath.trim()) { app.toast('error', 'Type the path of a blocklist file'); return; }
    const res = await app.act('Import blocklist', () => app.client.post<{ entries: number; message: string }>('/api/blocklist', { path: blocklistPath.trim() }));
    if (res) { app.toast('done', res.message || `${res.entries} entries`); blocklistPath = ''; }
  }
  const num = (k: string) => ({ value: String(form[k] ?? ''), oninput: (e: Event) => (form[k] = (e.currentTarget as HTMLInputElement).value) });
  const flip = (k: string) => (form[k] = !form[k]);
</script>

{#snippet field(k: string, label: string, hint: string, width = '')}
  <div class="field"><div><b>{label}</b><div class="hint">{hint}</div>{#if errors[k]}<div class="err" role="alert">{errors[k]}</div>{/if}</div>
    <input class="input" disabled={busy} style={width} aria-label={label} aria-invalid={!!errors[k]} {...num(k)} /></div>
{/snippet}
{#snippet toggle(k: string, label: string, hint: string)}
  <div class="field"><div><b>{label}</b><div class="hint">{hint}</div></div>
    <button class="switch" disabled={busy} class:on={!!form[k]} role="switch" aria-checked={!!form[k]} aria-label={label} onclick={() => flip(k)}></button></div>
{/snippet}

<Hero title="Settings" kicker={busy && !saving ? 'Loading…' : changed.length ? `${changed.length} unsaved change${changed.length === 1 ? '' : 's'}` : saved ? 'saved' : 'unavailable'} sub="Everything here also works from the command line." sfx="SET">
  {#snippet actions()}<button class="btn" onclick={load} disabled={busy || (!changed.length && !failure)}>{saved ? 'Revert' : 'Retry'}</button><button class="btn primary" onclick={save} disabled={!changed.length || busy}>{saving ? 'Saving…' : 'Save'}</button>{/snippet}
</Hero>

{#if failure}<p class="err" role="alert">{failure}</p>{/if}
{#if saved}
  <div class="grid cols-2e">
    <Panel title="Network">
      {@render field('port', 'Listening port', 'TCP and uTP')}
      {@render toggle('upnpEnabled', 'Port mapping', 'ask the router to open the port (UPnP)')}
      {@render toggle('dhtEnabled', 'DHT', 'find peers without a tracker')}
      {@render field('dhtPort', 'DHT port', 'UDP')}
      <div class="field"><div><b>Encryption</b><div class="hint">of peer connections</div></div>
        <select class="input" disabled={busy} aria-label="Encryption" value={String(form.encryption)} onchange={(e) => (form.encryption = e.currentTarget.value)}>
          <option value="disabled">Off</option><option value="enabled">Prefer encrypted peers</option><option value="forced">Only encrypted peers</option></select></div>
    </Panel>
    <Panel title="Limits">
      {@render field('maxPeers', 'Connections per torrent', 'peers one torrent may use', 'width:110px')}
      {@render field('maxDownloadKBps', 'Download limit', 'KB/s, 0 = no limit', 'width:110px')}
      {@render field('maxUploadKBps', 'Upload limit', 'KB/s, 0 = no limit', 'width:110px')}
      {@render field('uploadSlots', 'Upload slots', 'peers served at once', 'width:110px')}
    </Panel>
  </div>

  <div class="grid cols-2e">
    <Panel title="Folders">
      {@render field('downloadDirectory', 'Download folder', 'where new downloads go')}
      {@render toggle('autoStart', 'Start on launch', 'resume what was running')}
      {@render toggle('seedAfterComplete', 'Keep seeding', 'after a download finishes')}
    </Panel>
    <Panel title="Updates">
      {@render toggle('checkForUpdates', 'Check for updates', 'the desktop app asks GitHub for a newer signed version when it starts; off until you turn it on')}
    </Panel>
    <Panel title="Queue">
      {@render field('maxActiveDownloads', 'Active downloads', 'at once; the rest wait', 'width:110px')}
      {@render field('maxActiveSeeds', 'Active seeds', 'at once', 'width:110px')}
      {@render field('maxActiveTorrents', 'Active torrents', 'downloads and seeds together', 'width:110px')}
    </Panel>
  </div>
{/if}

<Panel title="Blocklist">
  <div class="field"><div><b>Import a blocklist</b><div class="hint">a text file of address ranges (PeerGuardian or one range per line); connections from them are refused</div></div>
    <input class="input" aria-label="Blocklist file" placeholder="D:\lists\level1.txt" bind:value={blocklistPath} />
    <button class="btn" onclick={importBlocklist}>Import</button></div>
</Panel>

<Panel title="Other computers">
  <InstallHelp />
</Panel>
<Panel title="Appearance">
  <div class="field"><div><b>Effects</b><div class="hint">backdrop art, rain, petals, transitions. 0 turns every animation off; your system's reduced-motion setting does the same.</div></div>
    <div class="row"><input type="range" min="0" max="100" class="grow" value={fx.level} oninput={(e) => fx.set(Number(e.currentTarget.value))} aria-label="Effects level" /><output class="mono">{fx.reduced ? 'off (system)' : fx.level}</output></div></div>
  <ThemeCards />
</Panel>

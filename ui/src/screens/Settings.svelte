<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import { theme } from '../lib/theme.svelte';
  import { themes } from '../lib/themes';

  let dht = $state(true);
  let encrypt = $state(true);
  let utp = $state(true);
</script>

<div class="page-head"><div><h1>Settings</h1><p>Everything here is saved to <code>config.json</code> and also works from the command line.</p></div>
  <div class="row"><button class="btn">Revert</button><button class="btn primary">Save</button></div></div>

<div class="grid cols-2e">
  <Panel title="Network">
    <div class="field"><div><b>Listening port</b><div class="hint">TCP and uTP</div></div><input class="input" value="6881" aria-label="Listening port" /></div>
    <div class="field"><div><b>DHT</b><div class="hint">find peers without a tracker</div></div>
      <button class="switch" class:on={dht} role="switch" aria-checked={dht} aria-label="DHT" onclick={() => (dht = !dht)}></button></div>
    <div class="field"><div><b>Encryption</b><div class="hint">prefer encrypted peers</div></div>
      <button class="switch" class:on={encrypt} role="switch" aria-checked={encrypt} aria-label="Encryption" onclick={() => (encrypt = !encrypt)}></button></div>
    <div class="field"><div><b>uTP</b><div class="hint">TCP is tried first</div></div>
      <button class="switch" class:on={utp} role="switch" aria-checked={utp} aria-label="uTP" onclick={() => (utp = !utp)}></button></div>
  </Panel>
  <Panel title="Limits">
    <div class="field"><div><b>Connections</b><div class="hint">all torrents / one torrent</div></div><div class="row"><input class="input" value="500" style="width:90px" aria-label="Global peers" /><input class="input" value="200" style="width:90px" aria-label="Peers per torrent" /></div></div>
    <div class="field"><div><b>Download limit</b><div class="hint">KB/s, 0 = no limit</div></div><input class="input" value="0" aria-label="Download limit" /></div>
    <div class="field"><div><b>Upload limit</b><div class="hint">KB/s, 0 = no limit</div></div><input class="input" value="0" aria-label="Upload limit" /></div>
    <div class="field"><div><b>Download folder</b></div><div class="row"><input class="input" style="flex:1" value="D:\Downloads\PeerNexus" aria-label="Download folder" /><button class="btn small">Browse</button></div></div>
  </Panel>
</div>

<Panel title="Appearance">
  <div class="grid cols-3">
    {#each themes as t}
      <button class="theme-card" aria-pressed={theme.id === t.id} onclick={() => theme.set(t.id)}
        style={`background:${t.colors.surface};color:${t.colors.text};border-color:${theme.id === t.id ? t.colors.accent : t.colors.line};border-radius:${t.radius};border-width:${t.border === '2px' ? '2px' : '1px'};font-family:${t.fonts.body}`}>
        <div class="row" style="justify-content:space-between"><b style={`font-family:${t.fonts.display}`}>{t.name}</b><span style={`color:${t.colors.accent}`}>{theme.id === t.id ? '● in use' : ''}</span></div>
        <div style={`color:${t.colors.textMuted};font-size:12px`}>{t.tagline}</div>
        <div class="swatches" aria-hidden="true">
          {#each [t.colors.bg, t.colors.surface2, t.colors.accent, t.colors.accent2, t.colors.success, t.colors.danger] as c}<i style={`background:${c}`}></i>{/each}
        </div>
      </button>
    {/each}
  </div>
</Panel>

<div class="grid cols-2e">
  <Panel title="Player">
    <div class="field"><div><b>mpv</b><div class="hint">plays any format</div></div><div class="row"><input class="input" style="flex:1" value="found: C:\Program Files\mpv\mpv.exe" aria-label="mpv" /><button class="btn small">Browse</button></div></div>
    <div class="field"><div><b>Built-in player</b><div class="hint">MP4 and common audio only</div></div><span class="muted">used when mpv is missing</span></div>
  </Panel>
  <Panel title="Privacy">
    <div class="field"><div><b>Relays</b><div class="hint">none are built in</div></div><input class="input" placeholder="https://your-relay.example" aria-label="Relay" /></div>
    <div class="field"><div><b>Banned addresses</b><div class="hint">kept across restarts</div></div><span class="muted">3 addresses · <a href="#/settings">edit</a></span></div>
  </Panel>
</div>

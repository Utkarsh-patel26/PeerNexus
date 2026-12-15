<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import ThemeCards from '../lib/components/ThemeCards.svelte';
  import { fx } from '../lib/fx.svelte';

  let dht = $state(true);
  let encrypt = $state(true);
  let utp = $state(true);
</script>

<Hero title="Settings" kicker="saved to config.json" sub="Everything here also works from the command line." sfx="SET">
  {#snippet actions()}<button class="btn">Revert</button><button class="btn primary">Save</button>{/snippet}
</Hero>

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
    <div class="field"><div><b>Download folder</b></div><div class="row"><input class="input grow" value="D:\Downloads\PeerNexus" aria-label="Download folder" /><button class="btn small">Browse</button></div></div>
  </Panel>
</div>

<Panel title="Appearance">
  <div class="field"><div><b>Effects</b><div class="hint">backdrop art, rain, petals, transitions. 0 turns every animation off; your system's reduced-motion setting does the same.</div></div>
    <div class="row"><input type="range" min="0" max="100" class="grow" value={fx.level} oninput={(e) => fx.set(Number(e.currentTarget.value))} aria-label="Effects level" /><output class="mono">{fx.reduced ? 'off (system)' : fx.level}</output></div></div>
  <ThemeCards />
</Panel>

<div class="grid cols-2e">
  <Panel title="Player">
    <div class="field"><div><b>mpv</b><div class="hint">plays any format</div></div><div class="row"><input class="input grow" value="C:\Program Files\mpv\mpv.exe" aria-label="mpv" /><button class="btn small">Browse</button></div></div>
    <div class="field"><div><b>Built-in player</b><div class="hint">MP4 and common audio only</div></div><span class="muted">used when mpv is missing</span></div>
  </Panel>
  <Panel title="Privacy">
    <div class="field"><div><b>Relays</b><div class="hint">none are built in</div></div><input class="input" placeholder="https://your-relay.example" aria-label="Relay" /></div>
    <div class="field"><div><b>Banned addresses</b><div class="hint">kept across restarts</div></div><span class="muted">3 addresses · <a href="#/settings">edit</a></span></div>
  </Panel>
</div>

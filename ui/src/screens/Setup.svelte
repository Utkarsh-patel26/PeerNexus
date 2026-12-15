<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import ThemeCards from '../lib/components/ThemeCards.svelte';
  import Icon from '../lib/components/Icon.svelte';
</script>

<main class="setup page">
  <div class="setup-head">
    <div class="brand big"><span class="mark">P</span><span>PeerNexus</span></div>
    <h1 class="hero-title"><span>Welcome. Three quick choices.</span></h1>
    <ol class="steps" aria-label="Steps"><li class="done">1 Folder</li><li class="now">2 Relay</li><li>3 Look</li></ol>
  </div>
  <Panel title="1 · Where downloads go">
    <div class="row"><input class="input grow" value="D:\Downloads\PeerNexus" aria-label="Download folder" /><button class="btn"><Icon name="folder" size={16} /> Browse</button></div>
    <p class="muted" style="margin:0">412 GB free on this drive. You can change it for any single torrent.</p>
  </Panel>
  <Panel title="2 · Relay (optional)">
    <p style="margin:0">A relay helps two computers behind strict routers find each other. PeerNexus ships with none and sends nothing anywhere until you set one.</p>
    <div class="row"><input class="input grow" placeholder="https://your-relay.example" aria-label="Relay address" /><button class="btn">Skip for now</button></div>
  </Panel>
  <Panel title="3 · Pick a look">
    <ThemeCards />
  </Panel>
  <div class="row end"><a class="btn" href="#/dashboard">Back</a><a class="btn primary" href="#/dashboard"><Icon name="check" size={16} /> Start using PeerNexus</a></div>
</main>

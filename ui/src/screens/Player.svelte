<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
</script>

<Hero title="Player" kicker="ubuntu-24.04.5-live-server-amd64.iso · playing while it downloads" sub="mpv · 4 min 12 s buffered ahead" sfx="PLAY">
  {#snippet actions()}<Chip tone="ok">buffer healthy</Chip><a class="btn" href="#/torrent/a1">Back to torrent</a>{/snippet}
</Hero>

<div class="grid cols-player">
  <Panel class="player-panel">
    <div class="screen" role="img" aria-label="Video placeholder">
      <svg viewBox="0 0 640 360" preserveAspectRatio="xMidYMid slice" aria-hidden="true">
        <defs><linearGradient id="vidSky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="var(--accent)" stop-opacity="0.45" /><stop offset="1" stop-color="var(--accent2)" stop-opacity="0.3" /></linearGradient></defs>
        <rect width="640" height="360" fill="url(#vidSky)" /><circle cx="470" cy="130" r="54" fill="var(--text)" opacity="0.8" />
        <path d="M0,300 L120,200 L210,270 L330,160 L460,280 L560,210 L640,290 V360 H0Z" fill="var(--bg)" opacity="0.88" />
      </svg>
      <button class="big-play" aria-label="Play"><Icon name="play" size={34} /></button>
      <span class="subtitle">“Welcome to the live installer.”</span>
    </div>
    <div class="controls">
      <button class="btn small" aria-label="Pause"><Icon name="pause" size={14} /></button>
      <span class="mono">12:47</span>
      <div class="seek" role="slider" aria-label="Seek" aria-valuenow="34" aria-valuemin="0" aria-valuemax="100">
        <i class="have" style="width:64%"></i><i class="played" style="width:34%"></i><i class="knob" style="left:34%"></i>
      </div>
      <span class="mono">37:30</span>
      <button class="btn small" aria-label="Volume"><Icon name="volume" size={14} /></button>
      <button class="btn small" aria-label="Full screen"><Icon name="full" size={14} /></button>
    </div>
    <div class="row muted legend wrap"><span class="k-played">played</span><span class="k-have">downloaded</span><span class="k-miss">still to come</span></div>
  </Panel>
  <div class="stack">
    <Panel title="Download keeps ahead">
      <Bar value={0.64} active />
      <div class="row spread"><span class="mono">9.8 MB/s</span><span class="muted">needs 1.1 MB/s to play</span></div>
      <p class="muted" style="margin:0">Pieces are fetched in playing order near the playhead, then the rest.</p>
    </Panel>
    <Panel title="Playlist">
      <table class="fixed"><tbody>
        <tr class="sel"><td><span class="tname" title="01 - Welcome to the installer.mkv">01 - Welcome to the installer.mkv</span></td><td class="num" style="width:70px">37:30</td></tr>
        <tr><td><span class="tname">02 - Partitioning disks.mkv</span></td><td class="num">22:05</td></tr>
        <tr><td><span class="tname">03 - First boot and updates.mkv</span></td><td class="num">18:40</td></tr>
      </tbody></table>
    </Panel>
    <Panel title="Player"><div class="row wrap"><Chip tone="ok">mpv found</Chip><Chip>subtitles: English</Chip><Chip>audio: 5.1</Chip></div></Panel>
  </div>
</div>

<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { chat, tiles } from '../lib/mock';
</script>

<Hero title="Watch party" kicker="Room · friday-film · 4 people" sub="Everyone's video stays within 0.2 seconds." sfx="LIVE!">
  {#snippet actions()}<Chip tone="ok">host · you</Chip><button class="btn"><Icon name="link" size={16} /> Copy invite</button><button class="btn">Leave room</button>{/snippet}
</Hero>

<div class="grid cols-party">
  <div class="stack">
    <div class="tiles">
      {#each tiles as t}
        <div class="tile" class:behind={t.state !== 'in sync'}>
          <div class="avatar" aria-hidden="true">{t.initials}</div>
          <div class="tile-meta"><span class="tname" title={t.name}>{t.name}</span><span class="mono muted">{t.offset}</span></div>
          <Chip tone={t.state === 'in sync' ? 'ok' : 'warn'}>{t.state}</Chip>
        </div>
      {/each}
    </div>
    <Panel title="Now playing">
      <div class="row spread wrap"><span class="tname grow" title="Big Buck Bunny (2008) 1080p.mkv">Big Buck Bunny (2008) 1080p.mkv</span><span class="mono">12:47 / 9:56:00</span></div>
      <div class="seek"><i class="have" style="width:100%"></i><i class="played" style="width:21%"></i><i class="knob" style="left:21%"></i></div>
      <div class="row wrap"><button class="btn"><Icon name="pause" size={14} /> Pause for everyone</button><button class="btn">Resync everyone</button><button class="btn ghost">Seek to…</button></div>
    </Panel>
  </div>
  <div class="stack">
    <Panel title="Sync">
      <div class="stat"><div class="label">Spread now</div><div class="value">0.19 s</div><div class="sub">the widest gap between two people</div></div>
      <div class="row wrap"><Chip tone="ok">relay connected</Chip><Chip>3 mpv · 1 built-in</Chip></div>
    </Panel>
    <Panel title="Chat" class="chat-panel">
      <ul class="chat">
        {#each chat as m}<li class:me={m.me}><span class="who">{m.who}</span><span class="text">{m.text}</span><span class="at mono muted">{m.at}</span></li>{/each}
      </ul>
      <div class="row"><input class="input grow" placeholder="Say something" aria-label="Message" /><button class="btn primary" aria-label="Send"><Icon name="send" size={16} /></button></div>
    </Panel>
  </div>
</div>

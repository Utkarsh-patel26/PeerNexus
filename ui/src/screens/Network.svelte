<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { checks } from '../lib/mock';
</script>

<Hero title="Network" kicker="doctor · checked 8 seconds ago" sub="5 things work, 2 deserve a look." sfx="CHECK">
  {#snippet actions()}<button class="btn primary">Run the check again</button>{/snippet}
</Hero>

<div class="grid cols-2">
  <Panel title="Checks">
    <ul class="checks">
      {#each checks as c}
        <li class={c.state}><span class="mark"><Icon name={c.state === 'ok' ? 'check' : 'warn'} size={16} /></span>
          <div><b>{c.name}</b><div class="muted">{c.detail}</div></div>
          <Chip tone={c.state === 'ok' ? 'ok' : 'warn'}>{c.state === 'ok' ? 'ok' : 'look'}</Chip></li>
      {/each}
    </ul>
  </Panel>
  <div class="stack">
    <Panel title="Path to a peer">
      <svg class="path-art" viewBox="0 0 420 110" role="img" aria-label="You, your router, the internet, a peer">
        <g class="nodes" stroke-width="2"><circle cx="40" cy="55" r="22" /><rect x="132" y="35" width="44" height="40" rx="6" /><circle cx="250" cy="55" r="22" /><circle cx="380" cy="55" r="22" /></g>
        <path class="route" d="M62,55 H132 M176,55 H228 M272,55 H358" />
        <text x="40" y="59" text-anchor="middle">you</text><text x="154" y="59" text-anchor="middle">NAT</text><text x="250" y="59" text-anchor="middle">net</text><text x="380" y="59" text-anchor="middle">peer</text>
        <text x="154" y="102" text-anchor="middle" class="note">port mapped</text><text x="315" y="38" text-anchor="middle" class="note">TCP 38 ms</text>
      </svg>
    </Panel>
    <Panel title="This node">
      <table class="kv"><tbody>
        <tr><td class="muted">External address</td><td class="mono">203.0.113.17:6881</td></tr>
        <tr><td class="muted">Peer ID</td><td class="mono">-PN0100-a83f…</td></tr>
        <tr><td class="muted">Connections</td><td class="mono">107 of 500</td></tr>
        <tr><td class="muted">DHT nodes</td><td class="mono">312</td></tr>
        <tr><td class="muted">Uptime</td><td class="mono">2 d 4 h</td></tr>
      </tbody></table>
    </Panel>
  </div>
</div>

<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { app } from '../lib/store.svelte';
  import { rate } from '../lib/fmt';
  import type { NetworkReport } from '../lib/engine/types';

  let busy = $state(false);
  async function run(fresh: boolean) {
    busy = true;
    try { app.network = await (fresh ? app.client.post<NetworkReport>('/api/network/check') : app.client.get<NetworkReport>('/api/network')); }
    catch (e) { app.toast('error', `Network check: ${(e as Error).message}`); }
    busy = false;
  }
  $effect(() => { if (!app.network) void run(false); });

  const n = $derived(app.network);
  const checks = $derived(n ? [
    { name: 'IPv4', ok: n.ipv4, detail: n.ipv4 ? 'Available.' : 'Not available on this connection.' },
    { name: 'IPv6', ok: n.ipv6, detail: n.ipv6 ? 'A global address is available; more peers can reach you.' : 'Not available. Not a problem.' },
    { name: 'Public address', ok: (n.publicAddresses?.length ?? 0) > 0, detail: n.publicAddresses?.length ? n.publicAddresses?.join(', ') : 'Unknown: nobody could be asked.' },
    { name: 'Router (NAT)', ok: !['SYMMETRIC', 'UNKNOWN'].includes(n.nat), detail: n.natDescription },
    { name: 'Port mapping', ok: !!n.portMapping, detail: n.portMapping ? `Worked (${n.portMapping}).` : 'The router did not open a port.' },
    { name: 'Carrier-grade NAT', ok: !n.carrierGradeNat, detail: n.carrierGradeNat ? `Likely: ${n.carrierGradeReason ?? 'the provider shares one address'}.` : 'Not detected.' },
    { name: 'Relay', ok: !n.relay || n.relay.reachable, detail: n.relay ? `${n.relay.endpoint}: ${n.relay.reachable ? `answers in ${n.relay.latencyMillis} ms` : 'does not answer'}` : 'None set. Direct connections do not need one.' }
  ] : []);
  const looks = $derived(checks.filter((c) => !c.ok).length);
</script>

<Hero title="Network" kicker="doctor" sub={n ? `${checks.length - looks} things work${looks ? `, ${looks} deserve a look` : ''}.` : 'Checking…'} sfx="CHECK">
  {#snippet actions()}<button class="btn primary" disabled={busy} onclick={() => run(true)}><Icon name="refresh" size={14} /> {busy ? 'Checking…' : 'Run the check again'}</button>{/snippet}
</Hero>

{#if n}
  <div class="grid cols-2">
    <Panel title="Checks">
      <ul class="checks">
        {#each checks as c}
          <li class={c.ok ? 'ok' : 'warn'}><span class="mark"><Icon name={c.ok ? 'check' : 'warn'} size={16} /></span>
            <div><b>{c.name}</b><div class="muted">{c.detail}</div></div>
            <Chip tone={c.ok ? 'ok' : 'warn'}>{c.ok ? 'ok' : 'look'}</Chip></li>
        {/each}
      </ul>
    </Panel>
    <div class="stack">
      <Panel title="What to expect">
        <div class="row wrap"><Chip tone={n.outcome === 'DIRECT' ? 'ok' : 'warn'}>{n.outcomeText}</Chip></div>
        <ul class="advice">{#each n.advice as a}<li>{a}</li>{/each}</ul>
      </Panel>
      <Panel title="Path to a peer">
        <svg class="path-art" viewBox="0 0 420 110" role="img" aria-label="You, your router, the internet, a peer">
          <g class="nodes" stroke-width="2"><circle cx="40" cy="55" r="22" /><rect x="132" y="35" width="44" height="40" rx="6" /><circle cx="250" cy="55" r="22" /><circle cx="380" cy="55" r="22" /></g>
          <path class="route" d="M62,55 H132 M176,55 H228 M272,55 H358" />
          <text x="40" y="59" text-anchor="middle">you</text><text x="154" y="59" text-anchor="middle">NAT</text><text x="250" y="59" text-anchor="middle">net</text><text x="380" y="59" text-anchor="middle">peer</text>
          <text x="154" y="102" text-anchor="middle" class="note">{n.portMapping ? 'port mapped' : 'no mapping'}</text>{#if n.relay}<text x="315" y="38" text-anchor="middle" class="note">relay {n.relay.latencyMillis} ms</text>{/if}
        </svg>
      </Panel>
      <Panel title="This node">
        <table class="kv"><tbody>
          <tr><td class="muted">Addresses</td><td class="mono">{n.publicAddresses?.join(', ') || '—'}</td></tr>
          <tr><td class="muted">Connections</td><td class="mono">{app.stats?.totalPeers ?? 0}</td></tr>
          <tr><td class="muted">Transfer now</td><td class="mono">{rate(app.stats?.downloadRate ?? 0)} down · {rate(app.stats?.uploadRate ?? 0)} up</td></tr>
        </tbody></table>
      </Panel>
    </div>
  </div>
{/if}

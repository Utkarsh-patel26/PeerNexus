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
  type Check = { name: string; label: string; detail: string; tone: 'ok' | 'mute' | 'warn' };
  const checks = $derived.by((): Check[] => {
    if (!n) return [];
    const observed = !!n.publicAddresses?.length;
    const natUnknown = n.nat === 'UNKNOWN' || n.nat === 'UNDETERMINED';
    const restricted = n.nat === 'SYMMETRIC';
    return [
      { name: 'IPv4', label: n.ipv4 ? 'Available' : 'Unavailable', tone: n.ipv4 ? 'ok' : n.ipv6 ? 'mute' : 'warn',
        detail: n.ipv4 ? 'IPv4 peers can be contacted.' : 'No IPv4 connection detected.' },
      { name: 'IPv6', label: n.ipv6 ? 'Available' : n.ipv4 ? 'Optional' : 'Unavailable', tone: n.ipv6 ? 'ok' : n.ipv4 ? 'mute' : 'warn',
        detail: n.ipv6 ? 'A global IPv6 address is available.' : n.ipv4 ? 'IPv4 is available for downloads.' : 'No global IPv6 address detected.' },
      { name: 'Public address', label: observed ? 'Detected' : 'Unknown', tone: observed ? 'ok' : 'mute',
        detail: observed ? n.publicAddresses.join(', ') : 'No external observer reported your address.' },
      { name: 'Router (NAT)', label: natUnknown ? 'Unknown' : restricted ? 'Restricted' : 'Detected',
        tone: natUnknown ? 'mute' : restricted ? 'warn' : 'ok',
        detail: n.nat === 'UNKNOWN' ? 'The check needs an external observation to identify the router type.' : n.natDescription },
      { name: 'Port mapping', label: n.portMapping ? 'Mapped' : n.nat === 'NONE' ? 'Unneeded' : 'Unmapped',
        tone: n.portMapping ? 'ok' : 'mute', detail: n.portMapping || (n.nat === 'NONE' ? 'No NAT detected.' :
          'No automatic mapping detected. Outgoing connections still work, but fewer peers may reach you.') },
      { name: 'Carrier-grade NAT', label: n.carrierGradeNat ? 'Likely' : observed ? 'Not detected' : 'Unknown',
        tone: n.carrierGradeNat ? 'warn' : observed ? 'ok' : 'mute',
        detail: n.carrierGradeNat ? n.carrierGradeReason || 'Your provider may share an address.' :
          observed ? 'No sign of a shared provider address.' : 'No public address available for comparison.' },
      { name: 'Relay', label: n.relay ? n.relay.reachable ? 'Reachable' : 'Offline' : 'Not configured',
        tone: n.relay ? n.relay.reachable ? 'ok' : 'warn' : 'mute',
        detail: n.relay ? `${n.relay.endpoint} ${n.relay.reachable ? `responded in ${n.relay.latencyMillis} ms` : 'did not answer'}` :
          'A relay is optional for direct downloads.' }
    ];
  });
  const warnings = $derived(checks.filter(c => c.tone === 'warn').length);
  const connected = $derived(app.stats?.totalPeers ?? 0);
</script>

<Hero title="Network" kicker="doctor" sub={n ? `${connected} connected peer${connected === 1 ? '' : 's'} / ${warnings} warning${warnings === 1 ? '' : 's'}` : 'Checking...'} sfx="CHECK">
  {#snippet actions()}<button class="btn primary" disabled={busy} onclick={() => run(true)}><Icon name="refresh" size={14} /> {busy ? 'Checking…' : 'Run the check again'}</button>{/snippet}
</Hero>

{#if n}
  <div class="grid cols-2">
    <Panel title="Checks">
      <ul class="checks">
        {#each checks as c}
          <li class={c.tone}><span class="mark"><Icon name={c.tone === 'ok' ? 'check' : c.tone === 'warn' ? 'warn' : 'info'} size={16} /></span>
            <div><b>{c.name}</b><div class="muted">{c.detail}</div></div>
            <Chip tone={c.tone}>{c.label}</Chip></li>
        {/each}
      </ul>
    </Panel>
    <div class="stack">
      <Panel title="What to expect">
        <div class="row wrap"><Chip tone={n.outcome === 'DIRECT_LIKELY' ? 'ok' : n.outcome === 'UNKNOWN' ? 'mute' : 'warn'}>{n.outcome === 'UNKNOWN' ? 'Inbound reachability unknown' : n.outcomeText}</Chip></div>
        {#if connected}<p>{connected} peer connection{connected === 1 ? ' is' : 's are'} active. This check estimates whether other peers can initiate connections to you.</p>{/if}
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

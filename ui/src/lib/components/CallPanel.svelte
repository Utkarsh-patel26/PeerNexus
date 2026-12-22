<script lang="ts">
  import Panel from './Panel.svelte';
  import Icon from './Icon.svelte';
  import CallTile from './CallTile.svelte';
  import { app } from '../store.svelte';
  import { calls } from '../calls/calls.svelte';
  import type { Room } from '../engine/types';

  let { room }: { room: Room } = $props();
  const me = $derived(room.members.find((m) => m.me));

  async function join() {
    if (!me) return;
    let ice: RTCIceServer[] = [];
    try { ice = (await app.client.get<{ iceServers: RTCIceServer[] }>(`/api/rooms/${room.id}/ice`)).iceServers ?? []; } catch { /* no relay TURN: direct connections only */ }
    await calls.join(room.id, me.nodeId, me.name, ice);
  }
  // the room object is replaced whenever it refreshes; only a different room (or leaving the page) ends the call
  const roomId = $derived(room.id);
  $effect(() => { void roomId; return () => { if (calls.inCall) calls.leave(); }; });
  const featured = $derived(calls.featured);
</script>

<Panel title="Call">
  {#if !calls.inCall}
    <p class="muted" style="margin:0">Talk and see each other while you watch. Your camera and microphone are shared only with the people in this room, end to end.</p>
    {#if calls.unsupported}<p class="notice" role="alert" data-testid="call-unsupported">{calls.unsupported}</p>{/if}
    {#if calls.error}<p class="notice" role="alert">{calls.error}</p>{/if}
    <button class="btn primary" data-testid="join-call" onclick={join}><Icon name="phone" size={16} /> Join the call</button>
  {:else}
    <div class="row wrap" role="toolbar" aria-label="Call controls">
      <button class="btn" data-testid="toggle-mic" aria-pressed={calls.muted} onclick={() => calls.toggleMute()}><Icon name={calls.muted ? 'micoff' : 'mic'} size={16} /> {calls.muted ? 'Unmute' : 'Mute'}</button>
      <button class="btn" data-testid="toggle-camera" aria-pressed={calls.cameraOff} onclick={() => calls.toggleCamera()}><Icon name={calls.cameraOff ? 'camoff' : 'cam'} size={16} /> {calls.cameraOff ? 'Camera on' : 'Camera off'}</button>
      <label class="muted" for="layout">Layout</label>
      <select id="layout" class="input" bind:value={calls.layout}><option value="grid">Grid</option><option value="speaker">Speaker</option><option value="beside">Beside the movie</option></select>
      <button class="btn" data-testid="leave-call" onclick={() => calls.leave()}>Leave call</button>
    </div>
    {#if calls.devices.audio.length > 1 || calls.devices.video.length > 1}
      <div class="row wrap">
        {#if calls.devices.audio.length > 1}<select class="input" aria-label="Microphone" onchange={(e) => calls.pick('audio', e.currentTarget.value)}>{#each calls.devices.audio as d}<option value={d.deviceId} selected={d.deviceId === calls.audioId}>{d.label || 'Microphone'}</option>{/each}</select>{/if}
        {#if calls.devices.video.length > 1}<select class="input" aria-label="Camera" onchange={(e) => calls.pick('video', e.currentTarget.value)}>{#each calls.devices.video as d}<option value={d.deviceId} selected={d.deviceId === calls.videoId}>{d.label || 'Camera'}</option>{/each}</select>{/if}
      </div>
    {/if}
    {#if calls.error}<p class="notice" role="alert">{calls.error}</p>{/if}
    {#if calls.sfuMissing && calls.count > 4}<p class="notice" role="status" data-testid="sfu-missing">This room's relay has no call server, so with {calls.count} people some connections may be poor.</p>{/if}
    {#if calls.mutedByHost}<p class="muted" role="status" data-testid="muted-by-host" style="margin:0">The host asked you to mute. You can unmute when you want to speak.</p>{/if}
    <div class="muted" data-testid="call-mode" data-mode={calls.mode} data-count={calls.count}>{calls.count} in the call · {calls.mode === 'sfu' ? 'through the call server' : 'direct connections'}</div>
    <div class="call-grid {calls.layout}" data-testid="call-grid">
      {#if calls.layout === 'speaker' && featured}
        {@const p = calls.peers.find((x) => x.id === featured)}
        {#if p}<CallTile view={p} name={p.name} stream={p.stream} muted={p.muted} cameraOff={p.cameraOff} speaking={p.speaking || calls.speaking[p.id]} big />{/if}
      {/if}
      <CallTile name={me?.name ?? 'You'} me stream={calls.local} muted={calls.muted} cameraOff={calls.cameraOff || !calls.local} speaking={calls.localSpeaking} />
      {#each calls.shown.filter((p) => !(calls.layout === 'speaker' && p.id === featured)) as p (p.id)}
        <button class="pin" onclick={() => (calls.pinned = calls.pinned === p.id ? null : p.id)} aria-label={`Pin ${p.name}`}>
          <CallTile view={p} name={p.name} stream={p.stream} muted={p.muted} cameraOff={p.cameraOff} speaking={p.speaking || calls.speaking[p.id]} />
        </button>
      {/each}
    </div>
    {#if calls.pages > 1}
      <div class="row" role="navigation" aria-label="Pages of the call">
        <button class="btn" data-testid="page-prev" disabled={calls.page === 0} onclick={() => calls.setPage(calls.page - 1)}>Previous</button>
        <span class="muted" data-testid="page-label">Page {calls.page + 1} of {calls.pages}</span>
        <button class="btn" data-testid="page-next" disabled={calls.page >= calls.pages - 1} onclick={() => calls.setPage(calls.page + 1)}>Next</button>
      </div>
    {/if}
  {/if}
</Panel>

<style>
  .call-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-top: 10px; }
  .call-grid.speaker > :first-child { grid-column: 1 / -1; }
  .call-grid.beside { grid-template-columns: minmax(0, 1fr); }
  .pin { all: unset; display: block; cursor: pointer; min-width: 0; }
  .notice { color: var(--warning); margin: 8px 0; }
  @media (max-width: 700px) { .call-grid { grid-template-columns: minmax(0, 1fr); } }
</style>

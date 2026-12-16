<script lang="ts">
  import Icon from './Icon.svelte';
  import type { PeerView } from '../calls/mesh';
  let { view, name, me = false, stream, muted, cameraOff, speaking = false, big = false }: {
    view?: PeerView; name: string; me?: boolean; stream: MediaStream | null; muted: boolean; cameraOff: boolean; speaking?: boolean; big?: boolean;
  } = $props();
  let video: HTMLVideoElement | undefined = $state();
  $effect(() => {
    if (!video) return;
    if (view?.attach) {
      // through the server: the SDK picks the video layer by the size shown. A picture left from a direct connection
      // (its tracks ended) must go first, or the SDK adds its track to that dead stream
      const old = video.srcObject as MediaStream | null;
      if (old && old.getVideoTracks().every((t) => t.readyState === 'ended')) video.srcObject = null;
      return view.attach(video);
    }
    if (video.srcObject !== stream) video.srcObject = stream;
  });
  const initials = (n: string) => n.split(/\s+/).map((w) => w[0]).join('').slice(0, 2).toUpperCase();
  const showVideo = $derived(!cameraOff && (!!view?.attach || (!!stream && stream.getVideoTracks?.().length !== 0)));
</script>

<div class="call-tile" class:speaking class:big data-testid="call-tile" data-name={name} data-detail={view?.detail ?? ''} data-route={view?.route ?? ''} data-muted={muted} data-speaking={speaking} data-camera-off={cameraOff}>
  <!-- svelte-ignore a11y_media_has_caption -->
  <video bind:this={video} autoplay playsinline muted={me} class:hidden={!showVideo}></video>
  {#if !showVideo}<div class="avatar" aria-hidden="true">{initials(name)}</div>{/if}
  <div class="tile-meta">
    <span class="tname" title={name}>{name}{me ? ' (you)' : ''}</span>
    <span class="flags">
      {#if muted}<span data-testid="flag-muted" title="Microphone off"><Icon name="micoff" size={14} /></span>{/if}
      {#if cameraOff}<span data-testid="flag-camera-off" title="Camera off"><Icon name="camoff" size={14} /></span>{/if}
      {#if view}<span class="q q-{view.quality}" title={view.rttMs === null ? 'Connection quality unknown' : `Round trip ${Math.round(view.rttMs)} ms`}>{view.connection === 'connected' ? view.quality : view.connection}</span>{/if}
    </span>
  </div>
</div>

<style>
  .call-tile { position: relative; aspect-ratio: 16 / 9; background: var(--surface-2, #111); border: var(--border, 1px) solid var(--line); border-radius: var(--radius, 8px); overflow: hidden; display: flex; flex-direction: column; justify-content: flex-end; min-width: 0; }
  .call-tile.speaking { outline: 3px solid var(--accent); }
  .call-tile.big { aspect-ratio: 16 / 9; }
  video { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; }
  video.hidden { display: none; }
  .avatar { position: absolute; left: 50%; top: 42%; transform: translate(-50%, -50%); width: 64px; height: 64px; border-radius: 50%; background: var(--accent); color: var(--on-accent); display: grid; place-items: center; font-weight: 700; }
  .tile-meta { position: relative; display: flex; justify-content: space-between; gap: 8px; padding: 6px 10px; background: linear-gradient(transparent, rgba(0,0,0,.6)); color: #fff; min-width: 0; }
  .tname { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .flags { display: inline-flex; gap: 6px; align-items: center; }
  .q { font-size: 11px; text-transform: uppercase; }
  .q-good { color: #7ee787; } .q-fair { color: #f2cc60; } .q-poor { color: #ff7b72; }
</style>

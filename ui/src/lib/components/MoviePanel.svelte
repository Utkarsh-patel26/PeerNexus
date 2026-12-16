<script lang="ts">
  import Panel from './Panel.svelte';
  import Icon from './Icon.svelte';
  import { calls } from '../calls/calls.svelte';
  import { hostMovie } from '../calls/movie.svelte';
  import type { Room } from '../engine/types';

  let { room }: { room: Room } = $props();
  let path = $state('');
  let jump = $state('');
  let quality = $state<'auto' | 'high' | 'medium' | 'low'>('auto');
  let viewer: HTMLVideoElement | undefined = $state();
  let hostSlot: HTMLDivElement | undefined = $state();
  let stats = $state('');
  const sharedByMe = $derived(hostMovie.sharing || hostMovie.busy);
  const theirs = $derived(calls.movie && !sharedByMe ? calls.movie : null);

  $effect(() => { if (hostSlot) { const el = hostMovie.element(); if (el.parentElement !== hostSlot) hostSlot.appendChild(el); } });
  $effect(() => {
    if (!viewer || !theirs || !calls.inCall || !calls.watching) return;
    const server = calls.server;
    if (!server) return;
    return server.attachMovie(viewer);
  });
  $effect(() => {
    if (!theirs || !calls.inCall || !calls.watching) return;
    const timer = setInterval(async () => {
      const s = await calls.server?.movieStats();
      stats = s && s.width ? `${s.width}×${s.height}` : '';
    }, 1500);
    return () => clearInterval(timer);
  });
  // ask for a size when the choice (or the room for the picture) changes, not over and over
  $effect(() => {
    const q = quality;
    if (!theirs || !calls.inCall || !calls.watching || !viewer) return;
    const el = viewer;
    const apply = () => calls.server?.setMovieQuality(q, el);
    const first = setTimeout(apply, 500);
    const again = setTimeout(apply, 4000); // the picture may arrive after the choice
    return () => { clearTimeout(first); clearTimeout(again); };
  });
  const seconds = (text: string) => { const p = text.trim().split(':').map(Number); return p.some(Number.isNaN) ? NaN : p.reduce((a, n) => a * 60 + n, 0); };
</script>

{#if room.host || theirs}
  <Panel title="Movie stream">
    {#if room.host}
      {#if !hostMovie.sharing && !hostMovie.busy}
        <p class="muted" style="margin:0">Send a video from this computer to everyone in the call, each in the size that suits their connection. Everyone else watches the stream or plays their own copy.</p>
        <div class="field-row"><label for="mp">Video file</label><input id="mp" class="input" data-testid="movie-path" bind:value={path} placeholder="a video inside your downloads or shared folders" /></div>
        <button class="btn primary" data-testid="movie-share" disabled={!path.trim() || !calls.inCall} onclick={() => hostMovie.share(room.id, path.trim())}><Icon name="play" size={14} /> Send to the room</button>
        {#if !calls.inCall}<p class="muted" style="margin:0">Join the call first.</p>{/if}
      {:else}
        <div class="row spread wrap"><span class="tname grow" data-testid="movie-title">{hostMovie.title}</span>{#if hostMovie.transcoded}<span class="muted">made playable by FFmpeg</span>{/if}</div>
        <div bind:this={hostSlot}></div>
        <div class="row wrap">
          {#if hostMovie.transcoded}<input class="input" aria-label="Jump to" placeholder="m:ss" bind:value={jump} /><button class="btn" onclick={() => { const s = seconds(jump); if (!Number.isNaN(s)) void hostMovie.jump(s); }}>Jump</button>{/if}
          <button class="btn" data-testid="movie-stop" onclick={() => hostMovie.stop()}>Stop sending</button>
        </div>
      {/if}
      {#if hostMovie.error}<p class="notice" role="alert" data-testid="movie-error">{hostMovie.error}</p>{/if}
    {:else if theirs}
      <div class="row spread wrap"><span class="tname grow" data-testid="movie-title">{theirs.title}</span><span class="muted" data-testid="movie-stats">{stats}</span></div>
      {#if !calls.inCall}
        <p class="muted" style="margin:0">A movie is being sent to the room. Join the call to watch it here, or play your own copy.</p>
      {:else}
        <label class="row"><input type="checkbox" data-testid="movie-watch" checked={calls.watching} onchange={(e) => calls.setWatching(e.currentTarget.checked)} /> Watch the stream (leave off to play your own copy)</label>
        {#if calls.watching}
          <!-- svelte-ignore a11y_media_has_caption -->
          <video bind:this={viewer} data-testid="movie-view" autoplay playsinline class="movie-view"></video>
          <div class="row wrap"><label for="mq" class="muted">Quality</label>
            <select id="mq" class="input" data-testid="movie-quality" bind:value={quality}><option value="auto">Automatic</option><option value="high">High</option><option value="medium">Medium</option><option value="low">Low</option></select></div>
        {/if}
      {/if}
    {/if}
  </Panel>
{/if}

<style>
  .movie-view { width: 100%; max-height: 360px; background: #000; border-radius: var(--radius, 8px); }
  .notice { color: var(--warning); margin: 8px 0; }
</style>

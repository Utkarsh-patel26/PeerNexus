<script lang="ts">
  import { watchMovieStats } from '../calls/movieStats';
  import Panel from './Panel.svelte';
  import Icon from './Icon.svelte';
  import { calls } from '../calls/calls.svelte';
  import { hostMovie } from '../calls/movie.svelte';
  import { easeVolume, othersSpeaking, targetVolume } from '../calls/duck';
  import { app } from '../store.svelte';
  import { bytes } from '../fmt';
  import type { Room, SharableVideo } from '../engine/types';

  let { room }: { room: Room } = $props();
  let path = $state('');
  let videos = $state<SharableVideo[] | null>(null);
  let find = $state('');
  let listError = $state('');
  const shown = $derived((videos ?? []).filter((v) => `${v.folder} ${v.name}`.toLowerCase().includes(find.trim().toLowerCase())));
  async function loadVideos() {
    listError = '';
    try { videos = (await app.client.get<{ videos: SharableVideo[] }>(`/api/rooms/${room.id}/videos`)).videos; }
    catch (e) { listError = (e as Error).message; }
  }
  const choosing = $derived(room.host && !hostMovie.sharing && !hostMovie.busy);
  $effect(() => { if (choosing) void loadVideos(); });
  let jump = $state('');
  let quality = $state<'auto' | 'high' | 'medium' | 'low'>('auto');
  let viewer: HTMLVideoElement | undefined = $state();
  let hostSlot: HTMLDivElement | undefined = $state();
  let stats = $state('');
  let subsOn = $state(true);
  let subsPath = $state('');
  let volume = $state(1);
  let ducking = $state(true);
  let playing = $state(1);
  // who is talking comes from the browser's own level meter (direct calls) and from the server (a call with a movie runs through it)
  const speakers = $derived({ ...calls.speaking, ...Object.fromEntries(calls.peers.filter((p) => p.speaking).map((p) => [p.id, true])) });
  const talking = $derived(othersSpeaking(speakers, calls.localSpeaking, calls.server?.movieFrom ?? null));
  // the movie slides down while somebody talks and back up after
  $effect(() => {
    const want = targetVolume(volume, talking, ducking);
    const timer = setInterval(() => {
      playing = easeVolume(playing, want);
      if (viewer) viewer.volume = playing;
      if (playing === want) clearInterval(timer);
    }, 50);
    return () => clearInterval(timer);
  });
  const sharedByMe = $derived(hostMovie.sharing || hostMovie.busy);
  const theirs = $derived(calls.movie && !sharedByMe ? calls.movie : null);
  const directStream = $derived(calls.peers.find(peer => peer.id === calls.movie?.from)?.movieStream);

  $effect(() => { if (hostSlot) { const el = hostMovie.element(); if (el.parentElement !== hostSlot) hostSlot.appendChild(el); } });
  $effect(() => {
    if (!viewer || !calls.inCall || !calls.watching) return;
    const server = calls.server;
    if (server) return server.attachMovie(viewer);
    const stream = directStream;
    if (!stream) return;
    const el = viewer;
    el.srcObject = stream;
    void el.play().catch(() => { el.controls = true; });
    return () => { el.srcObject = null; };
  });
  $effect(() => {
    stats = '';
    const server = calls.server;
    if (!theirs || !calls.inCall || !calls.watching || !server) return;
    return watchMovieStats(() => server.movieStats(), (value) => { stats = value; });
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
        <p class="muted" style="margin:0">Send a video from this computer to everyone in the call, using your upload connection. Everyone else watches the stream or plays their own copy.</p>
        {#if listError}<div class="row wrap" role="alert"><span>Your videos could not be listed: {listError}</span><button class="btn" onclick={loadVideos}>Try again</button></div>
        {:else if videos && !videos.length}<p class="muted" style="margin:0">There are no videos in your downloads or shared folders yet.</p>
        {:else if videos}
          <div class="field-row"><label for="mf">Find a video</label><input id="mf" class="input" data-testid="movie-find" bind:value={find} placeholder="part of its name" /></div>
          <div class="field-row"><label for="ml">Your videos</label>
            <select id="ml" class="input" size="5" data-testid="movie-list" bind:value={path}>
              {#each shown as v (v.path)}<option value={v.path} title={v.folder}>{v.name} · {bytes(v.size)}{v.finished ? '' : ' · still downloading'}</option>{:else}<option disabled>No video has that in its name</option>{/each}
            </select></div>
        {/if}
        <div class="field-row"><label for="mp">Or its path</label><input id="mp" class="input" data-testid="movie-path" bind:value={path} placeholder="a video inside your downloads or shared folders" /></div>
        <button class="btn primary" data-testid="movie-share" disabled={!path.trim() || !calls.inCall} onclick={() => hostMovie.share(room.id, path.trim())}><Icon name="play" size={14} /> Send to the room</button>
        <button class="btn" data-testid="screen-share" disabled={!calls.inCall} onclick={() => hostMovie.shareScreen(room.id)}>Share a screen or window</button>
        {#if !calls.inCall}<p class="muted" style="margin:0">Join the call first.</p>{/if}
      {:else}
        <div class="row spread wrap"><span class="tname grow" data-testid="movie-title">{hostMovie.title}</span>{#if hostMovie.transcoded}<span class="muted">made playable by FFmpeg</span>{/if}</div>
        <div class="stage"><div bind:this={hostSlot}></div>{#if hostMovie.cue}<div class="cue" data-testid="host-cue">{hostMovie.cue}</div>{/if}</div>
        <div class="row wrap">
          {#if hostMovie.transcoded && !hostMovie.screen}<input class="input" aria-label="Jump to" placeholder="m:ss" bind:value={jump} /><button class="btn" onclick={() => { const s = seconds(jump); if (!Number.isNaN(s)) void hostMovie.jump(s); }}>Jump</button>{/if}
          {#if !hostMovie.screen}<input class="input" aria-label="Subtitle file" data-testid="subs-path" placeholder="a .srt or .vtt file in your folders" bind:value={subsPath} /><button class="btn" data-testid="subs-use" disabled={!subsPath.trim()} onclick={() => hostMovie.setSubtitles(subsPath.trim())}>Use subtitles</button>{/if}
          <button class="btn" data-testid="movie-stop" onclick={() => hostMovie.stop()}>Stop sending</button>
        </div>
      {/if}
      {#if hostMovie.error}<p class="notice" role="alert" data-testid="movie-error">{hostMovie.error}{#if hostMovie.unsent} <button class="btn small" data-testid="movie-resend" onclick={() => void hostMovie.sendAgain()}>Send it again</button>{/if}</p>{/if}
    {:else if theirs}
      <div class="row spread wrap"><span class="tname grow" data-testid="movie-title">{theirs.title}</span><span class="muted" data-testid="movie-stats">{stats}</span></div>
      {#if !calls.inCall}
        <p class="muted" style="margin:0">A movie is being sent to the room. Join the call to watch it here, or play your own copy.</p>
      {:else}
        <label class="row"><input type="checkbox" data-testid="movie-watch" checked={calls.watching} onchange={(e) => calls.setWatching(e.currentTarget.checked)} /> Watch the stream (leave off to play your own copy)</label>
        {#if calls.watching}
          <!-- svelte-ignore a11y_media_has_caption -->
          <div class="stage">
          <video bind:this={viewer} data-testid="movie-view" data-volume={playing.toFixed(2)} autoplay playsinline class="movie-view"></video>
          {#if subsOn && calls.cue}<div class="cue" data-testid="movie-cue">{calls.cue}</div>{/if}
          </div>
          <div class="row wrap"><label for="mv" class="muted">Volume</label><input id="mv" type="range" min="0" max="1" step="0.05" data-testid="movie-volume" bind:value={volume} /><label class="row"><input type="checkbox" data-testid="movie-ducking" bind:checked={ducking} /> Lower it while someone talks</label></div>
          <label class="row"><input type="checkbox" data-testid="subs-toggle" bind:checked={subsOn} /> Show the host's subtitles</label>
          {#if calls.server}<div class="row wrap"><label for="mq" class="muted">Quality</label>
            <select id="mq" class="input" data-testid="movie-quality" bind:value={quality}><option value="auto">Automatic</option><option value="high">High</option><option value="medium">Medium</option><option value="low">Low</option></select></div>{/if}
        {/if}
      {/if}
    {/if}
  </Panel>
{/if}

<style>
  .movie-view { width: 100%; max-height: 360px; background: #000; border-radius: var(--radius, 8px); }
  .stage { position: relative; }
  .cue { position: absolute; left: 8%; right: 8%; bottom: 8%; text-align: center; color: #fff; background: rgba(0,0,0,.6); padding: 4px 8px; border-radius: 6px; white-space: pre-line; pointer-events: none; }
  .notice { color: var(--warning); margin: 8px 0; }
</style>

<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { visiblePoll } from '../lib/visiblePoll';
  import { app } from '../lib/store.svelte';
  import { Freshness, latestOnly } from '../lib/latest';
  import { clock } from '../lib/fmt';
  import type { PlayerState } from '../lib/engine/types';

  let p = $state<PlayerState | null>(app.player);
  let volumeDrag = $state<number | null>(null);
  let dragging = $state(false);
  let pendingSeek = $state<number | null>(null);
  const fresh = new Freshness();
  let drag = $state(0);

  $effect(() => {
    let alive = true;
    const load = async () => { const current = fresh.ask(); try { const s = await app.client.get<PlayerState>('/api/player'); if (alive && current()) { p = s; app.player = s; } } catch { /* the banner says the engine is away */ } };
    const stop = visiblePoll(load, 1000);
    return () => { alive = false; stop(); };
  });

  const playing = $derived(p?.state === 'playing');
  const idle = $derived(!p || p.state === 'idle' || p.state === 'stopped');
  const volume = $derived(volumeDrag ?? Math.min(100, p?.volume ?? 100));
  const doing = $derived(({ paused: 'paused', ended: 'finished', failed: 'stopped with an error', loading: 'opening' } as Record<string, string>)[p?.state ?? ''] ?? 'playing while it downloads');
  const why = $derived(({ resume: 'The download is paused.', peers: 'No peers are connected. Looking for more.', pieces: 'Nobody who is connected has this part yet. Looking for more.' } as Record<string, string>)[p?.waitingFor ?? '']);
  const dur = $derived(p?.durationMs ?? 0);
  const pos = $derived(dragging ? drag : (pendingSeek ?? p?.positionMs ?? 0));
  const frac = $derived(dur > 0 ? Math.min(1, pos / dur) : 0);
  const ranges = $derived((p?.downloaded as [number, number][] | undefined) ?? []);
  const call = (label: string, path: string, body: unknown = {}) => app.act(label, async () => {
    const current = fresh.command();
    const s = await app.client.post<PlayerState>(path, body);
    if (current()) p = s;
  });
  const seek = latestOnly<number>((positionMs) => call('Seek', '/api/player/seek', { positionMs }));
  const toggle = () => call(playing ? 'Pause' : 'Play', playing ? '/api/player/pause' : '/api/player/resume');
  function commit(e: Event) {
    const v = Number((e.currentTarget as HTMLInputElement).value);
    dragging = false;
    pendingSeek = Math.round(v * dur);
    void seek(pendingSeek).then((last) => { if (last) pendingSeek = null; });
  }
  const select = (kind: 'audio' | 'subtitle', id: number) => call(kind === 'audio' ? 'Audio track' : 'Subtitles', `/api/player/${kind}`, { id });
</script>

<Hero title="Player" kicker={p?.file ? `${p.file}` : 'Nothing is playing'} sub={p && !idle ? `${p.backend ?? ''} · ${p.buffering ? 'buffering ' + Math.round(p.bufferPercent ?? 0) + '%' : doing}` : 'Open a torrent and choose “Watch while it downloads”.'} sfx="PLAY">
  {#snippet actions()}{#if p?.hash}<Chip tone={p.buffering ? 'warn' : 'ok'}>{p.buffering ? 'buffering' : 'buffer healthy'}</Chip><a class="btn" href={`#/torrent/${p.hash}/overview`}>Back to torrent</a>{:else}<a class="btn" href="#/dashboard">Pick a torrent</a>{/if}{/snippet}
</Hero>

<div class="grid cols-player">
  <Panel class="player-panel">
    <div class="screen">
      <svg viewBox="0 0 640 360" preserveAspectRatio="xMidYMid slice" role="img" aria-label={idle ? 'Nothing is playing' : `Playing ${p?.file} in ${p?.backend}`}>
        <defs><linearGradient id="vidSky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="var(--accent)" stop-opacity="0.45" /><stop offset="1" stop-color="var(--accent2)" stop-opacity="0.3" /></linearGradient></defs>
        <rect width="640" height="360" fill="url(#vidSky)" /><circle cx="470" cy="130" r="54" fill="var(--text)" opacity="0.8" />
        <path d="M0,300 L120,200 L210,270 L330,160 L460,280 L560,210 L640,290 V360 H0Z" fill="var(--bg)" opacity="0.88" />
      </svg>
      <button class="big-play" aria-label={playing ? 'Pause' : 'Play'} onclick={toggle} disabled={idle}><Icon name={playing ? 'pause' : 'play'} size={34} /></button>
      {#if p?.note}<span class="subtitle">{p.note}</span>{/if}
      {#if !idle && (pendingSeek !== null || p?.buffering || p?.state === 'loading')}
        <div class="loading-scene" role="status">
          <strong class="buffering">Loading {dur ? clock(pos) : 'video'}</strong>
          {#if pendingSeek === null && p?.buffering && why}
            <span>{why}</span>
            {#if p.waitingFor === 'resume' && p.hash}<button class="btn small" onclick={() => p?.hash && app.resume(p.hash, false)}>Resume download</button>{/if}
          {:else if pendingSeek === null && p?.buffering}
            <span>Buffer {Math.round(p.bufferPercent ?? 0)}%{p.bufferEtaSeconds ? ' / about ' + p.bufferEtaSeconds + 's remaining' : ''}</span>
          {/if}
        </div>
      {/if}
    </div>
    <div class="controls">
      <button class="btn small" aria-label={playing ? 'Pause' : 'Play'} onclick={toggle} disabled={idle}><Icon name={playing ? 'pause' : 'play'} size={14} /></button>
      <span class="mono">{clock(pos)}</span>

      <div class="seek">
        {#each ranges as r}<i class="have" style={`left:${r[0] * 100}%;width:${Math.max(0, r[1] - r[0]) * 100}%`}></i>{/each}
        <i class="played" style={`width:${frac * 100}%`}></i>
        <input type="range" min="0" max="1" step="0.001" value={frac} aria-label="Seek" disabled={idle || dur <= 0} oninput={(e) => { dragging = true; drag = Number(e.currentTarget.value) * dur; }} onchange={commit} />
      </div>
      <span class="mono">{clock(dur)}</span>
      <span class="vol" title="Volume"><button class="mute" class:off={p?.muted} aria-label="Mute" aria-pressed={!!p?.muted} disabled={idle} onclick={() => call('Mute', '/api/player/volume', { muted: !p?.muted })}><Icon name="volume" size={14} /></button><input type="range" min="0" max="100" value={volume} aria-label="Volume" oninput={(e) => (volumeDrag = Number(e.currentTarget.value))} onchange={(e) => call('Volume', '/api/player/volume', { percent: Number(e.currentTarget.value) }).finally(() => (volumeDrag = null))} disabled={idle} /></span>
      <button class="btn small" aria-label="Stop" onclick={() => call('Stop', '/api/player/stop')} disabled={idle}><Icon name="x" size={14} /></button>
    </div>
    <div class="row muted legend wrap"><span class="k-played">played</span><span class="k-have">downloaded</span><span class="k-miss">still to come</span></div>
  </Panel>
  <div class="stack">
    <Panel title="Download keeps ahead">
      <Bar value={(p?.bufferPercent ?? 0) / 100} active={!!p?.buffering} />
      <p class="muted" style="margin:0">Pieces are fetched in playing order near the playhead, then the rest.</p>
    </Panel>
    <Panel title="Tracks">
      <div class="field"><div><b>Audio</b></div>
        <select class="input" aria-label="Audio track" onchange={(e) => select('audio', Number(e.currentTarget.value))} disabled={!p?.audioTracks?.length}>
          {#each p?.audioTracks ?? [] as t}<option value={t.id} selected={t.selected}>{t.label}</option>{:else}<option>none</option>{/each}</select></div>
      <div class="field"><div><b>Subtitles</b></div>
        <select class="input" aria-label="Subtitles" onchange={(e) => select('subtitle', Number(e.currentTarget.value))} disabled={!p?.subtitleTracks?.length}>
          <option value="-1">Off</option>{#each p?.subtitleTracks ?? [] as t}<option value={t.id} selected={t.selected}>{t.label}</option>{/each}</select></div>
      <div class="row wrap">{#each [0.75, 1, 1.25, 1.5, 2] as s}<button class="chip-btn" aria-pressed={!idle && p?.speed === s} onclick={() => call('Speed', '/api/player/speed', { speed: s })} disabled={idle}>{s}×</button>{/each}</div>
    </Panel>
    <Panel title="Player"><div class="row wrap"><Chip tone={p?.backend ? 'ok' : 'mute'}>{p?.backend ?? 'idle'}</Chip>{#if p?.error}<Chip tone="bad">{p.error}</Chip>{/if}</div></Panel>
  </div>
</div>

<style>
  .mute { all: unset; display: inline-flex; cursor: pointer; position: relative; }
  .mute:focus-visible { outline: 2px solid var(--accent); outline-offset: 3px; }
  .mute.off { opacity: 0.75; }
  .mute.off::after { content: ''; position: absolute; left: -1px; right: -1px; top: 50%; height: 2px; background: currentColor; transform: rotate(45deg); }
  .loading-scene {
    position: absolute; inset: 0; z-index: 2; background: rgb(0 0 0 / 82%); color: white;
    display: grid; place-content: center; justify-items: center; gap: 0.6rem;
  }
</style>

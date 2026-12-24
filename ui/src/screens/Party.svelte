<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import CallPanel from '../lib/components/CallPanel.svelte';
  import MoviePanel from '../lib/components/MoviePanel.svelte';
  import { fx } from '../lib/fx.svelte';
  import { visiblePoll } from '../lib/visiblePoll';
  import { app } from '../lib/store.svelte';
  import { clock } from '../lib/fmt';
  import { hostMovie } from '../lib/calls/movie.svelte';
  import type { Hosting, Room, PlayerState } from '../lib/engine/types';

  interface Watch { host: boolean; playing: boolean; positionMs: number; speed: number; synced: boolean; error?: string | null; clockOffsetMs: number; policy: string; canControl?: boolean; controllers?: string[]; queue?: QueueItem[]; reactions?: Reaction[]; [k: string]: unknown }
  interface Reaction { positionMs: number; emoji: string; from: string }
  interface QueueItem { id: number; title: string; addedBy: string; votes: number; voters: string[]; voted: boolean }
  let watch = $state<Watch | null>(null);
  /** This person's own player: its audio and subtitle choice is theirs alone and is never sent to the room. */
  let mine = $state<PlayerState | null>(null);
  let name = $state('');
  let display = $state('');
  let relay = $state('');
  let busy = $state('');
  let hosting = $state<Hosting | null>(null);
  /** The way to host is this person's choice and stays what they chose; it is never switched for them. */
  let mode = $state<'internet' | 'local'>(savedMode() ?? 'local');
  let chose = savedMode() !== null;
  /** Why the last try to host or join did not work, and why the last party ended, until the next try. */
  let failed = $state<{ host: boolean; text: string } | null>(null);
  let ended = $state('');
  let now = $state(Date.now());
  const MODE_KEY = 'peernexus.party.mode';
  function savedMode(): 'internet' | 'local' | null {
    try { const m = localStorage.getItem('peernexus.party.mode'); return m === 'internet' || m === 'local' ? m : null; } catch { return null; }
  }
  function choose(next: 'internet' | 'local') {
    mode = next; chose = true; failed = null;
    try { localStorage.setItem(MODE_KEY, next); } catch { /* it lasts until the page closes */ }
  }
  async function loadHosting() {
    hosting = await app.client.get<Hosting>('/api/rooms/hosting').catch(() => null);
    if (!chose && hosting?.relay) mode = 'internet';
  }
  const inRoom = $derived(!!app.room);
  $effect(() => { if (!inRoom) return visiblePoll(loadHosting, 5000); });
  $effect(() => {
    if (app.partyInvite) {
      if (app.joinDraft && app.joinDraft !== app.partyInvite) app.earlierInvites.push(app.joinDraft);
      app.joinDraft = app.partyInvite;
      app.partyInvite = '';
    }
  });
  let locator = $state('');
  /** Reactions shown for a moment as the video passes the time they were made (the live ones too). */
  let replayed = $state<{ key: string; emoji: string; who: string; until: number }[]>([]);
  let clockBase = { pos: 0, at: 0, playing: false, speed: 1, last: -1, shown: new Set<string>() };
  let suggestion = $state('');
  let suggestionTitle = $state('');
  const room = $derived(app.room);
  const draft = $derived(room ? app.drafts.forRoom(room.id) : null);
  let loadVersion = 0;
  let watched = '';

  async function load() {
    const version = ++loadVersion;
    try {
      const rooms = await app.client.get<Room[]>('/api/rooms');
      if (version !== loadVersion) return;
      app.room = rooms[0] ?? null;
      // a question that fails once leaves what is on the screen; only another room starts empty
      if (app.room?.id !== watched) { watched = app.room?.id ?? ''; watch = null; mine = null; }
      if (app.room) {
        const now = await app.client.get<Watch>(`/api/rooms/${app.room.id}/watch`).catch(() => null);
        if (version !== loadVersion) return; // a late answer may be about a room that is over
        if (now) watch = now;
      }
      if (app.room && watch) mine = await app.client.get<PlayerState>('/api/player').catch(() => mine);
    } catch { /* banner */ }
  }
  $effect(() => visiblePoll(load, 1500));
  $effect(() => app.client.onEvent((e) => {
    if (e.type === 'room') {
      const who = typeof e.name === 'string' ? e.name : 'Someone';
      // the room ended without this person leaving it: say why, and calls end with the room
      if (e.event === 'closed' && typeof e.reason === 'string' && e.reason !== 'left') ended = e.reason;
      if (e.event === 'host') app.toast('done', app.room?.members.find((m) => m.me)?.nodeId === e.nodeId ? 'You are the host now' : `${who} is the host now`);
      if (e.event === 'offer' && e.state === 'declined') app.toast('error', `${who} did not want to take over the room`);
      if (e.event === 'offer' && (e.state === 'failed' || e.state === 'expired')) app.toast('error', typeof e.text === 'string' ? `The room was not handed over. ${e.text}` : 'The offer to take over the room was not answered in time');
      if (e.event === 'notice' && typeof e.text === 'string') app.toast('error', e.text);
      void load();
    }
  }));

  async function enter(host: boolean) {
    if (busy) return;
    failed = null;
    ended = '';
    busy = host ? 'Creating...' : 'Joining...';
    try {
      const body = host ? { name: name.trim() || undefined, autoHost: true, mode, relay: mode === 'internet' ? relay.trim() || undefined : undefined }
        : { link: app.joinDraft.trim(), useInviteRelay: true };
      app.room = await app.client.post<Room>(host ? '/api/rooms' : '/api/rooms/join',
        { ...body, displayName: display.trim() || undefined });
      app.joinDraft = '';
      app.earlierInvites = [];
      await load();
    } catch (e) {
      failed = { host, text: (e as Error).message };
    } finally {
      busy = '';
    }
  }
  const leaveQuestion = () => !room ? '' : room.host && room.localParty && here > 1 ? 'End the party for everyone? It runs on this computer. To let it go on, choose "Make host" for somebody first.'
    : room.host && here > 1 ? 'Leave this room? The person who has been here longest becomes the host.' : 'Leave this room?';
  const myId = $derived(room?.members.find((m) => m.me)?.nodeId);
  const offeredName = $derived(room?.members.find((m) => m.nodeId === room.offeredTo)?.name ?? 'them');
  const makeCode = () => room && app.act('Room code', async () => { await app.client.post(`/api/rooms/${room.id}/code`, {}); await load(); });
  const endCode = () => room && app.act('Room code', async () => { await app.client.del(`/api/rooms/${room.id}/code`); await load(); });
  const codeLeft = $derived(room?.codeExpiresAt ? Math.max(0, Math.ceil((room.codeExpiresAt - now) / 60_000)) : 0);
  $effect(() => { if (room?.code) return visiblePoll(async () => { now = Date.now(); }, 10_000); });
  const retryWatch = () => room && app.act('Open the video', async () => { await app.client.post(`/api/rooms/${room.id}/watch/retry`, {}); await load(); });
  // only the host sends a movie: stop when the room went to somebody else or ended
  $effect(() => { if ((hostMovie.sharing || hostMovie.busy) && !room?.host) void hostMovie.stop(); });
  const leave = () => room && confirm(leaveQuestion()) && app.act('Leave', async () => { await app.client.del(`/api/rooms/${room.id}`); app.room = null; watch = null; });
  async function send(retry = false) {
    if (!room || !draft || draft.sending) return;
    const id = room.id;
    const current = draft;
    await current.send(message => app.client.post(`/api/rooms/${id}/say`, message, AbortSignal.timeout(15000)), retry);
    if (room?.id === id && !current.failed) await load();
  }
  const moderate = (action: string, nodeId?: string) => room && app.act('Room', async () => { await app.client.post(`/api/rooms/${room.id}/moderate`, { action, nodeId }); await load(); });
  const removeMember = (m: { nodeId: string; name: string }) => confirm(`Remove ${m.name} from the room? They will not be able to come back.`) && moderate('remove', m.nodeId);
  const react = (emoji: string) => room && app.act('React', () => app.client.post(`/api/rooms/${room.id}/react`, { emoji }));
  const cmd = (what: string, body?: unknown) => room && app.act('Watch party', async () => { await app.client.post(`/api/rooms/${room.id}/watch/${what}`, body ?? {}); await load(); });
  const pick = (kind: 'audio' | 'subtitle', id: number) => app.act(kind === 'audio' ? 'Audio track' : 'Subtitles', async () => { mine = await app.client.post<PlayerState>(`/api/player/${kind}`, { id }); });
  const suggest = () => room && app.act('Suggest a video', async () => { await app.client.post(`/api/rooms/${room.id}/queue`, { locator: suggestion.trim(), title: suggestionTitle.trim() || undefined }); suggestion = ''; suggestionTitle = ''; await load(); });
  const vote = (q: QueueItem) => room && app.act('Vote', async () => { await app.client.post(`/api/rooms/${room.id}/queue/${q.id}/vote`, { on: !q.voted }); await load(); });
  const dequeue = (q: QueueItem) => room && app.act('Remove from the queue', async () => { await app.client.del(`/api/rooms/${room.id}/queue/${q.id}`); await load(); });
  const playNext = () => room && app.act('Play next', async () => { await app.client.post(`/api/rooms/${room.id}/queue/next`, {}); await load(); });
  const adder = (q: QueueItem) => room?.members.find((m) => m.nodeId === q.addedBy)?.name ?? 'someone';
  const queue = $derived([...(watch?.queue ?? [])].sort((a, b) => b.votes - a.votes || a.id - b.id));
  const REACTIONS = ['👍', '😂', '😮', '❤️', '🔥'];
  const reactAtMoment = (emoji: string) => room && app.act('React', async () => { await app.client.post(`/api/rooms/${room.id}/watch/react`, { emoji }); await load(); });
  $effect(() => {
    // the playback clock between two polls, and what it passes
    if (watch) clockBase = { ...clockBase, pos: watch.positionMs, at: performance.now(), playing: watch.playing, speed: watch.speed };
  });
  $effect(() => {
    if (fx.hidden || !watch) {
      clockBase.last = -1;
      return;
    }
    const timer = setInterval(() => {
      const now = performance.now();
      const pos = clockBase.pos + (clockBase.playing ? (now - clockBase.at) * clockBase.speed : 0);
      if (pos < clockBase.last - 1500) clockBase.shown = new Set(); // a seek back: they play again
      // the first look starts a moment behind the video, so that what was reacted a second ago is not played again; the
      // window also starts a little before the last look, so a reaction made at the very moment the video is at shows
      const from = (clockBase.last < 0 ? pos - 300 : clockBase.last) - 400;
      clockBase.last = pos;
      for (const r of watch?.reactions ?? []) {
        const key = `${r.positionMs}|${r.from}|${r.emoji}`;
        if (r.positionMs > from && r.positionMs <= pos && !clockBase.shown.has(key)) {
          clockBase.shown.add(key);
          const who = room?.members.find((m) => m.nodeId === r.from)?.name ?? '';
          replayed = [...replayed.filter((x) => x.until > now), { key: key + now, emoji: r.emoji, who, until: now + 3500 }].slice(-8);
        }
      }
      if (replayed.length && replayed.some((x) => x.until <= now)) replayed = replayed.filter((x) => x.until > now);
    }, 200);
    return () => clearInterval(timer);
  });
  const attach = () => room && app.act('Attach', async () => { await app.client.post(`/api/rooms/${room.id}/watch`, { locator: locator.trim() }); locator = ''; await load(); });
  async function copy(text: string, what = 'Invite') { try { await navigator.clipboard.writeText(text); app.toast('done', `${what} copied`); } catch { app.toast('error', 'Copying is blocked here; select the invite and copy it by hand'); } }
  const initials = (n: string) => n.split(/\s+/).map((w) => w[0]).join('').slice(0, 2).toUpperCase();
  const here = $derived(room?.members.filter((m) => m.present).length ?? 0);
  const chat = $derived((room?.messages ?? []).filter((m) => m.event === 'chat' || m.event === 'reaction'));
</script>

{#if !room}
  <Hero title="Watch party" kicker="No room yet" sub="Make a room, send the invite, and everyone's video stays together." sfx="LIVE!" />
  {#if ended}
    <div class="panel" role="status" data-testid="party-ended"><div class="row spread wrap"><span class="grow">{ended}.</span><button class="btn" onclick={() => { ended = ''; }}>OK</button></div></div>
  {/if}
  <div class="grid cols-2e">
    <Panel title="Start a room">
      <div class="field-row"><label for="rn">Room name</label><input id="rn" class="input" bind:value={name} placeholder="Friday film night" /></div>
      <div class="field-row"><label for="dn">Your name</label><input id="dn" class="input" bind:value={display} placeholder="Shown to the others" /></div>
      <fieldset class="modes">
        <legend>Who can join</legend>
        <label class="row"><input type="radio" name="mode" value="local" checked={mode === 'local'} onchange={() => choose('local')} data-testid="mode-local" /> People on this network</label>
        <label class="row"><input type="radio" name="mode" value="internet" checked={mode === 'internet'} onchange={() => choose('internet')} data-testid="mode-internet" /> Friends anywhere, through a relay</label>
      </fieldset>
      {#if mode === 'local'}
        <p class="muted" data-testid="mode-status">{hosting?.localProblem ?? 'The party runs on this computer and is not reachable from the internet. If friends cannot connect, check that everyone is on the same Wi-Fi (not a guest one) and that the firewall allows PeerNexus on private networks.'}</p>
      {:else}
        <p class="muted" data-testid="mode-status">{hosting?.relay ? `Your relay: ${hosting.relay} (${hosting.relayConnected ? 'connected' : 'not connected right now'}).` : 'No relay is set up. Enter one here, or add it in Settings.'}</p>
        <details open={!hosting?.relay}>
          <summary>{hosting?.relay ? 'Use another relay for this party' : 'Relay'}</summary>
          <label for="relay">Internet relay</label>
          <input class="input" id="relay" data-paste placeholder="wss://your-relay.example/relay" bind:value={relay} />
        </details>
      {/if}
      {#if failed?.host}
        <div role="alert" class="party-failure" data-testid="host-failed"><span>{failed.text}</span>
          {#if mode === 'internet' && !hosting?.localProblem}<button class="btn" data-testid="host-locally" disabled={!!busy} onclick={() => { choose('local'); void enter(true); }}>Host on this network instead</button>{/if}</div>
      {/if}
      <button class="btn primary" disabled={!!busy} onclick={() => enter(true)}>{busy === 'Creating...' ? busy : 'Create the room'}</button>
    </Panel>
    <Panel title="Join with an invite">
      <div class="field-row"><label for="jl">Invite</label><input data-paste id="jl" class="input" bind:value={app.joinDraft} placeholder="peernexus://room/… or a room code" /></div>
      {#if app.earlierInvites.length}
        <button class="btn small" disabled={!!busy} onclick={() => app.joinDraft = app.earlierInvites.pop() ?? ''}>Restore previous invite</button>
      {/if}
      <p class="muted" style="margin:0">Paste the private invite from your host, or type the room code. For local parties, connect to the same network first.</p>
      {#if failed && !failed.host}<div role="alert" class="party-failure" data-testid="join-failed">{failed.text}</div>{/if}
      <button class="btn primary" disabled={!!busy || !app.joinDraft.trim()} onclick={() => enter(false)}>{busy === 'Joining...' ? busy : 'Join'}</button>
    </Panel>
  </div>
{:else}
  <Hero title="Watch party" kicker={`Room · ${room.name} · ${here} here`} sub={watch ? (watch.synced ? `In sync, ${Math.abs(watch.clockOffsetMs)} ms apart.` : 'Catching up…') : 'Nothing is attached to the room yet.'} sfx="LIVE!">
    {#snippet actions()}<Chip tone="ok">{room.host ? 'host · you' : 'guest'}</Chip>{#if room.host}<button class="btn" data-testid="lock-room" aria-pressed={!!room.locked} onclick={() => moderate(room.locked ? 'unlock' : 'lock')}>{room.locked ? 'Room locked: open it' : 'Lock the room'}</button>{/if}<button class="btn" onclick={() => copy(room.link)}><Icon name="link" size={16} /> Copy invite</button><button class="btn" onclick={leave}>Leave room</button>{/snippet}
  </Hero>

  {#if room.connected === false}
    <div class="panel" role="status" data-testid="party-reconnecting"><strong>{room.host ? 'Your connection to the relay is down' : 'The connection to the host is down'}</strong><span class="muted"> Trying again. {room.host ? 'Nobody new can join until it is back.' : 'You keep your place; if the host does not come back, somebody else takes over or the party ends.'}</span></div>
  {/if}
  {#if room.offeredTo && !room.host && room.offeredTo === myId}
    <div class="panel" role="alertdialog" aria-label="Take over the room?" data-testid="host-offer">
      <p>The host asks you to take over the room. You would control what plays, and who can stay.{room.httpsLink.startsWith('http://') ? ' The party would run on your computer, so it ends when you leave.' : ''}</p>
      <div class="row wrap"><button class="btn primary" data-testid="accept-host" onclick={() => moderate('accept-host')}>Become the host</button><button class="btn" data-testid="decline-host" onclick={() => moderate('decline-host')}>No, thanks</button></div>
    </div>
  {:else if room.offeredTo && room.host}
    <div class="panel" role="status" data-testid="offer-waiting"><div class="row spread wrap"><span class="grow">Waiting for {offeredName} to agree to take over.</span><button class="btn" onclick={() => moderate('cancel-offer')}>Take it back</button></div></div>
  {/if}
  {#if room.host}
    <Panel title="Room code">
      {#if room.code}
        <div class="row spread wrap"><output class="mono code" data-testid="room-code">{room.code}</output><span class="muted">works for {codeLeft} more {codeLeft === 1 ? 'minute' : 'minutes'}</span></div>
        <div class="row wrap"><button class="btn" onclick={() => copy(room.code!, 'Code')}>Copy code</button><button class="btn" data-testid="end-code" onclick={endCode}>End it now</button></div>
      {:else}
        <p class="muted" style="margin:0">A short code to read out loud instead of the invite. It works for 10 minutes; the invite keeps working.</p>
        <button class="btn" data-testid="make-code" onclick={makeCode}>Make a code</button>
      {/if}
    </Panel>
  {/if}
  {#if room.localParty}
    <Panel title="Local party">
      <p>Send the invite to friends using PeerNexus on the same network. Keep this computer connected while you host. Join the call to talk or share a movie.</p>
      <input class="input" aria-label="Private party invite" readonly value={room.link} onclick={(e) => e.currentTarget.select()} />
    </Panel>
  {/if}
  <div class="grid cols-party">
    <div class="stack">
      <div class="tiles">
        {#each room.members as m (m.nodeId)}
          <div class="tile member" class:behind={!m.present}>
            <div class="avatar" aria-hidden="true">{initials(m.name)}</div>
            <div class="tile-meta"><span class="tname" title={m.name}>{m.name}{m.me ? ' (you)' : ''}</span><span class="mono muted">{m.host ? 'host' : 'guest'}{watch?.controllers?.includes(m.nodeId) ? ' · controls playback' : ''}</span></div>
            <Chip tone={m.present ? 'ok' : 'warn'}>{m.present ? 'here' : 'away'}</Chip>
            {#if room.host && !m.me}<div class="row"><button class="btn" data-testid="toggle-control" aria-pressed={!!watch?.controllers?.includes(m.nodeId)} disabled={!m.present} onclick={() => moderate(watch?.controllers?.includes(m.nodeId) ? 'revoke-control' : 'allow-control', m.nodeId)}>{watch?.controllers?.includes(m.nodeId) ? 'Take back control' : 'Let them control'}</button><button class="btn" data-testid="ask-mute" disabled={!m.present} onclick={() => moderate('mute', m.nodeId)}>Ask to mute</button><button class="btn" data-testid="offer-host" disabled={!m.present || !!room.offeredTo} onclick={() => moderate('offer-host', m.nodeId)}>Make host</button><button class="btn" data-testid="remove-member" onclick={() => removeMember(m)}>Remove</button></div>{/if}
          </div>
        {/each}
      </div>
      <CallPanel {room} />
      <MoviePanel {room} />
      <Panel title="Now playing">
        {#if watch?.error}
          <div role="alert" class="party-failure" data-testid="watch-error"><span>The video cannot be opened on this computer: {watch.error}</span><button class="btn" onclick={retryWatch}>Try again</button></div>
        {/if}
        {#if watch}
          <div class="row spread wrap"><span class="tname grow">{String(watch.title ?? watch.file ?? 'Attached video')}</span><span class="mono">{clock(watch.positionMs)}</span></div>
          <div class="row wrap">
            {#if !watch.canControl}<span class="muted" data-testid="no-control">The host controls play and pause. They can let you.</span>{:else}
            {#if watch.playing}<button class="btn" onclick={() => cmd('pause')}><Icon name="pause" size={14} /> Pause for everyone</button>{:else}<button class="btn" onclick={() => cmd('play')}><Icon name="play" size={14} /> Play for everyone</button>{/if}
            <button class="btn" onclick={() => cmd('seek', { positionMs: watch?.positionMs ?? 0 })}>Resync everyone</button>{/if}
            <Chip>{watch.speed}×</Chip><Chip>{watch.policy.toLowerCase()} controls</Chip>
          </div>
          <div class="row wrap" data-testid="reactions">
            {#each REACTIONS as e}<button class="chip-btn" data-testid="react" aria-label={`React with ${e}`} onclick={() => reactAtMoment(e)}>{e}</button>{/each}
            <span class="replay" style="display:inline-flex;gap:4px;min-height:1.6em;font-size:1.4rem" data-testid="replay" aria-live="polite">{#each replayed as x (x.key)}<span class="replayed" title={x.who}>{x.emoji}</span>{/each}</span>
          </div>
          <div class="row wrap" data-testid="own-tracks">
            <label class="row" for="own-audio">Your audio</label>
            <select id="own-audio" class="input" data-testid="own-audio" onchange={(e) => pick('audio', Number(e.currentTarget.value))} disabled={!mine?.audioTracks?.length}>
              {#each mine?.audioTracks ?? [] as t}<option value={t.id} selected={t.selected}>{t.label}</option>{:else}<option>none yet</option>{/each}</select>
            <label class="row" for="own-subs">Your subtitles</label>
            <select id="own-subs" class="input" data-testid="own-subs" onchange={(e) => pick('subtitle', Number(e.currentTarget.value))} disabled={!mine?.subtitleTracks?.length}>
              <option value="-1">Off</option>{#each mine?.subtitleTracks ?? [] as t}<option value={t.id} selected={t.selected}>{t.label}</option>{/each}</select>
            <span class="muted">only for you; everyone stays in sync</span>
          </div>
        {:else if room.host}
          <div class="field-row"><label for="loc">Video link</label><input id="loc" class="input" bind:value={locator} placeholder="a magnet link, a share link or a torrent hash" /></div>
          <button class="btn primary" disabled={!locator.trim()} onclick={attach}>Attach to the room</button>
        {:else}<p class="muted" style="margin:0">The host has not chosen a video yet.</p>{/if}
      </Panel>
      <Panel title="Up next">
        <ul class="queue" data-testid="queue" style="list-style:none;margin:0;padding:0;display:grid;gap:6px">
          {#each queue as q (q.id)}
            <li class="row spread wrap" data-testid="queue-item">
              <span class="tname grow" title={q.title}>{q.title} <span class="muted">· suggested by {adder(q)}</span></span>
              <button class="btn" data-testid="queue-vote" aria-pressed={q.voted} onclick={() => vote(q)}>{q.voted ? 'Voted' : 'Vote'} · {q.votes}</button>
              {#if room.host}<button class="btn" data-testid="queue-remove" aria-label={`Remove ${q.title} from the queue`} onclick={() => dequeue(q)}>Remove</button>{/if}
            </li>
          {:else}<li class="muted">Nothing is queued. Suggest a video below; the most voted plays next.</li>{/each}
        </ul>
        {#if room.host && queue.length}<button class="btn primary" data-testid="queue-next" onclick={playNext}>Play the top one now</button>{/if}
        <div class="field-row"><label for="sg">Suggest a video</label><input id="sg" class="input" data-testid="queue-link" bind:value={suggestion} placeholder="a magnet link, a share link or a torrent hash" /></div>
        <div class="field-row"><label for="sgt">Its name</label><input id="sgt" class="input" data-testid="queue-title" bind:value={suggestionTitle} placeholder="optional, shown in the list" /></div>
        <button class="btn" data-testid="queue-add" disabled={!suggestion.trim()} onclick={suggest}>Add to the queue</button>
      </Panel>
    </div>
    <div class="stack">
      <Panel title="Sync">
        <div class="stat"><div class="label">Offset from the host</div><div class="value">{watch ? `${Math.abs(watch.clockOffsetMs)} ms` : '—'}</div><div class="sub">the gap between your clock and the room's</div></div>
        <div class="row wrap"><Chip tone={watch?.synced ? 'ok' : 'warn'}>{watch ? (watch.synced ? 'in sync' : 'catching up') : 'nothing attached'}</Chip></div>
      </Panel>
      <Panel title="Chat" class="chat-panel">
        <ul class="chat" aria-label="Messages">
          {#each chat as m, i (i)}<li class:me={m.nodeId === room.members.find((x) => x.me)?.nodeId}><span class="who">{m.from}</span><span class="text">{m.event === 'reaction' ? m.emoji : m.text}</span></li>{/each}
        </ul>
        <div class="row">{#each ['🎉', '😂', '👍', '😮'] as e}<button class="chip-btn" aria-label={`React ${e}`} onclick={() => react(e)}>{e}</button>{/each}</div>
        {#if draft}
          {#if draft.sending}<span role="status">Sending…</span>{/if}
          {#if draft.failed}
            <div role="alert" class="chat-failure">
              <span>{draft.error}</span>
              {#if draft.text !== draft.failed.text}<q>{draft.failed.text}</q>{/if}
              <div class="row">
                <button class="btn" onclick={() => send(true)}>Retry</button>
                <button class="btn" onclick={() => draft?.dismiss()}>Dismiss</button>
              </div>
            </div>
          {/if}
          <form class="row" onsubmit={(e) => { e.preventDefault(); void send(); }}>
            <input class="input grow" placeholder="Say something" aria-label="Message" value={draft.text}
              oninput={(e) => draft?.edit(e.currentTarget.value)} />
            <button class="btn primary" type="submit" aria-label="Send"
              disabled={draft.sending || !draft.text.trim() || (!!draft.failed && draft.failed.text !== draft.text)}>
              <Icon name="send" size={16} />
            </button>
          </form>
        {/if}
      </Panel>
    </div>
  </div>
{/if}

<style>
  .modes { border: 0; margin: 0 0 8px; padding: 0; display: grid; gap: 6px; }
  .modes legend { padding: 0; margin-bottom: 4px; }
  .party-failure { display: grid; gap: 8px; justify-items: start; overflow-wrap: anywhere; color: var(--warning); }
  .code { font-size: 1.2rem; overflow-wrap: anywhere; user-select: all; }
  .chat-failure { display: grid; gap: 8px; overflow-wrap: anywhere; }
  .chat-failure q { max-height: 5em; overflow: auto; }
</style>

<script lang="ts">
  import { onMount } from 'svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { modal } from '../lib/modal';
  import { app } from '../lib/store.svelte';
  import { bytes, shortHash } from '../lib/fmt';
  import { encodeSelection } from '../lib/fileSelection';
  import { parseLink } from '../lib/link';
  import type { Detail, Priority } from '../lib/engine/types';

  let { link = '', ready }: { link?: string; ready?: Detail } = $props();
  const sources = ['Magnet or link', 'Torrent file', 'Create torrent'] as const;
  const inbox = app.inbox;
  const routed = $state({ ...inbox.draft, text: '', dest: '' });
  const draft = $derived(link ? routed : inbox.draft);
  let source = $state<(typeof sources)[number]>(inbox.files.length ? 'Torrent file' : 'Magnet or link');
  const file = $derived(inbox.files[0]);
  let previousFile = $state<File>();
  $effect(() => {
    if (ready || file === previousFile) return;
    previousFile = file;
    if (file && !link && !draft.text && source === 'Magnet or link') source = 'Torrent file';
  });
  const step = $derived(ready ? 'files' : 'source');
  const hash = $derived(ready?.hash ?? '');
  const detail = $derived(ready);
  let baseline = $state<string>();
  let on = $state<boolean[]>([]);
  let prio = $state<Priority[]>([]);
  $effect(() => {
    if (!ready) return;
    baseline = undefined;
    on = ready.files.map(f => f.priority !== 'SKIP');
    prio = ready.files.map(f => f.priority === 'SKIP' ? 'NORMAL' : f.priority || 'NORMAL');
  });
  let busy = $state(false);
  let sheet: HTMLDivElement;
  function close() {
    if (busy) return;
    if (ready) app.selectionDone(ready.hash);
    else location.hash = '#/dashboard';
  }
  let linkField = $state<HTMLTextAreaElement>();
  $effect(() => { if (linkField) linkField.focus(); });

  function acceptText(value: string) {
    if (ready || busy || !value.trim()) return;
    if (draft.text && draft.text !== value.trim()) {
      app.toast('info', 'Your link is still here. Select the text to replace it.');
    } else {
      draft.text = value.trim();
    }
    source = 'Magnet or link';
  }
  function paste(e: ClipboardEvent) {
    if (ready || busy || source === 'Create torrent' || e.clipboardData?.files.length) return;
    if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
    const value = e.clipboardData?.getData('text/plain');
    if (value) {
      e.preventDefault();
      acceptText(value);
    }
  }
  $effect(() => {
    const receive = (e: Event) => acceptText((e as CustomEvent<string>).detail);
    window.addEventListener('torrentpaste', receive);
    return () => window.removeEventListener('torrentpaste', receive);
  });
  function remove(item: File) {
    if (file === item) error = '';
    inbox.remove(item);
  }
  let made = $state('');
  let error = $state('');
  const parsed = $derived(draft.text.trim() ? parseLink(draft.text) : null);
  const listed = $derived(detail ? detail.files.filter((f) => !f.padding).length : 0);
  const chosen = $derived(detail ? detail.files.filter((f, i) => on[i] && !f.padding).length : 0);
  const picked = $derived(detail ? detail.files.filter((f, i) => on[i] && !f.padding).reduce((s, f) => s + f.size, 0) : 0);

  onMount(() => {
    if (ready) return;
    if (app.settings) draft.dest ||= String(app.settings.downloadDirectory ?? '');
    else void app.client.get<Record<string, string>>('/api/settings').then(s => {
      app.settings = s;
      draft.dest ||= String(s.downloadDirectory ?? '');
    }).catch(() => {});
    if (link) {
      source = 'Magnet or link';
      draft.text = link;
      void next();
    }
  });

  async function toBase64(f: File): Promise<string> {
    const buf = new Uint8Array(await f.arrayBuffer());
    let bin = '';
    for (let i = 0; i < buf.length; i += 0x8000) bin += String.fromCharCode(...buf.subarray(i, i + 0x8000));
    return btoa(bin);
  }

  async function create() {
    error = ''; made = '';
    if (!draft.makeSource.trim() || !draft.makeOutput.trim()) { error = 'Give the file or folder to wrap and where to save the .torrent'; return; }
    busy = true;
    try {
      const res = await app.client.post<{ infoHash: string; path: string }>('/api/torrents/create', {
        source: draft.makeSource.trim(), output: draft.makeOutput.trim(), trackers: draft.makeTrackers.split('\n').map((t) => t.trim()).filter(Boolean),
        comment: draft.makeComment, private: draft.makePrivate });
      made = res.path;
      app.toast('done', `Torrent created: ${shortHash(res.infoHash)}`);
    } catch (e) { error = (e as Error).message; } finally { busy = false; }
  }

  async function next() {
    if (busy || inbox.submitting) return;
    const submitted = source === 'Torrent file' ? file : null;
    const route = location.hash;
    error = '';
    busy = true;
    try {
      const body: Record<string, unknown> = { outputDir: draft.dest || undefined, chooseFiles: true };
      inbox.submitting = true;
      if (submitted) body.torrentBase64 = await toBase64(submitted);
      else if (parsed?.kind === 'magnet' || parsed?.kind === 'torrent-url') body.input = parsed.raw;
      else if (parsed?.kind === 'peernexus') body.link = parsed.raw;
      else { error = 'Paste a magnet link, a PeerNexus share link or the address of a .torrent file'; return; }
      const res = await app.client.post<{ hash: string }>('/api/torrents', body);
      if (submitted) {
        inbox.remove(submitted);
        if (inbox.files.length) inbox.continueAfter = res.hash;
      } else {
        draft.text = '';
      }
      if (!inbox.files.length && !draft.text) draft.dest = '';
      app.waitForSelection(res.hash);
      if (location.hash === route) location.hash = '#/dashboard';
    } catch (e) {
      error = (submitted ? submitted.name + ' · ' : '') + (e as Error).message;
      if (!sheet?.isConnected) app.toast('error', error);
    } finally {
      busy = false;
      inbox.submitting = false;
    }
  }

  async function start() {
    const selection = detail;
    if (!selection || busy) return;
    // Confirmation can clear the reactive selection before the response arrives.
    const torrentId = selection.hash;
    error = '';
    busy = true;
    try {
      const expected = baseline ?? encodeSelection(selection.files);
      const priorities = encodeSelection(selection.files, (_, row) => on[row] ? prio[row] : 'SKIP');
      try {
        await app.client.post(`/api/torrents/${torrentId}/files/confirm`, { expected, priorities });
      } catch (failure) {
        if ((failure as { status?: number }).status === 409) {
          const latest = await app.detail(torrentId);
          baseline = encodeSelection(latest.files);
        }
        throw failure;
      }
      app.toast('info', `Downloading ${selection.name}`);
      app.selectionDone(torrentId);
      void app.refresh();
      location.hash = inbox.advance(torrentId) ? '#/add' : `#/torrent/${torrentId}/overview`;
    } catch (e) { error = (e as Error).message; busy = false; }
  }

  async function cancel() {
    if (busy) return;
    const cancelled = hash;
    if (cancelled) {
      busy = true;
      try {
        await app.client.del(`/api/torrents/${cancelled}`);
        app.selectionDone(cancelled);
      } catch (e) { error = (e as Error).message; busy = false; return; }
    }
    void app.refresh();
    if (cancelled) {
      if (inbox.advance(cancelled)) location.hash = '#/add';
      return;
    }
    if (source === 'Torrent file' && file) {
      remove(file);
      if (inbox.files.length) return;
    } else if (source === 'Magnet or link') draft.text = '';
    if (!inbox.files.length && !draft.text) draft.dest = '';
    location.hash = '#/dashboard';
  }
</script>

<svelte:window onpaste={paste} />
<div class="scrim">
  <div bind:this={sheet} use:modal={close} class="sheet add-sheet" role="dialog" aria-modal="true" aria-label={ready ? 'Choose files' : 'Add torrent'}>
    <div class="sheet-head"><h2>{step === 'source' ? 'Add torrent' : 'Choose files'}</h2><button class="btn small ghost" aria-label="Close" disabled={busy} onclick={close}><Icon name="x" size={14} /></button></div>

    {#if step === 'source'}
      <div class="tabs" role="tablist">{#each sources as s}<button role="tab" disabled={busy} aria-selected={source === s} onclick={() => { source = s; error = ''; }}>{s}</button>{/each}</div>
      {#if inbox.issues.length}
        <div class="intake-issues" role="status">
          {#each inbox.issues as issue}<div>{issue}</div>{/each}
          <button class="btn small" onclick={() => inbox.issues = []}>Dismiss</button>
        </div>
      {/if}
      {#if inbox.checking}<span role="status">Checking {inbox.checking}…</span>{/if}
      {#if inbox.files.length}
        <div class="row wrap">
          <b role="status">{inbox.files.length} queued</b>
          {#if source !== 'Torrent file'}<button class="btn small" disabled={busy} onclick={() => { source = 'Torrent file'; error = ''; }}>Review files</button>{/if}
        </div>
        <ol class="intake-list" aria-label="Queued torrents">
          {#each inbox.files as item, i (item)}
            <li>
              <span>{i + 1}.</span>
              <div class="grow"><b>{item.name}</b> <small>{bytes(item.size)}</small></div>
              <button class="btn small" disabled={busy || inbox.submitting} aria-label={`Remove ${item.name} from queue`} onclick={() => remove(item)}>Remove</button>
            </li>
          {/each}
        </ol>
      {/if}
      {#if source === 'Magnet or link'}
        <div class="field-row"><label for="lnk">Link</label>
          <textarea bind:this={linkField} id="lnk" class="input" rows="3" placeholder="magnet:?xt=urn:btih:…  or  peernexus://s/…  or  https://…/file.torrent" bind:value={draft.text} disabled={busy}></textarea></div>
        {#if parsed}
          <div class="row wrap"><Chip tone="info">{parsed.kind === 'magnet' ? 'Magnet link' : parsed.kind === 'peernexus' ? 'PeerNexus share' : '.torrent address'}</Chip>
            {#if parsed.kind === 'magnet'}<span class="tname" title={parsed.name ?? ''}>{parsed.name ?? shortHash(parsed.hash)}</span>{/if}</div>
        {/if}
      {:else if source === 'Create torrent'}
        <div class="field-row"><label for="mk-src">File or folder</label><input id="mk-src" class="input" bind:value={draft.makeSource} placeholder="D:\Videos\Holiday" /></div>
        <div class="field-row"><label for="mk-out">Save the .torrent as</label><input id="mk-out" class="input" bind:value={draft.makeOutput} placeholder="D:\Videos\Holiday.torrent" /></div>
        <div class="field-row"><label for="mk-tr">Trackers (one per line)</label><textarea id="mk-tr" class="input" rows="3" bind:value={draft.makeTrackers}></textarea></div>
        <div class="field-row"><label for="mk-cm">Comment</label><input id="mk-cm" class="input" bind:value={draft.makeComment} /></div>
        <div class="row"><button class="switch" class:on={draft.makePrivate} role="switch" aria-checked={draft.makePrivate} aria-label="Private torrent" onclick={() => (draft.makePrivate = !draft.makePrivate)}></button><div><b>Private</b> <span class="muted">no DHT, no peer exchange</span></div></div>
        {#if made}<p class="muted" role="status">Saved to <span class="mono">{made}</span></p>{/if}
      {:else}
        <label class="drop" tabindex="-1"><Icon name="down" size={26} />
          <div><b>{file ? 'Add more .torrent files' : 'Choose a .torrent file'}</b><div class="muted">or drop files here or paste with Ctrl+V</div></div>
          <input type="file" multiple accept=".torrent,application/x-bittorrent" class="visually-hidden" onchange={(e) => {
            app.receiveFiles([...(e.currentTarget.files ?? [])]);
            e.currentTarget.value = '';
          }} /></label>
        {#if file}<div class="reviewing">Reviewing <strong>{file.name}</strong></div>{/if}
      {/if}
      {#if source !== 'Create torrent'}<div class="field-row"><label for="dest">Save to</label><input id="dest" class="input" bind:value={draft.dest} disabled={busy} placeholder="The default download folder" /></div>{/if}
      {#if error}<p class="err" role="alert">{error}</p>{/if}
      <footer class="sheet-foot"><button class="btn" disabled={busy} onclick={cancel}>Cancel</button>
        {#if source === 'Create torrent'}<button class="btn primary" disabled={busy} onclick={create}><Icon name="files" size={16} /> {busy ? 'Hashing…' : 'Create the .torrent'}</button>
        {:else}<button class="btn primary" disabled={busy || inbox.submitting || (source === 'Torrent file' ? !file || !!inbox.checking : !parsed)} onclick={next}><Icon name="files" size={16} /> {busy ? 'Reading…' : 'Choose files'}</button>{/if}</footer>
    {:else if detail}
      <div class="muted"><b class="tname" title={detail.name}>{detail.name}</b> · {listed} file{listed === 1 ? '' : 's'} · <span class="mono">{shortHash(hash)}</span></div>
      <h3>Choose files <span class="muted">· {chosen} of {listed} selected · {bytes(picked)}</span></h3>
      <table class="fixed files-pick">
        <colgroup><col style="width:36px" /><col /><col style="width:92px" /><col style="width:130px" /></colgroup>
        <thead><tr><th><span class="visually-hidden">Include</span></th><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
        <tbody>
          {#each detail.files as f, i}{#if !f.padding}
            <tr><td><input type="checkbox" disabled={busy} bind:checked={on[i]} aria-label={`Download ${f.path}`} /></td>
              <td><span class="file-path" title={f.path}>{f.path}</span></td><td class="num">{bytes(f.size)}</td>
              <td><select class="input compact" aria-label={`Priority of ${f.path}`} bind:value={prio[i]} disabled={busy || !on[i]}><option value="NORMAL">Medium</option><option value="HIGH">High</option><option value="LOW">Low</option></select></td></tr>
          {/if}{/each}
        </tbody>
      </table>
      <p class="destination"><span class="muted">Save to</span> <bdi>{detail.contentDirectory || 'Location unavailable'}</bdi></p>
      {#if detail.usableBytes != null}
        <div class="row wrap">
          <Chip tone={picked > detail.usableBytes ? 'bad' : 'info'}>{bytes(detail.usableBytes)} available at this location</Chip>
          {#if picked > detail.usableBytes}
            <span role="status">The selection exceeds free space. Existing files will be checked for reusable pieces.</span>
          {/if}
        </div>
      {:else}
        <p role="status">{detail.spaceError || 'Available space unknown. The engine will check before starting.'}</p>
      {/if}
      {#if error}<p class="err" role="alert">{error}</p>{/if}
      <footer class="sheet-foot"><button class="btn" disabled={busy} onclick={cancel}>Cancel</button>
        <button class="btn primary" disabled={busy || !on.some(Boolean)} aria-busy={busy} onclick={start}><Icon name="down" size={16} /> {busy ? 'Saving choices...' : 'Start download'}</button></footer>
    {/if}
  </div>
</div>

<style>
  .intake-issues, .intake-list { margin: 0; padding: 0; max-height: 9rem; overflow: auto; overflow-wrap: anywhere; flex: none; }
  .intake-list li { display: flex; align-items: center; gap: 10px; padding: 5px 0; }
  .intake-list li:first-child { color: var(--accent); }
  .reviewing { overflow-wrap: anywhere; }
  .file-path { display: block; overflow-wrap: anywhere; user-select: text; font-weight: 600; }
  .files-pick td:first-child { padding-inline: 4px; }
  @media (max-width: 600px) {
    .files-pick, .files-pick tbody { display: block; }
    .files-pick colgroup { display: none; }
    .files-pick thead { position: absolute; clip-path: inset(50%); width: 1px; overflow: hidden; }
    .files-pick tr { display: grid; grid-template-columns: 30px minmax(0, 1fr) auto; border-top: 1px solid var(--line); }
    .files-pick td { padding: 6px 2px; border: none; }
    .files-pick td:nth-child(2) { grid-column: 2 / -1; }
    .files-pick td.num { grid-column: 2; text-align: left; }
    .sheet-foot { flex-wrap: wrap; }
  }
  .destination { overflow-wrap: anywhere; user-select: text; }
</style>

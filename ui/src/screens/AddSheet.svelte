<script lang="ts">
  import Chip from '../lib/components/Chip.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { app } from '../lib/store.svelte';
  import { bytes, shortHash } from '../lib/fmt';
  import { parseLink } from '../lib/link';
  import type { Detail, Priority } from '../lib/engine/types';

  let { link = '' }: { link?: string } = $props();
  const sources = ['Magnet or link', 'Torrent file', 'Create torrent'] as const;
  let source = $state<(typeof sources)[number]>(app.pendingFile ? 'Torrent file' : 'Magnet or link');
  let text = $state('');
  let file = $state<File | null>(app.pendingFile);
  let dest = $state(String(app.settings?.downloadDirectory ?? ''));
  let step = $state<'source' | 'files'>('source');
  let hash = $state('');
  let detail = $state<Detail | null>(null);
  let on = $state<boolean[]>([]);
  let prio = $state<Priority[]>([]);
  let busy = $state(false);
  let makeSource = $state('');
  let makeOutput = $state('');
  let makeTrackers = $state('');
  let makeComment = $state('');
  let makePrivate = $state(false);
  let made = $state('');
  let error = $state('');
  const parsed = $derived(text.trim() ? parseLink(text) : null);
  const picked = $derived(detail ? detail.files.filter((_, i) => on[i]).reduce((s, f) => s + f.size, 0) : 0);

  $effect(() => { if (!app.settings) void app.client.get<Record<string, string>>('/api/settings').then((s) => { app.settings = s; if (!dest) dest = String(s.downloadDirectory ?? ''); }).catch(() => {}); });
  // A link that came with the route starts straight at the file list
  $effect(() => { if (link) text = link; });
  $effect(() => { if (link && text === link && step === 'source' && !busy && !error) void next(); });
  $effect(() => () => { app.pendingFile = null; });

  async function toBase64(f: File): Promise<string> {
    const buf = new Uint8Array(await f.arrayBuffer());
    let bin = '';
    for (let i = 0; i < buf.length; i += 0x8000) bin += String.fromCharCode(...buf.subarray(i, i + 0x8000));
    return btoa(bin);
  }

  async function create() {
    error = ''; made = '';
    if (!makeSource.trim() || !makeOutput.trim()) { error = 'Give the file or folder to wrap and where to save the .torrent'; return; }
    busy = true;
    try {
      const res = await app.client.post<{ infoHash: string; path: string }>('/api/torrents/create', {
        source: makeSource.trim(), output: makeOutput.trim(), trackers: makeTrackers.split('\n').map((t) => t.trim()).filter(Boolean),
        comment: makeComment, private: makePrivate });
      made = res.path;
      app.toast('done', `Torrent created: ${shortHash(res.infoHash)}`);
    } catch (e) { error = (e as Error).message; } finally { busy = false; }
  }

  async function next() {
    error = '';
    busy = true;
    try {
      const body: Record<string, unknown> = { outputDir: dest || undefined, chooseFiles: true };
      if (source === 'Torrent file' && file) body.torrentBase64 = await toBase64(file);
      else if (parsed?.kind === 'magnet' || parsed?.kind === 'torrent-url') body.input = parsed.raw;
      else if (parsed?.kind === 'peernexus') body.link = parsed.raw;
      else { error = 'Paste a magnet link, a PeerNexus share link or the address of a .torrent file'; return; }
      const res = await app.client.post<{ hash: string }>('/api/torrents', body);
      hash = res.hash;
      step = 'files';
      await waitForFiles();
    } catch (e) { error = (e as Error).message; } finally { busy = false; }
  }

  // The file list of a magnet link arrives after the engine has fetched the metadata; ask until it is there
  async function waitForFiles() {
    for (let i = 0; i < 120 && step === 'files' && !detail; i++) {
      try {
        const d = await app.detail(hash);
        if (d.files.length) { detail = d; on = d.files.map(() => true); prio = d.files.map(() => 'NORMAL' as Priority); return; }
      } catch { /* not there yet */ }
      await new Promise((r) => setTimeout(r, 1000));
    }
  }

  async function start() {
    if (!detail) return;
    busy = true;
    try {
      for (let i = 0; i < detail.files.length; i++) {
        const want: Priority = on[i] ? prio[i] : 'SKIP';
        if (want !== 'NORMAL') await app.client.put(`/api/torrents/${hash}/files/${i}`, { priority: want });
      }
      await app.client.post(`/api/torrents/${hash}/files/confirm`);
      app.toast('info', `Downloading ${detail.name}`);
      void app.refresh();
      location.hash = `#/torrent/${hash}/overview`;
    } catch (e) { error = (e as Error).message; busy = false; }
  }

  async function cancel() {
    if (hash && step === 'files') await app.client.del(`/api/torrents/${hash}`).catch(() => {});
    void app.refresh();
    location.hash = '#/dashboard';
  }
</script>

<div class="scrim">
  <div class="sheet" role="dialog" aria-modal="true" aria-label="Add torrent">
    <div class="sheet-head"><h2>{step === 'source' ? 'Add torrent' : 'Choose files'}</h2><button class="btn small ghost" aria-label="Close" onclick={cancel}><Icon name="x" size={14} /></button></div>

    {#if step === 'source'}
      <div class="tabs" role="tablist">{#each sources as s}<button role="tab" aria-selected={source === s} onclick={() => (source = s)}>{s}</button>{/each}</div>
      {#if source === 'Magnet or link'}
        <div class="field-row"><label for="lnk">Link</label>
          <textarea id="lnk" class="input" rows="3" placeholder="magnet:?xt=urn:btih:…  or  peernexus://s/…  or  https://…/file.torrent" bind:value={text}></textarea></div>
        {#if parsed}
          <div class="row wrap"><Chip tone="info">{parsed.kind === 'magnet' ? 'Magnet link' : parsed.kind === 'peernexus' ? 'PeerNexus share' : '.torrent address'}</Chip>
            {#if parsed.kind === 'magnet'}<span class="tname" title={parsed.name ?? ''}>{parsed.name ?? shortHash(parsed.hash)}</span>{/if}</div>
        {/if}
      {:else if source === 'Create torrent'}
        <div class="field-row"><label for="mk-src">File or folder</label><input id="mk-src" class="input" bind:value={makeSource} placeholder="D:\Videos\Holiday" /></div>
        <div class="field-row"><label for="mk-out">Save the .torrent as</label><input id="mk-out" class="input" bind:value={makeOutput} placeholder="D:\Videos\Holiday.torrent" /></div>
        <div class="field-row"><label for="mk-tr">Trackers (one per line)</label><textarea id="mk-tr" class="input" rows="3" bind:value={makeTrackers}></textarea></div>
        <div class="field-row"><label for="mk-cm">Comment</label><input id="mk-cm" class="input" bind:value={makeComment} /></div>
        <div class="row"><button class="switch" class:on={makePrivate} role="switch" aria-checked={makePrivate} aria-label="Private torrent" onclick={() => (makePrivate = !makePrivate)}></button><div><b>Private</b> <span class="muted">no DHT, no peer exchange</span></div></div>
        {#if made}<p class="muted" role="status">Saved to <span class="mono">{made}</span></p>{/if}
      {:else}
        <label class="drop"><Icon name="down" size={26} />
          <div>{#if file}<b>{file.name}</b><div class="muted">{bytes(file.size)}</div>{:else}<b>Choose a .torrent file</b><div class="muted">or drop one anywhere in this window</div>{/if}</div>
          <input type="file" accept=".torrent,application/x-bittorrent" class="visually-hidden" onchange={(e) => (file = e.currentTarget.files?.[0] ?? null)} /></label>
      {/if}
      {#if source !== 'Create torrent'}<div class="field-row"><label for="dest">Save to</label><input id="dest" class="input" bind:value={dest} placeholder="The default download folder" /></div>{/if}
      {#if error}<p class="err" role="alert">{error}</p>{/if}
      <footer class="sheet-foot"><button class="btn" onclick={cancel}>Cancel</button>
        {#if source === 'Create torrent'}<button class="btn primary" disabled={busy} onclick={create}><Icon name="files" size={16} /> {busy ? 'Hashing…' : 'Create the .torrent'}</button>
        {:else}<button class="btn primary" disabled={busy || (source === 'Torrent file' ? !file : !parsed)} onclick={next}><Icon name="files" size={16} /> {busy ? 'Reading…' : 'Choose files'}</button>{/if}</footer>
    {:else if !detail}
      <div class="waiting" role="status"><Icon name="refresh" size={22} /> Asking peers for the file list… <span class="muted">{shortHash(hash)}</span></div>
      {#if error}<p class="err" role="alert">{error}</p>{/if}
      <footer class="sheet-foot"><button class="btn" onclick={cancel}>Cancel</button></footer>
    {:else}
      <div class="muted"><b class="tname" title={detail.name}>{detail.name}</b> · {detail.files.length} file{detail.files.length === 1 ? '' : 's'} · <span class="mono">{shortHash(hash)}</span></div>
      <h3>Choose files <span class="muted">· {on.filter(Boolean).length} of {detail.files.length} selected · {bytes(picked)}</span></h3>
      <table class="fixed files-pick">
        <colgroup><col style="width:36px" /><col /><col style="width:92px" /><col style="width:130px" /></colgroup>
        <thead><tr><th><span class="visually-hidden">Include</span></th><th>File</th><th class="num">Size</th><th>Priority</th></tr></thead>
        <tbody>
          {#each detail.files as f, i}
            <tr><td><input type="checkbox" bind:checked={on[i]} aria-label={`Download ${f.path}`} /></td>
              <td><span class="tname" title={f.path}>{f.path}</span></td><td class="num">{bytes(f.size)}</td>
              <td><select class="input compact" aria-label={`Priority of ${f.path}`} bind:value={prio[i]} disabled={!on[i]}><option value="NORMAL">Normal</option><option value="HIGH">High</option><option value="LOW">Low</option></select></td></tr>
          {/each}
        </tbody>
      </table>
      <div class="row wrap"><Chip tone={app.stats && app.stats.freeSpace >= picked ? 'ok' : 'bad'}>{app.stats ? `${bytes(app.stats.freeSpace)} free` : 'free space unknown'}</Chip><Chip>{dest || 'default folder'}</Chip></div>
      {#if error}<p class="err" role="alert">{error}</p>{/if}
      <footer class="sheet-foot"><button class="btn" onclick={cancel}>Cancel</button>
        <button class="btn primary" disabled={busy || !on.some(Boolean)} onclick={start}><Icon name="down" size={16} /> Start download</button></footer>
    {/if}
  </div>
</div>

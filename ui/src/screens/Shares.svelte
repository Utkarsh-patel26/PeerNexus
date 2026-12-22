<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import Qr from '../lib/components/Qr.svelte';
  import Empty from './Empty.svelte';
  import { visiblePoll } from '../lib/visiblePoll';
  import { app } from '../lib/store.svelte';
  import { bytes, recipientProgress, rate } from '../lib/fmt';
  import type { Share } from '../lib/engine/types';

  let path = $state('');
  let priv = $state(true);
  let busy = $state(false);
  let selected = $state<string | null>(null);
  let loaded = $state(false);

  let revision = 0;
  let disposed = false;
  const withLink = $state<Record<string, Pick<Share, 'link' | 'webLink'>>>({});
  async function load() {
    if (disposed) return;
    const request = ++revision;
    try {
      const list = await app.client.get<Share[]>('/api/shares');
      if (request !== revision || !Array.isArray(list)) return;
      const ids = new Set(list.map(s => s.id));
      for (const id of Object.keys(withLink)) {
        if (!ids.has(id)) delete withLink[id];
      }
      if (selected && !ids.has(selected)) selected = null;
      app.shares = list;
      loaded = true;
    } catch { /* banner */ }
  }
  $effect(() => {
    disposed = false;
    const stopPolling = visiblePoll(load, 2000);
    return () => { disposed = true; revision++; stopPolling(); };
  });

  const current = $derived(app.shares.find((s) => s.id === selected) ?? app.shares[0]);
  const webLink = $derived(current?.webLink ?? withLink[current?.id]?.webLink);

  async function create() {
    if (!path.trim()) { app.toast('error', 'Type the path of a file or folder to share'); return; }
    busy = true;
    const made = await app.act('Share', () => app.client.post<Share>('/api/shares', { path: path.trim(), private: priv }));
    busy = false;
    if (made && !disposed) {
      withLink[made.id] = { link: made.link, webLink: made.webLink };
      selected = made.id;
      path = '';
      app.toast('done', `Sharing ${made.name}`);
      await load();
    }
  }
  let copies = $state('');
  const savingTerms = $state<Record<string, boolean>>({});
  let until = $state('');
  // Polls replace the share object even when its saved limits have not changed.
  const shareId = $derived(current?.id);
  const savedCopies = $derived(current?.maxCopies);
  const savedUntil = $derived(current?.expiresAt);
  $effect(() => {
    if (!shareId) return;
    copies = savedCopies ? String(savedCopies) : '';
    until = savedUntil?.slice(0, 16) ?? '';
  });
  async function saveTerms(s: Share) {
    if (savingTerms[s.id]) return;
    const limit = copies.trim();
    if (!/^\d*$/.test(limit) || Number(limit) > 2147483647) {
      app.toast('error', 'Enter a whole number from 0 to 2147483647 or leave Copies blank');
      return;
    }
    const unchanged = until === (s.expiresAt?.slice(0, 16) ?? '');
    const body = { maxCopies: Number(limit), expiresAt: unchanged ? s.expiresAt : until ? `${until}:00Z` : null };
    savingTerms[s.id] = true;
    try {
      if (await app.act('Terms', () => app.client.put(`/api/shares/${s.id}/terms`, body))) {
        app.toast('done', 'Terms saved');
        await load();
      }
    } finally {
      delete savingTerms[s.id];
    }
  }
  let exportTo = $state('');
  $effect(() => { if (shareId) exportTo = ''; });
  async function exportTorrent(s: Share) {
    if (!exportTo.trim()) { app.toast('error', 'Type where to save the .torrent, inside a shared folder'); return; }
    const res = await app.act('Save .torrent', () => app.client.post<{ path: string }>(`/api/shares/${s.id}/export`, { target: exportTo.trim() }));
    if (res) app.toast('done', `Saved ${res.path}`);
  }
  async function copy(text: string) {
    try { await navigator.clipboard.writeText(text); app.toast('done', 'Link copied'); } catch { app.toast('error', 'Copying is blocked here; select the link and copy it by hand'); }
  }
  const link = (s: Share) => s.link ?? withLink[s.id]?.link ?? '';
  function toggle(s: Share) {
    const resume = s.status === 'PAUSED' || s.status === 'EXPIRED';
    if (s.status === 'EXPIRED' && !confirm(`Resume “${s.name}” without limits? To set new limits first, cancel and save terms.`)) return;
    return app.act(resume ? 'Resume' : 'Pause', async () => {
      await app.client.post(`/api/shares/${s.id}/${resume ? 'resume' : 'pause'}`);
      await load();
    });
  }
  const stop = (s: Share) => confirm(`Stop sharing “${s.name}”? The files stay where they are.`) && app.act('Stop sharing', async () => {
    await app.client.del(`/api/shares/${s.id}`);
    delete withLink[s.id];
    await load();
  });
</script>

{#if loaded && app.shares.length === 0}
  <Empty kind="shares">
    {#snippet form()}{@render creator()}{/snippet}
  </Empty>
{:else}
  <Hero title="Shares" kicker={`${app.shares.length} shared · private links, straight from your computer`} sub="They need nothing but this app." sfx="SEND">
    {#snippet actions()}<a class="btn primary" href="#share-new" onclick={(e) => { e.preventDefault(); document.getElementById('share-path')?.focus(); }}>New share</a>{/snippet}
  </Hero>

  <div class="grid cols-2e">
    <Panel title="New share">{@render creator()}</Panel>

    <Panel title="Your link">
      {#if current}
        {#if link(current)}
          <div class="link-box" aria-label="Share link">{link(current)}</div>
          <div class="row start">
            <Qr text={link(current)} label="QR code of the share link" />
            <div class="stack">
              <button class="btn primary" onclick={() => copy(link(current))}>Copy link</button>
              {#if webLink}<button class="btn" onclick={() => copy(webLink ?? '')}>Copy web link</button>{/if}
            </div>
          </div>
        {:else}<p class="muted" style="margin:0">The link is shown when a share is created. You can still change its limits here.</p>{/if}
        <div class="stack">
          <span class="muted">Sharing limits for {current.name}</span>
          <div class="row wrap">
            <label for="terms-copies">Copies</label><input id="terms-copies" class="input" style="width:90px" inputmode="numeric" placeholder="no limit" bind:value={copies} />
            <label for="terms-until">Until (UTC)</label><input id="terms-until" class="input" type="datetime-local" bind:value={until} />
            <button class="btn small" disabled={savingTerms[current.id]} onclick={() => saveTerms(current)}>
              {savingTerms[current.id] ? 'Saving…' : 'Save terms'}
            </button>
          </div>
          {#if !current.private}
            <div class="row wrap">
              <label for="export-to">.torrent for other clients</label><input id="export-to" class="input" placeholder="D:\\shared\\name.torrent" bind:value={exportTo} />
              <button class="btn small" onclick={() => exportTorrent(current)}>Save .torrent</button>
            </div>
          {/if}
        </div>
      {/if}
    </Panel>
  </div>

  <Panel title="What you share">
    <table class="fixed shares">
      <colgroup><col /><col style="width:96px" /><col style="width:110px" /><col style="width:130px" /><col style="width:150px" /></colgroup>
      <thead><tr><th>Name</th><th class="num">Size</th><th class="num">Upload</th><th>State</th><th><span class="visually-hidden">Actions</span></th></tr></thead>
      <tbody>
        {#each app.shares as s (s.id)}
          <tr class:sel={s.id === current?.id} class="link" onclick={() => (selected = s.id)}>
            <td>
              <button class="tname" title={s.path} aria-pressed={s.id === current?.id}
                style="background:none;border:0;padding:0;text-align:left;cursor:pointer">{s.name}</button>
              <div class="muted sub">{s.private ? 'private' : 'public'} · {s.finishedCount} got it · {s.copiesDistributed.toFixed(1)} copies{s.expiresAt ? ' · until ' + s.expiresAt.slice(0, 10) : ''}</div>
            </td>
            <td class="num">{bytes(s.totalBytes)}</td><td class="num">{rate(s.uploadRate)}</td>
            <td><Chip tone={s.status === 'SHARING' ? 'ok' : s.status === 'PAUSED' ? 'mute' : 'warn'}>{s.status.toLowerCase()}</Chip></td>
            <td><span class="row">
              {#if ['SHARING', 'PAUSED', 'EXPIRED'].includes(s.status)}
                <button class="btn small" onclick={(e) => { e.stopPropagation(); void toggle(s); }}>{s.status === 'SHARING' ? 'Pause' : 'Resume'}</button>
              {/if}
              <button class="btn small ghost" aria-label={`Stop sharing ${s.name}`} onclick={(e) => { e.stopPropagation(); void stop(s); }}>Stop</button>
            </span></td>
          </tr>
        {/each}
      </tbody>
    </table>
  </Panel>

  {#if current}
    <Panel title="Who is getting it">
      <table class="fixed">
        <colgroup><col /><col style="width:30%" /><col style="width:130px" /></colgroup>
        <thead><tr><th>Recipient</th><th>Progress</th><th>Via</th></tr></thead>
        <tbody>
          {#each current.peers as r (r.address)}
            {@const progress = recipientProgress(r.percent)}
            <tr><td><div class="tname mono" title={r.address}>{r.address}</div><div class="muted sub">{rate(r.uploadRate)}</div></td>
              <td><Bar value={progress.ratio} active={progress.ratio < 1} tone={progress.ratio >= 1 ? 'done' : ''} /><div class="muted sub">{progress.label}</div></td>
              <td><Chip tone={r.via === 'TCP' ? 'info' : 'warn'}>{r.via}</Chip></td></tr>
          {:else}<tr><td colspan="3" class="muted">Nobody is downloading this right now.</td></tr>{/each}
        </tbody>
      </table>
    </Panel>
  {/if}
{/if}

{#snippet creator()}
  <div class="stack">
    <div class="field-row"><label for="share-path">File or folder</label><input id="share-path" class="input" bind:value={path} placeholder="D:\Pictures\Holiday" /></div>
    <div class="row">
      <button class="switch" class:on={priv} role="switch" aria-checked={priv} aria-label="Private share" onclick={() => (priv = !priv)}></button>
      <div><b>Private</b>: encrypted; only someone holding the whole link can read it. <span class="muted">The key is in the link, never sent to a tracker.</span></div>
    </div>
    <div class="row wrap"><Chip tone={app.network?.outcome === 'DIRECT' ? 'ok' : 'warn'}>{app.network ? app.network.outcomeText : 'Direct connection likely'}</Chip><Chip tone="info">Stops when you press stop</Chip></div>
    <button class="btn primary" onclick={create} disabled={busy}>{busy ? 'Hashing…' : 'Create the link'}</button>
  </div>
{/snippet}

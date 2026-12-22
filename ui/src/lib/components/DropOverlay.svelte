<script lang="ts">
  import { app } from '../store.svelte';
  import Icon from './Icon.svelte';

  // The page lets go of a drag only when it can use what is carried: files, a link or text
  let depth = 0;
  const usable = (e: DragEvent) => !!e.dataTransfer && ['Files', 'text/uri-list', 'text/plain'].some((t) => e.dataTransfer!.types.includes(t));

  $effect(() => {
    const enter = (e: DragEvent) => { if (usable(e)) { depth++; app.dragging = true; e.preventDefault(); } };
    const over = (e: DragEvent) => { if (usable(e)) e.preventDefault(); };
    const leave = () => { depth = Math.max(0, depth - 1); if (depth === 0) app.dragging = false; };
    const drop = (e: DragEvent) => {
      if (!usable(e)) return;
      e.preventDefault();
      depth = 0;
      app.dragging = false;
      const files = [...(e.dataTransfer?.files ?? [])];
      if (files.length) { app.receiveFiles(files); return; }
      const text = e.dataTransfer?.getData('text/uri-list') || e.dataTransfer?.getData('text/plain') || '';
      if (location.hash.startsWith('#/add') && !text.trim().startsWith('peernexus://room/')) {
        window.dispatchEvent(new CustomEvent('torrentpaste', { detail: text }));
        return;
      }
      if (app.openLink(text)) location.hash = '#/incoming';
    };
    const paste = (e: ClipboardEvent) => {
      if (e.defaultPrevented || !e.clipboardData?.files.length) return;
      e.preventDefault();
      app.receiveFiles([...e.clipboardData.files]);
    };
    addEventListener('paste', paste);
    addEventListener('dragenter', enter); addEventListener('dragover', over); addEventListener('dragleave', leave); addEventListener('drop', drop);
    return () => { removeEventListener('paste', paste); removeEventListener('dragenter', enter); removeEventListener('dragover', over); removeEventListener('dragleave', leave); removeEventListener('drop', drop); };
  });
</script>

{#if app.dragging}
  <div class="dropzone" role="presentation" aria-hidden="true">
    <div class="dropbox"><Icon name="down" size={44} /><b>Drop it to add</b><span>a .torrent file, a magnet link or a PeerNexus share link</span></div>
  </div>
{/if}

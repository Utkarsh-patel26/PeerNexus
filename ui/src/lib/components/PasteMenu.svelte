<script lang="ts">
  import { app } from '../store.svelte';

  type Field = HTMLInputElement | HTMLTextAreaElement;
  let menu = $state<{ target: Field | HTMLElement; x: number; y: number } | null>(null);

  function show(e: MouseEvent) {
    menu = null;
    if (!(e.target instanceof HTMLElement)) return;
    const target = e.target.closest<HTMLElement>('[data-paste], .add-sheet textarea, .add-sheet input.input, .add-sheet .drop');
    if (!target || target.matches(':disabled, [readonly]')) return;
    e.preventDefault();
    target.focus({ preventScroll: true });
    menu = { target, x: Math.max(4, Math.min(e.clientX, innerWidth - 150)),
      y: Math.max(4, Math.min(e.clientY, innerHeight - 54)) };
  }

  async function paste() {
    const target = menu?.target;
    menu = null;
    if (!target?.isConnected) return;
    target.focus({ preventScroll: true });
    try {
      if (target.matches('.drop')) {
        const items = await navigator.clipboard.read();
        const files: File[] = [];
        for (const item of items) {
          if (item.types.includes('application/x-bittorrent')) {
            try {
              const blob = await item.getType('application/x-bittorrent');
              files.push(new File([blob], `pasted-${files.length + 1}.torrent`));
            } catch { app.toast('error', 'A clipboard file could not be read. Browse for it instead.'); }
          }
        }
        if (files.length) { app.receiveFiles(files); return; }
        const text = await navigator.clipboard.readText();
        if (text && target.isConnected) {
          target.dispatchEvent(new CustomEvent('torrentpaste', { detail: text, bubbles: true }));
        } else {
          app.toast('info', 'Press Ctrl+V to paste a copied .torrent file or click to browse.');
        }
        return;
      }
      const field = target as Field;
      const start = field.selectionStart ?? field.value.length;
      const end = field.selectionEnd ?? start;
      const original = field.value;
      const value = await navigator.clipboard.readText();
      if (!field.isConnected || field.value !== original) return;
      if (!value) {
        app.toast('info', 'Copy a link or use Ctrl+V for a .torrent file.');
        return;
      }
      field.setRangeText(value, start, end, 'end');
      field.dispatchEvent(new Event('input', { bubbles: true }));
    } catch {
      target.focus();
      app.toast('info', 'Clipboard access was blocked. Press Ctrl+V to paste here.');
    }
  }
</script>

<svelte:window oncontextmenu={show}
  onpointerdown={(e) => { if (!(e.target instanceof Element && e.target.closest('.paste-menu'))) menu = null; }}
  onkeydown={(e) => { if (menu && (e.key === 'Escape' || e.key === 'Tab' || (e.ctrlKey || e.metaKey))) menu = null; }}
  onpaste={() => { menu = null; }} onblur={() => { menu = null; }} onresize={() => { menu = null; }} />
{#if menu}
  <button class="btn paste-menu" style:left={menu.x + 'px'} style:top={menu.y + 'px'}
    onmousedown={(e) => e.preventDefault()} onclick={paste}>Paste <small>Ctrl+V</small></button>
{/if}

<style>
  .paste-menu { position: fixed; z-index: 1000; min-width: 136px; justify-content: space-between;
    color: var(--text); background: var(--surface); box-shadow: 0 4px 14px #0006; }
</style>

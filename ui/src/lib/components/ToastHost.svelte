<script lang="ts">
  import { theme } from '../theme.svelte';
  import { app } from '../store.svelte';
  import Icon from './Icon.svelte';

  const motion = $derived(theme.current.motion);
  // The terminal types its toasts out; the others show them whole
  function typed(node: HTMLElement, text: string) {
    if (motion !== 'typewriter') return;
    let i = 0;
    node.textContent = '';
    const id = setInterval(() => { node.textContent = text.slice(0, ++i); if (i >= text.length) clearInterval(id); }, 24);
    return { destroy: () => clearInterval(id) };
  }
</script>

<div class="toasts" aria-live="polite" role="region" aria-label="Notifications">
  {#each app.toasts as t (t.id)}
    <div class="toast toast-{motion} {t.kind}" role={t.kind === 'error' ? 'alert' : 'status'}>
      {#if motion === 'panel-slide' && t.kind === 'done'}<span class="stamp">DONE!</span>{/if}
      {#if motion === 'ink-wipe' && t.kind === 'done'}<svg class="splash" viewBox="-60 -60 120 120" aria-hidden="true"><path d="M0,-44 L8,-18 L34,-30 L20,-6 L50,0 L20,8 L36,34 L8,18 L0,48 L-10,20 L-34,36 L-20,8 L-50,0 L-20,-8 L-34,-34 L-8,-18Z" fill="var(--accent)" /></svg>{/if}
      <Icon name={t.kind === 'error' ? 'warn' : t.kind === 'info' ? 'bell' : 'check'} size={18} />
      <span class="msg" use:typed={t.text}>{t.text}</span>
      <button class="x" aria-label={`Dismiss: ${t.text}`} onclick={() => app.dismiss(t.id)}><Icon name="x" size={12} /></button>
    </div>
  {/each}
</div>

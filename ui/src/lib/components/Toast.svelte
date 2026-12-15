<script lang="ts">
  import { theme } from '../theme.svelte';
  import { fx } from '../fx.svelte';
  import { onMount } from 'svelte';
  import Icon from './Icon.svelte';

  let shown = $state(false);
  let typed = $state('');
  const message = 'Fedora-Workstation-Live-x86_64-41.iso finished';

  onMount(() => {
    if (!fx.motion) return;
    const timer = setTimeout(() => {
      shown = true;
      fx.emit('complete', { x: window.innerWidth - 220, y: 90 });
      if (theme.current.motion === 'typewriter') {
        let i = 0;
        const type = setInterval(() => { typed = message.slice(0, ++i); if (i >= message.length) clearInterval(type); }, 28);
      }
      setTimeout(() => (shown = false), 4200);
    }, 1400);
    return () => clearTimeout(timer);
  });
</script>

{#if shown}
  <div class="toast toast-{theme.current.motion}" role="status">
    {#if theme.current.motion === 'panel-slide'}<span class="stamp">DONE!</span>{/if}
    {#if theme.current.motion === 'ink-wipe'}<svg class="splash" viewBox="-60 -60 120 120" aria-hidden="true"><path d="M0,-44 L8,-18 L34,-30 L20,-6 L50,0 L20,8 L36,34 L8,18 L0,48 L-10,20 L-34,36 L-20,8 L-50,0 L-20,-8 L-34,-34 L-8,-18Z" fill="var(--accent)" /></svg>{/if}
    {#if theme.current.motion === 'drift'}<span class="ripple" aria-hidden="true"></span>{/if}
    <Icon name="check" size={18} />
    <span>{theme.current.motion === 'typewriter' ? typed : message}</span>
  </div>
{/if}

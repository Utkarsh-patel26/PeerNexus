<script lang="ts">
  import { app } from '../store.svelte';
  import { fx } from '../fx.svelte';
  import Icon from './Icon.svelte';
  let password = $state('');
  let retryIn = $state(0);
  $effect(() => {
    if (app.connection !== 'reconnecting' || fx.hidden) return;
    const update = () => { retryIn = app.client.nextRetryIn; };
    update();
    const timer = setInterval(update, 1000);
    return () => clearInterval(timer);
  });
  function unlock(e: SubmitEvent) {
    e.preventDefault();
    app.client.setPassword(password);
    sessionStorage.setItem('peernexus.pw', password);
    void app.refresh();
  }
</script>

{#if app.connection === 'reconnecting'}
  <div class="banner bad" role="alert">
    <Icon name="offline" size={18} />
    <div class="msg"><b>Engine disconnected.</b> Reconnecting{retryIn > 0 ? ` in ${retryIn} s` : '…'} <span class="muted">The desktop app starts it again by itself, and downloads go on from what was saved. If it stays away, choose Restart engine in the tray menu.</span></div>
    <button class="btn small" onclick={() => app.client.retryNow()}><Icon name="refresh" size={14} /> Try now</button>
  </div>
{:else if app.connection === 'locked'}
  <form class="banner warn" onsubmit={unlock}>
    <Icon name="lock" size={18} />
    <div class="msg"><b>The engine asks for a password.</b> It was printed in the terminal the first time the program started.</div>
    <input class="input" type="password" bind:value={password} aria-label="Engine password" autocomplete="current-password" />
    <button class="btn small primary" type="submit">Unlock</button>
  </form>
{/if}

<script lang="ts">
  import { app } from '../store.svelte';
  import Icon from './Icon.svelte';
  let password = $state('');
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
    <div class="msg"><b>Engine disconnected.</b> Reconnecting{app.retryIn > 0 ? ` in ${app.retryIn} s` : '…'} <span class="muted">Downloads keep running while the engine is up; this window shows them again once it answers.</span></div>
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

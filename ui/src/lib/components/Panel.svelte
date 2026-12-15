<script lang="ts">
  import type { Snippet } from 'svelte';

  let { title, actions, children }: { title?: string; actions?: Snippet; children: Snippet } = $props();
</script>

<section class="panel">
  {#if title}
    <header><h2>{title}</h2>{#if actions}<div class="row">{@render actions()}</div>{/if}</header>
  {/if}
  {@render children()}
</section>

<script lang="ts">
  import type { Snippet } from 'svelte';

  let { title, actions, children, class: cls = '' }: { title?: string; actions?: Snippet; children: Snippet; class?: string } = $props();
</script>

<section class="panel {cls}">
  {#if title}
    <header><h2>{title}</h2>{#if actions}<div class="row">{@render actions()}</div>{/if}</header>
  {/if}
  {@render children()}
</section>

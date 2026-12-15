<script lang="ts">
  import type { Snippet } from 'svelte';

  let { tone = 'mute', children }: { tone?: 'ok' | 'warn' | 'bad' | 'info' | 'mute'; children: Snippet } = $props();
</script>

<span class="chip {tone}">{@render children()}</span>

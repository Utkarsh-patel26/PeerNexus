<script lang="ts">
  let { value, tone = '', active = false }: { value: number; tone?: '' | 'done' | 'paused'; active?: boolean } = $props();
</script>

<div class="bar {tone}" class:active role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow={Math.round(value * 100)}>
  <i style={`width:${Math.round(value * 100)}%`}></i>
</div>

<script lang="ts">
  let { value, tone = '' }: { value: number; tone?: '' | 'done' | 'paused' } = $props();
</script>

<div class="bar {tone}" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow={Math.round(value * 100)}>
  <i style={`width:${Math.round(value * 100)}%`}></i>
</div>

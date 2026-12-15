<script lang="ts">
  let { cells }: { cells: number[] } = $props();
</script>

<div class="pieces" role="img" aria-label="Piece map: most pieces are complete, the rest are on their way">
  {#each cells as c, i}<i class={c === 2 ? 'c' : c === 1 ? 'd' : ''} style={`--k:${(i * 37) % 11}`}></i>{/each}
</div>

<script lang="ts">
  let { down, up }: { down: number[]; up: number[] } = $props();

  const W = 600;
  const H = 110;
  const top = $derived(Math.max(...down, ...up, 1) * 1.15);
  const path = (values: number[]) =>
    values.map((v, i) => `${i ? 'L' : 'M'}${((i / (values.length - 1)) * W).toFixed(1)},${(H - (v / top) * H).toFixed(1)}`).join(' ');
</script>

<svg class="spark" viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" role="img" aria-label="Download and upload speed over the last minute">
  {#each [0.25, 0.5, 0.75] as g}<line class="grid-line" x1="0" x2={W} y1={H * g} y2={H * g} />{/each}
  <path class="area" d={`${path(down)} L${W},${H} L0,${H} Z`} />
  <path class="down" d={path(down)} />
  <path class="up" d={path(up)} />
</svg>

<script lang="ts">
  import { theme } from '../theme.svelte';

  let { down, up }: { down: number[]; up: number[] } = $props();
  const W = 600;
  const pad = (a: number[]) => (a.length >= 2 ? a : [0, ...a, ...(a.length ? [] : [0])]);
  const H = 120;
  const top = $derived(Math.max(...down, ...up, 1) * 1.15);
  const pts = (values: number[]) => pad(values).map((v, i) => [(i / (pad(values).length - 1)) * W, H - (v / top) * H] as const);
  const line = (p: readonly (readonly [number, number])[]) => p.map(([x, y], i) => `${i ? 'L' : 'M'}${x.toFixed(1)},${y.toFixed(1)}`).join(' ');
  const smooth = (p: readonly (readonly [number, number])[]) =>
    p.map(([x, y], i) => {
      if (!i) return `M${x.toFixed(1)},${y.toFixed(1)}`;
      const [px, py] = p[i - 1];
      const cx = (px + x) / 2;
      return `C${cx.toFixed(1)},${py.toFixed(1)} ${cx.toFixed(1)},${y.toFixed(1)} ${x.toFixed(1)},${y.toFixed(1)}`;
    }).join(' ');
  const step = (p: readonly (readonly [number, number])[]) => p.map(([x, y], i) => (i ? `H${x.toFixed(1)}V${y.toFixed(1)}` : `M${x.toFixed(1)},${y.toFixed(1)}`)).join(' ');

  const d = $derived(pts(down));
  const u = $derived(pts(up));
  const kind = $derived(theme.current.chart);
  const path = $derived(kind === 'step' ? step(d) : kind === 'smooth' || kind === 'soft' || kind === 'glow' ? smooth(d) : line(d));
  const upPath = $derived(kind === 'step' ? step(u) : kind === 'smooth' || kind === 'soft' || kind === 'glow' ? smooth(u) : line(u));
  const last = $derived(d[d.length - 1]);
</script>

<svg class="spark {kind}" viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" role="img" aria-label="Download and upload speed over the last minute">
  <defs>
    <linearGradient id="sparkFill" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="var(--accent)" stop-opacity="0.45" /><stop offset="1" stop-color="var(--accent)" stop-opacity="0" /></linearGradient>
    <filter id="sparkGlow" x="-5%" y="-30%" width="110%" height="160%"><feGaussianBlur stdDeviation="3" result="b" /><feMerge><feMergeNode in="b" /><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge></filter>
    <filter id="sparkRough"><feTurbulence type="fractalNoise" baseFrequency="0.09" numOctaves="2" seed="3" /><feDisplacementMap in="SourceGraphic" scale="5" /></filter>
    <pattern id="sparkHatch" width="7" height="7" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><line x1="0" y1="0" x2="0" y2="7" stroke="var(--text)" stroke-width="1.6" /></pattern>
  </defs>
  {#each [0.25, 0.5, 0.75] as g}<line class="grid-line" x1="0" x2={W} y1={H * g} y2={H * g} />{/each}
  {#if kind === 'bars'}
    {#each down as v, i}
      {#each Array.from({ length: Math.round((v / top) * 12) }) as _, k}
        <rect class="seg" x={(i / down.length) * W + 2} y={H - (k + 1) * 9.6} width={W / down.length - 6} height="7" />
      {/each}
      <rect class="upseg" x={(i / down.length) * W + 2} y={H - 3 - (up[i] / top) * H} width={W / down.length - 6} height="3" />
    {/each}
  {:else}
    <path class="area" d={`${path} L${W},${H} L0,${H} Z`} fill={kind === 'step' ? 'url(#sparkHatch)' : 'url(#sparkFill)'} />
    <path class="up" d={upPath} />
    <path class="down" d={path} filter={kind === 'glow' ? 'url(#sparkGlow)' : kind === 'brush' ? 'url(#sparkRough)' : undefined} />
    {#if kind === 'soft' || kind === 'smooth' || kind === 'step' || kind === 'glow'}<circle class="dot" cx={last[0] - 4} cy={last[1]} r="5" />{/if}
  {/if}
</svg>

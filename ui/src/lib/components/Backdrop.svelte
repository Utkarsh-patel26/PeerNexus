<script lang="ts">
  import { theme } from '../theme.svelte';
  import { fx } from '../fx.svelte';
  import { dryBrush, rng, skyline, splatter } from '../art';
  import { Scene, type SceneKind } from '../canvas';

  // Static pictures, generated once from fixed seeds.
  const r = rng(11);
  const splats = [splatter(r, 1500, 120, 62), splatter(r, 90, 880, 54), splatter(r, 1380, 860, 38), splatter(r, 820, 40, 22)];
  const brushes = [dryBrush(r, -40, 760, 760, 70), dryBrush(r, 980, 930, 760, 54), dryBrush(r, 1180, 60, 520, 34), dryBrush(r, -60, 150, 420, 28)];
  const far = skyline(rng(5), 1700, 120, 330, 0.18);
  const near = skyline(rng(9), 1700, 90, 250, 0.32);
  const lit = ['', 'var(--accent)', 'var(--accent2)', '#ffd84a'];

  const kind = $derived<SceneKind | null>(theme.current.art === 'city' ? 'rain' : theme.current.art === 'dusk' ? 'petals' : theme.current.art === 'sky' ? 'clouds' : null);

  let canvas = $state<HTMLCanvasElement>();
  let scene: Scene | undefined;

  function colors() {
    const s = getComputedStyle(document.documentElement);
    return { a: s.getPropertyValue('--accent').trim(), b: s.getPropertyValue('--accent2').trim() };
  }

  $effect(() => {
    const el = canvas;
    const k = kind;
    if (!el || !k) return;
    const s = new Scene(el, k, () => fx.level, colors, () => window.scrollY);
    scene = s;
    const onResize = () => { s.resize(); if (!fx.motion) s.drawStill(); };
    window.addEventListener('resize', onResize);
    const off = fx.on('complete', ({ x, y }) => k === 'petals' && fx.motion && s.burst(x, y));
    return () => { s.stop(); window.removeEventListener('resize', onResize); off(); scene = undefined; };
  });

  // Run only while motion is allowed: a hidden window, a reduced-motion request, or a slider at 0 stops the loop and leaves one still frame.
  $effect(() => {
    const s = scene;
    void kind; void canvas;
    if (!s) return;
    if (fx.motion) s.start();
    else { s.stop(); s.drawStill(); }
  });
</script>

<div class="backdrop" aria-hidden="true">
  {#if theme.current.art === 'ink'}
    <svg class="art ink" viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMid slice">
      <defs>
        <filter id="rough" x="-10%" y="-10%" width="120%" height="120%"><feTurbulence type="fractalNoise" baseFrequency="0.035" numOctaves="3" seed="4" /><feDisplacementMap in="SourceGraphic" scale="9" /></filter>
        <filter id="grain"><feTurbulence type="fractalNoise" baseFrequency="0.85" numOctaves="2" seed="2" /><feColorMatrix values="0 0 0 0 1  0 0 0 0 0.93  0 0 0 0 0.88  0 0 0 0.55 0" /></filter>
        <radialGradient id="bleed" cx="100%" cy="0%" r="70%"><stop offset="0" stop-color="#a8101f" stop-opacity="0.35" /><stop offset="1" stop-color="#a8101f" stop-opacity="0" /></radialGradient>
      </defs>
      <rect width="1600" height="1000" fill="url(#bleed)" />
      <g filter="url(#rough)">
        {#each splats as d, i}<path {d} fill={i % 2 === 0 ? 'var(--accent)' : '#000'} fill-opacity={i % 2 === 0 ? 0.78 : 0.92} />{/each}
      </g>
      <g fill="none" stroke-linecap="round">
        <path d={brushes[0]} stroke="#000" stroke-opacity="0.85" stroke-width="1.6" />
        <path d={brushes[1]} stroke="var(--accent)" stroke-opacity="0.55" stroke-width="1.5" />
        <path d={brushes[2]} stroke="var(--accent)" stroke-opacity="0.5" stroke-width="1.3" />
        <path d={brushes[3]} stroke="#000" stroke-opacity="0.8" stroke-width="1.4" />
      </g>
      <rect width="1600" height="1000" filter="url(#grain)" opacity="0.07" style="mix-blend-mode: overlay" />
    </svg>
  {:else if theme.current.art === 'city'}
    <svg class="art city" viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMax slice">
      <defs>
        <linearGradient id="nightSky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#050615" /><stop offset="0.6" stop-color="#141040" /><stop offset="1" stop-color="#4a1670" /></linearGradient>
        <filter id="glow" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="3.2" result="b" /><feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge></filter>
      </defs>
      <rect width="1600" height="1000" fill="url(#nightSky)" />
      <circle cx="1240" cy="560" r="150" fill="var(--accent2)" opacity="0.12" />
      {#each [{ b: far, y: 1000, c: '#0a0b26', o: 0.9 }, { b: near, y: 1000, c: '#06071a', o: 1 }] as layer}
        {#each layer.b as bld}
          <g transform={`translate(${bld.x} ${layer.y - bld.h})`} opacity={layer.o}>
            <rect width={bld.w} height={bld.h} fill={layer.c} />
            {#each bld.windows as w}{#if w.lit}<rect x={w.x} y={w.y} width="5" height="7" fill={lit[w.lit]} opacity="0.85" />{:else}<rect x={w.x} y={w.y} width="5" height="7" fill="#1b1d52" opacity="0.5" />{/if}{/each}
          </g>
        {/each}
      {/each}
    </svg>
    {#each [0, 1, 2] as kind}
      <svg class="art signs signs-{kind}" viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMax slice">
        <defs><filter id={`glow${kind}`} x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="3.2" result="b" /><feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge></filter></defs>
        {#each [{ b: far, o: 0.9 }, { b: near, o: 1 }] as layer}
          {#each layer.b.filter((x) => x.sign === kind) as bld}
            <g transform={`translate(${bld.x + bld.w / 2} ${1000 - bld.h + 34})`} filter={`url(#glow${kind})`} fill="none" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
              {#if kind === 0}<path d="M0,-22 L19,-11 L19,11 L0,22 L-19,11 L-19,-11Z M-7,6 L0,-9 L7,6 M-4,2 L4,2" stroke="var(--accent)" />
              {:else if kind === 1}<circle r="18" stroke="var(--accent2)" /><path d="M-26,0 H26 M0,-26 V26" stroke="var(--accent)" stroke-width="2" />
              {:else}<path d="M-22,-16 H22 M-22,0 H10 M-22,16 H22 M22,-16 V16" stroke="#ffd84a" />{/if}
            </g>
          {/each}
        {/each}
      </svg>
    {/each}
    <canvas bind:this={canvas} class="layer rain"></canvas>
  {:else if theme.current.art === 'dusk'}
    <svg class="art dusk" viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMid slice">
      <defs>
        <linearGradient id="duskSky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1b1230" /><stop offset="0.45" stop-color="#43224f" /><stop offset="0.78" stop-color="#9a4a6e" /><stop offset="1" stop-color="#e08a7c" /></linearGradient>
        <radialGradient id="sunBloom" cx="50%" cy="50%" r="50%"><stop offset="0" stop-color="#ffe2c0" stop-opacity="0.95" /><stop offset="0.25" stop-color="#ffb4a0" stop-opacity="0.55" /><stop offset="1" stop-color="#ff90b0" stop-opacity="0" /></radialGradient>
        <filter id="paint"><feTurbulence type="fractalNoise" baseFrequency="0.012 0.03" numOctaves="3" seed="8" result="n" /><feDisplacementMap in="SourceGraphic" in2="n" scale="26" /></filter>
        <filter id="soft"><feGaussianBlur stdDeviation="6" /></filter>
      </defs>
      <g filter="url(#paint)"><rect x="-40" y="-40" width="1680" height="1080" fill="url(#duskSky)" /></g>
      <circle cx="1130" cy="720" r="420" fill="url(#sunBloom)" opacity="0.8" />
      <circle cx="1130" cy="720" r="86" fill="#ffe8cf" opacity="0.92" filter="url(#soft)" />
      <g filter="url(#paint)" opacity="0.95">
        <path d="M-40,830 C200,700 380,780 600,720 S980,690 1200,770 S1500,730 1640,760 V1040 H-40Z" fill="#2c1a3a" />
        <path d="M-40,900 C240,820 480,880 760,850 S1240,830 1640,890 V1040 H-40Z" fill="#1a0f27" />
      </g>
      <g stroke="#2b1a35" stroke-width="6" fill="none" stroke-linecap="round" opacity="0.85">
        <path d="M-20,120 C160,90 300,160 470,110 S700,40 840,70" />
        <path d="M200,126 C230,170 260,176 300,170" stroke-width="3" /><path d="M520,96 C540,60 580,52 610,60" stroke-width="3" />
      </g>
      {#each [[210, 126], [305, 168], [470, 110], [545, 70], [612, 60], [690, 62], [770, 56]] as [x, y]}
        <g transform={`translate(${x} ${y})`}>{#each [0, 72, 144, 216, 288] as a}<ellipse cx="0" cy="-8" rx="5.5" ry="9" fill="var(--accent)" opacity="0.9" transform={`rotate(${a})`} />{/each}<circle r="3" fill="var(--accent2)" /></g>
      {/each}
    </svg>
    <canvas bind:this={canvas} class="layer petals"></canvas>
    <div class="bloom"></div>
  {:else if theme.current.art === 'manga'}
    <svg class="art manga" viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMid slice">
      <defs>
        <pattern id="dots" width="9" height="9" patternUnits="userSpaceOnUse" patternTransform="rotate(30)"><circle cx="4.5" cy="4.5" r="1.7" fill="#111" /></pattern>
        <radialGradient id="dotFade" cx="100%" cy="0%" r="80%"><stop offset="0" stop-color="#fff" /><stop offset="1" stop-color="#000" /></radialGradient>
        <mask id="dotMask"><rect width="1600" height="1000" fill="url(#dotFade)" /></mask>
        <radialGradient id="dotFade2" cx="0%" cy="100%" r="60%"><stop offset="0" stop-color="#fff" /><stop offset="1" stop-color="#000" /></radialGradient>
        <mask id="dotMask2"><rect width="1600" height="1000" fill="url(#dotFade2)" /></mask>
      </defs>
      <rect width="1600" height="1000" fill="url(#dots)" mask="url(#dotMask)" opacity="0.5" />
      <rect width="1600" height="1000" fill="url(#dots)" mask="url(#dotMask2)" opacity="0.32" />
      <g stroke="#111" stroke-width="5" fill="none"><path d="M20,20 H1580 V980 H20Z" opacity="0.9" /><path d="M20,20 L120,120 M1580,980 L1480,880" stroke-width="3" /></g>
    </svg>
  {:else if theme.current.art === 'sky'}
    <div class="art sky"><div class="sun"></div></div>
    <canvas bind:this={canvas} class="layer clouds"></canvas>
  {:else}
    <div class="art crt"></div>
  {/if}
  <div class="overlay"></div>
</div>

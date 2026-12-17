<script lang="ts">
  import type { Snippet } from 'svelte';
  import { theme } from '../theme.svelte';
  import { dryBrush, rng, skyline } from '../art';

  let { title, kicker = '', sub = '', sfx = 'GO!', actions }: { title: string; kicker?: string; sub?: string; sfx?: string; actions?: Snippet } = $props();
  const brush = dryBrush(rng(3), 0, 100, 640, 46, 60);
  const strip = skyline(rng(14), 900, 20, 86, 0.4);
  const litColor = ['', 'var(--accent)', 'var(--accent2)', '#ffd84a'];
  const art = $derived(theme.current.art);
</script>

<header class="hero hero-{art}">
  <div class="hero-art" aria-hidden="true">
    {#if art === 'ink'}
      <svg viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <defs><filter id="heroRough"><feTurbulence type="fractalNoise" baseFrequency="0.04" numOctaves="3" seed="6" /><feDisplacementMap in="SourceGraphic" scale="10" /></filter></defs>
        <g filter="url(#heroRough)"><path d="M-20,158 C150,140 300,172 520,150 S800,142 940,158 L940,188 C760,176 560,194 330,184 S60,190 -20,188Z" fill="var(--accent)" opacity="0.92" /></g>
        <path d={brush} transform="translate(210 20)" stroke="#000" stroke-opacity="0.55" stroke-width="1.4" fill="none" />
        <!-- the hanko: a red seal with a hand-cut edge and a brushed capital P, drawn for this app -->
        <g class="seal" transform="translate(690 82) rotate(-5)">
          <g filter="url(#heroRough)"><rect x="-50" y="-50" width="100" height="100" rx="7" fill="var(--accent)" /><rect x="-41" y="-41" width="82" height="82" rx="3" fill="none" stroke="#170f10" stroke-opacity="0.55" stroke-width="2.6" /></g>
          <g filter="url(#heroRough)" fill="none" stroke="#170f10" stroke-linecap="round" stroke-linejoin="round">
            <path d="M-16,30 C-17,10 -15,-10 -14,-30" stroke-width="12" />
            <path d="M-12,-30 C6,-34 26,-28 25,-12 C24,4 8,8 -12,4" stroke-width="10" />
            <path d="M-8,4 L12,34" stroke-width="5" stroke-opacity="0.55" />
          </g>
          <path d="M-36,38 H-8 M20,-38 H36" stroke="#170f10" stroke-opacity="0.35" stroke-width="1.6" stroke-linecap="round" />
        </g>
      </svg>
    {:else if art === 'city'}
      <svg viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <defs><filter id="heroGlow" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="4" result="b" /><feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge></filter></defs>
        {#each strip as b}<g transform={`translate(${b.x} ${200 - b.h})`}><rect width={b.w} height={b.h + 4} fill="#05061a" opacity="0.8" />{#each b.windows as w}{#if w.lit}<rect x={w.x} y={w.y} width="4" height="5" fill={litColor[w.lit]} />{/if}{/each}</g>{/each}
      </svg>
      <svg class="sign-layer a" data-flicker="7" viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <defs><filter id="heroGlow2" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="4" result="b" /><feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge></filter></defs>
        <g filter="url(#heroGlow2)" fill="none" stroke-width="4" stroke-linecap="round" stroke-linejoin="round" transform="translate(770 100) scale(0.8)">
          <path d="M0,-52 L45,-26 L45,26 L0,52 L-45,26 L-45,-26Z" stroke="var(--accent2)" /><path d="M-18,16 L0,-20 L18,16 M-10,6 H10" stroke="var(--accent)" />
        </g>
      </svg>
      <svg class="sign-layer b" data-flicker="8" viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <g filter="url(#heroGlow2)" fill="none" stroke="var(--accent)" stroke-width="3" stroke-linecap="round"><path d="M560,40 H640 M560,60 H620 M560,80 H650" /></g>
      </svg>
    {:else if art === 'dusk'}
      <svg viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <defs><radialGradient id="heroSun"><stop offset="0" stop-color="#ffe2c0" /><stop offset="1" stop-color="#ff90b0" stop-opacity="0" /></radialGradient></defs>
        <circle cx="760" cy="150" r="170" fill="url(#heroSun)" opacity="0.65" />
        <path d="M430,-10 C560,60 640,10 740,70 S860,40 920,70" stroke="#2b1a35" stroke-width="6" fill="none" stroke-linecap="round" />
        {#each [[560, 38], [650, 36], [742, 70], [830, 52]] as [x, y]}<g transform={`translate(${x} ${y})`}>{#each [0, 72, 144, 216, 288] as a}<ellipse cy="-9" rx="6.5" ry="10.5" fill="var(--accent)" transform={`rotate(${a})`} />{/each}<circle r="3.4" fill="var(--accent2)" /></g>{/each}
      </svg>
    {:else if art === 'manga'}
      <svg viewBox="0 0 900 200" preserveAspectRatio="none">
        <g stroke="#111" stroke-linecap="butt" opacity="0.85">
          {#each Array.from({ length: 56 }) as _, i}<line x1="760" y1="100" x2={760 + Math.cos((i / 56) * Math.PI * 2) * 900} y2={100 + Math.sin((i / 56) * Math.PI * 2) * 900} stroke-width={i % 3 === 0 ? 3.4 : 1.2} />{/each}
        </g>
        <circle cx="760" cy="100" r="112" fill="var(--surface)" />
        <polygon class="burst" fill="var(--accent)" stroke="#111" stroke-width="4" points="760,18 786,66 838,50 822,102 876,122 824,148 838,196 786,180 760,226 734,180 682,196 696,148 644,122 698,102 682,50 734,66" transform="translate(0 -22) scale(1 0.94)" />
        <text x="760" y="114" text-anchor="middle" font-family="var(--font-display)" font-size="40" fill="#fff" stroke="#111" stroke-width="1.5" paint-order="stroke" transform="rotate(-8 760 100)">{sfx}</text>
      </svg>
    {:else if art === 'sky'}
      <svg viewBox="0 0 900 200" preserveAspectRatio="xMaxYMid slice">
        <defs><radialGradient id="heroSky" cx="78%" cy="70%" r="70%"><stop offset="0" stop-color="#ffe9cf" /><stop offset="0.5" stop-color="#cfe3f7" /><stop offset="1" stop-color="#9cc0ea" /></radialGradient>
          <filter id="cloudBlur"><feGaussianBlur stdDeviation="9" /></filter></defs>
        <rect width="900" height="200" fill="url(#heroSky)" />
        <g fill="#fff" filter="url(#cloudBlur)" opacity="0.95"><ellipse cx="640" cy="130" rx="130" ry="30" /><ellipse cx="710" cy="106" rx="90" ry="32" /><ellipse cx="800" cy="138" rx="110" ry="26" /><ellipse cx="380" cy="60" rx="100" ry="20" opacity="0.8" /></g>
        <circle cx="820" cy="52" r="26" fill="#fff6e6" opacity="0.9" />
      </svg>
    {:else}
      <pre class="ascii" aria-hidden="true">{`┌─ peernexus ───────────┐
│ ███████░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░ │
└───────────────────────┘`}</pre>
    {/if}
  </div>
  <div class="hero-copy">
    {#if kicker}<div class="kicker">{kicker}</div>{/if}
    <h1 class="hero-title" data-cursor="on"><span>{title}</span></h1>
    {#if sub}<p class="hero-sub">{sub}</p>{/if}
  </div>
  {#if actions}<div class="hero-actions">{@render actions()}</div>{/if}
</header>

<script lang="ts">
  import Panel from '../lib/components/Panel.svelte';
  import Bar from '../lib/components/Bar.svelte';
  import Chip from '../lib/components/Chip.svelte';
  import Hero from '../lib/components/Hero.svelte';
  import { theme } from '../lib/theme.svelte';
  import { themes } from '../lib/themes';
  import { contrast } from '../lib/contrast';

  const t = $derived(theme.current);
  const tokens = $derived([
    ['bg', t.colors.bg, 'page'], ['surface', t.colors.surface, 'panels'], ['surface2', t.colors.surface2, 'hover, selected'],
    ['text', t.colors.text, 'body text'], ['muted', t.colors.textMuted, 'secondary text'],
    ['accent', t.colors.accent, 'primary actions, progress'], ['accent2', t.colors.accent2, 'second series, highlights'],
    ['success', t.colors.success, 'done, connected'], ['warning', t.colors.warning, 'needs a look'], ['danger', t.colors.danger, 'failed, banned'],
    ['line', t.colors.line, 'dividers'], ['line-strong', t.colors.lineStrong, 'inputs, selected']
  ] as const);
  const ratio = (a: string, b: string) => contrast(a, b).toFixed(1);
</script>

<Hero title="Design" kicker="dev-only style guide" sub={`${t.name}: ${t.tagline}`} sfx="STYLE">
  {#snippet actions()}{#each themes as x}<button class="btn small" class:primary={x.id === theme.id} onclick={() => theme.set(x.id)}>{x.name}</button>{/each}{/snippet}
</Hero>

<div class="grid cols-2e">
  <Panel title="Colour">
    <table>
      <thead><tr><th>Token</th><th>Value</th><th>Use</th><th class="num">on bg</th></tr></thead>
      <tbody>
        {#each tokens as [name, value, use]}
          <tr><td><span class="row"><i style={`width:22px;height:22px;background:${value};border:1px solid var(--line-strong);display:inline-block;border-radius:var(--radius)`}></i><code>--{name}</code></span></td>
            <td class="mono">{value}</td><td class="muted">{use}</td><td class="num">{ratio(value, t.colors.bg)}</td></tr>
        {/each}
      </tbody>
    </table>
    <p class="muted" style="margin:0">Every text colour is checked in a test: 4.5:1 or better on every surface; the accent on a button's text too.</p>
  </Panel>

  <Panel title="Type and shape">
    <div class="stack">
      <div><span class="muted">Display · {t.fonts.displayFamily}</span><h1>Share a file in one link</h1></div>
      <div><span class="muted">Heading</span><h2>Who is getting it</h2></div>
      <div><span class="muted">Body · {t.fonts.bodyFamily}</span><div>The file goes straight from your computer to theirs.</div></div>
      <div><span class="muted">Mono · figures, hashes, addresses</span><div class="mono">3a2f9c…b8e1 · 185.125.190.58:51413 · 9.8 MB/s</div></div>
      <div class="row wrap muted"><span>radius {t.radius}</span><span>border {t.border}</span><span>mode {t.mode}</span><span>style {t.style}</span><span>art {t.art}</span><span>chart {t.chart}</span><span>motion {t.motion}</span></div>
    </div>
  </Panel>
</div>

<div class="grid cols-2e">
  <Panel title="Controls">
    <div class="row wrap"><button class="btn primary">Primary</button><button class="btn">Default</button><button class="btn ghost">Ghost</button><button class="btn small">Small</button></div>
    <div class="row wrap"><Chip tone="info">downloading</Chip><Chip tone="ok">seeding</Chip><Chip tone="warn">checking</Chip><Chip tone="bad">banned</Chip><Chip>paused</Chip></div>
    <div class="row"><input class="input" placeholder="Text field" aria-label="Sample field" style="flex:1" /><span class="switch on" role="img" aria-label="on"></span><span class="switch" role="img" aria-label="off"></span></div>
    <Bar value={0.64} /><Bar value={1} tone="done" /><Bar value={0.4} tone="paused" />
  </Panel>
  <Panel title="Rules">
    <ul class="stack" style="margin:0;padding-left:18px">
      <li>One accent colour does the primary job on a screen; the second accent only marks the second series or a highlight.</li>
      <li>State is never colour alone: a chip always carries its word, a bar its percentage.</li>
      <li>Figures use the mono face and are right-aligned, so columns of speeds line up.</li>
      <li>Motion belongs to the theme (ink wipe, glow pulse, petal fade, panel slide, drift, typewriter). The effects slider scales it; 0 or the system's reduced-motion setting turns every animation off and leaves still art.</li>
      <li>Everything works with the keyboard; focus is a 2 px accent outline on every theme.</li>
      <li>Nothing is fetched: fonts are bundled (SIL OFL), art is drawn in SVG, CSS and canvas, so the app is the same offline.</li>
    </ul>
  </Panel>
</div>

<Panel title="The six themes">
  <div class="grid cols-3">
    {#each themes as x}
      <div class="stack" style={`background:${x.colors.surface};color:${x.colors.text};border:${x.border} solid ${x.colors.lineStrong};border-radius:${x.radius};padding:14px;font-family:${x.fonts.body}`}>
        <span class="mono" style={`color:${x.colors.textMuted}`}>{x.motion} · {x.chart} chart · {x.art} art</span>
        <b style={`font-family:${x.fonts.display};font-size:17px`}>{x.name}</b>
        <span style={`color:${x.colors.textMuted}`}>{x.tagline}</span>
        <div class="swatches" aria-hidden="true">{#each Object.values({ a: x.colors.bg, b: x.colors.surface2, c: x.colors.accent, d: x.colors.accent2, e: x.colors.success, f: x.colors.warning, g: x.colors.danger }) as c}<i style={`background:${c}`}></i>{/each}</div>
        <span class="mono" style={`color:${x.colors.textMuted}`}>text {ratio(x.colors.text, x.colors.bg)}:1 · accent {ratio(x.colors.accent, x.colors.bg)}:1</span>
      </div>
    {/each}
  </div>
</Panel>

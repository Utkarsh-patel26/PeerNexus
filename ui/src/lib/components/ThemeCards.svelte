<script lang="ts">
  import { theme } from '../theme.svelte';
  import { themes } from '../themes';
</script>

<div class="grid cols-3 theme-cards">
  {#each themes as t}
    <button class="theme-card" aria-pressed={theme.id === t.id} onclick={() => theme.set(t.id)}
      style={`background:${t.colors.surface};color:${t.colors.text};border-color:${theme.id === t.id ? t.colors.accent : t.colors.line};border-radius:${t.radius};border-width:${t.border};font-family:${t.fonts.body}`}>
      <div class="preview" style={`background:${t.colors.bg};border-radius:calc(${t.radius} / 2);border:1px solid ${t.colors.line}`}>
        <span style={`background:${t.colors.accent};border-radius:${t.radius}`}></span><span style={`background:${t.colors.surface2};border-radius:${t.radius}`}></span><span style={`background:${t.colors.accent2};border-radius:${t.radius}`}></span>
      </div>
      <div class="row spread"><b style={`font-family:${t.fonts.display};font-size:17px`}>{t.name}</b><span style={`color:${t.colors.accent}`} class="mono">{theme.id === t.id ? '● in use' : ''}</span></div>
      <div style={`color:${t.colors.textMuted};font-size:12px`}>{t.tagline}</div>
    </button>
  {/each}
</div>

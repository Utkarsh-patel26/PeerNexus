<script lang="ts">
  import { app } from '../store.svelte';
  import { theme } from '../theme.svelte';
  import { fx } from '../fx.svelte';
  import { themes } from '../themes';
  import { rank, type Command } from '../palette';
  import Icon from './Icon.svelte';

  let query = $state('');
  let active = $state(0);
  let input = $state<HTMLInputElement>();
  let opener: Element | null = null;

  const go = (hash: string) => () => { location.hash = hash; };
  const commands: (Command & { run: () => void })[] = [
    { id: 'go-dashboard', label: 'Go to Dashboard', group: 'Go', keywords: 'torrents downloads home', run: go('#/dashboard') },
    { id: 'go-shares', label: 'Go to Shares', group: 'Go', keywords: 'upload send my shares', run: go('#/shares') },
    { id: 'go-party', label: 'Go to Watch party', group: 'Go', keywords: 'room film movie together chat', run: go('#/party') },
    { id: 'go-network', label: 'Go to Network', group: 'Go', keywords: 'nat port doctor check connection', run: go('#/network') },
    { id: 'go-settings', label: 'Go to Settings', group: 'Go', keywords: 'preferences limits folder', run: go('#/settings') },
    { id: 'go-player', label: 'Go to Player', group: 'Go', keywords: 'video watch', run: go('#/player') },
    { id: 'add', label: 'Add torrent, magnet or link', group: 'Torrents', keywords: 'new download', run: go('#/add') },
    { id: 'pause-all', label: 'Pause all downloads', group: 'Torrents', run: () => void app.change('*', true) },
    { id: 'resume-all', label: 'Resume all downloads', group: 'Torrents', run: () => void app.change('*', false) },
    { id: 'paste', label: 'Open the link on the clipboard', group: 'Torrents', keywords: 'paste magnet', run: async () => { try { const t = await navigator.clipboard.readText(); if (app.openLink(t)) location.hash = '#/incoming'; } catch { app.toast('error', 'The clipboard cannot be read here; paste into Add instead'); } } },
    ...themes.map((t) => ({ id: `theme-${t.id}`, label: t.name, group: 'Theme', keywords: t.tagline, run: () => theme.set(t.id) })),
    { id: 'fx-off', label: 'Effects off', group: 'Appearance', keywords: 'animation motion calm', run: () => fx.set(0) },
    { id: 'fx-full', label: 'Effects at 70', group: 'Appearance', keywords: 'animation motion', run: () => fx.set(70) },
    { id: 'sidebar', label: 'Collapse or expand the sidebar', group: 'Appearance', run: () => document.querySelector<HTMLButtonElement>('.collapse')?.click() }
  ];
  const shown = $derived(rank(commands, query));
  $effect(() => { shown; active = 0; });

  $effect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!app.paletteOpen && document.querySelector('[aria-modal=true]')) return;
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); app.paletteOpen = !app.paletteOpen; }
      else if (e.key === 'Escape' && app.paletteOpen) app.paletteOpen = false;
    };
    addEventListener('keydown', onKey);
    return () => removeEventListener('keydown', onKey);
  });
  $effect(() => {
    if (app.paletteOpen) { opener = document.activeElement; query = ''; queueMicrotask(() => input?.focus()); }
    else if (opener instanceof HTMLElement) { opener.focus(); opener = null; }
  });

  function key(e: KeyboardEvent) {
    if (e.key === 'ArrowDown') { e.preventDefault(); active = Math.min(shown.length - 1, active + 1); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); active = Math.max(0, active - 1); }
    else if (e.key === 'Enter') { e.preventDefault(); choose(shown[active]); }
    else if (e.key === 'Tab') e.preventDefault(); // focus stays in the box while it is open
  }
  function choose(c?: (typeof commands)[number]) { if (!c) return; app.paletteOpen = false; c.run(); }
</script>

{#if app.paletteOpen}
  <div class="scrim palette-scrim" role="presentation" onclick={(e) => { if (e.target === e.currentTarget) app.paletteOpen = false; }}>
    <div class="palette" role="dialog" aria-modal="true" aria-label="Command palette">
      <label class="pal-input"><Icon name="cmd" size={18} />
        <input bind:this={input} bind:value={query} onkeydown={key} placeholder="Type a command or a screen" role="combobox" aria-label="Find a command or screen" aria-expanded="true" aria-controls="pal-list" aria-activedescendant={shown[active] ? `pal-${shown[active].id}` : undefined} autocomplete="off" spellcheck="false" />
        <kbd>Esc</kbd>
      </label>
      <ul id="pal-list" role="listbox" aria-label="Commands">
        {#each shown as c, i (c.id)}
          <!-- the combobox above is the keyboard way in; a click or a tap on an option runs it -->
          <!-- svelte-ignore a11y_click_events_have_key_events -->
          <li id={`pal-${c.id}`} role="option" aria-selected={i === active} class:on={i === active} onclick={() => choose(c)} onmousemove={() => (active = i)}>
            <span class="g">{c.group}</span><span class="l">{c.label}</span>
          </li>
        {:else}
          <li class="none" role="presentation">Nothing matches “{query}”.</li>
        {/each}
      </ul>
      <footer class="pal-foot"><span><kbd>↑</kbd><kbd>↓</kbd> choose</span><span><kbd>Enter</kbd> run</span><span><kbd>Ctrl</kbd>+<kbd>K</kbd> close</span></footer>
    </div>
  </div>
{/if}

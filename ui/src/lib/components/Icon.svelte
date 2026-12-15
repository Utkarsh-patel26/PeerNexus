<script lang="ts">
  let { name, size = 18 }: { name: string; size?: number } = $props();
  const paths: Record<string, string> = {
    dashboard: 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z',
    shares: 'M12 3v12M7 8l5-5 5 5M5 14v5a2 2 0 002 2h10a2 2 0 002-2v-5',
    party: 'M4 5h16v10H4zM9 21h6M12 15v6M10 8.5v3l3-1.5z',
    network: 'M12 4a2 2 0 100 .01M5 19a2 2 0 100 .01M19 19a2 2 0 100 .01M12 6v6M12 12l-6 6M12 12l6 6',
    settings: 'M12 9a3 3 0 100 6 3 3 0 000-6zM19 12l2-1-2-4-2 1a7 7 0 00-2-1l-1-2h-4l-1 2a7 7 0 00-2 1l-2-1-2 4 2 1a7 7 0 000 2l-2 1 2 4 2-1a7 7 0 002 1l1 2h4l1-2a7 7 0 002-1l2 1 2-4-2-1a7 7 0 000-2z',
    collapse: 'M15 5l-7 7 7 7',
    expand: 'M9 5l7 7-7 7',
    plus: 'M12 5v14M5 12h14',
    search: 'M11 4a7 7 0 100 14 7 7 0 000-14zM16 16l5 5',
    play: 'M7 4l13 8-13 8z',
    pause: 'M7 4h4v16H7zM14 4h4v16h-4z',
    check: 'M4 12l5 5 11-12',
    warn: 'M12 3l10 18H2zM12 10v5M12 18v.5',
    x: 'M5 5l14 14M19 5L5 19',
    folder: 'M3 6h6l2 2h10v11H3z',
    link: 'M10 14a4 4 0 005.7 0l3-3a4 4 0 00-5.7-5.7l-1 1M14 10a4 4 0 00-5.7 0l-3 3A4 4 0 0011 18.7l1-1',
    send: 'M3 12l18-8-7 17-3-7z',
    volume: 'M4 9v6h4l5 4V5L8 9zM16 9a4 4 0 010 6',
    full: 'M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5',
    down: 'M12 4v12M6 11l6 6 6-6M5 20h14',
    up: 'M12 20V8M6 13l6-6 6 6M5 4h14'
  };
</script>

<svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d={paths[name] ?? ''} /></svg>

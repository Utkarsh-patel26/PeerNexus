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
    mic: 'M12 3a3 3 0 00-3 3v6a3 3 0 006 0V6a3 3 0 00-3-3zM6 11a6 6 0 0012 0M12 17v4',
    micoff: 'M3 3l18 18M9 6a3 3 0 016 0v5M15 12a3 3 0 01-.5 1.7M6 11a6 6 0 009 5.2M12 17v4',
    cam: 'M3 7h11v10H3zM14 11l7-4v10l-7-4',
    camoff: 'M3 3l18 18M3 7h8M14 9v-2h-1M14 11l7-4v10l-5-2.8M3 17h11v-4',
    phone: 'M5 4h4l2 5-2.5 1.5a11 11 0 005 5L15 13l5 2v4a2 2 0 01-2 2A15 15 0 013 6a2 2 0 012-2z',
    full: 'M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5',
    down: 'M12 4v12M6 11l6 6 6-6M5 20h14',
    up: 'M12 20V8M6 13l6-6 6 6M5 4h14',
    info: 'M12 3a9 9 0 100 18 9 9 0 000-18M12 11v5M12 8v.2',
    clock: 'M12 4a8 8 0 100 16 8 8 0 000-16zM12 8v4l3 2',
    files: 'M6 3h8l4 4v14H6zM14 3v5h5',
    refresh: 'M20 12a8 8 0 11-3-6.2M20 4v5h-5',
    bolt: 'M13 3L5 14h6l-1 7 8-11h-6z',
    offline: 'M3 3l18 18M5 12a10 10 0 015-2.7M9 16a5 5 0 016 0M12 20v.01',
    cmd: 'M9 6a3 3 0 10-3 3h12a3 3 0 10-3-3v12a3 3 0 103-3H6a3 3 0 103 3z',
    trash: 'M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13',
    lock: 'M6 11h12v9H6zM8 11V8a4 4 0 018 0v3',
    bell: 'M6 16V11a6 6 0 0112 0v5l2 2H4zM10 20h4'
  };
</script>

<svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d={paths[name] ?? ''} /></svg>

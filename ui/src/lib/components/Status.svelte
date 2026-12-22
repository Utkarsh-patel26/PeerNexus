<script lang="ts">
  import Icon from './Icon.svelte';
  import type { TorrentState } from '../engine/types';

  /** A torrent's state as a pill. On a phone only the short label shows, and the icon says the rest; the full word is always the accessible name. */
  let { state, metadataStatus }: { state: TorrentState; metadataStatus?: string } = $props();
  const kinds: Record<TorrentState, { long: string; short: string; tone: string; icon: string }> = {
    DOWNLOADING: { long: 'Downloading', short: 'Down', tone: 'info', icon: 'down' },
    COMPLETED: { long: 'Complete', short: 'Done', tone: 'ok', icon: 'check' },
    STOPPED: { long: 'Paused', short: 'Paused', tone: 'mute', icon: 'pause' },
    ERROR: { long: 'Download error', short: 'Error', tone: 'bad', icon: 'pause' },
    QUEUED: { long: 'Queued', short: 'Wait', tone: 'warn', icon: 'clock' },
    AWAITING_FILES: { long: 'Choose files', short: 'Files', tone: 'warn', icon: 'files' }
  };
  const k = $derived(metadataStatus ? { long: metadataStatus.startsWith('Retrying') ? 'Retrying' : 'Getting files', short: 'Files', tone: 'info', icon: 'clock' } : kinds[state]);
</script>

<span class="chip status {k.tone}" role="img" aria-label={k.long} title={k.long}>
  <Icon name={k.icon} size={12} /><span class="long">{k.long}</span><span class="short">{k.short}</span>
</span>

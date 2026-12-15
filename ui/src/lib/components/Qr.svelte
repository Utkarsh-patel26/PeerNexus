<script lang="ts">
  import { qrModules } from '../qr';

  let { text, label }: { text: string; label: string } = $props();
  const quiet = 4;
  const modules = $derived(qrModules(text));
  const n = $derived(modules.length);
  // one path of horizontal runs; the code is always black on white so any camera reads it, whatever the theme
  const d = $derived(
    modules
      .map((row, y) => {
        let out = '';
        for (let x = 0; x < row.length; ) {
          if (!row[x]) { x++; continue; }
          let end = x;
          while (end < row.length && row[end]) end++;
          out += `M${x + quiet},${y + quiet}h${end - x}v1h${-(end - x)}z`;
          x = end;
        }
        return out;
      })
      .join('')
  );
</script>

<svg class="qr" viewBox={`0 0 ${n + quiet * 2} ${n + quiet * 2}`} shape-rendering="crispEdges" role="img" aria-label={label}>
  <rect width={n + quiet * 2} height={n + quiet * 2} fill="#fff" />
  <path {d} fill="#000" />
</svg>

import { svelte } from '@sveltejs/vite-plugin-svelte';
import { defineConfig } from 'vite';

// a relative base so the built files load from a file:// page and from the Tauri shell alike
export default defineConfig({
  base: './',
  plugins: [
    svelte(),
    {
      name: 'fontsource-woff2',
      enforce: 'pre',
      transform(css, id) {
        // Only drop a legacy fallback when the same face already supplies WOFF2.
        if (!id.includes('/@fontsource/') || !id.endsWith('.css')) return;
        return css.replace(/(format\(['"]woff2['"]\)),\s*url\([^)]+\.woff\)\s*format\(['"]woff['"]\)/g, '$1');
      }
    }
  ],
  build: { target: 'es2022', sourcemap: false },
  test: { include: ['tests/**/*.test.ts'] }
});

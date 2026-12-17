import { defineConfig } from 'vite';

// The page a browser opens from a room link, served by the relay at /guest/. Text files only (the relay serves nothing
// else): one script, one style sheet, no fonts or pictures.
export default defineConfig({
  base: '/guest/',
  build: {
    target: 'es2022', sourcemap: false, outDir: 'dist-guest', emptyOutDir: true, assetsInlineLimit: 1 << 30,
    cssCodeSplit: false, modulePreload: false,
    rollupOptions: { input: 'guest.html', output: { entryFileNames: 'guest.js', chunkFileNames: '[name].js', assetFileNames: 'guest[extname]' } }
  }
});

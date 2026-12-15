import { svelte } from '@sveltejs/vite-plugin-svelte';
import { defineConfig } from 'vite';

// a relative base so the built files load from a file:// page and from the Tauri shell alike
export default defineConfig({
  base: './',
  plugins: [svelte()],
  build: { target: 'es2022', sourcemap: false },
  test: { include: ['tests/**/*.test.ts'] }
});

import { defineConfig } from 'vite';
// chrome80 keeps the bundle compatible with older Android System WebViews
export default defineConfig({ base: './', build: { target: ['es2020', 'chrome80'], chunkSizeWarningLimit: 2500, sourcemap: false } });

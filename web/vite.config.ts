import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'

// https://vite.dev/config/
const base = process.env.RR_WEB_BASE ?? '/'
const proxy = {
  [`${base}api/demo`]: {
    target: process.env.DEMO_API_ORIGIN ?? 'http://127.0.0.1:18080',
    rewrite: (path: string) => path.slice(base.length - 1),
  },
}

export default defineConfig({
  base,
  server: { proxy },
  preview: { proxy },
  plugins: [
    vue(),
    vueDevTools(),
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
})

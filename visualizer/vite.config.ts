import path from 'node:path'
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: { alias: { '@': path.resolve(import.meta.dirname, './src') } },
  // the checklist, its types and progress.json live outside this folder
  server: {
    fs: { allow: ['..'] },
    proxy: {
      '/api/v1/reconstructions': {
        target: 'http://127.0.0.1:8090',
        changeOrigin: true,
        timeout: 0,
        proxyTimeout: 0,
      },
    },
  },
})

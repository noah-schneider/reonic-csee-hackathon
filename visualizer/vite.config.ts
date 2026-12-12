import path from 'node:path'
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'
import { viteSingleFile } from 'vite-plugin-singlefile'

export default defineConfig(({ mode }) => {
  const demo = mode === 'demo' || mode === 'scan'
  return {
    plugins: [react(), tailwindcss(), demo && viteSingleFile()],
    build: demo ? { outDir: 'dist-demo', reportCompressedSize: false } : {},
    resolve: { alias: { '@': path.resolve(import.meta.dirname, './src') } },
    // The checklist, its types and progress.json live outside this folder.
    server: {
      fs: { allow: ['..'] },
      proxy: demo ? undefined : {
        '/api/v1/reconstructions': {
          target: 'http://127.0.0.1:8090',
          changeOrigin: true,
          timeout: 0,
          proxyTimeout: 0,
        },
      },
    },
  }
})

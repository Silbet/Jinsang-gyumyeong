import { defineConfig } from 'vite'
import tailwindcss from '@tailwindcss/vite'
import vue from '@vitejs/plugin-vue'

const apiPort = process.env.JINSANG_API_PORT ?? '8080'
if (!/^[1-9]\d{0,4}$/.test(apiPort) || Number(apiPort) > 65535) {
  throw new Error('JINSANG_API_PORT must be a valid local TCP port')
}
const proxy = { '/api': { target: 'http://127.0.0.1:' + apiPort, changeOrigin: false } }

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true, proxy },
})

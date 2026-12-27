import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 默认仅监听回环地址；需要局域网/容器访问时显式设置 VITE_HOST=0.0.0.0。
// Vite 代理目标默认仍是 http://127.0.0.1:8080，可用 VITE_PROXY_TARGET 覆盖（如 8081）。
const host = process.env.VITE_HOST ?? '127.0.0.1'
const port = Number(process.env.VITE_PORT ?? 5173)
const proxyTarget = process.env.VITE_PROXY_TARGET ?? 'http://127.0.0.1:8080'

export default defineConfig({
  plugins: [vue()],
  server: {
    host,
    port,
    strictPort: true,
    proxy: {
      '/api': {
        target: proxyTarget,
        changeOrigin: true
      }
    }
  },
  preview: {
    host,
    port: Number(process.env.VITE_PREVIEW_PORT ?? 4173),
    strictPort: true
  }
})

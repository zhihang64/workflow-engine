import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Vite 配置
// 为什么要 proxy：开发期前端跑在 5173，后端在 9190。虽然后端已配了 CORS，
// 但用代理可以让前端代码里统一写相对路径 /api/**，不必到处拼 baseURL，
// 且 SSE（EventSource）也可通过代理正常工作。生产环境改为同源后这段代理自然失效。
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:9190',
        changeOrigin: true,
        // SSE 需要关闭代理的缓冲 / 保持长连接
        ws: false,
      },
    },
  },
})

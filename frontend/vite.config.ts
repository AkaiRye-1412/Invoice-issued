import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发期：Vite 代理 /api 到本机后端（固定 18730，见 scripts/dev-run）；
// 生产期：页面由 Electron 以 file:// 加载，base 必须是相对路径。
export default defineConfig({
  base: './',
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': { target: 'http://127.0.0.1:18730', changeOrigin: true }
    }
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true
  }
})

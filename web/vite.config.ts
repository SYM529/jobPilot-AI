import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 空骨架：仅注册 Vue 插件与开发服务器端口。
// 代理与 API 前缀在 E.0-C（Nginx / api-convention）落地，此处不写业务配置。
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true
  },
  build: {
    outDir: 'dist',
    sourcemap: false
  }
})

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 空骨架：仅注册 Vue 插件与开发服务器端口。
// 代理与 API 前缀在 E.0-C（Nginx / api-convention）落地，此处不写业务配置。
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true,
    // 本地开发代理：/api 转发到已运行的 Spring Boot（8081），避免 dev server 上没有后端路由。
    // 生产构建不使用此配置，对外仍由 Nginx 统一代理。
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8081',
        changeOrigin: true
      }
    }
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
    // element-plus 全量引入约 989 KB（gzip ~318 KB），作为独立可缓存 vendor chunk。
    // 业务代码分包后最大仅 ~45 KB，警告想提醒的"业务代码失控"已不存在；
    // 提高阈值仅针对这个已知大 vendor，不代表体积优化（真要瘦身需改按需引入）。
    chunkSizeWarningLimit: 1000,
    rollupOptions: {
      output: {
        // 把重量级 UI 库与通用依赖拆成独立 chunk：
        // 主包只留业务代码 → 首屏下载更小、依赖可跨版本缓存；
        // 消除 "chunk > 500kB" 构建警告。不改任何业务代码。
        manualChunks(id) {
          if (!id.includes('node_modules')) {
            return undefined
          }
          if (id.includes('element-plus') || id.includes('@element-plus')) {
            return 'element-plus'
          }
          return 'vendor'
        }
      }
    }
  }
})

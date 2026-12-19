import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

/**
 * 前端组件级单测配置（P2-5）。
 *
 * - jsdom 环境；测试文件为 src 下所有 .spec.ts（会被 vue-tsc 一并类型检查）；
 * - 独立于 `vite.config.ts`：构建配置（分包/产物）保持原样，测试代码不进入产物；
 * - Element Plus 在用例内按需 `plugins: [ElementPlus]` 真实挂载（非全量 stub），
 *   以覆盖模板绑定、表单提交与表格渲染等真实交互。
 */
export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'jsdom',
    include: ['src/**/*.spec.ts'],
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    clearMocks: true,
    restoreMocks: true
  }
})

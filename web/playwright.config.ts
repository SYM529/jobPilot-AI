import { defineConfig } from '@playwright/test'

/**
 * P2-1 前端 E2E 配置（真实后端 + 真实 MySQL，只读用例为主）。
 *
 * <h2>怎么跑</h2>
 * 前置：后端与依赖容器已启动（docker compose up -d，等待 healthy），
 * 并准备 E2E 账号（见 web/.env.e2e.local 或环境变量 E2E_EMAIL / E2E_PASSWORD）。
 *
 *   cd web && npm run test:e2e
 *   E2E_NO_BUILD=1 npm run test:e2e   # 跳过构建，直接复用已有 dist
 *
 * <h2>设计要点</h2>
 * - 浏览器用系统已装 Chrome（channel: 'chrome'），不下载 Playwright 自带浏览器；
 * - webServer 启动 scripts/e2e-server.mjs：同源提供 dist + 反向代理 /api 到后端，
 *   不需要改 vite.config.ts，也不新增依赖；
 * - E2E_EMAIL / E2E_PASSWORD 优先读环境变量，其次读 web/.env.e2e.local（已 gitignore）；
 * - 用例不改业务数据（登录/登出除外），断言真实响应与真实文件下载。
 */
const PORT = Number(process.env.E2E_PORT ?? 15250)
const API_TARGET = process.env.E2E_API_TARGET ?? 'http://127.0.0.1:8081'
const SKIP_BUILD = process.env.E2E_NO_BUILD === '1'

export default defineConfig({
  testDir: './e2e',
  // 串行执行：套件只读、规模小；同时避免多浏览器上下文并发关闭时触发本机清理钩子竞态
  fullyParallel: false,
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  retries: 0,
  timeout: 45_000,
  expect: { timeout: 10_000 },
  reporter: [['list']],
  outputDir: 'test-results',
  globalSetup: './e2e/global-setup.ts',
  use: {
    baseURL: `http://127.0.0.1:${PORT}`,
    channel: 'chrome',
    headless: true,
    actionTimeout: 15_000,
    navigationTimeout: 20_000,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure'
  },
  webServer: {
    command: `${SKIP_BUILD ? '' : 'npm run build && '}node scripts/e2e-server.mjs`,
    url: `http://127.0.0.1:${PORT}/`,
    reuseExistingServer: !process.env.CI,
    timeout: 180_000,
    env: {
      E2E_PORT: String(PORT),
      E2E_API_TARGET: API_TARGET
    }
  }
})

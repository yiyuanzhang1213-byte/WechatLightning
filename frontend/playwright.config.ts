import { defineConfig } from '@playwright/test'

// E2E 默认对已启动的前端联调实例运行（后端 8081 + 前端 5175），可用 E2E_BASE_URL 覆盖。
// 不自动启动服务：需要真实 MySQL、真实后端与 Vite 代理同时就绪，步骤见根目录 README 的“E2E”章节。
const baseURL = process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5175'

export default defineConfig({
  testDir: './e2e',
  outputDir: './test-results',
  timeout: 90_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list'], ['html', { open: 'never', outputFolder: 'playwright-report' }]],
  use: {
    baseURL,
    channel: 'chrome',
    headless: true,
    viewport: { width: 1440, height: 1000 },
    locale: 'zh-CN',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure'
  }
})

import { defineConfig, devices } from '@playwright/test';

// E2E 依赖真实后端与真实账号；未配置时不自动启动服务，由用例自行跳过。
export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 420_000,
  expect: { timeout: 20_000 },
  reporter: [['list']],
  use: {
    baseURL: process.env.E2E_BASE_URL,
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    actionTimeout: 20_000,
    navigationTimeout: 40_000,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    // 使用本机浏览器时仍保留 trace 和截图，视频依赖 Playwright 自带的 FFmpeg。
    video: process.env.E2E_BROWSER_CHANNEL ? 'off' : 'retain-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'], channel: process.env.E2E_BROWSER_CHANNEL },
    },
  ],
});

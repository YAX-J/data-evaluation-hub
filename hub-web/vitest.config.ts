import { defineConfig } from 'vitest/config';

// Vitest 只运行 src 下的单元测试；Playwright 用例在 e2e 目录，需要真实后端。
export default defineConfig({
  test: {
    include: ['src/**/*.test.{ts,tsx}'],
    exclude: ['e2e/**', 'node_modules/**', 'dist/**'],
  },
});

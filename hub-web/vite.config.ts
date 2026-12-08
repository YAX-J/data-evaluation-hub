import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';

/**
 * 将超大依赖拆到独立 vendor chunk：React、路由、Ant Design 组件族、
 * ECharts 渲染器与图表、React Query、Zod 及 React Flow 各自缓存。
 */
function manualChunks(id: string) {
  if (!id.includes('node_modules')) {
    return undefined;
  }
  if (id.includes('/react-dom/') || id.includes('/react/') || id.includes('/scheduler/')) {
    return 'react';
  }
  if (id.includes('/react-router')) {
    return 'router';
  }
  if (id.includes('@xyflow')) {
    return 'flow';
  }
  if (id.includes('lucide-react')) {
    return 'icons';
  }
  if (id.includes('@tanstack')) {
    return 'query';
  }
  if (id.includes('/zod/')) {
    return 'zod';
  }
  if (id.includes('zrender')) {
    return 'charts-zrender';
  }
  if (id.includes('echarts')) {
    return 'charts';
  }
  if (id.includes('@ant-design')) {
    return 'antd-shared';
  }
  if (id.includes('/antd/')) {
    const component = id.match(/node_modules\/antd\/es\/([^/]+)\//);
    return component ? `antd-${component[1]}` : 'antd-core';
  }
  if (id.includes('/rc-')) {
    return 'antd-rc';
  }
  return 'vendor';
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  return {
    plugins: [react()],
    server: {
      port: 5173,
      proxy: {
        '/api': { target: env.HUB_API_PROXY_TARGET || 'http://127.0.0.1:8080', changeOrigin: true },
      },
    },
    build: {
      rollupOptions: {
        output: {
          manualChunks,
        },
      },
    },
  };
});

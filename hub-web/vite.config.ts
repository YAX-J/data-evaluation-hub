import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';

/** 按依赖方向拆分大型库，保留同一库内的互相引用。 */
function manualChunks(id: string) {
  if (!id.includes('/node_modules/')) {
    return undefined;
  }
  if (/\/(?:rc-[^/]+|@rc-component\/[^/]+|@ant-design\/[^/]+)\//.test(id)) {
    return 'antd-dependencies';
  }
  if (id.includes('/antd/es/table/')) {
    return 'antd-table';
  }
  if (id.includes('/antd/')) {
    return 'antd';
  }
  if (id.includes('/echarts/')) {
    return 'charts';
  }
  if (id.includes('/zrender/')) {
    return 'charts-renderer';
  }
  if (id.includes('/zod/')) {
    return 'zod';
  }
  return undefined;
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  return {
    plugins: [
      react(),
      {
        name: 'zod-comment-annotations',
        enforce: 'pre',
        transform(code, id) {
          // Zod 说明文字中带反引号的 PURE 标记会被 Rollup 误判；保留用于优化的实际注解。
          if (/\/node_modules\/zod\/v4\/core\/(?:util|regexes)\.js$/.test(id)) {
            return code.replace(/\x60@__PURE__\x60/g, 'PURE');
          }
        },
      },
    ],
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
          onlyExplicitManualChunks: true,
        },
      },
    },
  };
});

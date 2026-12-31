import { defineConfig } from 'vitest/config';
import { loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'node:path';

// VITE_API_BASE：浏览器使用的接口前缀（默认 ''，即同源 /api）。
// 开发代理目标：KB_BACKEND_URL（默认 http://localhost:8080），让 dev server 能访问 Spring Boot 应用。
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const target = env.KB_BACKEND_URL || 'http://localhost:8080';
  return {
    plugins: [react()],
    resolve: {
      alias: {
        '@': path.resolve(__dirname, 'src'),
      },
    },
    server: {
      port: Number(env.VITE_DEV_PORT || 5173),
      proxy: {
        '/api': {
          target,
          changeOrigin: true,
          // SSE 不能缓冲、不能压缩
          configure: (proxy) => {
            proxy.on('proxyReq', (proxyReq, req) => {
              const auth = req.headers.authorization;
              if (auth) proxyReq.setHeader('Authorization', auth);
              const lastEventId = req.headers['last-event-id'];
              if (lastEventId) proxyReq.setHeader('Last-Event-ID', lastEventId);
            });
          },
        },
        '/actuator': {
          target,
          changeOrigin: true,
        },
      },
    },
    preview: {
      port: Number(env.VITE_PREVIEW_PORT || 4173),
    },
    build: {
      outDir: 'dist',
      sourcemap: false,
      chunkSizeWarningLimit: 900,
      rollupOptions: {
        output: {
          // 只把框架核心单独打包；Ant Design / G6 / 图表等按懒加载路由拆分，
          // 避免首屏下载只有重页面才用到的组件。
          manualChunks(id) {
            if (!id.includes('node_modules')) return undefined;
            if (/node_modules[\\/](react|react-dom|scheduler|react-router|react-router-dom)[\\/]/.test(id)) return 'react';
            if (/node_modules[\\/](@tanstack|zustand)[\\/]/.test(id)) return 'query';
            return undefined;
          },
        },
      },
    },
    test: {
      globals: true,
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      include: ['src/**/*.{test,spec}.{ts,tsx}'],
      css: false,
      testTimeout: 15000,
    },
  };
});

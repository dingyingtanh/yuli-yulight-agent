import react from '@vitejs/plugin-react';
import { defineConfig, loadEnv } from 'vite';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  return {
    plugins: [react()],
    // 提前完成开发依赖预构建，避免首次创建抠图 Worker 时触发 Vite 整页刷新。
    optimizeDeps: { include: ['onnxruntime-web/wasm'] },
    server: {
      proxy: {
        '/api': { target: env.VITE_API_TARGET || 'http://localhost:8080' },
      },
    },
    build: {
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (id.includes('/node_modules/konva/') || id.includes('/node_modules/react-konva/')) return 'canvas';
          },
        },
      },
    },
  };
});

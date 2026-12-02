import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'GEO_API_')
  return {
    plugins: [vue()],
    server: {
      host: '127.0.0.1',
      port: 5173,
      strictPort: true,
      proxy: {
        '/api': env.GEO_API_ORIGIN || `http://127.0.0.1:${env.GEO_API_PORT || '8080'}`,
      },
    },
    build: {
      // UI 组件库与框架单独成块：业务代码改动不必让浏览器重新下载全部依赖
      chunkSizeWarningLimit: 900,
      rollupOptions: {
        output: {
          manualChunks: {
            vue: ['vue', 'vue-router'],
            'element-plus': ['element-plus'],
            icons: ['@element-plus/icons-vue'],
          },
        },
      },
    },
  }
})

import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// https://vitejs.dev/config/
export default defineConfig(({ mode }) => {
  // 后端端口不写死：本机 8080 可能被其他软件占用，用 VITE_PROXY_TARGET 覆盖即可
  const env = loadEnv(mode, process.cwd(), '')
  const proxyTarget = env.VITE_PROXY_TARGET || 'http://127.0.0.1:8080'

  return {
    plugins: [
      vue(),
      // Element Plus 组件与 API 按需自动引入，无需手工 import
      // 图标组件在 main.ts 中由 @element-plus/icons-vue 全局注册
      AutoImport({
        imports: ['vue', 'vue-router', 'pinia'],
        // importStyle: false —— 样式在 main.ts 整包引入，这里再注入一遍只会让 CSS 翻倍
        resolvers: [ElementPlusResolver({ importStyle: false })],
        dts: 'src/types/auto-imports.d.ts'
      }),
      Components({
        resolvers: [ElementPlusResolver({ importStyle: false })],
        dts: 'src/types/components.d.ts'
      })
    ],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url))
      }
    },
    server: {
      host: '127.0.0.1',
      port: 5173,
      /**
       * 端口被占用时**直接报错**，不要自动换端口。
       * 原因：localStorage 按「协议+域名+端口」隔离，一旦换到 5174，
       * 之前注册的演示账号看起来就像"丢了"（其实是另一个 origin 存储）。
       */
      strictPort: true,
      // 启动后自动打开浏览器（IDEA 点击运行即可看到页面）
      open: true,
      watch: {
        // 忽略编辑器原子写入产生的临时目录，避免 watcher 报 EBUSY 导致 dev server 崩溃
        ignored: ['**/.*.tmpdir/**', '**/*.tmp', '**/.git/**']
      },
      // 开发期把 /api 与 /files 代理到后端，避免跨域问题
      proxy: {
        '/api': {
          target: proxyTarget,
          changeOrigin: true
        },
        '/files': {
          target: proxyTarget,
          changeOrigin: true
        }
      }
    },
    /**
     * 生产包本地自检：`npm run build && npm run preview`。
     * 预览服务器默认不带代理，这里补一份——否则验证生产包时所有 /api 都会 404，
     * 只能测出"页面能打开"，测不出真实链路。
     */
    preview: {
      host: '127.0.0.1',
      port: 4173,
      strictPort: true,
      proxy: {
        '/api': { target: proxyTarget, changeOrigin: true },
        '/files': { target: proxyTarget, changeOrigin: true }
      }
    },
    build: {
      outDir: 'dist',
      sourcemap: false,
      chunkSizeWarningLimit: 1500
    }
  }
})

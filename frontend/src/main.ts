import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 样式仍然整包引入：组件与指令按需加载，但样式文件本身不大（gzip 约 40KB），
// 整包引入可以避免"某个组件的样式忘了引"这种只在个别弹窗才暴露的问题。
// 相应地 vite.config.ts 里 resolver 关掉了 importStyle，避免重复注入。
import 'element-plus/dist/index.css'

import App from './App.vue'
import router from './router'
import { installIcons } from './plugins/icons'
import './styles/index.css'
import { purgeLegacyMfaDeviceToken } from '@/utils/mfa-device'

// v5.90 早期的「信任设备」令牌没带账号信息，无法判断归属，启动时直接清掉
purgeLegacyMfaDeviceToken()

const app = createApp(App)

app.use(createPinia())
app.use(router)
// 图标按需注册（见 plugins/icons.ts，新增图标要同步维护）
installIcons(app)

/**
 * 不再 `app.use(ElementPlus)`：
 * 全量注册会把整个 Element Plus 打进主包（此前主 chunk 1.47MB）。
 * 组件与指令改由 unplugin-vue-components 按需引入，
 * 语言包与全局配置在 App.vue 里用 <el-config-provider> 提供。
 */
app.mount('#app')

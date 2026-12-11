import type { App } from 'vue'
import {
  AlarmClock, ArrowRight, Avatar, Bell, Checked, Clock, Close, DataBoard, Document,
  Handbag, Headset, HomeFilled, House, InfoFilled, Key, Location, Lock, Menu, Monitor,
  OfficeBuilding, Phone, Plus, Postcard, Promotion, Search, Setting, Stamp,
  Star, Tickets, User, UserFilled
} from '@element-plus/icons-vue'

/**
 * 按需注册 Element Plus 图标（只注册项目里真正用到的 30 个）。
 *
 * <p>原来是 `import * as ElementPlusIcons from '@element-plus/icons-vue'` 全量注册——
 * 293 个图标全部打进主包，光这一项就占了几百 KB。图标在模板里是按名字用的
 * （`<User />`、菜单配置里的 `icon: 'House'`），不能靠 tree-shaking 自动摇掉，
 * 所以这里显式列出，新增图标时**必须同步加到这里**，否则图标会静默不显示。
 *
 * <p>收集方式：`node scripts/collect-icons.mjs`（扫描模板与 `icon: 'X'` 配置）。
 */
export function installIcons(app: App): void {
  const icons = {
    AlarmClock, ArrowRight, Avatar, Bell, Checked, Clock, Close, DataBoard, Document,
    Handbag, Headset, HomeFilled, House, InfoFilled, Key, Location, Lock, Menu, Monitor,
    OfficeBuilding, Phone, Plus, Postcard, Promotion, Search, Setting, Stamp,
    Star, Tickets, User, UserFilled
  }
  for (const [name, component] of Object.entries(icons)) {
    app.component(name, component)
  }
}

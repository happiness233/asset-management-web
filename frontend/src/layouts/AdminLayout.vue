<script setup lang="ts">
/**
 * 后台布局：左侧菜单 + 顶部栏 + 内容区
 */
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import {
  fetchReviewCounts, fetchAdminNoticeUnread, onMockDataChange,
  hasAdminPermission, fetchApprovalPendingCount, fetchAdminCsUnread, currentDataScopeText,
  getAdminViewMode, setAdminViewMode,
  type AdminPermission, type AdminViewMode
} from '@/api'
import AdminNoticeDrawer from './AdminNoticeDrawer.vue'
import { connectCsSse } from '@/utils/cs-sse'
import { loadAdminFeatures } from '@/utils/features'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/** 「审核中心」角标：待审总数，避免"不点进去不知道有活" */
const reviewBadge = ref(0)
async function refreshReviewBadge() {
  try {
    const c = await fetchReviewCounts()
    reviewBadge.value = c.total
  } catch {
    reviewBadge.value = 0
  }
}
/** 「协同消息」角标：后台管理员之间的待办 / 互发消息，不进用户端系统消息 */
const noticeVisible = ref(false)
const noticeUnread = ref(0)
/** 角标以服务端口径为准：已读按管理员账号隔离，不能用本地缓存推算 */
async function refreshNoticeBadge() {
  try {
    noticeUnread.value = await fetchAdminNoticeUnread()
  } catch {
    noticeUnread.value = 0
  }
}

let stopMock: (() => void) | null = null

onMounted(() => {
  // 后台功能状态：运营管理员没有 FEATURE 权限，走的是「已登录即可读」的窄接口。
  // 页面按钮据此锁住并显示原因（真正的拦截仍在服务端）
  void loadAdminFeatures()
  void refreshReviewBadge()
  void refreshNoticeBadge()
  void refreshApprovalBadge()
  void refreshCsBadge()
  startCsSse()
  stopMock = onMockDataChange(() => {
    void refreshReviewBadge()
    void refreshNoticeBadge()
    void refreshApprovalBadge()
    void refreshCsBadge()
  })
  mobileMq = window.matchMedia('(max-width: 1024px)')
  syncMobile(mobileMq.matches)
  mobileMq.addEventListener('change', onMobileMqChange)
})
onUnmounted(() => {
  stopMock?.()
  detachCsSse?.()
  mobileMq?.removeEventListener('change', onMobileMqChange)
})

/**
 * 移动端侧栏抽屉（≤1024px）。
 *
 * 侧栏固定 210px，在 375~768 的屏上会把内容区压到 290px 以下——
 * 表格会塌成一列。所以窄屏改成覆盖式抽屉，默认收起，汉堡按钮拉出。
 */
const asideOpen = ref(false)
const isMobile = ref(false)
let mobileMq: MediaQueryList | null = null
function syncMobile(matches: boolean) {
  isMobile.value = matches
  if (!matches) asideOpen.value = false
}
function onMobileMqChange(e: MediaQueryListEvent) {
  syncMobile(e.matches)
}

/**
 * 权限快照版本：菜单用的 hasAdminPermission 读的是 sessionStorage 里的登录快照，
 * 不是 Vue 响应式数据。路由守卫每次进后台都会刷新资料，这里用版本号触发菜单重算，
 * 否则「授权已改、侧栏还是旧菜单」要等刷新页面才生效。
 */
const permissionVersion = ref(0)
watch(() => route.fullPath, () => {
  permissionVersion.value += 1
  // 手机端点菜单后抽屉要自己收起，否则跳完页还挡着内容
  asideOpen.value = false
})

// 协同消息抽屉关闭时重算角标：真实模式没有本地 storage 事件可订阅，列表页读完即已读
watch(noticeVisible, (open) => { if (!open) void refreshNoticeBadge() })

type MenuSection = 'BUSINESS' | 'ACCOUNT' | 'SYSTEM'

const menus: {
  name: string
  path: string
  icon: string
  /** 分组：业务办理 / 账号治理 / 系统运维 */
  section: MenuSection
  perm?: AdminPermission
  business?: boolean
  /** 治理模式下也保留（账号治理类），与 business 互斥 */
  governance?: boolean
}[] = [
  { name: '工作台', path: '/admin/dashboard', icon: 'DataBoard', section: 'BUSINESS' },
  { name: '审核中心', path: '/admin/reviews', icon: 'Checked', section: 'BUSINESS', perm: 'REVIEW', business: true },
  { name: '资产与发布', path: '/admin/listings', icon: 'House', section: 'BUSINESS', perm: 'ASSET', business: true },
  { name: '线索管理', path: '/admin/leads', icon: 'Phone', section: 'BUSINESS', perm: 'LEAD', business: true },
  { name: '法拍场次与报名', path: '/admin/auctions', icon: 'AlarmClock', section: 'BUSINESS', perm: 'AUCTION', business: true },
  { name: '客服工作台', path: '/admin/cs', icon: 'Headset', section: 'BUSINESS', perm: 'SERVICE', business: true },
  { name: '用户管理', path: '/admin/users', icon: 'User', section: 'ACCOUNT', perm: 'USER', governance: true },
  { name: '企业管理', path: '/admin/enterprises', icon: 'OfficeBuilding', section: 'ACCOUNT', perm: 'ENTERPRISE', governance: true },
  { name: '管理员', path: '/admin/admins', icon: 'Avatar', section: 'ACCOUNT', perm: 'ADMIN' },
  { name: '敏感操作复核', path: '/admin/approvals', icon: 'Stamp', section: 'ACCOUNT', perm: 'ADMIN' },
  { name: '邀请码管理', path: '/admin/invite-codes', icon: 'Key', section: 'ACCOUNT', perm: 'INVITE' },
  { name: '密码找回', path: '/admin/password-resets', icon: 'Lock', section: 'ACCOUNT', perm: 'USER' },
  { name: '功能开关', path: '/admin/features', icon: 'Setting', section: 'SYSTEM', perm: 'FEATURE' },
  { name: '操作日志', path: '/admin/logs', icon: 'Tickets', section: 'SYSTEM', perm: 'LOG' },
  { name: '区划数据', path: '/admin/regions', icon: 'Location', section: 'SYSTEM', perm: 'ADMIN' }
]

/** 分组标题：不再用图标，避免与子项图标语义冲突 */
const SECTION_TITLES: Record<MenuSection, string> = {
  BUSINESS: '业务办理',
  ACCOUNT: '账号治理',
  SYSTEM: '系统运维'
}
const SECTION_ORDER: MenuSection[] = ['BUSINESS', 'ACCOUNT', 'SYSTEM']

/** 待复核数量（双人复核） */
const approvalBadge = ref(0)
/** 客服工作台角标：待回复的咨询数 */
const csBadge = ref(0)
async function refreshCsBadge() {
  try {
    csBadge.value = await fetchAdminCsUnread()
  } catch {
    csBadge.value = 0
  }
}

let detachCsSse: (() => void) | undefined
function startCsSse() {
  detachCsSse?.()
  detachCsSse = connectCsSse({
    scope: 'admin',
    enabled: () => hasAdminPermission('SERVICE'),
    onEvent: () => void refreshCsBadge()
  })
}

async function refreshApprovalBadge() {
  approvalBadge.value = await fetchApprovalPendingCount()
}

/**
 * 系统管理员视图模式：
 *   · 治理模式（默认）— 只展示系统管理，业务菜单隐藏，避免日常误入业务；
 *   · 管理模式 — 展示并可操作全部功能（接口层同步放行）。
 * 其他管理员没有这个切换，按模块授权展示。
 */
const viewMode = ref<AdminViewMode>(getAdminViewMode())
const isGovernanceMode = computed(() => userStore.isSystemAdmin && viewMode.value === 'GOVERNANCE')

function toggleViewMode() {
  const next: AdminViewMode = viewMode.value === 'GOVERNANCE' ? 'MANAGEMENT' : 'GOVERNANCE'
  viewMode.value = next
  setAdminViewMode(next)
  // SSE 连接建立时携带管理模式头，切换后需要重连才能生效
  startCsSse()
  if (next === 'MANAGEMENT') {
    ElMessage.success('已切换到管理模式：业务功能已开放，操作照常留痕')
    return
  }
  ElMessage.success('已切换到治理模式：只保留账号治理与审计')
  // 切回治理模式时，如果当前停在业务页会被路由守卫弹走，
  // 这里主动回工作台，避免"点了没反应 + 一条警告"的割裂感
  const current = route.path
  const stillVisible = menus.some((m) =>
    (m.governance || m.section !== 'BUSINESS') && current.startsWith(m.path)
  )
  if (!stillVisible && current !== '/admin/dashboard') {
    void router.push('/admin/dashboard')
  }
}

/**
 * 菜单可见性：
 *   · SYSTEM 只看治理与审计（业务模块隐藏）
 *   · ADMIN 按模块权限过滤
 *   · SUPER 全量
 */
const visibleMenus = computed(() => {
  void permissionVersion.value
  return menus.filter((m) => {
    // 治理模式：工作台 + 账号治理 + 系统运维，业务办理整组隐藏
    if (isGovernanceMode.value) {
      return m.path === '/admin/dashboard' || !!m.governance || m.section !== 'BUSINESS'
    }
    if (m.path === '/admin/admins' && !userStore.isSuperAdmin) return false
    if (m.perm && !hasAdminPermission(m.perm)) return false
    return true
  })
})

/** 工作台独立在顶部，其余按三个分组折叠 */
const dashboardMenu = computed(() => visibleMenus.value.find((m) => m.path === '/admin/dashboard'))
const bodyMenus = computed(() => visibleMenus.value.filter((m) => m.path !== '/admin/dashboard'))

const menuSections = computed(() =>
  SECTION_ORDER
    .map((key) => ({
      key,
      title: SECTION_TITLES[key],
      items: bodyMenus.value.filter((m) => m.section === key)
    }))
    .filter((g) => g.items.length > 0)
)

/** 汇总每个分组里的待办数：分组折叠时父级也要能看出"有活" */
function badgeOf(path: string): number {
  if (path === '/admin/reviews') return reviewBadge.value
  if (path === '/admin/approvals') return approvalBadge.value
  if (path === '/admin/cs') return csBadge.value
  return 0
}

function sectionBadge(key: MenuSection): number {
  const group = menuSections.value.find((g) => g.key === key)
  if (!group) return 0
  return group.items.reduce((sum, m) => sum + badgeOf(m.path), 0)
}

/**
 * 菜单搜索：功能一多，靠眼睛在折叠组里找比滚动更累。
 * 输入即平铺匹配项，回车/点击直达，清空恢复分组。
 */
const menuKeyword = ref('')
const searchResults = computed(() => {
  const kw = menuKeyword.value.trim().toLowerCase()
  if (!kw) return []
  return bodyMenus.value.filter(
    (m) => m.name.toLowerCase().includes(kw) || m.path.toLowerCase().includes(kw)
  )
})

function onPickSearch(path: string) {
  menuKeyword.value = ''
  void router.push(path)
}

/**
 * 当前路由所属分组 —— 只展开这一组（手风琴）。
 * 15 个菜单全展开在 768 高的屏上必然要滚；折叠后任何时刻最多 6 个子项。
 */
const currentSection = computed<MenuSection>(() => {
  const hit = bodyMenus.value.find(
    (m) => route.path === m.path || route.path.startsWith(m.path + '/')
  )
  if (hit) return hit.section
  return isGovernanceMode.value ? 'ACCOUNT' : 'BUSINESS'
})

/** 换组或进入搜索时重建菜单，让 default-openeds 生效 */
const menuKey = computed(() => `${currentSection.value}|${menuKeyword.value ? 'search' : 'group'}`)

/** 面包屑：取当前路由标题 */
const currentTitle = computed(() => (route.meta.title as string) || '运营后台')

/**
 * 菜单高亮：详情页（/admin/leads/:id）也要让「线索管理」保持选中，
 * 否则进入详情后侧栏没有任何高亮，运营容易迷路。
 */
const activeMenu = computed(() => {
  const hit = menus.find((m) => route.path === m.path || route.path.startsWith(m.path + '/'))
  return hit ? hit.path : route.path
})

function onLogout() {
  userStore.logout()
  ElMessage.success('已退出登录')
  router.push('/login')
}
</script>

<template>
  <el-container class="admin">
    <div v-if="isMobile && asideOpen" class="aside-mask" @click="asideOpen = false" />
    <el-aside width="210px" class="aside" :class="{ 'is-open': asideOpen }">
      <div class="brand">
        <span class="logo-mark">资</span>
        <span>运营后台</span>
      </div>
      <div class="menu-search">
        <el-input
          v-model="menuKeyword"
          size="small"
          placeholder="搜索功能，如「日志」"
          clearable
        >
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
      </div>

      <el-menu
        :key="menuKey"
        :default-active="activeMenu"
        :default-openeds="menuKeyword ? [] : [currentSection]"
        unique-opened
        router
        class="menu"
      >
        <!-- 工作台不折叠：进后台第一件事就是点它 -->
        <el-menu-item v-if="dashboardMenu" :index="dashboardMenu.path">
          <el-icon><component :is="dashboardMenu.icon" /></el-icon>
          <span>{{ dashboardMenu.name }}</span>
        </el-menu-item>

        <!-- 搜索态：平铺结果，标出所属分组 -->
        <template v-if="menuKeyword">
          <el-menu-item
            v-for="m in searchResults"
            :key="m.path"
            :index="m.path"
            @click="onPickSearch(m.path)"
          >
            <el-icon><component :is="m.icon" /></el-icon>
            <span>{{ m.name }}</span>
            <span class="menu-section-hint">{{ SECTION_TITLES[m.section] }}</span>
          </el-menu-item>
          <div v-if="!searchResults.length" class="menu-empty">没有匹配的功能</div>
        </template>

        <!-- 分组态：一次只展开一组 -->
        <el-sub-menu
          v-for="g in (menuKeyword ? [] : menuSections)"
          :key="g.key"
          :index="g.key"
        >
          <template #title>
            <span class="menu-group-title">{{ g.title }}</span>
            <span v-if="sectionBadge(g.key)" class="menu-count menu-count--group">
              {{ sectionBadge(g.key) > 99 ? '99+' : sectionBadge(g.key) }}
            </span>
          </template>
          <el-menu-item v-for="m in g.items" :key="m.path" :index="m.path">
            <el-icon><component :is="m.icon" /></el-icon>
            <span>{{ m.name }}</span>
            <span
              v-if="badgeOf(m.path)"
              class="menu-count"
              :class="{ 'menu-count--danger': m.path === '/admin/approvals' }"
            >
              {{ badgeOf(m.path) > 99 ? '99+' : badgeOf(m.path) }}
            </span>
          </el-menu-item>
        </el-sub-menu>
      </el-menu>
      <div class="aside-footer">
        <router-link to="/" class="back-portal">← 返回前台</router-link>
      </div>
    </el-aside>

    <el-container>
      <el-header class="header">
        <div class="header-left">
          <!-- 窄屏侧栏是抽屉，给一个明显的入口；桌面端不渲染 -->
          <button
            v-if="isMobile"
            class="hamburger"
            type="button"
            aria-label="打开菜单"
            @click="asideOpen = true"
          >
            <el-icon><Menu /></el-icon>
          </button>
          <div class="crumb">
            <span class="crumb-root">资产处置平台</span>
            <span class="crumb-sep">/</span>
            <span class="crumb-current">{{ currentTitle }}</span>
          </div>
        </div>
        <div class="header-right">
          <!-- 铃铛左边给一行可见文字：只有一个图标时，很多人不知道它是管理员之间互发消息的入口 -->
          <el-tooltip
            content="后台协同消息：管理员之间互发消息与待办；未读消息会显示条数"
            placement="bottom"
          >
            <button class="notice-hint" @click="noticeVisible = true">
              <span class="notice-hint-text">协同消息</span>
              <span v-if="noticeUnread" class="notice-hint-count">
                {{ noticeUnread > 99 ? '99+' : noticeUnread }} 条未读
              </span>
              <span v-else class="notice-hint-count notice-hint-count--idle">暂无未读</span>
            </button>
          </el-tooltip>
          <button class="notice-btn" title="后台协同消息" @click="noticeVisible = true">
            <el-icon><Bell /></el-icon>
            <span v-if="noticeUnread" class="notice-count">
              {{ noticeUnread > 99 ? '99+' : noticeUnread }}
            </span>
          </button>
          <el-tooltip
            v-if="userStore.isSystemAdmin"
            :content="viewMode === 'GOVERNANCE' ? '点击切换到管理模式（展示全部功能）' : '点击切回治理模式（仅系统管理）'"
            placement="bottom"
          >
            <el-tag
              size="small"
              :type="viewMode === 'GOVERNANCE' ? 'danger' : 'success'"
              effect="dark"
              class="mode-tag"
              @click="toggleViewMode"
            >
              {{ viewMode === 'GOVERNANCE' ? '治理模式' : '管理模式' }}
              <span class="mode-tag__hint">
                {{ viewMode === 'GOVERNANCE' ? '· 仅系统管理（点击切换）' : '· 全部功能（点击切回）' }}
              </span>
            </el-tag>
          </el-tooltip>
          <el-tag v-else size="small" type="info" effect="plain">
            数据范围：{{ currentDataScopeText() }}
          </el-tag>
          <el-tooltip
            v-if="userStore.isReadOnly"
            content="只读账号：可浏览各模块，但不能修改数据、不能查看敏感信息"
            placement="bottom"
          >
            <el-tag size="small" type="warning" effect="dark">只读模式</el-tag>
          </el-tooltip>
          <el-dropdown>
            <span class="user">
              <el-icon><UserFilled /></el-icon>
              {{ userStore.displayName }}
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item @click="router.push('/')">返回前台</el-dropdown-item>
                <el-dropdown-item divided @click="onLogout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
    <AdminNoticeDrawer v-model="noticeVisible" />
  </el-container>
</template>

<style scoped>
.admin {
  height: 100%;
}

.mode-tag {
  cursor: pointer;
  user-select: none;
}

.menu-count {
  margin-left: auto;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #f59e0b;
  color: #fff;
  font-size: 11px;
  line-height: 18px;
  text-align: center;
  box-sizing: border-box;
}

.menu-count--danger {
  background: #ef4444;
}

.aside {
  background: #1e293b;
  color: #e2e8f0;
  display: flex;
  flex-direction: column;
}

.brand {
  height: var(--ap-header-height);
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  font-size: 16px;
  font-weight: 600;
  border-bottom: 1px solid #334155;
  flex-shrink: 0;
}

.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--ap-radius);
  background: var(--ap-primary);
  color: #fff;
  font-size: 14px;
}

.menu-search {
  padding: 10px 12px 6px;
  flex-shrink: 0;
}

.menu-search :deep(.el-input__wrapper) {
  background: #0f172a;
  box-shadow: 0 0 0 1px #334155 inset;
  border-radius: 6px;
}

.menu-search :deep(.el-input__inner) {
  color: #e2e8f0;
  font-size: 12px;
}

.menu-search :deep(.el-input__inner::placeholder) {
  color: #64748b;
}

.menu-search :deep(.el-input__prefix) {
  color: #64748b;
}

.menu {
  border-right: none;
  background: transparent;
  flex: 1;
  min-height: 0;
  /* 只滚菜单区：品牌、搜索、底部「返回前台」始终可见 */
  overflow-y: auto;
  overscroll-behavior: contain;
  padding-bottom: 10px;
  --el-menu-text-color: #cbd5e1;
  --el-menu-hover-bg-color: #334155;
  --el-menu-active-color: #fff;
  --el-menu-bg-color: transparent;
  --el-menu-item-height: 38px;
  --el-menu-sub-item-height: 36px;
}

.menu::-webkit-scrollbar {
  width: 6px;
}

.menu::-webkit-scrollbar-thumb {
  background: #334155;
  border-radius: 3px;
}

.menu::-webkit-scrollbar-track {
  background: transparent;
}

.menu :deep(.el-menu-item),
.menu :deep(.el-sub-menu__title) {
  height: 38px;
  line-height: 38px;
  font-size: 13px;
  margin: 1px 8px;
  border-radius: 6px;
}

.menu :deep(.el-menu-item) {
  padding-left: 34px !important;
}

/* 工作台在顶层，不缩进 */
.menu > :deep(.el-menu-item) {
  padding-left: 14px !important;
}

.menu :deep(.el-menu-item.is-active) {
  background: #1d4ed8;
  color: #fff;
  font-weight: 500;
}

.menu :deep(.el-sub-menu.is-active > .el-sub-menu__title) {
  color: #fff;
}

/* 分组标题：小一号、拉开字距，和可点击项区分开 */
.menu :deep(.el-sub-menu__title) {
  padding-left: 14px !important;
  margin-top: 4px;
}

.menu-group-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 1px;
  color: #94a3b8;
}

.menu :deep(.el-sub-menu__icon-arrow) {
  color: #64748b;
  font-size: 12px;
}

.menu-section-hint {
  margin-left: auto;
  font-size: 11px;
  color: #64748b;
}

.menu-empty {
  padding: 14px;
  font-size: 12px;
  color: #64748b;
  text-align: center;
}

.menu-count--group {
  margin-left: 6px;
  background: #475569;
}

.aside-footer {
  padding: 14px 16px;
  border-top: 1px solid #334155;
}

.back-portal {
  font-size: 13px;
  color: #94a3b8;
}

.back-portal:hover {
  color: #fff;
}

.header {
  height: var(--ap-header-height);
  background: #fff;
  border-bottom: 1px solid var(--ap-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.crumb {
  color: var(--ap-text-secondary);
  font-size: 14px;
}

.crumb-root {
  color: #9ca3af;
}

.crumb-sep {
  margin: 0 8px;
  color: #cbd5e1;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 14px;
}

/* 铃铛与未读数同行居中（不用绝对定位角标，避免飘到右下角） */
.notice-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--ap-text-secondary, #64748b);
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.notice-hint:hover {
  background: rgba(148, 163, 184, 0.16);
  color: #fff;
}

.notice-hint-count {
  color: #fca5a5;
}

.notice-hint-count--idle {
  color: #94a3b8;
}

.notice-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 9px;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  background: #fff;
  color: var(--ap-text-secondary);
  font-size: 13px;
  cursor: pointer;
}

.notice-btn:hover {
  color: var(--ap-primary);
  border-color: var(--ap-primary);
}

.notice-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 8px;
  background: #ef4444;
  color: #fff;
  font-size: 10px;
  line-height: 1;
  box-sizing: border-box;
}

.user {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  font-size: 14px;
  color: var(--ap-text);
  outline: none;
}

.main {
  background: var(--ap-bg);
  padding: 20px;
  overflow-y: auto;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.crumb {
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.hamburger {
  display: none;
  width: 34px;
  height: 34px;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--ap-border);
  border-radius: 8px;
  background: #fff;
  color: var(--ap-text);
  cursor: pointer;
  flex-shrink: 0;
}

/* ================= 移动端 / 窄屏 =================
   侧栏 210px + 内容区在 1024px 以下会把表格压塌，所以改成覆盖式抽屉。 */
@media (max-width: 1024px) {
  .aside {
    position: fixed;
    top: 0;
    left: 0;
    bottom: 0;
    z-index: 1101;
    transform: translateX(-100%);
    transition: transform 0.22s ease;
  }

  .aside.is-open {
    transform: translateX(0);
    box-shadow: 8px 0 24px rgba(15, 23, 42, 0.35);
  }

  .aside-mask {
    position: fixed;
    inset: 0;
    background: rgba(15, 23, 42, 0.45);
    z-index: 1100;
  }

  .hamburger {
    display: inline-flex;
  }

  .header {
    padding: 0 12px;
  }

  .main {
    padding: 12px;
  }

  /* 顶栏右侧只留必要信息：消息文字提示、数据范围标签在窄屏太占位 */
  .notice-hint {
    display: none;
  }

  .header-right {
    gap: 8px;
    flex-shrink: 1;
    min-width: 0;
  }

  /* 窄屏只留当前页标题：根节点文案会把面包屑挤成「资产处置平…」 */
  .crumb-root,
  .crumb-sep {
    display: none;
  }

  .header-right :deep(.el-tag) {
    max-width: 34vw;
    flex-shrink: 1;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* 窄屏只留「治理模式 / 管理模式」，括号里的说明交给 tooltip */
  .mode-tag__hint {
    display: none;
  }

  /* 用户名只留头像图标，否则和状态标签一起把顶栏顶爆 */
  .header-right .user {
    max-width: 24px;
    overflow: hidden;
    white-space: nowrap;
  }

  /* 表格给一个最小宽度，让它在卡片里横向滚动，而不是把列挤成一团 */
  .main :deep(.el-table) {
    min-width: 680px;
  }

  .main :deep(.ap-card) {
    overflow-x: auto;
  }
}

@media (max-width: 480px) {
  .header-right :deep(.el-tag) {
    display: none;
  }
}
</style>

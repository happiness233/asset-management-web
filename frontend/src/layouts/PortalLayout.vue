<script setup lang="ts">
/**
 * 前台布局：顶部导航 + 搜索 + 内容区 + 页脚
 */
import { ref, computed, watch, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import {
  fetchMyOverview, fetchMyCsUnread, fetchMyCsTickets, createCsTicket,
  type CsTicketVO, type CsCategory
} from '@/api'
import { connectCsSse } from '@/utils/cs-sse'
import { copyContactEmail } from '@/utils/contact'
import { loadFeatures, isFeatureOff, isFeatureReadonly, featureForRole } from '@/utils/features'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const keyword = ref('')
/** 未读消息数（用于页头铃铛角标） */
const unread = ref(0)
/** 移动端导航抽屉（≤768px 显示汉堡按钮，桌面端完全不用） */
const drawerOpen = ref(false)
watch(() => route.fullPath, () => { drawerOpen.value = false })

/**
 * 复制联系邮箱。
 * 不用 `mailto:` 直跳：没配置邮件客户端的机器会打开一个空白页，体验很差。
 * 复制后用户可自行粘贴到任意邮箱，行为一致、不依赖客户端。
 */
async function copyMail() {
  const ok = await copyContactEmail()
  if (ok) ElMessage.success('邮箱已复制到剪贴板')
  else ElMessage.warning('复制失败，请手动记录页脚邮箱')
}

/* ---------------- 右下角客服图标（v5.80 / v5.83 接入 SSE） ----------------
 * 有回复时服务端 SSE 推一条元数据，前端回 REST 拉未读与最近工单；
 * SSE 不可用时退回 30 秒轮询，不依赖 WebSocket。
 */
const csOpen = ref(false)
const csUnread = ref(0)
const csTickets = ref<CsTicketVO[]>([])
const csLoading = ref(false)
const csSending = ref(false)
const csForm = ref({ subject: '', content: '' })
let csTimer: number | undefined
let detachCsSse: (() => void) | undefined

async function refreshCs() {
  if (!userStore.isLogin || userStore.isAdmin) {
    csUnread.value = 0
    csTickets.value = []
    return
  }
  csLoading.value = true
  try {
    const [unread, list] = await Promise.all([
      fetchMyCsUnread(),
      fetchMyCsTickets({ page: 1, size: 5 })
    ])
    csUnread.value = unread
    csTickets.value = list.list ?? []
  } catch {
    csUnread.value = 0
  } finally {
    csLoading.value = false
  }
}

function toggleCs() {
  csOpen.value = !csOpen.value
  if (csOpen.value) {
    void refreshCs()
    csTimer = window.setInterval(() => void refreshCs(), 30000)
  } else if (csTimer) {
    window.clearInterval(csTimer)
    csTimer = undefined
  }
}

async function sendQuickCs() {
  if (!csForm.value.subject.trim() || !csForm.value.content.trim()) {
    ElMessage.warning('请填写咨询标题和内容')
    return
  }
  csSending.value = true
  try {
    const res = await createCsTicket({
      category: 'OTHER' as CsCategory,
      subject: csForm.value.subject.trim(),
      content: csForm.value.content.trim()
    })
    csForm.value = { subject: '', content: '' }
    await refreshCs()
    ElMessage.success('咨询已提交，客服会尽快回复')
    await router.push({ path: '/my/cs', query: { id: String(res.id) } })
    csOpen.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败')
  } finally {
    csSending.value = false
  }
}

function goCsCenter(id?: number) {
  csOpen.value = false
  void router.push({ path: '/my/cs', ...(id ? { query: { id: String(id) } } : {}) })
}

onMounted(() => {
  void loadFeatures()
  detachCsSse = connectCsSse({
    scope: 'user',
    onEvent: () => {
      void refreshCs()
      if (csOpen.value) ElMessage.info('客服有新回复，已为你更新')
    }
  })
})

onUnmounted(() => {
  if (csTimer) window.clearInterval(csTimer)
  detachCsSse?.()
})

/**
 * 顶部导航（v5.96 分组）
 *
 * 结构：首页（独立） | 资产专区（下拉：资产大厅 / 出售 / 招商） | 法拍（独立）
 *
 * 为什么合成"资产专区"：这三项共用 `/listings`，只靠 `publishType` 区分，
 * 平铺在顶部会让人以为是三个不同频道。收进一个父级后层级清楚，首页也真正独立出来。
 *
 * 注意：三个子项共用路径，**不能用 router-link 自带的 active 类**（它只比路径、
 * 不看 query，会三个一起高亮），高亮仍走 isNavActive 显式判定。
 */
type NavKey = 'home' | 'all' | 'sale' | 'invest' | 'foreclosure'

interface NavLeaf {
  name: string
  key: NavKey
  to: { path: string; query?: Record<string, string> }
  /** 该入口依赖的功能码：**停用即隐藏**，不再保留「维护中」标记 */
  feature?: string
}

const NAV_HOME: NavLeaf = { name: '首页', key: 'home', to: { path: '/' } }
const NAV_FORECLOSURE: NavLeaf = {
  name: '法拍', key: 'foreclosure', to: { path: '/foreclosure' }, feature: 'FORECLOSURE'
}

/** 「资产专区」的父级 + 子项；父级本身不可点进，只负责展开 */
const NAV_ZONE: { name: string; key: 'zone'; feature?: string; children: NavLeaf[] } = {
  name: '资产专区',
  key: 'zone',
  // 父级开关：整块停用时连下拉一起隐藏
  feature: 'ASSET_ZONE',
  children: [
    { name: '资产大厅', key: 'all', to: { path: '/listings' }, feature: 'PORTAL_HALL' },
    // 出售 / 招商各有独立开关：停用后该子项从下拉里消失
    { name: '出售', key: 'sale', to: { path: '/listings', query: { publishType: 'SALE' } }, feature: 'PORTAL_SALE' },
    { name: '招商', key: 'invest', to: { path: '/listings', query: { publishType: 'INVEST' } }, feature: 'PORTAL_INVEST' }
  ]
}

/**
 * 停用与只读的入口处理**不一样**（v5.105）：
 *   · 停用（OFF）→ 入口直接隐藏，接口也拒绝；
 *   · 只读（READONLY）→ **保留入口**并标「维护中」，可以进去看，只是不能提交。
 *
 * 为什么只读不隐藏：只读的意思是"先让大家查着、暂时不收新数据"，
 * 隐藏入口等于把它当停用，用户连查都查不到——那就失去了只读的意义。
 * 标「维护中」而不是「只读」：对用户来说这是"维护中但还能看"，不是系统术语。
 */
const visibleZoneItems = computed(() =>
  NAV_ZONE.children.filter((item) => !item.feature || !isFeatureOff(item.feature))
)
/** 父级停用，或子项一个都不剩：整块隐藏 */
const zoneVisible = computed(() =>
  !isFeatureOff(NAV_ZONE.feature) && visibleZoneItems.value.length > 0)
/** 只读状态的子项（入口仍在，标「维护中」） */
const readonlyZoneKeys = computed(() =>
  new Set(NAV_ZONE.children
    .filter((item) => item.feature && isFeatureReadonly(item.feature))
    .map((item) => item.key)))
const zoneReadonly = computed(() => isFeatureReadonly(NAV_ZONE.feature))
const foreclosureOff = computed(() => isFeatureOff(NAV_FORECLOSURE.feature))
const foreclosureReadonly = computed(() => isFeatureReadonly(NAV_FORECLOSURE.feature))

/** 客服入口按身份取码：个人 USER_CS、企业 ENT_CS（旧的共用码 'CS' 已不存在） */
const csLocked = computed(() =>
  isFeatureOff(featureForRole('USER_CS', userStore.isEnterprise) || 'USER_CS'))

/** 下拉用点击展开（用户要求：不用去找小三角）；点外部、按 Esc、切换路由都收起 */
const zoneOpen = ref(false)
const zoneRef = ref<HTMLElement | null>(null)
const zoneActive = computed(() => NAV_ZONE.children.some((i) => isNavActive(i.key)))

function toggleZone() {
  zoneOpen.value = !zoneOpen.value
}

function closeZone() {
  zoneOpen.value = false
}

function onDocClick(e: MouseEvent) {
  if (!zoneOpen.value) return
  if (zoneRef.value && !zoneRef.value.contains(e.target as Node)) closeZone()
}

function onDocKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') closeZone()
}

// 切页面后自动收起下拉，避免残留在新页面上
watch(() => route.fullPath, closeZone)

onMounted(() => {
  document.addEventListener('click', onDocClick)
  document.addEventListener('keydown', onDocKeydown)
})

onUnmounted(() => {
  document.removeEventListener('click', onDocClick)
  document.removeEventListener('keydown', onDocKeydown)
})

/**
 * 判断导航项是否高亮
 * 规则：先看路径，再看 publishType，保证同一时刻只有一个入口高亮
 */
function isNavActive(key: NavKey): boolean {
  const path = route.path
  const publishType = (route.query.publishType as string | undefined) || ''

  switch (key) {
    case 'home':
      return path === '/'
    case 'all':
      // 大厅：没有按发布形式筛选时才算「大厅」，否则交给出售/招商高亮
      return path === '/listings' && !publishType
    case 'sale':
      return path === '/listings' && publishType === 'SALE'
    case 'invest':
      return path === '/listings' && publishType === 'INVEST'
    case 'foreclosure':
      return path === '/foreclosure'
    default:
      return false
  }
}

async function loadUnread() {
  if (!userStore.isLogin) {
    unread.value = 0
    return
  }
  try {
    const s = await fetchMyOverview(userStore.user?.id ?? 0)
    unread.value = s.messageUnread
  } catch {
    unread.value = 0
  }
}

// 路由变化时刷新未读数（读消息后角标能及时更新）
watch(() => route.fullPath, loadUnread)
watch(() => userStore.isLogin, loadUnread)

function onSearch() {
  router.push({ path: '/listings', query: keyword.value ? { keyword: keyword.value } : {} })
}

function onLogout() {
  userStore.logout()
  unread.value = 0
  ElMessage.success('已退出登录')
  router.push('/')
}

onMounted(loadUnread)
</script>

<template>
  <div class="portal">
    <header class="portal-header">
      <div class="ap-container header-inner">
        <router-link to="/" class="logo">
          <span class="logo-mark">资</span>
          <span class="logo-text">资产处置平台</span>
        </router-link>

        <nav class="nav">
          <router-link
            :to="NAV_HOME.to"
            class="nav-item"
            :class="{ 'is-active': isNavActive('home') }"
          >{{ NAV_HOME.name }}</router-link>

          <div
            v-if="zoneVisible"
            ref="zoneRef"
            class="nav-item nav-parent"
            :class="{ 'is-active': zoneActive, 'is-open': zoneOpen }"
            @click.stop="toggleZone"
          >
            <span class="nav-parent-label">{{ NAV_ZONE.name }}</span>
            <span v-if="zoneReadonly" class="nav-off">维护中</span>
            <span class="nav-caret" :class="{ 'is-open': zoneOpen }" aria-hidden="true" />

            <div v-show="zoneOpen" class="nav-dropdown" @click.stop>
              <router-link
                v-for="item in visibleZoneItems"
                :key="item.key"
                :to="item.to"
                class="nav-drop-item"
                :class="{ 'is-active': isNavActive(item.key), 'is-off': readonlyZoneKeys.has(item.key) }"
                @click="closeZone"
              >
                <span class="nav-drop-name">{{ item.name }}</span>
                <span v-if="readonlyZoneKeys.has(item.key)" class="nav-off">维护中</span>
              </router-link>
            </div>
          </div>

          <router-link
            v-if="!foreclosureOff"
            :to="NAV_FORECLOSURE.to"
            class="nav-item"
            :class="{ 'is-active': isNavActive('foreclosure'), 'is-off': foreclosureReadonly }"
          >
            {{ NAV_FORECLOSURE.name }}
            <span v-if="foreclosureReadonly" class="nav-off">维护中</span>
          </router-link>
        </nav>

        <div class="search">
          <el-input
            v-model="keyword"
            placeholder="搜索资产名称 / 编号 / 地址"
            clearable
            @keyup.enter="onSearch"
          >
            <template #append>
              <el-button type="primary" @click="onSearch">搜索</el-button>
            </template>
          </el-input>
        </div>

        <div class="actions">
          <template v-if="userStore.isLogin">
            <el-badge :value="unread" :hidden="!unread" class="msg-badge">
              <el-button text :icon="'Bell'" @click="router.push('/my/messages')" />
            </el-badge>
            <el-dropdown>
              <span class="user">
                <el-icon><User /></el-icon>
                {{ userStore.displayName }}
                <el-tag v-if="userStore.isEnterprise" size="small" type="warning" effect="plain">
                  {{ userStore.enterpriseStatus === 'APPROVED' ? '认证企业' : '企业' }}
                </el-tag>
              </span>
              <template #dropdown>
                <el-dropdown-menu>
                  <!-- 管理员：只给后台入口 + 账号资料 + 消息，不出现意向/关注/发布 -->
                  <template v-if="userStore.isAdmin">
                    <el-dropdown-item @click="router.push('/admin/dashboard')">运营后台</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my')">账号中心</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my/messages')">系统消息</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my/profile')">账号资料</el-dropdown-item>
                  </template>
                  <template v-else>
                    <el-dropdown-item @click="router.push('/my')">个人中心</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my/leads')">意向资产</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my/favorites')">我的关注</el-dropdown-item>
                    <el-dropdown-item @click="router.push('/my/messages')">系统消息</el-dropdown-item>
                    <el-dropdown-item v-if="userStore.isEnterprise" @click="router.push('/my/listings')">
                      我发布的资产
                    </el-dropdown-item>
                  </template>
                  <el-dropdown-item divided @click="onLogout">退出登录</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
          <template v-else>
            <el-button class="btn-login" @click="router.push('/login')">登录</el-button>
            <el-button type="primary" @click="router.push('/register')">注册</el-button>
          </template>
        </div>

        <!-- 移动端才出现：桌面导航在 ≤768px 隐藏，改从这里滑出抽屉 -->
        <button class="mobile-nav-btn" type="button" aria-label="打开导航" @click="drawerOpen = true">
          <el-icon><Menu /></el-icon>
        </button>
      </div>
    </header>

    <!-- 移动端导航抽屉：导航 + 账号入口，遮罩点击关闭 -->
    <div v-if="drawerOpen" class="m-mask" @click="drawerOpen = false" />
    <aside class="m-drawer" :class="{ 'is-open': drawerOpen }">
      <div class="m-drawer__head">
        <span class="m-drawer__title">导航</span>
        <el-button text :icon="'Close'" aria-label="关闭" @click="drawerOpen = false" />
      </div>

      <!-- 点任意条目都收起：点的是当前页时路由不变，靠 watch 收不起来 -->
      <nav class="m-drawer__nav" @click="drawerOpen = false">
        <router-link :to="NAV_HOME.to" class="m-nav-item">{{ NAV_HOME.name }}</router-link>
        <template v-if="zoneVisible">
          <router-link
            v-for="item in visibleZoneItems"
            :key="item.key"
            :to="item.to"
            class="m-nav-item m-nav-sub"
            :class="{ 'is-off': readonlyZoneKeys.has(item.key) }"
          >
            {{ item.name }}
            <span v-if="readonlyZoneKeys.has(item.key)" class="nav-off">维护中</span>
          </router-link>
        </template>
        <router-link
          v-if="!foreclosureOff"
          :to="NAV_FORECLOSURE.to"
          class="m-nav-item"
          :class="{ 'is-off': foreclosureReadonly }"
        >
          {{ NAV_FORECLOSURE.name }}
          <span v-if="foreclosureReadonly" class="nav-off">维护中</span>
        </router-link>
      </nav>

      <div class="m-drawer__divider" />

      <nav class="m-drawer__nav" @click="drawerOpen = false">
        <template v-if="userStore.isLogin">
          <router-link to="/my" class="m-nav-item">个人中心</router-link>
          <router-link to="/my/leads" class="m-nav-item">意向资产</router-link>
          <router-link to="/my/favorites" class="m-nav-item">我的关注</router-link>
          <router-link to="/my/messages" class="m-nav-item">系统消息</router-link>
          <router-link
            v-if="userStore.isEnterprise"
            to="/my/listings"
            class="m-nav-item"
          >我发布的资产</router-link>
          <button type="button" class="m-nav-item m-nav-quit" @click="onLogout">退出登录</button>
        </template>
        <template v-else>
          <button type="button" class="m-nav-item" @click="router.push('/login')">登录</button>
          <button type="button" class="m-nav-item m-nav-primary" @click="router.push('/register')">
            免费注册
          </button>
        </template>
      </nav>
    </aside>

    <main class="portal-main">
      <router-view />
    </main>

    <footer class="portal-footer">
      <div class="ap-container footer-inner">
        <div class="footer-col">
          <h4>资产处置平台</h4>
          <p>出售 · 招商 · 司法拍卖</p>
          <p class="muted">让资产流转更高效</p>
        </div>
        <div class="footer-col">
          <h4>快速入口</h4>
          <router-link v-if="!isFeatureOff('PORTAL_SALE')" to="/listings?publishType=SALE">
            资产出售
          </router-link>
          <router-link v-if="!isFeatureOff('PORTAL_INVEST')" to="/listings?publishType=INVEST">
            招商合作
          </router-link>
          <router-link v-if="!foreclosureOff" to="/foreclosure">
            司法拍卖
          </router-link>
        </div>
        <div class="footer-col">
          <h4>联系我们</h4>
          <p>客服电话：400-000-0000</p>
          <p>工作时间：周一至周五 9:00-18:00</p>
        </div>
      </div>
      <div class="copyright">
        <div class="ap-container">
          <p class="practice-note">
            本站为<strong>个人练习项目</strong>，非商业用途；全部数据均为虚构样例，不构成真实交易或法律意见。
          </p>
          <p class="contact-line">
            如需定制开发，欢迎邮件联系：
            <a class="contact-mail" href="javascript:void(0)" title="点击复制邮箱" @click="copyMail">
              <img class="mail-img" src="/img/mail-on-dark.png" alt="联系邮箱" />
            </a>
            <span class="copy-hint">点击可复制</span>
          </p>
        </div>
      </div>
    </footer>
    <!-- 右下角客服入口：不接 WebSocket，打开面板时 REST 拉取，30 秒自动刷新 -->
    <div v-if="!csLocked" class="cs-fab-wrap">
      <transition name="cs-fade">
        <div v-if="csOpen" class="cs-panel">
          <div class="cs-panel-head">
            <b>在线客服</b>
            <el-button text size="small" @click="csOpen = false">收起</el-button>
          </div>
          <template v-if="userStore.isLogin && !userStore.isAdmin">
            <p class="cs-panel-tip">有问题直接留言，客服会回复到「我的客服」并站内信通知你。</p>
            <el-input v-model="csForm.subject" size="small" maxlength="60" placeholder="一句话说清问题" />
            <el-input v-model="csForm.content" size="small" type="textarea" :rows="3" maxlength="500"
              placeholder="请描述具体情况（勿填写身份证号等敏感信息）" style="margin-top: 6px" />
            <el-button type="primary" size="small" style="width: 100%; margin-top: 8px"
              :loading="csSending" @click="sendQuickCs">发送咨询</el-button>
            <div v-loading="csLoading" class="cs-panel-list">
              <div class="cs-panel-list-head">
                <span>最近咨询</span>
                <el-button text size="small" @click="refreshCs">刷新</el-button>
              </div>
              <div v-for="t in csTickets" :key="t.id" class="cs-panel-item" @click="goCsCenter(t.id)">
                <span class="cs-panel-item-title">{{ t.subject }}</span>
                <el-tag v-if="t.unread" type="danger" size="small">{{ t.unread }}</el-tag>
              </div>
              <div v-if="!csTickets.length" class="cs-panel-empty">还没有咨询记录</div>
            </div>
            <el-button text type="primary" size="small" style="width: 100%" @click="goCsCenter()">
              查看全部咨询 →
            </el-button>
          </template>
          <template v-else>
            <p class="cs-panel-tip">登录后即可向平台客服提交咨询。</p>
            <el-button type="primary" size="small" @click="router.push('/login')">去登录</el-button>
          </template>
        </div>
      </transition>
      <button class="cs-fab" :title="csUnread ? `${csUnread} 条未读咨询` : '在线客服'" @click="toggleCs">
        <el-icon><Headset /></el-icon>
        <span v-if="csUnread" class="cs-fab-badge">{{ csUnread > 99 ? '99+' : csUnread }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.portal {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}

.portal-header {
  height: var(--ap-header-height);
  background: #fff;
  border-bottom: 1px solid var(--ap-border);
  position: sticky;
  top: 0;
  z-index: 100;
}

.header-inner {
  height: 100%;
  display: flex;
  align-items: center;
  gap: 28px;
}

.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 18px;
  font-weight: 600;
  color: var(--ap-primary-dark);
  white-space: nowrap;
}

.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: var(--ap-radius);
  background: var(--ap-primary);
  color: #fff;
  font-size: 16px;
}

.nav {
  display: flex;
  gap: 22px;
  white-space: nowrap;
}

.nav-item {
  font-size: 15px;
  color: var(--ap-text);
  padding: 4px 0;
  border-bottom: 2px solid transparent;
  transition: all 0.15s;
}

/* 高亮只看自定义的 is-active，避免 router-link 自带的 active 类造成多个入口同时高亮 */
.nav-item:hover,
.nav-item.is-active {
  color: var(--ap-primary);
  border-bottom-color: var(--ap-primary);
}

/* 显式压掉 router-link 自带的 active 样式（否则 /listings 三个入口会一起亮） */
.nav-item.router-link-active,
.nav-item.router-link-exact-active {
  color: inherit;
  border-bottom-color: transparent;
}

.nav-item.is-active,
.nav-item.is-active:hover {
  color: var(--ap-primary);
  border-bottom-color: var(--ap-primary);
}

/* 「资产专区」父级：点击展开下拉，本身不导航 */
.nav-parent {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  cursor: pointer;
  user-select: none;
}

.nav-caret {
  /* 用 CSS 三角形而不是 ▾ 字符：字符在不同字体下大小不一，常缩成一个小黑点 */
  width: 0;
  height: 0;
  margin-top: 3px;
  border-left: 4px solid transparent;
  border-right: 4px solid transparent;
  border-top: 5px solid currentColor;
  transition: transform 0.15s;
}

.nav-caret.is-open {
  transform: rotate(180deg);
}

/* 展开时父项跟着高亮，明确"是我点开的" */
.nav-parent.is-open {
  color: var(--ap-primary);
  border-bottom-color: var(--ap-primary);
}

.nav-dropdown {
  position: absolute;
  top: calc(100% + 12px);
  left: -12px;
  min-width: 172px;
  padding: 6px;
  background: #fff;
  border: 1px solid var(--ap-border);
  border-radius: 10px;
  box-shadow: 0 12px 28px rgba(15, 23, 42, 0.12);
  z-index: 120;
}

.nav-drop-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 7px;
  font-size: 14px;
  color: var(--ap-text);
  white-space: nowrap;
}

.nav-drop-item:hover {
  background: #f5f7fa;
  color: var(--ap-primary);
}

.nav-drop-item.is-active {
  background: #eef4ff;
  color: var(--ap-primary);
  font-weight: 500;
}

/* 只读状态：入口保留但弱化，标「维护中」——能看不能提交 */
.nav-item.is-off,
.nav-drop-item.is-off {
  color: var(--ap-text-secondary);
}

.nav-off,
.footer-off {
  display: inline-block;
  margin-left: 4px;
  padding: 0 4px;
  font-size: 10px;
  line-height: 14px;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 3px;
  vertical-align: 2px;
}

.search {
  flex: 1;
  max-width: 320px;
  margin-left: auto;
}

.actions {
  display: flex;
  gap: 10px;
  align-items: center;
}

/* 登录按钮：与主色「注册」按钮成对，同尺寸同圆角，仅视觉层级不同 */
.btn-login {
  border-color: var(--ap-primary);
  color: var(--ap-primary);
  background: #fff;
}

.btn-login:hover,
.btn-login:focus {
  background: #eff6ff;
  border-color: var(--ap-primary);
  color: var(--ap-primary);
}

.user {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  color: var(--ap-text);
  font-size: 14px;
  outline: none;
}

.msg-badge {
  margin-right: 4px;
}

.msg-badge :deep(.el-button) {
  font-size: 17px;
  color: var(--ap-text-secondary);
}

.portal-main {
  flex: 1;
  padding: 24px 0 48px;
}

.portal-footer {
  background: #1f2937;
  color: #d1d5db;
  font-size: 13px;
}

.footer-inner {
  display: grid;
  grid-template-columns: 1.2fr 1fr 1.2fr;
  gap: 24px;
  padding: 32px 20px;
}

.footer-col h4 {
  margin: 0 0 12px;
  color: #fff;
  font-size: 14px;
}

.footer-col p,
.footer-col a {
  display: block;
  margin: 0 0 8px;
  color: #9ca3af;
  line-height: 1.6;
}

.footer-col a:hover {
  color: #fff;
}

.muted {
  color: #6b7280 !important;
}

.copyright {
  border-top: 1px solid #374151;
  padding: 16px 0;
  color: #6b7280;
}

.copyright p {
  margin: 0 0 4px;
  line-height: 1.7;
}

/* 项目性质声明：深色页脚上用暖色，一眼能看到但不喧宾夺主 */
.copyright .practice-note {
  margin-bottom: 8px;
  color: #fbbf24;
}

.copyright .practice-note strong {
  color: #fde68a;
  font-weight: 600;
}

/* 联系方式：邮箱是图片，必须与文字基线对齐 */
.copyright .contact-line {
  color: #9ca3af;
}

.contact-mail {
  display: inline-flex;
  align-items: center;
  vertical-align: -3px;
  text-decoration: none;
  transition: opacity 0.15s;
}

.contact-mail:hover {
  opacity: 0.75;
}

.mail-img {
  display: block;
  height: 17px;
  width: auto;
}

/* 「点击可复制」提示：跟在邮箱图片后面，淡一些但不小到看不见 */
.copyright .copy-hint {
  margin-left: 6px;
  font-size: 12px;
  color: #6b7280;
}

@media (max-width: 1100px) {
  .search {
    display: none;
  }
  .footer-inner {
    grid-template-columns: 1fr;
  }
}

.cs-fab-wrap {
  position: fixed;
  right: 24px;
  bottom: 28px;
  z-index: 1200;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 10px;
}

.cs-fab {
  width: 52px;
  height: 52px;
  border-radius: 50%;
  border: none;
  background: #2563eb;
  color: #fff;
  font-size: 22px;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  box-shadow: 0 4px 14px rgba(37, 99, 235, 0.35);
}

.cs-fab-badge {
  position: absolute;
  top: -4px;
  right: -4px;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: 9px;
  background: #dc2626;
  color: #fff;
  font-size: 11px;
  line-height: 18px;
}

.cs-panel {
  width: 320px;
  padding: 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #e2e8f0;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.16);
}

.cs-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 14px;
  margin-bottom: 6px;
}

.cs-panel-tip {
  font-size: 12px;
  color: #64748b;
  line-height: 1.6;
  margin: 0 0 8px;
}

.cs-panel-list {
  margin-top: 12px;
  border-top: 1px solid #e2e8f0;
  padding-top: 8px;
}

.cs-panel-list-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;
  color: #64748b;
}

.cs-panel-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 8px 4px;
  border-bottom: 1px solid #f1f5f9;
  font-size: 13px;
  cursor: pointer;
}

.cs-panel-item:hover { color: #2563eb; }
.cs-panel-item-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cs-panel-empty { font-size: 12px; color: #94a3b8; padding: 10px 0; }
.cs-fade-enter-active, .cs-fade-leave-active { transition: opacity 0.18s ease; }
.cs-fade-enter-from, .cs-fade-leave-to { opacity: 0; }

/* ================= 移动端（≤768px） =================
   桌面导航四项（首页/资产专区/法拍 + 登录注册）在 390~500px 宽会横向溢出，
   所以窄屏隐藏 nav，改由汉堡按钮拉出抽屉；logo 只留方块，右侧只留必要按钮。 */

.mobile-nav-btn {
  display: none;
  width: 36px;
  height: 36px;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--ap-border);
  border-radius: 8px;
  background: #fff;
  color: var(--ap-text);
  cursor: pointer;
  flex-shrink: 0;
}

.m-mask {
  position: fixed;
  inset: 0;
  background: rgba(15, 23, 42, 0.45);
  z-index: 1400;
}

.m-drawer {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  width: min(78vw, 320px);
  background: #fff;
  z-index: 1401;
  transform: translateX(100%);
  transition: transform 0.24s ease;
  display: flex;
  flex-direction: column;
  box-shadow: -8px 0 24px rgba(15, 23, 42, 0.14);
  overflow-y: auto;
}

.m-drawer.is-open {
  transform: translateX(0);
}

.m-drawer__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px 10px 18px;
  border-bottom: 1px solid var(--ap-border);
  flex-shrink: 0;
}

.m-drawer__title {
  font-size: 14px;
  font-weight: 600;
}

.m-drawer__nav {
  display: flex;
  flex-direction: column;
  padding: 8px 0;
}

.m-nav-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 12px 18px;
  font-size: 15px;
  color: var(--ap-text);
  background: none;
  border: none;
  text-align: left;
  cursor: pointer;
}

.m-nav-item:active {
  background: var(--ap-bg);
}

/* 只读状态：入口仍在，弱化 + 「维护中」标签 */
.m-nav-item.is-off {
  color: var(--ap-text-secondary);
}

.m-nav-sub {
  padding-left: 34px;
  font-size: 14px;
}

.m-nav-quit {
  color: #b91c1c;
}

.m-nav-primary {
  color: var(--ap-primary);
  font-weight: 600;
}

.m-drawer__divider {
  height: 8px;
  background: var(--ap-bg);
}

@media (max-width: 768px) {
  .header-inner {
    gap: 10px;
  }

  .logo-text {
    display: none;
  }

  .nav {
    display: none;
  }

  .actions {
    margin-left: auto;
  }

  /* 窄屏只留头像图标：昵称 + 企业标签会顶到汉堡按钮 */
  .actions .user {
    max-width: 30px;
    overflow: hidden;
    white-space: nowrap;
  }

  .actions .user :deep(.el-tag) {
    display: none;
  }

  .btn-login {
    display: none;
  }

  .mobile-nav-btn {
    display: inline-flex;
  }
}
</style>

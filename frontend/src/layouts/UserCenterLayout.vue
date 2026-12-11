<script setup lang="ts">
/**
 * 用户中心：左侧个人信息卡 + 竖向菜单，右侧内容区
 * 统计数据通过 provide 下发给各子页面（inject: 'ucStats' / 'ucRefresh'）
 */
import { computed, onMounted, onUnmounted, provide, ref } from 'vue'
import { useRoute } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { fetchMyOverview, onMockDataChange } from '@/api'
import { loadFeatures, isFeatureOff, featureForRole } from '@/utils/features'
import FeatureTag from '@/components/FeatureTag.vue'

const route = useRoute()
const userStore = useUserStore()

const emptyStats = {
  favoriteCount: 0, historyCount: 0, messageUnread: 0,
  leadCount: 0, leadAssetCount: 0, myListingCount: 0, myListingOnline: 0,
  identityStatus: 'NONE', enterpriseStatus: 'NONE'
}
const stats = ref({ ...emptyStats })

async function refreshStats() {
  stats.value = await fetchMyOverview(userStore.user?.id ?? 0)
}

provide('ucStats', stats)
provide('ucRefresh', refreshStats)

// 跨标签页同步：别的窗口收藏/删意向/发消息后，个人中心的角标自动更新
let stopMock: (() => void) | null = null
onMounted(() => {
  void loadFeatures()
  stopMock = onMockDataChange(() => { void refreshStats() })
})
onUnmounted(() => { stopMock?.() })

/** 菜单项依赖的功能码：功能停用时该入口隐藏（点进去只会看到维护页） */
const MENU_FEATURE: Record<string, string> = {
  '/my/leads': 'LEAD_INTENT',
  '/my/consignments': 'CONSIGNMENT',
  '/my/auction-signups': 'FORECLOSURE',
  '/my/cs': 'USER_CS',
  '/my/listings': 'ENTERPRISE_PUBLISH',
  '/my/certification': 'USER_CERT',
  '/my/profile': 'USER_PROFILE'
}

/** 菜单项的功能码（按身份换码）：只读时 FeatureTag 会在右侧显示「维护中」 */
const featureCodeOf = (path: string) =>
  featureForRole(MENU_FEATURE[path], userStore.isEnterprise)

/** 菜单：管理员只保留账号与消息；企业用户才显示「我发布的资产」 */
const menus = computed<{
  path: string
  label: string
  icon: string
  badge?: number
  warn?: boolean
}[]>(() => {
  if (userStore.isAdmin) {
    // 管理员不需要意向、关注、浏览、委托、报名、认证这些业务功能，
    // 个人中心对他们只剩「改资料 / 看通知」，后台入口单独给。
    return [
      { path: '/my', label: '账号中心', icon: 'HomeFilled' },
      { path: '/my/messages', label: '系统消息', icon: 'Bell', badge: stats.value.messageUnread },
      { path: '/my/profile', label: '账号资料', icon: 'User' }
    ]
  }
  const base: { path: string; label: string; icon: string; badge?: number; warn?: boolean }[] = [
    { path: '/my', label: '个人中心', icon: 'HomeFilled' },
    { path: '/my/leads', label: '意向资产', icon: 'Document' },
    { path: '/my/auction-signups', label: '我的法拍报名', icon: 'Tickets' },
    { path: '/my/favorites', label: '我的关注', icon: 'Star' },
    { path: '/my/history', label: '浏览记录', icon: 'Clock' },
    { path: '/my/messages', label: '系统消息', icon: 'Bell', badge: stats.value.messageUnread },
    { path: '/my/cs', label: '我的客服', icon: 'Headset' },
    {
      path: '/my/certification',
      label: '认证中心',
      icon: 'Postcard',
      // 未完成认证时给出提醒标记
      warn: stats.value.identityStatus !== 'APPROVED' ||
        (userStore.isEnterprise && stats.value.enterpriseStatus !== 'APPROVED')
    },
    { path: '/my/profile', label: '账号资料', icon: 'User' }
  ]
  if (userStore.isEnterprise) {
    base.splice(1, 0, { path: '/my/listings', label: '我发布的资产', icon: 'House' })
  } else {
    base.splice(1, 0, { path: '/my/consignments', label: '我的委托', icon: 'Handbag' })
  }
  // 认证中心 / 我的客服 / 账号资料 按身份换码：企业看企业开关，个人看个人开关
  return base.filter((m) =>
    !isFeatureOff(featureForRole(MENU_FEATURE[m.path], userStore.isEnterprise)))
})

/** 企业资质状态提示 */
const enterpriseTip = computed(() => {
  if (!userStore.isEnterprise) return null
  switch (userStore.enterpriseStatus) {
    case 'PENDING':
      return { type: 'warning' as const, text: '企业资质审核中，通过后即可发布资产' }
    case 'REJECTED':
      return {
        type: 'error' as const,
        text: `企业资质未通过${userStore.user?.rejectReason ? '：' + userStore.user.rejectReason : ''}`
      }
    case 'APPROVED':
      return { type: 'success' as const, text: '企业资质已认证，可发布资产' }
    default:
      return null
  }
})

/** 头像文字：取名称首字 */
const avatarText = computed(() => (userStore.displayName || '游')[0])

onMounted(refreshStats)
</script>

<template>
  <div class="uc ap-container">
    <!-- 左栏 -->
    <aside class="uc-side">
      <div class="ap-card profile">
        <div class="avatar" :class="{ enterprise: userStore.isEnterprise }">{{ avatarText }}</div>
        <div class="name">{{ userStore.displayName }}</div>
        <div class="account">@{{ userStore.user?.username }}</div>
        <el-tag
          size="small"
          :type="userStore.isEnterprise ? 'warning' : 'info'"
          effect="plain"
          class="role-tag"
        >
          {{ userStore.roleLabel }}
        </el-tag>
      </div>

      <el-alert
        v-if="enterpriseTip"
        :type="enterpriseTip.type"
        :closable="false"
        show-icon
        :title="enterpriseTip.text"
        class="ent-tip"
      />

      <nav class="ap-card menu">
        <router-link
          v-for="m in menus"
          :key="m.path"
          :to="m.path"
          class="menu-item"
          :class="{ active: route.path === m.path }"
        >
          <el-icon><component :is="m.icon" /></el-icon>
          <span class="menu-label">{{ m.label }}</span>
          <FeatureTag :code="featureCodeOf(m.path)" />
          <el-tooltip v-if="m.warn" content="认证未完成" placement="right">
            <span class="warn-dot" />
          </el-tooltip>
          <el-badge v-if="m.badge" :value="m.badge" class="menu-badge" />
        </router-link>
      </nav>
    </aside>

    <!-- 右栏 -->
    <main class="uc-main">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.uc {
  display: grid;
  grid-template-columns: 232px 1fr;
  gap: 20px;
  align-items: start;
}

.uc-side {
  display: flex;
  flex-direction: column;
  gap: 14px;
  position: sticky;
  top: 88px;
}

.profile {
  text-align: center;
  padding: 24px 16px 20px;
}

.avatar {
  width: 64px;
  height: 64px;
  border-radius: 50%;
  margin: 0 auto 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 26px;
  font-weight: 600;
  color: #fff;
  background: linear-gradient(135deg, #1e3a8a, #3b82f6);
}

.avatar.enterprise {
  background: linear-gradient(135deg, #b45309, #f59e0b);
}

.name {
  font-size: 16px;
  font-weight: 600;
  line-height: 1.5;
  word-break: break-all;
}

.account {
  font-size: 12px;
  color: #9ca3af;
  margin: 4px 0 10px;
}

.role-tag {
  margin-top: 2px;
}

.ent-tip {
  align-items: flex-start;
}

.ent-tip :deep(.el-alert__title) {
  font-size: 12px;
  line-height: 1.6;
}

.menu {
  padding: 8px;
}

.menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 12px;
  border-radius: var(--ap-radius);
  font-size: 14px;
  color: var(--ap-text);
  transition: background 0.15s, color 0.15s;
}

.menu-item:hover {
  background: var(--ap-bg);
  color: var(--ap-primary);
}

.menu-item.active {
  background: #eff6ff;
  color: var(--ap-primary);
  font-weight: 600;
}

.menu-label {
  flex: 1;
}

.menu-badge {
  margin-right: 6px;
}

/* 认证未完成的提醒圆点 */
.warn-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #f59e0b;
  flex-shrink: 0;
}

.uc-main {
  min-width: 0;
}

@media (max-width: 900px) {
  .uc {
    grid-template-columns: 1fr;
  }
  .uc-side {
    position: static;
  }
}
</style>

<script setup lang="ts">
/**
 * 个人中心：概览数据 + 快捷入口 + 近期动态
 * 统计数据由 UserCenterLayout 通过 provide 下发
 */
import { ref, computed, inject, type Ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  fetchMyMessages, fetchMyLeads,
  LEAD_STATUS_LABELS, LEAD_STATUS_TAG, LEAD_TYPE_LABELS,
  type MessageItem, type LeadVO
} from '@/api'
import { useUserStore } from '@/stores/user'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const userStore = useUserStore()

/** 由布局提供的统计数据与刷新方法 */
const stats = inject<Ref<Record<string, number>>>('ucStats')
const refresh = inject<() => void>('ucRefresh')

const messages = ref<MessageItem[]>([])
const recentLeads = ref<LeadVO[]>([])

const isAdmin = computed(() => userStore.isAdmin)

const statCards = computed(() => {
  // 管理员不存在「意向 / 关注 / 浏览」这些前台行为，统计卡整块不展示
  if (isAdmin.value) return []
  const s = stats?.value ?? {
    favoriteCount: 0, historyCount: 0, messageUnread: 0, leadCount: 0, leadAssetCount: 0
  }
  return [
    {
      label: '意向资产',
      // 按资产计数（同一资产提交多次只算 1 个），与「意向资产」页面口径一致
      value: s.leadAssetCount ?? 0,
      unit: '个',
      path: '/my/leads',
      color: '#1d4ed8',
      sub: (s.leadCount ?? 0) > (s.leadAssetCount ?? 0) ? `共 ${s.leadCount} 次提交` : ''
    },
    { label: '我的关注', value: s.favoriteCount ?? 0, unit: '个', path: '/my/favorites', color: '#c2410c', sub: '' },
    { label: '浏览记录', value: s.historyCount ?? 0, unit: '条', path: '/my/history', color: '#0891b2', sub: '' },
    { label: '未读消息', value: s.messageUnread ?? 0, unit: '条', path: '/my/messages', color: '#b91c1c', sub: '' }
  ]
})

/** 企业用户专属：发布数据 */
const publishCards = computed(() => {
  const s = stats?.value
  return [
    { label: '我发布的资产', value: s?.myListingCount ?? 0, unit: '个', path: '/my/listings' },
    { label: '其中已上架', value: s?.myListingOnline ?? 0, unit: '个', path: '/my/listings' }
  ]
})

const shortcuts = computed(() => {
  if (isAdmin.value) {
    // 管理员只保留后台入口、资料与消息，避免出现「发布新资产」这类前台动作
    return [
      { label: '运营后台', desc: '审核中心、资产与线索、系统管理', path: '/admin/dashboard', icon: 'Monitor' },
      { label: '账号资料', desc: '维护登录密码与联系方式', path: '/my/profile', icon: 'Setting' },
      { label: '系统消息', desc: '查看平台通知', path: '/my/messages', icon: 'Bell' }
    ]
  }
  const list = [
    { label: '浏览资产大厅', desc: '按类型、地区、价格筛选资产', path: '/listings', icon: 'Search' },
    { label: '查看法拍专区', desc: '拍卖公告、报名参拍与开拍提醒', path: '/foreclosure', icon: 'AlarmClock' },
    { label: '账号资料', desc: '维护联系方式与企业资质信息', path: '/my/profile', icon: 'Setting' }
  ]
  if (userStore.canPublish) {
    list.unshift({
      label: '发布新资产', desc: '企业账号可发布出售、招商或法拍', path: '/my/listings', icon: 'Plus'
    })
  }
  return list
})

/** 消息类型配色 */
const MSG_META: Record<string, { label: string; type: string }> = {
  SYSTEM: { label: '系统', type: 'info' },
  LEAD: { label: '意向', type: 'primary' },
  AUCTION: { label: '法拍', type: 'danger' },
  ENTERPRISE: { label: '企业', type: 'warning' },
  IDENTITY: { label: '实名', type: 'success' }
}

// 只取当前用户自己的消息：不同角色看到的消息互不相同
fetchMyMessages(userStore.user?.id ?? 0).then((rows) => { messages.value = rows.slice(0, 4) })
// 近期意向：只取「我」提交的（原来调的是后台全员线索接口，显示的是种子/别人的数据）
// 同一资产可能提交多次：这里按资产去重，只显示最近一次，避免"一套房出现多行"
fetchMyLeads(userStore.user?.id).then((rows) => {
  const seen = new Set<number>()
  recentLeads.value = [...rows]
    .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
    .filter((l) => (seen.has(l.listingId) ? false : (seen.add(l.listingId), true)))
    .slice(0, 4)
})

defineExpose({ refresh })
</script>

<template>
  <div class="center">
    <!-- 管理员：个人中心只保留账号与消息 -->
    <div v-if="isAdmin" class="ap-card admin-card">
      <div class="admin-text">
        <h3>管理员账号</h3>
        <p>{{ userStore.displayName }}（{{ userStore.roleLabel }}）· 个人中心只保留账号资料与系统消息；审核、资产、线索等操作请前往运营后台。</p>
      </div>
      <el-button type="primary" @click="router.push('/admin/dashboard')">进入运营后台</el-button>
    </div>

    <!-- 概览数据 -->
    <div v-if="!isAdmin" class="stat-grid">
      <div
        v-for="c in statCards"
        :key="c.label"
        class="ap-card stat"
        @click="router.push(c.path)"
      >
        <div class="stat-label">{{ c.label }}</div>
        <div class="stat-value" :style="{ color: c.color }">
          {{ c.value }}<span class="unit">{{ c.unit }}</span>
        </div>
        <div v-if="c.sub" class="stat-sub">{{ c.sub }}</div>
      </div>
      <div
        v-for="c in (userStore.isEnterprise ? publishCards : [])"
        :key="c.label"
        class="ap-card stat"
        @click="router.push(c.path)"
      >
        <div class="stat-label">{{ c.label }}</div>
        <div class="stat-value" style="color: #059669">
          {{ c.value }}<span class="unit">{{ c.unit }}</span>
        </div>
      </div>
    </div>

    <div class="cols">
      <!-- 快捷入口 -->
      <div class="ap-card">
        <h3 class="block-title">快捷入口</h3>
        <div
          v-for="s in shortcuts"
          :key="s.path"
          class="shortcut"
          @click="router.push(s.path)"
        >
          <div class="shortcut-icon"><el-icon><component :is="s.icon" /></el-icon></div>
          <div class="shortcut-text">
            <b>{{ s.label }}</b>
            <p>{{ s.desc }}</p>
          </div>
          <el-icon class="arrow"><ArrowRight /></el-icon>
        </div>
      </div>

      <!-- 最新消息 -->
      <div class="ap-card">
        <div class="block-head">
          <h3 class="block-title">最新消息</h3>
          <el-button text type="primary" size="small" @click="router.push('/my/messages')">
            查看全部
          </el-button>
        </div>
        <EmptyState v-if="!messages.length" title="暂无消息" icon="inbox" compact />
        <div
          v-for="m in messages"
          :key="m.id"
          class="msg"
          :class="{ unread: !m.read }"
          @click="router.push(m.link || '/my/messages')"
        >
          <el-tag size="small" :type="MSG_META[m.type]?.type as never" effect="plain">
            {{ MSG_META[m.type]?.label }}
          </el-tag>
          <div class="msg-text">
            <b>{{ m.title }}</b>
            <p>{{ m.content }}</p>
            <span class="msg-time">{{ m.createdAt }}</span>
          </div>
        </div>
      </div>
    </div>

    <!-- 近期意向（仅普通用户 / 企业用户） -->
    <div v-if="!isAdmin" class="ap-card">
      <div class="block-head">
        <h3 class="block-title">近期意向</h3>
        <el-button text type="primary" size="small" @click="router.push('/my/leads')">
          查看全部
        </el-button>
      </div>
      <el-table :data="recentLeads" stripe class="ap-table" style="width: 100%">
        <el-table-column prop="leadNo" label="线索编号" width="160" />
        <el-table-column label="资产" min-width="220">
          <template #default="{ row }">{{ row.listingTitle }}</template>
        </el-table-column>
        <el-table-column label="意向类型" width="100">
          <template #default="{ row }">{{ LEAD_TYPE_LABELS[row.leadType as keyof typeof LEAD_TYPE_LABELS] }}</template>
        </el-table-column>
        <el-table-column label="状态" width="92" align="center">
          <template #default="{ row }">
            <el-tag :type="LEAD_STATUS_TAG[row.status as keyof typeof LEAD_STATUS_TAG] as never" size="small">
              {{ LEAD_STATUS_LABELS[row.status as keyof typeof LEAD_STATUS_LABELS] }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="提交时间" width="165" />
      
        <template #empty>
          <EmptyState title="还没有提交过意向" hint="在资产大厅看到感兴趣的资产，可以随时提交意向" compact />
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.center {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.admin-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.admin-text h3 {
  margin: 0 0 6px;
  font-size: 16px;
}

.admin-text p {
  margin: 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.7;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 14px;
}

.stat {
  cursor: pointer;
  transition: box-shadow 0.15s, transform 0.15s;
}

.stat:hover {
  transform: translateY(-2px);
  box-shadow: 0 6px 16px rgba(29, 78, 216, 0.12);
}

.stat-label {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.stat-value {
  font-size: 26px;
  font-weight: 700;
  margin-top: 8px;
}

.unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--ap-text-secondary);
  margin-left: 4px;
}

.stat-sub {
  margin-top: 4px;
  font-size: 12px;
  color: #9ca3af;
}

.cols {
  display: grid;
  grid-template-columns: 1fr 1.2fr;
  gap: 16px;
}

.block-title {
  margin: 0 0 14px;
  font-size: 15px;
}

.block-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.block-head .block-title {
  margin-bottom: 14px;
}

.shortcut {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 11px 10px;
  border-radius: var(--ap-radius);
  cursor: pointer;
  transition: background 0.15s;
}

.shortcut:hover {
  background: var(--ap-bg);
}

.shortcut-icon {
  width: 34px;
  height: 34px;
  border-radius: var(--ap-radius);
  background: #eff6ff;
  color: var(--ap-primary);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.shortcut-text b {
  font-size: 14px;
}

.shortcut-text p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.arrow {
  margin-left: auto;
  color: #cbd5e1;
}

.msg {
  display: flex;
  gap: 10px;
  padding: 11px 10px;
  border-radius: var(--ap-radius);
  cursor: pointer;
  border-bottom: 1px dashed var(--ap-border);
}

.msg:last-child {
  border-bottom: none;
}

.msg:hover {
  background: var(--ap-bg);
}

.msg.unread b::after {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #dc2626;
  margin-left: 6px;
  vertical-align: middle;
}

.msg-text b {
  font-size: 13.5px;
}

.msg-text p {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.msg-time {
  font-size: 11px;
  color: #b6bec9;
}

@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, 1fr);
  }
  .cols {
    grid-template-columns: 1fr;
  }
}
</style>

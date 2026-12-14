<script setup lang="ts">
/**
 * 后台工作台：核心指标 + 线索分布 + 最新线索
 */
import { ref, onMounted, computed } from 'vue'
import { useRouter } from 'vue-router'
import {
  fetchDashboard, LEAD_STATUS_LABELS, LEAD_STATUS_TAG,
  LEAD_TYPE_LABELS, type LeadVO
} from '@/api'
import TypeTag from '@/components/TypeTag.vue'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const loading = ref(true)

const data = ref({
  assetOnline: 0, assetDraft: 0, assetTotal: 0, assetPendingReview: 0, assetDeleted: 0,
  userPendingVerify: 0, entPendingVerify: 0, bannedCount: 0, cancelPendingCount: 0, unbanPendingCount: 0,
  leadTotal: 0, leadNew: 0, leadFollowing: 0, leadValid: 0, leadDeal: 0, leadInvalid: 0,
  auctionSignup: 0, convertRate: 0, totalArea: 0,
  recentLeads: [] as LeadVO[]
})

/** 顶部指标卡 */
const cards = computed(() => [
  { label: '在线资产', value: data.value.assetOnline, unit: '个', hint: `草稿 ${data.value.assetDraft} 个`, color: '#1d4ed8' },
  { label: '资产总面积', value: data.value.totalArea.toLocaleString(), unit: '㎡', hint: '已发布资产合计', color: '#0891b2' },
  { label: '意向线索总数', value: data.value.leadTotal, unit: '条', hint: `待跟进 ${data.value.leadNew} 条`, color: '#c2410c' },
  { label: '成交转化率', value: data.value.convertRate, unit: '%', hint: `已成交 ${data.value.leadDeal} 条`, color: '#059669' }
])

/** 线索状态分布（用于条形展示） */
const statusBars = computed(() => {
  const rows = [
    { key: 'NEW', label: '新线索', value: data.value.leadNew, color: '#dc2626' },
    { key: 'FOLLOWING', label: '跟进中', value: data.value.leadFollowing, color: '#d97706' },
    { key: 'VALID', label: '有效', value: data.value.leadValid, color: '#2563eb' },
    { key: 'DEAL', label: '已成交', value: data.value.leadDeal, color: '#059669' },
    { key: 'INVALID', label: '无效', value: data.value.leadInvalid, color: '#9ca3af' }
  ]
  const max = Math.max(1, ...rows.map((r) => r.value))
  return rows.map((r) => ({ ...r, percent: Math.round((r.value / max) * 100) }))
})

/** 待办事项 */
const todos = computed(() => [
  {
    label: '待审核的资产',
    count: data.value.assetPendingReview,
    path: '/admin/reviews?tab=asset',
    tip: '审核中心 → 资产上架'
  },
  {
    label: '待实名审核的用户',
    count: data.value.userPendingVerify,
    path: '/admin/reviews?tab=identity',
    tip: '审核中心 → 实名认证'
  },
  {
    label: '待资质审核的企业',
    count: data.value.entPendingVerify,
    path: '/admin/reviews?tab=enterprise',
    tip: '审核中心 → 企业资质'
  },
  {
    label: '待确认的注销申请',
    count: data.value.cancelPendingCount,
    // 带筛选参数，点进去直接看到待确认的账号
    path: '/admin/users?cancel=pending',
    tip: '用户 / 企业自助申请，确认后注销'
  },
  {
    label: '待复核的解封申请',
    count: data.value.unbanPendingCount,
    path: '/admin/users?unban=pending',
    tip: '运营管理员发起，超管复核'
  },
  { label: '待跟进的新线索', count: data.value.leadNew, path: '/admin/leads', tip: '建议 24 小时内首次联系' },
  { label: '草稿状态的发布', count: data.value.assetDraft, path: '/admin/listings', tip: '完善信息后可上架' },
  {
    label: '回收站中的资产',
    count: data.value.assetDeleted,
    path: '/admin/listings',
    tip: '可恢复或彻底删除'
  }
])

/** 表格插槽行类型为 Element Plus 的 DefaultRow，统一在此断言为业务类型 */
function asLead(row: unknown): LeadVO {
  return row as LeadVO
}
function leadTypeText(row: unknown): string {
  const r = asLead(row)
  return LEAD_TYPE_LABELS[r.leadType] || r.leadType
}
function leadStatusText(row: unknown): string {
  const r = asLead(row)
  return LEAD_STATUS_LABELS[r.status] || r.status
}
function leadStatusTag(row: unknown): string {
  return LEAD_STATUS_TAG[asLead(row).status] || 'info'
}

onMounted(async () => {
  try {
    data.value = await fetchDashboard()
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div v-loading="loading" class="dashboard">
    <h2 class="ap-page-title ap-page-head">工作台</h2>

    <!-- 指标卡 -->
    <el-row :gutter="16">
      <el-col v-for="c in cards" :key="c.label" :xs="24" :sm="12" :md="6">
        <div class="ap-card stat ap-stat-card">
          <div class="stat-label">{{ c.label }}</div>
          <div class="stat-value" :style="{ color: c.color }">
            {{ c.value }}<span class="stat-unit">{{ c.unit }}</span>
          </div>
          <div class="stat-hint">{{ c.hint }}</div>
        </div>
      </el-col>
    </el-row>

    <el-row :gutter="16">
      <!-- 线索分布 -->
      <el-col :xs="24" :md="12">
        <div class="ap-card block">
          <h3>线索状态分布</h3>
          <div v-for="b in statusBars" :key="b.key" class="bar-row">
            <span class="bar-label">{{ b.label }}</span>
            <div class="bar-track">
              <div class="bar-fill" :style="{ width: b.percent + '%', background: b.color }" />
            </div>
            <span class="bar-value">{{ b.value }}</span>
          </div>
        </div>
      </el-col>

      <!-- 待办 -->
      <el-col :xs="24" :md="12">
        <div class="ap-card block">
          <h3>待办事项</h3>
          <div
            v-for="t in todos"
            :key="t.label"
            class="todo-row"
            @click="router.push(t.path)"
          >
            <div>
              <div class="todo-label">{{ t.label }}</div>
              <div class="todo-tip">{{ t.tip }}</div>
            </div>
            <div class="todo-right">
              <span class="todo-count" :class="{ zero: t.count === 0 }">{{ t.count }}</span>
              <el-icon><ArrowRight /></el-icon>
            </div>
          </div>
        </div>
      </el-col>
    </el-row>

    <!-- 最新线索 -->
    <div class="ap-card block">
      <div class="block-head">
        <h3>最新线索</h3>
        <el-button text type="primary" @click="router.push('/admin/leads')">查看全部 →</el-button>
      </div>

      <el-table :data="data.recentLeads" stripe class="ap-table">
        <el-table-column prop="leadNo" label="线索编号" width="170" />
        <el-table-column label="资产" min-width="260">
          <template #default="{ row }">
            <div class="cell-asset">
              <TypeTag :type="row.publishType" size="small" />
              <span class="cell-title">{{ row.listingTitle }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">{{ leadTypeText(row) }}</template>
        </el-table-column>
        <el-table-column label="联系人" width="150">
          <template #default="{ row }">
            {{ row.contactName }}<br />
            <span class="cell-sub">{{ row.contactPhone }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="leadStatusTag(row) as never" size="small">
              {{ leadStatusText(row) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="提交时间" width="170" />
        <el-table-column label="操作" width="90">
          <template #default>
            <el-button text type="primary" size="small" @click="router.push('/admin/leads')">
              处理
            </el-button>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.dashboard {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.stat {
  margin-bottom: 16px;
}

.stat-label {
  color: var(--ap-text-secondary);
  font-size: 13px;
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  margin: 8px 0 4px;
}

.stat-unit {
  font-size: 13px;
  font-weight: 400;
  margin-left: 4px;
  color: var(--ap-text-secondary);
}

.stat-hint {
  font-size: 12px;
  color: #9ca3af;
}

.block {
  margin-bottom: 16px;
}

.block h3 {
  margin: 0 0 16px;
  font-size: 16px;
}

.block-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.block-head h3 {
  margin: 0 0 16px;
}

.bar-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.bar-label {
  width: 60px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.bar-track {
  flex: 1;
  height: 14px;
  background: #f1f5f9;
  border-radius: 7px;
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  border-radius: 7px;
  transition: width 0.4s;
}

.bar-value {
  width: 32px;
  text-align: right;
  font-size: 13px;
  font-weight: 600;
}

.todo-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px;
  border-radius: var(--ap-radius);
  cursor: pointer;
  transition: background 0.15s;
}

.todo-row:hover {
  background: var(--ap-bg);
}

.todo-label {
  font-size: 14px;
}

.todo-tip {
  font-size: 12px;
  color: #9ca3af;
  margin-top: 2px;
}

.todo-right {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #9ca3af;
}

.todo-count {
  font-size: 20px;
  font-weight: 700;
  color: #c2410c;
}

.todo-count.zero {
  color: #cbd5e1;
}

.cell-asset {
  display: flex;
  align-items: center;
  gap: 8px;
}

.cell-title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}
</style>

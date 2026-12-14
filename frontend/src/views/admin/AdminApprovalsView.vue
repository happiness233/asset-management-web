<script setup lang="ts">
/**
 * 系统管理 → 敏感操作复核
 *
 * 为什么不放在「管理员」页的弹窗里：
 *   · 复核是跨对象的治理队列（删超管、停用超管、重置密码、清空数据），
 *     不只是账号问题——放账号页会把「待办」藏进一个需要先想起去点的弹窗；
 *   · 复核人需要独立查看「谁、对谁、做了什么、为什么」，还要能筛选历史；
 *   · 顶栏铃铛、协同消息、审计日志都指向同一个页面，入口才收敛。
 *
 * 删除治理口径（与本页提示一致）：
 *   · 业务数据（资产 / 线索 / 委托 / 法拍场次）→ 软删除 + 回收站，模块权限即可操作；
 *   · 账号、超管、清空数据 → 本页双人复核；
 *   · 审计日志 → 任何角色都不能删除，只能导出归档。
 */
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchApprovals, reviewApproval, cancelApproval,
  type ApprovalView
} from '@/api'
import { useUserStore } from '@/stores/user'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'

const userStore = useUserStore()

const loading = ref(false)
const rows = ref<ApprovalView[]>([])
const status = ref<'ALL' | 'PENDING' | 'EXECUTED' | 'REJECTED' | 'EXPIRED'>('PENDING')

const STATUS_META: Record<string, { label: string; type: string }> = {
  PENDING: { label: '待复核', type: 'warning' },
  APPROVED: { label: '已批准', type: 'success' },
  EXECUTED: { label: '已执行', type: 'success' },
  REJECTED: { label: '未通过', type: 'danger' },
  EXPIRED: { label: '已过期', type: 'info' }
}

const counts = computed(() => ({
  pending: rows.value.filter((r) => r.status === 'PENDING').length,
  executed: rows.value.filter((r) => r.status === 'EXECUTED').length,
  rejected: rows.value.filter((r) => r.status === 'REJECTED').length,
  expired: rows.value.filter((r) => r.status === 'EXPIRED').length
}))

const shown = computed(() =>
  status.value === 'ALL' ? rows.value : rows.value.filter((r) => r.status === status.value)
)

async function load() {
  loading.value = true
  try {
    rows.value = await fetchApprovals()
  } finally {
    loading.value = false
  }
}

onMounted(load)

async function onReview(row: ApprovalView, approve: boolean) {
  let remark = ''
  if (!approve) {
    try {
      const res = await ElMessageBox.prompt('请填写驳回原因', '驳回复核', {
        type: 'warning',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写原因')
      })
      remark = res.value
    } catch {
      return
    }
  } else {
    try {
      await ElMessageBox.confirm(
        `确认批准「${row.summary}」？批准后将立即执行，且会写入审计日志。`,
        '批准复核',
        { type: 'warning', confirmButtonText: '批准并执行' }
      )
    } catch {
      return
    }
  }
  try {
    await reviewApproval(row.id, approve, remark)
    ElMessage.success(approve ? '已批准并执行' : '已驳回')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '复核失败')
    await load()
  }
}

async function onCancel(row: ApprovalView) {
  try {
    await cancelApproval(row.id)
    ElMessage.success('已撤回')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '撤回失败')
  }
}

function canWithdraw(row: ApprovalView): boolean {
  return row.status === 'PENDING' && row.requestedById === userStore.user?.id
}

/** el-table 行类型收窄 */
function asApproval(row: unknown): ApprovalView {
  return row as ApprovalView
}
</script>

<template>
  <div class="approvals">
    <div class="ap-card">
      <PageHeader
        embedded
        title="敏感操作复核"
        desc="删除 / 停用超级管理员、重置他人密码、清空业务数据，需第二人复核后才执行；发起人不能自批，30 分钟未处理自动过期。"
      >
        <template #actions>
          <el-button @click="load">刷新</el-button>
        </template>
      </PageHeader>

      <div class="stat-row">
        <div class="stat-item">
          <span class="stat-label">待复核</span>
          <b class="warn">{{ counts.pending }}</b>
        </div>
        <div class="stat-item">
          <span class="stat-label">已执行</span>
          <b>{{ counts.executed }}</b>
        </div>
        <div class="stat-item">
          <span class="stat-label">未通过</span>
          <b>{{ counts.rejected }}</b>
        </div>
        <div class="stat-item">
          <span class="stat-label">已过期</span>
          <b>{{ counts.expired }}</b>
        </div>
      </div>

      <el-alert type="info" :closable="false" show-icon class="policy">
        <template #title>删除治理口径</template>
        <template #default>
          业务数据（资产、线索、委托、法拍场次）删除后进回收站，模块权限即可操作、可恢复；
          账号删除与清空数据必须在这里复核；<b>审计日志任何角色都不能删除</b>，只能导出归档。
        </template>
      </el-alert>

      <div class="filter-row">
        <el-radio-group v-model="status" size="small">
          <el-radio-button value="PENDING">待复核 {{ counts.pending }}</el-radio-button>
          <el-radio-button value="ALL">全部 {{ rows.length }}</el-radio-button>
          <el-radio-button value="EXECUTED">已执行</el-radio-button>
          <el-radio-button value="REJECTED">未通过</el-radio-button>
          <el-radio-button value="EXPIRED">已过期</el-radio-button>
        </el-radio-group>
      </div>

      <el-table v-loading="loading" :data="shown" stripe class="ap-table" style="width: 100%">
        <el-table-column label="发起时间" width="165">
          <template #default="{ row }">{{ row.requestedAt }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150">
          <template #default="{ row }">{{ row.actionLabel }}</template>
        </el-table-column>
        <el-table-column prop="targetName" label="对象" width="160" show-overflow-tooltip />
        <el-table-column prop="summary" label="说明" min-width="240" show-overflow-tooltip />
        <el-table-column prop="requestedBy" label="发起人" width="120" />
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="STATUS_META[row.status]?.type as never" size="small">
              {{ STATUS_META[row.status]?.label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="复核结果" min-width="200">
          <template #default="{ row }">
            <span class="cell-sub">
              {{ row.reviewedBy ? row.reviewedBy + '：' : '' }}{{ row.result || row.remark || '—' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING' && row.canReview">
              <el-button text type="success" size="small" @click="onReview(asApproval(row), true)">批准</el-button>
              <el-button text type="danger" size="small" @click="onReview(asApproval(row), false)">驳回</el-button>
            </template>
            <el-button
              v-else-if="canWithdraw(asApproval(row))"
              text
              size="small"
              @click="onCancel(asApproval(row))"
            >撤回</el-button>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="当前没有需要处理的复核" hint="有待复核的操作时会显示在这里" icon="inbox" compact />
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}

.stat-row {
  display: flex;
  gap: 28px;
  padding: 10px 0 14px;
}

.stat-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.stat-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.stat-item b {
  font-size: 22px;
  color: var(--ap-text);
}

.stat-item b.warn {
  color: #d97706;
}

.policy {
  margin-bottom: 12px;
  align-items: flex-start;
}

.filter-row {
  margin-bottom: 12px;
}
</style>

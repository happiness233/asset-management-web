<script setup lang="ts">
/**
 * 审核中心：企业资质 / 实名认证 / 资产上架 / 委托审核 四类待审统一入口
 *
 * 为什么单独做一页：
 *  - 资产审核本来就有独立页，实名/资质却埋在「用户管理/企业管理」的操作列里，
 *    运营要记「哪个在哪儿」，且点进去没有数量感知，容易漏审；
 *  - 审核是"待办型"工作：先看有多少、谁等得最久，再看材料做判断。
 *    列表页保留「审核」按钮用于"从某个人/企业切入"，审核中心负责"从待办切入"。
 */
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  fetchReviewQueue, fetchReviewCounts, fetchEnterpriseApplications, onMockDataChange,
  type ReviewQueueRow, type ReviewQueueType, type EnterpriseApplication
} from '@/api'
import PageHeader from '@/components/PageHeader.vue'
import AdminReviewDrawer from './components/AdminReviewDrawer.vue'
import AdminAssetReviewView from './AdminAssetReviewView.vue'
import AdminConsignmentPanel from './components/AdminConsignmentPanel.vue'
import EmptyState from '@/components/EmptyState.vue'

const route = useRoute()

const tab = ref<ReviewQueueType | 'consignment'>('enterprise')
const loading = ref(true)
const queues = ref<Record<ReviewQueueType, ReviewQueueRow[]>>({
  identity: [], enterprise: [], asset: []
})
const counts = ref({ identity: 0, enterprise: 0, asset: 0, consignment: 0, total: 0 })
const headerStats = computed(() => [
  { label: '企业资质', value: counts.value.enterprise },
  { label: '实名认证', value: counts.value.identity },
  { label: '资产上架', value: counts.value.asset },
  { label: '委托审核', value: counts.value.consignment }
])

/** 审核抽屉（企业资质 / 实名认证） */
const drawerVisible = ref(false)
const drawerType = ref<'enterprise' | 'identity'>('enterprise')
const drawerId = ref(0)

const TABS: { key: ReviewQueueType | 'consignment'; label: string; tip: string }[] = [
  { key: 'enterprise', label: '企业资质', tip: '营业执照、信用代码、授权委托书' },
  { key: 'identity', label: '实名认证', tip: '身份证人像面与姓名/号码一致性' },
  { key: 'asset', label: '资产上架', tip: '企业自主发布，审核通过后才上架' },
  { key: 'consignment', label: '委托审核', tip: '个人委托平台处置，核验权属与授权' }
]

const rows = computed(() => tab.value === 'consignment' ? [] : queues.value[tab.value])
const currentTip = computed(() => TABS.find((t) => t.key === tab.value)?.tip || '')

async function load() {
  loading.value = true
  try {
    const [identity, enterprise, asset, c] = await Promise.all([
      fetchReviewQueue('identity'),
      fetchReviewQueue('enterprise'),
      fetchReviewQueue('asset'),
      fetchReviewCounts()
    ])
    queues.value = { identity, enterprise, asset }
    counts.value = c
  } finally {
    loading.value = false
  }
}

/** 在本页直接打开审核抽屉（不再跳去用户/企业列表，避免丢掉待办上下文） */
function goReview(input: unknown) {
  const row = input as ReviewQueueRow
  if (row.type === 'asset') return
  drawerType.value = row.type
  drawerId.value = row.id
  drawerVisible.value = true
}

/** 抽屉审核完成：刷新队列与角标 */
function onReviewDone() {
  void load()
}

/** 企业资质状态文案：后端状态是字符串，未知值必须兜底（否则整棵表格 patch 会中断） */
const APP_STATUS_META: Record<string, { label: string; type: string }> = {
  NONE: { label: '未提交', type: 'info' },
  PENDING: { label: '待审核', type: 'warning' },
  APPROVED: { label: '已通过', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' }
}
function appStatusMeta(status: string) {
  return APP_STATUS_META[status] ?? { label: status || '未知', type: 'info' }
}

/** 全部申请记录（含已通过 / 已驳回）：待办队列之外，运营还要能查历史 */
const appVisible = ref(false)
const appLoading = ref(false)
const applications = ref<EnterpriseApplication[]>([])
const appPage = ref(1)
const appSize = ref(10)
const appTotal = ref(0)

async function loadApplications() {
  appLoading.value = true
  try {
    const page = await fetchEnterpriseApplications({ page: appPage.value, size: appSize.value })
    applications.value = page.list
    appTotal.value = page.total
  } catch (e) {
    ElMessage.error((e as Error).message || '加载申请记录失败')
  } finally {
    appLoading.value = false
  }
}

async function openApplications() {
  appVisible.value = true
  appPage.value = 1
  await loadApplications()
}

function onAppSizeChange() {
  appPage.value = 1
  void loadApplications()
}

/** 从历史记录里直接打开待审企业的审核抽屉 */
function reviewFromHistory(row: EnterpriseApplication) {
  if (row.status !== 'PENDING') return
  appVisible.value = false
  drawerType.value = 'enterprise'
  drawerId.value = row.id
  drawerVisible.value = true
}

function waitLabel(hours: number) {
  if (hours < 1) return '刚刚'
  if (hours < 24) return `${hours} 小时`
  return `${Math.floor(hours / 24)} 天`
}

function waitType(hours: number) {
  if (hours >= 48) return 'danger'
  if (hours >= 24) return 'warning'
  return 'info'
}

function syncTabFromQuery() {
  const q = String(route.query.tab || '')
  if (q === 'identity' || q === 'enterprise' || q === 'asset' || q === 'consignment') tab.value = q
}

let stop: (() => void) | null = null
onMounted(() => {
  // 工作台待办深链：/admin/reviews?tab=identity|enterprise|asset|consignment
  syncTabFromQuery()
  void load()
  stop = onMockDataChange(() => { void load() })
})
// 已在审核中心时再点工作台待办只会改 query、不会重新挂载，需同步切 Tab
watch(() => route.query.tab, syncTabFromQuery)
onUnmounted(() => { stop?.() })
</script>

<template>
  <div class="review-center">
    <PageHeader
      title="审核中心"
      desc="四类待审统一入口；按等待时长排序，等得最久的排在最上面"
      :stats="headerStats"
    />

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane v-for="t in TABS" :key="t.key" :name="t.key">
        <template #label>
          <span class="tab-label">
            {{ t.label }}
            <span v-if="counts[t.key]" class="tab-count">
              {{ counts[t.key] > 99 ? '99+' : counts[t.key] }}
            </span>
          </span>
        </template>
      </el-tab-pane>
    </el-tabs>

    <!-- 资产上架：直接复用原「资产审核」面板（待审/已通过/已驳回 + 材料抽屉），不再单开页面 -->
    <div v-if="tab === 'asset'" class="ap-card embedded-card">
      <AdminAssetReviewView />
    </div>

    <div v-else-if="tab === 'consignment'" class="ap-card embedded-card">
      <AdminConsignmentPanel />
    </div>

    <div v-else class="ap-card">
      <div class="queue-head">
        <span class="tip">{{ currentTip }}</span>
        <div class="queue-actions">
          <el-button v-if="tab === 'enterprise'" size="small" @click="openApplications">
            全部申请记录
          </el-button>
          <span class="count">待处理 {{ rows.length }} 项</span>
        </div>
      </div>

      <el-table v-if="loading || rows.length" v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="审核对象" min-width="240">
          <template #default="{ row }">
            <div class="obj-title">{{ row.title }}</div>
            <div class="obj-sub">
              {{ row.subtitle }}
              <el-tag v-if="row.extra" size="small" type="warning" effect="plain" class="extra">
                {{ row.extra }}
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="submittedAt" label="提交时间" width="170">
          <template #default="{ row }">{{ row.submittedAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="已等待" width="110" align="center">
          <template #default="{ row }">
            <el-tag :type="waitType(row.waitHours) as never" size="small" effect="plain">
              {{ waitLabel(row.waitHours) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" align="center">
          <template #default="{ row }">
            <el-button type="primary" size="small" @click="goReview(row)">审核</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState
            :title="`暂无待审核的${TABS.find((t) => t.key === tab)?.label || ''}`"
            hint="新的申请提交后会显示在这里"
            icon="inbox"
            compact
          />
        </template>
      </el-table>
    </div>

    <!-- 企业资质申请记录（含历史） -->
    <el-dialog v-model="appVisible" title="企业资质申请记录" width="960px" align-center class="ap-modal">
      <p class="sub ap-page-sub" style="margin: 0 0 12px">
        含待审核 / 已通过 / 已驳回；列表只给脱敏信息，营业执照与授权书须打开审核抽屉查看。
      </p>
      <el-table
        v-loading="appLoading"
        :data="applications"
        stripe
        size="small"
        class="ap-table"
        max-height="440"
      >
        <el-table-column label="企业" min-width="180">
          <template #default="{ row }">
            <div class="obj-title">{{ (row as EnterpriseApplication).company }}</div>
            <div class="obj-sub">@{{ (row as EnterpriseApplication).username }}</div>
          </template>
        </el-table-column>
        <el-table-column label="信用代码" width="170">
          <template #default="{ row }">{{ (row as EnterpriseApplication).creditCode || '—' }}</template>
        </el-table-column>
        <el-table-column label="联系人" width="150">
          <template #default="{ row }">
            {{ (row as EnterpriseApplication).contactName || '—' }}
            <span class="obj-sub">{{ (row as EnterpriseApplication).phone }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="appStatusMeta((row as EnterpriseApplication).status).type as never" size="small" effect="plain">
              {{ appStatusMeta((row as EnterpriseApplication).status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="160">
          <template #default="{ row }">{{ (row as EnterpriseApplication).appliedAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="材料" width="80" align="center">
          <template #default="{ row }">
            <el-tag :type="(row as EnterpriseApplication).materialsComplete ? 'success' : 'warning'" size="small" effect="plain">
              {{ (row as EnterpriseApplication).materialsComplete ? '齐备' : '待补' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="驳回原因" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ (row as EnterpriseApplication).rejectReason || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="84" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="(row as EnterpriseApplication).status === 'PENDING'"
              type="primary"
              size="small"
              @click="reviewFromHistory(row as EnterpriseApplication)"
            >审核</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无企业资质申请记录" :image-size="70" />
        </template>
      </el-table>
      <el-pagination
        v-model:current-page="appPage"
        v-model:page-size="appSize"
        :total="appTotal"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        class="app-pager"
        @current-change="loadApplications"
        @size-change="onAppSizeChange"
      />
      <template #footer>
        <el-button @click="appVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <AdminReviewDrawer
      v-model="drawerVisible"
      :type="drawerType"
      :account-id="drawerId"
      @done="onReviewDone"
    />
  </div>
</template>

<style scoped>
.embedded-card {
  padding: 8px 16px 16px;
}

.queue-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.app-pager {
  margin-top: 12px;
  justify-content: flex-end;
}

/* 内嵌的资产审核面板：隐藏它自己的页头，避免与审核中心标题重复 */
:deep(.embedded-card .asset-review .page-head) {
  display: none;
}

.review-center {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}

.sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.head-stats {
  display: flex;
  gap: 18px;
}

.stat {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.stat b {
  font-size: 20px;
  color: var(--ap-text);
  margin-right: 4px;
}

.tabs {
  margin-bottom: -6px;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

/* 角标与文字同行居中，不用绝对定位的 el-badge（会飘到右下角） */
.tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #f59e0b;
  color: #fff;
  font-size: 11px;
  line-height: 1;
  box-sizing: border-box;
}

.queue-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.count {
  color: var(--ap-text);
  font-weight: 600;
}

.obj-title {
  font-weight: 600;
  font-size: 14px;
}

.obj-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
  margin-top: 4px;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
</style>

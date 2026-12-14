<script setup lang="ts">
/**
 * 我发布的资产（企业用户）
 * - 只有企业资质认证通过后才能发布
 * - 企业发布的资产需平台审核通过后才上架（防止发布不实信息）
 */
import { ref, computed, inject } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchMyListings, changeListingStatus, submitListingForReview, withdrawReview,
  formatPrice, CATEGORY_LABELS,
  type ListingVO, type AssetCategory
} from '@/api'
import { useUserStore } from '@/stores/user'
import TypeTag from '@/components/TypeTag.vue'
import ListingPublishDialog from '@/components/ListingPublishDialog.vue'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock } from '@/utils/features'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const userStore = useUserStore()
const refresh = inject<() => void>('ucRefresh')

/** 「发布新资产」开关：只停新建，已有资产仍可编辑 / 上下架 */
const createLock = computed(() => featureLock('ENTERPRISE_PUBLISH_APPLY'))

const loading = ref(true)
const rows = ref<ListingVO[]>([])
const dialogVisible = ref(false)
const editing = ref<ListingVO | null>(null)

const canPublish = computed(() => userStore.canPublish)

/** 统计 */
const stats = computed(() => ({
  total: rows.value.length,
  pending: rows.value.filter((r) => r.status === 'PENDING_REVIEW').length,
  online: rows.value.filter((r) => r.status === 'PUBLISHED').length,
  rejected: rows.value.filter((r) => r.status === 'REJECTED').length
}))

/** 驳回原因统一并入资产列，页面只保留一条汇总提示 */
const rejectedRows = computed(() =>
  rows.value.filter((r) => r.status === 'REJECTED' && r.reviewRemark)
)

/** 权限提示：按企业资质状态给出不同文案 */
const permissionTip = computed(() => {
  if (canPublish.value) {
    return {
      type: 'success' as const,
      title: '发布权限已开通（发布需平台审核）',
      text: '你可以提交出售与招商信息。提交后进入平台审核，审核通过才会在前台展示。'
    }
  }
  switch (userStore.enterpriseStatus) {
    case 'PENDING':
      return {
        type: 'warning' as const,
        title: '企业资质审核中，暂时无法发布',
        text: '平台正在审核你的企业资质（营业执照、授权书等），通常 1 个工作日内完成。审核通过后即可发布出售 / 招商信息。'
      }
    case 'REJECTED':
      return {
        type: 'error' as const,
        title: '企业资质未通过审核',
        text: `原因：${userStore.user?.rejectReason || '资质材料不符合要求'}。请补充材料后联系平台业务对接人重新提交。`
      }
    default:
      return {
        type: 'info' as const,
        title: '当前账号无发布权限',
        text: '发布出售 / 招商信息需要企业用户身份，且需通过资质审核。请联系平台业务对接人获取邀请码。'
      }
  }
})

async function load() {
  loading.value = true
  try {
    rows.value = await fetchMyListings(userStore.user?.id ?? 0)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  if (!canPublish.value) {
    ElMessage.warning('企业资质通过审核后才能发布资产')
    return
  }
  editing.value = null
  dialogVisible.value = true
}

function openEdit(row: ListingVO) {
  if (row.publishType === 'FORECLOSURE') {
    ElMessage.warning('法拍记录由平台依据法院委托维护，企业不可编辑；如需处理请联系平台')
    return
  }
  editing.value = row
  dialogVisible.value = true
}

/** 提交审核 */
async function onSubmitReview(row: ListingVO) {
  await ElMessageBox.confirm(
    `确定将「${row.title}」提交平台审核吗？审核通过后将自动上架。`,
    '提交审核',
    { type: 'info' }
  )
  await submitListingForReview(row.id)
  ElMessage.success('已提交审核，请等待平台处理')
  await load()
  refresh?.()
}

/** 撤回审核 */
async function onWithdraw(row: ListingVO) {
  await ElMessageBox.confirm('撤回后该资产回到草稿状态，确定撤回吗？', '撤回审核', {
    type: 'warning'
  })
  await withdrawReview(row.id)
  ElMessage.success('已撤回')
  await load()
}

/** 下架 / 关闭 */
async function onChangeStatus(row: ListingVO, status: 'PUBLISHED' | 'DRAFT' | 'CLOSED' | 'OFFLINE') {
  const text = status === 'CLOSED' ? '关闭' : status === 'PUBLISHED' ? '重新上架' : '下架'
  let reason: string | undefined
  if (status === 'OFFLINE') {
    try {
      const r = await ElMessageBox.prompt(
        '请填写下架原因，平台会记录并展示在资产状态中。',
        '下架原因',
        {
          inputPlaceholder: '例如：已另行成交 / 价格调整 / 暂时不对外展示',
          inputValidator: (v: string) => (v && v.trim() ? true : '请填写下架原因')
        }
      )
      reason = r.value
    } catch { return }
  } else {
    try {
      await ElMessageBox.confirm(`确定将「${row.title}」${text}吗？`, '操作确认', { type: 'warning' })
    } catch { return }
  }
  try {
    await changeListingStatus(row.id, status, reason)
    ElMessage.success(`${text}成功`)
    await load()
    refresh?.()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

function onSaved() {
  load()
  refresh?.()
}

/** 表格插槽行类型为 Element Plus 的 DefaultRow，统一断言为业务类型 */
function asListing(row: unknown): ListingVO {
  return row as ListingVO
}
function rowPrice(row: unknown): string {
  return formatPrice(asListing(row))
}
/** 状态展示（含待审核 / 驳回） */
function statusLabel(s: string) {
  switch (s) {
    case 'PUBLISHED': return '已上架'
    case 'PENDING_REVIEW': return '待审核'
    case 'REJECTED': return '已驳回'
    case 'DRAFT': return '草稿'
    case 'CLOSED': return '已关闭'
    case 'DEALT': return '已成交'
    case 'LOCKED': return '已锁定'
    case 'OFFLINE': return '已下架'
    default: return s
  }
}
function statusType(s: string) {
  switch (s) {
    case 'PUBLISHED': return 'success' as never
    case 'PENDING_REVIEW': return 'warning' as never
    case 'REJECTED': return 'danger' as never
    case 'DRAFT': return 'info' as never
    case 'DEALT': return 'success' as never
    case 'LOCKED': return 'warning' as never
    default: return 'info' as never
  }
}

load()
</script>

<template>
  <div class="my-listings">
    <!-- 权限提示 -->
    <el-alert
      :type="permissionTip.type"
      :closable="false"
      show-icon
      :title="permissionTip.title"
      class="tip perm-tip"
    >
      <template #default>{{ permissionTip.text }}</template>
    </el-alert>

    <FeatureBanner feature="ENTERPRISE_PUBLISH_APPLY" />

    <div class="ap-card head">
      <div>
        <h2 class="ap-page-title">我发布的资产</h2>
        <p class="sub">
          共 {{ stats.total }} 条 · 已上架 {{ stats.online }}
          <template v-if="stats.pending">· <b class="stat-pending">待审核 {{ stats.pending }}</b></template>
          <template v-if="stats.rejected">· <b class="stat-rejected">已驳回 {{ stats.rejected }}</b></template>
        </p>
      </div>
      <el-button
        type="primary"
        :disabled="!canPublish || createLock.locked"
        @click="openCreate"
      >
        {{ createLock.locked ? '新发布已暂停' : '+ 发布资产（出售 / 招商）' }}
      </el-button>
    </div>
    <div v-if="createLock.locked" class="create-lock-tip">{{ createLock.shortTip }}</div>

    <div class="ap-card">
      <el-alert
        v-if="rejectedRows.length"
        type="error"
        :closable="false"
        show-icon
        class="reject-summary"
        :title="`有 ${rejectedRows.length} 条审核未通过`"
      >
        <template #default>请按资产列中的审核意见修改后重新提交。</template>
      </el-alert>

      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="发布标题" min-width="220">
          <template #default="{ row }">
            <div class="cell-title">{{ row.title }}</div>
            <div class="cell-sub addr">{{ row.asset.assetCode }} · {{ row.asset.address }}</div>
            <div
              v-if="row.status === 'REJECTED' && row.reviewRemark"
              class="cell-sub reject"
              :title="row.reviewRemark"
            >审核意见：{{ row.reviewRemark }}</div>
            <div v-if="row.status === 'OFFLINE'" class="cell-sub offline-reason">
              下架原因：{{ row.offlineReason || '未填写' }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="形式" width="70" align="center">
          <template #default="{ row }"><TypeTag :type="row.publishType" size="small" /></template>
        </el-table-column>
        <el-table-column label="类型" width="82">
          <template #default="{ row }">{{ CATEGORY_LABELS[row.asset.category as AssetCategory] }}</template>
        </el-table-column>
        <el-table-column label="价格" width="118">
          <template #default="{ row }">{{ rowPrice(row) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="92" align="center">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <!-- 历史法拍记录：企业无发布主体资格，只能查看 / 下架 / 撤回 -->
            <template v-if="row.publishType === 'FORECLOSURE'">
              <el-button
                v-if="row.status === 'PENDING_REVIEW'"
                text type="warning" size="small"
                @click="onWithdraw(asListing(row))"
              >撤回</el-button>
              <el-button
                v-else-if="row.status === 'PUBLISHED'"
                text type="warning" size="small"
                @click="onChangeStatus(asListing(row), 'OFFLINE')"
              >下架</el-button>
              <el-button text size="small" @click="router.push(`/listings/${row.id}`)">预览</el-button>
              <span class="cell-sub">法拍由平台维护</span>
            </template>
            <!-- 待审核：可撤回；已驳回/草稿：可提交审核；已上架：可下架 -->
            <template v-else-if="row.status === 'PENDING_REVIEW'">
              <el-button text type="primary" size="small" @click="openEdit(asListing(row))">编辑</el-button>
              <el-button text type="warning" size="small" @click="onWithdraw(asListing(row))">撤回</el-button>
              <el-button text size="small" @click="router.push(`/listings/${row.id}`)">预览</el-button>
            </template>
            <template v-else-if="row.status === 'PUBLISHED'">
              <el-button text type="primary" size="small" @click="openEdit(asListing(row))">编辑</el-button>
              <el-button text type="warning" size="small" @click="onChangeStatus(asListing(row), 'OFFLINE')">下架</el-button>
              <el-button text size="small" @click="router.push(`/listings/${row.id}`)">前台</el-button>
            </template>
            <!-- 已下架：保留原因，可直接重新上架（此前已审核通过） -->
            <template v-else-if="row.status === 'OFFLINE'">
              <el-button text type="primary" size="small" @click="openEdit(asListing(row))">编辑</el-button>
              <el-button text type="success" size="small" @click="onChangeStatus(asListing(row), 'PUBLISHED')">重新上架</el-button>
              <el-button text size="small" @click="router.push(`/listings/${row.id}`)">预览</el-button>
            </template>
            <template v-else>
              <el-button text type="primary" size="small" @click="openEdit(asListing(row))">编辑</el-button>
              <el-button text type="success" size="small" @click="onSubmitReview(asListing(row))">
                {{ row.status === 'REJECTED' ? '重新提交' : '提交审核' }}
              </el-button>
              <el-button text size="small" @click="router.push(`/listings/${row.id}`)">预览</el-button>
            </template>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>

      <el-empty
        v-if="!loading && !rows.length"
        :description="canPublish ? '还没有发布过资产，点击右上角开始发布' : '暂无数据'"
        :image-size="90"
      />
    </div>

    <!-- 发布/编辑弹窗（企业发布需审核） -->
    <ListingPublishDialog
      v-model="dialogVisible"
      :listing="editing"
      :owner-account-id="userStore.user?.id"
      require-review
      exclude-foreclosure
      @saved="onSaved"
    />
  </div>
</template>

<style scoped>
.my-listings {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.tip {
  align-items: flex-start;
}

.perm-tip {
  padding: 10px 14px;
}

.tip :deep(.el-alert__content) {
  line-height: 1.6;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

/* 「发布新资产」被停用时，在按钮下方说明原因（横幅已给整体提示） */
.create-lock-tip {
  margin: -6px 0 14px;
  font-size: 12px;
  line-height: 1.7;
  color: #b45309;
}

.head .ap-page-title {
  margin: 0 0 6px;
}

.sub {
  margin: 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.stat-pending {
  color: #b45309;
}

.stat-rejected {
  color: #b91c1c;
}

.reject-summary {
  margin-bottom: 14px;
  align-items: flex-start;
}

.cell-title {
  font-weight: 500;
  line-height: 1.5;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.cell-sub.reject {
  color: #dc2626;
}
.offline-reason { color: #c2410c; }

/* 地址单独一行并省略，避免把标题挤成两行 */
.addr {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}
</style>

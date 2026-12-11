<script setup lang="ts">
/**
 * 后台：资产与发布管理
 * 功能：列表筛选、新增/编辑、上架/下架、查看前台、删除（回收站）
 *
 * 删除采用「逻辑删除」：先进回收站，可恢复或彻底删除，避免误删不可挽回。
 */
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminListings, changeListingStatus,
  deleteListing, restoreListing, purgeListing, purgeListings, fetchDeletedListings,
  batchChangeListingStatus, batchDeleteListings, purgeExpiredListings, dealListing,
  confirmLockedDeal, releaseLock,
  trashDaysLeft, TRASH_RETENTION_DAYS,
  CATEGORY_LABELS, assetRegionText, formatPrice,
  listingOwnerKind, LISTING_OWNER_LABELS, remindListingReview,
  type ListingOwnerKind,
  type ListingVO, type PublishType, type AssetCategory
} from '@/api'
import TypeTag from '@/components/TypeTag.vue'
import ListingPublishDialog from '@/components/ListingPublishDialog.vue'
import RegionCascader from '@/components/RegionCascader.vue'
import { onMockDataChange } from '@/api'
import { useUserStore } from '@/stores/user'
import { thumbOf } from '@/utils/media'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock } from '@/utils/features'
import { withReadOnly, useReadOnly } from '@/utils/readonly'

const userStore = useUserStore()
const router = useRouter()

/** 当前视图：正常列表 / 回收站 */
const viewMode = ref<'list' | 'trash'>('list')

const loading = ref(false)
const rows = ref<ListingVO[]>([])
const total = ref(0)
const trashRows = ref<ListingVO[]>([])

const query = reactive({
  keyword: '',
  publishType: '' as PublishType | '',
  category: '' as AssetCategory | '',
  provinceCode: '' as string,
  cityCode: '' as string,
  districtCode: '' as string,
  status: '' as '' | 'PUBLISHED' | 'PENDING_REVIEW' | 'REJECTED' | 'DRAFT' | 'OFFLINE' | 'CLOSED' | 'DEALT' | 'LOCKED',
  page: 1,
  size: 10
})

// ---------------- 前台详情预览 ----------------
/**
 * 前台只对外开放 PUBLISHED / LOCKED / DEALT（见 PortalListingService.PUBLIC_STATUS）。
 * 草稿 / 待审核 / 已驳回 / 已下架点进去是 404，所以卡片要按状态决定能不能点。
 */
const PORTAL_VISIBLE = new Set(['PUBLISHED', 'LOCKED', 'DEALT'])

function canPreview(row: ListingVO): boolean {
  return PORTAL_VISIBLE.has(row.status)
}

/** 新标签打开：运营看详情时不该丢掉后台的筛选与分页状态 */
function openPortalDetail(row: ListingVO) {
  if (!canPreview(row)) {
    ElMessage.info('该资产尚未在前台展示（仅已上架 / 锁定 / 已成交可查看）')
    return
  }
  window.open(`/listings/${row.id}`, '_blank', 'noopener')
}

/** 整卡可点，但按钮 / 复选框 / 链接的点击不能被劫持 */
function onCardClick(e: MouseEvent, row: ListingVO) {
  const el = e.target as HTMLElement | null
  if (el && el.closest('button, a, input, .el-checkbox, .el-switch')) return
  openPortalDetail(row)
}

const STATUS_OPTIONS = [
  { label: '已发布', value: 'PUBLISHED', type: 'success' },
  { label: '待审核', value: 'PENDING_REVIEW', type: 'warning' },
  { label: '已驳回', value: 'REJECTED', type: 'danger' },
  { label: '草稿', value: 'DRAFT', type: 'info' },
  { label: '已关闭', value: 'CLOSED', type: 'info' },
  { label: '已下架', value: 'OFFLINE', type: 'info' },
  { label: '已成交', value: 'DEALT', type: 'success' },
  { label: '已锁定', value: 'LOCKED', type: 'warning' }
] as const

function statusLabel(s: string) {
  return STATUS_OPTIONS.find((o) => o.value === s)?.label || s
}
function statusType(s: string) {
  return (STATUS_OPTIONS.find((o) => o.value === s)?.type || 'info') as never
}

async function load() {
  loading.value = true
  try {
    if (viewMode.value === 'trash') {
      // 进入回收站前先清理超期数据（真实系统由定时任务执行）
      await purgeExpiredListings()
      trashRows.value = await fetchDeletedListings()
    } else {
      const res = await fetchAdminListings({
        keyword: query.keyword || undefined,
        publishType: query.publishType || undefined,
        category: query.category || undefined,
        provinceCode: query.provinceCode || undefined,
      cityCode: query.cityCode || undefined,
      districtCode: query.districtCode || undefined,
        status: query.status || undefined,
        page: query.page,
        size: query.size
      })
      rows.value = res.list
      total.value = res.total
    }
  } finally {
    loading.value = false
  }
}

function switchView(mode: 'list' | 'trash') {
  viewMode.value = mode
  load()
}

const trashCount = computed(() => trashRows.value.length)

function onSearch() {
  query.page = 1
  load()
}

/** 三级地区筛选 */
function onRegionChange(v: { province?: string; city?: string; district?: string }) {
  query.provinceCode = v.province || ''
  query.cityCode = v.city || ''
  query.districtCode = v.district || ''
  onSearch()
}

function onReset() {
  query.keyword = ''
  query.publishType = ''
  query.category = ''
  query.provinceCode = ''
  query.cityCode = ''
  query.districtCode = ''
  query.status = ''
  query.page = 1
  load()
}

// ---------------- 功能开关（v5.94）：停用/只读时按钮锁住并说明原因 ----------------
/** 账号级只读：与功能开关各锁一道，按钮统一置灰 */
const ro = useReadOnly()
/** 新建 / 编辑 / 上下架 / 删除资产 */
const editLock = computed(() => withReadOnly(featureLock('ADMIN_LISTING_EDIT')))
/** 成交与释放锁定 */
const dealLock = computed(() => withReadOnly(featureLock('ADMIN_DEAL')))
/** 批量操作 */
const batchLock = computed(() => withReadOnly(featureLock('ADMIN_BATCH')))
/** 审核 / 督促审核（「去审核」只是跳转，不随只读置灰，故此处不包 withReadOnly） */
const reviewLock = computed(() => featureLock('ADMIN_REVIEW'))

// ---------------- 新增 / 编辑（复用统一弹窗） ----------------
const dialogVisible = ref(false)
const editing = ref<ListingVO | null>(null)

function openCreate() {
  if (editLock.value.locked) {
    ElMessage.warning(editLock.value.shortTip)
    return
  }
  editing.value = null
  dialogVisible.value = true
}

function openEdit(row: ListingVO) {
  if (editLock.value.locked) {
    ElMessage.warning(editLock.value.shortTip)
    return
  }
  editing.value = row
  dialogVisible.value = true
}

function onSaved() {
  load()
}

/** 表格插槽行类型为 Element Plus 的 DefaultRow，统一在此断言为业务类型 */
function asListing(row: unknown): ListingVO {
  return row as ListingVO
}
function rowPrice(row: unknown): string {
  return formatPrice(asListing(row))
}

/** 发布主体标识：企业发布 / 个人委托 / 平台自营（kind 由服务端下发，名称取 ownerAccountName） */
const OWNER_CLASS: Record<ListingOwnerKind, string> = {
  PLATFORM: 'platform', ENTERPRISE: 'enterprise', CONSIGNMENT: 'consignment', USER: 'user'
}
function ownerOf(input: unknown) {
  const row = asListing(input)
  const kind = listingOwnerKind(row)
  const name = row.ownerAccountName
    || (kind === 'PLATFORM' ? '平台运营' : kind === 'CONSIGNMENT' ? '委托方' : '未知账号')
  return { kind, label: LISTING_OWNER_LABELS[kind], cls: OWNER_CLASS[kind], name }
}

/** 审核状态：待平台审核 / 已驳回 / 草稿未提交 / 无需提示 */
type AuditState = 'PENDING' | 'REJECTED' | 'UNSUBMITTED' | 'NONE'
function auditState(input: unknown): AuditState {
  const r = asListing(input)
  if (r.reviewStatus === 'PENDING') return 'PENDING'
  if (r.reviewStatus === 'REJECTED') return 'REJECTED'
  if (listingOwnerKind(r) !== 'PLATFORM' && r.status === 'DRAFT' && r.reviewStatus !== 'APPROVED') {
    return 'UNSUBMITTED'
  }
  return 'NONE'
}

/** 草稿 / 驳回资产：督促发布主体自行提交，平台不代替企业提交审核 */
async function onRemindReview(row: ListingVO) {
  try {
    await ElMessageBox.confirm(
      '平台不会代替企业提交审核。将向该企业发送站内信，提醒其在「我发布的资产」中修改并自行提交。确认发送督促提醒？',
      '督促提交审核', { type: 'info', confirmButtonText: '确认发送' }
    )
  } catch { return }
  try {
    await remindListingReview(row.id)
    ElMessage.success('已发送督促提醒，企业需自行提交审核')
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

function goReview() {
  router.push('/admin/reviews?tab=asset')
}

/** 变更发布状态 */
async function onChangeStatus(row: ListingVO, status: 'PUBLISHED' | 'DRAFT' | 'CLOSED' | 'OFFLINE') {
  const actionText = status === 'PUBLISHED' ? '上架'
    : status === 'OFFLINE' ? '下架' : status === 'DRAFT' ? '转为草稿' : '关闭'
  let reason: string | undefined
  if (status === 'OFFLINE') {
    try {
      const r = await ElMessageBox.prompt(
        '请填写下架原因，将同步告知发布主体并展示在资产卡片上。',
        '下架原因',
        {
          inputPlaceholder: '例如：产权材料待补 / 信息需要更新 / 资产方要求暂时下架',
          inputValidator: (v: string) => (v && v.trim() ? true : '请填写下架原因')
        }
      )
      reason = r.value
    } catch { return }
  } else {
    try {
      await ElMessageBox.confirm(`确定将「${row.title}」${actionText}吗？`, '操作确认', { type: 'warning' })
    } catch { return }
  }
  try {
    await changeListingStatus(row.id, status, reason)
    ElMessage.success(`${actionText}成功${status === 'OFFLINE' ? '，已通知发布主体' : ''}`)
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 删除 / 回收站 ----------------
const deleteVisible = ref(false)
const deleteTarget = ref<ListingVO | null>(null)
const deleteReason = ref('')
const deleting = ref(false)

const DELETE_REASONS = [
  '重复发布',
  '信息过期 / 已成交',
  '权属材料存疑',
  '企业申请下架删除',
  '违规内容'
]

function openDelete(row: unknown) {
  deleteTarget.value = asListing(row)
  deleteReason.value = ''
  deleteVisible.value = true
}

async function confirmDelete() {
  if (!deleteTarget.value) return
  deleting.value = true
  try {
    await deleteListing(deleteTarget.value.id, deleteReason.value.trim() || undefined)
    ElMessage.success('已移入回收站，可在「回收站」恢复')
    deleteVisible.value = false
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '删除失败')
  } finally {
    deleting.value = false
  }
}

async function onRestore(row: ListingVO) {
  await ElMessageBox.confirm(
    `确认恢复「${row.title}」？恢复后回到删除前的状态，若原为已上架则直接对外可见。`,
    '恢复资产',
    { type: 'info' }
  )
  await restoreListing(row.id)
  ElMessage.success('已恢复')
  load()
}

async function onPurge(row: ListingVO) {
  await ElMessageBox.confirm(
    `「${row.title}」将被彻底删除，不可恢复。建议先确认该资产确实作废。`,
    '彻底删除',
    { type: 'error', confirmButtonText: '彻底删除', confirmButtonClass: 'el-button--danger' }
  )
  await purgeListing(row.id)
  ElMessage.success('已彻底删除')
  load()
}

// ---------------- 批量操作 ----------------
const selected = ref<ListingVO[]>([])
const batchDeleting = ref(false)

/** 卡片网格的批量选择：与表格 selection 等价，批量上架/下架/删除仍读同一个 selected */
function isSelected(id: number) {
  return selected.value.some((r) => r.id === id)
}
function toggleSelect(input: unknown, checked: unknown) {
  const r = input as ListingVO
  const on = checked === true
  selected.value = on
    ? (isSelected(r.id) ? selected.value : [...selected.value, r])
    : selected.value.filter((x) => x.id !== r.id)
}

/** 批量上下架 */
async function onBatchStatus(status: 'PUBLISHED' | 'OFFLINE') {
  if (!selected.value.length) {
    ElMessage.warning('请先勾选资产')
    return
  }
  const label = status === 'PUBLISHED' ? '上架' : '下架'
  let reason: string | undefined
  if (status === 'OFFLINE') {
    try {
      const r = await ElMessageBox.prompt(
        `请填写本次批量下架 ${selected.value.length} 条资产的原因，将逐条告知发布主体。`,
        '批量下架原因',
        {
          inputPlaceholder: '例如：统一补充权属材料 / 季度资产盘点',
          inputValidator: (v: string) => (v && v.trim() ? true : '请填写下架原因')
        }
      )
      reason = r.value
    } catch { return }
  } else {
    try {
      await ElMessageBox.confirm(
        `确定批量${label}选中的 ${selected.value.length} 条资产吗？`,
        `批量${label}`, { type: 'warning' }
      )
    } catch { return }
  }
  try {
    const ok = await batchChangeListingStatus(selected.value.map((r) => r.id), status, reason)
    ElMessage.success(`已${label} ${ok} 条（待审核中的记录已跳过）`)
    selected.value = []
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 批量删除 */
const batchDeleteVisible = ref(false)
const batchDeleteReason = ref('')

async function onBatchDelete() {
  if (!selected.value.length) {
    ElMessage.warning('请先勾选资产')
    return
  }
  batchDeleteReason.value = ''
  batchDeleteVisible.value = true
}

async function confirmBatchDelete() {
  batchDeleting.value = true
  try {
    const ok = await batchDeleteListings(
      selected.value.map((r) => r.id),
      batchDeleteReason.value.trim() || undefined
    )
    ElMessage.success(`已将 ${ok} 条资产移入回收站`)
    batchDeleteVisible.value = false
    selected.value = []
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '批量删除失败')
  } finally {
    batchDeleting.value = false
  }
}

/** 清空回收站：彻底删除全部（不可恢复） */
async function onPurgeAll() {
  const ids = trashRows.value.map((r) => r.id)
  if (!ids.length) return
  try {
    await ElMessageBox.confirm(
      '将彻底删除回收站中的 ' + ids.length + ' 条资产，不可恢复。确认继续？',
      '清空回收站',
      { type: 'error', confirmButtonText: '确认全部删除', confirmButtonClass: 'el-button--danger' }
    )
    const { purged, skipped } = await purgeListings(ids)
    if (skipped.length) {
      // 有成交线索等受保护记录会留在回收站，必须说清哪几条没删、为什么
      ElMessage.warning(`已彻底删除 ${purged} 条，${skipped.length} 条被保留：${skipped[0].reason}`)
    } else {
      ElMessage.success('已彻底删除 ' + purged + ' 条')
    }
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 手动清理超期回收站数据 */
async function onPurgeExpired() {
  const count = await purgeExpiredListings()
  if (count) {
    ElMessage.success(`已清理 ${count} 条超期资产`)
  } else {
    ElMessage.info(`暂无超过 ${TRASH_RETENTION_DAYS} 天的资产`)
  }
  load()
}

/** 回收站剩余天数提示 */
function daysLeftText(row: unknown): string {
  const d = trashDaysLeft(asListing(row).deletedAt)
  if (d <= 0) return '即将自动清理'
  return `${d} 天`
}

onMounted(load)

// 数据变更通知：本页写操作后自动刷新列表/角标
onUnmounted(onMockDataChange(load))


// ---------------- 标记成交 ----------------
/** 标记成交：资产锁定，不再接受新的意向 */
async function onDeal(row: ListingVO) {
  const tip = '标记成交后该资产将锁定：从资产大厅下架、停止接受新的意向，并通知已提交意向的用户。'
  try {
    let remark = ''
    if (userStore.isSuperAdmin) {
      await ElMessageBox.confirm(tip + '确认继续？', '标记成交', {
        type: 'warning',
        confirmButtonText: '确认成交'
      })
    } else {
      // 运营管理员必须填备注：成交涉及金额与权责，要能追溯当时依据
      const res = await ElMessageBox.prompt(tip + '请填写成交备注（成交方式、买受人、依据等）：', '标记成交', {
        type: 'warning',
        confirmButtonText: '确认成交',
        inputPlaceholder: '例如：线下议价成交，买受人张先生，已付定金',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写成交备注')
      })
      remark = res.value.trim()
    }
    await dealListing(row.id, remark || undefined)
    ElMessage.success('已标记成交，该资产已锁定')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 抢先锁定的处理 ----------------
/** 确认成交（用户已锁定） */
async function onConfirmDeal(row: ListingVO) {
  const tip = '确认成交后该资产将锁定为已成交，并通知锁定用户与其余意向人。'
  try {
    let remark = ''
    if (userStore.isSuperAdmin) {
      await ElMessageBox.confirm(tip + '确认继续？', '确认成交', {
        type: 'warning',
        confirmButtonText: '确认成交'
      })
    } else {
      const res = await ElMessageBox.prompt(tip + '请填写成交备注（成交方式、买受人、依据等）：', '确认成交', {
        type: 'warning',
        confirmButtonText: '确认成交',
        inputPlaceholder: '例如：锁定用户已签约，尾款已到账',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写成交备注')
      })
      remark = res.value.trim()
    }
    await confirmLockedDeal(row.id, remark || undefined)
    ElMessage.success('已确认成交')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 释放锁定（回到可售，需填原因） */
async function onReleaseLock(row: ListingVO) {
  try {
    const res = await ElMessageBox.prompt(
      '释放后资产重新开放给所有用户，请填写原因（会通知锁定用户）：',
      '释放锁定',
      {
        type: 'info',
        confirmButtonText: '确认释放',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：用户超时未签约 / 用户主动放弃',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写原因')
      }
    )
    await releaseLock(row.id, res.value.trim())
    ElMessage.success('已释放锁定')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}
</script>

<template>
  <div class="admin-listings">
    <div class="page-head ap-page-head">
      <h2 class="ap-page-title">资产与发布管理</h2>
      <div class="head-right ap-head-right">
        <el-radio-group v-model="viewMode" @change="(v: any) => switchView(v)">
          <el-radio-button value="list">资产列表</el-radio-button>
          <el-radio-button value="trash">回收站{{ trashCount ? ` (${trashCount})` : '' }}</el-radio-button>
        </el-radio-group>
        <el-button v-if="viewMode === 'list'" type="primary" :disabled="editLock.locked" :title="editLock.shortTip" @click="openCreate">
          {{ editLock.locked ? '新增已暂停' : '+ 新增资产' }}
        </el-button>
      </div>
    </div>

    <!-- 回收站说明 -->
    <el-alert
      v-if="viewMode === 'trash'"
      type="warning"
      :closable="false"
      show-icon
      class="trash-tip"
      title="回收站中的资产已在前台和列表中隐藏，可恢复或彻底删除"
    >
      <template #default>
        删除采用逻辑删除，避免误操作。彻底删除后不可恢复，且会记录到操作日志。
      </template>
    </el-alert>
    <!-- 回收站批量操作 -->
    <div v-if="viewMode === 'trash' && trashRows.length" class="trash-actions">
      <el-button v-if="userStore.isSuperAdmin" type="danger" plain :disabled="ro.disabled" :title="ro.tip" @click="onPurgeAll">
        清空回收站（彻底删除 {{ trashRows.length }} 条）
      </el-button>
      <span class="cell-sub">彻底删除后不可恢复，操作会记入日志</span>
    </div>

    <!-- 筛选（仅正常列表） -->
    <div v-if="viewMode === 'list'" class="ap-card filter ap-filter-card">
      <el-input
        v-model="query.keyword"
        placeholder="标题 / 编号 / 地址"
        clearable
        style="width: 220px"
        @keyup.enter="onSearch"
        @clear="onSearch"
      />
      <el-select v-model="query.publishType" placeholder="发布形式" clearable style="width: 130px" @change="onSearch">
        <el-option label="出售" value="SALE" />
        <el-option label="招商" value="INVEST" />
        <el-option label="法拍" value="FORECLOSURE" />
      </el-select>
      <el-select v-model="query.category" placeholder="资产类型" clearable style="width: 140px" @change="onSearch">
        <el-option v-for="(label, code) in CATEGORY_LABELS" :key="code" :label="label" :value="code" />
      </el-select>
      <div class="region-filter">
        <RegionCascader
          :model-value="{ province: query.provinceCode, city: query.cityCode, district: query.districtCode }"
          depth="district"
            :show-all-levels="false"
          placeholder="所在地区"
          size="default"
          @change="onRegionChange"
        />
      </div>
      <el-select v-model="query.status" placeholder="状态" clearable style="width: 130px" @change="onSearch">
        <el-option v-for="s in STATUS_OPTIONS" :key="s.value" :label="s.label" :value="s.value" />
      </el-select>
      <el-button type="primary" @click="onSearch">查询</el-button>
      <el-button @click="onReset">重置</el-button>
    </div>

    <!-- 正常列表 -->
    <div v-if="viewMode === 'list'" class="ap-card">
      <FeatureBanner feature="ADMIN_LISTING_EDIT" />
      <!-- 批量操作栏 -->
      <div class="batch-bar">
        <span class="batch-info">
          已选 <b>{{ selected.length }}</b> 条
        </span>
        <el-button size="small" :disabled="!selected.length || batchLock.locked" :title="batchLock.shortTip" @click="onBatchStatus('PUBLISHED')">
          批量上架
        </el-button>
        <el-button size="small" :disabled="!selected.length || batchLock.locked" :title="batchLock.shortTip" @click="onBatchStatus('OFFLINE')">
          批量下架
        </el-button>
        <el-button
          size="small"
          type="danger"
          plain
          :disabled="!selected.length || batchLock.locked" :title="batchLock.shortTip" @click="onBatchDelete"
        >批量删除</el-button>
        <span v-if="batchLock.locked" class="feature-tip" style="margin: 0 0 0 8px">{{ batchLock.shortTip }}</span>
      </div>

      <div v-loading="loading" class="ap-grid">
        <article
          v-for="row in rows"
          :key="row.id"
          class="ap-tile"
          :class="{
            'is-selected': isSelected(row.id),
            'is-muted': row.status === 'DEALT',
            'is-previewable': canPreview(row)
          }" @click="onCardClick($event, row)"
        >
          <div class="ap-tile__cover">
            <img v-if="row.asset.coverUrl" :src="thumbOf(row.asset.coverUrl)" :alt="row.title" loading="lazy" />
            <span v-else class="ap-tile__cover-ph">资</span>
            <span class="ap-tile__owner" :class="['ap-tile__owner', 'ap-tile__owner--' + ownerOf(row).cls]">
              {{ ownerOf(row).label }}
            </span>
            <!-- 常驻告知：卡片可点击；不放在 hover 里，否则用户永远不知道能点 -->
            <span
              v-if="canPreview(row)"
              class="ap-tile__portal"
              title="点击查看前台详情（新标签打开）"
              @click.stop="openPortalDetail(row)"
            >前台详情 ↗</span>
          </div>
          <div class="ap-tile__head">
            <div class="ap-tile__tags">
              <el-checkbox
                class="ap-tile__pick"
                :model-value="isSelected(row.id)"
                @change="toggleSelect(row, $event)"
              />
              <TypeTag :type="row.publishType" size="small" />
              <span class="ap-tile__code">{{ row.asset.assetCode }}</span>
            </div>
            <el-tag :type="statusType(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
          </div>
          <h3 class="ap-tile__title" :title="row.title">{{ row.title }}</h3>
          <div class="ap-tile__meta">
            <div class="ap-tile__publisher" :class="'ap-tile__publisher--' + ownerOf(row).cls">
              发布方：<b>{{ ownerOf(row).name }}</b>
            </div>
            <div>{{ row.asset.address }}</div>
            <div>{{ assetRegionText(row.asset) }}</div>
          </div>
          <div
            v-if="auditState(row) !== 'NONE'"
            class="ap-tile__audit"
            :class="'ap-tile__audit--' + auditState(row).toLowerCase()"
          >
            <template v-if="auditState(row) === 'PENDING'">待平台审核 · 审核通过前不能上架</template>
            <template v-else-if="auditState(row) === 'REJECTED'">
              审核未通过：{{ row.reviewRemark || '信息不完整' }}，需企业修改后自行重新提交
            </template>
            <template v-else>草稿未提交审核 · 需企业自行提交并经平台审核后才能上架</template>
          </div>
          <div v-if="row.status === 'OFFLINE'" class="ap-tile__audit ap-tile__audit--offline">
            已下架 · 原因：{{ row.offlineReason || '未填写' }}
            <template v-if="row.offlineAt"><br />{{ row.offlineAt }}</template>
          </div>
          <div class="ap-tile__stats">
            <div class="ap-tile__stat">
              <b class="ap-tile__text">{{ CATEGORY_LABELS[row.asset.category as AssetCategory] || '—' }}</b>
              <span>资产类型</span>
            </div>
            <div class="ap-tile__stat"><b>{{ row.asset.area }}</b><span>面积(㎡)</span></div>
            <div class="ap-tile__stat"><b class="ap-tile__text">{{ rowPrice(row) }}</b><span>价格</span></div>
          </div>
          <div class="ap-tile__foot">
            <el-button text type="primary" size="small" :disabled="editLock.locked" :title="editLock.shortTip" @click="openEdit(asListing(row))">编辑</el-button>

            <!-- 法拍：只提供场次入口，不进入上架 / 成交链路 -->
            <el-button
              v-if="row.publishType === 'FORECLOSURE'"
              text
              type="primary"
              size="small" @click="router.push({ path: '/admin/auctions', query: { listing: String(row.id) } })"
            >场次与报名</el-button>

            <!-- 企业 / 委托资产未通过审核：平台只审核待办或督促催办，不代替发布主体提交 -->
            <template v-else-if="auditState(row) !== 'NONE'">
              <el-button
                v-if="auditState(row) === 'PENDING'"
                text
                type="warning"
                size="small"
                :disabled="reviewLock.locked" @click="goReview"
              >去审核</el-button>
              <el-button
                v-else
                text
                type="warning"
                size="small"
                :disabled="reviewLock.locked || ro.disabled"
                :title="ro.isReadOnly ? ro.tip : reviewLock.shortTip" @click="onRemindReview(asListing(row))"
              >督促提交</el-button>
            </template>

            <template v-else>
              <el-button
                v-if="row.status !== 'PUBLISHED'"
                text
                type="success"
                size="small"
                :title="editLock.shortTip"
                :disabled="editLock.locked" @click="onChangeStatus(asListing(row), 'PUBLISHED')"
              >上架</el-button>
              <template v-if="row.status === 'LOCKED'">
                <el-button text type="success" size="small" :disabled="dealLock.locked" :title="dealLock.shortTip" @click="onConfirmDeal(asListing(row))">确认成交</el-button>
                <el-button text type="warning" size="small" :disabled="dealLock.locked" :title="dealLock.shortTip" @click="onReleaseLock(asListing(row))">释放锁定</el-button>
              </template>
              <template v-else-if="row.status === 'PUBLISHED'">
                <el-button text type="success" size="small" :disabled="dealLock.locked" :title="dealLock.shortTip" @click="onDeal(asListing(row))">标记成交</el-button>
                <el-button text type="warning" size="small" :disabled="editLock.locked" :title="editLock.shortTip" @click="onChangeStatus(asListing(row), 'OFFLINE')">下架</el-button>
              </template>
            </template>

            <el-button text type="danger" size="small" :disabled="editLock.locked" :title="editLock.shortTip" @click="openDelete(row)">删除</el-button>
          </div>

        </article>
        <el-empty v-if="!loading && !rows.length" description="暂无资产" :image-size="90" />
      </div>


      <div class="pager">
        <el-pagination
          background
          layout="prev, pager, next, total"
          :total="total"
          :page-size="query.size"
          :current-page="query.page"
          @current-change="(p: number) => { query.page = p; load() }"
        />
      </div>
    </div>

    <!-- 回收站 -->
    <div v-else class="ap-card">
      <div class="batch-bar">
        <span class="batch-info">
          共 <b>{{ trashRows.length }}</b> 条 · 保留 {{ TRASH_RETENTION_DAYS }} 天后自动彻底删除
        </span>
        <el-button size="small" @click="load">刷新</el-button>
        <el-button size="small" type="warning" plain :disabled="ro.disabled" :title="ro.tip" @click="onPurgeExpired">
          清理已超期
        </el-button>
      </div>

      <div v-loading="loading" class="ap-grid">
        <article v-for="row in trashRows" :key="row.id" class="ap-tile is-muted">
          <div class="ap-tile__cover">
            <img v-if="row.asset.coverUrl" :src="thumbOf(row.asset.coverUrl)" :alt="row.title" loading="lazy" />
            <span v-else class="ap-tile__cover-ph">资</span>
          </div>
          <div class="ap-tile__head">
            <div class="ap-tile__tags">
              <TypeTag :type="row.publishType" size="small" />
              <span class="ap-tile__code">{{ row.asset.assetCode }}</span>
            </div>
            <el-tag :type="trashDaysLeft(row.deletedAt) <= 7 ? 'danger' : 'info'" size="small">
              {{ daysLeftText(row) }}
            </el-tag>
          </div>
          <h3 class="ap-tile__title" :title="row.title">{{ row.title }}</h3>
          <div class="ap-tile__meta">
            <div>{{ row.asset.address }}</div>
            <div>删除时间 {{ row.deletedAt || '—' }}</div>
            <div>删除原因 {{ row.deleteReason || '未填写' }}</div>
          </div>
          <div class="ap-tile__foot">
            <el-button text type="success" size="small" :disabled="ro.disabled" :title="ro.tip" @click="onRestore(asListing(row))">恢复</el-button>
            <el-button
              v-if="userStore.isSuperAdmin"
              text
              type="danger"
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip" @click="onPurge(asListing(row))"
            >彻底删除</el-button>
          </div>
        </article>
        <el-empty v-if="!loading && !trashRows.length" description="回收站为空" :image-size="90" />
      </div>


    </div>

    <!-- 批量删除确认 -->
    <el-dialog v-model="batchDeleteVisible" title="批量删除资产" width="520px" destroy-on-close>
      <el-alert type="warning" :closable="false" show-icon class="del-tip">
        <template #title>选中的 {{ selected.length }} 条资产将被移入回收站</template>
        <template #default>可在「回收站」恢复，超过 {{ TRASH_RETENTION_DAYS }} 天将自动彻底删除。</template>
      </el-alert>
      <el-form label-width="88px">
        <el-form-item label="删除原因">
          <el-input
            v-model="batchDeleteReason"
            type="textarea"
            :rows="2"
            placeholder="选填，便于日后追溯（会记入操作日志）"
            maxlength="200"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchDeleteVisible = false">取消</el-button>
        <el-button type="danger" :loading="batchDeleting" :disabled="ro.disabled" @click="confirmBatchDelete">
          移入回收站
        </el-button>
      </template>
    </el-dialog>

    <!-- 删除确认弹窗 -->
    <el-dialog v-model="deleteVisible" title="删除资产" width="520px" destroy-on-close>
      <template v-if="deleteTarget">
        <el-alert type="warning" :closable="false" show-icon class="del-tip">
          <template #title>「{{ deleteTarget.title }}」将被移入回收站</template>
          <template #default>
            该资产会立即从前台与列表中隐藏，可在「回收站」恢复。
          </template>
        </el-alert>

        <el-form label-width="88px">
          <el-form-item label="删除原因">
            <el-input
              v-model="deleteReason"
              type="textarea"
              :rows="2"
              placeholder="选填，便于日后追溯（会记入操作日志）"
              maxlength="200"
              show-word-limit
            />
          </el-form-item>
          <el-form-item label="常用原因">
            <div class="preset-list">
              <el-tag
                v-for="p in DELETE_REASONS"
                :key="p"
                class="preset"
                :effect="deleteReason === p ? 'dark' : 'plain'" @click="deleteReason = p"
              >{{ p }}</el-tag>
            </div>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="deleteVisible = false">取消</el-button>
        <el-button type="danger" :loading="deleting" :disabled="ro.disabled" @click="confirmDelete">移入回收站</el-button>
      </template>
    </el-dialog>

    <!-- 新增 / 编辑弹窗（平台运营发布无需审核，直接生效） -->
    <ListingPublishDialog
      v-model="dialogVisible"
      :listing="editing"
      :owner-account-id="1"
      :require-review="false"
      exclude-foreclosure
      @saved="onSaved"
    />
  </div>
</template>

<style scoped>
.trash-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}

.admin-listings {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.page-head .ap-page-title {
  margin: 0;
}

.filter {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.ap-tile__text { font-size: 13px; line-height: 1.5; }
.cell-title {
  font-weight: 500;
  line-height: 1.5;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 320px;
}

.lead-num {
  color: #c2410c;
}

.pager {
  display: flex;
  justify-content: flex-end;
  padding-top: 16px;
}

.head-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.batch-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 0 14px;
  border-bottom: 1px dashed var(--ap-border);
  margin-bottom: 14px;
}

.batch-info {
  font-size: 13px;
  color: var(--ap-text-secondary);
  margin-right: auto;
}

.batch-info b {
  color: var(--ap-primary);
}

.trash-tip {
  align-items: flex-start;
}

.trash-tip :deep(.el-alert__content) {
  line-height: 1.7;
}

.del-tip {
  margin-bottom: 18px;
  align-items: flex-start;
}

.del-tip :deep(.el-alert__content) {
  line-height: 1.7;
}

.preset-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.preset {
  cursor: pointer;
}

.edit-form {
  max-height: 62vh;
  overflow-y: auto;
  padding-right: 10px;
}

.cover-preview {
  width: 120px;
  height: 84px;
  object-fit: cover;
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-border);
  margin-left: 12px;
  vertical-align: middle;
}
</style>

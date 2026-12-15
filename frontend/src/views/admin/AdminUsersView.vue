<script setup lang="ts">
/**
 * 后台：用户管理（个人用户）
 *
 * 与「企业管理」刻意分开：
 *   · 用户管理：个人买家/投资人账号 + 实名认证审核 + 封禁
 *   · 企业管理：企业账号 + 企业资质审核 + 封禁（同时可下架其资产）
 * 两者字段、审核对象、封禁影响都不同，混在一起会让运营误操作。
 */
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchUsers, reviewIdentity, banAccount, unbanAccount, deleteAccount, restoreAccount,
  fetchAccountDetail, sendAdminMessage, maskPhone,
  type AccountRow, type MessageType, type IdentityStatus, type AccountStatus,
  reviewAccountCancel, requestUnban, reviewUnban,
  type LeadVO, type ListingVO, type LoginRecord
} from '@/api'
import { onMockDataChange } from '@/api'
import { useUserStore } from '@/stores/user'
import { useSensitiveReveal } from '@/composables/useSensitiveReveal'
import AdminSentHistory from './components/AdminSentHistory.vue'
import PageHeader from '@/components/PageHeader.vue'
import { thumbOf, canPreviewImage } from '@/utils/media'
import { useReadOnly } from '@/utils/readonly'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'
import CapabilityManagerDialog from '@/components/CapabilityManagerDialog.vue'

const userStore = useUserStore()
/** 账号级只读：封禁 / 解封 / 删除 / 审核 / 发信一律置灰（服务端 403） */
const ro = useReadOnly()
const capabilityVisible = ref(false)
const route = useRoute()
const loading = ref(true)
const rows = ref<AccountRow[]>([])
const keyword = ref('')
const statusFilter = ref<'' | AccountStatus | '__CANCEL' | '__UNBAN'>('')
const verifyFilter = ref<'' | IdentityStatus>('')

const IDENTITY_META: Record<IdentityStatus, { label: string; type: string }> = {
  NONE: { label: '未实名', type: 'info' },
  PENDING: { label: '待审核', type: 'warning' },
  APPROVED: { label: '已实名', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' }
}

const pendingCount = computed(
  () => rows.value.filter((r) => r.identityStatus === 'PENDING').length
)
const bannedCount = computed(() => rows.value.filter((r) => r.status === 'DISABLED').length)
const headerStats = computed(() => [
  { label: '待实名审核', value: pendingCount.value },
  { label: '已封禁', value: bannedCount.value }
])

async function load() {
  loading.value = true
  try {
    rows.value = await fetchUsers({
      keyword: keyword.value || undefined,
      status:
        statusFilter.value === '__CANCEL' || statusFilter.value === '__UNBAN'
          ? undefined
          : statusFilter.value || undefined,
      // 「待确认注销」用独立条件，不看账号状态
      cancelPending: statusFilter.value === '__CANCEL' ? true : undefined,
      unbanPending: statusFilter.value === '__UNBAN' ? true : undefined,
      verifyStatus: verifyFilter.value || undefined
    })
  } finally {
    loading.value = false
  }
}

function onSearch() {
  load()
}
function onReset() {
  keyword.value = ''
  statusFilter.value = ''
  verifyFilter.value = ''
  load()
}

function asRow(row: unknown): AccountRow {
  return row as AccountRow
}

// ---------------- 详情 / 实名审核 ----------------
const drawerVisible = ref(false)
const current = ref<AccountRow | null>(null)
const remark = ref('')
const submitting = ref(false)

/** 关联数据（意向 / 收藏 / 浏览 / 登录记录）——用于判断是否该封禁 */
const detailLoading = ref(false)
const detailTab = ref('info')
const relatedLeads = ref<LeadVO[]>([])
const relatedFavorites = ref<ListingVO[]>([])
const relatedHistory = ref<ListingVO[]>([])
const logins = ref<LoginRecord[]>([])

/** 敏感信息：超管免二次确认，运营管理员确认一次；查看一律写审计日志 */
const { valueOf, reset: resetRevealed, reveal, autoRevealForSuper, revealLock } = useSensitiveReveal()
const revealedPhone = computed(() => valueOf(current.value?.id || 0, 'phone'))
const revealedIdCard = computed(() => valueOf(current.value?.id || 0, 'idCard'))

async function openDetail(row: unknown) {
  current.value = asRow(row)
  remark.value = ''
  resetRevealed()
  detailTab.value = 'info'
  drawerVisible.value = true

  // 与审核中心一致：超管打开详情即直接看到完整手机号 / 身份证号（各留一条 REVEAL 日志）
  const fields: ('phone' | 'idCard')[] = ['phone']
  if (current.value.idCardMasked) fields.push('idCard')
  autoRevealForSuper(current.value.id, fields).catch(() => { /* 脱敏值仍可判断，不阻断 */ })

  detailLoading.value = true
  try {
    const d = await fetchAccountDetail(current.value.id)
    // 证件材料只在详情接口返回（列表不下发 data URL），必须并回 current，
    // 否则抽屉里的身份证照片会显示"未上传"——数据在库里，只是列表行没有
    current.value = { ...current.value, ...d.account }
    relatedLeads.value = d.leads
    relatedFavorites.value = d.favorites
    relatedHistory.value = d.history
    logins.value = d.logins
  } finally {
    detailLoading.value = false
  }
}

/** 查看完整身份证号（审核场景：超管直接可见，其余确认一次，均留痕） */
async function onRevealIdCard() {
  if (!current.value) return
  await reveal(current.value.id, 'idCard', '身份证号')
}

/** 该材料地址能否在本页预览（data URL 可以；blob URL 只在提交页有效） */
function canPreview(url?: string) {
  return canPreviewImage(url)
}

/** el-image 预览列表需要 string[]，这里做一次收窄 */
function previewList(url?: string): string[] {
  return url ? [url] : []
}

async function onRevealPhone() {
  if (!current.value) return
  await reveal(current.value.id, 'phone', '手机号')
}

async function onApproveIdentity() {
  if (!current.value) return
  await ElMessageBox.confirm(
    `确认通过「${current.value.realName || current.value.displayName}」的实名认证？`,
    '实名审核通过',
    { type: 'success' }
  )
  submitting.value = true
  try {
    await reviewIdentity(current.value.id, true)
    ElMessage.success('已通过实名认证')
    drawerVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function onRejectIdentity() {
  if (!current.value) return
  if (!remark.value.trim()) {
    ElMessage.warning('请填写驳回原因，便于用户补充材料')
    return
  }
  submitting.value = true
  try {
    await reviewIdentity(current.value.id, false, remark.value.trim())
    ElMessage.success('已驳回')
    drawerVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

// ---------------- 封禁 / 解封 ----------------
const banVisible = ref(false)
const banTarget = ref<AccountRow | null>(null)
const banReason = ref('')
const banning = ref(false)

/** 常用封禁原因，减少手输 */
const REASON_PRESETS = [
  '多次发布虚假求购/求租信息',
  '恶意骚扰资产方或运营人员',
  '冒用他人身份信息注册',
  '批量刷意向、干扰正常线索分配',
  '其他违反平台规则的行为'
]

function openBan(row: unknown) {
  banTarget.value = asRow(row)
  banReason.value = ''
  banVisible.value = true
}

async function confirmBan() {
  if (!banTarget.value) return
  if (!banReason.value.trim()) {
    ElMessage.warning('请填写封禁原因')
    return
  }
  banning.value = true
  try {
    await banAccount(banTarget.value.id, banReason.value.trim(), false)
    ElMessage.success('已封禁该账号')
    banVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '封禁失败')
  } finally {
    banning.value = false
  }
}

async function onUnban(row: AccountRow) {
  await ElMessageBox.confirm(
    `确认解除「${row.displayName}」的封禁？解封后该账号可正常登录与使用。`,
    '解除封禁',
    { type: 'info' }
  )
  await unbanAccount(row.id)
  ElMessage.success('已解除封禁')
  await load()
}

// ---------------- 删除（注销）/ 恢复 ----------------
const deleteVisible = ref(false)
const deleteTarget = ref<AccountRow | null>(null)
const deleteReason = ref('')
const deleting = ref(false)

/** 常用注销原因 */
const DELETE_REASONS = [
  '用户主动申请注销',
  '长期未使用（超过 1 年无登录）',
  '重复注册的账号',
  '虚假注册信息，经核实',
  '其他违反平台规则的行为'
]

function openDelete(row: unknown) {
  deleteTarget.value = asRow(row)
  deleteReason.value = ''
  deleteVisible.value = true
}

async function confirmDelete() {
  if (!deleteTarget.value) return
  if (!deleteReason.value.trim()) {
    ElMessage.warning('请填写删除原因')
    return
  }
  deleting.value = true
  try {
    await deleteAccount(deleteTarget.value.id, deleteReason.value.trim(), false)
    ElMessage.success('已删除（注销）该账号，可在「已注销」筛选中恢复')
    deleteVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '删除失败')
  } finally {
    deleting.value = false
  }
}

async function onRestore(row: AccountRow) {
  await ElMessageBox.confirm(
    `确认恢复「${row.displayName}」？恢复后该账号可重新登录，历史数据保留。`,
    '恢复账号',
    { type: 'info' }
  )
  await restoreAccount(row.id)
  ElMessage.success('已恢复该账号')
  await load()
}

// ---------------- 发送站内信 ----------------
const msgVisible = ref(false)
const msgTargets = ref<AccountRow[]>([])
const msgType = ref<MessageType>('SYSTEM')
const msgTitle = ref('')
const msgContent = ref('')
const msgSending = ref(false)

/** 消息分类（与用户端「系统消息」的分类标签对应） */
const MSG_TYPES: { value: MessageType; label: string }[] = [
  { value: 'SYSTEM', label: '系统通知' },
  { value: 'IDENTITY', label: '实名认证' },
  { value: 'ENTERPRISE', label: '企业认证' },
  { value: 'LEAD', label: '意向进展' },
  { value: 'AUCTION', label: '法拍提醒' }
]

/** 常用消息模板，减少手输 */
const MSG_TEMPLATES = [
  {
    title: '请补充资料',
    content: '您好，您的资料不完整，请登录后前往「认证中心」补充材料后重新提交，感谢配合。'
  },
  {
    title: '资质审核通过',
    content: '您好，您的资质已通过审核，现在可以正常使用平台功能。'
  },
  {
    title: '内容需修改',
    content: '您好，您发布的内容存在信息不完整或不符合平台规范的问题，请修改后重新提交。'
  },
  {
    title: '账号使用提醒',
    content: '检测到您的账号存在异常操作，请规范使用。如有疑问请联系平台客服。'
  }
]

function openSendMessage(row: unknown) {
  msgTargets.value = [asRow(row)]
  msgType.value = 'SYSTEM'
  msgTitle.value = ''
  msgContent.value = ''
  msgVisible.value = true
}

function applyTemplate(t: { title: string; content: string }) {
  msgTitle.value = t.title
  msgContent.value = t.content
}

async function confirmSendMessage() {
  const targets = msgTargets.value
  if (!targets.length) return
  if (!msgTitle.value.trim() || !msgContent.value.trim()) {
    ElMessage.warning('请填写标题和内容')
    return
  }
  msgSending.value = true
  try {
    for (const t of targets) {
      await sendAdminMessage(t.id, msgTitle.value.trim(), msgContent.value.trim(), msgType.value)
    }
    ElMessage.success(targets.length > 1 ? `已向 ${targets.length} 个账号发送` : '消息已发送')
    msgVisible.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '发送失败')
  } finally {
    msgSending.value = false
  }
}

load()

// 数据变更通知：本页写操作后自动刷新列表/角标
onUnmounted(onMockDataChange(load))

// ---------------- 注销申请确认 ----------------
/** 同意注销（走逻辑删除，企业可选连带下架资产） */
async function approveCancel(row: AccountRow) {
  const isEnt = row.role === 'ENTERPRISE'
  try {
    const res = await ElMessageBox.prompt(
      isEnt
        ? '同意后账号将无法登录，其已上架资产会一并下架（可在回收站/恢复中处理）。可填写备注：'
        : '同意后账号将无法登录，历史数据按合规要求保留。可填写备注：',
      '确认同意注销',
      {
        type: 'warning',
        confirmButtonText: '同意注销',
        cancelButtonText: '取消',
        inputPlaceholder: '选填：审核备注',
        inputValidator: () => true
      }
    )
    await reviewAccountCancel(row.id, true, res.value || undefined, true)
    ElMessage.success('已注销该账号' + (isEnt ? '，并下架其资产' : ''))
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 驳回注销申请 */
async function rejectCancel(row: AccountRow) {
  try {
    const res = await ElMessageBox.prompt(
      '请填写驳回原因（会以站内信通知对方）：',
      '驳回注销申请',
      {
        type: 'info',
        confirmButtonText: '确认驳回',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：仍有未结意向需先处理',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写驳回原因')
      }
    )
    await reviewAccountCancel(row.id, false, res.value.trim())
    ElMessage.success('已驳回该注销申请')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

// 支持从工作台待办 / 审核中心深链进入：/admin/users?verify=pending&review=<id>
onMounted(async () => {
  if (route.query.unban === 'pending') {
    statusFilter.value = '__UNBAN'
    onSearch()
    return
  }
  if (route.query.cancel === 'pending') {
    statusFilter.value = '__CANCEL'
    onSearch()
    return
  }
  const needPending = route.query.verify === 'pending'
  const reviewId = Number(route.query.review || 0)
  if (needPending) verifyFilter.value = 'PENDING'
  if (needPending || reviewId) {
    await onSearch()
    if (reviewId) {
      const row = await waitRow(reviewId)
      if (row) await openDetail(row)
      else ElMessage.warning('未找到该待审核记录，可能已被处理')
    }
  }
})

/** 待审核行高亮：进列表后一眼能看出哪些要处理 */
/** 列表是异步加载的，深链打开抽屉前要等目标行出现 */
async function waitRow(id: number) {
  for (let i = 0; i < 40; i++) {
    const hit = rows.value.find((r) => r.id === id)
    if (hit) return hit
    await new Promise((r) => setTimeout(r, 100))
  }
  return null
}

function rowClassName({ row }: { row: AccountRow }) {
  return row.identityStatus === 'PENDING' ? 'row-pending' : ''
}

/** 「只看待审核」快捷开关（与下拉筛选共用同一状态） */
function togglePendingOnly() {
  verifyFilter.value = verifyFilter.value === 'PENDING' ? '' : 'PENDING'
  onSearch()
}

// ---------------- 多选与批量发消息 ----------------
const selected = ref<AccountRow[]>([])

function onSelectionChange(rows: AccountRow[]) {
  selected.value = rows
}

function openBatchMessage() {
  if (!selected.value.length) {
    ElMessage.warning('请先勾选要发送的账号')
    return
  }
  msgTargets.value = selected.value.slice()
  msgType.value = 'SYSTEM'
  msgTitle.value = ''
  msgContent.value = ''
  msgVisible.value = true
}

// ---------------- 解封复核 ----------------
/**
 * 运营管理员没有直接解封权：提交申请，由超级管理员复核。
 * 封禁是风控结论，随手解封等于推翻风控，必须留痕 + 有人复核。
 */
const unbanVisible = ref(false)
const unbanTarget = ref<AccountRow | null>(null)
const unbanReason = ref('')
const unbanSubmitting = ref(false)

function openUnbanRequest(row: AccountRow) {
  unbanTarget.value = row
  unbanReason.value = ''
  unbanVisible.value = true
}

async function submitUnbanRequest() {
  if (!unbanTarget.value) return
  if (!unbanReason.value.trim()) {
    ElMessage.warning('请填写解封理由')
    return
  }
  unbanSubmitting.value = true
  try {
    await requestUnban(unbanTarget.value.id, unbanReason.value.trim())
    ElMessage.success('解封申请已提交，等待超级管理员复核')
    unbanVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败')
  } finally {
    unbanSubmitting.value = false
  }
}

/** 超管复核：同意 / 驳回 */
async function reviewUnbanRequest(row: AccountRow, approved: boolean) {
  let remark = ''
  try {
    if (approved) {
      await ElMessageBox.confirm('同意后该账号立即恢复正常，可重新登录。确认解封？', '同意解封', {
        type: 'success',
        confirmButtonText: '确认解封'
      })
    } else {
      const res = await ElMessageBox.prompt('请填写驳回原因（会通知该账号）：', '驳回解封申请', {
        type: 'info',
        confirmButtonText: '确认驳回',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写驳回原因')
      })
      remark = res.value.trim()
    }
    await reviewUnban(row.id, approved, remark || undefined)
    ElMessage.success(approved ? '已解封' : '已驳回')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}
</script>

<template>
  <div class="admin-users">
    <PageHeader
      title="用户管理"
      desc="管理个人用户实名审核、封禁与账号状态"
      :stats="headerStats"
    />

    <!-- 筛选 -->
    <FilterBar @search="onSearch" @reset="onReset">
      <template #extra>
        <el-button @click="load">刷新</el-button>
        <el-button plain @click="capabilityVisible = true">能力标签</el-button>
        <el-button type="primary" plain :disabled="!selected.length || ro.disabled" :title="ro.tip" @click="openBatchMessage">批量发消息{{ selected.length ? '（' + selected.length + '）' : '' }}</el-button>
      </template>
      <el-check-tag :checked="verifyFilter === 'PENDING'" class="pending-chip" @change="togglePendingOnly">
        只看待审核
      </el-check-tag>
      <el-input
        v-model="keyword"
        placeholder="昵称 / 账号 / 姓名 / 手机号"
        clearable
        style="width: 260px"
        @keyup.enter="onSearch"
        @clear="onSearch"
      />
      <el-select v-model="verifyFilter" placeholder="实名状态" clearable style="width: 140px" @change="onSearch">
        <el-option label="待审核" value="PENDING" />
        <el-option label="已实名" value="APPROVED" />
        <el-option label="已驳回" value="REJECTED" />
        <el-option label="未实名" value="NONE" />
      </el-select>
      <el-select v-model="statusFilter" placeholder="账号状态" clearable style="width: 130px" @change="onSearch">
        <el-option label="正常" value="NORMAL" />
        <el-option label="已封禁" value="DISABLED" />
        <el-option label="已注销" value="DELETED" />
        <el-option label="待确认注销" value="__CANCEL" />
        <el-option label="待确认解封" value="__UNBAN" />
      </el-select>
      <el-button @click="load">刷新</el-button>
      <el-button type="primary" plain :disabled="!selected.length || ro.disabled" :title="ro.tip" @click="openBatchMessage">
        批量发消息{{ selected.length ? '（' + selected.length + '）' : '' }}
      </el-button>
    </FilterBar>

    <div class="ap-card">
      <el-table
        v-loading="loading"
        :data="rows"
        :row-class-name="rowClassName"
        @selection-change="onSelectionChange"
        stripe
        class="ap-table"
        style="width: 100%"
      >
        <el-table-column type="selection" width="44" />
        <el-table-column label="用户" min-width="190">
          <template #default="{ row }">
            <div class="cell-title">
              {{ row.displayName }}
              <el-tag v-if="row.role === 'ADMIN'" size="small" type="danger" effect="plain">管理员</el-tag>
            </div>
            <div class="cell-sub">@{{ row.username }}</div>
          </template>
        </el-table-column>
        <el-table-column label="姓名 / 手机号" width="150">
          <template #default="{ row }">
            <div>{{ row.realName || '—' }}</div>
            <div class="cell-sub">{{ maskPhone(row.phone) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="实名状态" width="98" align="center">
          <template #default="{ row }">
            <el-tag :type="IDENTITY_META[row.identityStatus as IdentityStatus].type as never" size="small">
              {{ IDENTITY_META[row.identityStatus as IdentityStatus].label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="关注" width="72" align="center">
          <template #default="{ row }">{{ row.favoriteCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="意向数" width="80" align="center">
          <template #default="{ row }">{{ row.leadCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column prop="createdAt" label="注册时间" width="158" />
        <el-table-column label="账号状态" width="110" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.cancelStatus === 'PENDING'" type="warning" size="small">注销申请中</el-tag>
            <el-tag v-else-if="row.status === 'DELETED'" type="info" size="small">已注销</el-tag>
            <el-tag v-else-if="row.status === 'DISABLED'" type="danger" size="small">已封禁</el-tag>
            <el-tag v-else type="success" size="small">正常</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="296" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="openDetail(row)">
              {{ row.identityStatus === 'PENDING' ? '去审核' : '详情' }}
            </el-button>
            <!-- 行内快捷发信：原来必须先打开详情再切到消息页，三步变一步。
                 多选群发仍用顶部「批量发消息」，两者共用同一个弹窗。 -->
            <el-button text type="success" size="small" :disabled="ro.disabled" :title="ro.tip" @click="openSendMessage(row)">
              站内信
            </el-button>
            <!-- 已注销：只能恢复 -->
            <el-button
              v-if="row.status === 'DELETED'"
              text
              type="success"
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="onRestore(asRow(row))"
            >恢复</el-button>
            <template v-else>
              <el-button
                v-if="row.role !== 'ADMIN' && row.status === 'NORMAL'"
                text
                type="danger"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="openBan(row)"
              >封禁</el-button>
              <el-button
                v-if="row.status === 'DISABLED' && userStore.isSuperAdmin"
                text
                type="success"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="onUnban(asRow(row))"
              >解封</el-button>
              <el-button
                v-if="row.status === 'DISABLED' && !userStore.isSuperAdmin"
                :disabled="row.unbanStatus === 'PENDING' || ro.disabled"
                :title="ro.tip"
                text
                type="warning"
                size="small"
                @click="openUnbanRequest(asRow(row))"
              >{{ row.unbanStatus === 'PENDING' ? '解封待复核' : '申请解封' }}</el-button>
              <el-button
                v-if="row.role !== 'ADMIN' && userStore.isSuperAdmin"
                text
                type="danger"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="openDelete(row)"
              >删除</el-button>
            </template>
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState title="没有符合条件的用户" hint="试试调整筛选条件" icon="search" compact />
        </template>
      </el-table>

    </div>

    <!-- 用户详情 / 实名审核 -->
    <el-dialog v-model="drawerVisible" title="用户详情" width="900px" align-center class="ap-modal">
      <template v-if="current">
        <el-tabs v-model="detailTab">
          <!-- 基本信息 -->
          <el-tab-pane label="基本信息" name="info">
            <el-descriptions :column="1" border class="desc">
              <el-descriptions-item label="用户名">{{ current.displayName }}</el-descriptions-item>
              <el-descriptions-item label="登录账号">
                <span class="mono">@{{ current.username }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="角色">
                {{ current.role === 'ADMIN' ? '平台管理员' : '个人账号' }}
              </el-descriptions-item>
              <el-descriptions-item label="真实姓名">{{ current.realName || '—' }}</el-descriptions-item>
              <el-descriptions-item label="手机号">
                <span class="mono">{{ revealedPhone || maskPhone(current.phone) }}</span>
                <el-button
                  v-if="!revealedPhone"
                  text
                  type="primary"
                  size="small"
                  :disabled="revealLock.locked" :title="revealLock.shortTip"
                  @click="onRevealPhone"
                >{{ revealLock.locked ? (ro.isReadOnly ? '只读不可见' : '已停用') : '查看完整' }}</el-button>
              </el-descriptions-item>
              <el-descriptions-item label="注册时间">{{ current.createdAt }}</el-descriptions-item>
              <el-descriptions-item label="实名状态">
                <el-tag
                  :type="IDENTITY_META[current.identityStatus as IdentityStatus].type as never"
                  size="small"
                >
                  {{ IDENTITY_META[current.identityStatus as IdentityStatus].label }}
                </el-tag>
                <span v-if="current.identityRejectReason" class="reject-reason">
                  驳回原因：{{ current.identityRejectReason }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="账号状态">
                <el-tag
                  :type="current.status === 'NORMAL' ? 'success' : current.status === 'DISABLED' ? 'danger' : 'info'"
                  size="small"
                >
                  {{ current.status === 'NORMAL' ? '正常' : current.status === 'DISABLED' ? '已封禁' : '已注销' }}
                </el-tag>
                <span v-if="current.banReason" class="reject-reason">
                  封禁原因：{{ current.banReason }}
                </span>
                <span v-if="current.deleteReason" class="reject-reason">
                  注销原因：{{ current.deleteReason }}
                </span>
              </el-descriptions-item>
            </el-descriptions>

            <!-- 审核材料：没有材料就没法判断，必须展示 -->
            <h3 class="sec-title">实名认证材料</h3>
            <el-alert v-if="userStore.isReadOnly" type="warning" :closable="false" show-icon
                      class="material-readonly-tip" title="只读账号不展示证件照与证明材料"
                      description="服务端已拦截材料下发；如需核对材料请用有审核权限的非只读账号。" />
            <el-descriptions :column="1" border size="small" class="material-desc">
              <el-descriptions-item label="姓名">
                <b>{{ current.realName || '未提交' }}</b>
              </el-descriptions-item>
              <el-descriptions-item label="身份证号">
                <span class="mono">{{ revealedIdCard || current.idCardMasked || '未提交' }}</span>
                <el-button
                  v-if="current.idCardMasked && !revealedIdCard"
                  text
                  type="primary"
                  size="small"
                  :disabled="revealLock.locked" :title="revealLock.shortTip"
                  @click="onRevealIdCard"
                >{{ revealLock.locked ? (ro.isReadOnly ? '只读不可见' : '已停用') : '查看完整' }}</el-button>
              </el-descriptions-item>
              <el-descriptions-item label="提交时间">
                {{ current.identitySubmittedAt || '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="身份证照片">
                <div class="idcard-thumbs">
                  <div class="thumb-block">
                    <div class="cell-sub">人像面</div>
                    <div v-if="canPreview(current.idCardFrontUrl)" class="material-thumb">
                      <el-image
                        :src="thumbOf(current.idCardFrontUrl) || ''"
                        :preview-src-list="previewList(current.idCardFrontUrl)"
                        fit="cover"
                        :preview-teleported="true"
                        class="thumb-img"
                      />
                      <span class="cell-sub">点击放大</span>
                    </div>
                    <el-tag v-else-if="current.idCardFrontUrl" type="warning" size="small">
                      文件为 PDF 或超大图片，请在用户提交页查看
                    </el-tag>
                    <el-tag v-else type="danger" size="small">未上传</el-tag>
                  </div>
                  <div class="thumb-block">
                    <div class="cell-sub">国徽面</div>
                    <div v-if="canPreview(current.idCardBackUrl)" class="material-thumb">
                      <el-image
                        :src="thumbOf(current.idCardBackUrl) || ''"
                        :preview-src-list="previewList(current.idCardBackUrl)"
                        fit="cover"
                        :preview-teleported="true"
                        class="thumb-img"
                      />
                      <span class="cell-sub">点击放大</span>
                    </div>
                    <el-tag v-else-if="current.idCardBackUrl" type="warning" size="small">
                      文件为 PDF 或超大图片，请在用户提交页查看
                    </el-tag>
                    <el-tag v-else type="danger" size="small">未上传</el-tag>
                  </div>
                </div>
              </el-descriptions-item>
            </el-descriptions>

            <el-alert
              v-if="current.identityStatus === 'PENDING' && (!current.idCardFrontUrl || !current.idCardBackUrl)"
              type="warning"
              :closable="false"
              show-icon
              class="material-warn"
              title="材料不完整：身份证正反面未齐全，不建议通过"
            >
              <template #default>请驳回并要求用户重新提交，避免通过后无法追溯身份。</template>
            </el-alert>

            <AdminSentHistory :account-name="current.displayName" />
            <div class="drawer-actions">
              <el-button type="primary" plain :disabled="ro.disabled" :title="ro.tip" @click="openSendMessage(current)">发送站内信</el-button>
            </div>
            <p class="send-hint">发送前可先看上方「最近发送记录」；批量通知请用列表顶部「批量发消息」。</p>
        
        <!-- 解封申请（运营管理员发起，超管复核） -->
        <template v-if="current.unbanStatus === 'PENDING'">
          <h3 class="sec-title">解封申请</h3>
          <el-alert type="warning" :closable="false" show-icon class="cancel-apply" title="该账号申请解封，待超级管理员复核">
            <template #default>
              <p class="cancel-line">申请人：{{ current.unbanRequestedBy }}</p>
              <p class="cancel-line">申请时间：{{ current.unbanRequestedAt }}</p>
              <p class="cancel-line">解封理由：{{ current.unbanReason }}</p>
              <p class="cancel-line">复核前账号仍保持封禁状态。</p>
            </template>
          </el-alert>
          <div v-if="userStore.isSuperAdmin" class="drawer-actions">
            <el-button type="success" :disabled="ro.disabled" :title="ro.tip" @click="reviewUnbanRequest(current, true)">同意解封</el-button>
            <el-button :disabled="ro.disabled" :title="ro.tip" @click="reviewUnbanRequest(current, false)">驳回申请</el-button>
          </div>
          <el-tag v-else type="info" size="small">仅超级管理员可复核解封</el-tag>
        </template>

        <!-- 注销申请（用户自助发起） -->
        <template v-if="current.cancelStatus === 'PENDING'">
          <h3 class="sec-title">注销申请</h3>
          <el-alert type="warning" :closable="false" show-icon class="cancel-apply" title="该账号申请注销，待平台确认">
            <template #default>
              <p class="cancel-line">申请时间：{{ current.cancelRequestedAt }}</p>
              <p class="cancel-line">申请原因：{{ current.cancelReason }}</p>
              <p class="cancel-line">
                冷静期剩余 {{ current.cancelDaysLeft }} 天；同意后账号将无法登录（逻辑删除，可恢复）。
              </p>
            </template>
          </el-alert>
          <div class="drawer-actions">
            <el-button v-if="userStore.isSuperAdmin" type="danger" :disabled="ro.disabled" :title="ro.tip" @click="approveCancel(current)">同意注销</el-button>
            <el-tag v-else type="info" size="small">仅超级管理员可确认注销</el-tag>
            <el-button :disabled="ro.disabled" :title="ro.tip" @click="rejectCancel(current)">驳回申请</el-button>
          </div>
        </template>

            <h3 class="sec-title">核验要点</h3>
            <ul class="check-list">
              <li>姓名与身份证号是否一致</li>
              <li>同一身份证号是否绑定其他账号（系统已做一证一号校验）</li>
              <li>近期是否有关联的违规线索或投诉</li>
            </ul>
          </el-tab-pane>

          <!-- 关联数据：判断该不该封禁的关键依据 -->
          <el-tab-pane :label="`意向 (${relatedLeads.length})`" name="leads">
            <el-table v-loading="detailLoading" :data="relatedLeads" size="small" class="ap-table">
              <el-table-column prop="listingTitle" label="资产" min-width="180" show-overflow-tooltip />
              <el-table-column prop="leadNo" label="线索编号" width="150" />
              <el-table-column label="状态" width="90" align="center">
                <template #default="{ row }">
                  <el-tag size="small" type="info">{{ row.status }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="createdAt" label="提交时间" width="158" />
            
        <template #empty>
          <EmptyState title="没有符合条件的用户" hint="试试调整筛选条件" icon="search" compact />
        </template>
      </el-table>
            <el-empty v-if="!detailLoading && !relatedLeads.length" description="暂无意向记录" :image-size="70" />
          </el-tab-pane>

          <el-tab-pane :label="`收藏 (${relatedFavorites.length})`" name="favorites">

            <el-table :data="relatedFavorites" size="small" class="ap-table">
              <el-table-column prop="title" label="资产" min-width="220" show-overflow-tooltip />
              <el-table-column label="状态" width="90" align="center">
                <template #default="{ row }">
                  <el-tag size="small" type="success">{{ row.status }}</el-tag>
                </template>
              </el-table-column>
            
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
            <el-empty v-if="!relatedFavorites.length" description="暂无收藏" :image-size="70" />
          </el-tab-pane>

          <el-tab-pane :label="`浏览 (${relatedHistory.length})`" name="history">
            <el-table :data="relatedHistory" size="small" class="ap-table">
              <el-table-column prop="title" label="资产" min-width="220" show-overflow-tooltip />
              <el-table-column label="浏览数" width="90" align="center">
                <template #default="{ row }">{{ row.viewCount }}</template>
              </el-table-column>
            
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
            <el-empty v-if="!relatedHistory.length" description="暂无浏览记录" :image-size="70" />
          </el-tab-pane>

          <el-tab-pane :label="`登录记录 (${logins.length})`" name="logins">
            <el-table :data="logins" size="small" class="ap-table">
              <el-table-column prop="at" label="时间" width="170" />
              <el-table-column prop="ip" label="IP" width="140" />
              <el-table-column prop="device" label="设备" min-width="160" />
              <el-table-column label="结果" width="80" align="center">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.success ? 'success' : 'danger'">
                    {{ row.success ? '成功' : '失败' }}
                  </el-tag>
                </template>
              </el-table-column>
            
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
            <el-empty v-if="!logins.length" description="暂无登录记录（本次登录后会产生）" :image-size="70" />
          </el-tab-pane>
        </el-tabs>

        <template v-if="current.identityStatus === 'PENDING'">
          <h3 class="sec-title">实名审核意见</h3>
          <el-input
            v-model="remark"
            type="textarea"
            :rows="3"
            placeholder="驳回时必填，例如：姓名与证件号不一致 / 证件照片不清晰"
          />
          <div class="actions">
            <el-button type="success" :loading="submitting" :disabled="ro.disabled" :title="ro.tip" @click="onApproveIdentity">
              通过实名认证
            </el-button>
            <el-button type="danger" plain :loading="submitting" :disabled="ro.disabled" :title="ro.tip" @click="onRejectIdentity">
              驳 回
            </el-button>
          </div>
        </template>
        <el-alert
          v-else
          class="done-tip"
          type="info"
          :closable="false"
          :title="`该用户实名状态：${IDENTITY_META[current.identityStatus as IdentityStatus].label}`"
        />
      </template>
    </el-dialog>

    <!-- 封禁弹窗 -->
    <el-dialog v-model="banVisible" title="封禁账号" width="520px" destroy-on-close>
      <template v-if="banTarget">
        <el-alert type="warning" :closable="false" show-icon class="ban-tip">
          <template #title>封禁后「{{ banTarget.displayName }}」将无法登录与提交意向</template>
          <template #default>
            该操作会记录到操作日志，可随时解封。请谨慎使用。
          </template>
        </el-alert>

        <el-form label-width="90px">
          <el-form-item label="封禁原因" required>
            <el-input
              v-model="banReason"
              type="textarea"
              :rows="3"
              placeholder="请填写封禁原因（用户可见）"
              maxlength="300"
              show-word-limit
            />
          </el-form-item>
          <el-form-item label="常用原因">
            <div class="preset-list">
              <el-tag
                v-for="p in REASON_PRESETS"
                :key="p"
                class="preset"
                :effect="banReason === p ? 'dark' : 'plain'"
                @click="banReason = p"
              >{{ p }}</el-tag>
            </div>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="banVisible = false">取消</el-button>
        <el-button type="danger" :loading="banning" :disabled="ro.disabled" @click="confirmBan">确认封禁</el-button>
      </template>
    </el-dialog>

    <!-- 删除（注销）弹窗 -->
    <el-dialog v-model="deleteVisible" title="删除账号" width="540px" destroy-on-close>
      <template v-if="deleteTarget">
        <el-alert type="error" :closable="false" show-icon class="del-tip">
          <template #title>「{{ deleteTarget.displayName }}」将被删除（注销）</template>
          <template #default>
            <p>删除后：<b>无法登录</b>、从列表中隐藏、用户名与手机号<b>仍被占用</b>（避免被他人抢注冒充）。</p>
            <p>这是<b>逻辑删除</b>，历史意向与操作记录保留，可在「已注销」筛选中<b>恢复</b>。</p>
          </template>
        </el-alert>

        <el-form label-width="90px">
          <el-form-item label="删除原因" required>
            <el-input
              v-model="deleteReason"
              type="textarea"
              :rows="3"
              placeholder="请填写删除原因（会记入操作日志）"
              maxlength="300"
              show-word-limit
            />
          </el-form-item>
          <el-form-item label="常用原因">
            <div class="preset-list">
              <el-tag
                v-for="p in DELETE_REASONS"
                :key="p"
                class="preset"
                :effect="deleteReason === p ? 'dark' : 'plain'"
                @click="deleteReason = p"
              >{{ p }}</el-tag>
            </div>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="deleteVisible = false">取消</el-button>
        <el-button type="danger" :loading="deleting" :disabled="ro.disabled" @click="confirmDelete">确认删除</el-button>
      </template>
    </el-dialog>

    <!-- 发送站内信 -->
    <el-dialog v-model="msgVisible" title="发送站内信" width="540px" destroy-on-close>
      <template v-if="msgTargets.length">
        <el-alert type="info" :closable="false" show-icon class="msg-tip">
          <template #title>
            接收人：{{ msgTargets.length > 1 ? '已选 ' + msgTargets.length + ' 个账号' : msgTargets[0].displayName }}
          </template>
          <template #default>消息会出现在对方的「个人中心 → 系统消息」，并保留在后台操作日志里。</template>
        </el-alert>
        <el-form label-width="76px">
          <el-form-item label="常用模板">
            <div class="preset-list">
              <el-tag
                v-for="t in MSG_TEMPLATES"
                :key="t.title"
                class="preset"
                :effect="msgTitle === t.title ? 'dark' : 'plain'"
                @click="applyTemplate(t)"
              >{{ t.title }}</el-tag>
            </div>
          </el-form-item>
          <el-form-item label="消息分类">
            <el-select v-model="msgType" style="width: 100%">
              <el-option v-for="t in MSG_TYPES" :key="t.value" :label="t.label" :value="t.value" />
            </el-select>
            <div class="cell-sub" style="margin-top:4px">
              决定这条消息落在对方「系统消息」的哪个分类下（如审核结果放「实名认证 / 企业认证」，场次通知放「法拍提醒」）
            </div>
          </el-form-item>
          <el-form-item label="标题" required>
            <el-input v-model="msgTitle" maxlength="50" show-word-limit placeholder="例如：请补充营业执照" />
          </el-form-item>
          <el-form-item label="内容" required>
            <el-input
              v-model="msgContent"
              type="textarea"
              :rows="5"
              maxlength="500"
              show-word-limit
              placeholder="请填写要发送给对方的内容"
            />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="msgVisible = false">取消</el-button>
        <el-button type="primary" :loading="msgSending" :disabled="ro.disabled" @click="confirmSendMessage">发送</el-button>
      </template>
    </el-dialog>

    <!-- 申请解封 -->
    <el-dialog v-model="unbanVisible" title="申请解封" width="500px" destroy-on-close>
      <el-alert type="info" :closable="false" show-icon class="msg-tip">
        <template #title>解封需要超级管理员复核</template>
        <template #default>
          提交后账号仍保持封禁，复核通过才会恢复。请写清解封依据（如：误封已核实、整改已完成）。
        </template>
      </el-alert>
      <el-form label-width="80px">
        <el-form-item label="账号">
          <span>{{ unbanTarget?.displayName }}（@{{ unbanTarget?.username }}）</span>
        </el-form-item>
        <el-form-item label="封禁原因">
          <span class="cell-sub">{{ unbanTarget?.banReason || '—' }}</span>
        </el-form-item>
        <el-form-item label="解封理由" required>
          <el-input v-model="unbanReason" type="textarea" :rows="4" maxlength="300" show-word-limit placeholder="请说明为什么可以解封" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="unbanVisible = false">取消</el-button>
        <el-button type="primary" :loading="unbanSubmitting" :disabled="ro.disabled" @click="submitUnbanRequest">提交申请</el-button>
      </template>
    </el-dialog>

    <CapabilityManagerDialog v-model="capabilityVisible" account-code="PERSONAL" />

  </div>
</template>

<style scoped>

/* 只读账号材料提示：放在材料标题下，明确"为什么看不到证件照" */
.material-readonly-tip {
  margin: 6px 0 10px;
}

.pending-chip {
  margin-right: 2px;
}

/* 待审核行高亮：一眼看出哪些要处理 */
:deep(.ap-table .row-pending td) {
  background: #fffbeb !important;
}

.cancel-apply {
  margin: 12px 0 4px;
  align-items: flex-start;
}

.cancel-line {
  margin: 2px 0;
  line-height: 1.7;
}

.drawer-actions {
  margin: 16px 0 4px;
}

.send-hint {
  margin: 0 0 8px;
  font-size: 12px;
  color: #9ca3af;
}

.msg-tip {
  margin-bottom: 14px;
  align-items: flex-start;
}

/* 审核材料区 */
.material-desc {
  margin-bottom: 4px;
}

.material-thumb {
  display: flex;
  align-items: center;
  gap: 10px;
}

.idcard-thumbs {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
}

.thumb-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.thumb-img {
  width: 120px;
  height: 76px;
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-border);
  cursor: zoom-in;
}

.material-warn {
  margin: 12px 0 4px;
  align-items: flex-start;
}

.admin-users {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.page-head .ap-page-title {
  margin: 0;
}

.explain {
  align-items: flex-start;
}

.filter {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.cell-title {
  font-weight: 500;
  display: flex;
  align-items: center;
  gap: 6px;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.mono {
  font-family: Consolas, Monaco, monospace;
}

.desc {
  margin-bottom: 6px;
}

.sec-title {
  margin: 20px 0 12px;
  font-size: 14px;
  padding-left: 8px;
  border-left: 3px solid var(--ap-primary);
}

.check-list {
  margin: 0;
  padding-left: 20px;
  line-height: 2;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.reject-reason {
  margin-left: 10px;
  font-size: 12px;
  color: #b91c1c;
}

.actions {
  display: flex;
  gap: 10px;
  margin-top: 16px;
}

.done-tip {
  margin-top: 20px;
}

.ban-tip {
  margin-bottom: 18px;
  align-items: flex-start;
}

.ban-tip :deep(.el-alert__content) {
  line-height: 1.7;
}

.del-tip {
  margin-bottom: 16px;
  align-items: flex-start;
}

.del-tip :deep(.el-alert__content) p {
  margin: 2px 0;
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
</style>

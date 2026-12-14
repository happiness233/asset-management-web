<script setup lang="ts">
/**
 * 我的委托（个人用户）
 *
 * 两段式：提交委托申请 → 平台受理 → 补齐权属/授权材料并提交审核 → 平台核验 → 由平台生成 listing 上架。
 * 个人不直接发布资产，也不能发布法拍；撤回 / 驳回后 3 天内可编辑重提，逾期自动删除。
 */
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchMyConsignments, submitConsignment, updateConsignment,
  withdrawConsignment, deleteConsignment, onMockDataChange,
  CATEGORY_LABELS, buildRegionPath, regionEnumOfCity,
  type ConsignmentVO, type ConsignmentStatus, type ConsignmentType,
  type AssetCategory, type Region
} from '@/api'
import { useUserStore } from '@/stores/user'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock } from '@/utils/features'
import FileUpload from '@/components/FileUpload.vue'
import RegionCascader from '@/components/RegionCascader.vue'
import { canPreviewImage } from '@/utils/media'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const userStore = useUserStore()
const loading = ref(true)
const rows = ref<ConsignmentVO[]>([])
const dialogVisible = ref(false)
const submitting = ref(false)

const STATUS_META: Record<ConsignmentStatus, { label: string; type: string }> = {
  APPLIED: { label: '待受理', type: 'warning' },
  ACCEPTED: { label: '待补材料', type: 'primary' },
  APPLY_REJECTED: { label: '未受理', type: 'danger' },
  SUBMITTED: { label: '待审核', type: 'warning' },
  REVIEWING: { label: '核验中', type: 'warning' },
  APPROVED: { label: '已通过', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
  PUBLISHED: { label: '已上架', type: 'success' },
  WITHDRAWN: { label: '已撤回', type: 'info' },
  EXPIRED: { label: '已到期', type: 'info' },
  CLOSED: { label: '已关闭', type: 'info' }
}

/** 可编辑 / 可送审 / 可重新申请 / 可撤回 / 可删除的状态 */
const EDITABLE = ['APPLIED', 'ACCEPTED', 'WITHDRAWN', 'REJECTED', 'APPLY_REJECTED', 'EXPIRED', 'CLOSED']
const RESUBMITTABLE = ['ACCEPTED', 'WITHDRAWN', 'REJECTED', 'EXPIRED', 'CLOSED']
const WITHDRAWABLE = ['APPLIED', 'ACCEPTED', 'SUBMITTED', 'REVIEWING', 'PUBLISHED']
const DELETABLE = ['ACCEPTED', 'WITHDRAWN', 'REJECTED', 'APPLY_REJECTED', 'EXPIRED', 'CLOSED']

function emptyForm() {
  return {
    type: 'SALE' as ConsignmentType,
    title: '',
    assetCode: '',
    category: 'RESIDENTIAL' as AssetCategory,
    provinceCode: '330000' as string | undefined,
    cityCode: '330100' as string | undefined,
    districtCode: '330106' as string | undefined,
    address: '',
    area: undefined as number | undefined,
    expectedPrice: undefined as number | undefined,
    expectedRent: undefined as number | undefined,
    ownershipDocs: [] as string[],
    authorizationDoc: '',
    hasCoOwner: false,
    coOwnerConsent: '',
    consignStart: '',
    consignEnd: '',
    remark: ''
  }
}

const form = ref(emptyForm())
const editingId = ref<number | null>(null)
const editStatus = ref<ConsignmentStatus | null>(null)
const isEdit = computed(() => editingId.value !== null)
const showMaterials = computed(() => isEdit.value && editStatus.value !== 'APPLIED')
const canSubmitMaterials = computed(() =>
  isEdit.value && !!editStatus.value && RESUBMITTABLE.includes(editStatus.value)
)
const canReapply = computed(() => isEdit.value && editStatus.value === 'APPLY_REJECTED')
const dialogTitle = computed(() => {
  if (!isEdit.value) return '申请委托'
  if (editStatus.value === 'ACCEPTED') return '补齐材料'
  return '编辑委托'
})

function toForm(row: ConsignmentVO) {
  return {
    type: row.type,
    title: row.title,
    assetCode: row.assetCode,
    category: row.category,
    provinceCode: row.provinceCode,
    cityCode: row.cityCode,
    districtCode: row.districtCode,
    address: row.address,
    area: row.area,
    expectedPrice: row.expectedPrice,
    expectedRent: row.expectedRent,
    ownershipDocs: (row.ownershipDocs || []).slice(),
    authorizationDoc: row.authorizationDoc || '',
    hasCoOwner: row.hasCoOwner,
    coOwnerConsent: row.coOwnerConsent || '',
    consignStart: row.consignStart,
    consignEnd: row.consignEnd,
    remark: row.remark || ''
  }
}

function toPayload() {
  const f = form.value
  return {
    userId: userStore.user?.id,
    type: f.type,
    title: f.title,
    assetCode: f.assetCode,
    category: f.category,
    region: regionEnumOfCity(f.cityCode) as Region,
    provinceCode: f.provinceCode,
    cityCode: f.cityCode,
    districtCode: f.districtCode,
    regionPath: buildRegionPath(f.provinceCode, f.cityCode, f.districtCode),
    address: f.address,
    area: f.area,
    expectedPrice: f.type === 'SALE' ? f.expectedPrice : undefined,
    expectedRent: f.type === 'INVEST' ? f.expectedRent : undefined,
    ownershipDocs: f.ownershipDocs,
    authorizationDoc: f.authorizationDoc,
    hasCoOwner: f.hasCoOwner,
    coOwnerConsent: f.coOwnerConsent || undefined,
    consignStart: f.consignStart,
    consignEnd: f.consignEnd,
    remark: f.remark || undefined
  }
}

/** 委托申请（停用/只读时锁住新申请与重新提交；已有委托单仍可查看撤回） */
const applyLock = computed(() => featureLock('CONSIGNMENT_APPLY'))

function openCreate() {
  if (applyLock.value.locked) {
    ElMessage.warning(applyLock.value.shortTip)
    return
  }
  if (userStore.user?.identityStatus !== 'APPROVED') {
    ElMessage.warning('委托处置需先完成实名认证，产权人身份须与实名信息一致')
    return
  }
  const f = emptyForm()
  f.assetCode = `WT${new Date().getFullYear()}${String(Math.floor(Math.random() * 900000) + 100000)}`
  form.value = f
  editingId.value = null
  editStatus.value = null
  dialogVisible.value = true
}

function openEdit(input: unknown) {
  const row = input as ConsignmentVO
  form.value = toForm(row)
  editingId.value = row.id
  editStatus.value = row.status
  dialogVisible.value = true
}

function onRegionChange(v: { province?: string; city?: string; district?: string }) {
  form.value.provinceCode = v.province
  form.value.cityCode = v.city
  form.value.districtCode = v.district
}

function parseTime(s: string) {
  return s ? (new Date(s.replace(/-/g, '/')).getTime() || 0) : 0
}

function assertBase(): boolean {
  const f = form.value
  if (![f.title, f.assetCode, f.address, f.consignStart, f.consignEnd]
    .every((v) => !!String(v || '').trim())) {
    ElMessage.warning('请填写资产标题、编号、详细地址与委托期限')
    return false
  }
  const start = parseTime(f.consignStart)
  const end = parseTime(f.consignEnd)
  if (!(start < end && end > Date.now())) {
    ElMessage.warning('委托期限不合法：开始 < 截止，且截止须晚于当前时间')
    return false
  }
  return true
}

function assertMaterials(): boolean {
  const f = form.value
  if (!f.ownershipDocs.length || !f.authorizationDoc) {
    ElMessage.warning('请上传权属证明与委托授权书')
    return false
  }
  if (f.hasCoOwner && !f.coOwnerConsent) {
    ElMessage.warning('共有财产须上传共有人同意处置的材料')
    return false
  }
  return true
}

async function onSubmit(action: 'CREATE' | 'SAVE' | 'SUBMIT' | 'REAPPLY') {
  if (!assertBase()) return
  if (action === 'SUBMIT' && !assertMaterials()) return
  submitting.value = true
  try {
    const payload = toPayload()
    if (action === 'CREATE') {
      await submitConsignment(payload)
      ElMessage.success('申请已提交，平台受理通过后会通知你补齐材料')
    } else {
      await updateConsignment(editingId.value!, payload, action)
      ElMessage.success(
        action === 'SAVE' ? '修改已保存'
          : action === 'REAPPLY' ? '申请已重新提交受理'
            : '已提交审核，平台将核验权属与授权材料'
      )
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    submitting.value = false
  }
}

/** 一键重新提交：材料齐全直接送审，缺材料打开表单补齐 */
async function onResubmit(input: unknown) {
  const row = input as ConsignmentVO
  const payload = { ...toForm(row), userId: userStore.user?.id, region: row.region, regionPath: row.regionPath }
  if (!payload.ownershipDocs.length || !payload.authorizationDoc) {
    ElMessage.warning('请先补齐权属证明与委托授权书')
    openEdit(row)
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定将「${row.title}」重新提交平台审核吗？`, '重新提交', { type: 'info' }
    )
  } catch { return }
  submitting.value = true
  try {
    await updateConsignment(row.id, payload, 'SUBMIT')
    ElMessage.success('已重新提交审核')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    submitting.value = false
  }
}

async function onReapply(input: unknown) {
  const row = input as ConsignmentVO
  try {
    await ElMessageBox.confirm(
      `确定将「${row.title}」重新提交受理申请吗？`, '重新申请', { type: 'info' }
    )
  } catch { return }
  submitting.value = true
  try {
    const payload = { ...toForm(row), userId: userStore.user?.id, region: row.region, regionPath: row.regionPath }
    await updateConsignment(row.id, payload, 'REAPPLY')
    ElMessage.success('申请已重新提交')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    submitting.value = false
  }
}

async function onWithdraw(input: unknown) {
  const row = input as ConsignmentVO
  try {
    await ElMessageBox.confirm(
      (row.status === 'PUBLISHED' ? '撤回后资产将同步下架。' : '') +
      '撤回后 3 天内可编辑并重新提交，逾期将自动删除。确认撤回？',
      '撤回委托', { type: 'warning', confirmButtonText: '确认撤回' }
    )
  } catch { return }
  try {
    await withdrawConsignment(row.id)
    ElMessage.success('已撤回，3 天内可编辑并重新提交')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

async function onDelete(input: unknown) {
  const row = input as ConsignmentVO
  try {
    await ElMessageBox.confirm(
      `删除后不可恢复，确认删除「${row.title}」这条委托？`, '删除委托', { type: 'warning' }
    )
  } catch { return }
  try {
    await deleteConsignment(row.id, userStore.user?.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 材料查看 ----------------
const materialVisible = ref(false)
const current = ref<ConsignmentVO | null>(null)
function canPreview(url?: string) {
  return canPreviewImage(url)
}
function previewList(url?: string): string[] {
  return url ? [url] : []
}
function openMaterials(input: unknown) {
  current.value = input as ConsignmentVO
  materialVisible.value = true
}

/** 撤回倒计时（天）；0 表示即将清理 */
function daysLeft(input: unknown): number | null {
  const row = input as ConsignmentVO
  if (row.status !== 'WITHDRAWN' || !row.withdrawnAt) return null
  const t = parseTime(row.withdrawnAt)
  if (!t) return null
  return Math.max(0, Math.ceil((t + 3 * 24 * 3600 * 1000 - Date.now()) / (24 * 3600 * 1000)))
}

const withdrawnRows = computed(() => rows.value.filter((r) => r.status === 'WITHDRAWN'))
const activeCount = computed(() =>
  rows.value.filter((r) => ['APPLIED', 'ACCEPTED', 'SUBMITTED', 'REVIEWING'].includes(r.status)).length
)

async function load() {
  loading.value = true
  try {
    rows.value = await fetchMyConsignments(userStore.user?.id)
  } finally {
    loading.value = false
  }
}

let stop: (() => void) | null = null
onMounted(() => {
  void load()
  stop = onMockDataChange(() => { void load() })
})
onUnmounted(() => { stop?.() })
</script>

<template>
  <div class="consignments">
    <div class="ap-card head">
      <div>
        <h2 class="ap-page-title">我的委托</h2>
        <p class="sub">提交申请，平台受理后补齐材料；核验通过由平台上架。</p>
      </div>
      <div class="head-right">
        <span v-if="activeCount" class="pending">进行中 {{ activeCount }}</span>
        <el-button type="primary" :disabled="applyLock.locked" @click="openCreate">
          {{ applyLock.locked ? '申请已暂停' : '+ 申请委托' }}
        </el-button>
      </div>
    </div>

    <FeatureBanner feature="CONSIGNMENT_APPLY" />

    <el-alert
      v-if="withdrawnRows.length"
      type="warning"
      :closable="false"
      show-icon
      class="purge-alert"
      :title="`有 ${withdrawnRows.length} 条已撤回的委托`"
    >
      <template #default>撤回后 3 天内可编辑并重新提交，逾期将自动删除。</template>
    </el-alert>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column prop="consignNo" label="委托编号" width="155" />
        <el-table-column label="资产" min-width="200">
          <template #default="{ row }">
            <div class="cell-title">{{ row.title }}</div>
            <div class="cell-sub">{{ row.assetCode }} · {{ row.address }}</div>
            <div class="cell-sub">{{ row.consignStart }} 至 {{ row.consignEnd }}</div>
            <div v-if="row.reviewRemark" class="cell-sub reject">审核意见：{{ row.reviewRemark }}</div>
            <div v-if="row.applyRemark" class="cell-sub reject">受理意见：{{ row.applyRemark }}</div>
          </template>
        </el-table-column>
        <el-table-column label="形式" width="70" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.type === 'SALE' ? '出售' : '招商' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="125" align="center">
          <template #default="{ row }">
            <el-tag :type="STATUS_META[row.status as ConsignmentStatus].type as never" size="small" effect="plain">
              {{ STATUS_META[row.status as ConsignmentStatus].label }}
            </el-tag>
            <div v-if="daysLeft(row) !== null" class="cell-sub purge-tip">
              {{ daysLeft(row) === 0 ? '即将自动删除' : `${daysLeft(row)} 天后自动删除` }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right" align="center">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openMaterials(row)">查看</el-button>
            <el-button
              v-if="EDITABLE.includes(row.status)"
              size="small" text type="primary" @click="openEdit(row)"
            >{{ row.status === 'ACCEPTED' ? '补材料' : '编辑' }}</el-button>
            <el-button
              v-if="RESUBMITTABLE.includes(row.status) && row.status !== 'ACCEPTED'"
              size="small" text type="success" @click="onResubmit(row)"
            >{{ applyLock.locked ? '已暂停' : '重新提交' }}</el-button>
            <el-button
              v-if="row.status === 'APPLY_REJECTED'"
              size="small" text type="success" @click="onReapply(row)"
            >重新申请</el-button>
            <el-button
              v-if="WITHDRAWABLE.includes(row.status)"
              size="small" text type="warning" @click="onWithdraw(row)"
            >撤回</el-button>
            <el-button
              v-if="row.status === 'PUBLISHED' && row.listingId"
              size="small" text @click="router.push(`/listings/${row.listingId}`)"
            >前台</el-button>
            <el-button
              v-if="DELETABLE.includes(row.status)"
              size="small" text type="danger" @click="onDelete(row)"
            >删除</el-button>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
      <el-empty v-if="!loading && !rows.length" description="还没有委托记录" :image-size="90">
        <el-button type="primary" :disabled="applyLock.locked" @click="openCreate">申请委托</el-button>
      </el-empty>
    </div>

    <!-- 申请 / 编辑委托 -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="720px" destroy-on-close>
      <el-form :model="form" label-width="120px" class="consign-form">
        <el-form-item label="委托形式" required>
          <el-radio-group v-model="form.type">
            <el-radio value="SALE">出售</el-radio>
            <el-radio value="INVEST">招商</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="资产标题" required>
              <el-input v-model="form.title" placeholder="例如：杭州市西湖区某小区住宅" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="资产编号" required>
              <el-input v-model="form.assetCode" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="资产类型">
              <el-select v-model="form.category" style="width: 100%">
                <el-option v-for="(label, code) in CATEGORY_LABELS" :key="code" :label="label" :value="code" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="建筑面积">
              <el-input-number v-model="form.area" :min="0" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="所在地区">
          <RegionCascader
            :model-value="{ province: form.provinceCode, city: form.cityCode, district: form.districtCode }"
            @change="onRegionChange"
          />
        </el-form-item>
        <el-form-item label="详细地址" required>
          <el-input v-model="form.address" />
        </el-form-item>
        <el-form-item v-if="form.type === 'SALE'" label="期望售价">
          <el-input-number v-model="form.expectedPrice" :min="0" :precision="2" :controls="false" style="width: 200px" />
          <span class="unit">万元</span>
        </el-form-item>
        <el-form-item v-else label="期望租金">
          <el-input-number v-model="form.expectedRent" :min="0" :precision="2" :controls="false" style="width: 200px" />
          <span class="unit">元/㎡/月</span>
        </el-form-item>
        <el-form-item label="委托期限" required>
          <el-date-picker
            v-model="form.consignStart"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="开始时间"
            style="width: 200px"
          />
          <span class="dash">至</span>
          <el-date-picker
            v-model="form.consignEnd"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="截止时间"
            style="width: 200px"
          />
        </el-form-item>

        <el-alert
          v-if="!showMaterials"
          type="info"
          :closable="false"
          show-icon
          class="mat-tip"
          title="申请阶段只需填写资产信息"
        >
          <template #default>平台受理通过后，再补充权属证明与委托授权书并提交审核。</template>
        </el-alert>

        <template v-if="showMaterials">
          <el-form-item label="共有财产">
            <el-switch v-model="form.hasCoOwner" />
            <span class="cell-sub">共有财产须上传共有人同意处置的材料</span>
          </el-form-item>
          <el-form-item label="权属证明" required>
            <FileUpload
              v-model="form.ownershipDocs"
              multiple
              biz-type="OTHER"
              button-text="上传权属证明"
              tip="不动产权证 / 房产证等，可多份"
            />
          </el-form-item>
          <el-form-item label="委托授权书" required>
            <FileUpload
              v-model="form.authorizationDoc"
              biz-type="AUTH_LETTER"
              button-text="上传委托授权书"
            />
          </el-form-item>
          <el-form-item v-if="form.hasCoOwner" label="共有人同意材料" required>
            <FileUpload
              v-model="form.coOwnerConsent"
              biz-type="OTHER"
              button-text="上传共有人同意材料"
            />
          </el-form-item>
        </template>

        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="选填" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button v-if="isEdit" :loading="submitting" :disabled="applyLock.locked" @click="onSubmit('SAVE')">保存修改</el-button>
        <el-button v-if="!isEdit" type="primary" :loading="submitting" :disabled="applyLock.locked" @click="onSubmit('CREATE')">{{ applyLock.locked ? '提交已暂停' : '提交申请' }}</el-button>
        <el-button v-if="canSubmitMaterials" type="primary" :loading="submitting" @click="onSubmit('SUBMIT')">
          {{ editStatus === 'ACCEPTED' ? '提交材料并送审' : '重新提交审核' }}
        </el-button>
        <el-button v-if="canReapply" type="primary" :loading="submitting" :disabled="applyLock.locked" @click="onSubmit('REAPPLY')">{{ applyLock.locked ? '提交已暂停' : '重新提交申请' }}</el-button>
      </template>
    </el-dialog>

    <!-- 查看材料 -->
    <el-dialog v-model="materialVisible" title="委托详情" width="640px" align-center class="ap-modal">
      <template v-if="current">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="委托编号">{{ current.consignNo }}</el-descriptions-item>
          <el-descriptions-item label="产权人">{{ current.ownerName }}</el-descriptions-item>
          <el-descriptions-item label="证件号（脱敏）">{{ current.idCardMasked }}</el-descriptions-item>
          <el-descriptions-item label="资产编号">{{ current.assetCode }}</el-descriptions-item>
          <el-descriptions-item label="委托期限">{{ current.consignStart }} 至 {{ current.consignEnd }}</el-descriptions-item>
          <el-descriptions-item label="共有财产">{{ current.hasCoOwner ? '是' : '否' }}</el-descriptions-item>
          <el-descriptions-item v-if="current.applyRemark" label="受理意见">{{ current.applyRemark }}</el-descriptions-item>
          <el-descriptions-item v-if="current.reviewRemark" label="审核意见">{{ current.reviewRemark }}</el-descriptions-item>
          <el-descriptions-item v-if="current.withdrawnAt" label="撤回时间">{{ current.withdrawnAt }}</el-descriptions-item>
        </el-descriptions>
        <template v-if="!current.ownershipDocs?.length && !current.authorizationDoc">
          <p class="no-material">申请受理后补充权属证明与委托授权书。</p>
        </template>
        <template v-else>
          <h3 class="mat-title">权属证明</h3>
          <div class="mat-list">
            <div v-for="(u, i) in current.ownershipDocs" :key="i" class="mat-item">
              <el-image v-if="canPreview(u)" :src="u" :preview-src-list="previewList(u)" fit="cover" class="mat-img" preview-teleported />
              <span v-else class="cell-sub">文件 {{ i + 1 }}（暂不支持在线预览）</span>
            </div>
            <span v-if="!current.ownershipDocs?.length" class="cell-sub">尚未上传</span>
          </div>
          <h3 class="mat-title">委托授权书</h3>
          <div class="mat-list">
            <el-image v-if="canPreview(current.authorizationDoc)" :src="current.authorizationDoc" :preview-src-list="previewList(current.authorizationDoc)" fit="cover" class="mat-img" preview-teleported />
            <span v-else class="cell-sub">尚未上传，或不支持在线预览</span>
          </div>
          <template v-if="current.hasCoOwner">
            <h3 class="mat-title">共有人同意材料</h3>
            <el-image v-if="canPreview(current.coOwnerConsent)" :src="current.coOwnerConsent || ''" :preview-src-list="previewList(current.coOwnerConsent)" fit="cover" class="mat-img" preview-teleported />
            <span v-else class="cell-sub">尚未上传</span>
          </template>
        </template>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.consignments { display: flex; flex-direction: column; gap: 14px; }
.head { display: flex; justify-content: space-between; align-items: center; gap: 16px; flex-wrap: wrap; }
.head-right { display: flex; align-items: center; gap: 12px; }
.sub { margin: 6px 0 0; font-size: 13px; color: var(--ap-text-secondary); }
.pending { font-size: 13px; color: #d97706; }
.purge-alert { margin-bottom: 0; }
.cell-title { font-weight: 600; }
.cell-sub { font-size: 12px; color: var(--ap-text-secondary); }
.cell-sub.reject { color: #dc2626; }
.purge-tip { color: #d97706; margin-top: 4px; line-height: 1.3; white-space: nowrap; }
/* 操作列尽量一行放完，避免最后一个按钮掉到第二行 */
.consignments :deep(.ap-table .el-button.is-text) { padding-left: 4px; padding-right: 4px; }
.dash { margin: 0 10px; color: var(--ap-text-secondary); }
.unit { margin-left: 10px; font-size: 13px; color: var(--ap-text-secondary); white-space: nowrap; }
.mat-tip { margin: 0 0 4px; }
.no-material { margin-top: 16px; font-size: 13px; color: var(--ap-text-secondary); }
.mat-title { font-size: 13px; font-weight: 600; margin: 16px 0 8px; }
.mat-list { display: flex; gap: 10px; flex-wrap: wrap; }
.mat-item { display: flex; flex-direction: column; gap: 4px; }
.mat-img { width: 150px; height: 110px; border: 1px solid var(--ap-border); border-radius: 6px; }
/* label 一律单行，避免长单位把文字挤成竖排并与输入框重叠 */
.consign-form :deep(.el-form-item__label) { white-space: nowrap; }
</style>

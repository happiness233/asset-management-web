<script setup lang="ts">
/**
 * 审核中心 · 委托审核面板
 *
 * 两段式：先受理个人委托申请（APPLIED），受理通过后用户补齐材料并提交审核
 * （SUBMITTED / REVIEWING），平台核验通过再由平台生成 listing 上架。个人不直接发布。
 */
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminConsignments, acceptConsignment, reviewConsignment, onMockDataChange,
  type ConsignmentVO, type ConsignmentStatus
} from '@/api'
import { canPreviewImage } from '@/utils/media'
import EmptyState from '@/components/EmptyState.vue'

const loading = ref(true)
const rows = ref<ConsignmentVO[]>([])
const onlyPending = ref(true)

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

const PENDING = ['APPLIED', 'SUBMITTED', 'REVIEWING']
const shown = computed(() =>
  onlyPending.value ? rows.value.filter((r) => PENDING.includes(r.status)) : rows.value
)
const pendingCount = computed(() => rows.value.filter((r) => PENDING.includes(r.status)).length)
const applyCount = computed(() => rows.value.filter((r) => r.status === 'APPLIED').length)

async function load() {
  loading.value = true
  try {
    rows.value = await fetchAdminConsignments()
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

// ---------------- 受理 / 审核抽屉 ----------------
const drawerVisible = ref(false)
const current = ref<ConsignmentVO | null>(null)
const submitting = ref(false)
const isApplication = computed(() => current.value?.status === 'APPLIED')
const drawerTitle = computed(() => isApplication.value ? '委托申请受理' : '委托审核')

function canPreview(url?: string) {
  return canPreviewImage(url)
}
function previewList(url?: string): string[] {
  return url ? [url] : []
}

function openReview(input: unknown) {
  current.value = input as ConsignmentVO
  drawerVisible.value = true
}

async function onReview(approved: boolean) {
  if (!current.value) return
  const isApply = isApplication.value
  let remark = ''
  if (!approved) {
    try {
      const r = await ElMessageBox.prompt(
        isApply ? '不予受理须填写原因，用户需要知道如何调整' : '驳回必须填写原因，用户需要知道补什么材料',
        isApply ? '不予受理' : '驳回委托',
        {
          inputPlaceholder: isApply
            ? '例如：标的类型暂不承接 / 资产编号重复 / 信息不完整'
            : '例如：权属证明不清晰 / 委托授权书未签字 / 产权人与实名不一致',
          inputValidator: (v) => (v && v.trim() ? true : '请填写原因')
        }
      )
      remark = r.value
    } catch { return }
  }
  submitting.value = true
  try {
    if (isApply) {
      await acceptConsignment(current.value.id, approved, remark)
      ElMessage.success(approved ? '已受理，已通知用户补齐材料' : '已不予受理并通知用户')
    } else {
      await reviewConsignment(current.value.id, approved, remark)
      ElMessage.success(approved ? '已通过，平台已生成并上架资产' : '已驳回并通知用户')
    }
    drawerVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="consign-panel">
    <div class="queue-head">
      <span class="tip">先受理申请，再核验权属与授权材料；通过后由平台上架</span>
      <div class="head-right">
        <el-checkbox v-model="onlyPending" label="只看待处理" />
        <span class="count">待处理 {{ pendingCount }} 项（待受理 {{ applyCount }}）</span>
      </div>
    </div>

    <el-table v-loading="loading" :data="shown" stripe class="ap-table" style="width: 100%">
      <el-table-column prop="consignNo" label="委托编号" width="180" />
      <el-table-column label="资产 / 产权人" min-width="230">
        <template #default="{ row }">
          <div class="obj-title">{{ row.title }}</div>
          <div class="obj-sub">{{ row.ownerName }} · {{ row.assetCode }} · {{ row.address }}</div>
        </template>
      </el-table-column>
      <el-table-column label="形式" width="80" align="center">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ row.type === 'SALE' ? '出售' : '招商' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100" align="center">
        <template #default="{ row }">
          <el-tag :type="STATUS_META[row.status as ConsignmentStatus].type as never" size="small" effect="plain">
            {{ STATUS_META[row.status as ConsignmentStatus].label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="委托期限" width="185">
        <template #default="{ row }">
          <div>{{ row.consignStart }}</div>
          <div class="obj-sub">至 {{ row.consignEnd }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="submittedAt" label="提交时间" width="170" />
      <el-table-column label="操作" width="110" fixed="right" align="center">
        <template #default="{ row }">
          <el-button
            v-if="PENDING.includes(row.status)"
            type="primary"
            size="small"
            @click="openReview(row)"
          >{{ row.status === 'APPLIED' ? '受理' : '审核' }}</el-button>
          <span v-else class="obj-sub">已处理</span>
        </template>
      </el-table-column>
    
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
    <el-empty v-if="!loading && !shown.length" description="暂无待处理的委托" :image-size="80" />

    <el-dialog v-model="drawerVisible" :title="drawerTitle" width="780px" align-center class="ap-modal">
      <template v-if="current">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="委托编号">{{ current.consignNo }}</el-descriptions-item>
          <el-descriptions-item label="形式">{{ current.type === 'SALE' ? '出售' : '招商' }}</el-descriptions-item>
          <el-descriptions-item label="产权人">{{ current.ownerName }}</el-descriptions-item>
          <el-descriptions-item label="证件号（脱敏）">{{ current.idCardMasked }}</el-descriptions-item>
          <el-descriptions-item label="资产编号">{{ current.assetCode }}</el-descriptions-item>
          <el-descriptions-item label="资产类型">{{ current.category }}</el-descriptions-item>
          <el-descriptions-item label="详细地址" :span="2">{{ current.address }}</el-descriptions-item>
          <el-descriptions-item label="委托开始">{{ current.consignStart }}</el-descriptions-item>
          <el-descriptions-item label="委托截止">{{ current.consignEnd }}</el-descriptions-item>
          <el-descriptions-item label="共有财产">
            {{ current.hasCoOwner ? '是（需核对同意材料）' : '否' }}
          </el-descriptions-item>
          <el-descriptions-item label="期望价格">
            {{ current.type === 'SALE' ? (current.expectedPrice ?? '—') : (current.expectedRent ?? '—') }}
          </el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">{{ current.remark || '—' }}</el-descriptions-item>
        </el-descriptions>

        <!-- 申请受理阶段：只看基础信息，材料由受理通过后再补 -->
        <template v-if="isApplication">
          <h3 class="sec-title">受理要点</h3>
          <ul class="check-list">
            <li>标的类型与地区在平台承接范围内</li>
            <li>产权人已实名认证，资产编号无重复委托</li>
            <li>委托期限有效；受理后通知用户补齐权属与授权材料</li>
          </ul>
        </template>
        <template v-else>
          <h3 class="sec-title">权属证明</h3>
          <div class="mat-list">
            <el-image
              v-for="(u, i) in current.ownershipDocs"
              :key="i"
              v-show="canPreview(u)"
              :src="u"
              :preview-src-list="previewList(u)"
              fit="cover"
              class="mat-img"
              preview-teleported
            />
            <span v-if="!current.ownershipDocs?.some(canPreview)" class="obj-sub">请到提交页查看</span>
          </div>

          <h3 class="sec-title">委托授权书</h3>
          <div class="mat-list">
            <el-image
              v-if="canPreview(current.authorizationDoc)"
              :src="current.authorizationDoc"
              :preview-src-list="previewList(current.authorizationDoc)"
              fit="cover"
              class="mat-img"
              preview-teleported
            />
            <span v-else class="obj-sub">请到提交页查看</span>
          </div>

          <template v-if="current.hasCoOwner">
            <h3 class="sec-title">共有人同意材料</h3>
            <el-image
              v-if="canPreview(current.coOwnerConsent)"
              :src="current.coOwnerConsent || ''"
              :preview-src-list="previewList(current.coOwnerConsent)"
              fit="cover"
              class="mat-img"
              preview-teleported
            />
            <span v-else class="obj-sub">请到提交页查看</span>
          </template>

          <h3 class="sec-title">核验要点</h3>
          <ul class="check-list">
            <li>产权人姓名与实名认证信息一致</li>
            <li>权属证明真实有效，标的无重复委托</li>
            <li>委托授权书已签字，授权范围与期限覆盖本次委托</li>
            <li v-if="current.hasCoOwner">共有人同意处置材料齐全</li>
          </ul>
        </template>

        <div class="actions">
          <template v-if="isApplication">
            <el-button type="success" :loading="submitting" @click="onReview(true)">准予受理</el-button>
            <el-button type="danger" plain :loading="submitting" @click="onReview(false)">不予受理</el-button>
          </template>
          <template v-else>
            <el-button type="success" :loading="submitting" @click="onReview(true)">通过并上架</el-button>
            <el-button type="danger" plain :loading="submitting" @click="onReview(false)">驳回</el-button>
          </template>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.queue-head { display: flex; justify-content: space-between; align-items: center; gap: 16px; margin-bottom: 10px; flex-wrap: wrap; }
.head-right { display: flex; align-items: center; gap: 14px; }
.tip, .count, .obj-sub { font-size: 12px; color: var(--ap-text-secondary); }
.obj-title { font-weight: 600; }
.sec-title { font-size: 13px; font-weight: 600; margin: 16px 0 8px; }
.mat-list { display: flex; gap: 10px; flex-wrap: wrap; }
.mat-img { width: 150px; height: 110px; border: 1px solid var(--ap-border); border-radius: 6px; }
.check-list { margin: 0; padding-left: 18px; font-size: 13px; line-height: 1.9; color: var(--ap-text-secondary); }
.actions { margin-top: 20px; display: flex; gap: 10px; }
</style>

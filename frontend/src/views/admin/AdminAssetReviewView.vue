<script setup lang="ts">
/**
 * 后台：资产审核
 *
 * 企业自主发布的资产必须经平台审核后才能上架，防止发布不实信息。
 * 审核要点：权属材料、价格是否真实、联系方式是否有效、是否重复发布。
 */
import { ref, computed, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchReviewListings, reviewListing, formatPrice,
  CATEGORY_LABELS, assetRegionText,
  type ListingVO, type AssetCategory, type ReviewStatus
} from '@/api'
import TypeTag from '@/components/TypeTag.vue'
import { onMockDataChange } from '@/api'
import { featureLock } from '@/utils/features'
import { withReadOnly, useReadOnly } from '@/utils/readonly'
import EmptyState from '@/components/EmptyState.vue'

const loading = ref(true)
const rows = ref<ListingVO[]>([])
const activeTab = ref<'' | ReviewStatus>('PENDING')

const STATUS_META: Record<ReviewStatus, { label: string; type: string }> = {
  NONE: { label: '无需审核', type: 'info' },
  PENDING: { label: '待审核', type: 'warning' },
  APPROVED: { label: '已通过', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' }
}

const TABS: { value: '' | ReviewStatus; label: string }[] = [
  { value: 'PENDING', label: '待审核' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' },
  { value: '', label: '全部' }
]

const pendingCount = computed(
  () => rows.value.filter((r) => r.reviewStatus === 'PENDING').length
)

async function load() {
  loading.value = true
  try {
    rows.value = await fetchReviewListings(activeTab.value)
  } finally {
    loading.value = false
  }
}

function onTabChange() {
  load()
}

function asListing(row: unknown): ListingVO {
  return row as ListingVO
}
function rowPrice(row: unknown): string {
  return formatPrice(asListing(row))
}
function statusOf(row: unknown): ReviewStatus {
  return (asListing(row).reviewStatus || 'NONE') as ReviewStatus
}

// ---------------- 审核抽屉 ----------------
const drawerVisible = ref(false)
const current = ref<ListingVO | null>(null)
const remark = ref('')
const submitting = ref(false)

function openReview(row: unknown) {
  current.value = asListing(row)
  remark.value = ''
  drawerVisible.value = true
}

/** 功能开关：资产审核被停用/只读时，通过/驳回都要锁住；账号只读时同样锁住 */
const reviewLock = computed(() => withReadOnly(featureLock('ADMIN_REVIEW')))
/** 只读账号：服务端不下发权属证明材料，页面给明确说明而不是显示「未上传」 */
const ro = useReadOnly()

async function onApprove() {
  if (!current.value) return
  if (reviewLock.value.locked) {
    ElMessage.warning(reviewLock.value.shortTip)
    return
  }
  await ElMessageBox.confirm(
    `确认通过「${current.value.title}」的审核并上架？通过后该资产将立即在前台展示。`,
    '审核通过',
    { type: 'success' }
  )
  submitting.value = true
  try {
    await reviewListing(current.value.id, true)
    ElMessage.success('已通过审核并上架')
    drawerVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function onReject() {
  if (!current.value) return
  if (reviewLock.value.locked) {
    ElMessage.warning(reviewLock.value.shortTip)
    return
  }
  if (!remark.value.trim()) {
    ElMessage.warning('请填写驳回原因，便于企业修改后重新提交')
    return
  }
  submitting.value = true
  try {
    await reviewListing(current.value.id, false, remark.value.trim())
    ElMessage.success('已驳回')
    drawerVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

/** 审核要点清单 */
/** 材料地址能否预览（data URL / 内置 svg 可以；blob 只在提交页有效） */
function canPreview(url?: string): boolean {
  return !!url && (url.startsWith('data:image/') || /.(svg|png|jpe?g|webp|gif)$/i.test(url))
}

/** el-image 预览列表 */
function previewList(urls?: string[]): string[] {
  return (urls || []).filter((u) => canPreview(u))
}

const COMMON_CHECK_POINTS = [
  '是否存在重复发布或已处置未下架',
  '发布方身份与认证信息一致'
]
const SALE_CHECK_POINTS = [
  '权属材料是否齐全（产权证 / 授权处置文件）',
  '价格是否明显偏离市场（防止虚假低价引流）',
  '联系方式是否真实有效（与认证信息一致）'
]
const FORECLOSURE_CHECK_POINTS = [
  '法院公告、执行裁定书等处置依据是否齐全',
  '处置法院名称与案号是否可核验',
  '起拍价、保证金、评估价是否与公告一致',
  '报名开始 < 报名截止 ≤ 开拍时间，时间窗是否合法',
  '保证金金额是否在合理区间（小于起拍价）'
]
const CHECK_POINTS = computed(() => {
  const t = current.value?.publishType
  return [
    ...(t === 'FORECLOSURE' ? FORECLOSURE_CHECK_POINTS : SALE_CHECK_POINTS),
    ...COMMON_CHECK_POINTS
  ]
})

load()

// 数据变更通知：本页写操作后自动刷新列表/角标
onUnmounted(onMockDataChange(load))

</script>

<template>
  <div class="asset-review">
    <div class="page-head">
      <h2 class="ap-page-title">资产审核</h2>
      <el-tag v-if="pendingCount" type="warning" effect="dark">
        待审核 {{ pendingCount }} 条
      </el-tag>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="explain"
      title="企业自主发布的资产需审核通过后上架"
    />

    <div class="ap-card">
      <el-radio-group v-model="activeTab" size="default" class="tabs" @change="onTabChange">
        <el-radio-button v-for="t in TABS" :key="t.value" :value="t.value">
          {{ t.label }}
        </el-radio-button>
      </el-radio-group>

      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column prop="asset.assetCode" label="资产编号" width="108" />
        <el-table-column label="发布标题" min-width="200">
          <template #default="{ row }">
            <div class="cell-title">{{ row.title }}</div>
            <div class="cell-sub">{{ row.asset.address }}</div>
          </template>
        </el-table-column>
        <el-table-column label="形式" width="70" align="center">
          <template #default="{ row }"><TypeTag :type="row.publishType" size="small" /></template>
        </el-table-column>
        <el-table-column label="类型" width="82">
          <template #default="{ row }">{{ CATEGORY_LABELS[row.asset.category as AssetCategory] }}</template>
        </el-table-column>
        <el-table-column label="地区" width="74">
          <template #default="{ row }">{{ assetRegionText(row.asset) }}</template>
        </el-table-column>
        <el-table-column label="价格" width="120">
          <template #default="{ row }">{{ rowPrice(row) }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="150">
          <template #default="{ row }">{{ row.submittedReviewAt || row.publishedAt }}</template>
        </el-table-column>
        <el-table-column label="材料" width="86" align="center">
          <template #default="{ row }">
            <el-tag v-if="(row.asset.ownershipDocs || []).length" type="success" size="small">已上传</el-tag>
            <el-tag v-else type="danger" size="small">缺材料</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="审核状态" width="92" align="center">
          <template #default="{ row }">
            <el-tag :type="STATUS_META[statusOf(row)].type as never" size="small">
              {{ STATUS_META[statusOf(row)].label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="112" fixed="right">
          <template #default="{ row }">
            <el-button
              text
              type="primary"
              size="small"
              @click="openReview(row)"
            >{{ statusOf(row) === 'PENDING' ? '去审核' : '查看' }}</el-button>
            <el-button
              v-if="statusOf(row) === 'APPROVED'"
              text
              size="small"
              @click="$router.push(`/listings/${row.id}`)"
            >前台</el-button>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>

      <el-empty
        v-if="!loading && !rows.length"
        :description="activeTab === 'PENDING' ? '暂无待审核资产' : '暂无记录'"
        :image-size="90"
      />
    </div>

    <!-- 审核抽屉 -->
    <el-dialog v-model="drawerVisible" title="资产审核" width="780px" align-center class="ap-modal">
      <template v-if="current">
        <el-descriptions :column="1" border class="desc">
          <el-descriptions-item label="资产编号">{{ current.asset.assetCode }}</el-descriptions-item>
          <el-descriptions-item label="发布标题">{{ current.title }}</el-descriptions-item>
          <el-descriptions-item label="发布形式">
            <TypeTag :type="current.publishType" size="small" />
          </el-descriptions-item>
          <el-descriptions-item label="资产类型">
            {{ CATEGORY_LABELS[current.asset.category] }} · {{ assetRegionText(current.asset) }}
          </el-descriptions-item>
          <el-descriptions-item label="面积 / 楼层">
            {{ current.asset.area }} ㎡ · {{ current.asset.floorInfo || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="价格">{{ formatPrice(current) }}</el-descriptions-item>
          <el-descriptions-item label="详细地址">{{ current.asset.address }}</el-descriptions-item>
          <el-descriptions-item label="权属人">{{ current.asset.ownerName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="发布方">
            <el-tag
              :type="current.ownerAccountId && current.ownerAccountId !== 1 ? 'warning' : 'info'"
              size="small"
              effect="plain"
            >{{ current.ownerAccountName || (current.ownerAccountId === 1 ? '平台运营' : '企业用户') }}</el-tag>
            <span class="cell-sub">
              {{ current.ownerAccountId && current.ownerAccountId !== 1
                ? '（企业自主发布，需逐条审核）'
                : '（平台运营发布，免审）' }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="提交时间">
            {{ current.submittedReviewAt || current.publishedAt }}
          </el-descriptions-item>
          <el-descriptions-item label="审核状态">
            <el-tag
              :type="STATUS_META[(current.reviewStatus || 'NONE') as ReviewStatus].type as never"
              size="small"
            >
              {{ STATUS_META[(current.reviewStatus || 'NONE') as ReviewStatus].label }}
            </el-tag>
            <span v-if="current.reviewRemark" class="reject-reason">
              驳回原因：{{ current.reviewRemark }}
            </span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 法拍要素：没有这些无法判断是否与实际公告一致 -->
        <template v-if="current.publishType === 'FORECLOSURE'">
          <h3 class="sec-title">法拍要素</h3>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="起拍价">{{ current.startPrice ?? '-' }} 万元</el-descriptions-item>
            <el-descriptions-item label="保证金">{{ current.deposit ?? '-' }} 万元</el-descriptions-item>
            <el-descriptions-item label="报名起止">
              {{ current.signupStart || '-' }} ~ {{ current.signupEnd || '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="开拍时间">{{ current.auctionTime || '-' }}</el-descriptions-item>
            <el-descriptions-item label="执行法院">{{ current.courtName || '-' }}</el-descriptions-item>
            <el-descriptions-item label="案号">{{ current.caseNo || '-' }}</el-descriptions-item>
          </el-descriptions>
        </template>

        <!-- 招商条款 -->
        <template v-else-if="current.publishType === 'INVEST'">
          <h3 class="sec-title">招商条款</h3>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="租金">
              {{ current.rentPrice ?? '-' }} {{ current.rentUnit || '' }}
            </el-descriptions-item>
            <el-descriptions-item label="租期">{{ current.leaseTerm || '-' }}</el-descriptions-item>
            <el-descriptions-item label="招商条件" :span="2">
              {{ current.investCondition || '-' }}
            </el-descriptions-item>
          </el-descriptions>
        </template>

        <!-- 权属证明材料：审核的核心依据 -->
        <h3 class="sec-title">权属证明材料</h3>
        <el-alert v-if="ro.isReadOnly" type="warning" :closable="false" show-icon
                  class="material-readonly-tip" title="只读账号不展示权属证明材料"
                  description="服务端已拦截材料下发；如需核对材料请用有审核权限的非只读账号。" />
        <div v-if="previewList(current.asset.ownershipDocs).length" class="docs">
          <el-image
            v-for="(doc, i) in previewList(current.asset.ownershipDocs)"
            :key="i"
            :src="doc"
            :preview-src-list="previewList(current.asset.ownershipDocs)"
            :initial-index="i"
            fit="cover"
            :preview-teleported="true"
            class="doc-img"
          />
          <span class="cell-sub">共 {{ previewList(current.asset.ownershipDocs).length }} 份 · 点击放大</span>
        </div>
        <el-tag v-else type="danger" size="small">未上传权属证明材料</el-tag>

        <el-alert
          v-if="current.reviewStatus === 'PENDING' && !previewList(current.asset.ownershipDocs).length"
          type="warning"
          :closable="false"
          show-icon
          class="material-warn"
          title="缺少权属证明材料，不建议通过"
        >
          <template #default>请驳回并要求企业补充房产证 / 土地证 / 法院裁定书等材料后重新提交。</template>
        </el-alert>

        <!-- 资产图片 -->
        <h3 class="sec-title">资产图片</h3>
        <div class="images">
          <img
            v-for="(img, i) in current.asset.images"
            :key="i"
            :src="img"
            class="image"
            :alt="`资产图片 ${i + 1}`"
          />
        </div>

        <!-- 描述 -->
        <h3 class="sec-title">资产描述</h3>
        <p class="description">{{ current.asset.description || '（未填写）' }}</p>

        <!-- 审核要点 -->
        <h3 class="sec-title">审核要点</h3>
        <ul class="check-list">
          <li v-for="p in CHECK_POINTS" :key="p">{{ p }}</li>
        </ul>

        <!-- 审核操作 -->
        <template v-if="current.reviewStatus === 'PENDING'">
          <h3 class="sec-title">审核意见</h3>
          <el-input
            v-model="remark"
            type="textarea"
            :rows="3"
            placeholder="驳回时必填，例如：缺少产权证明材料 / 价格明显偏低疑似引流 / 联系方式无效"
          />
          <div class="actions">
            <el-button type="success" :loading="submitting" :disabled="reviewLock.locked" @click="onApprove">
              通过并上架
            </el-button>
            <el-button type="danger" plain :loading="submitting" :disabled="reviewLock.locked" @click="onReject">
              驳 回
            </el-button>
          </div>
        </template>
        <el-alert
          v-else
          class="done-tip"
          type="success"
          :closable="false"
          :title="`该资产审核已${STATUS_META[(current.reviewStatus || 'NONE') as ReviewStatus].label}`"
        />
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>

/* 只读账号材料提示：放在材料标题下，明确"为什么看不到证件照" */
.material-readonly-tip {
  margin: 6px 0 10px;
}

.asset-review {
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

.tabs {
  margin-bottom: 16px;
}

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
}

.desc {
  margin-bottom: 8px;
}

.sec-title {
  margin: 20px 0 12px;
  font-size: 14px;
  padding-left: 8px;
  border-left: 3px solid var(--ap-primary);
}

.docs {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.doc-img {
  width: 132px;
  height: 92px;
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-border);
  cursor: zoom-in;
}

.material-warn {
  margin: 12px 0 4px;
  align-items: flex-start;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.images {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.image {
  width: 150px;
  height: 100px;
  object-fit: cover;
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-border);
}

.description {
  margin: 0;
  line-height: 1.9;
  font-size: 13px;
  color: var(--ap-text);
  white-space: pre-line;
  background: var(--ap-bg);
  padding: 12px;
  border-radius: var(--ap-radius);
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
</style>

<script setup lang="ts">
/**
 * 后台：法拍场次详情
 *
 * 列表只负责"找场次"，场次条款、法院裁定与报名名单都在详情页：
 *   · 报名名单是场次的从属数据，混在列表页会让页面又长又难扫；
 *   · 录入结果 / 编辑 / 重新开拍 / 删除都针对单个场次，放在详情页更符合心智；
 *   · 列表卡片整卡可点，详情页负责全部操作，入口唯一。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import ListingPublishDialog from '@/components/ListingPublishDialog.vue'
import {
  fetchAuctionSession, fetchAdminAuctionSignups, reviewAuctionSignup,
  recordAuctionResult, reopenAuctionSession, deleteAuctionSession, fetchAdminListingById,
  AUCTION_STATUS_LABELS, AUCTION_SIGNUP_LABELS,
  type AuctionSessionView, type AuctionSignup, type AuctionOutcome, type ListingVO
} from '@/api'
import { useReadOnly } from '@/utils/readonly'
import StatusTag from '@/components/StatusTag.vue'
import EmptyState from '@/components/EmptyState.vue'

const route = useRoute()
const router = useRouter()
/** 账号级只读：能看场次与报名名单，不能编辑/录入结果/审核报名（服务端 403） */
const ro = useReadOnly()

const loading = ref(true)
const session = ref<AuctionSessionView | null>(null)
const signups = ref<AuctionSignup[]>([])
const sessionId = computed(() => Number(route.params.id))

const STATUS_TYPE: Record<string, string> = {
  ANNOUNCED: 'info', SIGNUP_OPEN: 'danger', SIGNUP_CLOSED: 'warning',
  AUCTION_ONGOING: 'warning', ENDED: 'info'
}
const SIGNUP_TYPE: Record<string, string> = {
  PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', CANCELED: 'info'
}

const approvedBuyers = computed(() => signups.value.filter((u) => u.signupStatus === 'APPROVED'))

function maskPhone(phone?: string): string {
  if (!phone) return '—'
  return phone.length >= 7 ? `${phone.slice(0, 3)}****${phone.slice(-4)}` : phone
}

function asSignup(row: unknown): AuctionSignup {
  return row as AuctionSignup
}

function resultText(row: AuctionSessionView): string {
  if (!row.result) return '尚未录入'
  if (row.result.outcome === 'SOLD') return `成交 · ${row.result.dealPrice} 万元`
  return row.result.outcome === 'UNSOLD' ? '流拍' : '法院撤回'
}

function roundLabel(round?: number): string {
  if (round === 1) return '一拍'
  if (round === 2) return '二拍'
  if (round === 3) return '变卖'
  return `第 ${round ?? '?'} 轮`
}

function outcomeLabel(outcome?: string): string {
  if (outcome === 'SOLD') return '成交'
  if (outcome === 'UNSOLD') return '流拍'
  if (outcome === 'WITHDRAWN') return '撤回'
  return '进行中'
}

async function load() {
  if (!sessionId.value) return
  loading.value = true
  try {
    const [s, list] = await Promise.all([
      fetchAuctionSession(sessionId.value),
      fetchAdminAuctionSignups(sessionId.value)
    ])
    session.value = s
    signups.value = list
  } finally {
    loading.value = false
  }
}

onMounted(load)

// ---------------- 报名审核 ----------------
async function onReview(row: AuctionSignup, approved: boolean) {
  let remark = ''
  if (!approved) {
    try {
      const r = await ElMessageBox.prompt('驳回必须填写原因，用户会收到通知', '驳回报名', {
        inputPlaceholder: '例如：证件与实名信息不一致 / 未提供保证金凭证',
        inputValidator: (v) => (v && v.trim() ? true : '请填写驳回原因')
      })
      remark = r.value
    } catch { return }
  }
  try {
    await reviewAuctionSignup(row.id, approved, remark)
    ElMessage.success(approved ? '报名已通过，已分配竞买号' : '已驳回并通知用户')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 结果录入 ----------------
const resultVisible = ref(false)
const resultForm = ref<{ outcome: AuctionOutcome; dealPrice?: number; buyerSignupId?: number }>({
  outcome: 'SOLD'
})

function openResult() {
  if (!session.value) return
  resultForm.value = {
    outcome: 'SOLD',
    dealPrice: session.value.result?.dealPrice,
    buyerSignupId: session.value.result?.buyerSignupId
  }
  resultVisible.value = true
}

async function submitResult() {
  if (!session.value) return
  try {
    await recordAuctionResult(
      session.value.id,
      resultForm.value.outcome,
      resultForm.value.dealPrice,
      resultForm.value.buyerSignupId
    )
    ElMessage.success('法院裁定结果已录入')
    resultVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '录入失败')
  }
}

// ---------------- 编辑场次 ----------------
const editVisible = ref(false)
const editingListing = ref<ListingVO | null>(null)

async function openEdit() {
  if (!session.value) return
  const listing = await fetchAdminListingById(session.value.listingId)
  if (!listing) {
    ElMessage.error('关联的法拍公告不存在或已删除，无法编辑')
    return
  }
  editingListing.value = listing
  editVisible.value = true
}

// ---------------- 重新开拍 / 删除 ----------------
async function onReopen() {
  if (!session.value) return
  try {
    await ElMessageBox.confirm('流拍后可开启下一轮（二拍 / 变卖），将生成新场次并重新开放报名。', '重新开拍', { type: 'warning' })
  } catch { return }
  try {
    await reopenAuctionSession(session.value.id)
    ElMessage.success('已开启下一轮')
    await router.push('/admin/auctions')
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

async function onDelete() {
  if (!session.value) return
  let reason = ''
  try {
    const res = await ElMessageBox.prompt(
      '将删除该场次与报名名单，并同步下架关联法拍公告；记录不再展示，操作会写入审计日志。可填写删除说明（选填）。',
      '删除已撤回场次',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        inputPlaceholder: '选填，例如：法院撤回执行裁定'
      }
    )
    reason = res.value || ''
  } catch { return }
  try {
    await deleteAuctionSession(session.value.id, reason)
    ElMessage.success('场次已删除')
    await router.push('/admin/auctions')
  } catch (e) {
    ElMessage.error((e as Error).message || '删除失败')
  }
}
</script>

<template>
  <div v-loading="loading" class="auction-detail">
    <template v-if="session">
      <div class="ap-card head ap-page-head">
        <div>
          <div class="crumb">
            <el-button text size="small" @click="router.push('/admin/auctions')">← 返回场次列表</el-button>
          </div>
          <h2 class="ap-page-title">{{ session.title }}</h2>
          <p class="cell-sub">
            {{ session.courtName }} · {{ session.caseNo }} · 第 {{ session.round }} 轮
          </p>
        </div>
        <div class="head-right">
          <StatusTag :type="(STATUS_TYPE[session.status] || 'info') as never" effect="dark">
            {{ AUCTION_STATUS_LABELS[session.status as keyof typeof AUCTION_STATUS_LABELS] }}
          </StatusTag>
          <el-button
            v-if="session.result?.outcome !== 'SOLD'"
            :disabled="ro.disabled"
            :title="ro.tip"
            @click="openEdit"
          >编辑场次</el-button>
          <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="openResult">录入结果</el-button>
          <el-button
            v-if="session.result?.outcome === 'UNSOLD'"
            type="warning"
            plain
            :disabled="ro.disabled"
            :title="ro.tip"
            @click="onReopen"
          >重新开拍</el-button>
          <el-button
            v-if="session.result?.outcome === 'WITHDRAWN'"
            type="danger"
            plain
            :disabled="ro.disabled"
            :title="ro.tip"
            @click="onDelete"
          >删除场次</el-button>
        </div>
      </div>

      <div class="ap-card">
        <h3 class="sec-title">场次信息</h3>
        <el-descriptions :column="3" border>
          <el-descriptions-item label="起拍价">{{ session.startPrice }} 万元</el-descriptions-item>
          <el-descriptions-item label="保证金">{{ session.deposit }} 万元</el-descriptions-item>
          <el-descriptions-item label="评估价">{{ session.evaluationPrice ?? '—' }} 万元</el-descriptions-item>
          <el-descriptions-item label="加价幅度">{{ session.bidIncrement ?? '—' }} 万元</el-descriptions-item>
          <el-descriptions-item label="报名开始">{{ session.signupStart }}</el-descriptions-item>
          <el-descriptions-item label="报名截止">{{ session.signupEnd }}</el-descriptions-item>
          <el-descriptions-item label="开拍时间">{{ session.auctionTime }}</el-descriptions-item>
          <el-descriptions-item label="报名人数">{{ session.signupCount }} 人</el-descriptions-item>
          <el-descriptions-item label="裁定结果">
            <span :class="{ 'is-ok': session.result?.outcome === 'SOLD' }">{{ resultText(session) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="委托编号">{{ session.entrustNo || '—' }}</el-descriptions-item>
          <el-descriptions-item label="公告来源">{{ session.announcementSource || '—' }}</el-descriptions-item>
          <el-descriptions-item label="关联公告">
            <el-button text type="primary" size="small" @click="router.push(`/listings/${session.listingId}`)">
              查看标的详情
            </el-button>
          </el-descriptions-item>
        </el-descriptions>
      </div>

      <div v-if="session.history && session.history.length > 1" class="ap-card">
        <div class="sec-head">
          <h3 class="sec-title">历史轮次</h3>
          <span class="cell-sub">同一标的的各轮结果，流拍后重新开拍会在此追加记录</span>
        </div>
        <el-table :data="session.history" stripe class="ap-table" style="width: 100%">
          <el-table-column label="轮次" width="100" align="center">
            <template #default="{ row }">
              <StatusTag :type="row.sessionId === session.id ? 'primary' : 'info'" size="small" effect="plain">
                {{ roundLabel(row.round) }}
              </StatusTag>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="120" align="center">
            <template #default="{ row }">
              <span :class="{ 'is-ok': row.outcome === 'SOLD' }">{{ outcomeLabel(row.outcome) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="成交价" width="130">
            <template #default="{ row }">{{ row.dealPrice != null ? row.dealPrice + ' 万元' : '—' }}</template>
          </el-table-column>
          <el-table-column label="开拍时间" min-width="170">
            <template #default="{ row }">{{ row.auctionTime || '—' }}</template>
          </el-table-column>
          <el-table-column label="裁定时间" min-width="170">
            <template #default="{ row }">{{ row.confirmedAt || '—' }}</template>
          </el-table-column>
        
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
      </div>

      <div class="ap-card">
        <div class="sec-head">
          <h3 class="sec-title">报名名单（{{ signups.length }}）</h3>
          <span class="cell-sub">证件号与手机号脱敏展示；通过后自动分配竞买号</span>
        </div>
        <el-table :data="signups" stripe class="ap-table" style="width: 100%">
          <el-table-column prop="signupNo" label="报名编号" width="150" />
          <el-table-column label="报名人" min-width="150">
            <template #default="{ row }">
              <div class="cell-title">{{ row.realName }}</div>
              <div v-if="row.company" class="cell-sub">{{ row.company }}</div>
            </template>
          </el-table-column>
          <el-table-column label="证件号" width="170">
            <template #default="{ row }">{{ row.idCardMasked || '—' }}</template>
          </el-table-column>
          <el-table-column label="手机号" width="130">
            <template #default="{ row }">{{ maskPhone(row.phone) }}</template>
          </el-table-column>
          <el-table-column label="竞买号" width="110">
            <template #default="{ row }">{{ row.bidderNo || '—' }}</template>
          </el-table-column>
          <el-table-column label="报名时间" width="165">
            <template #default="{ row }">{{ row.createdAt }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90" align="center">
            <template #default="{ row }">
              <StatusTag :type="(SIGNUP_TYPE[row.signupStatus] || 'info') as never" size="small" effect="plain">
                {{ AUCTION_SIGNUP_LABELS[row.signupStatus as keyof typeof AUCTION_SIGNUP_LABELS] }}
              </StatusTag>
            </template>
          </el-table-column>
          <el-table-column label="审核/初核" min-width="170">
            <template #default="{ row }">
              <div v-if="row.preCheckBy" class="cell-sub">初核：{{ row.preCheckBy }}</div>
              <div class="cell-sub">{{ row.reviewRemark || '—' }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130" fixed="right">
            <template #default="{ row }">
              <template v-if="row.signupStatus === 'PENDING'">
                <el-button text type="success" size="small" :disabled="ro.disabled" :title="ro.tip" @click="onReview(asSignup(row), true)">通过</el-button>
                <el-button text type="danger" size="small" :disabled="ro.disabled" :title="ro.tip" @click="onReview(asSignup(row), false)">驳回</el-button>
              </template>
              <span v-else class="cell-sub">已处理</span>
            </template>
          </el-table-column>
        
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
        <el-empty v-if="!signups.length" description="暂无报名记录" :image-size="80" />
      </div>

      <ListingPublishDialog
        v-model="editVisible"
        fixed-publish-type="FORECLOSURE"
        :listing="editingListing"
        :owner-account-id="1"
        :require-review="false"
        @saved="load"
      />

      <el-dialog v-model="resultVisible" title="录入法院裁定结果" width="480px" align-center class="ap-modal">
        <el-form label-width="90px">
          <el-form-item label="结果">
            <el-radio-group v-model="resultForm.outcome">
              <el-radio value="SOLD">成交</el-radio>
              <el-radio value="UNSOLD">流拍</el-radio>
              <el-radio value="WITHDRAWN">撤回</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="resultForm.outcome === 'SOLD'" label="成交价（万元）" required>
            <el-input-number v-model="resultForm.dealPrice" :min="0" :precision="2" :controls="false" style="width: 100%" />
          </el-form-item>
          <el-form-item v-if="resultForm.outcome === 'SOLD'" label="买受人">
            <el-select v-model="resultForm.buyerSignupId" clearable placeholder="选择已通过审核的报名" style="width: 100%">
              <el-option
                v-for="u in approvedBuyers"
                :key="u.id"
                :label="`${u.realName} · ${u.bidderNo || u.signupNo}`"
                :value="u.id"
              />
            </el-select>
          </el-form-item>
        </el-form>
        <el-alert
          type="info"
          :closable="false"
          title="结果依据法院裁定书录入，只写入法拍场次，不会把资产标记为已成交。"
        />
        <template #footer>
          <el-button @click="resultVisible = false">取消</el-button>
          <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="submitResult">确认录入</el-button>
        </template>
      </el-dialog>
    </template>

    <el-empty v-else-if="!loading" description="场次不存在或已删除">
      <el-button type="primary" @click="router.push('/admin/auctions')">返回场次列表</el-button>
    </el-empty>
  </div>
</template>

<style scoped>
.auction-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.crumb {
  margin-bottom: 4px;
  margin-left: -8px;
}

.head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.sec-title {
  margin: 0 0 12px;
  font-size: 14px;
  font-weight: 600;
}

.sec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.cell-title {
  font-weight: 600;
}

.cell-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.is-ok {
  color: #dc2626;
  font-weight: 600;
}
</style>

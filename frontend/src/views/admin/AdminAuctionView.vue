<script setup lang="ts">
/**
 * 后台：法拍场次列表
 *
 * 列表以场次卡片为主：卡片可快捷编辑与录入结果（弹窗），整卡点击进详情
 * 查看公告条款与报名名单；重新开拍、删除等仍在详情页，避免列表页过长。
 */
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ListingPublishDialog from '@/components/ListingPublishDialog.vue'
import PageHeader from '@/components/PageHeader.vue'
import { ElMessage } from 'element-plus'
import {
  fetchAuctionSessions, fetchAdminListingById, fetchAdminAuctionSignups,
  recordAuctionResult, onMockDataChange,
  AUCTION_STATUS_LABELS,
  type AuctionSessionView, type AuctionSignup, type ListingVO, type AuctionOutcome
} from '@/api'
import { thumbOf } from '@/utils/media'
import { useReadOnly } from '@/utils/readonly'
import EmptyState from '@/components/EmptyState.vue'
import StatusTag from '@/components/StatusTag.vue'

const route = useRoute()
/** 账号级只读：能看场次与报名名单，不能新建场次 */
const ro = useReadOnly()
const router = useRouter()
const loading = ref(true)
const sessions = ref<AuctionSessionView[]>([])
const publishVisible = ref(false)

const STATUS_TYPE: Record<string, string> = {
  ANNOUNCED: 'info', SIGNUP_OPEN: 'danger', SIGNUP_CLOSED: 'warning',
  AUCTION_ONGOING: 'warning', ENDED: 'info'
}

const endingSoon = computed(() =>
  sessions.value.filter((s) => s.status === 'SIGNUP_OPEN' || s.status === 'SIGNUP_CLOSED').length
)
const headerStats = computed(() => [
  { label: '场次', value: sessions.value.length },
  { label: '报名中/待开拍', value: endingSoon.value }
])

async function load() {
  loading.value = true
  try {
    sessions.value = await fetchAuctionSessions()
    // 兼容旧深链 ?session= / ?listing=：直接跳到对应场次详情
    const byQuery = Number(route.query.session)
    const byListing = Number(route.query.listing)
    const target = sessions.value.find((x) => x.id === byQuery)
      ?? sessions.value.find((x) => x.listingId === byListing)
    if (target) await router.replace(`/admin/auctions/${target.id}`)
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

function goDetail(s: AuctionSessionView) {
  void router.push(`/admin/auctions/${s.id}`)
}

// ---------------- 卡片快捷操作：编辑 / 录入结果 ----------------
const editVisible = ref(false)
const editingListing = ref<ListingVO | null>(null)

async function onQuickEdit(s: AuctionSessionView) {
  if (ro.disabled) return
  const listing = await fetchAdminListingById(s.listingId)
  if (!listing) {
    ElMessage.error('关联的法拍公告不存在或已删除，无法编辑')
    return
  }
  editingListing.value = listing
  editVisible.value = true
}

const resultVisible = ref(false)
const resultForm = ref<{ sessionId: number; outcome: AuctionOutcome; dealPrice?: number; buyerSignupId?: number }>({
  sessionId: 0, outcome: 'SOLD'
})
const approvedBuyers = ref<AuctionSignup[]>([])

async function onQuickResult(s: AuctionSessionView) {
  if (ro.disabled) return
  const list = await fetchAdminAuctionSignups(s.id)
  approvedBuyers.value = list.filter((u) => u.signupStatus === 'APPROVED')
  resultForm.value = {
    sessionId: s.id,
    outcome: 'SOLD',
    dealPrice: s.result?.dealPrice,
    buyerSignupId: s.result?.buyerSignupId
  }
  resultVisible.value = true
}

async function submitQuickResult() {
  const f = resultForm.value
  try {
    await recordAuctionResult(f.sessionId, f.outcome, f.dealPrice, f.buyerSignupId)
    ElMessage.success('法院裁定结果已录入')
    resultVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '录入失败')
  }
}
</script>

<template>
  <div class="auction-admin">
    <PageHeader
      title="法拍管理"
      desc="卡片可直接编辑与录入法院裁定结果；完整公告条款与报名名单请进入详情核对。"
      :stats="headerStats"
    >
      <template #actions>
        <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="publishVisible = true">+ 新建法拍场次</el-button>
      </template>
    </PageHeader>

    <div class="ap-card">
      <div class="sec-head ap-section-head">
        <h3>拍卖场次</h3>
        <span class="cell-sub">整卡点击进入详情</span>
      </div>
      <div v-loading="loading" class="ap-grid">
        <article
          v-for="row in sessions"
          :key="row.id"
          class="ap-tile session is-clickable"
          :class="{ 'is-muted': row.status === 'ENDED' }"
          role="link"
          tabindex="0"
          @click="goDetail(row)"
          @keydown.enter="goDetail(row)"
        >
          <div class="ap-tile__cover">
            <img v-if="row.coverUrl" :src="thumbOf(row.coverUrl)" :alt="row.title" loading="lazy" />
            <span v-else class="ap-tile__cover-ph">拍</span>
          </div>
          <div class="ap-tile__head">
            <div class="ap-tile__tags">
              <StatusTag :type="(STATUS_TYPE[row.status] || 'info') as never" size="small" effect="plain">
                {{ AUCTION_STATUS_LABELS[row.status as keyof typeof AUCTION_STATUS_LABELS] }}
              </StatusTag>
              <span class="ap-tile__code">第 {{ row.round }} 轮</span>
            </div>
            <span v-if="row.signupCount" class="ap-tile__badge">{{ row.signupCount }} 人报名</span>
          </div>
          <h3 class="ap-tile__title" :title="row.title">{{ row.title }}</h3>
          <div class="ap-tile__meta">
            <div>{{ row.courtName }} · {{ row.caseNo }}</div>
            <div v-if="row.entrustNo || row.announcementSource">
              委托 {{ row.entrustNo || '—' }} · 公告来源 {{ row.announcementSource || '—' }}
            </div>
            <div>报名 {{ row.signupStart }} 至 {{ row.signupEnd }}</div>
            <div>开拍 {{ row.auctionTime }}</div>
          </div>
          <div class="ap-tile__stats">
            <div class="ap-tile__stat"><b>{{ row.startPrice }}</b><span>起拍价(万)</span></div>
            <div class="ap-tile__stat"><b>{{ row.deposit }}</b><span>保证金(万)</span></div>
            <div class="ap-tile__stat"><b>{{ row.signupCount }}</b><span>报名人数</span></div>
            <div class="ap-tile__stat" :class="row.result?.outcome === 'SOLD' ? 'is-ok' : ''">
              <b>{{ row.result ? (row.result.outcome === 'SOLD' ? row.result.dealPrice : row.result.outcome === 'UNSOLD' ? '流拍' : '撤回') : '—' }}</b>
              <span>裁定结果</span>
            </div>
          </div>
          <div class="ap-tile__foot session-foot">
            <div class="quick-actions">
              <el-button
                text type="primary" size="small"
                :disabled="ro.disabled" :title="ro.tip"
                @click.stop="onQuickEdit(row)"
              >编辑</el-button>
              <el-button
                text type="primary" size="small"
                :disabled="ro.disabled" :title="ro.tip"
                @click.stop="onQuickResult(row)"
              >录入结果</el-button>
            </div>
            <span class="enter" @click.stop="goDetail(row)">查看详情 →</span>
          </div>
          <div class="quick-tip">详情含完整公告与报名记录，建议先核对再改动</div>
        </article>
        <EmptyState v-if="!loading && !sessions.length" title="暂无法拍场次" hint="点击「新建法拍场次」发布第一个场次" icon="inbox" />
      </div>
    </div>

    <ListingPublishDialog
      v-model="publishVisible"
      fixed-publish-type="FORECLOSURE"
      :owner-account-id="1"
      :require-review="false"
      @saved="load"
    />
    <!-- 卡片快捷编辑：复用同一个发布弹窗，锁定法拍形式 -->
    <ListingPublishDialog
      v-model="editVisible"
      fixed-publish-type="FORECLOSURE"
      :listing="editingListing"
      :owner-account-id="1"
      :require-review="false"
      @saved="load"
    />
    <!-- 卡片快捷录入结果：轻量弹窗，报名名单在打开时拉取 -->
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
      <template #footer>
        <el-button @click="resultVisible = false">取消</el-button>
        <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="submitQuickResult">确认录入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.auction-admin {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.stats {
  display: flex;
  gap: 18px;
  font-size: 13px;
  color: var(--ap-text-secondary);
  align-items: center;
}

.stats b {
  font-size: 20px;
  color: var(--ap-text);
  margin-right: 4px;
}

.sec-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  margin-bottom: 10px;
}

.sec-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.session.is-clickable {
  cursor: pointer;
  transition: box-shadow 0.15s, transform 0.15s;
}

.session.is-clickable:hover {
  transform: translateY(-2px);
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.1);
}

.session.is-clickable:focus-visible {
  outline: 2px solid var(--ap-primary);
  outline-offset: 2px;
}

.session-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.quick-actions {
  display: flex;
  gap: 4px;
}

.quick-tip {
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--ap-border, #e2e8f0);
  font-size: 11px;
  line-height: 1.5;
  font-weight: 500;
  color: #dc2626;
}

.enter {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.session.is-clickable:hover .enter {
  color: var(--ap-primary);
}

.cell-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
}
</style>

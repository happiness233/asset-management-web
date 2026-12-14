<script setup lang="ts">
/**
 * 法拍专区：拍卖场次列表 + 报名参拍
 * 说明：MVP 不涉及保证金在线支付，报名后由运营线下审核资格
 */
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  fetchAuctionSessions, fetchMyAuctionSignups, isAuctionReminded, setAuctionReminder,
  AUCTION_STATUS_LABELS, hydrateMyState,
  type AuctionSessionView, type AuctionSignup
} from '@/api'
import { useUserStore } from '@/stores/user'
import AuctionSignupDialog from '@/components/AuctionSignupDialog.vue'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock } from '@/utils/features'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/**
 * 提醒状态（响应式）
 * isAuctionReminded 读的是模块内的普通 Map，改了不会触发视图更新，
 * 所以这里用一份本地响应式映射驱动按钮文案。
 */
const remindedMap = ref<Record<number, boolean>>({})

function syncReminded() {
  const next: Record<number, boolean> = {}
  sessions.value.forEach((s) => {
    next[s.listingId] = isAuctionReminded(s.listingId, userStore.user?.id)
  })
  remindedMap.value = next
}
const loading = ref(true)
const sessions = ref<AuctionSessionView[]>([])

/** 场次倒计时 */
function countdown(time: string): string {
  const diff = new Date(time).getTime() - Date.now()
  if (diff <= 0) return '已结束'
  const days = Math.floor(diff / 86400000)
  const hours = Math.floor((diff % 86400000) / 3600000)
  return days > 0 ? `${days} 天 ${hours} 小时后开拍` : `${hours} 小时后开拍`
}

/** 报名截止倒计时 */
function signupCountdown(time: string): string {
  const diff = new Date(time).getTime() - Date.now()
  if (diff <= 0) return '报名已截止'
  return `距报名截止 ${Math.ceil(diff / 86400000)} 天`
}

const flowSteps = [
  { title: '阅读公告', desc: '查看法院拍卖公告、评估报告与风险提示' },
  { title: '在线报名', desc: '提交报名信息，平台协助确认竞买资格' },
  { title: '缴纳保证金', desc: '按公告要求将保证金缴入法院指定账户（线下）' },
  { title: '参与竞拍', desc: '按公告时间参与竞价（MVP 版本线下进行）' },
  { title: '成交过户', desc: '成交后按法院流程办理付款、过户与交付' }
]

onMounted(async () => {
  try {
    sessions.value = await fetchAuctionSessions()
    await loadMySignups()
    // 真实模式：等状态快照落地后再同步按钮状态，避免首屏全部显示「未订阅」
    if (userStore.isLogin) await hydrateMyState()
    syncReminded()
    // 详情页「报名参拍」深链：自动打开对应场次的报名弹窗，保证两个入口共用同一表单
    const sid = Number(route.query.signup)
    if (sid) {
      const target = sessions.value.find((x) => x.id === sid)
      if (target) openSignup(target)
    }
  } finally {
    loading.value = false
  }
})

// ---------------- 开拍提醒 ----------------
/** 订阅/取消某个场次的开拍提醒 */
async function onToggleReminder(s: { listingId: number; title: string }) {
  if (!userStore.isLogin) {
    ElMessage.warning('登录后才能设置开拍提醒')
    router.push({ path: '/login', query: { redirect: '/foreclosure' } })
    return
  }
  const on = isAuctionReminded(s.listingId, userStore.user?.id)
  try {
    await setAuctionReminder(s.listingId, userStore.user?.id, !on)
    syncReminded()
    ElMessage.success(on ? '已取消开拍提醒' : '已设置开拍提醒，开拍前会通过站内信通知你')
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 报名状态 / 报名弹窗 ----------------
const dialogVisible = ref(false)
const current = ref<AuctionSessionView | null>(null)
/** 当前用户在各场次的报名记录（用于把按钮从「报名参拍」改成「已报名」） */
const mySignups = ref<AuctionSignup[]>([])

async function loadMySignups() {
  if (!userStore.isLogin || !userStore.user?.id) {
    mySignups.value = []
    return
  }
  try {
    mySignups.value = await fetchMyAuctionSignups(userStore.user.id)
  } catch {
    mySignups.value = []
  }
}

function mySignupOf(s: AuctionSessionView): AuctionSignup | undefined {
  return mySignups.value.find((u) => u.sessionId === s.id)
}

/** 功能开关：报名停用/只读时按钮锁住并说明原因（场次与结果仍可查看） */
const signupLock = computed(() => featureLock('AUCTION_SIGNUP'))

/** 整卡点击进标的详情（法拍专区的卡片本身就是"标的入口"） */
function goDetail(s: AuctionSessionView) {
  void router.push(`/listings/${s.listingId}`)
}

function signupButtonText(u: AuctionSignup): string {
  switch (u.signupStatus) {
    case 'PENDING': return '已报名 · 待审核'
    case 'APPROVED': return '已报名 · 已通过'
    case 'REJECTED': return '报名未通过'
    default: return '报名已取消'
  }
}

/**
 * 报名参拍
 * 法拍报名要求完成实名认证（法院核验竞买人身份的前提），未实名先引导认证
 */
function openSignup(s: AuctionSessionView) {
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录后再报名参拍')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  if (!s.canSignup) {
    ElMessage.warning('当前不在报名时间内，无法报名')
    return
  }
  if (userStore.user?.identityStatus !== 'APPROVED') {
    ElMessage.warning('报名参拍需要完成实名认证，请先完成认证')
    router.push('/my/certification')
    return
  }
  current.value = s
  dialogVisible.value = true
}

/**
 * 咨询此问题：把当前场次与标的带进「我的客服」预填，客服可直接看到关联对象。
 */
function goCsConsult(s: AuctionSessionView) {
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录后再向客服咨询')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  router.push({
    path: '/my/cs',
    query: {
      category: 'AUCTION',
      listingId: String(s.listingId),
      sessionId: String(s.id),
      subject: `关于「${s.title}」的法拍咨询`.slice(0, 60)
    }
  })
}

/** 报名成功后刷新场次报名数与「我的报名」状态 */
async function onSignupSubmitted() {
  await loadMySignups()
  sessions.value = await fetchAuctionSessions()
}

/** 场次状态由报名/开拍时间窗推导（接口返回），不再只看开拍倒计时文案 */
const STATUS_TAG_TYPE: Record<string, 'info' | 'danger' | 'warning' | 'success'> = {
  ANNOUNCED: 'info', SIGNUP_OPEN: 'danger', SIGNUP_CLOSED: 'warning',
  AUCTION_ONGOING: 'warning', ENDED: 'info'
}
const statusTag = (s: AuctionSessionView) => {
  const text = s.result
    ? (s.result.outcome === 'SOLD' ? '已成交' : s.result.outcome === 'UNSOLD' ? '流拍' : '已撤回')
    : AUCTION_STATUS_LABELS[s.status]
  return { text, type: s.result ? 'info' as const : STATUS_TAG_TYPE[s.status] }
}

const hasSessions = computed(() => sessions.value.length > 0)
</script>

<template>
  <div class="ap-container fc">
    <!-- 顶部说明 -->
    <section class="fc-hero">
      <div class="fc-hero-text">
        <h1>司法拍卖专区</h1>
        <p>法院处置资产公告 · 起拍价与保证金公示 · 在线报名参拍</p>
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          title="保证金缴纳与竞拍以法院公告为准，平台不代收保证金、不组织竞价。"
        />
      </div>
    </section>

    <!-- 拍卖流程 -->
    <section class="ap-card">
      <h2 class="ap-page-title">参拍流程</h2>
      <el-steps :active="-1" align-center finish-status="wait">
        <el-step v-for="s in flowSteps" :key="s.title" :title="s.title" :description="s.desc" />
      </el-steps>
    </section>

    <!-- 场次列表 -->
    <section>
      <FeatureBanner feature="AUCTION_SIGNUP" />
      <h2 class="ap-page-title">正在报名的场次</h2>

      <div v-loading="loading" class="sessions">
        <div
          v-for="s in sessions"
          :key="s.id"
          class="ap-card session is-clickable"
          role="link"
          tabindex="0"
          @click="goDetail(s)"
          @keydown.enter="goDetail(s)"
        >
          <div class="s-head">
            <el-tag :type="statusTag(s).type" effect="dark">{{ statusTag(s).text }}</el-tag>
            <span class="s-countdown">{{ countdown(s.auctionTime) }}</span>
            <span class="s-enter">查看标的 →</span>
          </div>

          <h3 class="s-title">{{ s.title }}</h3>

          <div class="s-grid">
            <div class="s-item">
              <span class="s-label">起拍价</span>
              <span class="s-value hl">{{ s.startPrice }} 万元</span>
            </div>
            <div class="s-item">
              <span class="s-label">保证金</span>
              <span class="s-value">{{ s.deposit }} 万元</span>
            </div>
            <div class="s-item">
              <span class="s-label">开拍时间</span>
              <span class="s-value">{{ s.auctionTime }}</span>
            </div>
            <div class="s-item">
              <span class="s-label">处置法院 / 案号</span>
              <span class="s-value">{{ s.courtName }} · {{ s.caseNo }}</span>
            </div>
            <div class="s-item">
              <span class="s-label">报名情况</span>
              <span class="s-value">{{ s.signupCount }} 人已报名</span>
            </div>
            <div class="s-item">
              <span class="s-label">场次轮次</span>
              <span class="s-value">{{ s.round === 1 ? '一拍' : s.round === 2 ? '二拍' : '变卖' }}</span>
            </div>
            <div v-if="s.history && s.history.length > 1" class="s-item s-history">
              <span class="s-label">历史轮次</span>
              <span class="s-value">
                <el-tag
                  v-for="h in s.history"
                  :key="h.sessionId"
                  size="small"
                  effect="plain"
                  :type="h.outcome === 'SOLD' ? 'success' : h.outcome === 'UNSOLD' ? 'warning' : 'info'"
                  class="history-tag"
                >{{ h.round === 1 ? '一拍' : h.round === 2 ? '二拍' : '变卖' }}·{{ h.outcome === 'SOLD' ? '成交' : h.outcome === 'UNSOLD' ? '流拍' : h.outcome === 'WITHDRAWN' ? '撤回' : '进行中' }}</el-tag>
              </span>
            </div>
          </div>

          <div class="s-footer">
            <span class="s-deadline">{{ signupCountdown(s.signupEnd) }}</span>
            <div class="s-actions">
              <el-button
                plain
                @click.stop="goCsConsult(s)"
              >咨询此问题</el-button>
              <el-button
                :type="remindedMap[s.listingId] ? 'success' : 'default'"
                plain
                @click.stop="onToggleReminder(s)"
              >
                {{ remindedMap[s.listingId] ? '🔔 已设提醒' : '🔔 开拍提醒' }}
              </el-button>
              <el-button
                v-if="mySignupOf(s)"
                type="success"
                plain
                @click.stop="router.push('/my/auction-signups')"
              >{{ signupButtonText(mySignupOf(s)!) }}</el-button>
              <el-button
                v-else
                type="danger"
                :disabled="signupLock.locked || !s.canSignup"
                @click.stop="openSignup(s)"
              >{{ signupLock.locked ? '报名暂停' : (s.canSignup ? '报名参拍' : '报名未开放') }}</el-button>
            </div>
          </div>
        </div>
      </div>

      <el-empty v-if="!loading && !hasSessions" description="当前没有正在报名的法拍场次" />
    </section>

    <!-- 报名弹窗（与标的详情页共用同一个组件，在哪个页面点就在哪个页面弹） -->
    <AuctionSignupDialog
      v-model="dialogVisible"
      :session="current"
      @submitted="onSignupSubmitted"
    />
  </div>
</template>

<style scoped>
.fc {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.fc-hero {
  background: linear-gradient(135deg, #7f1d1d 0%, #b91c1c 60%, #dc2626 100%);
  color: #fff;
  border-radius: var(--ap-radius);
  padding: 32px;
}

.fc-hero-text h1 {
  margin: 0 0 8px;
  font-size: 26px;
}

.fc-hero-text p {
  margin: 0 0 18px;
  color: #fecaca;
}

.sessions {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 20px;
  min-height: 120px;
}

.session {
  display: flex;
  flex-direction: column;
  gap: 12px;
  border-left: 4px solid var(--ap-foreclosure);
}

.session.is-clickable {
  cursor: pointer;
  transition: box-shadow 0.15s, transform 0.15s, border-color 0.15s;
}

.session.is-clickable:hover {
  transform: translateY(-1px);
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.1);
}

.session.is-clickable:hover .s-title {
  color: var(--ap-primary);
}

.session.is-clickable:hover .s-enter {
  color: var(--ap-primary);
}

.session.is-clickable:focus-visible {
  outline: 2px solid var(--ap-primary);
  outline-offset: 2px;
}

.s-enter {
  margin-left: auto;
  font-size: 12px;
  color: var(--ap-text-secondary);
  white-space: nowrap;
}

.s-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.s-countdown {
  font-size: 13px;
  color: #b91c1c;
  font-weight: 600;
}

.s-title {
  margin: 0;
  font-size: 16px;
  line-height: 1.5;
  cursor: pointer;
}

.s-title:hover {
  color: var(--ap-primary);
}

.s-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 16px;
  padding: 12px;
  background: var(--ap-bg);
  border-radius: var(--ap-radius);
}

.s-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.s-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.s-value {
  font-size: 14px;
  font-weight: 500;
}

.hl {
  color: #c2410c;
  font-weight: 700;
}

.s-history {
  grid-column: 1 / -1;
}

.s-history .s-value {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.history-tag {
  height: 20px;
  padding: 0 6px;
  font-size: 11px;
}

.s-footer {
  margin-top: auto;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.s-deadline {
  font-size: 13px;
  color: #b91c1c;
}

.s-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.signup-alert {
  margin-bottom: 16px;
}

.signup-form {
  margin-top: 8px;
}

.result-tip {
  margin: 0 0 16px;
  color: var(--ap-text-secondary);
  line-height: 1.8;
}

@media (max-width: 1000px) {
  .sessions {
    grid-template-columns: 1fr;
  }
}
</style>

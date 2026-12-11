<script setup lang="ts">
/**
 * 前台首页：Hero 搜索 + 数据概览 + 三类业务入口 + 精选资产
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchRecommend, fetchOverview, type ListingVO } from '@/api'
import ListingCard from '@/components/ListingCard.vue'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { useUserStore } from '@/stores/user'
import { copyContactEmail } from '@/utils/contact'
import { featureLock, isFeatureReadonly, loadFeatures } from '@/utils/features'

const router = useRouter()
const keyword = ref('')
const recommend = ref<ListingVO[]>([])
const loading = ref(true)

/**
 * 「资产专区」整块维护时，首页不能"一片空白什么都不说"——
 * 用户会以为网站坏了。这里用同一条状态渲染说明与占位。
 *
 * 注意这里判断的是**父级** ASSET_ZONE：只停「出售」或「招商」时首页照常展示，
 * 对应入口自己标维护即可，不该把整页变成占位。
 */
const zoneLock = computed(() => featureLock('ASSET_ZONE', { write: false }))
const zoneOff = computed(() => zoneLock.value.state === 'OFF')

/** 某个入口自己的状态（出售 / 招商 / 法拍 各有独立开关） */
function entryLock(e: { feature: string }) {
  return featureLock(e.feature, { write: false })
}

function entryOff(e: { feature: string }): boolean {
  return entryLock(e).state === 'OFF'
}

const overview = ref({
  total: 0, sale: 0, invest: 0, foreclosure: 0, area: 0, leadCount: 0
})

/** 三类业务入口 */
const entries = [
  {
    type: 'SALE', title: '资产出售', tagClass: 'ap-tag--sale',
    desc: '住宅、商铺、写字楼、厂房等资产挂牌出售，支持在线提交购买意向',
    to: '/listings?publishType=SALE', countKey: 'sale' as const, feature: 'PORTAL_SALE'
  },
  {
    type: 'INVEST', title: '招商合作', tagClass: 'ap-tag--invest',
    desc: '商铺招租、厂房招商、合作经营，租金与条件透明展示',
    to: '/listings?publishType=INVEST', countKey: 'invest' as const, feature: 'PORTAL_INVEST'
  },
  {
    type: 'FORECLOSURE', title: '司法拍卖', tagClass: 'ap-tag--foreclosure',
    desc: '法院处置资产公告、起拍价与保证金公示、在线报名参拍',
    to: '/foreclosure', countKey: 'foreclosure' as const, feature: 'FORECLOSURE'
  }
]

/** 停用的业务入口**直接不渲染**（停用=隐藏）；只读的入口保留，标「维护中」 */
const visibleEntries = computed(() => entries.filter((e) => !entryOff(e)))
const readonlyEntries = computed(() =>
  new Set(entries.filter((e) => isFeatureReadonly(e.feature)).map((e) => e.type)))

function onSearch() {
  if (zoneOff.value) {
    ElMessage.warning(zoneLock.value.shortTip || '资产专区正在维护中')
    return
  }
  router.push({ path: '/listings', query: keyword.value ? { keyword: keyword.value } : {} })
}

/** 热门搜索词 */
const hotWords = ['住宅', '商铺', '厂房', '写字楼', '法拍', '土地']

onMounted(async () => {
  // 先取开关状态：大厅停用时不必再请求推荐位（会拿到 423，控制台一片红）
  await loadFeatures()
  const tasks: Promise<unknown>[] = [fetchOverview()]
  if (!zoneOff.value) tasks.push(fetchRecommend(6))
  // allSettled：概览能显示就显示，推荐位失败不该把整页搞成 0
  const [ovResult, recResult] = await Promise.allSettled(tasks)
  if (ovResult.status === 'fulfilled' && ovResult.value) {
    overview.value = ovResult.value as typeof overview.value
  }
  if (recResult && recResult.status === 'fulfilled' && Array.isArray(recResult.value)) {
    recommend.value = recResult.value as ListingVO[]
  }
  loading.value = false
})

/**
 * 入口维护时给一句明确的说明，而不是让用户跳到维护页才明白。
 * 先看整块（资产专区），再看该入口自己。
 */
function goEntry(e: { to: string; feature: string }) {
  if (zoneOff.value) {
    ElMessage.warning(zoneLock.value.shortTip || '资产专区正在维护中')
    return
  }
  const lock = entryLock(e)
  if (lock.state === 'OFF') {
    ElMessage.warning(lock.shortTip || '该分区正在维护中')
    return
  }
  router.push(e.to)
}

function goHall(to: string) {
  if (zoneOff.value) {
    ElMessage.warning(zoneLock.value.shortTip || '资产专区正在维护中')
    return
  }
  router.push(to)
}

/**
 * 练习项目声明：每个浏览器会话首次进入首页时弹出一次。
 * 目的：明确「非商业、虚构数据」，并只给出**只读**演示账号（系统管理员账号不对外提供）。
 * 用 sessionStorage 记录已确认：同一标签页内切换路由不再打扰，新开标签页会重新提示。
 */
const NOTICE_ACK_KEY = 'asset-practice-notice-ack'
const noticeVisible = ref(false)
const demoAccount = { username: 'demo_viewer', password: 'Demo@123456' }
const demoLoading = ref(false)
const userStore = useUserStore()

/**
 * 一键体验后台：用弹窗里展示的只读账号自动登录并进入后台。
 *
 * 只是把「打开登录页 → 手输账号密码 → 提交」这三步合起来，
 * **认证流程与正常登录完全一致**（后端照常校验密码、发 token、走 SessionGuard），
 * 没有任何绕过。当前若已有登录态，会被演示账号替换。
 */
async function oneClickDemo() {
  if (demoLoading.value) return
  demoLoading.value = true
  try {
    const res = await userStore.login(demoAccount.username, demoAccount.password)
    ackNotice()
    ElMessage.success(`已以「${res.user.nickname || demoAccount.username}」登录，可直接浏览后台`)
    router.push(res.user.role === 'ADMIN' ? '/admin/dashboard' : '/')
  } catch (e) {
    ElMessage.error((e as Error).message || '演示账号登录失败，请稍后重试')
  } finally {
    demoLoading.value = false
  }
}

function ackNotice() {
  noticeVisible.value = false
  try {
    sessionStorage.setItem(NOTICE_ACK_KEY, '1')
  } catch {
    // Safari 隐私模式下 sessionStorage 可能抛错，忽略即可
  }
}

/** 复制联系邮箱（不用 mailto 直跳，避免没装邮件客户端时打开空白页） */
async function copyMail() {
  const ok = await copyContactEmail()
  if (ok) ElMessage.success('邮箱已复制到剪贴板')
  else ElMessage.warning('复制失败，请手动记录邮箱')
}

onMounted(() => {
  try {
    noticeVisible.value = !sessionStorage.getItem(NOTICE_ACK_KEY)
  } catch {
    noticeVisible.value = true
  }
})
</script>

<template>
  <div class="home">
    <!-- Hero -->
    <section class="hero">
      <div class="ap-container hero-inner">
        <h1>资产处置平台</h1>
        <p class="sub">出售 · 招商 · 司法拍卖 —— 让资产流转更高效</p>

        <div class="hero-search">
          <el-input
            v-model="keyword"
            size="large"
            placeholder="输入资产名称、编号或地区，例如：杭州 商铺"
            clearable
            @keyup.enter="onSearch"
          >
            <template #append>
              <el-button type="primary" size="large" @click="onSearch">搜索资产</el-button>
            </template>
          </el-input>
        </div>

        <div class="hot">
          <span class="hot-label">热门搜索：</span>
          <span
            v-for="w in hotWords"
            :key="w"
            class="hot-word"
            @click="goHall(`/listings?keyword=${encodeURIComponent(w)}`)"
          >{{ w }}</span>
        </div>
      </div>
    </section>

    <!-- 资产大厅维护提示：不能让首页"空着不说话" -->
    <section class="ap-container">
      <FeatureBanner feature="ASSET_ZONE" />
    </section>

    <!-- 数据概览 -->
    <section class="ap-container">
      <div class="ap-card overview">
        <div class="ov-item">
          <div class="ov-value">{{ overview.total }}</div>
          <div class="ov-label">在售/在招资产</div>
        </div>
        <div class="ov-item">
          <div class="ov-value">{{ overview.sale }}</div>
          <div class="ov-label">出售中</div>
        </div>
        <div class="ov-item">
          <div class="ov-value">{{ overview.invest }}</div>
          <div class="ov-label">招商中</div>
        </div>
        <div class="ov-item">
          <div class="ov-value">{{ overview.foreclosure }}</div>
          <div class="ov-label">法拍中</div>
        </div>
        <div class="ov-item">
          <div class="ov-value">{{ overview.area.toLocaleString() }}</div>
          <div class="ov-label">资产总面积（㎡）</div>
        </div>
        <div class="ov-item">
          <div class="ov-value">{{ overview.leadCount }}</div>
          <div class="ov-label">累计意向</div>
        </div>
      </div>
    </section>

    <!-- 三类业务入口（停用的不渲染） -->
    <section v-if="visibleEntries.length" class="ap-container">
      <div class="entries">
        <div
          v-for="e in visibleEntries"
          :key="e.type"
          class="ap-card entry"
          :class="{ 'is-off': readonlyEntries.has(e.type) }"
          @click="goEntry(e)"
        >
          <div class="entry-head">
            <span class="ap-tag" :class="e.tagClass">{{ e.title.slice(-2) }}</span>
            <span v-if="readonlyEntries.has(e.type)" class="entry-off">维护中</span>
            <span class="entry-count">{{ overview[e.countKey] }} 个</span>
          </div>
          <h3>{{ e.title }}</h3>
          <p>{{ e.desc }}</p>
          <span class="entry-link">查看全部 →</span>
        </div>
      </div>
    </section>

    <!-- 精选资产（资产专区停用时整块不显示） -->
    <section v-if="!zoneOff" class="ap-container">
      <div class="section-head">
        <h2>精选资产</h2>
        <a class="more" href="/listings" @click.prevent="goHall('/listings')">查看全部资产 →</a>
      </div>

      <div v-loading="loading" class="grid">
        <ListingCard v-for="item in recommend" :key="item.id" :item="item" />
      </div>
    </section>

    <!-- 底部行动区（资产大厅不可用时没有可点的去处，整块隐藏） -->
    <section v-if="!zoneOff" class="ap-container">
      <div class="cta">
        <div>
          <h3>有资产需要处置？</h3>
          <p>提交资产信息，平台协助挂牌、招商与法拍全流程处置</p>
        </div>
        <el-button type="primary" size="large" @click="goHall('/listings')">
          浏览资产大厅
        </el-button>
      </div>
    </section>
  </div>

  <!-- 进入首页的练习项目声明 -->
  <el-dialog
    v-model="noticeVisible"
    title="项目性质说明"
    width="540px"
    align-center
    :close-on-click-modal="false"
    :show-close="false"
    class="ap-modal notice-dialog"
  >
    <div class="notice-body">
      <p class="notice-lead">本项目是<strong>个人练习作品</strong>，<strong>并非商业产品</strong>。</p>
      <ul class="notice-points">
        <li>页面中的资产、企业、法拍、成交与用户信息<strong>全部为虚构演示数据</strong>，与真实资产、法院公告或个人无关。</li>
        <li>实名认证、司法拍卖等模块仅为技术实现示例，<strong>不构成任何法律意见或真实交易</strong>。</li>
        <li><strong>禁止用于商业用途</strong>；代码按「现状」提供，不附带任何担保。</li>
      </ul>

      <div class="notice-account">
        <div class="na-head">
          <span class="na-title">后台演示账号 · 只读</span>
          <el-button
            class="na-try"
            size="small"
            type="warning"
            plain
            :loading="demoLoading"
            @click="oneClickDemo"
          >
            一键体验后台
          </el-button>
        </div>
        <div class="na-row"><span>账号</span><code>{{ demoAccount.username }}</code></div>
        <div class="na-row"><span>密码</span><code>{{ demoAccount.password }}</code></div>
        <p class="na-tip">
          只读账号可<strong>浏览后台各模块</strong>（审核 / 资产 / 线索 / 客服），
          <strong>不能修改任何数据</strong>；系统管理员账号不对外提供。
          个人与企业账号可在「注册」页自助创建。
        </p>
      </div>

      <p class="notice-contact">
        如需定制开发，欢迎邮件联系：
        <a class="contact-mail" href="javascript:void(0)" title="点击复制邮箱" @click="copyMail">
          <img class="mail-img" src="/img/mail-on-light.png" alt="联系邮箱" />
        </a>
        <span class="copy-hint">点击可复制</span>
      </p>
    </div>

    <template #footer>
      <el-button type="primary" @click="ackNotice">我知道了</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
/* ---- 练习项目声明弹窗 ---- */
.notice-body {
  font-size: 14px;
  line-height: 1.75;
  color: #475569;
}
.notice-lead {
  margin: 0 0 10px;
  font-size: 15px;
  color: #0f172a;
}
.notice-points {
  margin: 0 0 16px;
  padding-left: 18px;
}
.notice-points li {
  margin-bottom: 6px;
}
.notice-account {
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 8px;
  padding: 12px 14px;
}
.na-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
}
.na-title {
  font-weight: 600;
  color: #92400e;
}
.na-try {
  flex: none;
}
.na-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 4px;
}
.na-row span {
  width: 36px;
  color: #92400e;
  font-size: 13px;
}
.na-row code {
  background: #fff;
  border: 1px solid #fde68a;
  border-radius: 4px;
  padding: 1px 8px;
  font-size: 13px;
  color: #7c2d12;
}
.na-tip {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: #a16207;
}

/* 联系方式：邮箱是图片，与文字基线对齐 */
.notice-contact {
  margin: 14px 0 0;
  font-size: 13px;
  color: #64748b;
}

.notice-contact .contact-mail {
  display: inline-flex;
  align-items: center;
  vertical-align: -3px;
  text-decoration: none;
  transition: opacity 0.15s;
}

.notice-contact .contact-mail:hover {
  opacity: 0.75;
}

.notice-contact .mail-img {
  display: block;
  height: 16px;
  width: auto;
}

.notice-contact .copy-hint {
  margin-left: 6px;
  font-size: 12px;
  color: #94a3b8;
}

.home {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.hero {
  background: linear-gradient(135deg, #1e3a8a 0%, #1d4ed8 55%, #3b82f6 100%);
  color: #fff;
  padding: 56px 0 48px;
  margin-top: -24px;
}

.hero-inner {
  text-align: center;
}

.hero h1 {
  margin: 0 0 10px;
  font-size: 34px;
  letter-spacing: 1px;
}

.sub {
  margin: 0 0 28px;
  color: #c7d2fe;
  font-size: 16px;
}

.hero-search {
  max-width: 680px;
  margin: 0 auto 16px;
}

/* 只读：入口保留但弱化，标「维护中」（能看不能提交） */
.entry.is-off {
  opacity: 0.75;
}

.entry-off {
  margin-left: 6px;
  padding: 0 5px;
  font-size: 11px;
  line-height: 16px;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 3px;
}

.hot {
  font-size: 13px;
  color: #c7d2fe;
}

.hot-label {
  margin-right: 4px;
}

.hot-word {
  margin: 0 6px;
  cursor: pointer;
  border-bottom: 1px dashed rgba(199, 210, 254, 0.6);
}

.hot-word:hover {
  color: #fff;
  border-bottom-color: #fff;
}

.overview {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 12px;
  padding: 22px 20px;
  margin-top: -36px;
  position: relative;
  z-index: 2;
}

.ov-item {
  text-align: center;
  border-right: 1px solid var(--ap-border);
}

.ov-item:last-child {
  border-right: none;
}

.ov-value {
  font-size: 24px;
  font-weight: 700;
  color: var(--ap-primary-dark);
}

.ov-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
  margin-top: 4px;
}

.entries {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
}

.entry {
  cursor: pointer;
  transition: box-shadow 0.18s, transform 0.18s;
}

.entry:hover {
  transform: translateY(-2px);
  box-shadow: 0 8px 20px rgba(29, 78, 216, 0.12);
}

.entry-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.entry-count {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.entry h3 {
  margin: 12px 0 8px;
  font-size: 17px;
}

.entry p {
  margin: 0 0 12px;
  color: var(--ap-text-secondary);
  line-height: 1.7;
  min-height: 48px;
}

.entry-link {
  color: var(--ap-primary);
  font-size: 13px;
}

.section-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  margin-bottom: 16px;
}

.section-head h2 {
  margin: 0;
  font-size: 20px;
}

.more {
  font-size: 13px;
  color: var(--ap-primary);
}

.grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
  min-height: 200px;
}

.cta {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 20px;
  background: linear-gradient(120deg, #0f172a 0%, #1e3a8a 100%);
  color: #fff;
  border-radius: var(--ap-radius);
  padding: 28px 32px;
}

.cta h3 {
  margin: 0 0 8px;
  font-size: 20px;
}

.cta p {
  margin: 0;
  color: #c7d2fe;
  font-size: 14px;
}

@media (max-width: 1100px) {
  .overview {
    grid-template-columns: repeat(3, 1fr);
    row-gap: 20px;
  }
  .entries,
  .grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

@media (max-width: 700px) {
  .entries,
  .grid {
    grid-template-columns: 1fr;
  }
  .cta {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>

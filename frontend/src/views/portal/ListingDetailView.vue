<script setup lang="ts">
/**
 * 资产详情页
 * - 左侧：图片轮播 + 资产参数 + 描述 +（法拍）公告与风险提示
 * - 右侧：价格卡（含「我有意向」转化入口）+ 发布信息
 * - 底部：相关推荐
 */
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  fetchListingDetail, fetchRelated, submitLead,
  isFavorite, toggleFavorite, listingFavoriteCount, fetchMyLeadOfListing,
  isAuctionReminded, setAuctionReminder, recordView,
  fetchAuctionSessionByListing, fetchMyAuctionSignups, AUCTION_STATUS_LABELS,
  leadCountOf, myLeadTimesOf, lockListingByUser, cancelMyLock, LOCK_HOURS, hydrateMyState,
  CATEGORY_LABELS, assetRegionText,
  formatPrice, unitPrice,
  type ListingVO, type LeadType, type AuctionSessionView, type AuctionSignup
} from '@/api'
import { useUserStore } from '@/stores/user'
import TypeTag from '@/components/TypeTag.vue'
import ListingCard from '@/components/ListingCard.vue'
import AuctionSignupDialog from '@/components/AuctionSignupDialog.vue'
import { featureLock } from '@/utils/features'
import FeatureBanner from '@/components/FeatureBanner.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const loading = ref(true)
const item = ref<ListingVO | null>(null)
const related = ref<ListingVO[]>([])

/**
 * 详情页横幅的功能码：按资产类型取对应分区。
 * 父级（ASSET_ZONE）只读会传导到子项状态，所以这里拿到 READONLY 就能提示。
 */
const detailFeature = computed(() => {
  switch (item.value?.publishType) {
    case 'FORECLOSURE': return 'FORECLOSURE'
    case 'INVEST': return 'PORTAL_INVEST'
    default: return 'PORTAL_SALE'
  }
})
/** 法拍场次实体（状态、报名数、结果） */
const session = ref<AuctionSessionView | null>(null)
/** 当前用户在本场次的报名记录（有则按钮改为「已报名」，不再重复报名） */
const mySignup = ref<AuctionSignup | null>(null)
const signupVisible = ref(false)

const signupButtonText = computed(() => {
  switch (mySignup.value?.signupStatus) {
    case 'PENDING': return '已报名 · 待审核'
    case 'APPROVED': return '已报名 · 已通过'
    case 'REJECTED': return '报名未通过'
    case 'CANCELED': return '报名已取消'
    default: return session.value?.canSignup === false ? '报名未开放' : '报名参拍'
  }
})

/**
 * 报名参拍：直接在**当前详情页**弹窗，不再跳去法拍专区再弹。
 * 未登录 / 未实名仍按原规则引导。
 */
function goAuctionSignup() {
  if (mySignup.value) {
    void router.push('/my/auction-signups')
    return
  }
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录后再报名参拍')
    void router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  if (!session.value) {
    ElMessage.warning('该标的暂无法拍场次，请到法拍专区查看')
    void router.push('/foreclosure')
    return
  }
  if (!session.value.canSignup) {
    ElMessage.warning('当前不在报名时间内，无法报名')
    return
  }
  if (userStore.user?.identityStatus !== 'APPROVED') {
    ElMessage.warning('报名参拍需要完成实名认证，请先完成认证')
    void router.push('/my/certification')
    return
  }
  signupVisible.value = true
}

/**
 * 咨询此问题：带上当前标的（及法拍场次）跳到「我的客服」预填标题。
 * 未登录先引导登录，登录后回到当前详情页再点一次即可，避免替用户匿名建单。
 */
function goCsConsult() {
  if (!item.value) return
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录后再向客服咨询')
    void router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  const auction = item.value.publishType === 'FORECLOSURE'
  void router.push({
    path: '/my/cs',
    query: {
      category: auction ? 'AUCTION' : 'ASSET',
      listingId: String(item.value.id),
      ...(auction && session.value ? { sessionId: String(session.value.id) } : {}),
      subject: `关于「${item.value.title}」的${auction ? '法拍' : '资产'}咨询`.slice(0, 60)
    }
  })
}

/** 报名成功后刷新场次报名数与「我的报名」状态 */
async function onSignupSubmitted() {
  if (item.value?.publishType !== 'FORECLOSURE') return
  session.value = await fetchAuctionSessionByListing(item.value.id)
  await loadMyAuctionSignup()
}

async function loadMyAuctionSignup() {
  if (!userStore.isLogin || !userStore.user?.id || !session.value) {
    mySignup.value = null
    return
  }
  try {
    const list = await fetchMyAuctionSignups(userStore.user.id)
    mySignup.value = list.find((u) => u.sessionId === session.value?.id) || null
  } catch {
    mySignup.value = null
  }
}

const priceText = computed(() => (item.value ? formatPrice(item.value) : ''))
const unitText = computed(() => (item.value ? unitPrice(item.value) : ''))

/** 非上架状态横幅文案（该页面此时只有发布方自己能看到） */
const statusBanner = computed(() => {
  switch (item.value?.status) {
    case 'PENDING_REVIEW':
      return {
        title: '该资产正在平台审核中，前台仅你自己可见',
        desc: '审核通过后才会在资产大厅展示。'
      }
    case 'REJECTED':
      return {
        title: '该资产审核未通过，前台仅你自己可见',
        desc: item.value?.reviewRemark
          ? '驳回原因：' + item.value.reviewRemark
          : '请修改后重新提交审核。'
      }
    case 'DRAFT':
      return { title: '这是草稿，前台仅你自己可见', desc: '提交审核通过后才会展示。' }
    case 'DEALT':
      return {
        title: '该资产已成交，已停止接受新的意向',
        desc:
          '成交时间：' + (item.value?.dealtAt || '—') +
          '。你仍可查看资产信息，或浏览其他同类资产。'
      }
    default:
      return { title: '该资产已下架，前台仅你自己可见', desc: '重新上架或重新提交审核后才会展示。' }
  }
})

/** 意向类型：按发布形式自动匹配 */
const defaultLeadType = computed<LeadType>(() => {
  switch (item.value?.publishType) {
    case 'INVEST': return 'RENT'
    default: return 'PURCHASE'
  }
})

/** 资产参数表 */
const specRows = computed(() => {
  const a = item.value?.asset
  if (!a) return []
  return [
    { label: '资产编号', value: a.assetCode },
    { label: '资产类型', value: CATEGORY_LABELS[a.category] },
    { label: '所在地区', value: assetRegionText(a) },
    { label: '建筑面积', value: `${a.area} ㎡` },
    { label: '楼层', value: a.floorInfo || '-' },
    { label: '建成年份', value: a.yearBuilt ? `${a.yearBuilt} 年` : '-' },
    { label: '朝向', value: a.orientation || '-' },
    { label: '建筑结构', value: a.structure || '-' },
    { label: '权属人', value: a.ownerName ? maskName(a.ownerName) : '-' },
    { label: '详细地址', value: a.address }
  ]
})

/** 权属人脱敏：保留首尾字符 */
function maskName(name: string): string {
  if (name.length <= 2) return name[0] + '*'
  return name[0] + '*'.repeat(Math.min(6, name.length - 2)) + name[name.length - 1]
}

/** 法拍倒计时文本 */
const signupCountdown = computed(() => {
  if (!item.value?.signupEnd) return ''
  const diff = new Date(item.value.signupEnd).getTime() - Date.now()
  if (diff <= 0) return '报名已截止'
  const days = Math.floor(diff / 86400000)
  const hours = Math.floor((diff % 86400000) / 3600000)
  return `距报名截止 ${days} 天 ${hours} 小时`
})

// ---------------- 意向表单 ----------------
const dialogVisible = ref(false)
const submitting = ref(false)
const submitted = ref(false)
const submittedNo = ref('')
const formRef = ref<FormInstance>()

const form = ref({
  leadType: 'PURCHASE' as LeadType,
  contactName: '',
  contactPhone: '',
  company: '',
  intentPrice: undefined as number | undefined,
  remark: ''
})

const rules: FormRules = {
  contactName: [{ required: true, message: '请填写联系人姓名', trigger: 'blur' }],
  contactPhone: [
    { required: true, message: '请填写联系电话', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' }
  ]
}

// ---------------- 收藏（关注） ----------------
const favorited = ref(false)
const favoriteTotal = ref(0)
const favoriting = ref(false)

/** 该资产被多少人收藏（展示 "N 人关注"） */
function refreshFavoriteCount() {
  if (item.value) favoriteTotal.value = listingFavoriteCount(item.value.id)
}

/** 点击收藏：未登录先引导登录 */
async function onToggleFavorite() {
  if (!userStore.isLogin) {
    ElMessage.warning('登录后才能收藏资产')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  favoriting.value = true
  try {
    const res = await toggleFavorite(item.value!.id, userStore.user?.id)
    favorited.value = res.favorited
    refreshFavoriteCount()
    ElMessage.success(res.favorited ? '已加入我的关注' : '已取消关注')
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    favoriting.value = false
  }
}

// ---------------- 我是否已提交过意向 ----------------
/**
 * 是否属于「近期意向」（24 小时内）
 *
 * 只有近期才禁止重复提交；历史意向（例如两个月前提交的）应允许再次发起，
 * 否则用户会被一条旧线索永久锁死在该资产上。
 */
const RECENT_LEAD_HOURS = 24

const recentLead = computed(() => {
  if (!myLead.value) return false
  const t = new Date(String(myLead.value.createdAt).replace(/-/g, '/')).getTime()
  if (Number.isNaN(t)) return false
  return Date.now() - t < RECENT_LEAD_HOURS * 3600 * 1000
})

/** 已提交的意向（有值则按钮变为「已提交意向」） */
const myLead = ref<{ leadNo: string; status: string; createdAt: string } | null>(null)

async function loadMyLead() {
  if (!item.value || !userStore.isLogin) return
  myLead.value = await fetchMyLeadOfListing(item.value.id, userStore.user?.id)
}

// ---------------- 功能开关（v5.94）：停用/只读时按钮直接锁住并说明原因 ----------------
/** 提交意向 */
const intentLock = computed(() => featureLock('INTENT_SUBMIT'))
/** 抢先锁定 */
const lockLock = computed(() => featureLock('ASSET_LOCK'))
/** 法拍报名（场次在法拍专区，这里只做详情页入口） */
const signupLock = computed(() => featureLock('AUCTION_SIGNUP'))

// ---------------- 意向人数 / 抢先锁定 ----------------
const leadTotal = ref(0)
/** 该账号对这个资产提交过几次（>1 表示历史多次） */
const myLeadTimes = ref(0)
const locking = ref(false)

function syncLeadStats() {
  if (!item.value) return
  leadTotal.value = leadCountOf(item.value.id)
  myLeadTimes.value = myLeadTimesOf(item.value.id, userStore.user?.id)
}

/** 是不是我锁定的 */
const lockedByMe = computed(
  () => item.value?.status === 'LOCKED' && item.value?.lockedByUserId === userStore.user?.id
)

/** 抢先锁定（先到先得） */
async function onLock() {
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  await userStore.refreshProfile()
  if (userStore.user?.identityStatus !== 'APPROVED') {
    ElMessage.warning('锁定成交需要完成实名认证，请先完成认证')
    router.push('/my/certification')
    return
  }
  try {
    await ElMessageBox.confirm(
      '锁定后该资产将为你保留 ' + LOCK_HOURS + ' 小时，期间其他人无法提交意向；' +
        '超时未完成签约会自动释放。确认锁定？',
      '抢先锁定资产',
      { type: 'warning', confirmButtonText: '确认锁定' }
    )
  } catch {
    return
  }
  locking.value = true
  try {
    await lockListingByUser(item.value!.id, userStore.user?.id)
    ElMessage.success('锁定成功，请尽快与运营联系完成签约')
    await reload()
  } catch (e) {
    ElMessage.error((e as Error).message || '锁定失败')
  } finally {
    locking.value = false
  }
}

/** 取消我的锁定 */
async function onCancelLock() {
  try {
    await ElMessageBox.confirm('取消后该资产将重新开放给其他用户，确认取消锁定？', '取消锁定', {
      type: 'warning',
      confirmButtonText: '确认取消'
    })
    await cancelMyLock(item.value!.id, userStore.user?.id)
    ElMessage.success('已取消锁定')
    await reload()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 重新拉取详情（锁定/成交后状态会变） */
async function reload() {
  const detail = await fetchListingDetail(Number(route.params.id), userStore.user?.id)
  item.value = detail || null
  syncLeadStats()
  syncFavoriteState()
  await loadMyLead()
}

// ---------------- 法拍开拍提醒 ----------------
const reminded = ref(false)
const reminding = ref(false)

/** 设置 / 取消开拍提醒（订阅后进入提醒窗口会立即收到站内信） */
async function onToggleReminder() {
  if (!userStore.isLogin) {
    ElMessage.warning('登录后才能设置开拍提醒')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  reminding.value = true
  try {
    const res = await setAuctionReminder(item.value!.id, userStore.user?.id, !reminded.value)
    reminded.value = res.enabled
    ElMessage.success(res.enabled ? '已设置开拍提醒，开拍前会通知你' : '已取消开拍提醒')
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    reminding.value = false
  }
}

/** 同步收藏状态（含他人收藏数） */
function syncFavoriteState() {
  if (!item.value) return
  favorited.value = userStore.isLogin ? isFavorite(item.value.id, userStore.user?.id) : false
  refreshFavoriteCount()
}

/**
 * 打开意向表单
 * 实名认证为提交意向的前置条件：未实名用户引导先去认证
 * （后端同样会校验，不只是前端拦截）
 */
async function openDialog() {
  if (!userStore.isLogin) {
    ElMessage.warning('请先登录后再提交意向')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }

  // 已提交过：不再让他重复填表，直接引导去看进度
  await loadMyLead()
  if (recentLead.value) {
    ElMessage.info('你已对该资产提交过意向，可在「我的意向」查看进度')
    router.push('/my/leads')
    return
  }

  // 关键：先拉一次最新资料 ——
  // 后台可能刚在另一个标签页通过了实名认证，本地 user 还是旧值
  await userStore.refreshProfile()
  if (userStore.user?.identityStatus !== 'APPROVED') {
    ElMessage.warning('提交意向需要完成实名认证，请先完成认证')
    router.push('/my/certification')
    return
  }
  form.value.leadType = defaultLeadType.value
  form.value.contactName = userStore.user?.realName || ''
  form.value.contactPhone = userStore.user?.phone || ''
  submitted.value = false
  dialogVisible.value = true
}

async function onSubmit() {
  if (!formRef.value || !item.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    submitting.value = true
    try {
      const res = await submitLead({
        listingId: item.value!.id,
        leadType: form.value.leadType,
        contactName: form.value.contactName,
        contactPhone: form.value.contactPhone,
        company: form.value.company || undefined,
        intentPrice: form.value.intentPrice,
        remark: form.value.remark || undefined,
        // 意向强制绑定登录账号（后端对应 lead.user_id）
        userId: userStore.user?.id
      })
      submittedNo.value = res.leadNo
      submitted.value = true
      ElMessage.success('意向已提交，我们会尽快与你联系')
      // 按钮状态改为「已提交意向」
      await loadMyLead()
    } catch (e) {
      ElMessage.error((e as Error).message || '提交失败')
    } finally {
      submitting.value = false
    }
  })
}

onMounted(async () => {
  const id = Number(route.params.id)
  try {
    const [detail, rel] = await Promise.all([
      // 带 viewerId：草稿/待审核/已驳回的资产只有发布方本人能打开（预览）
      fetchListingDetail(id, userStore.user?.id),
      fetchRelated(id)
    ])
    item.value = detail || null
    related.value = rel
    // 真实模式：先等状态快照落地，再让同步读函数（收藏/提醒/意向人数）取值
    if (userStore.isLogin) await hydrateMyState()
    // 浏览记录：只有登录用户才记录（归属由服务端按 token 判定）
    if (item.value && userStore.isLogin) {
      recordView(item.value.id)
    }
    // 收藏状态与「是否已提交意向」都要按当前账号查
    syncFavoriteState()
    syncLeadStats()
    reminded.value = isAuctionReminded(id, userStore.user?.id)
    if (item.value?.publishType === 'FORECLOSURE') {
      session.value = await fetchAuctionSessionByListing(item.value.id)
      await loadMyAuctionSignup()
    }
    await loadMyLead()
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div v-loading="loading" class="ap-container detail">
    <template v-if="item">
      <!-- 只读/停用时的说明：按钮锁住之外，还要告诉用户"为什么" -->
      <FeatureBanner :feature="detailFeature" />

      <!-- 非上架状态：只有发布方本人能看到本页，明确提示避免误以为已生效 -->
      <el-alert
        v-if="item.status !== 'PUBLISHED' && item.status !== 'DEALT'"
        :type="item.status === 'PENDING_REVIEW' ? 'warning' : item.status === 'REJECTED' ? 'error' : 'info'"
        :closable="false"
        show-icon
        class="preview-banner"
        :title="statusBanner.title"
      >
        <template #default>
          {{ statusBanner.desc }}
          <el-button
            v-if="userStore.isEnterprise || userStore.isAdmin"
            text
            type="primary"
            size="small"
            @click="router.push('/my/listings')"
          >去「我发布的资产」</el-button>
        </template>
      </el-alert>
      <!-- 面包屑 -->
      <el-breadcrumb separator="/" class="crumb">
        <el-breadcrumb-item :to="{ path: '/' }">首页</el-breadcrumb-item>
        <el-breadcrumb-item :to="{ path: '/listings' }">资产大厅</el-breadcrumb-item>
        <el-breadcrumb-item :to="{ path: '/listings', query: { publishType: item.publishType } }">
          {{ item.publishType === 'SALE' ? '出售' : item.publishType === 'INVEST' ? '招商' : '法拍' }}
        </el-breadcrumb-item>
        <el-breadcrumb-item>{{ item.asset.assetCode }}</el-breadcrumb-item>
      </el-breadcrumb>

      <div class="main">
        <!-- ============ 左栏 ============ -->
        <div class="left">
          <!-- 图片 -->
          <div class="ap-card gallery">
            <el-carousel height="420px" :autoplay="false" indicator-position="outside">
              <el-carousel-item v-for="(img, i) in item.asset.images" :key="i">
                <img :src="img" class="gallery-img" :alt="item.title" />
              </el-carousel-item>
            </el-carousel>
          </div>

          <!-- 标题区 -->
          <div class="ap-card head">
            <div class="head-top">
              <TypeTag :type="item.publishType" size="large" />
              <h1>{{ item.title }}</h1>
            </div>
            <p class="summary">{{ item.summary }}</p>
            <div class="head-meta">
              <span>{{ CATEGORY_LABELS[item.asset.category] }}</span>
              <el-divider direction="vertical" />
              <span>{{ item.asset.area }} ㎡</span>
              <el-divider direction="vertical" />
              <span>{{ assetRegionText(item.asset) }}</span>
              <el-divider direction="vertical" />
              <span>浏览 {{ item.viewCount }} 次</span>
              <el-divider direction="vertical" />
              <span>意向 {{ item.leadCount }} 条</span>
            </div>
          </div>

          <!-- 法拍公告与风险提示 -->
          <div v-if="item.publishType === 'FORECLOSURE'" class="ap-card court">
            <h2 class="ap-page-title">司法拍卖信息</h2>
            <div class="court-banner">{{ signupCountdown }}</div>
            <div v-if="session" style="display:flex;gap:14px;align-items:center;flex-wrap:wrap;margin-bottom:12px;font-size:13px;color:var(--ap-text-secondary)">
              <el-tag size="small" effect="dark" :type="session.result ? 'info' : 'danger'">
                {{ session.result ? (session.result.outcome === 'SOLD' ? '已成交' : session.result.outcome === 'UNSOLD' ? '流拍' : '已撤回') : AUCTION_STATUS_LABELS[session.status] }}
              </el-tag>
              <span>第 {{ session.round }} 轮</span>
              <span>{{ session.signupCount }} 人已报名</span>
              <span v-if="session.result?.dealPrice">成交价 {{ session.result.dealPrice }} 万元</span>
              <a v-if="session.announcementUrl" :href="session.announcementUrl" target="_blank">查看法院公告</a>
            </div>

            <el-descriptions :column="2" border>
              <el-descriptions-item label="处置法院">{{ item.courtName }}</el-descriptions-item>
              <el-descriptions-item label="案号">{{ item.caseNo }}</el-descriptions-item>
              <el-descriptions-item label="起拍价">
                <span class="hl">{{ item.startPrice }} 万元</span>
              </el-descriptions-item>
              <el-descriptions-item label="保证金">
                <span class="hl">{{ item.deposit }} 万元</span>
              </el-descriptions-item>
              <el-descriptions-item label="报名开始">{{ item.signupStart }}</el-descriptions-item>
              <el-descriptions-item label="报名截止">{{ item.signupEnd }}</el-descriptions-item>
              <el-descriptions-item label="开拍时间" :span="2">
                <b>{{ item.auctionTime }}</b>
              </el-descriptions-item>
            </el-descriptions>

            <el-alert type="error" :closable="false" show-icon class="risk">
              <template #title>竞买风险提示</template>
              <template #default>
                <ul class="risk-list">
                  <li>标的物按现状拍卖，法院不承担瑕疵担保责任，请务必实地看样。</li>
                  <li>欠缴的物业费、水电费、税费等可能由买受人承担，请自行核实。</li>
                  <li>腾退交付时间以法院实际执行进度为准，可能存在延迟。</li>
                  <li>保证金须在报名截止前缴入法院指定账户，逾期视为放弃。</li>
                </ul>
              </template>
            </el-alert>
          </div>

          <!-- 资产参数 -->
          <div class="ap-card">
            <h2 class="ap-page-title">资产参数</h2>
            <el-descriptions :column="2" border>
              <el-descriptions-item v-for="row in specRows" :key="row.label" :label="row.label">
                {{ row.value }}
              </el-descriptions-item>
            </el-descriptions>
          </div>

          <!-- 招商条件 -->
          <div v-if="item.publishType === 'INVEST'" class="ap-card">
            <h2 class="ap-page-title">招商条件</h2>
            <el-descriptions :column="2" border>
              <el-descriptions-item label="租金">
                {{ item.rentPrice }} {{ item.rentUnit }}
              </el-descriptions-item>
              <el-descriptions-item label="租期要求">{{ item.leaseTerm }}</el-descriptions-item>
              <el-descriptions-item label="其他条件" :span="2">
                {{ item.investCondition }}
              </el-descriptions-item>
            </el-descriptions>
          </div>

          <!-- 资产描述 -->
          <div class="ap-card">
            <h2 class="ap-page-title">资产描述</h2>
            <p class="desc">{{ item.asset.description }}</p>
          </div>
        </div>

        <!-- ============ 右栏 ============ -->
        <aside class="right">
          <!-- 价格与转化 -->
          <div class="ap-card price-card">
            <div class="price-label">
              {{ item.publishType === 'SALE' ? '出售价格' : item.publishType === 'INVEST' ? '租金' : '起拍价' }}
            </div>
            <div class="price">{{ priceText }}</div>
            <div v-if="unitText" class="unit">{{ unitText }}</div>

            <!-- 已成交：锁定，不再接受意向 -->
            <template v-if="item.status === 'DEALT'">
              <el-button type="info" size="large" class="cta-btn" disabled>
                该资产已成交
              </el-button>
              <el-button size="large" class="cta-btn" @click="router.push('/listings')">
                浏览其他资产
              </el-button>
              <div class="tip deal-tip">
                <el-icon><InfoFilled /></el-icon>
                资产已锁定，无法再提交新的意向；已提交的意向由运营另行通知
              </div>
            </template>

            <!-- 近期已提交 → 不可重复；显示进度入口与提交信息 -->
            <template v-else-if="recentLead">
              <el-button type="success" size="large" class="cta-btn" plain disabled>
                ✓ 已提交意向
              </el-button>
              <el-button size="large" class="cta-btn" @click="router.push('/my/leads')">
                查看我的意向进度
              </el-button>
              <div class="tip lead-tip">
                <el-icon><InfoFilled /></el-icon>
                已于 {{ myLead?.createdAt }} 提交（{{ myLead?.leadNo }}）
                <template v-if="myLeadTimes > 1">· 这是你第 {{ myLeadTimes }} 次提交</template>
                ，运营人员会尽快与你联系
              </div>
            </template>
            <template v-else>
              <!-- 历史意向（超过 24 小时）：允许再次提交，并说明上次情况 -->
              <el-alert
                v-if="myLead"
                type="info"
                :closable="false"
                show-icon
                class="history-lead"
              >
                <template #title>
                  你曾在 {{ myLead?.createdAt }} 提交过意向（{{ myLead?.leadNo }}），可再次发起
                </template>
                <template #default>
                  <span v-if="myLeadTimes > 1">这是第 {{ myLeadTimes + 1 }} 次提交；</span>
                  历史意向仍保留在「我的意向」中可查。
                </template>
              </el-alert>
              <template v-if="item.publishType === 'FORECLOSURE'">
                <el-button
                  :type="mySignup ? 'success' : 'danger'"
                  :plain="!!mySignup"
                  size="large"
                  class="cta-btn"
                  :disabled="signupLock.locked || (!mySignup && session?.canSignup === false)"
                  @click="goAuctionSignup"
                >
                  {{ signupLock.locked ? '报名暂停' : signupButtonText }}
                </el-button>
                <div v-if="signupLock.locked" class="feature-tip">{{ signupLock.shortTip }}</div>
                <el-button size="large" class="cta-btn" @click="router.push('/foreclosure')">查看所有场次</el-button>
                <el-button size="large" class="cta-btn" @click="goCsConsult">咨询此问题</el-button>
                <div class="tip">
                  {{ mySignup ? '你已报名该场次，可在「我的法拍报名」查看审核进度' : '报名需完成实名认证；保证金缴纳与竞价以法院公告为准，平台不代收资金' }}
                </div>
              </template>
              <template v-else>
                <el-button
                  type="primary"
                  size="large"
                  class="cta-btn"
                  :disabled="intentLock.locked"
                  @click="openDialog"
                >
                  {{ intentLock.locked ? '暂不接受意向' : (myLead ? '再次提交意向' : '我有意向') }}
                </el-button>
                <div v-if="intentLock.locked" class="feature-tip">{{ intentLock.shortTip }}</div>
                <el-button size="large" class="cta-btn" @click="router.push('/listings')">
                  查看其他资产
                </el-button>
                <el-button size="large" class="cta-btn" @click="goCsConsult">咨询此问题</el-button>
                <div class="tip">
                  <el-icon><InfoFilled /></el-icon>
                  提交意向后，运营人员将在 1 个工作日内与你联系
                </div>
              </template>
            </template>

            <!-- 意向人数 / 锁定状态 -->
            <div v-if="item.publishType !== 'FORECLOSURE'" class="lead-stat">
              <span class="lead-num">{{ leadTotal }}</span>
              <span class="lead-label">人已提交意向</span>
              <el-tag v-if="item.status === 'LOCKED'" type="warning" size="small" effect="dark">
                已被锁定
              </el-tag>
              <el-tag v-else-if="item.status === 'DEALT'" type="success" size="small" effect="dark">
                已成交
              </el-tag>
            </div>

            <!-- 抢先锁定：先到先得 -->
            <template v-if="item.status === 'PUBLISHED' && item.publishType !== 'FORECLOSURE'">
              <el-button
                class="cta-btn lock-btn"
                size="large"
                :loading="locking"
                :disabled="lockLock.locked"
                @click="onLock"
              >{{ lockLock.locked ? '锁定已暂停' : '立即锁定成交（先到先得）' }}</el-button>
              <div v-if="lockLock.locked" class="feature-tip">{{ lockLock.shortTip }}</div>
              <div v-else class="tip">
                <el-icon><InfoFilled /></el-icon>
                锁定后为你保留 {{ LOCK_HOURS }} 小时，其他人无法再提交意向
              </div>
            </template>

            <!-- 已被锁定 -->
            <template v-else-if="item.status === 'LOCKED'">
              <el-alert
                v-if="lockedByMe"
                type="success"
                :closable="false"
                show-icon
                class="lock-alert"
                title="你已锁定该资产"
              >
                <template #default>
                  <p class="lock-line">锁定时间：{{ item.lockedAt }}</p>
                  <p class="lock-line">
                    请在 {{ item.lockExpiresAt }} 前与运营完成签约，超时将自动释放。
                  </p>
                  <el-button size="small" @click="onCancelLock">取消锁定</el-button>
                </template>
              </el-alert>
              <el-alert
                v-else
                type="warning"
                :closable="false"
                show-icon
                class="lock-alert"
                title="该资产已被其他用户抢先锁定"
              >
                <template #default>
                  锁定期 {{ LOCK_HOURS }} 小时，超时未成交会自动释放，届时可再次关注。
                </template>
              </el-alert>
            </template>

            <!-- 法拍开拍提醒（仅法拍类展示） -->
            <div v-if="item.publishType === 'FORECLOSURE'" class="fav-row remind-row">
              <el-button
                :type="reminded ? 'success' : 'default'"
                :loading="reminding"
                class="fav-btn"
                @click="onToggleReminder"
              >
                <span class="fav-icon">🔔</span>
                {{ reminded ? '已设置开拍提醒' : '开拍提醒我' }}
              </el-button>
              <span class="fav-count">{{ item.auctionTime ? '开拍 ' + item.auctionTime : '' }}</span>
            </div>

            <!-- 收藏 / 关注 -->
            <div class="fav-row">
              <el-button
                :type="favorited ? 'warning' : 'default'"
                :loading="favoriting"
                class="fav-btn"
                @click="onToggleFavorite"
              >
                <span class="fav-icon">{{ favorited ? '★' : '☆' }}</span>
                {{ favorited ? '已关注' : '关注此资产' }}
              </el-button>
              <span class="fav-count">{{ favoriteTotal }} 人关注</span>
            </div>
          </div>

          <!-- 联系方式 -->
          <div class="ap-card">
            <h2 class="ap-page-title">联系方式</h2>
            <div class="contact-row">
              <span class="contact-label">客服电话</span>
              <span class="contact-value">400-000-0000</span>
            </div>
            <div class="contact-row">
              <span class="contact-label">服务时间</span>
              <span class="contact-value">周一至周五 9:00-18:00</span>
            </div>
            <div class="contact-row">
              <span class="contact-label">在线咨询</span>
              <span class="contact-value">
                <el-button link type="primary" @click="goCsConsult">就这个标的咨询客服 →</el-button>
              </span>
            </div>
            <el-alert
              v-if="item.publishType !== 'FORECLOSURE'"
              type="info"
              :closable="false"
              title="具体联系人信息在提交意向并由运营确认后提供。"
            />
            <el-alert
              v-else
              type="info"
              :closable="false"
              title="报名资格与保证金事宜以法院公告为准。"
            />
          </div>

          <!-- 发布信息 -->
          <div class="ap-card">
            <h2 class="ap-page-title">发布信息</h2>
            <div class="contact-row">
              <span class="contact-label">发布时间</span>
              <span class="contact-value">{{ item.publishedAt }}</span>
            </div>
            <div class="contact-row">
              <span class="contact-label">发布形式</span>
              <span class="contact-value">
                {{ item.publishType === 'SALE' ? '出售' : item.publishType === 'INVEST' ? '招商' : '司法拍卖' }}
              </span>
            </div>
            <div class="contact-row">
              <span class="contact-label">资产编号</span>
              <span class="contact-value">{{ item.asset.assetCode }}</span>
            </div>
          </div>
        </aside>
      </div>

      <!-- 相关推荐 -->
      <section class="related">
        <div class="section-head">
          <h2>相关资产推荐</h2>
        </div>
        <div class="related-grid">
          <ListingCard v-for="r in related" :key="r.id" :item="r" />
        </div>
      </section>
    </template>

    <el-empty v-else-if="!loading" description="资产不存在或已下架">
      <el-button type="primary" @click="router.push('/listings')">返回资产大厅</el-button>
    </el-empty>

    <!-- ============ 意向表单 ============ -->
    <el-dialog v-model="dialogVisible" title="提交意向" width="560px" destroy-on-close>
      <template v-if="submitted">
        <el-result icon="success" title="提交成功" :sub-title="`意向编号：${submittedNo}`">
          <template #extra>
            <p class="result-tip">
              我们已收到你的意向，运营人员将在 1 个工作日内与你联系。<br />
              你也可以在「我的意向」中查看处理进度。
            </p>
            <el-button @click="dialogVisible = false">继续浏览</el-button>
            <el-button type="primary" @click="router.push('/my/leads')">查看我的意向</el-button>
          </template>
        </el-result>
      </template>

      <template v-else>
        <p class="dialog-asset">{{ item?.title }}</p>
        <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
          <el-form-item label="意向类型">
            <el-radio-group v-model="form.leadType">
              <el-radio value="PURCHASE">购买</el-radio>
              <el-radio value="RENT">承租</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="联系人" prop="contactName">
            <el-input v-model="form.contactName" placeholder="请输入姓名" />
          </el-form-item>
          <el-form-item label="联系电话" prop="contactPhone">
            <el-input v-model="form.contactPhone" placeholder="请输入手机号" maxlength="11" />
          </el-form-item>
          <el-form-item label="公司/单位">
            <el-input v-model="form.company" placeholder="选填" />
          </el-form-item>
          <el-form-item :label="item?.publishType === 'INVEST' ? '意向租金' : '意向出价'">
            <el-input-number
              v-model="form.intentPrice"
              :min="0"
              :precision="2"
              :controls="false"
              style="width: 180px"
            />
            <span class="unit-hint">
              {{ item?.publishType === 'INVEST' ? '元/㎡/月' : '万元' }}
            </span>
          </el-form-item>
          <el-form-item label="留言">
            <el-input
              v-model="form.remark"
              type="textarea"
              :rows="3"
              placeholder="可填写看房时间、特殊需求等"
              maxlength="300"
              show-word-limit
            />
          </el-form-item>
        </el-form>
      </template>

      <template v-if="!submitted" #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="onSubmit">提交意向</el-button>
      </template>
    </el-dialog>

    <!-- 法拍报名：在本页弹窗，不再跳转法拍专区 -->
    <AuctionSignupDialog
      v-model="signupVisible"
      :session="session"
      @submitted="onSignupSubmitted"
    />
  </div>
</template>

<style scoped>
.history-lead {
  margin-bottom: 10px;
  align-items: flex-start;
}

.lead-stat {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--ap-border);
}

.lead-num {
  font-size: 20px;
  font-weight: 700;
  color: var(--ap-primary);
}

.lead-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
  flex: 1;
}

.lock-btn {
  margin-top: 10px;
  width: 100%;
}

.lock-alert {
  margin-top: 12px;
  align-items: flex-start;
}

.lock-line {
  margin: 2px 0;
  line-height: 1.7;
}

.deal-tip {
  color: #b45309;
}

.remind-row {
  border-top: none;
  padding-top: 0;
  margin-top: 8px;
}

.preview-banner {
  margin-bottom: 16px;
  align-items: flex-start;
}

.detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.crumb {
  margin-bottom: 4px;
}

.main {
  display: grid;
  grid-template-columns: 1fr 320px;
  gap: 20px;
  align-items: start;
}

.left {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.gallery-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.head-top {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.head-top h1 {
  margin: 0;
  font-size: 22px;
  line-height: 1.5;
}

.summary {
  margin: 12px 0;
  color: var(--ap-text-secondary);
}

.head-meta {
  display: flex;
  align-items: center;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.court-banner {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-weight: 600;
  padding: 10px 14px;
  border-radius: var(--ap-radius);
  margin-bottom: 14px;
}

.hl {
  color: #c2410c;
  font-weight: 700;
}

.risk {
  margin-top: 14px;
}

.risk-list {
  margin: 6px 0 0;
  padding-left: 18px;
  line-height: 1.9;
}

.desc {
  margin: 0;
  line-height: 2;
  color: var(--ap-text);
  white-space: pre-line;
}

/* 右栏 */
.right {
  display: flex;
  flex-direction: column;
  gap: 16px;
  position: sticky;
  top: 88px;
}

.price-card {
  text-align: center;
}

.price-label {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.price {
  font-size: 26px;
  font-weight: 700;
  color: #c2410c;
  margin: 8px 0 4px;
}

.unit {
  font-size: 12px;
  color: var(--ap-text-secondary);
  margin-bottom: 16px;
}

.cta-btn {
  width: 100%;
  margin: 0 0 10px !important;
}

.fav-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--ap-border);
}

.fav-btn {
  flex: 1;
}

.fav-icon {
  margin-right: 4px;
  font-size: 15px;
}

.fav-count {
  font-size: 12px;
  color: var(--ap-text-secondary);
  white-space: nowrap;
}

.lead-tip {
  color: #15803d;
}

.tip {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  font-size: 12px;
  color: #9ca3af;
  text-align: left;
  line-height: 1.6;
  margin-top: 6px;
}

.contact-row {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  padding: 7px 0;
  border-bottom: 1px dashed var(--ap-border);
}

.contact-row:last-of-type {
  border-bottom: none;
  margin-bottom: 10px;
}

.contact-label {
  color: var(--ap-text-secondary);
}

.contact-value {
  color: var(--ap-text);
  font-weight: 500;
}

.section-head h2 {
  margin: 8px 0 16px;
  font-size: 20px;
}

.related-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
}

.dialog-asset {
  margin: 0 0 16px;
  padding: 10px 12px;
  background: var(--ap-bg);
  border-radius: var(--ap-radius);
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.unit-hint {
  margin-left: 8px;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.result-tip {
  margin: 0 0 16px;
  color: var(--ap-text-secondary);
  line-height: 1.8;
}

@media (max-width: 1100px) {
  .main {
    grid-template-columns: 1fr;
  }
  .right {
    position: static;
  }
  .related-grid {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>

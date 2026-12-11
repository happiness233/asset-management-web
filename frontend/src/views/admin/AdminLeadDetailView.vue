<script setup lang="ts">
/**
 * 后台：标的线索详情（一个标的 = 一页）
 *
 * v5.33：意向人从「卡片网格」改为「汇总表格」——同一标的可能有十几位意向人，
 *        卡片横向铺开后无法横向对比姓名 / 报价 / 状态 / 跟进人，也难一眼扫完。
 *
 * v5.84：跟进面板从「行内展开」改为「居中弹窗」。展开行会把表格撑成不规则的长短块，
 *        一次只能看清一个人、还要来回滚动，十个意向人就是十条参差不齐的空白。
 *        现在表格保持等高，点「跟进」开弹窗看留言 / 时间线 / 填跟进，关掉就回到可对比的列表。
 *
 * 排列：默认按提交时间倒序（最新的在最上面），可切换最早在前 / 出价高在前；
 *      成交人始终置顶（成交后要一眼看出是谁成交的）。
 */
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchLeadGroup, fetchLeads, updateLeadStatus, dealByLead, dealListing, deleteLead,
  maskPhone, revealSensitive, onMockDataChange,
  LEAD_STATUS_LABELS, LEAD_STATUS_TAG, LEAD_TYPE_LABELS,
  type LeadVO, type LeadGroupVO
} from '@/api'
import TypeTag from '@/components/TypeTag.vue'
import LeadFollowPanel from '@/components/LeadFollowPanel.vue'
import { useUserStore } from '@/stores/user'
import { useSensitiveReveal } from '@/composables/useSensitiveReveal'
import { thumbOf } from '@/utils/media'
import { useReadOnly } from '@/utils/readonly'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
/** 账号级只读：成交 / 标记无效 / 删除 / 跟进一律置灰 */
const ro = useReadOnly()

const listingId = computed(() => Number(route.params.listingId))
const loading = ref(false)
const group = ref<LeadGroupVO | null>(null)
const leads = ref<LeadVO[]>([])
const sort = ref<'latest' | 'oldest' | 'price'>('latest')

const LISTING_STATUS_LABELS: Record<string, string> = {
  DRAFT: '草稿', PENDING_REVIEW: '待审核', PUBLISHED: '在售', REJECTED: '已驳回',
  OFFLINE: '已下架', CLOSED: '已关闭', DEALT: '已成交', LOCKED: '已锁定'
}

const statusLabel = computed(() => {
  const s = group.value?.listingStatus
  return s ? LISTING_STATUS_LABELS[s] || s : '—'
})

/** 前台可见的三种状态才能跳到 C 端详情页；其余状态管理员打开会 404 */
const canPreview = computed(() =>
  ['PUBLISHED', 'LOCKED', 'DEALT'].includes(String(group.value?.listingStatus))
)

const counts = computed(() => ({
  total: leads.value.length,
  pending: leads.value.filter((l) => l.status === 'NEW').length,
  following: leads.value.filter((l) => l.status === 'FOLLOWING').length,
  valid: leads.value.filter((l) => l.status === 'VALID').length,
  deal: leads.value.filter((l) => l.status === 'DEAL').length
}))

const isDealt = computed(() => group.value?.listingStatus === 'DEALT')

/** 成交人（状态为 DEAL 的那条线索）；成交后必须一眼看出是谁成交的 */
const dealtLead = computed(() => leads.value.find((l) => l.status === 'DEAL') || null)
const closedCount = computed(() => leads.value.filter((l) => l.status === 'CLOSED').length)

/**
 * 成交人置顶，其余按当前排序。
 * 原因：成交后表格里会出现「已成交」和「资产已成交」两个相似状态，
 *      不置顶、不打标的话，运营容易误以为还在跟进阶段，甚至重复撮合。
 */
const orderedLeads = computed(() => {
  const win = dealtLead.value
  if (!win) return leads.value
  return [win, ...leads.value.filter((l) => l.id !== win.id)]
})

// ---------------- 加载 ----------------
async function load() {
  loading.value = true
  try {
    const [g, res] = await Promise.all([
      fetchLeadGroup(listingId.value),
      fetchLeads({ listingId: listingId.value, size: 9999, sort: sort.value })
    ])
    group.value = g || null
    leads.value = res.list
    // 弹窗开着时把对象换成最新那条：保存跟进后时间线要立刻长出记录，否则弹窗里还是旧数据
    if (activeLead.value) {
      const fresh = leads.value.find((l) => l.id === activeLead.value!.id)
      if (fresh) activeLead.value = fresh
      else followVisible.value = false
    }
  } finally {
    loading.value = false
  }
}

function onSortChange() {
  load()
}

// ---------------- 跟进弹窗（一次只看一个人，表格保持等高） ----------------
const followVisible = ref(false)
const activeLead = ref<LeadVO | null>(null)

function openFollow(lead: LeadVO) {
  activeLead.value = lead
  followVisible.value = true
}

function asLead(row: unknown): LeadVO {
  return row as LeadVO
}

function rowClassName({ row }: { row: LeadVO }) {
  // lead-row 作为数据行的稳定选择器（展开行不共享），便于回归脚本与排查
  const cls = ['lead-row']
  if (row.status === 'DEAL') cls.push('row-winner', 'is-winner')
  if (row.status === 'CLOSED' || row.status === 'CANCELLED') cls.push('row-muted', 'is-closed')
  return cls.join(' ')
}

async function markInvalid(lead: LeadVO) {
  try {
    await ElMessageBox.confirm('确定将该意向标记为无效吗？', '操作确认', { type: 'warning' })
    await updateLeadStatus(lead.id, 'INVALID')
    ElMessage.success('已标记为无效')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 敏感信息：列表一律脱敏，逐条查看完整 ----------------
const revealed = ref<Record<number, string>>({})
/** 权限分级与其它后台页共用一套规则：超管免确认，运营管理员确认一次 */
const { confirmIfNeeded, revealLock } = useSensitiveReveal()

async function revealPhone(lead: LeadVO) {
  if (revealLock.value.locked) {
    ElMessage.warning(revealLock.value.shortTip)
    return
  }
  if (!(await confirmIfNeeded('手机号'))) return
  if (lead.userId) {
    revealed.value[lead.id] = await revealSensitive(lead.userId, 'phone')
  } else {
    // 历史线索可能没有关联账号，直接展示（仍会提示已留痕）
    revealed.value[lead.id] = lead.contactPhone
  }
  ElMessage.success('已记录本次查看')
}

// ---------------- 成交与删除 ----------------
async function onDealByLead(lead: LeadVO) {
  const tip = '确认成交后：该资产将锁定为「已成交」、自动下架，同一资产的其他意向将自动关闭并通知对方。'
  try {
    let remark = ''
    if (userStore.isSuperAdmin) {
      await ElMessageBox.confirm(tip + '确认继续？', '确认成交', {
        type: 'warning',
        confirmButtonText: '确认成交'
      })
    } else {
      const res = await ElMessageBox.prompt(tip + '请填写成交备注（成交价、付款方式等）：', '确认成交', {
        type: 'warning',
        confirmButtonText: '确认成交',
        inputPlaceholder: '例如：成交价 2680 万，全款，已签合同',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写成交备注')
      })
      remark = res.value.trim()
    }
    await dealByLead(lead.id, remark || undefined)
    ElMessage.success('已成交，资产已锁定')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 资产级成交：没有任何意向人，或整体处置时用 */
async function onDealAsset() {
  const tip = '标记成交后：该资产将下架并停止接受新意向，未结束的意向会被关闭。'
  try {
    let remark = ''
    if (userStore.isSuperAdmin) {
      await ElMessageBox.confirm(tip + '确认继续？', '标记资产成交', {
        type: 'warning',
        confirmButtonText: '标记成交'
      })
    } else {
      const res = await ElMessageBox.prompt(tip + '请填写成交备注（成交方式、买受人、依据等）：', '标记资产成交', {
        type: 'warning',
        confirmButtonText: '标记成交',
        inputPlaceholder: '例如：线下协议成交，买受人某公司，成交价 3200 万',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写成交备注')
      })
      remark = res.value.trim()
    }
    await dealListing(listingId.value, remark || undefined)
    ElMessage.success('资产已标记成交')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

async function onDeleteLead(lead: LeadVO) {
  try {
    await ElMessageBox.confirm(
      '删除后该线索不再出现在列表与统计中（数据保留备查）。确认删除？',
      '删除线索',
      { type: 'warning', confirmButtonText: '确认删除' }
    )
    await deleteLead(lead.id)
    ElMessage.success('已删除线索')
    if (activeLead.value?.id === lead.id) followVisible.value = false
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

function goBack() {
  router.push({ name: 'AdminLeads' })
}

onMounted(load)
onUnmounted(onMockDataChange(load))
watch(listingId, load)
</script>

<template>
  <div v-loading="loading" class="lead-detail">
    <!-- 返回 + 标题 -->
    <div class="head">
      <el-button text class="back" @click="goBack">← 返回线索管理</el-button>
      <h2 class="ap-page-title">标的线索详情</h2>
    </div>

    <el-empty v-if="!group" description="标的或线索不存在（可能已被删除）" :image-size="110">
      <el-button type="primary" @click="goBack">返回线索管理</el-button>
    </el-empty>

    <template v-else>
      <!-- 标的概况 -->
      <div class="ap-card asset-head">
        <div class="ah-top">
          <div class="ah-cover">
            <img v-if="group.coverUrl" :src="thumbOf(group.coverUrl)" :alt="group.listingTitle" />
            <span v-else class="ah-cover-ph">资</span>
          </div>
          <div class="ah-main">
            <div class="ah-title-row">
              <TypeTag :type="group.publishType" size="small" />
              <h3 class="ah-title">{{ group.listingTitle }}</h3>
              <el-tag size="small" effect="plain">{{ statusLabel }}</el-tag>
              <el-tag v-if="group.listingDeleted" type="danger" size="small" effect="plain">标的已删除</el-tag>
            </div>
            <div class="ah-meta">
              <span>{{ group.priceText || '价格面议' }}</span>
              <span v-if="group.categoryLabel">· {{ group.categoryLabel }}</span>
              <span v-if="group.area">· {{ group.area }} ㎡</span>
              <span v-if="group.regionText">· {{ group.regionText }}</span>
            </div>
            <div class="ah-addr">{{ group.address || '—' }}</div>
            <div class="ah-owner">
              发布方：{{ group.ownerName }}
              <router-link v-if="canPreview" :to="`/listings/${group.listingId}`" target="_blank" class="ah-link">
                查看前台详情
              </router-link>
              <span v-else class="ah-offline">未上架（前台不可见）</span>
            </div>
          </div>
          <div class="ah-actions">
            <el-button
              v-if="!isDealt"
              type="success"
              plain
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="onDealAsset"
            >标记资产成交</el-button>
            <el-tag v-else type="info" size="small">资产已成交</el-tag>
          </div>
        </div>

        <!-- 线索汇总 -->
        <div class="ah-stats">
          <div class="as-item"><b>{{ counts.total }}</b><span>全部意向</span></div>
          <div class="as-item warn"><b>{{ counts.pending }}</b><span>待跟进</span></div>
          <div class="as-item"><b>{{ counts.following }}</b><span>跟进中</span></div>
          <div class="as-item"><b>{{ counts.valid }}</b><span>有效</span></div>
          <div class="as-item ok"><b>{{ counts.deal }}</b><span>已成交</span></div>
        </div>

        <!-- 成交结论：明确「谁成交、什么时候、其余人怎么了」，避免与「跟进中」混淆 -->
        <div v-if="isDealt" class="deal-banner">
          <div class="db-main">
            <span class="db-badge">本标的已成交</span>
            <template v-if="dealtLead">
              <span class="db-text">
                成交人：<b>{{ dealtLead.contactName }}</b>
                <span class="db-phone">{{ revealed[dealtLead.id] || maskPhone(dealtLead.contactPhone) }}</span>
              </span>
              <span v-if="group.dealtAt" class="db-text">成交时间：{{ group.dealtAt }}</span>
            </template>
            <span v-else class="db-text">由运营标记成交（无意向人记录）</span>
          </div>
          <div class="db-sub">
            <template v-if="closedCount">
              其余 {{ closedCount }} 位意向人已自动关闭（<b>未成交</b>，仅保留沟通记录），不再接受新的跟进与成交。
            </template>
            <template v-else>已停止接受新的意向与跟进成交。</template>
            <template v-if="group.dealRemark">　成交备注：{{ group.dealRemark }}</template>
          </div>
        </div>
      </div>

      <!-- 意向人汇总表 -->
      <div class="ap-card leads-wrap">
        <div class="lw-head ap-section-head">
          <div class="lw-title">
            意向人（{{ leads.length }}）
            <span class="lw-sub">
              {{ isDealt ? '成交人置顶，其余按提交时间排列' : '按提交时间排列' }}；点「跟进」打开该客户的留言、跟进记录与表单
            </span>
          </div>
          <el-radio-group v-model="sort" size="small" @change="onSortChange">
            <el-radio-button value="latest">最新在前</el-radio-button>
            <el-radio-button value="oldest">最早在前</el-radio-button>
            <el-radio-button value="price">出价高在前</el-radio-button>
          </el-radio-group>
        </div>

        <el-table
          :data="orderedLeads"
          row-key="id"
          :row-class-name="rowClassName"
          stripe
          class="ap-table lead-table"
          style="width: 100%"
        >
          <el-table-column label="线索编号" width="112">
            <template #default="{ row }">
              <span class="cell-code" :title="row.leadNo">#{{ row.leadNo.slice(-4) }}</span>
              <span v-if="row.status === 'NEW'" class="cell-new">新</span>
            </template>
          </el-table-column>

          <el-table-column label="意向人" min-width="150">
            <template #default="{ row }">
              <div class="cell-title ld-name">
                {{ row.contactName }}
                <span v-if="row.status === 'DEAL'" class="ld-winner">成交人</span>
              </div>
              <div v-if="row.company" class="cell-sub">{{ row.company }}</div>
              <div v-else-if="row.status === 'CLOSED'" class="cell-sub">资产已由他人成交，本条随之关闭</div>
            </template>
          </el-table-column>

          <el-table-column label="联系方式" width="170">
            <template #default="{ row }">
              <div class="cell-phone">
                <span class="ld-phone">{{ revealed[row.id] || maskPhone(row.contactPhone) }}</span>
                <el-button
                  v-if="!revealed[row.id]"
                  text
                  type="primary"
                  size="small"
                  class="ld-reveal"
                  :disabled="revealLock.locked"
                  :title="revealLock.shortTip"
                  @click="revealPhone(asLead(row))"
                >{{ revealLock.locked ? (ro.isReadOnly ? '只读不可见' : '已停用') : '查看完整' }}</el-button>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="意向类型" width="100">
            <template #default="{ row }">{{ LEAD_TYPE_LABELS[row.leadType as keyof typeof LEAD_TYPE_LABELS] }}</template>
          </el-table-column>

          <el-table-column label="意向价" width="112" align="right">
            <template #default="{ row }">
              <span v-if="row.intentPrice !== undefined" class="cell-price">
                {{ row.intentPrice }}<span v-if="row.leadType !== 'BID'" class="cell-unit"> 万</span>
              </span>
              <span v-else class="cell-sub">未填写</span>
            </template>
          </el-table-column>

          <el-table-column label="提交时间" width="140">
            <template #default="{ row }"><span class="ld-time">{{ row.createdAt.slice(5, 16) }}</span></template>
          </el-table-column>

          <el-table-column label="跟进人" width="100">
            <template #default="{ row }">
              <span :class="{ 'cell-sub': !row.handlerName }">{{ row.handlerName || '待分配' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="96" align="center">
            <template #default="{ row }">
              <el-tag :type="LEAD_STATUS_TAG[row.status as keyof typeof LEAD_STATUS_TAG] as never" size="small" effect="plain">
                {{ LEAD_STATUS_LABELS[row.status as keyof typeof LEAD_STATUS_LABELS] }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="212" fixed="right">
            <template #default="{ row }">
              <el-button text type="primary" size="small" :disabled="ro.disabled" :title="ro.tip" @click="openFollow(asLead(row))">跟进</el-button>
              <el-button
                v-if="!isDealt && ['NEW', 'FOLLOWING', 'VALID'].includes(row.status)"
                text
                type="success"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="onDealByLead(asLead(row))"
              >成交</el-button>
              <el-button
                v-if="!['INVALID', 'DEAL', 'CLOSED', 'CANCELLED'].includes(row.status)"
                text
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="markInvalid(asLead(row))"
              >无效</el-button>
              <el-button
                v-if="row.status !== 'DEAL'"
                text
                type="danger"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="onDeleteLead(asLead(row))"
              >删除</el-button>
              <span v-else class="ld-locktip" title="成交记录是成交凭证，需保留可追溯">成交凭证</span>
            </template>
          </el-table-column>

          <template #empty>
            <el-empty description="该标的还没有意向人" :image-size="80" />
          </template>
        </el-table>
      </div>

      <!-- 跟进弹窗：一个客户一屏，关掉就回到等高、可对比的列表 -->
      <el-dialog
        v-model="followVisible"
        :title="activeLead ? `跟进 · ${activeLead.contactName}` : '跟进'"
        width="720px"
        align-center
        class="ap-modal ld-follow-dialog"
      >
        <template v-if="activeLead">
          <div class="ld-follow-head">
            <el-tag
              :type="LEAD_STATUS_TAG[activeLead.status as keyof typeof LEAD_STATUS_TAG] as never"
              size="small"
              effect="plain"
            >{{ LEAD_STATUS_LABELS[activeLead.status as keyof typeof LEAD_STATUS_LABELS] }}</el-tag>
            <span class="ld-follow-meta">
              跟进人：{{ activeLead.handlerName || '待分配' }} · 提交于 {{ activeLead.createdAt }}
            </span>
            <span class="ld-follow-meta">#{{ activeLead.leadNo }}</span>
          </div>
          <LeadFollowPanel :lead="activeLead" @updated="load" />
        </template>
        <template #footer>
          <el-button @click="followVisible = false">关闭</el-button>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.lead-detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.head .ap-page-title {
  margin: 0;
}

.back {
  padding-left: 0;
}

/* 标的概况 */
.asset-head {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ah-top {
  display: flex;
  gap: 14px;
  align-items: flex-start;
}

.ah-cover {
  flex: 0 0 120px;
  width: 120px;
  height: 88px;
  border-radius: 6px;
  overflow: hidden;
  background: #eef2f7;
}

.ah-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.ah-cover-ph {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: #cbd5e1;
  font-size: 28px;
  font-weight: 700;
}

.ah-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.ah-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ah-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.ah-meta {
  font-size: 13px;
  color: var(--ap-text-secondary);
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.ah-addr {
  font-size: 12px;
  color: #9ca3af;
}

.ah-owner {
  font-size: 12px;
  color: var(--ap-text-secondary);
  display: flex;
  align-items: center;
  gap: 10px;
}

.ah-link {
  color: var(--ap-primary);
}

.ah-offline {
  color: #b45309;
}

.ah-actions {
  flex: 0 0 auto;
}

.ah-stats {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 8px;
  padding-top: 12px;
  border-top: 1px dashed var(--ap-border);
}

.as-item {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.as-item b {
  font-size: 20px;
  line-height: 1.2;
}

.as-item span {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.as-item.warn b {
  color: #b45309;
}

.as-item.ok b {
  color: #047857;
}

/* 成交结论条 */
.deal-banner {
  margin-top: 2px;
  padding: 10px 14px;
  background: #ecfdf5;
  border: 1px solid #a7f3d0;
  border-radius: 6px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.db-main {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 13px;
  color: #065f46;
}

.db-badge {
  background: #047857;
  color: #fff;
  border-radius: 10px;
  padding: 1px 9px;
  font-size: 12px;
  font-weight: 600;
}

.db-phone {
  font-family: Consolas, Monaco, monospace;
}

.db-sub {
  font-size: 12px;
  color: #047857;
  line-height: 1.6;
}

/* 意向人汇总表 */
.leads-wrap {
  padding-top: 16px;
}

.lw-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 14px;
  border-bottom: 1px dashed var(--ap-border);
  margin-bottom: 14px;
}

.lw-title {
  font-size: 14px;
  font-weight: 600;
}

.lw-sub {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: #9ca3af;
}

.cell-title {
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 6px;
}

.cell-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
  white-space: normal;
}

.cell-code {
  font-family: Consolas, Monaco, monospace;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.cell-new {
  margin-left: 4px;
  font-size: 11px;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 3px;
  padding: 0 4px;
}

.cell-phone {
  display: flex;
  align-items: center;
  gap: 2px;
}

.ld-phone {
  font-family: Consolas, Monaco, monospace;
}

.ld-reveal {
  height: auto;
  padding: 0 2px;
}

.cell-price {
  font-size: 14px;
  font-weight: 600;
  color: #c2410c;
}

.cell-unit {
  font-size: 11px;
  font-weight: 400;
}

.ld-winner {
  background: #047857;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  padding: 1px 8px;
  border-radius: 9px;
}

.ld-locktip {
  font-size: 12px;
  color: #9ca3af;
  padding: 0 4px;
  white-space: nowrap;
}

/* 成交人行淡绿、已关闭行淡灰，扫表时不会把两者混为「跟进中」 */
:deep(.lead-table .row-winner td) {
  background: #f0fdf6 !important;
}

:deep(.lead-table .row-muted td) {
  background: #fafafa !important;
  color: #9ca3af;
}

/* 跟进弹窗顶部：状态 + 跟进人 + 编号，一眼确认在对谁说话 */
.ld-follow-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding-bottom: 10px;
  margin-bottom: 12px;
  border-bottom: 1px solid var(--ap-border);
}

.ld-follow-meta {
  font-size: 12px;
  color: var(--ap-text-secondary);
}
</style>

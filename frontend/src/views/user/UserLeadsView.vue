<script setup lang="ts">
/**
 * 意向资产（用户端）
 *
 * 重构要点（与后台「按标的聚合」同源，但目标不同）：
 *  - 后台追求"不漏线索、能横向比较"，用户端追求"我这套房到哪一步了、下一步做什么"；
 *  - 同一资产允许再次提交、锁定也会生成线索，所以「我」在同一资产上可能有多条记录。
 *    页面本身叫「意向资产」，因此按资产聚合成一张卡，历史提交折叠在卡内；
 *  - 进行中才画进度条；已成交 / 已售出 / 已取消 / 未达成用明确的结论，不再把结束态画成"跟进中"；
 *  - 状态文案从运营口径转成用户口径（"无效"→"未达成"、"资产已成交"→"该资产已售出"）。
 */
import { ref, computed, inject, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import {
  fetchMyLeadGroups, cancelMyLead, deleteMyLead, LEAD_TYPE_LABELS, onMockDataChange,
  type LeadVO, type LeadStatus, type MyLeadGroupVO, type MyLeadGroupState
} from '@/api'
import { useUserStore } from '@/stores/user'
import TypeTag from '@/components/TypeTag.vue'
import EmptyState from '@/components/EmptyState.vue'
import { thumbOf } from '@/utils/media'

const router = useRouter()
const userStore = useUserStore()
const refresh = inject<() => void>('ucRefresh')

const loading = ref(true)
const groups = ref<MyLeadGroupVO[]>([])
const tab = ref<'active' | 'done' | 'all'>('active')
const expanded = ref<Record<number, boolean>>({})
const followOpen = ref<Record<number, boolean>>({})

const activeGroups = computed(() => groups.value.filter((g) => g.state === 'ACTIVE'))
const doneGroups = computed(() => groups.value.filter((g) => g.state !== 'ACTIVE'))
const visible = computed(() => {
  if (tab.value === 'active') return activeGroups.value
  if (tab.value === 'done') return doneGroups.value
  return groups.value
})
const recordCount = computed(() => groups.value.reduce((s, g) => s + g.totalRecords, 0))
const emptyText = computed(() => (tab.value === 'done' ? '还没有已结束的意向' : '还没有提交过意向'))

/** 用户视角的状态文案（与运营后台不同：不出现"线索/无效"这类内部词） */
const USER_LEAD_LABEL: Record<LeadStatus, string> = {
  NEW: '已提交',
  FOLLOWING: '运营跟进中',
  VALID: '已确认有效',
  INVALID: '未达成',
  DEAL: '已成交',
  CANCELLED: '已取消',
  CLOSED: '未成交'
}

const USER_LEAD_TAG: Record<LeadStatus, string> = {
  NEW: 'warning',
  FOLLOWING: 'warning',
  VALID: 'success',
  INVALID: 'info',
  DEAL: 'success',
  CANCELLED: 'info',
  CLOSED: 'info'
}

const STATE_META: Record<MyLeadGroupState, { label: string; tag: string; title: string }> = {
  ACTIVE: { label: '进行中', tag: 'primary', title: '意向处理中' },
  DEAL: { label: '已成交', tag: 'success', title: '该资产已成交（成交人是你）' },
  SOLD: { label: '未成交', tag: 'info', title: '该资产已售出' },
  CANCELLED: { label: '已取消', tag: 'info', title: '你已取消该意向' },
  INVALID: { label: '未达成', tag: 'info', title: '本次意向未达成' }
}

const STATUS_FLOW = ['NEW', 'FOLLOWING', 'VALID', 'DEAL']
function stepIndex(status: string) {
  const i = STATUS_FLOW.indexOf(status)
  return i < 0 ? 0 : i
}

/** 进行中时告诉用户"下一步会发生什么"，避免只看到一个进度条 */
function nextStepText(g: MyLeadGroupVO) {
  const s = g.activeLead?.status
  if (s === 'NEW') return '意向已提交，运营会在 24 小时内与你联系，请保持电话畅通'
  if (s === 'FOLLOWING') return '运营正在与你就价格/条件沟通中，有新进展会通过站内消息通知你'
  if (s === 'VALID') return '你的意向已确认有效，请准备签约所需材料，等待运营安排下一步'
  return '运营正在处理你的意向'
}

function stateDesc(g: MyLeadGroupVO) {
  if (g.state === 'DEAL') {
    if (g.totalRecords > 1 && g.closedCount > 0) {
      return `本次已成交；另有 ${g.closedCount} 次早前提交未成交，仅作历史保留。成交记录不可删除。`
    }
    return '成交记录会作为凭证保留、不可删除；如需补充材料请联系运营。'
  }
  if (g.state === 'SOLD') return '在你提交意向之后，这套资产已由其他买家成交。你可以继续看看同类资产。'
  if (g.state === 'CANCELLED') return '这次意向已关闭，不再计入该资产的意向人数。如仍有意向，可以重新提交。'
  if (g.state === 'INVALID') return '可能是条件不匹配或重复提交，该次意向已结束。如仍有意向，可以重新提交。'
  return ''
}

/** 是否可以再次提交（资产仍在售、且当前没有进行中的意向） */
function canResubmit(g: MyLeadGroupVO) {
  return !g.activeLead && !g.listingDeleted && g.listingStatus === 'PUBLISHED'
}

async function reloadLeads() {
  groups.value = await fetchMyLeadGroups(userStore.user?.id)
  loading.value = false
  refresh?.()
}

async function onDeleteLead(lead: LeadVO) {
  try {
    await ElMessageBox.confirm(
      '删除后这条提交记录将从「意向资产」中移除，不影响资产本身。确认删除？',
      '删除提交记录',
      { type: 'warning', confirmButtonText: '确认删除' }
    )
    await deleteMyLead(lead.id, userStore.user?.id)
    ElMessage.success('已删除')
    await reloadLeads()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

async function onCancelLead(lead: LeadVO) {
  try {
    await ElMessageBox.confirm(
      '取消后这次意向将关闭，不再计入该资产的意向人数。确认取消？',
      '取消意向',
      { type: 'warning', confirmButtonText: '确认取消' }
    )
    await cancelMyLead(lead.id, userStore.user?.id)
    ElMessage.success('已取消该意向')
    await reloadLeads()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '取消失败')
  }
}

function toggleHistory(listingId: number) {
  expanded.value[listingId] = !expanded.value[listingId]
}

function toggleFollow(leadId: number) {
  followOpen.value[leadId] = !followOpen.value[leadId]
}

function goDetail(g: MyLeadGroupVO) {
  router.push(`/listings/${g.listingId}`)
}

// 跨标签页同步：别的标签页成交/发消息后，本页自动刷新
let stopMock: (() => void) | null = null
onMounted(() => {
  void reloadLeads()
  stopMock = onMockDataChange(() => { void reloadLeads() })
})
onUnmounted(() => { stopMock?.() })
</script>

<template>
  <div class="leads">
    <div class="ap-card head">
      <div>
        <h2>意向资产</h2>
        <p>按资产汇总你提交过的意向；展开可查看每一次提交与运营的跟进记录</p>
      </div>
      <div class="summary">
        <span>进行中 <b>{{ activeGroups.length }}</b></span>
        <span class="sep">·</span>
        <span>已完成 <b>{{ doneGroups.length }}</b></span>
        <span class="sep">·</span>
        <span class="muted">共 {{ groups.length }} 个资产 / {{ recordCount }} 次提交</span>
      </div>
    </div>

    <el-radio-group v-model="tab" class="tabs">
      <el-radio-button value="active">进行中（{{ activeGroups.length }}）</el-radio-button>
      <el-radio-button value="done">已完成（{{ doneGroups.length }}）</el-radio-button>
      <el-radio-button value="all">全部（{{ groups.length }}）</el-radio-button>
    </el-radio-group>

    <div v-loading="loading" class="list">
      <div
        v-for="g in visible"
        :key="g.listingId"
        class="ap-card lead"
        :class="{ 'is-ended': g.state !== 'ACTIVE' }"
      >
        <!-- 头部：资产信息 + 我的状态 -->
        <div class="lead-head">
          <div class="head-left">
            <div class="thumb">
              <img v-if="g.coverUrl" :src="thumbOf(g.coverUrl)" :alt="g.listingTitle" loading="lazy" />
              <span v-else>资</span>
            </div>
            <div class="head-main">
              <div class="lead-tags">
                <TypeTag :type="g.publishType" size="small" />
                <span v-if="g.regionText" class="region">{{ g.regionText }}</span>
                <span v-if="g.totalRecords > 1" class="record-badge">共 {{ g.totalRecords }} 次提交</span>
                <el-tag v-if="g.listingDeleted" type="danger" size="small" effect="plain">资产已删除</el-tag>
              </div>
              <h3 class="lead-title" @click="goDetail(g)">{{ g.listingTitle }}</h3>
              <div class="lead-meta">
                <span class="asset-price">{{ g.priceText || '价格面议' }}</span>
                <template v-if="g.leads[0]">
                  <el-divider direction="vertical" />
                  <span>
                    我的意向价：
                    <b v-if="g.leads[0].intentPrice !== undefined">{{ g.leads[0].intentPrice }} 万元</b>
                    <span v-else>未填写</span>
                  </span>
                  <el-divider direction="vertical" />
                  <span>最近提交：{{ g.latestAt }}</span>
                </template>
              </div>
            </div>
          </div>
          <div class="head-right">
            <el-tag :type="STATE_META[g.state].tag as never" effect="dark" size="small">
              {{ STATE_META[g.state].label }}
            </el-tag>
          </div>
        </div>

        <!-- 进行中：进度 + 下一步 -->
        <template v-if="g.state === 'ACTIVE'">
          <el-steps :active="stepIndex(g.activeLead?.status || 'NEW')" align-center class="steps">
            <el-step title="已提交" />
            <el-step title="跟进中" />
            <el-step title="已确认有效" />
            <el-step title="成交" />
          </el-steps>
          <div class="next-step">
            <span class="next-label">下一步</span>
            <span>{{ nextStepText(g) }}</span>
          </div>
        </template>

        <!-- 结束态：明确结论，不再画进度条 -->
        <div v-else class="conclusion" :class="g.state.toLowerCase()">
          <b>{{ STATE_META[g.state].title }}</b>
          <span>{{ stateDesc(g) }}</span>
        </div>

        <!-- 操作 -->
        <div class="lead-actions">
          <el-button v-if="!g.listingDeleted" text type="primary" @click="goDetail(g)">查看资产详情</el-button>
          <el-button
            v-if="g.activeLead"
            size="small"
            plain
            type="danger"
            @click="onCancelLead(g.activeLead)"
          >取消意向</el-button>
          <el-button v-if="canResubmit(g)" size="small" type="primary" plain @click="goDetail(g)">
            再次提交意向
          </el-button>
          <!-- 只有「进行中 + 单条记录」提供直接删除；结束态与多条记录请在下方历史里按条操作，
               避免在结论区误删、也避免一键删掉整组历史 -->
          <el-button
            v-if="g.state === 'ACTIVE' && g.totalRecords === 1"
            size="small"
            text
            type="danger"
            @click="onDeleteLead(g.leads[0])"
          >删除</el-button>
          <el-button v-if="g.totalRecords >= 1" text class="history-toggle" @click="toggleHistory(g.listingId)">
            {{ expanded[g.listingId] ? '收起提交记录' : `我的提交记录（${g.totalRecords}）` }}
          </el-button>
        </div>

        <!-- 历史提交：每次的状态、时间、意向价与可做的操作 -->
        <div v-if="expanded[g.listingId]" class="history">
          <div
            v-for="(lead, idx) in g.leads"
            :key="lead.id"
            class="history-item"
            :class="{ winner: lead.status === 'DEAL' }"
          >
            <div class="hi-head">
              <span class="hi-index">第 {{ g.leads.length - idx }} 次</span>
              <span class="hi-no">{{ lead.leadNo }}</span>
              <el-tag :type="USER_LEAD_TAG[lead.status] as never" size="small" effect="plain">
                {{ USER_LEAD_LABEL[lead.status] }}
              </el-tag>
              <span class="hi-type">{{ LEAD_TYPE_LABELS[lead.leadType] }}</span>
              <span class="hi-time">{{ lead.createdAt }}</span>
              <span class="hi-price">
                {{ lead.intentPrice !== undefined ? `意向价 ${lead.intentPrice} 万元` : '未填写意向价' }}
              </span>
              <span class="hi-handler">跟进人：{{ lead.handlerName || '待分配' }}</span>
            </div>
            <div class="hi-ops">
              <el-button
                v-if="['NEW', 'FOLLOWING', 'VALID'].includes(lead.status)"
                text
                type="danger"
                size="small"
                @click="onCancelLead(lead)"
              >取消这次意向</el-button>
              <el-button
                v-if="lead.status !== 'DEAL'"
                text
                type="danger"
                size="small"
                @click="onDeleteLead(lead)"
              >删除这条记录</el-button>
              <span v-else class="hi-lock">成交凭证，不可删除</span>
              <el-button
                v-if="lead.follows?.length"
                text
                type="primary"
                size="small"
                @click="toggleFollow(lead.id)"
              >跟进记录（{{ lead.follows.length }}）{{ followOpen[lead.id] ? '收起' : '展开' }}</el-button>
              <span v-else class="hi-empty">运营尚未记录跟进</span>
            </div>

            <div v-if="followOpen[lead.id] && lead.follows?.length" class="follows">
              <el-timeline>
                <el-timeline-item
                  v-for="(f, i) in lead.follows"
                  :key="i"
                  :timestamp="f.createdAt"
                  placement="top"
                >
                  <div class="follow-item">
                    <el-tag size="small" effect="plain">{{ f.followType }}</el-tag>
                    <span class="follow-content">{{ f.content }}</span>
                  </div>
                  <div class="follow-op">操作人：{{ f.operatorName }}</div>
                </el-timeline-item>
              </el-timeline>
            </div>
          </div>
        </div>
      </div>
    </div>

    <div v-if="!loading && visible.length === 0" class="ap-card empty-card">
      <EmptyState :title="emptyText" hint="在资产大厅找到感兴趣的标的，提交意向后即可在这里跟进">
        <el-button type="primary" @click="router.push('/listings')">去资产大厅看看</el-button>
      </EmptyState>
    </div>
  </div>
</template>

<style scoped>
.leads {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.head h2 {
  margin: 0;
  font-size: 17px;
}

.head p {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.summary {
  font-size: 13px;
  color: var(--ap-text-secondary);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.summary b {
  color: var(--ap-text);
}

.summary .muted {
  color: #9ca3af;
}

.tabs {
  align-self: flex-start;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 120px;
}

.lead {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.lead.is-ended {
  background: #fbfcfd;
}

.lead-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
}

.head-left {
  display: flex;
  gap: 12px;
  min-width: 0;
}

.thumb {
  flex: 0 0 96px;
  width: 96px;
  height: 72px;
  border-radius: 6px;
  overflow: hidden;
  background: #eef2f7;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #cbd5e1;
  font-size: 22px;
  font-weight: 700;
}

.thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.head-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.lead-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.region {
  font-size: 12px;
  color: #9ca3af;
}

.record-badge {
  font-size: 11px;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 9px;
  padding: 0 7px;
  line-height: 17px;
}

.lead-title {
  margin: 0;
  font-size: 16px;
  cursor: pointer;
  line-height: 1.45;
}

.lead-title:hover {
  color: var(--ap-primary);
}

.lead-meta {
  font-size: 13px;
  color: var(--ap-text-secondary);
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}

.asset-price {
  color: #c2410c;
  font-weight: 600;
}

.head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
}

.steps {
  margin: 4px 0 0;
}

.next-step {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: #1e40af;
  background: #eff6ff;
  border: 1px solid #dbeafe;
  border-radius: 6px;
  padding: 8px 12px;
  line-height: 1.6;
}

.next-label {
  flex: 0 0 auto;
  font-weight: 600;
}

.conclusion {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 12px;
  border-radius: 6px;
  font-size: 13px;
  line-height: 1.65;
  background: var(--ap-bg);
  border: 1px solid var(--ap-border);
}

.conclusion b {
  font-size: 14px;
}

.conclusion.deal {
  background: #ecfdf5;
  border-color: #a7f3d0;
  color: #065f46;
}

.conclusion.sold,
.conclusion.cancelled,
.conclusion.invalid {
  background: #f8fafc;
  border-color: #e2e8f0;
  color: #475569;
}

.lead-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.history-toggle {
  margin-left: auto;
}

.history {
  border-top: 1px dashed var(--ap-border);
  padding-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.history-item {
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  padding: 10px 12px;
  background: #fff;
}

.history-item.winner {
  border-color: #a7f3d0;
  background: #f6fefb;
}

.hi-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.hi-index {
  font-weight: 600;
  color: var(--ap-text);
}

.hi-no {
  font-family: Consolas, Monaco, monospace;
  color: #9ca3af;
}

.hi-price {
  color: #c2410c;
}

.hi-handler {
  color: #9ca3af;
}

.hi-ops {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 6px;
}

.hi-lock,
.hi-empty {
  font-size: 12px;
  color: #9ca3af;
}

.follows {
  margin-top: 8px;
  padding: 10px 12px 0;
  background: var(--ap-bg);
  border-radius: var(--ap-radius);
}

.follow-item {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}

.follow-content {
  line-height: 1.7;
  font-size: 13px;
}

.follow-op {
  font-size: 12px;
  color: #9ca3af;
  margin-top: 4px;
}

@media (max-width: 900px) {
  .thumb {
    display: none;
  }

  .history-toggle {
    margin-left: 0;
  }
}
</style>

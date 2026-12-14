<script setup lang="ts">
/**
 * 后台：线索管理
 *
 * 改造要点（v4.0）：
 * 1. 以「标的（资产）+ 发布」为聚合单位，一个标的 = 一行汇总记录；
 * 2. 点标的进入标的线索详情页，该标的的全部意向人按时间排列，在详情页内直接跟进/成交；
 * 3. 列表视图保留（跨标的排查、批量分配、批量删除、导出仍用它），两种视图切换；
 * 4. 顶部统计条 + "只看待跟进"开关，服务于运营每天真正的动作：谁还没联系。
 */
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchLeadGroups, fetchLeadStats, fetchLeads, updateLeadStatus, dealByLead,
  deleteLead, batchDeleteLeads, batchAssignLeads, maskPhone, onMockDataChange,
  fetchAdminContacts,
  LEAD_STATUS_LABELS, LEAD_STATUS_TAG, LEAD_TYPE_LABELS,
  type LeadVO, type LeadGroupVO, type LeadStatus, type LeadType, type PublishType,
  type ListingStatus
} from '@/api'
import TypeTag from '@/components/TypeTag.vue'
import PageHeader from '@/components/PageHeader.vue'
import { exportToCsv, stampedName } from '@/utils/export'
import { useUserStore } from '@/stores/user'
import { thumbOf } from '@/utils/media'
import { useReadOnly } from '@/utils/readonly'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
/** 账号级只读：删除 / 分配 / 成交 / 标记无效一律置灰（服务端也会 403） */
const ro = useReadOnly()

const loading = ref(false)
const groups = ref<LeadGroupVO[]>([])
const rows = ref<LeadVO[]>([])
const total = ref(0)
const selected = ref<LeadVO[]>([])

const PAGE_SIZE_CARD = 9
const PAGE_SIZE_LIST = 10

/** 视图：卡片（默认，按标的聚合）/ 列表（按线索明细） */
const view = ref<'card' | 'list'>(route.query.view === 'list' ? 'list' : 'card')

/** 顶部统计（全局口径，不受筛选影响） */
const stats = ref({
  total: 0, pending: 0, following: 0, valid: 0, deal: 0, todayNew: 0, groups: 0
})

const query = reactive({
  keyword: '',
  status: '' as LeadStatus | '',
  leadType: '' as LeadType | '',
  publishType: '' as PublishType | '',
  onlyPending: false,
  sort: 'pending' as 'pending' | 'latest' | 'leads',
  page: 1
})

const STATUS_OPTIONS: LeadStatus[] = ['NEW', 'FOLLOWING', 'VALID', 'INVALID', 'DEAL']

/** 标的（发布）状态文案 */
const LISTING_STATUS_LABELS: Record<string, string> = {
  DRAFT: '草稿', PENDING_REVIEW: '待审核', PUBLISHED: '在售', REJECTED: '已驳回',
  OFFLINE: '已下架', CLOSED: '已关闭', DEALT: '已成交', LOCKED: '已锁定'
}

function listingStatusLabel(s?: ListingStatus) {
  return s ? LISTING_STATUS_LABELS[s] || s : '—'
}

function listingStatusTag(s?: ListingStatus): 'success' | 'warning' | 'info' | 'danger' {
  if (s === 'PUBLISHED') return 'success'
  if (s === 'LOCKED' || s === 'PENDING_REVIEW') return 'warning'
  if (s === 'DEALT') return 'info'
  return 'info'
}

const pageSize = computed(() => (view.value === 'card' ? PAGE_SIZE_CARD : PAGE_SIZE_LIST))

const listSummary = computed(() => {
  if (view.value === 'card') {
    const pending = groups.value.reduce((s, g) => s + g.pending, 0)
    return `共 ${total.value} 个标的，本页 ${pending} 条待跟进`
  }
  return `共 ${total.value} 条线索`
})

function onSelectionChange(val: LeadVO[]) {
  selected.value = val
}

// ---------------- 数据加载 ----------------
async function load() {
  loading.value = true
  try {
    if (view.value === 'card') {
      const res = await fetchLeadGroups({
        keyword: query.keyword || undefined,
        status: query.status || undefined,
        leadType: query.leadType || undefined,
        publishType: query.publishType || undefined,
        onlyPending: query.onlyPending,
        sort: query.sort,
        page: query.page,
        size: PAGE_SIZE_CARD
      })
      groups.value = res.list
      total.value = res.total
    } else {
      const res = await fetchLeads({
        keyword: query.keyword || undefined,
        status: query.status || undefined,
        leadType: query.leadType || undefined,
        publishType: query.publishType || undefined,
        page: query.page,
        size: PAGE_SIZE_LIST
      })
      rows.value = res.list
      total.value = res.total
    }
  } finally {
    loading.value = false
  }
}

async function loadStats() {
  stats.value = await fetchLeadStats()
}

function onSearch() {
  query.page = 1
  load()
}

function onReset() {
  query.keyword = ''
  query.status = ''
  query.leadType = ''
  query.publishType = ''
  query.onlyPending = false
  query.sort = 'pending'
  query.page = 1
  load()
}

/** 切换视图：写入 URL，刷新后保持 */
function onViewChange(v: string | number | boolean | undefined) {
  view.value = v === 'list' ? 'list' : 'card'
  query.page = 1
  selected.value = []
  router.replace({ query: { ...route.query, view: view.value } })
  load()
}

function goDetail(listingId: number) {
  router.push({ name: 'AdminLeadDetail', params: { listingId: String(listingId) } })
}

// ---------------- 批量分配（列表视图） ----------------
const assignVisible = ref(false)
/**
 * 跟进人候选来自真实管理员账号（启用中）。
 *
 * 之前是写死的「王顾问 / 李顾问 / 赵顾问」——库里根本没有这些人，
 * 分配后线索的 handler_id 指向不存在的账号，列表只能显示一个名字、点不进详情。
 */
const handlers = ref<{ id: number; name: string }[]>([])
const assignTo = ref<number | ''>('')
const assigning = ref(false)

async function loadHandlers() {
  if (handlers.value.length) return
  try {
    handlers.value = (await fetchAdminContacts()).map((c) => ({ id: c.id, name: c.displayName }))
  } catch {
    handlers.value = []
  }
}

function openAssign() {
  if (!selected.value.length) {
    ElMessage.warning('请先勾选线索')
    return
  }
  assignTo.value = ''
  void loadHandlers()
  assignVisible.value = true
}

async function confirmAssign() {
  if (!assignTo.value) {
    ElMessage.warning('请选择跟进人')
    return
  }
  assigning.value = true
  try {
    const handlerId = Number(assignTo.value)
    const handlerName = handlers.value.find((h) => h.id === handlerId)?.name || ''
    const ok = await batchAssignLeads(selected.value.map((r) => r.id), handlerId, handlerName)
    ElMessage.success(`已分配 ${ok} 条线索给 ${handlerName || '所选跟进人'}`)
    assignVisible.value = false
    selected.value = []
    await Promise.all([load(), loadStats()])
  } catch (e) {
    ElMessage.error((e as Error).message || '分配失败')
  } finally {
    assigning.value = false
  }
}

// ---------------- 导出 ----------------
async function onExport() {
  const res = await fetchLeads({
    keyword: query.keyword || undefined,
    status: query.status || undefined,
    leadType: query.leadType || undefined,
    publishType: query.publishType || undefined,
    page: 1,
    size: 9999
  })
  if (!res.list.length) {
    ElMessage.warning('没有可导出的线索')
    return
  }
  exportToCsv(
    stampedName('意向线索'),
    [
      { label: '线索编号', value: (r) => r.leadNo },
      { label: '资产名称', value: (r) => r.listingTitle },
      { label: '发布形式', value: (r) => r.publishType },
      { label: '意向类型', value: (r) => LEAD_TYPE_LABELS[r.leadType] || r.leadType },
      { label: '联系人', value: (r) => r.contactName },
      // 导出同样脱敏，避免 Excel 外泄完整手机号
      { label: '联系电话', value: (r) => maskPhone(r.contactPhone) },
      { label: '单位', value: (r) => r.company || '' },
      { label: '意向价格', value: (r) => (r.intentPrice === undefined ? '' : r.intentPrice) },
      { label: '状态', value: (r) => LEAD_STATUS_LABELS[r.status] || r.status },
      { label: '跟进人', value: (r) => r.handlerName || '' },
      { label: '提交时间', value: (r) => r.createdAt },
      { label: '备注', value: (r) => r.remark || '' }
    ],
    res.list
  )
  ElMessage.success(`已导出 ${res.list.length} 条线索，可用 Excel 打开`)
}

// ---------------- 列表视图快捷操作 ----------------
async function quickChange(row: LeadVO, status: LeadStatus) {
  await updateLeadStatus(row.id, status)
  ElMessage.success(`已更新为「${LEAD_STATUS_LABELS[status]}」`)
  await Promise.all([load(), loadStats()])
}

async function markInvalid(row: LeadVO) {
  await ElMessageBox.confirm('确定将该线索标记为无效吗？', '操作确认', { type: 'warning' })
  await quickChange(row, 'INVALID')
}

/**
 * 线索成交：直接锁定资产为已成交
 * 不需要再跑去「资产管理」确认，避免两步操作不一致。
 */
async function onDealByLead(row: LeadVO) {
  const tip =
    '确认成交后：该资产将锁定为「已成交」、自动下架，同一资产的其他意向将自动关闭并通知对方。'
  try {
    let remark = ''
    if (userStore.isSuperAdmin) {
      await ElMessageBox.confirm(tip + '确认继续？', '线索成交', {
        type: 'warning',
        confirmButtonText: '确认成交'
      })
    } else {
      const res = await ElMessageBox.prompt(tip + '请填写成交备注（成交价、付款方式等）：', '线索成交', {
        type: 'warning',
        confirmButtonText: '确认成交',
        inputPlaceholder: '例如：成交价 2680 万，全款，已签合同',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写成交备注')
      })
      remark = res.value.trim()
    }
    await dealByLead(row.id, remark || undefined)
    ElMessage.success('已成交，资产已锁定')
    await Promise.all([load(), loadStats()])
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

/** 删除单条线索 */
async function onDeleteLead(lead: LeadVO) {
  try {
    await ElMessageBox.confirm(
      '删除后该线索不再出现在列表与统计中（数据保留备查）。确认删除？',
      '删除线索',
      { type: 'warning', confirmButtonText: '确认删除' }
    )
    await deleteLead(lead.id)
    ElMessage.success('已删除线索')
    await Promise.all([load(), loadStats()])
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

/** 批量删除线索 */
async function onBatchDelete() {
  if (!selected.value.length) {
    ElMessage.warning('请先勾选线索')
    return
  }
  try {
    await ElMessageBox.confirm(
      '将删除选中的 ' + selected.value.length + ' 条线索，不再出现在列表与统计中。确认继续？',
      '批量删除线索',
      { type: 'warning', confirmButtonText: '确认删除' }
    )
    const res = await batchDeleteLeads(selected.value.map((l) => l.id))
    ElMessage.success('已删除 ' + res.count + ' 条线索')
    await Promise.all([load(), loadStats()])
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

/** 表格插槽行类型为 Element Plus 的 DefaultRow，统一在此断言为业务类型 */
function asLead(row: unknown): LeadVO {
  return row as LeadVO
}

onMounted(() => {
  load()
  loadStats()
})

// 数据变更通知：本页写操作后自动刷新列表/角标
onUnmounted(onMockDataChange(() => {
  load()
  loadStats()
}))
</script>

<template>
  <div class="admin-leads">
    <PageHeader
      title="线索管理"
      desc="一个标的一张卡：点开可看到该标的的全部意向人并按时间排列，直接在详情内跟进、成交。"
    />

    <!-- 顶部统计 -->
    <div class="stats ap-stat-row">
      <button class="stat" :class="{ active: query.onlyPending }" @click="query.onlyPending = !query.onlyPending; onSearch()">
        <span class="num warn">{{ stats.pending }}</span>
        <span class="label">待跟进线索</span>
        <span class="hint">点此只看有待跟进的标的</span>
      </button>
      <div class="stat ap-stat-card">
        <span class="num">{{ stats.todayNew }}</span>
        <span class="label">今日新增</span>
        <span class="hint">24 小时内首次联系效果最好</span>
      </div>
      <div class="stat">
        <span class="num">{{ stats.following }}</span>
        <span class="label">跟进中</span>
        <span class="hint">已联系、待推进</span>
      </div>
      <div class="stat">
        <span class="num ok">{{ stats.deal }}</span>
        <span class="label">已成交</span>
        <span class="hint">成交即锁定资产</span>
      </div>
      <div class="stat">
        <span class="num">{{ stats.groups }}</span>
        <span class="label">有线索的标的</span>
        <span class="hint">线索总数 {{ stats.total }} 条</span>
      </div>
    </div>

    <!-- 筛选 -->
    <FilterBar @search="onSearch" @reset="onReset">
      <template #extra>
        <el-button @click="onExport">导出 Excel</el-button>
      </template>
      <el-input
        v-model="query.keyword"
        placeholder="标的名称 / 联系人 / 手机号 / 线索号"
        clearable
        style="width: 250px"
        @keyup.enter="onSearch"
        @clear="onSearch"
      />
      <el-select v-model="query.status" placeholder="线索状态" clearable style="width: 132px" @change="onSearch">
        <el-option v-for="s in STATUS_OPTIONS" :key="s" :label="LEAD_STATUS_LABELS[s]" :value="s" />
      </el-select>
      <el-select v-model="query.leadType" placeholder="意向类型" clearable style="width: 132px" @change="onSearch">
        <el-option label="购买意向" value="PURCHASE" />
        <el-option label="承租意向" value="RENT" />
        <el-option label="参拍意向（历史数据）" value="BID" />
      </el-select>
      <el-select v-model="query.publishType" placeholder="发布形式" clearable style="width: 122px" @change="onSearch">
        <el-option label="出售" value="SALE" />
        <el-option label="招商" value="INVEST" />
        <el-option label="法拍" value="FORECLOSURE" />
      </el-select>
      <el-select v-if="view === 'card'" v-model="query.sort" style="width: 150px" @change="onSearch">
        <el-option label="待跟进优先" value="pending" />
        <el-option label="最近意向优先" value="latest" />
        <el-option label="意向数最多" value="leads" />
      </el-select>
      <el-checkbox v-model="query.onlyPending" @change="onSearch">只看待跟进</el-checkbox>
      <el-button @click="onExport">导出 Excel</el-button>
    </FilterBar>

    <div class="ap-card">
      <div class="toolbar">
        <span class="toolbar-info">{{ listSummary }}</span>
        <el-radio-group :model-value="view" size="small" @change="onViewChange">
          <el-radio-button value="card">标的卡片</el-radio-button>
          <el-radio-button value="list">线索明细</el-radio-button>
        </el-radio-group>
      </div>

      <!-- ============ 汇总视图：一个标的一张卡片 ============ -->
      <div v-if="view === 'card'" v-loading="loading" class="ap-grid">
        <article
          v-for="g in groups"
          :key="g.listingId"
          class="ap-tile"
          :class="{ 'is-muted': g.listingStatus === 'DEALT' }"
          @click="goDetail(g.listingId)"
        >
          <div class="ap-tile__cover">
            <img v-if="g.coverUrl" :src="thumbOf(g.coverUrl)" :alt="g.listingTitle" loading="lazy" />
            <span v-else class="ap-tile__cover-ph">资</span>
          </div>
          <div class="ap-tile__head">
            <div class="ap-tile__tags">
              <TypeTag :type="g.publishType" size="small" />
              <el-tag :type="listingStatusTag(g.listingStatus)" size="small" effect="plain">
                {{ listingStatusLabel(g.listingStatus) }}
              </el-tag>
              <el-tag v-if="g.listingDeleted" type="danger" size="small" effect="plain">标的已删除</el-tag>
            </div>
            <span v-if="g.pending" class="ap-tile__badge">{{ g.pending }} 待跟进</span>
          </div>
          <h3 class="ap-tile__title" :title="g.listingTitle">{{ g.listingTitle }}</h3>
          <div class="ap-tile__meta">
            <div>
              {{ g.categoryLabel }}<template v-if="g.area"> · {{ g.area }} ㎡</template><template v-if="g.regionText"> · {{ g.regionText }}</template>
            </div>
            <div>{{ g.priceText || '价格面议' }} · {{ g.ownerName }}</div>
          </div>
          <div class="ap-tile__stats">
            <div class="ap-tile__stat"><b>{{ g.total }}</b><span>条意向</span></div>
            <div class="ap-tile__stat is-warn"><b>{{ g.pending }}</b><span>待跟进</span></div>
            <div class="ap-tile__stat"><b>{{ g.following }}</b><span>跟进中</span></div>
            <div class="ap-tile__stat is-ok"><b>{{ g.deal }}</b><span>已成交</span></div>
          </div>
          <div v-if="g.latestLead" class="ap-tile__meta">
            最近：{{ g.latestLead.contactName }} · {{ maskPhone(g.latestLead.contactPhone) }} ·
            {{ LEAD_TYPE_LABELS[g.latestLead.leadType as LeadType] }} · {{ g.latestAt.slice(5, 16) }}
          </div>
          <div class="ap-tile__foot">
            <el-button text type="primary" size="small" @click.stop="goDetail(g.listingId)">
              查看 {{ g.totalAll }} 条意向
              <template v-if="g.totalAll !== g.total">（筛选 {{ g.total }}）</template> →
            </el-button>
          </div>
        </article>
        <EmptyState v-if="!groups.length && !loading" title="没有符合条件的标的线索" hint="试试调整筛选条件" icon="search" />
      </div>

      <!-- ============ 列表视图：线索明细（跨标的排查 / 批量） ============ -->
      <div v-else>
        <div class="batch-bar">
          <span class="batch-info">
            已选 <b>{{ selected.length }}</b> 条
            <template v-if="stats.pending">· 全站待跟进 <b>{{ stats.pending }}</b> 条，建议 24 小时内首次联系</template>
          </span>
          <el-button size="small" type="danger" plain :disabled="!selected.length || ro.disabled" :title="ro.tip" @click="onBatchDelete">
            批量删除{{ selected.length ? '（' + selected.length + '）' : '' }}
          </el-button>
          <el-button size="small" :disabled="!selected.length || ro.disabled" :title="ro.tip" @click="openAssign">
            批量分配跟进人
          </el-button>
        </div>

        <el-table
          v-loading="loading"
          :data="rows"
          stripe
          class="ap-table"
          style="width: 100%"
          row-key="id"
          @selection-change="onSelectionChange"
        >
          <el-table-column type="selection" width="46" />
          <el-table-column prop="leadNo" label="线索编号" width="160" />
          <el-table-column label="关联标的" min-width="200">
            <template #default="{ row }">
              <div class="cell-asset">
                <TypeTag :type="row.publishType" size="small" />
                <a class="cell-title cell-link" @click.stop="goDetail(row.listingId)">{{ row.listingTitle }}</a>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="意向类型" width="90">
            <template #default="{ row }">{{ LEAD_TYPE_LABELS[row.leadType as LeadType] }}</template>
          </el-table-column>
          <el-table-column label="联系人" width="150">
            <template #default="{ row }">
              <div class="cell-name cell-multiline">
                {{ row.contactName }}
                <span v-if="row.status === 'DEAL'" class="cell-winner">成交人</span>
              </div>
              <div class="cell-sub">{{ maskPhone(row.contactPhone) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="单位" width="150">
            <template #default="{ row }">
              <span class="cell-sub">{{ row.company || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="意向价" width="90" align="right">
            <template #default="{ row }">
              <span v-if="row.intentPrice" class="price">{{ row.intentPrice }}</span>
              <span v-else class="cell-sub">未填写</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100" align="center">
            <template #default="{ row }">
              <el-tag :type="LEAD_STATUS_TAG[row.status as LeadStatus] as never" size="small">
                {{ LEAD_STATUS_LABELS[row.status as LeadStatus] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="跟进人" width="110">
            <template #default="{ row }">{{ row.handlerName || '待分配' }}</template>
          </el-table-column>
          <el-table-column prop="createdAt" label="提交时间" width="160" />
          <el-table-column label="操作" width="230" fixed="right">
            <template #default="{ row }">
              <el-button text type="primary" size="small" @click="goDetail(row.listingId)">标的详情</el-button>
              <el-button
                v-if="['NEW', 'FOLLOWING', 'VALID'].includes(row.status)"
                text
                type="success"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="onDealByLead(asLead(row))"
              >成交</el-button>
              <el-button
                v-if="!['INVALID', 'DEAL'].includes(row.status)"
                text
                type="info"
                size="small"
                :disabled="ro.disabled"
                :title="ro.tip"
                @click="markInvalid(asLead(row))"
              >无效</el-button>
              <el-button text type="danger" size="small" :disabled="ro.disabled" :title="ro.tip" @click="onDeleteLead(asLead(row))">删除</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <EmptyState title="没有符合条件的线索" hint="试试调整筛选条件" icon="search" compact />
          </template>
        </el-table>
      </div>

      <div class="pager">
        <el-pagination
          background
          layout="prev, pager, next, total"
          :total="total"
          :page-size="pageSize"
          :current-page="query.page"
          @current-change="(p: number) => { query.page = p; load() }"
        />
      </div>
    </div>

    <!-- 批量分配跟进人 -->
    <el-dialog v-model="assignVisible" title="批量分配跟进人" width="460px" destroy-on-close>
      <el-alert type="info" :closable="false" show-icon class="assign-tip">
        <template #title>已选中 {{ selected.length }} 条线索</template>
        <template #default>分配后「新线索」会自动变为「跟进中」，并记录到操作日志。</template>
      </el-alert>
      <el-form label-width="88px">
        <el-form-item label="跟进人" required>
          <el-select v-model="assignTo" placeholder="请选择跟进人" style="width: 100%">
            <el-option v-for="h in handlers" :key="h.id" :label="h.name" :value="h.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="assigning" :disabled="ro.disabled" @click="confirmAssign">确认分配</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-leads {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.page-head .ap-page-title {
  margin: 0;
}

.page-sub {
  margin: 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

/* 顶部统计 */
.stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}

.stat {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 14px 16px;
  background: #fff;
  border: 1px solid var(--ap-border);
  border-radius: var(--ap-radius);
  text-align: left;
  font-family: inherit;
  cursor: default;
}

button.stat {
  cursor: pointer;
  transition: border-color 0.15s, box-shadow 0.15s;
}

button.stat:hover {
  border-color: var(--ap-primary-light);
}

button.stat.active {
  border-color: var(--ap-primary);
  box-shadow: 0 0 0 2px rgba(29, 78, 216, 0.12);
}

.stats .num {
  font-size: 24px;
  font-weight: 700;
  color: var(--ap-text);
  line-height: 1.2;
}

.stats .num.warn {
  color: #b45309;
}

.stats .num.ok {
  color: #047857;
}

.stats .label {
  font-size: 13px;
  color: var(--ap-text);
}

.stats .hint {
  font-size: 11px;
  color: #9ca3af;
}

/* 筛选与工具栏 */
.filter {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 14px;
  margin-bottom: 14px;
  border-bottom: 1px dashed var(--ap-border);
}

.toolbar-info {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

/* v5.11：标的汇总改为与后台一致的表格，卡片网格样式已移除 */

/* 列表视图 */
.batch-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 0 14px;
  border-bottom: 1px dashed var(--ap-border);
  margin-bottom: 14px;
}

.batch-info {
  font-size: 13px;
  color: var(--ap-text-secondary);
  margin-right: auto;
}

.batch-info b {
  color: var(--ap-primary);
}

.cell-asset {
  display: flex;
  align-items: center;
  gap: 8px;
}

.cell-title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 300px;
}

.cell-link {
  color: var(--ap-primary);
  cursor: pointer;
}

.cell-link:hover {
  text-decoration: underline;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.cell-name {
  font-weight: 500;
  display: flex;
  align-items: center;
  gap: 6px;
}

.cell-winner {
  background: #047857;
  color: #fff;
  font-size: 10px;
  font-weight: 600;
  padding: 0 6px;
  border-radius: 8px;
  line-height: 16px;
}

.price {
  color: #c2410c;
  font-weight: 600;
}

.pager {
  display: flex;
  justify-content: flex-end;
  padding-top: 16px;
}

.assign-tip {
  margin-bottom: 16px;
  align-items: flex-start;
}

@media (max-width: 1280px) {
  .stats {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>

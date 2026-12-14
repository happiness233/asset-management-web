<script setup lang="ts">
/**
 * 后台：功能开关（v5.87，v5.88 改版）
 *
 * 迭代期间需要临时停掉某个功能时，在这里点一下即可，不必改代码重启。
 * 规则都在服务端，这里只是操作界面：
 *  · 停用 / 只读必须填原因（会展示在用户看到的维护页上）；
 *  · 父子关系用**可展开的树**表示，父功能停用时子功能一并失效，
 *    并额外标出"实际生效"状态——否则子功能写着"启用"会让人以为开关坏了；
 *  · 填了预计恢复日的，到期由定时任务自动恢复（每 5 分钟扫一次），不必人盯。
 */
import { ref, computed, watch, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminFeatures, updateFeature,
  fetchAdminMaintenance, updateAdminMaintenance, updateMaintenanceWindow,
  type AdminFeatureVO, type FeatureState, type MaintenanceVO
} from '@/api'
import { loadFeatures } from '@/utils/features'
import { useReadOnly } from '@/utils/readonly'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'

/** 只读演示账号：能看开关清单，不能调整/恢复（服务端 403） */
const ro = useReadOnly()

interface FeatureRow extends AdminFeatureVO {
  children?: FeatureRow[]
}

const loading = ref(false)
const rows = ref<AdminFeatureVO[]>([])
const keyword = ref('')
/**
 * 三个分组：前台 / 后台 / 客服。
 *
 * 客服单独拎出来是因为它横跨前后台（用户侧咨询 + 坐席工作台），
 * 以前挂在前台分组里带「共用」标签，接在线对话时要改两处；
 * 现在统一在这个分组里管，用户客服 / 企业客服 / 工作台各自独立。
 */
const scopeTab = ref<'PORTAL' | 'ADMIN' | 'CS'>('PORTAL')
/**
 * 树形表格的展开状态只能由 `default-expand-all` 决定，`toggleRowExpansion` 对树数据不生效。
 * 所以展开/收起靠换 `:key` 重建表格——切换时滚动位置会回到顶部，这个代价可以接受。
 */
const allExpanded = ref(true)

const STATE_LABELS: Record<FeatureState, string> = { ON: '启用', READONLY: '只读', OFF: '停用' }
const STATE_TYPES: Record<FeatureState, 'success' | 'warning' | 'info'> = {
  ON: 'success', READONLY: 'warning', OFF: 'info'
}

/**
 * 三种状态**实际会发生什么**（调整弹窗里随选择实时切换）。
 *
 * 必须写结果、不写术语：运营看的是"用户会看到什么"，
 * 不是"系统把它标成 OFF"。文案与真实行为保持一致——
 * 停用是隐藏入口，只读是保留入口但锁写入，两者不要混。
 */
const STATE_HINTS: Record<FeatureState, { title: string; detail: string; warn?: string }> = {
  ON: {
    title: '完全开放',
    detail: '入口可见，查看与提交都正常。'
  },
  READONLY: {
    title: '可看不可写',
    detail: '入口和页面照常保留，历史数据可以查看；提交、保存、删除这类写操作会被拒绝，并提示维护原因。适合"先让大家查着、暂时不收新数据"。'
  },
  OFF: {
    title: '入口隐藏',
    detail: '导航、菜单、按钮里都不再出现该功能，接口一律拒绝；已经打开旧页面的用户会被带到维护页。适合整块暂停。',
    warn: '非重大问题不建议直接停用：入口会消失、用户完全无法访问，恢复只能靠人工操作。如果只是暂时不收新提交，请优先选「只读」。'
  }
}

/**
 * 点整行即可展开/收起父功能（v5.96）。
 *
 * 树表的展开状态不在数据里，只能靠左侧那个小三角；对触控板/大屏用户来说
 * "先找准 12px 的箭头"很别扭。这里直接用 arrow 元素的 click 代劳：
 *  - 点到按钮/链接/箭头本身时交给元素自己处理，避免一次点击翻两次；
 *  - 没有子行的行没有箭头，什么也不做。
 */
function onRowClick(_row: unknown, _column: unknown, event: Event) {
  const target = event.target as HTMLElement | null
  if (!target) return
  if (target.closest('button') || target.closest('a') || target.closest('.el-table__expand-icon')) return
  const tr = target.closest('tr')
  tr?.querySelector<HTMLElement>('.el-table__expand-icon')?.click()
}

/** 有子功能的父行给个手型，暗示"整行可点" */
function rowClassName({ row }: { row: FeatureRow }) {
  return row.children?.length ? 'row-expandable' : ''
}

/** el-table 的 slot row 是 DefaultRow，取字段前先收窄类型（否则 vue-tsc 报隐式 any） */
function asFeature(row: unknown): FeatureRow {
  return row as FeatureRow
}
const stateLabel = (row: unknown) => STATE_LABELS[asFeature(row).state]
const stateType = (row: unknown) => STATE_TYPES[asFeature(row).state]

/**
 * 当前 tab 下的功能：按后端下发的 `tabs` 分组。
 * 客服分组里的「我的客服」原本挂在用户/企业模块下，父级不在本分组，
 * treeRows 会把它当孤儿提到顶层——这正是想要的平铺效果。
 */
const scopeRows = computed(() => rows.value.filter((r) =>
  (r.tabs || [r.scope]).includes(scopeTab.value)))

const tabCounts = computed(() => {
  const count = (tab: string) => rows.value.filter((r) => (r.tabs || [r.scope]).includes(tab)).length
  return { PORTAL: count('PORTAL'), ADMIN: count('ADMIN'), CS: count('CS') }
})

/** 客服分组下同名的「我的客服」要靠这个小标签区分是谁的 */
function ownerLabel(row: unknown): string {
  const code = asFeature(row).code
  if (code.startsWith('USER_')) return '个人'
  if (code.startsWith('ENT_')) return '企业'
  return '后台'
}

/**
 * 按关键词过滤后重建树。
 *
 * 必须递归：现在的层级有三层（用户 → 我的委托 → 提交委托申请、
 * 企业 → 认证中心 → ...），只处理一层会把孙节点当成"孤儿"平铺到末尾，
 * 看起来像是挂错了模块。
 *
 * 命中子功能时保留父级，否则搜"提交委托申请"会看不到它挂在哪。
 */
const treeRows = computed<FeatureRow[]>(() => {
  const kw = keyword.value.trim().toLowerCase()
  const match = (r: AdminFeatureVO) => !kw
    || r.name.toLowerCase().includes(kw)
    || r.code.toLowerCase().includes(kw)
    || (r.desc || '').toLowerCase().includes(kw)
  const source = scopeRows.value

  /** 自身或任一后代命中关键词 */
  const hit = (r: AdminFeatureVO): boolean =>
    match(r) || source.some((c) => c.parent === r.code && hit(c))

  const build = (parent: string | null): FeatureRow[] =>
    source
      .filter((r) => (r.parent ?? null) === parent && hit(r))
      .map((r) => {
        const children = build(r.code)
        return children.length ? { ...r, children } : { ...r }
      })

  const out = build(null)
  // 父级不在当前分组内（客服分组里的「我的客服」就属于这种）：当顶层展示，
  // 否则开关会"凭空消失"
  source
    .filter((r) => r.parent && !source.some((p) => p.code === r.parent) && hit(r))
    .forEach((r) => {
      const children = build(r.code)
      out.push(children.length ? { ...r, children } : { ...r })
    })
  // 按服务端清单顺序排（父在前、子在后的自然顺序），否则"孤儿"会被排到父模块前面：
  // 客服分组里就会变成「客服工作台 → 我的客服」，而不是「用户 → 企业 → 后台」
  const order = new Map(rows.value.map((r, i) => [r.code, i]))
  return out.sort((a, b) => (order.get(a.code) ?? 0) - (order.get(b.code) ?? 0))
})

const stats = computed(() => {
  const count = (s: FeatureState) => scopeRows.value.filter((r) => r.effectiveState === s).length
  return { total: scopeRows.value.length, on: count('ON'), readonly: count('READONLY'), off: count('OFF') }
})

/** 预计恢复日：已过期还没恢复要显眼提示（说明定时任务没跑或被人停过） */
function etaText(row: unknown): string {
  const eta = asFeature(row).eta
  if (!eta) return '—'
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  const days = Math.round((new Date(eta + 'T00:00:00').getTime() - today.getTime()) / 86400000)
  if (days < 0) return `${eta}（已到期）`
  if (days === 0) return `${eta}（今天）`
  return `${eta}（${days} 天后）`
}

function expired(row: unknown): boolean {
  return !!asFeature(row).eta && etaText(row).includes('已到期')
}

/** 当前目标状态对应的常用语；启用状态不需要原因 */
const reasonPresets = computed(() =>
  form.value.state === 'OFF' ? REASON_PRESETS.OFF
    : form.value.state === 'READONLY' ? REASON_PRESETS.READONLY
      : []
)

const editingChildren = computed(() =>
  editing.value ? rows.value.filter((r) => r.parent === editing.value!.code) : []
)

function toggleAll() {
  allExpanded.value = !allExpanded.value
}

async function load() {
  loading.value = true
  try {
    const [featureRows, mt] = await Promise.all([fetchAdminFeatures(), fetchAdminMaintenance()])
    rows.value = featureRows
    maintenance.value = mt
  } catch (e) {
    ElMessage.error((e as Error).message || '加载功能开关失败')
  } finally {
    loading.value = false
  }
}

// ---- 站点维护：独立配置，措辞与功能开关分开 ----
const maintenance = ref<MaintenanceVO>({ enabled: false, reason: null, eta: null })
const maintenanceSaving = ref(false)

/** 常用维护原因：点一下即填，仍可手动修改 */
const MAINTENANCE_REASON_PRESETS = [
  '系统升级维护，预计 1 小时内恢复',
  '数据迁移中，暂停对外开放',
  '服务器维护，稍后恢复',
  '紧急故障修复中',
  '安全补丁更新，维护期间暂停访问'
]

/** 开启维护弹窗 */
const startVisible = ref(false)
const startReason = ref('')
const startEta = ref<string | null>(null)
async function confirmStart() {
  if (!startReason.value.trim()) { ElMessage.warning('请填写或点选维护原因'); return }
  try {
    maintenanceSaving.value = true
    await updateAdminMaintenance({
      enabled: true, reason: startReason.value.trim(), eta: startEta.value,
      windowStart: null, windowEnd: null  // 人工开启清空时段，人工接管优先
    })
    maintenance.value = {
      enabled: true, reason: startReason.value.trim(), eta: startEta.value,
      windowStart: null, windowEnd: null
    }
    startVisible.value = false
    ElMessage.success('站点维护已开启')
  } catch (e) {
    ElMessage.error((e as Error).message || '开启失败')
  } finally {
    maintenanceSaving.value = false
  }
}

async function onToggleMaintenance(raw: string | number | boolean) {
  const val = raw === true || raw === 'true'
  if (ro.disabled) return
  if (val) {
    startReason.value = MAINTENANCE_REASON_PRESETS[0]
    startEta.value = null
    startVisible.value = true
    return
  }
  // 关闭：确认即可，原因由服务端清空
  try {
    await ElMessageBox.confirm('关闭站点维护，访客将恢复正常访问。确认关闭？', '关闭站点维护', { type: 'warning' })
    maintenanceSaving.value = true
    await updateAdminMaintenance({ enabled: false, reason: null, eta: null, windowStart: null, windowEnd: null })
    maintenance.value = { enabled: false, reason: null, eta: null, windowStart: null, windowEnd: null }
    ElMessage.success('站点维护已关闭')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error((e as Error).message || '关闭失败')
  } finally {
    maintenanceSaving.value = false
  }
}

/** 预计恢复日：单独改，不影响启用状态 */
async function onMaintenanceEta(val: string | number | null) {
  if (ro.disabled || !maintenance.value.enabled) return
  const eta = val ? String(val).slice(0, 10) : null
  try {
    maintenanceSaving.value = true
    await updateAdminMaintenance({
      enabled: true, reason: maintenance.value.reason || '', eta,
      windowStart: maintenance.value.windowStart || null,
      windowEnd: maintenance.value.windowEnd || null
    })
    maintenance.value.eta = eta
    ElMessage.success('预计恢复已更新')
  } catch (e) {
    ElMessage.error((e as Error).message || '更新失败')
  } finally {
    maintenanceSaving.value = false
  }
}

/** 维护时段：到点自动开/关维护 */
const windowStart = ref<string | null>(null)
const windowEnd = ref<string | null>(null)
/** 用户正在编辑时段输入框：此时轮询/load 的回填不能覆盖半截输入 */
const windowEditing = ref(false)
watch(() => maintenance.value, (m) => {
  if (windowEditing.value) return
  // 后端下发完整秒格式（yyyy-MM-dd HH:mm:ss），必须与 el-date-picker 的
  // value-format 一致，否则 picker 解析不了会显示空白。
  windowStart.value = m.windowStart ? String(m.windowStart) : null
  windowEnd.value = m.windowEnd ? String(m.windowEnd) : null
}, { immediate: true })

/** 已保存时段的可读文本：去掉秒，方便一眼核对起止时间 */
const windowDisplay = computed(() => {
  const s = maintenance.value.windowStart
  const e = maintenance.value.windowEnd
  if (!s || !e) return ''
  return `${String(s).slice(0, 16)} → ${String(e).slice(0, 16)}`
})

async function saveWindow() {
  if (ro.disabled) return
  if ((!windowStart.value) !== (!windowEnd.value)) {
    ElMessage.warning('开始与结束时间要同时填写')
    return
  }
  if (windowStart.value && windowEnd.value && windowStart.value >= windowEnd.value) {
    ElMessage.warning('结束时间必须晚于开始时间')
    return
  }
  try {
    maintenanceSaving.value = true
    await updateMaintenanceWindow({
      windowStart: windowStart.value, windowEnd: windowEnd.value,
      reason: maintenance.value.reason || '系统定时维护'
    })
    maintenance.value.windowStart = windowStart.value
    maintenance.value.windowEnd = windowEnd.value
    ElMessage.success(windowStart.value ? '维护时段已设置，到点自动开关' : '维护时段已清空')
  } catch (e) {
    ElMessage.error((e as Error).message || '设置失败')
  } finally {
    maintenanceSaving.value = false
  }
}

const dialogVisible = ref(false)
/**
 * 常用停用/只读原因（v5.97）：运营每次手打同一句话很烦，点一下就填。
 * 文案会原样出现在用户看到的维护页，所以写成"看得懂的人话"，不用内部术语。
 */
const REASON_PRESETS: Record<'OFF' | 'READONLY', string[]> = {
  OFF: [
    '功能升级改造中',
    '系统升级，预计今日内恢复',
    '数据迁移中，暂不开放',
    '紧急缺陷修复中',
    '重大缺陷修复中，恢复时间待定',
    '按合规要求临时暂停',
    '等待监管备案，暂不对外开放',
    '对接系统维护中',
    '数据核查中，暂停对外服务'
  ],
  READONLY: [
    '功能优化中，暂停写入',
    '只读维护中，提交入口暂关',
    '数据校验中，仅可查看',
    '核对存量数据，暂不接收新提交',
    '规则调整中，暂不接受提交',
    '规则确认中，先开放查看',
    '下游系统升级，暂时无法保存'
  ]
}

const editing = ref<AdminFeatureVO | null>(null)
const form = ref<{ state: FeatureState; reason: string; eta: string }>({ state: 'ON', reason: '', eta: '' })

function openEdit(row: AdminFeatureVO) {
  editing.value = row
  form.value = { state: row.state, reason: row.reason || '', eta: row.eta || '' }
  dialogVisible.value = true
}

async function submit() {
  const row = editing.value
  if (!row) return
  const next = form.value.state
  const reason = form.value.reason.trim()
  if (next !== 'ON' && !reason) {
    ElMessage.warning('停用或只读时必须填写原因，这句话会展示给用户')
    return
  }
  if (next === row.state) {
    ElMessage.info('状态没有变化')
    return
  }
  const impact = next === 'OFF'
    ? `停用后「${row.name}」的入口会直接隐藏，接口也一并拒绝（不只是前端不显示）。`
    : next === 'READONLY'
      ? `只读后「${row.name}」入口保留、可以查看，但提交类操作会被拒绝。`
      : `恢复后「${row.name}」的入口会重新出现，功能立即可用。`
  try {
    await ElMessageBox.confirm(impact + ' 确认继续？', '调整功能状态', {
      type: next === 'ON' ? 'info' : 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await updateFeature(row.code, {
      state: next,
      reason: next === 'ON' ? undefined : reason,
      eta: next === 'ON' ? null : (form.value.eta || null)
    })
    ElMessage.success(`已${STATE_LABELS[next]}：${row.name}`)
    dialogVisible.value = false
    // 自己改完立刻刷新前端的开关缓存，否则导航还会按旧状态放行一段时间
    void loadFeatures(true)
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '调整失败')
  }
}

/** 应急用：不等定时任务，直接恢复 */
async function restoreNow(row: FeatureRow) {
  try {
    await ElMessageBox.confirm(`立即恢复「${row.name}」？恢复后会清空原因与预计恢复日。`, '恢复功能', {
      type: 'info', confirmButtonText: '恢复'
    })
  } catch {
    return
  }
  try {
    await updateFeature(row.code, { state: 'ON' })
    ElMessage.success(`已恢复：${row.name}`)
    void loadFeatures(true)
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '恢复失败')
  }
}

// ---- 维护态自动刷新 ----
// 站点维护可由定时任务按"维护时段"自动开/关；管理页若只 pull 一次，
// 管理员开着页面时会一直看到旧的"正常开放"，以为自动维护没生效。
// 这里每 20 秒轻量拉一次维护态（只拉维护、不拉整个功能清单），
// 状态翻转时给一条提示；保存中跳过，避免与自己的写操作结果打架。
const MAINTENANCE_POLL_MS = 20_000
let maintenanceTimer: number | undefined

async function pollMaintenance() {
  if (maintenanceSaving.value) return
  // 页面在后台标签页时暂停，省掉无谓请求；重新可见时立即补拉一次
  if (document.hidden) return
  try {
    const fresh = await fetchAdminMaintenance()
    const was = maintenance.value.enabled
    // 只更新展示字段；windowStart/End 的回填交给已有 watch
    maintenance.value = fresh
    if (fresh.enabled !== was) {
      ElMessage({
        type: fresh.enabled ? 'warning' : 'success',
        message: fresh.enabled ? '维护时段已到，站点已进入维护中' : '维护时段结束，站点已恢复正常'
      })
    }
  } catch {
    // 静默失败：轮询不该因为偶发网络抖动弹一堆错误
  }
}

function onVisibilityChange() {
  if (!document.hidden) void pollMaintenance()
}

onMounted(() => {
  void load()
  maintenanceTimer = window.setInterval(pollMaintenance, MAINTENANCE_POLL_MS)
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  if (maintenanceTimer !== undefined) window.clearInterval(maintenanceTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<template>
  <div class="admin-features" v-loading="loading">
    <PageHeader
      title="功能开关"
      desc="停用 / 只读会立刻在服务端生效；填了「预计恢复」的，到日期由定时任务自动恢复启用。"
    >
      <template #actions>
        <el-input
          v-model="keyword"
          class="search"
          size="small"
          placeholder="搜索功能名或功能码"
          clearable
        />
        <el-button size="small" @click="toggleAll">{{ allExpanded ? '全部收起' : '全部展开' }}</el-button>
        <el-button size="small" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <!-- 站点维护：独立配置，措辞与功能开关分开（开启=维护中，不是"停用某功能"） -->
    <div class="maint-card ap-card">
      <div class="maint-head">
        <div>
          <h3 class="maint-title">站点维护</h3>
          <p class="maint-desc">开启后全站访客看到维护页，系统管理员仍可登录后台关闭。与下方功能开关相互独立。</p>
        </div>
        <el-switch
          :model-value="maintenance.enabled"
          :disabled="ro.disabled || maintenanceSaving"
          active-text="维护中" inactive-text="正常开放"
          @change="onToggleMaintenance"
        />
      </div>
      <div v-if="maintenance.enabled" class="maint-detail">
        <div class="maint-row"><span class="maint-label">维护原因</span><span>{{ maintenance.reason || '—' }}</span></div>
        <div class="maint-row">
          <span class="maint-label">预计恢复</span>
          <el-date-picker
            :model-value="maintenance.eta || null" type="date" value-format="YYYY-MM-DD"
            placeholder="选填" size="small" style="width: 150px"
            :disabled="ro.disabled || maintenanceSaving" @change="onMaintenanceEta"
          />
        </div>
      </div>
      <!-- 维护时段：到点自动开/关；人工开关会清空时段 -->
      <div class="maint-window">
        <div class="mw-head">
          <span class="mw-title">维护时段</span>
          <span class="mw-hint">到点自动开启 / 关闭维护；人工操作会清空时段</span>
        </div>
        <div class="mw-row">
          <el-date-picker
            v-model="windowStart" type="datetime" value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="开始时间" size="small" style="width: 210px"
            :disabled="ro.disabled || maintenanceSaving"
            @focus="windowEditing = true" @blur="windowEditing = false"
          />
          <span class="mw-sep">至</span>
          <el-date-picker
            v-model="windowEnd" type="datetime" value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="结束时间" size="small" style="width: 210px"
            :disabled="ro.disabled || maintenanceSaving"
            @focus="windowEditing = true" @blur="windowEditing = false"
          />
          <el-button size="small" :loading="maintenanceSaving" :disabled="ro.disabled" @click="saveWindow">
            {{ windowStart && windowEnd ? '保存时段' : '清空时段' }}
          </el-button>
          <span v-if="windowDisplay" class="mw-state" :title="windowDisplay">已设置：{{ windowDisplay }}</span>
        </div>
      </div>
    </div>

    <el-tabs v-model="scopeTab" class="scope-tabs">
      <el-tab-pane :label="`前台功能 · ${tabCounts.PORTAL}`" name="PORTAL" />
      <el-tab-pane :label="`后台功能 · ${tabCounts.ADMIN}`" name="ADMIN" />
      <el-tab-pane :label="`客服 · ${tabCounts.CS}`" name="CS" />
    </el-tabs>

    <div class="stat-row">
      <div class="stat ap-stat-card">
        <span class="num">{{ stats.total }}</span>
        <span class="label">功能总数</span>
      </div>
      <div class="stat ap-stat-card">
        <span class="num ok">{{ stats.on }}</span>
        <span class="label">启用</span>
      </div>
      <div class="stat ap-stat-card">
        <span class="num warn">{{ stats.readonly }}</span>
        <span class="label">只读</span>
      </div>
      <div class="stat ap-stat-card">
        <span class="num off">{{ stats.off }}</span>
        <span class="label">停用</span>
      </div>
    </div>

    <div class="ap-card">
      <el-table
        :key="scopeTab + (allExpanded ? '-expanded' : '-collapsed')"
        :data="treeRows"
        row-key="code"
        :tree-props="{ children: 'children' }"
        :default-expand-all="allExpanded"
        :row-class-name="rowClassName"
        class="ap-table feature-table"
        style="width: 100%"
        @row-click="onRowClick"
      >
        <el-table-column label="功能" min-width="300">
          <template #default="{ row }">
            <div class="feat">
              <div class="feat-line">
                <span class="feat-name" :class="{ 'feat-name--parent': !row.parent }">{{ row.name }}</span>
                <el-tag v-if="!row.parent" size="small" effect="plain" class="feat-kind">
                  {{ row.scope === 'ADMIN' ? '独立功能' : '模块' }}
                </el-tag>
                <el-tag v-if="row.children?.length" size="small" type="info" effect="plain" class="feat-kind">
                  {{ row.children.length }} 个子功能
                </el-tag>
                <el-tag v-if="row.scope === 'BOTH'" size="small" type="warning" effect="plain" class="feat-kind">
                  前后台共用
                </el-tag>
                <el-tag v-if="scopeTab === 'CS'" size="small" type="info" effect="plain" class="feat-kind">
                  {{ ownerLabel(row) }}
                </el-tag>
              </div>
              <div class="feat-sub">
                <span class="feat-desc" :title="row.desc">{{ row.desc }}</span>
                <span class="feat-code">{{ row.code }}</span>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="范围" width="84" align="center">
          <template #default="{ row }">
            <span class="scope">{{ row.scope === 'PORTAL' ? '前台' : row.scope === 'ADMIN' ? '后台' : '共用' }}</span>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="150" align="center">
          <template #default="{ row }">
            <StatusTag :type="stateType(row)" size="small" effect="light">{{ stateLabel(row) }}</StatusTag>
            <div v-if="asFeature(row).state !== asFeature(row).effectiveState" class="shadow-tip">
              实际生效：{{ STATE_LABELS[asFeature(row).effectiveState] }}<br />（父功能已停用）
            </div>
          </template>
        </el-table-column>

        <el-table-column label="原因" min-width="180">
          <template #default="{ row }">
            <el-tooltip v-if="row.reason" :content="row.reason" placement="top" :show-after="300">
              <span class="reason">{{ row.reason }}</span>
            </el-tooltip>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>

        <el-table-column label="预计恢复" width="150">
          <template #default="{ row }">
            <span :class="expired(row) ? 'eta eta--over' : row.eta ? 'eta' : 'cell-sub'">{{ etaText(row) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="最近调整" width="150">
          <template #default="{ row }">
            <div v-if="row.updatedAt" class="updated">
              {{ row.updatedBy || '—' }}
              <span class="cell-sub">{{ row.updatedAt }}</span>
            </div>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" :disabled="ro.disabled" :title="ro.tip" @click="openEdit(asFeature(row))">调整</el-button>
            <el-button
              v-if="asFeature(row).state !== 'ON'"
              link
              type="success"
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="restoreNow(asFeature(row))"
            >立即恢复</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="没有匹配的功能" :image-size="80" />
        </template>
      </el-table>
    </div>

    <!-- 开启站点维护：常用原因点选即填，仍可手动修改 -->
    <el-dialog v-model="startVisible" title="开启站点维护" width="520px" align-center class="ap-modal">
      <el-alert type="warning" :closable="false" class="start-alert">
        <template #title>开启后全站访客将看到维护页，请填写展示给用户的维护原因。</template>
      </el-alert>
      <div class="preset-label">常用原因（点选填入，可修改）</div>
      <div class="preset-list">
        <el-button
          v-for="p in MAINTENANCE_REASON_PRESETS" :key="p" size="small"
          :type="startReason === p ? 'primary' : ''" plain
          @click="startReason = p"
        >{{ p }}</el-button>
      </div>
      <el-form label-width="80px" class="start-form">
        <el-form-item label="维护原因">
          <el-input v-model="startReason" placeholder="请输入维护原因" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item label="预计恢复">
          <el-date-picker v-model="startEta" type="date" value-format="YYYY-MM-DD" placeholder="选填" style="width: 100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="startVisible = false">取消</el-button>
        <el-button type="primary" :loading="maintenanceSaving" @click="confirmStart">开启维护</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="dialogVisible"
      :title="editing ? `调整：${editing.name}` : '调整功能状态'"
      width="560px"
      align-center
      class="ap-modal"
    >
      <el-form v-if="editing" label-width="92px">
        <el-form-item label="当前状态">
          <StatusTag :type="STATE_TYPES[editing.state]" size="small" effect="light">
            {{ STATE_LABELS[editing.state] }}
          </StatusTag>
        </el-form-item>
        <el-form-item label="目标状态">
          <el-radio-group v-model="form.state">
            <el-radio-button value="ON">启用</el-radio-button>
            <el-radio-button value="READONLY">只读</el-radio-button>
            <el-radio-button value="OFF">停用</el-radio-button>
          </el-radio-group>
          <div class="state-hint" :class="`state-hint--${form.state.toLowerCase()}`">
            <b>{{ STATE_HINTS[form.state].title }}</b>
            <span>{{ STATE_HINTS[form.state].detail }}</span>
          </div>
          <el-alert
            v-if="STATE_HINTS[form.state].warn"
            type="error"
            :closable="false"
            show-icon
            :title="STATE_HINTS[form.state].warn"
            class="state-warn"
          />
        </el-form-item>
        <el-form-item v-if="form.state !== 'ON'" label="原因">
          <el-input
            v-model="form.reason"
            type="textarea"
            :rows="2"
            maxlength="200"
            show-word-limit
            placeholder="会原样展示在用户看到的维护页，例如：报名流程改造中"
          />
          <div v-if="reasonPresets.length" class="reason-presets">
            <span class="preset-label">常用：</span>
            <StatusTag
              v-for="p in reasonPresets"
              :key="p"
              class="preset"
              size="small"
              :type="form.reason === p ? 'primary' : 'info'"
              :effect="form.reason === p ? 'dark' : 'plain'"
              @click="form.reason = p"
            >{{ p }}</StatusTag>
          </div>
        </el-form-item>
        <el-form-item v-if="form.state !== 'ON'" label="预计恢复">
          <div class="eta-row">
            <el-date-picker v-model="form.eta" type="date" value-format="YYYY-MM-DD" placeholder="可不填" />
            <span class="eta-hint">填了就到日期自动恢复，不填则一直保持到手动调整</span>
          </div>
        </el-form-item>
        <el-form-item v-if="editingChildren.length" label="影响范围">
          <span class="impact">
            该模块下有 {{ editingChildren.length }} 个子功能，父级停用后它们的入口会一并隐藏
            （子功能自身状态不变，恢复父级后按各自状态生效）。
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :disabled="ro.disabled" @click="submit">确认调整</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-features {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

/* 站点维护独立卡片：措辞与功能开关分开 */
.maint-card { padding: 18px 20px; }
.maint-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.maint-title { margin: 0 0 6px; font-size: 15px; font-weight: 600; }
.maint-desc { margin: 0; font-size: 12px; color: var(--ap-text-secondary); line-height: 1.6; }
.maint-detail { margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--ap-border); }
.maint-row { display: flex; align-items: center; gap: 12px; font-size: 13px; margin-bottom: 8px; }
.maint-label { flex: 0 0 64px; color: var(--ap-text-secondary); }
.maint-window { margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--ap-border); }
.mw-head { display: flex; align-items: baseline; gap: 12px; margin-bottom: 10px; }
.mw-title { font-size: 13px; font-weight: 600; }
.mw-hint { font-size: 12px; color: var(--ap-text-secondary); }
.mw-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.mw-sep { color: var(--ap-text-secondary); font-size: 12px; }
.mw-state {
  font-size: 12px;
  color: #1d4ed8;
  background: rgba(29, 78, 216, .08);
  border: 1px solid rgba(29, 78, 216, .18);
  border-radius: 4px;
  padding: 4px 8px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.start-alert { margin-bottom: 16px; }
.preset-label { font-size: 12px; color: var(--ap-text-secondary); margin-bottom: 8px; }
.preset-list { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 18px; }
.start-form { margin-top: 4px; }

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.page-sub {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.search {
  width: 200px;
}

.scope-tabs {
  margin-bottom: -4px;
}

:deep(.scope-tabs .el-tabs__header) {
  margin: 0;
}

:deep(.scope-tabs .el-tabs__nav-wrap::after) {
  display: none;
}

.stat-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.stat .num {
  color: var(--ap-text-primary);
}

.stat .num.ok { color: #16a34a; }
.stat .num.warn { color: #d97706; }
.stat .num.off { color: #dc2626; }

.feat-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.feat-name {
  font-size: 13px;
  color: var(--ap-text-primary);
}

.feat-name--parent {
  font-size: 14px;
  font-weight: 500;
}

.feat-kind {
  transform: scale(0.92);
}

.feat-desc {
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

.feat-sub {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-top: 2px;
}

.feat-desc {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.feat-code {
  flex: 0 0 auto;
  font-size: 11px;
  color: #c0c4cc;
  letter-spacing: 0.3px;
}

.scope {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.reason-presets {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.preset-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.reason-presets .preset {
  cursor: pointer;
}

.reason {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font-size: 13px;
}

.shadow-tip {
  font-size: 11px;
  color: #b45309;
  margin-top: 4px;
  line-height: 1.5;
}

.eta {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.eta--over {
  color: #dc2626;
  font-weight: 500;
}

.updated {
  display: flex;
  flex-direction: column;
  font-size: 12px;
  line-height: 1.5;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.eta-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.eta-hint {
  font-size: 12px;
  color: #9ca3af;
}

.impact {
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

/* 目标状态的实时说明：让运营在点"确认"之前就知道会发生什么 */
.state-hint {
  display: flex;
  gap: 8px;
  align-items: baseline;
  width: 100%;
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 12px;
  line-height: 1.7;
}

.state-hint b {
  flex: 0 0 auto;
  font-size: 13px;
}

.state-hint--on {
  background: #f0f9eb;
  color: #4d7c3a;
}

.state-hint--readonly {
  background: #fdf6ec;
  color: #a06a1f;
}

.state-hint--off {
  background: #f4f4f5;
  color: #6b7280;
}

/* 停用的额外警示：贴在说明下方，不占满整行会显得像正文 */
.state-warn {
  width: 100%;
  margin-top: 8px;
}

/* 树形展开箭头默认独占一行（我们的单元格是块级三行结构），改成同行左对齐 */
:deep(.feature-table .el-table__cell .cell) {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}

:deep(.feature-table .el-table__indent),
:deep(.feature-table .el-table__expand-icon) {
  flex: 0 0 auto;
  margin-top: 2px;
}

:deep(.feature-table .feat) {
  flex: 1 1 auto;
  min-width: 0;
}

/* 树形展开箭头默认独占一行（我们的单元格是块级三行结构），改成同行左对齐 */
:deep(.feature-table .el-table__cell .cell) {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}

:deep(.feature-table .el-table__indent),
:deep(.feature-table .el-table__expand-icon) {
  flex: 0 0 auto;
  margin-top: 2px;
}

:deep(.feature-table .feat) {
  flex: 1 1 auto;
  min-width: 0;
}

/* 父行整行可点：给手型，提示"点哪里都能展开" */
:deep(.feature-table .row-expandable) {
  cursor: pointer;
}

/* 父行给一层极浅底色，扫表时父子层次更清楚 */
:deep(.feature-table .el-table__row--level-0 > td) {
  background: #fbfcfe;
}
</style>

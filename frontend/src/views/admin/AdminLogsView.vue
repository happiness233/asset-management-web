<script setup lang="ts">
/**
 * 后台：操作日志
 *
 * 为什么必须有：封禁、删除、审核都是不可逆或影响面大的操作，
 * 出问题时需要能回答「谁、什么时候、对谁、做了什么、为什么」。
 * 写入由各业务动作自动完成，这里负责查询、导出与**按期清理**。
 *
 * v5.75 起删掉了两处遗留入口：
 *   · 「清理图片缓存」——localStorage 存 base64 时代的东西，材料早已走文件服务；
 *   · 「数据管理」（清空/恢复数据）——真实库里点一下就毁数据，必须严格管控。
 * 换成一个真正有意义的动作：**按时间截止点清理旧日志**（仅系统管理员）。
 */
import { ref, computed } from 'vue'
import {
  fetchOperationLogsPage, fetchLogPurgePreview, purgeOperationLogs, exportOperationLogsCsv,
  type LogPurgePreview, type OperationLog, type OperationType
} from '@/api'
import { useUserStore } from '@/stores/user'
import { useReadOnly } from '@/utils/readonly'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'
import StatusTag from '@/components/StatusTag.vue'

const userStore = useUserStore()
/** 账号级只读：能看日志，不能清理（服务端也仅允许 SYSTEM） */
const ro = useReadOnly()

const loading = ref(true)
const rows = ref<OperationLog[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const typeFilter = ref<'' | OperationType>('')
const keyword = ref('')
/** 日志分域：默认看系统管理员操作，用户侧操作单独一栏 */
const domain = ref<'ADMIN' | 'USER'>('ADMIN')

/* ---------------- 清理日志（仅系统管理员） ---------------- */
const purgeVisible = ref(false)
const purgePreview = ref<LogPurgePreview | null>(null)
const purgeLoading = ref(false)
const purging = ref(false)
/** 保留最近 N 天（下限由服务端给，默认 7 天） */
const keepDays = ref(30)
/**
 * 可选的保留期；实际下发的是「当前时间 - N 天」这个截止点。
 *
 * 要按服务端给的下限过滤：如果运维把 `app.audit.min-retention-days` 调成 30，
 * 界面上还摆着「7 天」就是给用户一个必然 400 的选项。
 */
const keepOptions = computed(() =>
  [7, 30, 90, 180, 365].filter((d) => d >= minRetentionDays.value)
)
/** 只清理某一类日志（留空 = 全部类型） */
const purgeType = ref<'' | OperationType>('')

/** 本地时间格式化成 'yyyy-MM-dd HH:mm:ss'，与后端解析口径一致 */
function fmtDateTime(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} `
    + `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

/** 当前选择对应的截止时间点 */
const cutoff = computed(() => fmtDateTime(new Date(Date.now() - keepDays.value * 86400000)))

/** 最少保留天数（接口回来之前按 7 兜底，避免按钮可点到"清今天"） */
const minRetentionDays = computed(() => purgePreview.value?.minRetentionDays ?? 7)

function openPurge() {
  purgeVisible.value = true
  keepDays.value = Math.max(minRetentionDays.value, 30)
  purgeType.value = ''
  purgePreview.value = null
  refreshPurgePreview()
}

/** 预览：会删多少、还剩多少（只读接口，不改任何数据） */
async function refreshPurgePreview() {
  purgeLoading.value = true
  try {
    purgePreview.value = await fetchLogPurgePreview({
      before: cutoff.value,
      type: purgeType.value || undefined
    })
  } catch (e) {
    ElMessage.error((e as Error).message || '计算可清理条数失败')
  } finally {
    purgeLoading.value = false
  }
}

/**
 * 执行清理。
 *
 * 为什么要两步确认：这是页面上唯一不可逆的动作，且删的是审计记录。
 * 第一步在弹窗里选范围并看到"会删 N 条"，第二步再用一句话把
 * 截止时间与条数复述一遍——防止有人把「保留 30 天」点成「保留 7 天」后直接确认。
 */
async function onPurge() {
  const preview = purgePreview.value
  if (!preview || preview.matched <= 0) return
  const scope = purgeType.value ? `「${TYPE_META[purgeType.value].label}」` : ''
  try {
    await ElMessageBox.confirm(
      `将永久删除 ${preview.matched} 条${scope}早于 ${preview.cutoff} 的日志，删除后不可恢复。\n\n`
        + `剩余约 ${preview.total - preview.matched} 条会保留；清理动作本身会写一条「清理日志」记录，该记录不会被后续清理删除。`,
      '确认清理操作日志',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '再想想' }
    )
  } catch {
    return
  }
  purging.value = true
  try {
    const res = await purgeOperationLogs({
      before: cutoff.value,
      type: purgeType.value || undefined
    })
    ElMessage.success(`已清理 ${res.deleted} 条日志，当前共 ${res.total} 条`)
    purgeVisible.value = false
    page.value = 1
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '清理失败')
  } finally {
    purging.value = false
  }
}

/** 审计导出：仅系统管理员（含 IP / UA / 前后值） */
async function onExportLogs() {
  try {
    const { filename, content } = await exportOperationLogsCsv(domain.value)
    const blob = new Blob([content], { type: 'text/csv;charset=utf-8;' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success('审计日志已导出')
    load()
  } catch (e) {
    ElMessage.error((e as Error).message || '导出失败')
  }
}

const TYPE_META: Record<OperationType, { label: string; type: string }> = {
  BAN: { label: '封禁账号', type: 'danger' },
  UNBAN: { label: '解除封禁', type: 'success' },
  DELETE_ACCOUNT: { label: '删除账号', type: 'danger' },
  RESTORE_ACCOUNT: { label: '恢复账号', type: 'success' },
  DELETE_ASSET: { label: '删除资产', type: 'warning' },
  RESTORE_ASSET: { label: '恢复资产', type: 'success' },
  PURGE_ASSET: { label: '彻底删除', type: 'danger' },
  BATCH_ASSET: { label: '批量资产操作', type: 'warning' },
  REVIEW_ASSET: { label: '资产审核', type: 'primary' },
  REVIEW_ENTERPRISE: { label: '企业审核', type: 'primary' },
  REVIEW_IDENTITY: { label: '实名审核', type: 'primary' },
  GENERATE_INVITE: { label: '生成邀请码', type: 'info' },
  VOID_INVITE: { label: '作废邀请码', type: 'warning' },
  BATCH_LEAD: { label: '批量分配线索', type: 'info' },
  SEND_MESSAGE: { label: '发送消息（给用户）', type: 'primary' },
  ADMIN_NOTICE: { label: '后台协同消息', type: 'warning' },
  REMIND_REVIEW: { label: '督促提交审核', type: 'warning' },
  OFFLINE_ASSET: { label: '资产下架', type: 'warning' },
  AUCTION_SIGNUP: { label: '法拍报名', type: 'primary' },
  REVIEW_AUCTION_SIGNUP: { label: '报名审核', type: 'primary' },
  AUCTION_RESULT: { label: '法拍结果', type: 'success' },
  DELETE_AUCTION: { label: '删除法拍场次', type: 'danger' },
  FORCE_DISABLE_ADMIN: { label: '强制停用管理员', type: 'danger' },
  CONSIGN_SUBMIT: { label: '提交委托', type: 'primary' },
  REVIEW_CONSIGNMENT: { label: '委托审核', type: 'primary' },
  CONSIGN_WITHDRAW: { label: '撤回委托', type: 'warning' },
  CONSIGN_EXPIRE: { label: '委托到期', type: 'info' },
  CONSIGN_APPLY: { label: '提交委托申请', type: 'primary' },
  CONSIGN_ACCEPT: { label: '受理委托申请', type: 'primary' },
  CONSIGN_DELETE: { label: '删除委托', type: 'danger' },
  CONSIGN_PURGE: { label: '撤回逾期自动删除', type: 'info' },
  DEAL_ASSET: { label: '资产成交', type: 'success' },
  LOCK_ASSET: { label: '抢先锁定', type: 'warning' },
  RELEASE_LOCK: { label: '释放锁定', type: 'info' },
  CANCEL_LEAD: { label: '取消意向', type: 'info' },
  DELETE_LEAD: { label: '删除线索', type: 'danger' },
  DELETE_INVITE: { label: '删除邀请码', type: 'danger' },
  CREATE_ADMIN: { label: '新增管理员', type: 'success' },
  UPDATE_ADMIN: { label: '修改管理员', type: 'primary' },
  TOGGLE_ADMIN: { label: '启停管理员', type: 'warning' },
  RESET_ADMIN_PWD: { label: '重置管理员密码', type: 'warning' },
  DELETE_ADMIN: { label: '删除管理员', type: 'danger' },
  REQUEST_UNBAN: { label: '申请解封', type: 'warning' },
  REVIEW_UNBAN: { label: '复核解封', type: 'success' },
  REQUEST_CANCEL: { label: '注销申请', type: 'warning' },
  WITHDRAW_CANCEL: { label: '撤回注销', type: 'info' },
  REJECT_CANCEL: { label: '驳回注销', type: 'danger' },
  REVEAL: { label: '查看敏感信息', type: 'danger' },
  // ---- 权限治理 ----
  SECURITY: { label: '登录安全', type: 'danger' },
  SECURITY_POLICY: { label: '安全策略', type: 'warning' },
  APPROVAL_REQUEST: { label: '发起复核', type: 'warning' },
  APPROVAL_REVIEW: { label: '复核敏感操作', type: 'warning' },
  RECOVERY_CODE: { label: '生成恢复码', type: 'warning' },
  RECOVERY: { label: '应急恢复', type: 'danger' },
  EXPORT_LOGS: { label: '导出日志', type: 'info' },
  // 材料查看：单独一类，便于按"谁看过证照"筛出来
  VIEW_MATERIAL: { label: '查看材料', type: 'warning' },
  // 清理日志：记录"谁在什么时候删了哪一段"，永不被后续清理删除
  PURGE_LOGS: { label: '清理日志', type: 'danger' },
  // ---- v5.76 补齐：此前后端在写、前端没登记，日志页只能显示原始大写串 ----
  SAVE_ASSET: { label: '新建/编辑资产', type: 'primary' },
  PUBLISH_ASSET: { label: '资产上架', type: 'success' },
  CLOSE_ASSET: { label: '资产关闭', type: 'info' },
  LEAD_STATUS: { label: '线索状态变更', type: 'info' },
  LEAD_FOLLOW: { label: '线索跟进', type: 'primary' },
  DEAL_LEAD: { label: '线索标记成交', type: 'success' },
  REOPEN_AUCTION: { label: '法拍重新开拍', type: 'warning' },
  MFA_BIND: { label: '绑定动态口令', type: 'success' },
  MFA_UNBIND: { label: '解绑动态口令', type: 'warning' },
  MFA_RECOVERY_REGENERATE: { label: '重置备用恢复码', type: 'warning' },
  MFA_RECOVERY_USED: { label: '使用备用恢复码', type: 'danger' },
  RECOVER_SYSTEM: { label: '离线应急恢复', type: 'danger' },
  REVOKE_SESSION: { label: '吊销会话', type: 'warning' },
  JOB_RUN: { label: '执行定时任务', type: 'info' },
  REGION_IMPORT: { label: '导入行政区划', type: 'info' },
  CS_ASSIGN: { label: '认领工单', type: 'primary' },
  CS_REPLY: { label: '回复咨询', type: 'success' },
  CS_CLOSE: { label: '关闭工单', type: 'info' },
  CS_REOPEN: { label: '重开工单', type: 'warning' },
  FEATURE_TOGGLE: { label: '调整功能开关', type: 'warning' },
  MFA_TRUST_DEVICE: { label: '信任设备', type: 'warning' },
  MFA_TRUST_REVOKE: { label: '撤销信任设备', type: 'info' },
  PASSWORD_RESET_APPROVE: { label: '核实密码找回', type: 'warning' },
  PASSWORD_RESET_REJECT: { label: '驳回密码找回', type: 'danger' },
  PASSWORD_RESET_DONE: { label: '完成密码重置', type: 'success' },
  // ---- v5.107：只读账号越权尝试（结果列为"失败"，动作细节在操作内容里）----
  CHANGE_ASSET_STATUS: { label: '变更资产状态', type: 'warning' },
  APPROVAL_CANCEL: { label: '撤回复核', type: 'info' },
  DENIED_WRITE: { label: '越权操作尝试', type: 'danger' }
}

/**
 * 对象类型词表：后端 `AuditTarget` 的汉语常量对应到这里。
 *
 * 有了它，日志页的「对象类型」才是一组固定词而不是各服务随手写的自由文本；
 * 老日志里出现没登记的词就原样显示并给个中性色，不会因为缺元数据而抛错。
 */
const TARGET_META: Record<string, { label: string; type: string }> = {
  账号: { label: '账号', type: 'primary' },
  管理员: { label: '管理员', type: 'warning' },
  企业: { label: '企业', type: 'primary' },
  资产: { label: '资产', type: 'success' },
  线索: { label: '线索', type: 'primary' },
  委托: { label: '委托', type: 'primary' },
  法拍场次: { label: '法拍场次', type: 'warning' },
  法拍报名: { label: '法拍报名', type: 'warning' },
  邀请码: { label: '邀请码', type: 'info' },
  站内信: { label: '站内信', type: 'info' },
  协同消息: { label: '协同消息', type: 'info' },
  会话: { label: '会话', type: 'warning' },
  安全策略: { label: '安全策略', type: 'danger' },
  操作日志: { label: '操作日志', type: 'danger' },
  行政区划: { label: '行政区划', type: 'info' },
  定时任务: { label: '定时任务', type: 'info' },
  审核材料: { label: '审核材料', type: 'warning' },
  功能开关: { label: '功能开关', type: 'warning' },
  系统: { label: '系统', type: 'info' },
  工单: { label: '工单', type: 'primary' }
}

function targetMeta(row: unknown): { label: string; type: string } {
  const value = String((asLog(row) as unknown as { targetType?: string }).targetType || '')
  return TARGET_META[value] || { label: value || '—', type: 'info' }
}

const stat = computed(() => ({
  total: total.value,
  ban: rows.value.filter((r) => r.type === 'BAN').length,
  del: rows.value.filter((r) => r.type === 'DELETE_ASSET' || r.type === 'PURGE_ASSET').length
}))
const headerStats = computed(() => [
  { label: '日志总数', value: stat.value.total },
  { label: '封禁', value: stat.value.ban },
  { label: '删除', value: stat.value.del }
])

async function load() {
  loading.value = true
  try {
    const data = await fetchOperationLogsPage({
      domain: domain.value,
      type: typeFilter.value || undefined,
      keyword: keyword.value || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = data.list ?? []
    total.value = Number(data.total ?? 0)
  } finally {
    loading.value = false
  }
}

function onSearch() {
  page.value = 1
  load()
}
function onReset() {
  typeFilter.value = ''
  keyword.value = ''
  page.value = 1
  load()
}
function onSizeChange() {
  page.value = 1
  load()
}

function asLog(row: unknown): OperationLog {
  return row as OperationLog
}
/**
 * 日志类型元数据。
 *
 * 必须兜底：后端 `type` 取 `operation_type`，**为空时退回 `operation` 自由文本**
 * （历史日志没有类型列）。直接 `TYPE_META[type].type` 会在遇到这类行时抛
 * `Cannot read properties of undefined` —— 表格渲染失败会中断整个 patch，
 * 表现是"点了别的菜单，页面还停在日志页"（卸载 vnode 为 null）。
 */
function metaOf(row: unknown): { label: string; type: string } {
  const log = asLog(row)
  const meta = TYPE_META[log.type]
  if (meta) return meta
  return { label: log.type ? String(log.type) : '其他操作', type: 'info' }
}

load()
</script>

<template>
  <div class="admin-logs">
    <PageHeader
      title="操作日志"
      desc="记录后台关键写操作，支持按类型筛选、导出与按期清理"
      :stats="headerStats"
    >
      <template #actions>
        <el-button v-if="userStore.isSystemAdmin" @click="onExportLogs">导出审计日志</el-button>
        <el-tooltip
          v-if="userStore.isSystemAdmin"
          content="按时间截止点清理旧日志；清理动作本身会留下一条不可删除的记录"
          placement="bottom"
        >
          <el-button type="danger" plain :disabled="ro.disabled" :title="ro.tip" @click="openPurge">清理日志</el-button>
        </el-tooltip>
      </template>
    </PageHeader>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="explain"
      :title="`日志只能追加，不提供修改入口；按「系统管理员 / 用户」分域，系统管理员可导出与按期清理（最近 ${minRetentionDays} 天不可清理）`"
    />

    <FilterBar @search="onSearch" @reset="onReset">
      <el-radio-group v-model="domain" size="small" @change="onSearch">
        <el-radio-button value="ADMIN">系统管理员</el-radio-button>
        <el-radio-button value="USER">用户</el-radio-button>
      </el-radio-group>
      <el-input v-model="keyword" placeholder="对象名称 / 操作内容 / 操作人" clearable style="width: 280px" @keyup.enter="onSearch" @clear="onSearch" />
      <el-select v-model="typeFilter" placeholder="操作类型" clearable style="width: 150px" @change="onSearch">
        <el-option v-for="(m, k) in TYPE_META" :key="k" :label="m.label" :value="k" />
      </el-select>
    </FilterBar>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ row.createdAt }}</template>
        </el-table-column>
        <el-table-column label="操作类型" width="120" align="center">
          <template #default="{ row }">
            <StatusTag :type="metaOf(row).type as never" size="small">{{ metaOf(row).label }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="92" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.success === false" type="danger" size="small" effect="dark"
                    :title="row.errorMsg || '操作被拒绝'">失败</el-tag>
            <el-tag v-else type="success" size="small" effect="plain">成功</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="对象类型" width="110" align="center">
          <template #default="{ row }">
            <StatusTag :type="targetMeta(row).type as never" size="small" effect="plain">
              {{ targetMeta(row).label }}
            </StatusTag>
          </template>
        </el-table-column>
        <el-table-column prop="targetName" label="操作对象" min-width="200" show-overflow-tooltip />
        <el-table-column label="操作内容" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">{{ row.detail || '—' }}</template>
        </el-table-column>
        <el-table-column label="来源" width="170">
          <template #default="{ row }">
            <div class="cell-sub">{{ row.ip || '—' }}</div>
            <el-tooltip v-if="row.ua" :content="row.ua" placement="top">
              <div class="cell-sub ua-line">{{ row.ua }}</div>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="操作前后" min-width="220">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.before || row.after"
              placement="top"
              :content="`前：${row.before || '—'}\n后：${row.after || '—'}`"
            >
              <div class="diff-box">
                <div class="diff-line"><span class="diff-tag">前</span>{{ row.before || '—' }}</div>
                <div class="diff-line"><span class="diff-tag diff-tag-after">后</span>{{ row.after || '—' }}</div>
              </div>
            </el-tooltip>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作人" width="130">
          <template #default="{ row }">
            <div>{{ row.operator }}</div>
            <div v-if="row.operatorRole" class="cell-sub">{{ row.operatorRole }}</div>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无操作日志" hint="后台写操作会记录在这里" icon="doc" compact />
        </template>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :total="total"
        :page-sizes="[20, 50, 100]"
        layout="total, sizes, prev, pager, next"
        class="log-pager"
        @current-change="load"
        @size-change="onSizeChange"
      />
    </div>

    <!-- 清理日志：仅系统管理员，且只能按时间截止点删 -->
    <el-dialog
      v-model="purgeVisible"
      title="清理操作日志"
      width="620px"
      align-center
      class="ap-modal"
    >
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="删除后不可恢复"
        :description="`审计日志是事后追责的依据，清理前建议先导出留档。最近 ${minRetentionDays} 天的记录无论怎么选都不会被删除。`"
        style="margin-bottom: 14px"
      />

      <el-form label-width="96px">
        <el-form-item label="保留最近">
          <el-radio-group v-model="keepDays" @change="refreshPurgePreview">
            <el-radio-button v-for="d in keepOptions" :key="d" :value="d">{{ d }} 天</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="日志类型">
          <el-select
            v-model="purgeType"
            placeholder="全部类型"
            clearable
            style="width: 240px"
            @change="refreshPurgePreview"
          >
            <el-option v-for="(m, k) in TYPE_META" :key="k" :label="m.label" :value="k" />
          </el-select>
          <span class="cell-sub" style="margin-left: 8px">留空表示所有类型</span>
        </el-form-item>
      </el-form>

      <div v-loading="purgeLoading" class="purge-summary">
        <div class="purge-cutoff">
          清理 <b>{{ cutoff }}</b> 之前的记录
        </div>
        <div v-if="purgePreview" class="purge-counts">
          <span class="purge-hit">将删除 <b>{{ purgePreview.matched }}</b> 条</span>
          <span class="cell-sub">保留 {{ purgePreview.total - purgePreview.matched }} 条（共 {{ purgePreview.total }} 条）</span>
        </div>
        <div v-if="purgePreview && purgePreview.matched === 0" class="cell-sub">
          这个范围内没有可清理的记录，可以换一个更早的截止时间。
        </div>
        <div class="cell-sub">
          「清理日志」记录本身不会被删除，可据此追溯每次清理的时间、范围与条数。
        </div>
      </div>

      <template #footer>
        <el-button @click="purgeVisible = false">取消</el-button>
        <el-button
          type="danger"
          :loading="purging"
          :disabled="!purgePreview || purgePreview.matched <= 0 || ro.disabled"
          @click="onPurge"
        >
          确认清理
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-logs {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.page-head .ap-page-title {
  margin: 0;
}

.head-tools {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

.ua-line,
.diff-line {
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.diff-box {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
  line-height: 1.5;
}

.diff-tag {
  display: inline-block;
  min-width: 16px;
  margin-right: 5px;
  padding: 0 3px;
  border-radius: 3px;
  background: #f1f5f9;
  color: #64748b;
  text-align: center;
}

.diff-tag-after {
  background: #dcfce7;
  color: #15803d;
}

.purge-summary {
  margin-top: 4px;
  padding: 12px 14px;
  border-radius: 8px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
}

.purge-cutoff {
  color: #7f1d1d;
}

.purge-counts {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}

.purge-hit {
  color: #b91c1c;
}

.purge-hit b {
  font-size: 18px;
  margin: 0 2px;
}

.explain {
  align-items: flex-start;
}

.filter {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.log-pager {
  margin-top: 12px;
  justify-content: flex-end;
}
</style>

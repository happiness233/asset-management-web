<script setup lang="ts">
/**
 * 后台：客服工作台
 *
 * 工单是事实源，回复落库后再用站内信通知用户；这里不做实时聊天。
 * 内部备注只在本页可见，用户端详情接口会过滤。
 */
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminCsTickets, fetchCsDetail, assignCsTicket, replyCsAsAdmin,
  closeCsAsAdmin, reopenCsTicket, CS_CATEGORY_LABELS, CS_STATUS_LABELS,
  type CsTicketVO, type CsDetailVO, type CsStatus, type CsCategory
} from '@/api'
import { connectCsSse, type CsSseEvent } from '@/utils/cs-sse'
import { useReadOnly } from '@/utils/readonly'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'
import StatusTag from '@/components/StatusTag.vue'

/** 只读演示账号：能看工单与对话，不能认领/回复/关闭（服务端 403） */
const ro = useReadOnly()

const loading = ref(false)
const rows = ref<CsTicketVO[]>([])
const total = ref(0)
const headerStats = computed(() => [{ label: '咨询总数', value: total.value }])
const page = ref(1)
const size = ref(20)
const statusFilter = ref<CsStatus | ''>('')
const onlyUnread = ref(false)

const detailVisible = ref(false)
const detail = ref<CsDetailVO | null>(null)
const detailLoading = ref(false)
const replyText = ref('')
const internalOnly = ref(false)
const sending = ref(false)
const claimingId = ref<number | null>(null)

/** 快捷话术：减少重复输入，也不会把敏感操作硬编码进话术 */
const TEMPLATES = [
  '您好，已收到您的咨询，我们会在 24 小时内回复，请留意系统消息。',
  '请补充相关材料后重新提交，平台核验通过后会尽快处理。',
  '该问题需要业务人员进一步核实，我们会尽快给您明确答复。'
]

function statusType(status: CsStatus): 'info' | 'warning' | 'success' {
  return status === 'CLOSED' ? 'info' : status === 'NEW' ? 'warning' : 'success'
}
function statusLabel(status: CsStatus): string { return CS_STATUS_LABELS[status] || status }
function categoryLabel(category: CsCategory): string { return CS_CATEGORY_LABELS[category] || category }
function messageClass(t: string): string { return 'cs-msg--' + t.toLowerCase() }

async function load() {
  loading.value = true
  try {
    const data = await fetchAdminCsTickets({
      status: statusFilter.value || undefined,
      onlyUnread: onlyUnread.value || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = data.list ?? []
    total.value = Number(data.total ?? 0)
  } catch (e) {
    ElMessage.error((e as Error).message || '加载工单失败')
  } finally {
    loading.value = false
  }
}

async function openDetail(id: number) {
  detailLoading.value = true
  try {
    detail.value = await fetchCsDetail(id, true)
    detailVisible.value = true
    replyText.value = ''
    internalOnly.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '加载详情失败')
  } finally {
    detailLoading.value = false
  }
}

async function onAssign() {
  if (!detail.value) return
  await assignCsTicket(detail.value.ticket.id)
  ElMessage.success('已认领该工单')
  await openDetail(detail.value.ticket.id)
  await load()
}

/**
 * 列表行内快捷操作：未认领的先认领，已认领的直接打开详情回复。
 * 认领不是回复的后端前置条件，这里是为了明确责任人并减少一次手动点击。
 */
async function onRowAction(row: CsTicketVO) {
  if (row.status === 'CLOSED' || row.handlerName) {
    await openDetail(row.id)
    return
  }
  claimingId.value = row.id
  try {
    await assignCsTicket(row.id)
    ElMessage.success(`已认领「${row.subject}」，现在可以回复了`)
    await load()
    await openDetail(row.id)
  } catch (e) {
    ElMessage.error((e as Error).message || '认领失败')
  } finally {
    claimingId.value = null
  }
}

async function onReply() {
  if (!detail.value || !replyText.value.trim()) {
    ElMessage.warning('请输入回复内容')
    return
  }
  sending.value = true
  try {
    await replyCsAsAdmin(detail.value.ticket.id, replyText.value.trim(), internalOnly.value)
    ElMessage.success(internalOnly.value ? '内部备注已保存' : '已回复并通知用户')
    replyText.value = ''
    internalOnly.value = false
    await openDetail(detail.value.ticket.id)
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '回复失败')
  } finally {
    sending.value = false
  }
}

async function onClose() {
  if (!detail.value) return
  let result = ''
  try {
    const { value } = await ElMessageBox.prompt('可填写处理结论（会记入工单），确认关闭？',
      '关闭工单', { inputPlaceholder: '处理结果（可选）' })
    result = value || ''
  } catch {
    return
  }
  await closeCsAsAdmin(detail.value.ticket.id, result)
  ElMessage.success('工单已关闭')
  await openDetail(detail.value.ticket.id)
  await load()
}

async function onReopen() {
  if (!detail.value) return
  await reopenCsTicket(detail.value.ticket.id)
  ElMessage.success('工单已重新打开')
  await openDetail(detail.value.ticket.id)
  await load()
}

function onSearch() { page.value = 1; load() }
function onReset() { statusFilter.value = ''; onlyUnread.value = false; onSearch() }

let detachSse: (() => void) | undefined
/** 用户新咨询 / 追加回复时实时刷新；能否看到该工单仍由列表接口的 scopeRegions 决定 */
function onCsEvent(event: CsSseEvent) {
  void load()
  if (detailVisible.value && detail.value?.ticket.id === event.ticketId) {
    void openDetail(event.ticketId)
  }
}

onMounted(() => {
  void load()
  detachSse = connectCsSse({ scope: 'admin', onEvent: onCsEvent })
})
onUnmounted(() => detachSse?.())
</script>

<template>
  <div class="admin-cs">
    <PageHeader title="客服工作台" :stats="headerStats">
      <template #actions>
        <el-button @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="explain"
      title="点标题或右侧「认领 / 回复」进入工单，弹窗底部即可认领和发送；内部备注仅管理员可见。认领、回复、关闭都会留审计。"
    />

    <FilterBar @search="onSearch" @reset="onReset">
      <el-select v-model="statusFilter" placeholder="全部状态" clearable style="width: 150px" @change="onSearch">
        <el-option v-for="(label, value) in CS_STATUS_LABELS" :key="value" :label="label" :value="value" />
      </el-select>
      <el-checkbox v-model="onlyUnread" @change="onSearch">只看未读</el-checkbox>
    </FilterBar>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="咨询标题" min-width="230">
          <template #default="{ row }">
            <el-button text type="primary" @click="openDetail(row.id)">{{ row.subject }}</el-button>
            <div class="cell-sub">{{ row.ticketNo }}</div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <StatusTag :type="statusType(row.status)" size="small">
              {{ statusLabel(row.status) }}<span v-if="row.unread">·{{ row.unread }}</span>
            </StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="认领人" width="110">
          <template #default="{ row }">{{ row.handlerName || '待认领' }}</template>
        </el-table-column>
        <el-table-column label="提交人" width="120">
          <template #default="{ row }">{{ row.userName || ('用户 #' + row.userId) }}</template>
        </el-table-column>
        <el-table-column label="最新消息" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ row.lastContent || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ row.lastAt || row.createdAt }}</template>
        </el-table-column>
        <el-table-column label="操作" width="96" fixed="right" align="center">
          <template #default="{ row }">
            <el-button
              v-if="row.status !== 'CLOSED' && !row.handlerName"
              link type="primary"
              :loading="claimingId === row.id"
              @click="onRowAction(row as CsTicketVO)"
            >认领</el-button>
            <el-button v-else link type="primary" @click="onRowAction(row as CsTicketVO)">
              {{ row.status === 'CLOSED' ? '查看' : '回复' }}
            </el-button>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无客服工单" hint="新的咨询到来后会显示在这里" icon="inbox" compact />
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
        @size-change="load"
      />
    </div>

    <el-dialog v-model="detailVisible" title="工单详情" width="680px" align-center class="ap-modal"
      @closed="detail = null">
      <div v-if="detail" v-loading="detailLoading" class="cs-thread">
        <div class="cs-meta">
          <b>{{ detail.ticket.subject }}</b>
          <el-tag size="small">{{ statusLabel(detail.ticket.status) }}</el-tag>
          <span class="cell-sub">
            {{ detail.ticket.ticketNo }} · 提交人 {{ detail.ticket.userName || ('用户 #' + detail.ticket.userId) }}
            · 认领人 {{ detail.ticket.handlerName || '待认领' }}
          </span>
        </div>
        <div class="cs-messages">
          <div v-for="m in detail.messages" :key="m.id" class="cs-msg" :class="messageClass(m.senderType)">
            <div class="cs-msg-head">
              <b>{{ m.senderName }}</b>
              <el-tag v-if="m.internalOnly" type="warning" size="small">内部备注</el-tag>
              <span class="cell-sub">{{ m.createdAt }}</span>
            </div>
            <div class="cs-msg-body">{{ m.content }}</div>
          </div>
        </div>
        <div class="cs-quick">
          <el-tag v-for="t in TEMPLATES" :key="t" class="preset" effect="plain" @click="replyText = t">
            {{ t.slice(0, 16) }}…
          </el-tag>
        </div>
        <el-input v-model="replyText" type="textarea" :rows="3" maxlength="1000" placeholder="输入回复内容" />
        <el-checkbox v-model="internalOnly" style="margin-top: 8px">内部备注（用户不可见，不发送通知）</el-checkbox>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭窗口</el-button>
        <el-button v-if="detail && detail.ticket.status !== 'CLOSED'" :disabled="ro.disabled" :title="ro.tip" @click="onAssign">
          {{ detail.ticket.handlerName ? '转交给我' : '认领工单' }}
        </el-button>
        <el-button v-if="detail && detail.ticket.status === 'CLOSED'" :disabled="ro.disabled" :title="ro.tip" @click="onReopen">重新打开</el-button>
        <el-button v-if="detail && detail.ticket.status !== 'CLOSED'" type="warning" :disabled="ro.disabled" :title="ro.tip" @click="onClose">关闭工单</el-button>
        <el-button v-if="detail && detail.ticket.status !== 'CLOSED'" type="primary"
          :loading="sending" :disabled="ro.disabled" :title="ro.tip" @click="onReply">发送</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-cs { display: flex; flex-direction: column; gap: 16px; }
.page-head { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.page-head .ap-page-title { margin: 0; }
.head-tools { margin-left: auto; display: flex; gap: 8px; }
.explain { align-items: flex-start; }
.filter { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.log-pager { margin-top: 12px; justify-content: flex-end; }
.cs-thread { max-height: 620px; overflow-y: auto; }
.cs-meta { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.cs-messages { max-height: 330px; overflow-y: auto; display: flex; flex-direction: column; gap: 10px; padding-right: 4px; }
.cs-msg { padding: 10px 12px; border-radius: 8px; background: #f1f5f9; max-width: 86%; }
.cs-msg--admin { align-self: flex-end; background: #dcfce7; }
.cs-msg--system { align-self: center; background: #fef3c7; }
.cs-msg-head { display: flex; gap: 8px; align-items: baseline; font-size: 12px; margin-bottom: 4px; }
.cs-msg-body { white-space: pre-wrap; font-size: 13px; line-height: 1.6; }
.cs-quick { display: flex; gap: 6px; flex-wrap: wrap; margin: 12px 0 8px; }
.preset { cursor: pointer; }
</style>

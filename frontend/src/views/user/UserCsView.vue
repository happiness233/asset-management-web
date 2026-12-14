<script setup lang="ts">
/**
 * 我的客服：用户咨询工单列表 + 会话详情。
 *
 * 这里**没有 WebSocket**：消息落库后靠进入页面 / 手动刷新读取。
 * 右下角的客服图标是同一个流程的快捷入口，两端共用同一组接口。
 */
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createCsTicket, fetchMyCsTickets, fetchCsDetail, replyCsTicket, closeMyCsTicket,
  CS_CATEGORY_LABELS, CS_STATUS_LABELS, type CsTicketVO, type CsDetailVO,
  type CsCategory, type CsStatus
} from '@/api'
import { connectCsSse, type CsSseEvent } from '@/utils/cs-sse'
import { useUserStore } from '@/stores/user'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureForRole, featureLock } from '@/utils/features'
import EmptyState from '@/components/EmptyState.vue'

const userStore = useUserStore()

/**
 * 客服开关按身份选：个人 USER_CS、企业 ENT_CS。
 * 停用/只读时按钮锁住并写明原因——服务端本来就会 423，
 * 但让人点了才看到报错是最差的体验。
 */
const csCode = computed(() => featureForRole('USER_CS', userStore.isEnterprise) || 'USER_CS')
const csLock = computed(() => featureLock(csCode.value))

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const rows = ref<CsTicketVO[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const statusFilter = ref<CsStatus | ''>('')
const detail = ref<CsDetailVO | null>(null)
const detailVisible = ref(false)
const detailLoading = ref(false)
const replyText = ref('')
const replySending = ref(false)

const createVisible = ref(false)
const creating = ref(false)
const form = ref({ category: 'OTHER' as CsCategory, subject: '', content: '' })

const categories = Object.entries(CS_CATEGORY_LABELS).map(([value, label]) => ({ value: value as CsCategory, label }))

/** 从资产详情 / 法拍详情跳转过来时预填分类与关联对象 */
const preset = computed(() => ({
  category: (route.query.category as CsCategory) || 'OTHER',
  listingId: route.query.listingId ? Number(route.query.listingId) : null,
  sessionId: route.query.sessionId ? Number(route.query.sessionId) : null,
  subject: (route.query.subject as string) || ''
}))

async function load() {
  loading.value = true
  try {
    const data = await fetchMyCsTickets({
      status: statusFilter.value || undefined,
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
    detail.value = await fetchCsDetail(id)
    detailVisible.value = true
    replyText.value = ''
  } catch (e) {
    ElMessage.error((e as Error).message || '加载详情失败')
  } finally {
    detailLoading.value = false
  }
}

function openCreate() {
  form.value = {
    category: preset.value.category,
    subject: preset.value.subject,
    content: ''
  }
  createVisible.value = true
}

async function submitCreate() {
  if (!form.value.subject.trim() || !form.value.content.trim()) {
    ElMessage.warning('请填写标题和咨询内容')
    return
  }
  creating.value = true
  try {
    const res = await createCsTicket({
      category: form.value.category,
      subject: form.value.subject.trim(),
      content: form.value.content.trim(),
      listingId: preset.value.listingId,
      sessionId: preset.value.sessionId
    })
    createVisible.value = false
    ElMessage.success('咨询已提交，客服会尽快回复')
    await load()
    await openDetail(res.id)
    router.replace({ path: '/my/cs', query: {} })
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败')
  } finally {
    creating.value = false
  }
}

async function sendReply() {
  if (!detail.value || !replyText.value.trim()) {
    ElMessage.warning('请输入回复内容')
    return
  }
  replySending.value = true
  try {
    await replyCsTicket(detail.value.ticket.id, replyText.value.trim())
    replyText.value = ''
    await openDetail(detail.value.ticket.id)
    await load()
    ElMessage.success('已发送')
  } catch (e) {
    ElMessage.error((e as Error).message || '发送失败')
  } finally {
    replySending.value = false
  }
}

async function closeTicket() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm('关闭后不能再追加回复，确认关闭这条咨询？', '关闭咨询', { type: 'warning' })
  } catch {
    return
  }
  await closeMyCsTicket(detail.value.ticket.id)
  ElMessage.success('咨询已关闭')
  detail.value = null
  detailVisible.value = false
  await load()
}

function statusType(status: CsStatus): 'info' | 'warning' | 'success' {
  return status === 'CLOSED' ? 'info' : status === 'NEW' ? 'warning' : 'success'
}

function statusLabel(status: CsStatus): string {
  return CS_STATUS_LABELS[status] || status
}

function messageClass(senderType: string): string {
  return 'cs-msg--' + senderType.toLowerCase()
}

function categoryLabel(category: CsCategory): string {
  return CS_CATEGORY_LABELS[category] || category
}

function onReset() {
  statusFilter.value = ''
  onSearch()
}

let detachSse: (() => void) | undefined
/** 坐席回复 / 状态变更后实时刷新；正文仍走 REST 详情，内部备注不会到这里 */
function onCsEvent(event: CsSseEvent) {
  void load()
  if (detailVisible.value && detail.value?.ticket.id === event.ticketId) {
    void openDetail(event.ticketId)
  }
}

function onSearch() {
  page.value = 1
  load()
}

onMounted(async () => {
  await load()
  const id = route.query.id
  if (id) await openDetail(Number(id))
  detachSse = connectCsSse({ scope: 'user', onEvent: onCsEvent })
})

onUnmounted(() => detachSse?.())

watch(() => route.query.id, async (id) => {
  if (id) await openDetail(Number(id))
})
</script>

<template>
  <div class="user-cs">
    <FeatureBanner :feature="csCode" />
    <div class="page-head ap-page-head">
      <h2 class="ap-page-title">我的客服</h2>
      <el-tag type="info" effect="plain">共 {{ total }} 条咨询</el-tag>
      <div class="head-tools">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" :disabled="csLock.locked" @click="openCreate">
          {{ csLock.locked ? '咨询已暂停' : '发起咨询' }}
        </el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="explain"
      title="咨询提交后由平台客服认领回复；有新回复会通过「系统消息」通知你。内部备注不会展示给你。"
    />

    <div class="ap-card filter ap-filter-card">
      <el-select v-model="statusFilter" placeholder="全部状态" clearable style="width: 150px" @change="onSearch">
        <el-option v-for="(label, value) in CS_STATUS_LABELS" :key="value" :label="label" :value="value" />
      </el-select>
      <el-button @click="onSearch">查询</el-button>
      <el-button @click="onReset">重置</el-button>
    </div>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="咨询标题" min-width="240">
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
            <el-tag :type="statusType(row.status)" size="small">
              {{ statusLabel(row.status) }}
              <span v-if="row.unread">·{{ row.unread }}</span>
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="客服" width="110">
          <template #default="{ row }">{{ row.handlerName || '待认领' }}</template>
        </el-table-column>
        <el-table-column label="最新消息" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">{{ row.lastContent || '—' }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ row.createdAt }}</template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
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
        @size-change="onSearch"
      />
      <el-empty v-if="!loading && !rows.length" description="还没有咨询记录" :image-size="90" />
    </div>

    <!-- 发起咨询 -->
    <el-dialog v-model="createVisible" title="发起咨询" width="560px" align-center class="ap-modal">
      <el-form label-width="80px">
        <el-form-item label="问题类型">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题" required>
          <el-input v-model="form.subject" maxlength="100" placeholder="一句话说清你要咨询什么" />
        </el-form-item>
        <el-form-item label="内容" required>
          <el-input v-model="form.content" type="textarea" :rows="5" maxlength="1000"
            placeholder="请描述具体情况；不要在咨询里填写身份证号等敏感信息" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" :disabled="csLock.locked" @click="submitCreate">
          提交咨询
        </el-button>
      </template>
    </el-dialog>

    <!-- 会话详情 -->
    <el-dialog v-model="detailVisible" title="咨询详情" width="640px" align-center class="ap-modal"
      @closed="detail = null">
      <div v-if="detail" v-loading="detailLoading" class="cs-thread">
        <div class="cs-meta">
          <b>{{ detail.ticket.subject }}</b>
          <el-tag size="small">{{ statusLabel(detail.ticket.status) }}</el-tag>
          <span class="cell-sub">{{ detail.ticket.ticketNo }}</span>
        </div>
        <div class="cs-messages">
          <div v-for="m in detail.messages" :key="m.id" class="cs-msg" :class="messageClass(m.senderType)">
            <div class="cs-msg-head">
              <b>{{ m.senderName }}</b>
              <span class="cell-sub">{{ m.createdAt }}</span>
            </div>
            <div class="cs-msg-body">{{ m.content }}</div>
          </div>
          <el-empty v-if="!detail.messages.length" description="暂无消息" :image-size="60" />
        </div>
        <el-input v-model="replyText" type="textarea" :rows="3" maxlength="1000"
          placeholder="继续补充说明（敏感信息请勿填写）" />
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭窗口</el-button>
        <el-button
          v-if="detail && detail.ticket.status !== 'CLOSED'"
          :disabled="csLock.locked"
          @click="closeTicket"
        >关闭咨询</el-button>
        <el-button v-if="detail" type="primary" :loading="replySending"
          :disabled="detail.ticket.status === 'CLOSED' || csLock.locked" @click="sendReply">
          {{ csLock.locked ? '回复已暂停' : '发送回复' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.user-cs { display: flex; flex-direction: column; gap: 16px; }
.page-head { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.page-head .ap-page-title { margin: 0; }
.head-tools { margin-left: auto; display: flex; gap: 8px; }
.explain { align-items: flex-start; }
.filter { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.log-pager { margin-top: 12px; justify-content: flex-end; }
.cs-thread { margin-bottom: 14px; }
.cs-meta { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.cs-messages { max-height: 380px; overflow-y: auto; display: flex; flex-direction: column; gap: 10px; padding-right: 4px; }
.cs-msg { padding: 10px 12px; border-radius: 8px; background: #f1f5f9; max-width: 86%; }
.cs-msg--admin { align-self: flex-end; background: #dcfce7; }
.cs-msg--system { align-self: center; background: #fef3c7; }
.cs-msg-head { display: flex; gap: 8px; align-items: baseline; font-size: 12px; margin-bottom: 4px; }
.cs-msg-body { white-space: pre-wrap; font-size: 13px; line-height: 1.6; }
</style>

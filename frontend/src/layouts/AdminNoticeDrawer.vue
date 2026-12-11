<script setup lang="ts">
/**
 * 后台协同消息（管理员 ↔ 管理员）
 *
 * 与前台「个人中心 → 系统消息」完全隔离：
 *  · 前台系统消息只发给个人 / 企业用户（审核结果、意向、法拍提醒等）
 *  · 后台待办（解封申请、注销申请、资产待审、锁定提醒）与管理员互发消息在这里
 *
 * 不做成独立菜单页的原因：这是"通知型"信息，铃铛 + 抽屉更符合心智，
 * 且带深链直接跳到待办所在页，不必先记"去哪一页处理"。
 */
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminNotices, markAdminNoticeRead, markAllAdminNoticesRead, clearAdminNoticesRead,
  sendAdminNotice, fetchAdminContacts, onMockDataChange,
  type AdminNoticeView, type AdminNoticeTarget, type AdminNoticeKind,
  type AdminContact, type AdminRole
} from '@/api'
import { useUserStore } from '@/stores/user'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: boolean): void }>()
const router = useRouter()
const userStore = useUserStore()

const items = ref<AdminNoticeView[]>([])
const filter = ref<'unread' | 'all'>('unread')
const loading = ref(false)
const composing = ref(false)
/** DIRECT = 指定接收人（一对一 / 多选），其余按层级广播 */
type SendMode = AdminNoticeTarget | 'DIRECT'
const form = ref<{ title: string; content: string; mode: SendMode; receiverIds: number[] }>({
  title: '', content: '', mode: 'DIRECT', receiverIds: []
})
/** 非空表示当前在「回复」某条消息；接收人由服务端按原消息发送人锁定 */
const replyTo = ref<number | null>(null)
/** 回复目标昵称，仅用于撰写区提示 */
const replyTargetName = ref('')
const contacts = ref<AdminContact[]>([])
const contactsLoading = ref(false)

const ROLE_LABEL: Record<AdminRole, string> = {
  SYSTEM: '系统管理员',
  SUPER: '超级管理员',
  ADMIN: '运营管理员'
}

/** 可选的接收人：排除自己（给自己发协同消息没有意义） */
const contactOptions = computed(() =>
  contacts.value.filter((c) => c.id !== userStore.user?.id)
)

const selectedNames = computed(() =>
  form.value.receiverIds
    .map((id) => contactOptions.value.find((c) => c.id === id)?.displayName)
    .filter(Boolean)
)

async function loadContacts() {
  if (contacts.value.length) return
  contactsLoading.value = true
  try {
    contacts.value = await fetchAdminContacts()
  } catch {
    contacts.value = []
  } finally {
    contactsLoading.value = false
  }
}

const KIND_META: Record<AdminNoticeKind, { label: string; color: string }> = {
  UNBAN: { label: '解封申请', color: '#d97706' },
  ASSET_REVIEW: { label: '资产待审', color: '#2563eb' },
  CANCEL: { label: '注销申请', color: '#dc2626' },
  LOCK: { label: '资产锁定', color: '#7c3aed' },
  CONSIGNMENT: { label: '个人委托', color: '#0891b2' },
  CS: { label: '客服咨询', color: '#059669' },
  SECURITY: { label: '安全与权限', color: '#b91c1c' },
  MANUAL: { label: '协同消息', color: '#0f766e' }
}

/**
 * 未知类型兜底。
 *
 * 后端将来新增 kind 而前端还没同步时，直接 `KIND_META[kind].color` 会抛
 * "Cannot read properties of undefined"，渲染中断会让整个后台布局卡住
 * （与操作日志页那次同类问题），所以类型展示一律走这个函数。
 */
function kindMeta(kind: AdminNoticeKind): { label: string; color: string } {
  return KIND_META[kind] ?? { label: '通知', color: '#64748b' }
}

const SEND_MODES: { value: SendMode; label: string }[] = [
  { value: 'ALL', label: '全部' },
  { value: 'SYSTEM', label: '系统管理员' },
  { value: 'SUPER', label: '超级管理员' },
  { value: 'ADMIN', label: '运营管理员' },
  { value: 'DIRECT', label: '指定人员' }
]

function resetCompose() {
  composing.value = false
  replyTo.value = null
  replyTargetName.value = ''
  form.value = { title: '', content: '', mode: 'DIRECT', receiverIds: [] }
}

function toggleCompose() {
  if (composing.value) { resetCompose(); return }
  replyTo.value = null
  replyTargetName.value = ''
  form.value = { title: '', content: '', mode: 'DIRECT', receiverIds: [] }
  composing.value = true
  void loadContacts()
}

/**
 * 回复某条协同消息：锁定接收人为原发送人，标题带 Re: 前缀，内容引用原文。
 * 只对「人发的、且不是自己发的」消息开放——系统通知没有发送人，自己也不回自己。
 */
function canReply(n: AdminNoticeView): boolean {
  return n.kind === 'MANUAL' && !!n.fromAccountId && n.fromAccountId !== userStore.user?.id
}

function startReply(n: AdminNoticeView) {
  replyTo.value = n.id
  replyTargetName.value = n.from
  form.value = {
    title: n.title.startsWith('Re:') ? n.title : `Re: ${n.title}`,
    content: `【回复 ${n.from}：${n.title}】\n${n.content}\n\n`,
    mode: 'DIRECT',
    receiverIds: n.fromAccountId ? [n.fromAccountId] : []
  }
  composing.value = true
  // 回复不重新拉取联系人列表；撰写区的接收人选择器在回复态下会禁用
}

const unread = computed(() => items.value.filter((n) => !n.read).length)
const readCount = computed(() => items.value.filter((n) => n.read).length)
const shown = computed(() =>
  filter.value === 'unread' ? items.value.filter((n) => !n.read) : items.value
)

async function load() {
  loading.value = true
  try {
    items.value = await fetchAdminNotices()
  } finally {
    loading.value = false
  }
}

watch(() => props.modelValue, (open) => { if (open) void load() })
// 任何写操作（新申请、已读、发消息）都会触发通知，列表与顶栏角标同步刷新
const stop = onMockDataChange(() => { if (props.modelValue) void load() })
onUnmounted(() => stop())

/** 点击整条消息即标记已读（不必再找按钮） */
async function onNoticeClick(n: AdminNoticeView) {
  if (n.read) return
  await markAdminNoticeRead(n.id)
  ElMessage.success('已标记为已读')
  await load()
}

async function markAll() {
  if (!unread.value) return
  await markAllAdminNoticesRead()
  await load()
}

/** 清空已读：只从自己列表隐藏，其他管理员未读的消息不受影响 */
async function clearRead() {
  if (!readCount.value) return
  try {
    await ElMessageBox.confirm(
      `将从你的列表中隐藏 ${readCount.value} 条已读消息，其他管理员的未读消息不受影响。`,
      '清空已读',
      { type: 'warning', confirmButtonText: '确认清空', cancelButtonText: '取消' }
    )
  } catch { return }
  const res = await clearAdminNoticesRead()
  ElMessage.success(`已清空 ${res?.count ?? 0} 条已读消息`)
  await load()
}

async function go(n: AdminNoticeView) {
  await markAdminNoticeRead(n.id)
  if (!n.link) { await load(); return }
  emit('update:modelValue', false)
  void router.push(n.link)
}

async function submit() {
  if (!form.value.title.trim() || !form.value.content.trim()) {
    ElMessage.warning('请填写标题与内容')
    return
  }
  if (!replyTo.value && form.value.mode === 'DIRECT' && !form.value.receiverIds.length) {
    ElMessage.warning('请选择接收人')
    return
  }
  const target: AdminNoticeTarget = form.value.mode === 'DIRECT' ? 'ALL' : form.value.mode
  try {
    await sendAdminNotice(
      form.value.title,
      form.value.content,
      target,
      form.value.mode === 'DIRECT' ? form.value.receiverIds : undefined,
      replyTo.value ?? undefined
    )
    ElMessage.success(replyTo.value ? `已回复 ${replyTargetName.value}` : '协同消息已发送')
    resetCompose()
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '发送失败')
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="后台协同消息"
    width="560px" align-center class="ap-modal"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="notice-head">
      <el-radio-group v-model="filter" size="small">
        <el-radio-button value="unread">未读 {{ unread }}</el-radio-button>
        <el-radio-button value="all">全部 {{ items.length }}</el-radio-button>
      </el-radio-group>
      <div class="head-actions">
        <el-button size="small" text :disabled="!unread" @click="markAll">全部已读</el-button>
        <el-button size="small" text :disabled="!readCount" @click="clearRead">清空已读</el-button>
        <el-button size="small" type="primary" plain @click="toggleCompose">
          {{ composing ? '取消' : '发消息' }}
        </el-button>
      </div>
    </div>

    <div class="read-hint">点击消息即可标记已读，不用再点按钮</div>

    <div v-if="composing" class="compose">
      <template v-if="replyTo">
        <div class="compose-label">回复 {{ replyTargetName }}（接收人已自动锁定，不可更改）</div>
      </template>
      <template v-else>
        <div class="compose-label">发送给</div>
        <el-radio-group v-model="form.mode" size="small" class="mode-group">
          <el-radio-button v-for="m in SEND_MODES" :key="m.value" :value="m.value">
            {{ m.label }}
          </el-radio-button>
        </el-radio-group>
      </template>

      <el-select
        v-if="!replyTo && form.mode === 'DIRECT'"
        v-model="form.receiverIds"
        multiple
        filterable
        collapse-tags
        collapse-tags-tooltip
        :loading="contactsLoading"
        placeholder="选择接收人（一对一选一个，可多选）"
        style="width: 100%"
      >
        <el-option
          v-for="c in contactOptions"
          :key="c.id"
          :label="`${c.displayName}（@${c.username} · ${ROLE_LABEL[c.adminRole]}）`"
          :value="c.id"
        />
      </el-select>
      <div v-if="replyTo" class="receiver-tip">
        仅 {{ replyTargetName }} 能看到这条回复
      </div>
      <div v-else-if="form.mode === 'DIRECT'" class="receiver-tip">
        <span v-if="selectedNames.length">仅 {{ selectedNames.join('、') }} 能看到这条消息</span>
        <span v-else>仅所选管理员可见，适合一对一沟通</span>
      </div>
      <div v-else class="receiver-tip">
        将发送给：{{ SEND_MODES.find((m) => m.value === form.mode)?.label }}（按层级广播）
      </div>

      <el-input v-model="form.title" maxlength="50" show-word-limit placeholder="标题，例如：请复核今日解封申请" />
      <el-input v-model="form.content" type="textarea" :rows="3" maxlength="200" show-word-limit placeholder="内容" />
      <el-button type="primary" size="small" @click="submit">{{ replyTo ? '发送回复' : '发送' }}</el-button>
    </div>

    <div v-loading="loading" class="notice-list">
      <div
        v-for="n in shown"
        :key="n.id"
        class="notice-item"
        :class="{ unread: !n.read }"
        @click="onNoticeClick(n)"
      >
        <div class="ni-top">
          <span class="ni-kind" :style="{ color: kindMeta(n.kind).color, borderColor: kindMeta(n.kind).color }">
            {{ kindMeta(n.kind).label }}
          </span>
          <span v-if="n.toAccountIds?.length" class="ni-direct">定向</span>
          <span v-if="!n.read" class="ni-dot" />
          <span class="ni-time">{{ n.createdAt }}</span>
        </div>
        <div class="ni-title">{{ n.title }}</div>
        <div class="ni-content">{{ n.content }}</div>
        <div class="ni-bottom">
          <span class="ni-from">来自 {{ n.from }}</span>
          <div>
            <el-button v-if="canReply(n)" size="small" text type="primary" @click.stop="startReply(n)">回复</el-button>
            <el-button v-if="n.link" size="small" text type="primary" @click.stop="go(n)">去处理</el-button>
            <span v-if="!n.read" class="ni-unread-tip">点击标为已读</span>
          </div>
        </div>
      </div>
      <el-empty v-if="!loading && !shown.length" :description="filter === 'unread' ? '没有未读的协同消息' : '暂无协同消息'" :image-size="80" />
    </div>
  </el-dialog>
</template>

<style scoped>
.notice-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.head-actions {
  display: flex;
  gap: 2px;
}

.scope-tip {
  margin-bottom: 12px;
}

.read-hint {
  margin: -4px 0 10px;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.ni-unread-tip {
  font-size: 11px;
  color: #b45309;
}

.compose {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  margin-bottom: 12px;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  background: #fafbfc;
}

.compose .el-button {
  align-self: flex-end;
}

.compose-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.mode-group {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 0;
}

.receiver-tip {
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.5;
}

.ni-direct {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 3px;
  background: #eef2ff;
  color: #4338ca;
  border: 1px solid #c7d2fe;
}

.notice-list {
  min-height: 160px;
}

.notice-item {
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  padding: 10px 12px;
  margin-bottom: 10px;
  background: #fff;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}

.notice-item:hover {
  border-color: #cbd5e1;
  background: #fafbfc;
}

.notice-item.unread {
  border-color: #fcd34d;
  background: #fffbeb;
}

.ni-top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.ni-kind {
  font-size: 11px;
  padding: 1px 6px;
  border: 1px solid;
  border-radius: 3px;
}

.ni-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #f59e0b;
}

.ni-time {
  margin-left: auto;
  font-size: 11px;
  color: #9ca3af;
}

.ni-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--ap-text);
  margin-bottom: 4px;
}

.ni-content {
  font-size: 12px;
  line-height: 1.6;
  color: var(--ap-text-secondary);
}

.ni-bottom {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 6px;
}

.ni-from {
  font-size: 11px;
  color: #9ca3af;
}
</style>

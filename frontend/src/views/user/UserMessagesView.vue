<script setup lang="ts">
/**
 * 系统消息：平台通知、意向进展、法拍提醒、企业审核结果
 */
import { ref, computed, inject, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import {
  fetchMyMessages, markMessageRead, markAllMessagesRead, deleteMessage, clearMyMessages,
  type MessageItem, type MessageType, onMockDataChange
} from '@/api'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const userStore = useUserStore()
const refresh = inject<() => void>('ucRefresh')

const loading = ref(true)
const list = ref<MessageItem[]>([])
const activeType = ref<'ALL' | MessageType>('ALL')

const MSG_META: Record<MessageType, { label: string; type: string }> = {
  SYSTEM: { label: '系统通知', type: 'info' },
  LEAD: { label: '意向进展', type: 'primary' },
  AUCTION: { label: '法拍提醒', type: 'danger' },
  ENTERPRISE: { label: '企业认证', type: 'warning' },
  IDENTITY: { label: '实名认证', type: 'success' }
}

const TYPES: { value: 'ALL' | MessageType; label: string }[] = [
  { value: 'ALL', label: '全部' },
  { value: 'LEAD', label: '意向进展' },
  { value: 'IDENTITY', label: '实名认证' },
  { value: 'ENTERPRISE', label: '企业认证' },
  { value: 'AUCTION', label: '法拍提醒' },
  { value: 'SYSTEM', label: '系统通知' }
]

const filtered = computed(() =>
  activeType.value === 'ALL' ? list.value : list.value.filter((m) => m.type === activeType.value)
)

const unreadCount = computed(() => list.value.filter((m) => !m.read).length)

async function load() {
  loading.value = true
  try {
    // 只取当前用户自己的消息（不同角色的消息互不可见）
    list.value = await fetchMyMessages(userStore.user?.id ?? 0)
  } finally {
    loading.value = false
  }
}

async function onOpen(m: MessageItem) {
  if (!m.read) {
    await markMessageRead(m.id)
    m.read = true
    refresh?.()
  }
  if (m.link) router.push(m.link)
}

async function onReadAll() {
  await markAllMessagesRead(userStore.user?.id ?? 0)
  ElMessage.success('已全部标记为已读')
  await load()
  refresh?.()
}

load()

/** 删除单条消息 */
async function onDelete(m: { id: number; title: string }) {
  try {
    await ElMessageBox.confirm('删除后该消息将不再显示，确认删除？', '删除消息', {
      type: 'warning',
      confirmButtonText: '确认删除'
    })
    await deleteMessage(m.id, userStore.user?.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

/** 清空已读消息 */
async function onClearRead() {
  try {
    const res = await ElMessageBox.confirm(
      '将清空所有已读消息，未读消息会保留。确认继续？',
      '清空已读',
      { type: 'warning', confirmButtonText: '确认清空' }
    )
    void res
    const r = await clearMyMessages(userStore.user?.id ?? 0, true)
    ElMessage.success('已清空 ' + r.count + ' 条已读消息')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
  }
}

// 跨标签页同步：别的标签页收藏/删意向/发站内信后，本页自动刷新
let stopMock: (() => void) | null = null
onMounted(() => {
  stopMock = onMockDataChange(() => { void load() })
})
onUnmounted(() => { stopMock?.() })
</script>

<template>
  <div class="messages">
    <div class="ap-card head">
      <div>
        <h2>
          系统消息
          <el-badge v-if="unreadCount" :value="unreadCount" class="badge" />
        </h2>
        <p>平台公告、意向进展、法拍提醒与企业审核结果都会在这里通知你</p>
      </div>
      <el-button :disabled="!unreadCount" @click="onReadAll">全部标记已读</el-button>
      <el-button @click="onClearRead">清空已读</el-button>
    </div>

    <div class="ap-card">
      <el-radio-group v-model="activeType" size="small" class="type-filter">
        <el-radio-button v-for="t in TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-radio-button>
      </el-radio-group>

      <div v-loading="loading" class="list">
        <div
          v-for="m in filtered"
          :key="m.id"
          class="item"
          :class="{ unread: !m.read }"
          @click="onOpen(m)"
        >
          <div class="dot" :class="{ on: !m.read }" />
          <div class="body">
            <div class="row">
              <el-tag size="small" :type="MSG_META[m.type].type as never" effect="plain">
                {{ MSG_META[m.type].label }}
              </el-tag>
              <b class="title">{{ m.title }}</b>
              <span class="time">{{ m.createdAt }}</span>
              <el-button
                text
                type="danger"
                size="small"
                class="del-btn"
                @click.stop="onDelete(m)"
              >删除</el-button>
            </div>
            <p class="content">{{ m.content }}</p>
            <div v-if="m.link" class="link">查看详情 →</div>
          </div>
        </div>
      </div>

      <EmptyState v-if="!loading && !filtered.length" title="暂无消息" icon="inbox" />
    </div>
  </div>
</template>

<style scoped>
.del-btn {
  margin-left: 8px;
}

.messages {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
}

.head h2 {
  margin: 0;
  font-size: 17px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.head p {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.badge {
  margin-left: 4px;
  margin-top: -6px;
}

.type-filter {
  margin-bottom: 16px;
}

.list {
  min-height: 100px;
}

.item {
  display: flex;
  gap: 12px;
  padding: 14px 12px;
  border-radius: var(--ap-radius);
  border-bottom: 1px dashed var(--ap-border);
  cursor: pointer;
  transition: background 0.15s;
}

.item:last-child {
  border-bottom: none;
}

.item:hover {
  background: var(--ap-bg);
}

.item.unread {
  background: #f8fafc;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: transparent;
  margin-top: 6px;
  flex-shrink: 0;
}

.dot.on {
  background: #dc2626;
}

.body {
  flex: 1;
  min-width: 0;
}

.row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.title {
  font-size: 14px;
}

.time {
  margin-left: auto;
  font-size: 12px;
  color: #9ca3af;
}

.content {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.8;
}

.link {
  margin-top: 8px;
  font-size: 12px;
  color: var(--ap-primary);
}
</style>

<script setup lang="ts">
/**
 * 浏览记录：最近看过的资产（按时间倒序，最多保留 30 条）
 */
import { ref, computed, inject, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { fetchMyHistory, clearHistory, PUBLISH_TYPE_LABELS, type HistoryItem, onMockDataChange
} from '@/api'
import { thumbOf } from '@/utils/media'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const refresh = inject<() => void>('ucRefresh')

const loading = ref(true)
const list = ref<HistoryItem[]>([])
const userStore = useUserStore()

/** 按日期分组：今天 / 昨天 / 更早 */
const grouped = computed(() => {
  const today = new Date()
  const dayKey = (s: string) => s.slice(0, 10)
  const todayKey = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`
  const yesterday = new Date(today.getTime() - 86400000)
  const yesterdayKey = `${yesterday.getFullYear()}-${String(yesterday.getMonth() + 1).padStart(2, '0')}-${String(yesterday.getDate()).padStart(2, '0')}`

  const groups: { label: string; items: HistoryItem[] }[] = [
    { label: '今天', items: [] },
    { label: '昨天', items: [] },
    { label: '更早', items: [] }
  ]
  for (const h of list.value) {
    const k = dayKey(h.viewedAt)
    if (k === todayKey) groups[0].items.push(h)
    else if (k === yesterdayKey) groups[1].items.push(h)
    else groups[2].items.push(h)
  }
  return groups.filter((g) => g.items.length > 0)
})

async function load() {
  loading.value = true
  try {
    list.value = await fetchMyHistory(userStore.user?.id)
  } finally {
    loading.value = false
  }
}

async function onClear() {
  await ElMessageBox.confirm('确定清空全部浏览记录吗？', '操作确认', { type: 'warning' })
  await clearHistory(userStore.user?.id)
  ElMessage.success('已清空')
  await load()
  refresh?.()
}

load()

// 跨标签页同步：别的标签页收藏/删意向/发站内信后，本页自动刷新
let stopMock: (() => void) | null = null
onMounted(() => {
  stopMock = onMockDataChange(() => { void load() })
})
onUnmounted(() => { stopMock?.() })
</script>

<template>
  <div class="history">
    <div class="ap-card head">
      <div>
        <h2>浏览记录</h2>
        <p>记录你最近查看过的资产，最多保留 30 条</p>
      </div>
      <el-button :disabled="!list.length" @click="onClear">清空记录</el-button>
    </div>

    <div v-loading="loading" class="groups">
      <div v-for="g in grouped" :key="g.label" class="ap-card group">
        <div class="group-title">{{ g.label }}</div>
        <div
          v-for="h in g.items"
          :key="h.listingId + h.viewedAt"
          class="item"
          @click="router.push(`/listings/${h.listingId}`)"
        >
          <img :src="thumbOf(h.coverUrl)" class="thumb" :alt="h.title" />
          <div class="info">
            <div class="title">{{ h.title }}</div>
            <div class="meta">
              <el-tag size="small" effect="plain">{{ PUBLISH_TYPE_LABELS[h.publishType] }}</el-tag>
              <span class="time">{{ h.viewedAt }}</span>
            </div>
          </div>
          <el-icon class="arrow"><ArrowRight /></el-icon>
        </div>
      </div>
    </div>

    <div v-if="!loading && !list.length" class="ap-card empty-card">
      <EmptyState title="还没有浏览记录" hint="浏览过的资产会按时间记录在这里">
        <el-button type="primary" @click="router.push('/listings')">去资产大厅看看</el-button>
      </EmptyState>
    </div>
  </div>
</template>

<style scoped>
.history {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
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

.groups {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 100px;
}

.group-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ap-text-secondary);
  margin-bottom: 8px;
  padding-left: 8px;
  border-left: 3px solid var(--ap-primary);
}

.item {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 8px;
  border-radius: var(--ap-radius);
  cursor: pointer;
  transition: background 0.15s;
}

.item:hover {
  background: var(--ap-bg);
}

.thumb {
  width: 92px;
  height: 62px;
  object-fit: cover;
  border-radius: var(--ap-radius);
  flex-shrink: 0;
  background: #eef2f7;
}

.info {
  min-width: 0;
  flex: 1;
}

.title {
  font-size: 14px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
}

.time {
  font-size: 12px;
  color: #9ca3af;
}

.arrow {
  color: #cbd5e1;
}
</style>

<script setup lang="ts">
/**
 * 我的关注：收藏的资产
 */
import { ref, inject, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchMyFavorites, toggleFavorite, type ListingVO, onMockDataChange
} from '@/api'
import { useUserStore } from '@/stores/user'
import ListingCard from '@/components/ListingCard.vue'
import EmptyState from '@/components/EmptyState.vue'

const userStore = useUserStore()

const router = useRouter()
const refresh = inject<() => void>('ucRefresh')

const loading = ref(true)
const list = ref<ListingVO[]>([])

async function load() {
  loading.value = true
  try {
    list.value = await fetchMyFavorites(userStore.user?.id)
  } finally {
    loading.value = false
  }
}

async function onRemove(item: ListingVO) {
  await toggleFavorite(item.id, userStore.user?.id)
  ElMessage.success('已取消关注')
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
  <div class="favorites">
    <div class="ap-card head">
      <div>
        <h2>我的关注</h2>
        <p>收藏的资产会在这里集中展示，方便随时对比与回访</p>
      </div>
      <span class="count">共 {{ list.length }} 个</span>
    </div>

    <div v-loading="loading" class="grid">
      <div v-for="item in list" :key="item.id" class="cell">
        <ListingCard :item="item" />
        <el-button class="remove" text type="danger" size="small" @click="onRemove(item)">
          取消关注
        </el-button>
      </div>
    </div>

    <div v-if="!loading && list.length === 0" class="ap-card empty-card">
      <EmptyState title="还没有关注的资产" hint="收藏感兴趣的资产，方便随时回来看">
        <el-button type="primary" @click="router.push('/listings')">去资产大厅看看</el-button>
      </EmptyState>
    </div>
  </div>
</template>

<style scoped>
.favorites {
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

.count {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
  min-height: 120px;
}

.cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.remove {
  align-self: flex-end;
}

@media (max-width: 1200px) {
  .grid {
    grid-template-columns: 1fr;
  }
}
</style>

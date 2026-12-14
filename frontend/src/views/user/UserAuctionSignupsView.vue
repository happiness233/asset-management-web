<script setup lang="ts">
/**
 * 我的法拍报名
 * 与「意向资产」分开：报名有资格审核状态、竞买号、保证金口径，
 * 不该混在普通购买/承租意向里。
 */
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchMyAuctionSignups, fetchAuctionSessions, cancelAuctionSignup, onMockDataChange,
  AUCTION_SIGNUP_LABELS,
  type AuctionSignup, type AuctionSessionView
} from '@/api'
import { useUserStore } from '@/stores/user'
import EmptyState from '@/components/EmptyState.vue'

const router = useRouter()
const userStore = useUserStore()
const loading = ref(true)
const rows = ref<AuctionSignup[]>([])
const sessions = ref<AuctionSessionView[]>([])

const sessionTitle = computed(() => {
  const map = new Map<number, string>()
  sessions.value.forEach((s) => map.set(s.id, s.title))
  return map
})

const STATUS_TYPE: Record<string, string> = {
  PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', CANCELED: 'info'
}

async function load() {
  loading.value = true
  try {
    const [mine, all] = await Promise.all([
      fetchMyAuctionSignups(userStore.user?.id),
      fetchAuctionSessions()
    ])
    rows.value = mine
    sessions.value = all
  } finally {
    loading.value = false
  }
}

/** 取消报名：二次确认后调用，成功后刷新列表 */
async function onCancel(raw: unknown) {
  const row = raw as AuctionSignup
  try {
    await ElMessageBox.confirm(
      `确认取消报名「${row.signupNo}」？取消后如需参拍，需在报名截止前重新报名。`,
      '取消报名',
      { type: 'warning', confirmButtonText: '确认取消', cancelButtonText: '再想想' }
    )
  } catch {
    return
  }
  try {
    await cancelAuctionSignup(row.id)
    ElMessage.success('已取消报名')
    await load()
  } catch {
    // 错误提示由请求拦截器统一处理（如"报名已截止，无法取消"）
  }
}

let stop: (() => void) | null = null
onMounted(() => {
  void load()
  stop = onMockDataChange(() => { void load() })
})
onUnmounted(() => { stop?.() })
</script>

<template>
  <div class="my-signups">
    <div class="ap-card head">
      <div>
        <h2 class="ap-page-title">我的法拍报名</h2>
        <p class="sub">保证金缴纳、竞价与成交结果以法院公告及裁定为准，平台不代收资金。</p>
      </div>
      <el-button type="primary" plain @click="router.push('/foreclosure')">去法拍专区</el-button>
    </div>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column prop="signupNo" label="报名编号" width="180" />
        <el-table-column label="拍卖场次" min-width="220">
          <template #default="{ row }">{{ sessionTitle.get(row.sessionId) || '—' }}</template>
        </el-table-column>
        <el-table-column label="审核状态" width="110" align="center">
          <template #default="{ row }">
            <el-tag :type="STATUS_TYPE[row.signupStatus] as never" size="small" effect="plain">
              {{ AUCTION_SIGNUP_LABELS[row.signupStatus as keyof typeof AUCTION_SIGNUP_LABELS] }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="竞买号" width="130">
          <template #default="{ row }">{{ row.bidderNo || '—' }}</template>
        </el-table-column>
        <el-table-column label="证件号" width="180">
          <template #default="{ row }">{{ row.idCardMasked || '—' }}</template>
        </el-table-column>
        <el-table-column prop="createdAt" label="报名时间" width="170" />
        <el-table-column label="审核备注" min-width="180">
          <template #default="{ row }">{{ row.reviewRemark || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.signupStatus === 'PENDING' || row.signupStatus === 'APPROVED'"
              type="danger" link size="small"
              @click="onCancel(row)"
            >取消报名</el-button>
            <span v-else>—</span>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
      <el-empty v-if="!loading && !rows.length" description="还没有法拍报名记录" :image-size="90">
        <el-button type="primary" @click="router.push('/foreclosure')">查看正在报名的场次</el-button>
      </el-empty>
    </div>
  </div>
</template>

<style scoped>
.my-signups {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}
</style>

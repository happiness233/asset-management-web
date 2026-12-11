<script setup lang="ts">
/**
 * 后台：法拍场次列表
 *
 * 列表只做"找场次"：卡片整卡点击进入详情，报名名单、录入结果、编辑、
 * 重新开拍、删除都在详情页，避免列表页同时铺场次与报名两张长表。
 */
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ListingPublishDialog from '@/components/ListingPublishDialog.vue'
import {
  fetchAuctionSessions, onMockDataChange,
  AUCTION_STATUS_LABELS,
  type AuctionSessionView
} from '@/api'
import { thumbOf } from '@/utils/media'
import { useReadOnly } from '@/utils/readonly'

const route = useRoute()
/** 账号级只读：能看场次与报名名单，不能新建场次 */
const ro = useReadOnly()
const router = useRouter()
const loading = ref(true)
const sessions = ref<AuctionSessionView[]>([])
const publishVisible = ref(false)

const STATUS_TYPE: Record<string, string> = {
  ANNOUNCED: 'info', SIGNUP_OPEN: 'danger', SIGNUP_CLOSED: 'warning',
  AUCTION_ONGOING: 'warning', ENDED: 'info'
}

const endingSoon = computed(() =>
  sessions.value.filter((s) => s.status === 'SIGNUP_OPEN' || s.status === 'SIGNUP_CLOSED').length
)

async function load() {
  loading.value = true
  try {
    sessions.value = await fetchAuctionSessions()
    // 兼容旧深链 ?session= / ?listing=：直接跳到对应场次详情
    const byQuery = Number(route.query.session)
    const byListing = Number(route.query.listing)
    const target = sessions.value.find((x) => x.id === byQuery)
      ?? sessions.value.find((x) => x.listingId === byListing)
    if (target) await router.replace(`/admin/auctions/${target.id}`)
  } finally {
    loading.value = false
  }
}

let stop: (() => void) | null = null
onMounted(() => {
  void load()
  stop = onMockDataChange(() => { void load() })
})
onUnmounted(() => { stop?.() })

function goDetail(s: AuctionSessionView) {
  void router.push(`/admin/auctions/${s.id}`)
}
</script>

<template>
  <div class="auction-admin">
    <div class="ap-card head ap-page-head">
      <div>
        <h2 class="ap-page-title">法拍场次与报名</h2>
        <p class="sub ap-page-sub">
          点击场次卡片进入详情，查看公告条款、报名名单并录入法院裁定结果。
        </p>
      </div>
      <div class="stats ap-head-right">
        <span><b>{{ sessions.length }}</b> 场次</span>
        <span><b>{{ endingSoon }}</b> 报名中/待开拍</span>
        <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="publishVisible = true">+ 新建法拍场次</el-button>
      </div>
    </div>

    <div class="ap-card">
      <div class="sec-head ap-section-head">
        <h3>拍卖场次</h3>
        <span class="cell-sub">整卡点击进入详情</span>
      </div>
      <div v-loading="loading" class="ap-grid">
        <article
          v-for="row in sessions"
          :key="row.id"
          class="ap-tile session is-clickable"
          :class="{ 'is-muted': row.status === 'ENDED' }"
          role="link"
          tabindex="0"
          @click="goDetail(row)"
          @keydown.enter="goDetail(row)"
        >
          <div class="ap-tile__cover">
            <img v-if="row.coverUrl" :src="thumbOf(row.coverUrl)" :alt="row.title" loading="lazy" />
            <span v-else class="ap-tile__cover-ph">拍</span>
          </div>
          <div class="ap-tile__head">
            <div class="ap-tile__tags">
              <el-tag :type="(STATUS_TYPE[row.status] || 'info') as never" size="small" effect="plain">
                {{ AUCTION_STATUS_LABELS[row.status as keyof typeof AUCTION_STATUS_LABELS] }}
              </el-tag>
              <span class="ap-tile__code">第 {{ row.round }} 轮</span>
            </div>
            <span v-if="row.signupCount" class="ap-tile__badge">{{ row.signupCount }} 人报名</span>
          </div>
          <h3 class="ap-tile__title" :title="row.title">{{ row.title }}</h3>
          <div class="ap-tile__meta">
            <div>{{ row.courtName }} · {{ row.caseNo }}</div>
            <div v-if="row.entrustNo || row.announcementSource">
              委托 {{ row.entrustNo || '—' }} · 公告来源 {{ row.announcementSource || '—' }}
            </div>
            <div>报名 {{ row.signupStart }} 至 {{ row.signupEnd }}</div>
            <div>开拍 {{ row.auctionTime }}</div>
          </div>
          <div class="ap-tile__stats">
            <div class="ap-tile__stat"><b>{{ row.startPrice }}</b><span>起拍价(万)</span></div>
            <div class="ap-tile__stat"><b>{{ row.deposit }}</b><span>保证金(万)</span></div>
            <div class="ap-tile__stat"><b>{{ row.signupCount }}</b><span>报名人数</span></div>
            <div class="ap-tile__stat" :class="row.result?.outcome === 'SOLD' ? 'is-ok' : ''">
              <b>{{ row.result ? (row.result.outcome === 'SOLD' ? row.result.dealPrice : row.result.outcome === 'UNSOLD' ? '流拍' : '撤回') : '—' }}</b>
              <span>裁定结果</span>
            </div>
          </div>
          <div class="ap-tile__foot session-foot">
            <span class="cell-sub">查看场次详情与报名名单</span>
            <span class="enter">查看详情 →</span>
          </div>
        </article>
        <el-empty v-if="!loading && !sessions.length" description="暂无法拍场次" :image-size="80" />
      </div>
    </div>

    <ListingPublishDialog
      v-model="publishVisible"
      fixed-publish-type="FORECLOSURE"
      :owner-account-id="1"
      :require-review="false"
      @saved="load"
    />
  </div>
</template>

<style scoped>
.auction-admin {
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

.stats {
  display: flex;
  gap: 18px;
  font-size: 13px;
  color: var(--ap-text-secondary);
  align-items: center;
}

.stats b {
  font-size: 20px;
  color: var(--ap-text);
  margin-right: 4px;
}

.sec-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  margin-bottom: 10px;
}

.sec-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.session.is-clickable {
  cursor: pointer;
  transition: box-shadow 0.15s, transform 0.15s;
}

.session.is-clickable:hover {
  transform: translateY(-2px);
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.1);
}

.session.is-clickable:focus-visible {
  outline: 2px solid var(--ap-primary);
  outline-offset: 2px;
}

.session-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.enter {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.session.is-clickable:hover .enter {
  color: var(--ap-primary);
}

.cell-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
}
</style>

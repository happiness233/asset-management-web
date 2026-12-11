<script setup lang="ts">
// 意向人数按线索实时统计（比计数器可靠）
import { leadCountOf } from '@/api'
/**
 * 资产卡片：列表页、首页推荐、相关推荐共用
 */
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import {
  formatPrice, unitPrice, CATEGORY_LABELS, type ListingVO
} from '@/types/domain'
import { assetRegionText, listingOwnerKind, LISTING_OWNER_LABELS } from '@/api'
import TypeTag from './TypeTag.vue'
import { thumbOf } from '@/utils/media'

const props = defineProps<{ item: ListingVO }>()
const router = useRouter()

const priceText = computed(() => formatPrice(props.item))
const unitText = computed(() => unitPrice(props.item))
const categoryText = computed(() => CATEGORY_LABELS[props.item.asset.category])
const regionText = computed(() => assetRegionText(props.item.asset))

/** 发布方：服务端下发 kind + 名称 */
const ownerKind = computed(() => listingOwnerKind(props.item))
const ownerKindLabel = computed(() => LISTING_OWNER_LABELS[ownerKind.value])
const ownerName = computed(() => {
  if (props.item.ownerName) return props.item.ownerName
  return ownerKind.value === 'PLATFORM' ? '平台运营'
    : ownerKind.value === 'CONSIGNMENT' ? '受托处置'
      : ownerKind.value === 'ENTERPRISE' ? '企业' : '个人'
})

/** 法拍：剩余天数提示 */
const daysLeft = computed(() => {
  if (props.item.publishType !== 'FORECLOSURE' || !props.item.signupEnd) return null
  const diff = new Date(props.item.signupEnd).getTime() - Date.now()
  return Math.max(0, Math.ceil(diff / 86400000))
})

function toDetail() {
  router.push(`/listings/${props.item.id}`)
}
</script>

<template>
  <div class="card" @click="toDetail">
    <div class="cover">
      <img :src="thumbOf(item.asset.coverUrl)" :alt="item.title" />
      <TypeTag class="cover-tag" :type="item.publishType" />
      <span v-if="item.isTop" class="top-flag">推荐</span>
      <span v-if="daysLeft !== null" class="countdown">距报名截止 {{ daysLeft }} 天</span>
    </div>

    <div class="body">
      <h3 class="title" :title="item.title">{{ item.title }}</h3>
      <div class="publisher" :class="'publisher--' + ownerKind.toLowerCase()" :title="ownerKindLabel">
        <span class="publisher-dot" />
        <span class="publisher-label">发布方</span>
        <span class="publisher-name">{{ ownerName }}</span>
      </div>
      <p class="summary">{{ item.summary }}</p>

      <div class="price-row">
        <span class="price">{{ priceText }}</span>
        <span v-if="unitText" class="unit">{{ unitText }}</span>
      </div>

      <div class="meta">
        <span class="meta-item">{{ categoryText }}</span>
        <template v-if="item.publishType !== 'FORECLOSURE'">
          <span class="dot">·</span>
          <span class="meta-item">{{ item.asset.area }} ㎡</span>
        </template>
        <span class="dot">·</span>
        <span class="meta-item">{{ regionText }}</span>
      </div>

      <div class="footer">
        <span class="addr" :title="item.asset.address">{{ item.asset.address }}</span>
        <span class="stats">{{ item.viewCount }} 次浏览</span>
        <span v-if="item.publishType !== 'FORECLOSURE'" class="stats lead">{{ leadCountOf(item.id) }} 人有意向</span>
        <span v-else class="stats lead">{{ item.courtName || '法院处置' }}</span>
        <el-tag v-if="item.publishType !== 'FORECLOSURE' && item.status === 'LOCKED'" type="warning" size="small" effect="dark">已锁定</el-tag>
        <el-tag v-else-if="item.publishType !== 'FORECLOSURE' && item.status === 'DEALT'" type="success" size="small" effect="dark">已成交</el-tag>
      </div>
    </div>
  </div>
</template>

<style scoped>
.card {
  background: #fff;
  border-radius: var(--ap-radius);
  overflow: hidden;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06);
  cursor: pointer;
  transition: transform 0.18s, box-shadow 0.18s;
  display: flex;
  flex-direction: column;
  height: 100%;
}

.card:hover {
  transform: translateY(-3px);
  box-shadow: 0 8px 20px rgba(29, 78, 216, 0.14);
}

.cover {
  position: relative;
  aspect-ratio: 16 / 10;
  overflow: hidden;
  background: #eef2f7;
}

.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.cover-tag {
  position: absolute;
  left: 10px;
  top: 10px;
}

.top-flag {
  position: absolute;
  right: 10px;
  top: 10px;
  background: rgba(217, 119, 6, 0.95);
  color: #fff;
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 3px;
}

.countdown {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  background: rgba(185, 28, 28, 0.9);
  color: #fff;
  font-size: 12px;
  padding: 5px 10px;
}

.body {
  padding: 14px 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex: 1;
}

.title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.5;
  height: 45px;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.summary {
  margin: 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
  height: 18px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

/* 发布方：圆点颜色区分主体类型，名称过长省略，不占额外高度 */
.publisher {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.publisher-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #1d4ed8;
  flex: 0 0 auto;
}

.publisher--enterprise .publisher-dot { background: #7c3aed; }
.publisher--consignment .publisher-dot { background: #0891b2; }
.publisher--user .publisher-dot { background: #64748b; }

.publisher-name {
  color: var(--ap-text-primary);
  font-weight: 500;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.price-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.price {
  color: #c2410c;
  font-size: 19px;
  font-weight: 700;
}

.unit {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.dot {
  color: #cbd5e1;
}

.footer {
  margin-top: auto;
  padding-top: 8px;
  border-top: 1px solid var(--ap-border);
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;
  color: #9ca3af;
}

.addr {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  max-width: 68%;
}

.stats {
  white-space: nowrap;
}
</style>

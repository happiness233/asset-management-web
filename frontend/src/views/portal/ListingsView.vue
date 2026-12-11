<script setup lang="ts">
/**
 * 资产大厅：三类业务分区 + 条件筛选 + 排序 + 分页
 * 筛选条件与 URL 查询参数双向同步，便于分享链接与前进后退
 */
import { ref, reactive, watch, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  fetchListings, CATEGORY_LABELS,
  type ListingVO, type PublishType, type AssetCategory
} from '@/api'
import ListingCard from '@/components/ListingCard.vue'
import RegionCascader from '@/components/RegionCascader.vue'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock } from '@/utils/features'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const list = ref<ListingVO[]>([])
const total = ref(0)

/**
 * 当前分区对应的功能码（v5.97）：
 * 「全部」→ 资产大厅、「出售」→ 出售、「招商」→ 招商。
 * 三者是兄弟开关：停某个分区只影响它自己，接口不会 423（父级才拦接口）。
 */
const viewFeature = computed(() => {
  if (query.publishType === 'SALE') return 'PORTAL_SALE'
  if (query.publishType === 'INVEST') return 'PORTAL_INVEST'
  return 'PORTAL_HALL'
})
const viewLock = computed(() => featureLock(viewFeature.value, { write: false }))

/** 筛选条件 */
const query = reactive({
  publishType: '' as PublishType | '',
  category: '' as AssetCategory | '',
  provinceCode: '' as string,
  cityCode: '' as string,
  districtCode: '' as string,
  keyword: '',
  priceMin: undefined as number | undefined,
  priceMax: undefined as number | undefined,
  sort: 'latest' as 'latest' | 'priceAsc' | 'priceDesc' | 'hot',
  page: 1,
  size: 9
})

/**
 * 资产大厅只放出售 / 招商。
 * 法拍（起拍价、保证金、报名资格）与普通处置是两套口径，混在一起会让用户
 * 把「起拍价」当成售价、把「报名」当成普通意向，因此统一收敛到「法拍专区」。
 */
const TABS = [
  { label: '全部', value: '' },
  { label: '出售', value: 'SALE' },
  { label: '招商', value: 'INVEST' }
]

/** 价格区间快捷选项：按发布形式给出不同区间 */
const priceRanges = computed(() => {
  if (query.publishType === 'INVEST') {
    return [
      { label: '不限', min: undefined, max: undefined },
      { label: '50 元/㎡/月以下', min: undefined, max: 50 },
      { label: '50-100 元/㎡/月', min: 50, max: 100 },
      { label: '100 元/㎡/月以上', min: 100, max: undefined }
    ]
  }
  return [
    { label: '不限', min: undefined, max: undefined },
    { label: '200 万以下', min: undefined, max: 200 },
    { label: '200-500 万', min: 200, max: 500 },
    { label: '500-1000 万', min: 500, max: 1000 },
    { label: '1000 万以上', min: 1000, max: undefined }
  ]
})

/** 从 URL 读取筛选条件 */
function syncFromUrl() {
  const q = route.query
  // 旧链接 ?publishType=FORECLOSURE 一律回到「全部」，法拍请看 /foreclosure
  query.publishType = q.publishType === 'FORECLOSURE'
    ? ''
    : (q.publishType as PublishType) || ''
  query.category = (q.category as AssetCategory) || ''
  query.provinceCode = (q.provinceCode as string) || ''
  query.cityCode = (q.cityCode as string) || ''
  query.districtCode = (q.districtCode as string) || ''
  query.keyword = (q.keyword as string) || ''
  query.priceMin = q.priceMin ? Number(q.priceMin) : undefined
  query.priceMax = q.priceMax ? Number(q.priceMax) : undefined
  query.sort = (q.sort as typeof query.sort) || 'latest'
  query.page = q.page ? Number(q.page) : 1
}

/** 把筛选条件写回 URL */
function pushUrl() {
  const q: Record<string, string> = {}
  if (query.publishType) q.publishType = query.publishType
  if (query.category) q.category = query.category
  if (query.provinceCode) q.provinceCode = query.provinceCode
  if (query.cityCode) q.cityCode = query.cityCode
  if (query.districtCode) q.districtCode = query.districtCode
  if (query.keyword) q.keyword = query.keyword
  if (query.priceMin !== undefined) q.priceMin = String(query.priceMin)
  if (query.priceMax !== undefined) q.priceMax = String(query.priceMax)
  if (query.sort !== 'latest') q.sort = query.sort
  if (query.page > 1) q.page = String(query.page)
  router.push({ path: '/listings', query: q })
}

async function load() {
  loading.value = true
  try {
    const res = await fetchListings({
      publishType: query.publishType || undefined,
      category: query.category || undefined,
      provinceCode: query.provinceCode || undefined,
      cityCode: query.cityCode || undefined,
      districtCode: query.districtCode || undefined,
      keyword: query.keyword || undefined,
      priceMin: query.priceMin,
      priceMax: query.priceMax,
      sort: query.sort,
      page: query.page,
      size: query.size
    })
    list.value = res.list
    total.value = res.total
  } finally {
    loading.value = false
  }
}

/** 切换 Tab：保留其他筛选条件，重置分页 */
function onTabChange() {
  query.page = 1
  pushUrl()
}

function onFilterChange() {
  query.page = 1
  pushUrl()
}

/** 三级地区变化：选到哪一级就按哪一级筛 */
function onRegionChange(v: { province?: string; city?: string; district?: string }) {
  query.provinceCode = v.province || ''
  query.cityCode = v.city || ''
  query.districtCode = v.district || ''
  onFilterChange()
}

function onReset() {
  query.publishType = ''
  query.category = ''
  query.provinceCode = ''
  query.cityCode = ''
  query.districtCode = ''
  query.keyword = ''
  query.priceMin = undefined
  query.priceMax = undefined
  query.sort = 'latest'
  query.page = 1
  pushUrl()
}

function onPageChange(p: number) {
  query.page = p
  pushUrl()
}

watch(() => route.query, () => {
  if (route.path !== '/listings') return
  syncFromUrl()
  load()
})

onMounted(() => {
  syncFromUrl()
  load()
})

/** 当前分区提示语 */
const tabHint = computed(() => {
  switch (query.publishType) {
    case 'SALE': return '以下为正在挂牌出售的资产，点击「我有意向」可提交购买意向'
    case 'INVEST': return '以下为正在招商的资产（招租 / 合作经营），可提交承租或合作意向'
    default: return '汇集出售与招商资产；司法拍卖请看「法拍专区」，两套流程分开办理'
  }
})
</script>

<template>
  <div class="ap-container listings">
    <!-- 分区 Tab -->
    <div class="tabs">
      <span
        v-for="t in TABS"
        :key="t.value"
        class="tab"
        :class="{ active: query.publishType === t.value }"
        @click="query.publishType = t.value as PublishType | ''; onTabChange()"
      >{{ t.label }}</span>
      <span class="hint">{{ tabHint }}</span>
    </div>

    <!-- 该分区被停用时，先说清楚，别让用户对着空列表猜 -->
    <FeatureBanner :feature="viewFeature" />

    <!-- 筛选区 -->
    <div class="ap-card filter">
      <div class="filter-row">
        <label>资产类型</label>
        <el-select v-model="query.category" placeholder="全部类型" clearable style="width: 150px" @change="onFilterChange">
          <el-option v-for="(label, code) in CATEGORY_LABELS" :key="code" :label="label" :value="code" />
        </el-select>

        <label>所在地区</label>
        <div class="region-filter">
          <RegionCascader
            :model-value="{ province: query.provinceCode, city: query.cityCode, district: query.districtCode }"
            depth="district"
            :show-all-levels="false"
            placeholder="全部地区"
            @change="onRegionChange"
          />
        </div>

        <label>价格</label>
        <el-select
          :model-value="`${query.priceMin ?? ''}-${query.priceMax ?? ''}`"
          style="width: 180px"
          @change="(v: string) => {
            const [min, max] = v.split('-')
            query.priceMin = min ? Number(min) : undefined
            query.priceMax = max ? Number(max) : undefined
            onFilterChange()
          }"
        >
          <el-option
            v-for="r in priceRanges"
            :key="r.label"
            :label="r.label"
            :value="`${r.min ?? ''}-${r.max ?? ''}`"
          />
        </el-select>

        <label>关键词</label>
        <el-input
          v-model="query.keyword"
          placeholder="名称 / 编号 / 地址"
          clearable
          style="width: 200px"
          @keyup.enter="onFilterChange"
          @clear="onFilterChange"
        />

        <el-button type="primary" @click="onFilterChange">筛选</el-button>
        <el-button @click="onReset">重置</el-button>
      </div>
    </div>

    <!-- 结果工具条 -->
    <div class="toolbar">
      <span class="result">共 <b>{{ total }}</b> 条资产</span>
      <el-radio-group v-model="query.sort" size="small" @change="onFilterChange">
        <el-radio-button value="latest">最新发布</el-radio-button>
        <el-radio-button value="hot">最多浏览</el-radio-button>
        <el-radio-button value="priceAsc">价格从低到高</el-radio-button>
        <el-radio-button value="priceDesc">价格从高到低</el-radio-button>
      </el-radio-group>
    </div>

    <!-- 列表 -->
    <div v-loading="loading" class="grid">
      <ListingCard v-for="item in list" :key="item.id" :item="item" />
    </div>

    <el-empty
      v-if="!loading && list.length === 0"
      :description="viewLock.state === 'OFF'
        ? `该分区暂停展示${viewLock.reason ? '：' + viewLock.reason : ''}，可切换其它分区`
        : '没有符合条件的资产，试试调整筛选条件'"
    />

    <!-- 分页 -->
    <div v-if="total > query.size" class="pager">
      <el-pagination
        background
        layout="prev, pager, next, total"
        :total="total"
        :page-size="query.size"
        :current-page="query.page"
        @current-change="onPageChange"
      />
    </div>
  </div>
</template>

<style scoped>
.listings {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.tabs {
  display: flex;
  align-items: center;
  gap: 8px;
  background: #fff;
  border-radius: var(--ap-radius);
  padding: 6px 16px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06);
}

.tab {
  padding: 10px 18px;
  cursor: pointer;
  font-size: 15px;
  color: var(--ap-text-secondary);
  border-bottom: 2px solid transparent;
}

.tab.active {
  color: var(--ap-primary);
  font-weight: 600;
  border-bottom-color: var(--ap-primary);
}

.hint {
  margin-left: auto;
  font-size: 12px;
  color: #9ca3af;
}

.filter-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-row label {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.result {
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.result b {
  color: #c2410c;
  font-size: 15px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
  min-height: 240px;
}

.pager {
  display: flex;
  justify-content: center;
  padding: 8px 0 16px;
}

@media (max-width: 1100px) {
  .grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

@media (max-width: 700px) {
  .grid {
    grid-template-columns: 1fr;
  }
  .hint {
    display: none;
  }
}
</style>

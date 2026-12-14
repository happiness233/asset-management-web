<script setup lang="ts">
/**
 * 系统管理 → 区划数据
 *
 * 库里的区划数据要由系统管理员把 GB/T 2260
 * 全量表整批导入。服务端「先全量校验、再一次事务写入」，导一半这种事不会发生；
 * REPLACE 模式只停用旧码、不物理删除，历史资产上的旧区划代码仍可追溯。
 */
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  fetchRegionStats, importRegions, REGION_CSV_TEMPLATE,
  type RegionStats, type RegionImportResult
} from '@/api'
import { useUserStore } from '@/stores/user'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'

const userStore = useUserStore()
const emptyStats: RegionStats = {
  total: 0, enabled: 0, provinces: 0, cities: 0, districts: 0, merged: 0
}

const stats = ref<RegionStats>({ ...emptyStats })
const loading = ref(true)
const mode = ref<'MERGE' | 'REPLACE'>('MERGE')
const uploading = ref(false)
const result = ref<RegionImportResult | null>(null)
const errorText = ref('')
const pickedName = ref('')
let picked: File | null = null

async function load() {
  loading.value = true
  try {
    stats.value = await fetchRegionStats()
  } catch (e) {
    ElMessage.error((e as Error).message || '加载区划统计失败')
  } finally {
    loading.value = false
  }
}

function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  picked = input.files?.[0] || null
  pickedName.value = picked?.name || ''
  result.value = null
  errorText.value = ''
}

function downloadTemplate() {
  const blob = new Blob([REGION_CSV_TEMPLATE], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'region-import-template.csv'
  a.click()
  URL.revokeObjectURL(url)
}

async function submit() {
  if (!picked) {
    ElMessage.warning('请先选择 CSV 文件')
    return
  }
  if (!userStore.isSystemAdmin) {
    ElMessage.error('只有系统管理员可以导入区划数据')
    return
  }
  uploading.value = true
  errorText.value = ''
  result.value = null
  try {
    result.value = await importRegions(picked, mode.value)
    ElMessage.success(`导入完成：${result.value.total} 行`)
    await load()
  } catch (e) {
    errorText.value = (e as Error).message || '导入失败'
    ElMessage.error(errorText.value)
  } finally {
    uploading.value = false
  }
}

const columns = [
  { name: 'code', required: '是', desc: '6 位国标区划代码，主键；重复会整批拒绝' },
  { name: 'parent_code', required: '市/区县必填', desc: '上级代码；省级留空，其它级必须指向存在的上级' },
  { name: 'level', required: '是', desc: '1 省 / 2 市州 / 3 区县' },
  { name: 'name', required: '是', desc: '区划全称，如「杭州市西湖区」' },
  { name: 'short_name', required: '否', desc: '简称，可留空' },
  { name: 'pinyin', required: '否', desc: '拼音或首字母，供搜索使用' },
  { name: 'sort_no', required: '否', desc: '同级排序，默认 0' },
  { name: 'enabled', required: '否', desc: '1/true 启用，0/false 停用；留空按启用' },
  { name: 'merged_to', required: '否', desc: '撤并后指向的新 6 位码；记录保留不删除' }
]

onMounted(load)
</script>

<template>
  <div class="admin-regions">
    <PageHeader
      title="区划数据"
      desc="国标 GB/T 2260 行政区划（省 / 市州 / 区县）。当前库内已是全量数据，正式环境请导入全量表；导入后前台筛选器与发布表单刷新即可生效。"
    >
      <template #actions>
        <el-button @click="downloadTemplate">下载 CSV 模板</el-button>
      </template>
    </PageHeader>

    <div v-loading="loading" class="ap-card stat-card">
      <div class="stat"><b>{{ stats.total }}</b><span>总记录</span></div>
      <div class="stat"><b>{{ stats.enabled }}</b><span>启用中</span></div>
      <div class="stat"><b>{{ stats.provinces }}</b><span>省级</span></div>
      <div class="stat"><b>{{ stats.cities }}</b><span>市级</span></div>
      <div class="stat"><b>{{ stats.districts }}</b><span>区县级</span></div>
      <div class="stat"><b>{{ stats.merged }}</b><span>已撤并</span></div>
    </div>

    <div class="ap-card import-card">
      <h3>导入国标全量表</h3>
      <el-alert
        type="info" :closable="false" show-icon
        title="先全量校验，再一次事务写入"
        description="任何一行格式错误都会整批拒绝并回滚，不会导到一半。code 必须是 6 位数字；省级 parent_code 留空，市/区县必须指向存在的上级；merged_to 指向撤并后的新码。UTF-8 与 GBK 都支持。"
        style="margin-bottom: 16px"
      />

      <el-radio-group v-model="mode" class="mode-group">
        <el-radio-button value="MERGE">MERGE 增量更新</el-radio-button>
        <el-radio-button value="REPLACE">REPLACE 全量刷新</el-radio-button>
      </el-radio-group>
      <p class="cell-sub mode-tip">
        {{ mode === 'MERGE'
          ? '只更新文件里出现的区划，其余记录保持不变；适合补录个别新增 / 更名。'
          : '文件里没有的旧码会被停用（不会删除），历史资产引用的旧区划代码仍可追溯；适合整表换版。' }}
      </p>

      <div class="upload-row">
        <input type="file" accept=".csv,text/csv" @change="onFileChange" />
        <span v-if="pickedName" class="cell-sub">{{ pickedName }}</span>
        <el-button
          type="primary" :loading="uploading"
          :disabled="!userStore.isSystemAdmin"
          @click="submit"
        >开始导入</el-button>
      </div>
      <p v-if="!userStore.isSystemAdmin" class="cell-sub warn">
        当前账号不是系统管理员，只能查看统计，无法导入。
      </p>

      <el-alert
        v-if="errorText" type="error" :closable="false" show-icon
        title="导入被拒绝（数据未改动）" :description="errorText"
        style="margin-top: 14px"
      />
      <div v-if="result" class="result ap-card">
        <h4>导入结果（{{ result.mode }}）</h4>
        <div class="result-grid">
          <span>解析行数 <b>{{ result.total }}</b></span>
          <span>新增 <b>{{ result.inserted }}</b></span>
          <span>更新 <b>{{ result.updated }}</b></span>
          <span>停用 <b>{{ result.disabled }}</b></span>
          <span>省级 <b>{{ result.provinces }}</b></span>
          <span>市级 <b>{{ result.cities }}</b></span>
          <span>区县级 <b>{{ result.districts }}</b></span>
        </div>
      </div>
    </div>

    <div class="ap-card format-card">
      <h3>CSV 列说明</h3>
      <el-table :data="columns" size="small" class="ap-table">
        <el-table-column prop="name" label="列名" width="150" />
        <el-table-column prop="required" label="必填" width="80" />
        <el-table-column prop="desc" label="说明" />
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
    </div>
  </div>
</template>



<style scoped>
.stat-card,
.import-card,
.format-card {
  padding: 16px;
  margin-bottom: 14px;
}

.stat-card {
  display: flex;
  flex-wrap: wrap;
  gap: 28px;
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 74px;
}

.stat b {
  font-size: 22px;
  line-height: 1.1;
}

.stat span,
.mode-tip,
.warn {
  color: var(--el-text-color-secondary, #64748b);
  font-size: 12px;
}

h3 {
  margin: 0 0 12px;
  font-size: 15px;
}

h4 {
  margin: 0 0 10px;
  font-size: 14px;
}

.mode-group {
  margin-bottom: 8px;
}

.mode-tip {
  margin: 0 0 14px;
}

.upload-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.result {
  margin-top: 14px;
  background: var(--el-fill-color-blank, #fff);
}

.result-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 24px;
  font-size: 13px;
}

.result-grid b {
  color: var(--el-color-primary, #2563eb);
}
</style>

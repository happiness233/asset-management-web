<script setup lang="ts">
/**
 * 三级行政区划选择器（省 - 市/州 - 区县）
 *
 * 设计要点：
 *   · 数据来自 `fetchRegionTree()`（对应后端 GET /api/regions/tree），一次性加载并缓存
 *   · 支持 `depth` 限制可选层级：录入资产要三级，列表筛选通常只到市
 *   · 叶子节点（无下级）允许直接选中，例如「东莞市」「济源市」这类不设区的地级市
 *   · 对外只暴露三个 code，展示用 regionPath 由父组件或本组件 emit 一起给出
 *
 * 用法：
 *   <RegionCascader v-model="codes" depth="district" @change="onRegionChange" />
 *   codes = { province: '330000', city: '330100', district: '330106' }
 */
import { ref, computed, watch, onMounted } from 'vue'
import { fetchRegionTree, type RegionNode } from '@/api'

interface RegionCodes {
  province?: string
  city?: string
  district?: string
}

const props = withDefaults(
  defineProps<{
    /** 三个层级的代码 */
    modelValue?: RegionCodes
    /** 可选到哪一级：city=只到市（筛选常用），district=到区县（录入用） */
    depth?: 'city' | 'district'
    placeholder?: string
    size?: 'large' | 'default' | 'small'
    clearable?: boolean
    disabled?: boolean
    /**
     * 是否显示完整路径
     * true：浙江省 / 杭州市 / 西湖区（录入场景更清晰）
     * false：只显示末级「西湖区」（筛选栏空间有限时用）
     */
    showAllLevels?: boolean
  }>(),
  {
    modelValue: () => ({}),
    depth: 'district',
    placeholder: '省 / 市 / 区县',
    size: 'default',
    clearable: true,
    disabled: false,
    showAllLevels: true
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: RegionCodes): void
  (e: 'change', v: RegionCodes & { path: string; names: string[] }): void
}>()

const tree = ref<RegionNode[]>([])
const loading = ref(true)

/** el-cascader 的绑定值：代码数组 */
const cascaderValue = ref<string[]>([])

/** 代码集合 → 名称数组 */
function namesOf(codes: string[]): string[] {
  const out: string[] = []
  let list = tree.value
  for (const code of codes) {
    const node = list.find((n) => n.code === code)
    if (!node) break
    out.push(node.name)
    list = node.children || []
  }
  return out
}

/** 外部值变化 → 回填级联选择器 */
function applyFromProps() {
  const v = props.modelValue
  const next = [v?.province, v?.city, v?.district].filter(Boolean) as string[]
  // 避免重复触发
  if (next.join(',') !== cascaderValue.value.join(',')) {
    cascaderValue.value = next
  }
}

watch(() => props.modelValue, applyFromProps, { immediate: true, deep: true })

onMounted(async () => {
  tree.value = await fetchRegionTree()
  loading.value = false
  // 数据晚于 props 到达时，需要再回填一次，否则默认值解析不出名称
  applyFromProps()
})

/**
 * 级联选择器配置
 * - depth=city 时，市级也允许作为叶子选中（不再要求必须选到区县）
 * - 无下级的节点（东莞、济源等）天然可选
 */
const cascaderProps = computed(() => ({
  value: 'code',
  label: 'name',
  children: 'children',
  // depth=city：只允许选到第 2 级；有下级但想提前结束的用 checkStrictly
  checkStrictly: props.depth === 'district',
  emitPath: true,
  lazy: false
}))

/** 清理「市辖区」这类占位层，展示更自然 */
function tidyNames(names: string[]): string[] {
  return names.filter((n) => n !== '市辖区' && n !== '省直辖县级行政区划')
}

function onCascaderChange(val: unknown) {
  const codes = (Array.isArray(val) ? val : []) as string[]
  cascaderValue.value = codes
  const next: RegionCodes = {
    province: codes[0],
    city: codes[1],
    district: codes[2]
  }
  emit('update:modelValue', next)
  emit('change', {
    ...next,
    path: tidyNames(namesOf(codes)).join(' / '),
    names: tidyNames(namesOf(codes))
  })
}

/** 用于外部展示：当前选中的文案 */
const displayText = computed(() => {
  const codes = cascaderValue.value
  return tidyNames(namesOf(codes)).join(' / ')
})

defineExpose({ displayText })
</script>

<template>
  <el-cascader
    v-model="cascaderValue"
    :options="tree"
    :props="cascaderProps"
    :placeholder="placeholder"
    :size="size"
    :clearable="clearable"
    :disabled="disabled || loading"
    :show-all-levels="showAllLevels"
    separator=" / "
    filterable
    class="region-cascader"
    @change="onCascaderChange"
  />
</template>

<style scoped>
.region-cascader {
  width: 100%;
}
</style>

<script setup lang="ts">
/**
 * 统一筛选栏：统一「查询（primary）+ 重置（default）」按钮的顺序、样式与间距。
 * 各页自己的筛选项放在默认 slot；导出/刷新/批量操作等放 #extra slot，排在重置之后。
 *
 * 用法：
 * <FilterBar @search="onSearch" @reset="onReset">
 *   <el-input ... /> <el-select ... />
 *   <template #extra><el-button @click="onExport">导出</el-button></template>
 * </FilterBar>
 */
defineProps<{ embedded?: boolean }>()
defineEmits<{ search: []; reset: [] }>()
</script>

<template>
  <div class="filter-bar" :class="{ embedded, 'ap-card': !embedded, 'ap-filter-card': !embedded }">
    <div class="fb-fields"><slot /></div>
    <div class="fb-actions">
      <el-button type="primary" @click="$emit('search')">查询</el-button>
      <el-button @click="$emit('reset')">重置</el-button>
      <slot name="extra" />
    </div>
  </div>
</template>

<style scoped>
.filter-bar {
  display: flex; align-items: center; gap: 12px; flex-wrap: wrap;
}
.filter-bar.embedded { background: transparent; border: none; box-shadow: none; padding: 0 0 12px; }
.fb-fields { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; flex: 1 1 auto; }
.fb-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-left: auto; }
@media (max-width: 768px) {
  .fb-actions { margin-left: 0; }
}
</style>

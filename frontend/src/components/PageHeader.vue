<script setup lang="ts">
/**
 * 后台统一页头（方案 A：紧凑页头）
 *
 * 统一四件事：面包屑、标题+描述、统计胶囊、操作按钮区。
 * 5 个后台页面（审核 / 线索 / 客服 / 资产 / 法拍）全部套用此组件，
 * 不再各自手写标题区——避免样式漂移。
 *
 * 统计是只读胶囊；线索管理那种「可点击筛选」的统计卡片属于业务区，
 * 放在本组件下方单独渲染，不塞进胶囊（保留交互）。
 */
withDefaults(defineProps<{
  title: string
  desc?: string
  /** 统计胶囊：label 在前、value 高亮在后 */
  stats?: { label: string; value: string | number }[]
}>(), {
  desc: '',
  stats: () => []
})
</script>

<template>
  <div class="page-header ap-page-head">
    <div class="ph-main">
      <div class="ph-crumb">资产处置平台 / <b>{{ title }}</b></div>
      <h2 class="ap-page-title">{{ title }}</h2>
      <p v-if="desc" class="ap-page-sub">{{ desc }}</p>
    </div>
    <div class="ph-side">
      <div v-if="stats.length" class="ph-stats">
        <span v-for="s in stats" :key="s.label" class="ph-pill">
          <b>{{ s.value }}</b> {{ s.label }}
        </span>
      </div>
      <div class="ph-actions ap-head-right">
        <slot name="actions" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.page-header { align-items: flex-start; }
.ph-main { min-width: 0; }
.ph-crumb { font-size: 12px; color: var(--ap-text-secondary); margin-bottom: 6px; }
.ph-crumb b { color: var(--ap-text); font-weight: 500; }
.ph-side { display: flex; flex-direction: column; align-items: flex-end; gap: 8px; flex-wrap: wrap; }
.ph-stats { display: flex; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
.ph-pill {
  display: inline-flex; align-items: center; gap: 4px;
  font-size: 12px; padding: 4px 10px; border-radius: 20px;
  background: var(--ap-bg); color: var(--ap-text-secondary); white-space: nowrap;
}
.ph-pill b { color: var(--ap-text); font-weight: 600; }
.ph-actions { justify-content: flex-end; }
@media (max-width: 768px) {
  .ph-side { align-items: flex-start; }
  .ph-stats, .ph-actions { justify-content: flex-start; }
}
</style>

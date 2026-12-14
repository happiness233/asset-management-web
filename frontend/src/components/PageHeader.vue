<script setup lang="ts">
/**
 * 后台统一页头（方案 A：紧凑页头）
 *
 * 所有后台页面套用此组件，统一标题 + 描述 + 统计胶囊 + 操作按钮区的排版与样式。
 * 面包屑由 AdminLayout 顶部栏全局提供，这里不再重复渲染。
 *
 * 视觉：浅色卡片底 + 左侧蓝色强调条，让每页头部成为一眼可辨的统一模块。
 * 统计是只读胶囊；线索管理那种「可点击筛选」的统计卡片属于业务区，
 * 放在本组件下方单独渲染，不塞进胶囊（保留交互）。
 */
withDefaults(defineProps<{
  title: string
  desc?: string
  /** 统计胶囊：label 在前、value 高亮在后 */
  stats?: { label: string; value: string | number }[]
  /** 嵌在 ap-card 内时不重复画边框/阴影 */
  embedded?: boolean
}>(), {
  desc: '',
  stats: () => [],
  embedded: false
})
</script>

<template>
  <div class="page-header" :class="{ embedded }">
    <span class="ph-accent" aria-hidden="true" />
    <div class="ph-main">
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
.page-header {
  position: relative;
  display: flex;
  justify-content: space-between;
  align-items: center;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  padding: 14px 18px 14px 22px;
  background: #fff;
  border: 1px solid var(--ap-border);
  border-left: none;
  border-radius: var(--ap-radius-lg, 10px);
  box-shadow: var(--ap-shadow-card, 0 1px 3px rgba(0,0,0,.04));
}
.page-header.embedded {
  background: transparent;
  border: none;
  box-shadow: none;
  padding: 0 0 14px 12px;
}
.ph-accent {
  position: absolute;
  left: 0; top: 0; bottom: 0;
  width: 4px;
  border-radius: var(--ap-radius-lg, 10px) 0 0 var(--ap-radius-lg, 10px);
  background: var(--ap-primary, #1d4ed8);
}
.ph-main { min-width: 0; flex: 1 1 320px; }
.ph-main .ap-page-title { margin: 0; }
.ph-side { display: flex; flex-direction: column; align-items: flex-end; gap: 8px; flex-wrap: wrap; }
.ph-stats { display: flex; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
.ph-pill {
  display: inline-flex; align-items: center; gap: 4px;
  font-size: 12px; padding: 4px 10px; border-radius: 20px;
  background: #eff6ff; color: var(--ap-primary, #1d4ed8); white-space: nowrap;
}
.ph-pill b { font-weight: 700; }
.ph-actions { justify-content: flex-end; }
@media (max-width: 768px) {
  .ph-side { align-items: flex-start; }
  .ph-stats, .ph-actions { justify-content: flex-start; }
}
</style>

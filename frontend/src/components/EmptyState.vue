<script setup lang="ts">
/**
 * 统一空状态：列表无数据时展示，替代各页散落的 el-empty。
 * 视觉与 PageHeader 同一套：浅底、蓝灰图标、主文案 + 可选副文案 + 可选操作按钮。
 */
withDefaults(defineProps<{
  title?: string
  hint?: string
  /** 图标：inbox 收件箱 / search 搜索 / doc 文档 */
  icon?: 'inbox' | 'search' | 'doc'
  compact?: boolean
}>(), {
  title: '暂无数据',
  hint: '',
  icon: 'inbox',
  compact: false
})
</script>

<template>
  <div class="empty-state" :class="{ compact }">
    <div class="es-icon" aria-hidden="true">
      <svg v-if="icon === 'inbox'" viewBox="0 0 48 48" fill="none">
        <path d="M8 28l6-16h20l6 16v8H8v-8z" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/>
        <path d="M8 28h10l3 5h6l3-5h10" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/>
      </svg>
      <svg v-else-if="icon === 'search'" viewBox="0 0 48 48" fill="none">
        <circle cx="21" cy="21" r="12" stroke="currentColor" stroke-width="2"/>
        <path d="M30 30l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
      </svg>
      <svg v-else viewBox="0 0 48 48" fill="none">
        <rect x="10" y="7" width="28" height="34" rx="3" stroke="currentColor" stroke-width="2"/>
        <path d="M17 17h14M17 24h14M17 31h9" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
      </svg>
    </div>
    <div class="es-title">{{ title }}</div>
    <div v-if="hint" class="es-hint">{{ hint }}</div>
    <div v-if="$slots.default" class="es-action"><slot /></div>
  </div>
</template>

<style scoped>
.empty-state {
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  width: 100%; padding: 42px 20px; text-align: center; gap: 6px;
}
.empty-state.compact { padding: 24px 16px; }
.es-icon {
  width: 56px; height: 56px; border-radius: 50%;
  display: flex; align-items: center; justify-content: center;
  background: #eff6ff; color: var(--ap-primary, #1d4ed8);
  margin-bottom: 6px;
}
.compact .es-icon { width: 40px; height: 40px; }
.es-icon svg { width: 30px; height: 30px; }
.compact .es-icon svg { width: 22px; height: 22px; }
.es-title { font-size: 14px; font-weight: 500; color: var(--ap-text); }
.es-hint { font-size: 12px; color: var(--ap-text-secondary); line-height: 1.6; }
.es-action { margin-top: 10px; }
</style>

<script setup lang="ts">
/**
 * 统一状态标签：集中 el-tag 的外观规范（尺寸、圆角、描边风格），
 * 颜色语义由各业务域的映射函数传入 type（各页状态域不同，映射表仍留在业务侧）。
 *
 * 用法：<StatusTag :type="statusType(row.status)" effect="plain">{{ statusLabel(row.status) }}</StatusTag>
 */
withDefaults(defineProps<{
  /** el-tag 语义色：success / warning / danger / info / primary */
  type?: string
  effect?: 'dark' | 'light' | 'plain'
  size?: 'large' | 'default' | 'small'
}>(), {
  type: 'info',
  effect: 'plain',
  size: 'small'
})
</script>

<template>
  <el-tag
    :type="(type || 'info') as never"
    :effect="effect"
    :size="size"
    class="status-tag"
  ><slot /></el-tag>
</template>

<style scoped>
.status-tag {
  border-radius: 6px;
  font-weight: 500;
  letter-spacing: 0.01em;
}
</style>

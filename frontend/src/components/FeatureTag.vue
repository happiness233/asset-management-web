<!--
  只读标记（v5.105）

  功能处于**只读**时，入口右侧挂一个「维护中」小标签：
  告诉用户"还能进、但不是全部能用"，而不是让它看起来和正常状态一样。

  只在只读时显示——停用的功能入口是**直接隐藏**的，不需要标签；
  用 `isFeatureReadonly` 而不是 `state !== 'ON'`，就是为了避免把停用也标出来。
-->
<template>
  <span v-if="visible" class="feature-tag">维护中</span>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { isFeatureReadonly } from '@/utils/features'

const props = defineProps<{ code?: string }>()

const visible = computed(() => !!props.code && isFeatureReadonly(props.code))
</script>

<style scoped>
.feature-tag {
  display: inline-block;
  flex: 0 0 auto;
  margin-left: 6px;
  padding: 0 5px;
  font-size: 10px;
  line-height: 15px;
  font-weight: 400;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 3px;
  vertical-align: 1px;
  white-space: nowrap;
}
</style>

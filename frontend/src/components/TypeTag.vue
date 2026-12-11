<script setup lang="ts">
/**
 * 发布形式标签：出售 / 招商 / 法拍
 */
import { PUBLISH_TYPE_LABELS, type PublishType } from '@/types/domain'

const props = withDefaults(
  defineProps<{
    type: PublishType
    size?: 'small' | 'default' | 'large'
  }>(),
  { size: 'default' }
)

const CLASS_MAP: Record<PublishType, string> = {
  SALE: 'ap-tag--sale',
  INVEST: 'ap-tag--invest',
  FORECLOSURE: 'ap-tag--foreclosure'
}
</script>

<template>
  <span class="ap-tag" :class="[CLASS_MAP[props.type], `is-${props.size}`]">
    {{ PUBLISH_TYPE_LABELS[props.type] }}
  </span>
</template>

<style scoped>
.ap-tag.is-small {
  padding: 1px 6px;
  font-size: 11px;
  line-height: 16px;
}
.ap-tag.is-default {
  padding: 2px 8px;
  font-size: 12px;
  line-height: 18px;
}
.ap-tag.is-large {
  padding: 4px 12px;
  font-size: 14px;
  line-height: 22px;
}
</style>

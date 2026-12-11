<!--
  功能开关横幅（v5.94）

  放在模块级页面顶部：功能被停用或只读时，进去第一眼就知道"为什么点不了"，
  不用等点了按钮才看到 423。

  为什么用横幅而不是 tooltip：Element Plus 的 disabled 按钮不触发 mouseenter，
  tooltip 包上去弹不出来；横幅是常驻的，移动端也看得见。

  配色（v5.105）：只读与停用**统一用 warning 一档**。
  早先只读用 info（灰蓝）太淡，用户常常看不见还以为能用；
  两种状态靠文案区分即可，不必靠两种颜色。
-->
<template>
  <el-alert
    v-if="lock.state !== 'ON'"
    type="warning"
    :closable="false"
    show-icon
    class="feature-banner"
    :title="lock.bannerTip"
  />
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { featureLock } from '@/utils/features'

const props = defineProps<{ feature: string }>()

// write=false 只影响「是否锁定」，横幅只看状态，所以这里传什么都不影响展示
const lock = computed(() => featureLock(props.feature, { write: false }))
</script>

<style scoped>
.feature-banner {
  margin-bottom: 14px;
}

/* 默认的橙字在浅黄底上仍然偏淡，加深一档并加粗半级 */
.feature-banner :deep(.el-alert__title) {
  font-size: 13px;
  font-weight: 500;
  color: #92400e;
}

.feature-banner :deep(.el-alert__icon) {
  color: #b45309;
}
</style>

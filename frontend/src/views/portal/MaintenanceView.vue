<script setup lang="ts">
/**
 * 功能维护页（v5.87）
 *
 * 由路由守卫在功能被停用时跳进来，参数带 feature 码。
 * 文案统一「该功能升级维护中」，具体原因由后台填写，原样展示——
 * 运营不写原因时退回通用文案，不要露出空白。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { featureNotice, loadFeatures, FEATURE_LABELS } from '@/utils/features'

const route = useRoute()
const router = useRouter()
const featureCode = computed(() => String(route.query.feature || ''))
const name = computed(() => FEATURE_LABELS[featureCode.value] || '该功能')
const reason = ref('')
const eta = ref('')

onMounted(async () => {
  await loadFeatures(true)
  const notice = featureNotice(featureCode.value)
  reason.value = notice?.reason || ''
  eta.value = notice?.eta || ''
})

function reload() {
  window.location.reload()
}
</script>

<template>
  <div class="maintenance ap-card">
    <div class="mt-icon">!</div>
    <h2 class="mt-title">该功能升级维护中</h2>
    <p class="mt-sub">
      {{ reason ? `${name}暂时无法使用，具体原因见下方说明。` : `${name}正在迭代，恢复后可继续使用。` }}
    </p>

    <div v-if="reason" class="mt-box">
      <span class="mt-label">说明</span>
      <span class="mt-text">{{ reason }}</span>
    </div>
    <div v-if="eta" class="mt-box">
      <span class="mt-label">预计恢复</span>
      <span class="mt-text">{{ eta }}</span>
    </div>

    <div class="mt-actions">
      <el-button type="primary" @click="router.push('/')">返回首页</el-button>
      <el-button @click="reload">刷新试试</el-button>
    </div>
  </div>
</template>

<style scoped>
.maintenance {
  max-width: 560px;
  margin: 64px auto;
  padding: 32px 36px 28px;
  text-align: center;
}

.mt-icon {
  width: 44px;
  height: 44px;
  margin: 0 auto 14px;
  border-radius: 50%;
  background: #fff7ed;
  color: #c2410c;
  font-size: 22px;
  font-weight: 600;
  line-height: 44px;
}

.mt-title {
  margin: 0 0 8px;
  font-size: 18px;
  font-weight: 600;
}

.mt-sub {
  margin: 0 0 18px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.mt-box {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  text-align: left;
  padding: 10px 12px;
  margin-bottom: 10px;
  border: 1px solid var(--ap-border);
  border-radius: 8px;
  background: #fafbfc;
  font-size: 13px;
  line-height: 1.6;
}

.mt-label {
  flex: 0 0 64px;
  color: var(--ap-text-secondary);
}

.mt-text {
  flex: 1;
  color: var(--ap-text-primary);
}

.mt-actions {
  margin-top: 18px;
  display: flex;
  gap: 10px;
  justify-content: center;
}
</style>

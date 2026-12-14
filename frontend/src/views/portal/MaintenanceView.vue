<script setup lang="ts">
/**
 * 站点 / 功能维护页（v5.87，v5.111 改全屏渐变视觉）
 *
 * 两种进入方式：
 *   1. 全站维护：SITE_MAINTENANCE 开启，路由守卫带到这里（无 feature 参数）；
 *   2. 功能维护：某功能停用，路由守卫带 ?feature=功能码 进来。
 * 原因与预计恢复由后台填写，原样展示；SYSTEM 管理员可穿透进后台关开关。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { fetchMaintenance } from '@/api'
import { featureNotice, loadFeatures, FEATURE_LABELS } from '@/utils/features'

const route = useRoute()
const featureCode = computed(() => String(route.query.feature || ''))
const isSiteWide = computed(() => !featureCode.value)
const name = computed(() => FEATURE_LABELS[featureCode.value] || '该功能')
const reason = ref('')
const eta = ref('')

onMounted(async () => {
  if (isSiteWide.value) {
    // 全站维护：走专用接口读原因（portalFeatures 是"非ON"语义，不下发维护开关）
    try {
      const d = await fetchMaintenance()
      reason.value = d?.reason || ''
      eta.value = d?.eta ? String(d.eta) : ''
    } catch { /* 读不到就用通用文案 */ }
  } else {
    await loadFeatures(true)
    const notice = featureNotice(featureCode.value)
    reason.value = notice?.reason || ''
    eta.value = notice?.eta || ''
  }
})

function reload() {
  window.location.reload()
}
</script>

<template>
  <div class="maint">
    <div class="maint-top">
      <div class="logo"><span class="m">资</span>资产处置平台</div>
      <span class="en">SERVICE MAINTENANCE</span>
    </div>

    <div class="maint-body">
      <div class="gear" aria-hidden="true">
        <svg viewBox="0 0 48 48" fill="none">
          <circle cx="24" cy="24" r="8" stroke="currentColor" stroke-width="2"/>
          <path d="M24 6v6M24 36v6M6 24h6M36 24h6M11 11l4 4M33 33l4 4M37 11l-4 4M15 33l-4 4"
                stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
        </svg>
      </div>
      <h1 class="title">{{ isSiteWide ? '系统升级维护中' : `${name}升级维护中` }}</h1>
      <p class="sub">
        为提供更稳定的服务，平台正在进行系统维护，期间暂时无法访问。<br>
        感谢您的耐心等待，我们将尽快恢复。
      </p>
      <div v-if="eta" class="eta">预计恢复时间：{{ eta }}</div>
      <div v-if="reason" class="reason">{{ reason }}</div>
      <button class="refresh" @click="reload">刷新页面</button>
    </div>
  </div>
</template>

<style scoped>
.maint {
  position: fixed; inset: 0; z-index: 9999;
  background: linear-gradient(135deg, #1e3a8a 0%, #1d4ed8 55%, #3b82f6 100%);
  color: #fff; display: flex; flex-direction: column; overflow: auto;
}
.maint-top {
  display: flex; align-items: center; justify-content: space-between;
  padding: 22px 28px;
}
.logo { display: flex; align-items: center; gap: 8px; font-weight: 700; font-size: 15px; }
.logo .m {
  width: 26px; height: 26px; border-radius: 6px; background: rgba(255,255,255,.2);
  display: grid; place-items: center; font-size: 14px;
}
.en { font-size: 12px; opacity: .7; letter-spacing: 1px; }
.maint-body {
  flex: 1; display: flex; flex-direction: column;
  align-items: center; justify-content: center; text-align: center;
  padding: 30px 24px 60px;
}
.gear {
  width: 76px; height: 76px; border: 2px solid rgba(255,255,255,.5);
  border-radius: 50%; display: grid; place-items: center; margin-bottom: 22px;
}
.gear svg { width: 40px; height: 40px; }
.title { font-size: 28px; font-weight: 700; letter-spacing: 1px; margin: 0 0 12px; }
.sub { font-size: 14px; opacity: .88; line-height: 1.9; margin: 0 0 18px; }
.eta {
  font-size: 13px; background: rgba(255,255,255,.14);
  padding: 8px 22px; border-radius: 20px; margin-bottom: 12px;
}
.reason {
  font-size: 13px; opacity: .85; max-width: 560px; line-height: 1.7; margin-bottom: 22px;
}
.refresh {
  background: #fff; color: #1d4ed8; border: none; cursor: pointer;
  padding: 11px 28px; border-radius: 8px; font-size: 14px; font-weight: 600;
}
.refresh:hover { background: #eff6ff; }
@media (max-width: 640px) {
  .title { font-size: 22px; }
  .sub { font-size: 13px; }
}
</style>

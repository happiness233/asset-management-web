<script setup lang="ts">
/**
 * 站点 / 功能维护页（v5.87，v5.111 改全屏渐变视觉）
 *
 * 两种进入方式：
 *   1. 全站维护：SITE_MAINTENANCE 开启，路由守卫带到这里（无 feature 参数）；
 *   2. 功能维护：某功能停用，路由守卫带 ?feature=功能码 进来。
 * 原因与预计恢复由后台填写，原样展示；SYSTEM 管理员可穿透进后台关开关。
 */
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchMaintenance } from '@/api'
import { featureNotice, loadFeatures, FEATURE_LABELS } from '@/utils/features'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const featureCode = computed(() => String(route.query.feature || ''))
const isSiteWide = computed(() => !featureCode.value)
const name = computed(() => FEATURE_LABELS[featureCode.value] || '该功能')
const reason = ref('')
const eta = ref('')

/** 读取维护原因/时间；返回"是否仍在维护中"。恢复时由调用方决定跳转。 */
async function refreshNotice(): Promise<boolean> {
  if (isSiteWide.value) {
    // 全站维护：走专用接口读原因（portalFeatures 是"非ON"语义，不下发维护开关）
    try {
      const d = await fetchMaintenance()
      reason.value = d?.reason || ''
      eta.value = d?.eta ? String(d.eta) : ''
      return !!d?.enabled
    } catch { return true /* 读不到就当仍在维护，别误跳 */ }
  }
  await loadFeatures(true)
  const notice = featureNotice(featureCode.value)
  reason.value = notice?.reason || ''
  eta.value = notice?.eta || ''
  return !!notice /* notice 存在 = 功能仍停用/只读 */
}

/** 维护已结束：回首页（带 feature 参数的功能维护也一并回） */
function leaveMaintenance() {
  ElMessage.success('维护已结束，已为你返回首页')
  router.replace('/')
}

onMounted(async () => {
  await refreshNotice()
  // 维护页本身被路由守卫放行（否则死循环），所以必须自己轮询：
  // 维护结束后若只 reload 当前 /maintenance，会永远停在维护页。
  maintenanceTimer = window.setInterval(async () => {
    if (document.hidden || adminVisible.value) return
    const still = await refreshNotice()
    if (!still) {
      if (maintenanceTimer !== undefined) window.clearInterval(maintenanceTimer)
      leaveMaintenance()
    }
  }, 15_000)
})

let maintenanceTimer: number | undefined
onUnmounted(() => {
  if (maintenanceTimer !== undefined) window.clearInterval(maintenanceTimer)
})

/** 手动刷新：先查维护态，结束则回首页，否则刷新原因/时间 */
async function reload() {
  const still = await refreshNotice()
  if (!still) leaveMaintenance()
}

// 系统管理员登录：维护期间进后台关开关。只走 /auth/login（服务端在维护态放行登录 + 仅 SYSTEM 通过），
// 与登录页的「管理员应急恢复」（重置密码）是两码事。
const adminVisible = ref(false)
const adminLoading = ref(false)
const adminForm = ref({ username: '', password: '' })

async function onAdminLogin() {
  if (!adminForm.value.username.trim() || !adminForm.value.password) {
    ElMessage.warning('请输入管理员账号与密码')
    return
  }
  adminLoading.value = true
  try {
    const res = await userStore.login(adminForm.value.username, adminForm.value.password)
    if (res.user.adminRole !== 'SYSTEM') {
      ElMessage.error('该入口仅供系统管理员（SYSTEM）使用')
      await userStore.logout()
      return
    }
    adminVisible.value = false
    ElMessage.success(`欢迎回来，${res.user.nickname}`)
    router.push('/admin/admins')
  } catch (e) {
    ElMessage.error((e as Error).message || '管理员登录失败')
  } finally {
    adminLoading.value = false
  }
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

    <!-- 右下角：系统管理员入口（维护期间进后台关开关） -->
    <button class="admin-corner" @click="adminVisible = true">管理员登录</button>

    <el-dialog v-model="adminVisible" title="系统管理员登录" width="440px" align-center class="ap-modal">
      <el-alert type="info" :closable="false" class="admin-tip">
        <template #title>仅系统管理员（SYSTEM）可用；用于站点维护期间进入后台调整开关。</template>
      </el-alert>
      <el-form label-width="88px" @keyup.enter="onAdminLogin">
        <el-form-item label="管理员账号">
          <el-input v-model="adminForm.username" placeholder="SYSTEM 管理员登录账号" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="adminForm.password" type="password" show-password placeholder="请输入密码" autocomplete="current-password" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="adminVisible = false">取消</el-button>
        <el-button type="primary" :loading="adminLoading" @click="onAdminLogin">登录</el-button>
      </template>
    </el-dialog>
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
.admin-corner {
  position: fixed; right: 24px; bottom: 24px; z-index: 10000;
  border: 1px solid rgba(255,255,255,.55); border-radius: 20px;
  background: rgba(255,255,255,.12); color: #fff; cursor: pointer;
  padding: 8px 18px; font-size: 12px; backdrop-filter: blur(4px);
}
.admin-corner:hover { background: rgba(255,255,255,.22); }
.admin-tip { margin-bottom: 16px; }
@media (max-width: 640px) {
  .title { font-size: 22px; }
  .sub { font-size: 13px; }
}
</style>

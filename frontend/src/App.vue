<script setup lang="ts">
/**
 * 根组件：承载路由出口 + 登录态保鲜
 *
 * 为什么在这里做：
 *   后台在**另一个标签页**审核通过（实名 / 企业资质）后，本标签页内存里的
 *   user 仍是旧值，会出现「已经认证通过，点『我有意向』却提示请先完成认证」。
 *   这里统一在三个时机拉一次最新资料：
 *     ① 切换路由时（用户操作前拿到最新状态）
 *     ② 本页写操作完成后（数据变更通知）
 *     ③ 窗口重新获得焦点（从后台窗口切回来）
 */
import { onMounted, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { useUserStore } from '@/stores/user'
import {
  onMockDataChange, dispatchAuctionReminders, expireLocks, hydrateMyState, hydrateRegions,
  getSecurityPolicy
} from '@/api'
import { startIdleGuard } from '@/utils/idle-guard'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

let offMock: (() => void) | null = null
let stopIdleGuard: (() => void) | null = null

/**
 * 密码轮换到期提示。
 *
 * 服务端在密码过期后只放行读操作（写操作 403），所以必须第一时间告诉用户，
 * 否则他会以为后台坏了。改用 watch user：登录、刷新资料、跨标签页同步都会走到。
 */
let pwdWarnedFor: number | null = null
watch(
  () => [userStore.user?.id, userStore.user?.passwordExpired] as const,
  ([id, expired]) => {
    if (!expired) {
      pwdWarnedFor = null
      return
    }
    if (!id || pwdWarnedFor === id) return
    pwdWarnedFor = id
    const where = userStore.isAdmin ? '「系统管理 → 管理员 → 修改密码」' : '「个人中心 → 修改密码」'
    ElMessageBox.alert(
      `你的登录密码已超过有效期，修改之前所有写操作都会被拒绝（浏览不受影响）。请前往 ${where} 完成修改。`,
      '密码已过期',
      { type: 'warning', confirmButtonText: '去修改密码' }
    )
      .then(() => router.push(userStore.isAdmin ? '/admin/admins' : '/my/profile'))
      .catch(() => { /* 关闭弹窗不做跳转 */ })
  },
  { immediate: true }
)

/** 静默刷新，失败不打扰用户 */
function refresh() {
  if (!userStore.isLogin) return
  void userStore.refreshProfile()
  // 真实模式：拉一次个人中心状态快照，供收藏/提醒/意向人数等同步读函数使用
  void hydrateMyState()
  // 法拍开拍提醒：进入应用/切页时补推到期提醒（内部按 user+listing+开拍时间去重）
  if (userStore.user?.id) dispatchAuctionReminders(userStore.user.id)
  // 抢先锁定的资产超过 24 小时自动释放
  expireLocks()
}

// ① 路由变化
watch(() => route.fullPath, refresh)

// ② 跨标签页数据变化 + ③ 窗口重新获得焦点
// ④ 本地存储告警：容量不足或写入失败时明确提示，避免"看起来保存了其实没存"
onMounted(() => {
  // 真实模式：把服务端行政区划灌进本地缓存（同步函数照旧可用，组件零改动）
  void hydrateRegions()
  refresh()
  offMock = onMockDataChange(refresh)
  window.addEventListener('focus', refresh)

  // 管理员空闲超时：到期前 1 分钟提醒，到点自动登出（权威判定在服务端）
  stopIdleGuard = startIdleGuard({
    getMinutes: () => getSecurityPolicy().idleMinutes,
    isActive: () => userStore.isLogin && userStore.isAdmin,
    onTimeout: () => {
      ElMessage.warning('长时间未操作，已退出登录')
      userStore.logout()
      router.push('/login')
    }
  })
})

onUnmounted(() => {
  offMock?.()
  stopIdleGuard?.()
  window.removeEventListener('focus', refresh)
})
</script>

<template>
  <!-- 语言包与全局配置在这里给：不再 app.use(ElementPlus)，组件是按需引入的 -->
  <el-config-provider :locale="zhCn" :z-index="3000">
    <router-view />
  </el-config-provider>
</template>

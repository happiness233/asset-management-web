import { ElMessage } from 'element-plus'

/**
 * 前端空闲超时提示（与服务端 `SessionGuard` 配套）。
 *
 * 权威判定在服务端：内存记录每个管理员最近一次请求时间，超过
 * `sys_security_policy.idle_minutes` 就直接返回 401。这里只做两件服务端做不到的事：
 *   1. **到期前 1 分钟提醒**——否则用户正填着表单被无声踢下线，输入全丢；
 *   2. **到期主动登出跳登录页**——省掉一次必然失败的请求，也避免用户在错误页面里继续操作。
 *
 * 只在登录态下计时；未登录、策略配 0（关闭）、非管理员都不生效。
 */

const ACTIVITY_EVENTS = ['mousedown', 'keydown', 'scroll', 'touchstart', 'visibilitychange'] as const

export interface IdleGuardOptions {
  /** 当前策略的空闲分钟数；<=0 表示不启用 */
  getMinutes: () => number
  /** 是否应该计时（已登录 + 管理员） */
  isActive: () => boolean
  /** 到期回调：清登录态并跳登录页 */
  onTimeout: () => void
}

export function startIdleGuard(options: IdleGuardOptions): () => void {
  let lastActive = Date.now()
  let warned = false

  const markActive = () => {
    lastActive = Date.now()
    warned = false
  }

  const timer = window.setInterval(() => {
    const minutes = options.getMinutes()
    if (!options.isActive() || minutes <= 0) {
      // 不计时的场景也要推进时间戳：刚登录时不该继承上一位用户的空闲时长
      markActive()
      return
    }
    const limitMs = minutes * 60_000
    const idleMs = Date.now() - lastActive
    if (idleMs >= limitMs) {
      markActive()
      options.onTimeout()
      return
    }
    // 提前 1 分钟提醒一次。策略本身就小于 1 分钟时（测试配置）不提醒，直接到点
    if (!warned && limitMs > 60_000 && limitMs - idleMs <= 60_000) {
      warned = true
      ElMessage.warning(
        `已 ${Math.floor(idleMs / 60_000)} 分钟未操作，` +
        `${Math.ceil((limitMs - idleMs) / 60_000)} 分钟后将自动退出登录`
      )
    }
  }, 15_000)

  ACTIVITY_EVENTS.forEach((event) => window.addEventListener(event, markActive, true))
  return () => {
    window.clearInterval(timer)
    ACTIVITY_EVENTS.forEach((event) => window.removeEventListener(event, markActive, true))
  }
}

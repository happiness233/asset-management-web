/**
 * 登录态快照（v5.110：token 迁至 httpOnly Cookie）
 *
 * 凭证(token)由服务端写入 httpOnly Cookie，浏览器自动携带，JS 读不到也存不到——
 * 这是防 XSS 窃取的关键。本文件只管「用户资料快照」，它不含凭证，仅用于：
 *   · 页面渲染昵称/角色（同步读取，无需等 /me）；
 *   · 判断「本浏览器是否有登录会话」（有快照即视为已登录，最终以 /me 为准）。
 *
 * 快照改存 localStorage（同源标签页共享）：配合 Cookie 的全局共享，
 * 新开标签页 / 刷新 / 重开浏览器都能自动恢复登录态。代价是不再支持
 * 「一个标签页普通用户、另一个标签页管理员」——Cookie 本身也无法按标签页隔离。
 */

import { resetMyState } from '@/utils/my-state'

const TOKEN_KEY = 'asset_platform_token'
const USER_KEY = 'asset_platform_user'

/**
 * 旧版本把 token 存 sessionStorage/localStorage、user 存 sessionStorage。
 * 迁移时一次性清掉，并把 user 快照搬到 localStorage，避免混淆。
 */
export function clearLegacyAuth(): void {
  try {
    localStorage.removeItem(TOKEN_KEY)
    sessionStorage.removeItem(TOKEN_KEY)
  } catch {
    /* 忽略：隐私模式等场景可能不可用 */
  }
  try {
    const legacy = sessionStorage.getItem(USER_KEY)
    if (legacy) {
      if (!localStorage.getItem(USER_KEY)) localStorage.setItem(USER_KEY, legacy)
      sessionStorage.removeItem(USER_KEY)
    }
  } catch {
    /* 忽略 */
  }
}

export function getStoredUser<T = unknown>(): T | null {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? (JSON.parse(raw) as T) : null
  } catch {
    return null
  }
}

export function setStoredUser(user: unknown): void {
  try {
    localStorage.setItem(USER_KEY, JSON.stringify(user))
  } catch {
    /* 忽略 */
  }
}

export function clearStoredUser(): void {
  try {
    localStorage.removeItem(USER_KEY)
  } catch {
    /* 忽略 */
  }
}

/** 清空登录快照；Cookie 由 /logout 接口单独清除 */
export function clearAuth(): void {
  clearStoredUser()
  // 个人中心状态快照是按账号缓存的，退出/401 时必须一起清掉，
  // 否则下一个人登录会短暂看到上一个人的收藏与提醒状态
  resetMyState()
}

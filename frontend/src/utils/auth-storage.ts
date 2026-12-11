/**
 * 登录态存储
 *
 * ⚠️ 用 sessionStorage 而**不是** localStorage，原因：
 *   localStorage 是「同源所有标签页共享」的，后登录的一方会覆盖前者 ——
 *   于是「一个标签页用普通用户、另一个标签页用管理员」根本做不到，
 *   一刷新就互相顶号（被重定向到对方的首页），只能反复登录。
 *
 *   sessionStorage 按**标签页**隔离：
 *     · 同一标签页内刷新、前进后退 → 登录态保留（体验不变）
 *     · 另开标签页 → 各自独立，可以同时是用户 / 企业 / 管理员
 *     · 关闭标签页 → 该标签页的登录态自动清除（不会留下"幽灵登录"）
 *
 * 注意：
 *   · 少量业务快照（安全策略、收藏 ID）仍在 localStorage，跨标签页共享
 *   · 浏览器「复制标签页」会连 sessionStorage 一起复制（正好方便开两个同角色窗口）
 *   · 接入真实后端后，token 通常放 httpOnly Cookie 或内存 + refresh token，
 *     同样建议按标签页维度（Cookie 无法按标签页隔离，需后端支持多会话）
 */

import { resetMyState } from '@/utils/my-state'

const TOKEN_KEY = 'asset_platform_token'
const USER_KEY = 'asset_platform_user'

/** 旧版本把登录态写在 localStorage，首次加载时清理，避免与新的按标签页登录态混淆 */
export function clearLegacyAuth(): void {
  try {
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
  } catch {
    /* 忽略：隐私模式等场景可能不可用 */
  }
}

export function getToken(): string | null {
  try {
    return sessionStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function setToken(token: string): void {
  try {
    sessionStorage.setItem(TOKEN_KEY, token)
  } catch {
    /* 忽略 */
  }
}

export function clearToken(): void {
  try {
    sessionStorage.removeItem(TOKEN_KEY)
  } catch {
    /* 忽略 */
  }
}

export function getStoredUser<T = unknown>(): T | null {
  try {
    const raw = sessionStorage.getItem(USER_KEY)
    return raw ? (JSON.parse(raw) as T) : null
  } catch {
    return null
  }
}

export function setStoredUser(user: unknown): void {
  try {
    sessionStorage.setItem(USER_KEY, JSON.stringify(user))
  } catch {
    /* 忽略 */
  }
}

export function clearStoredUser(): void {
  try {
    sessionStorage.removeItem(USER_KEY)
  } catch {
    /* 忽略 */
  }
}

/** 清空本标签页的登录态 */
export function clearAuth(): void {
  clearToken()
  clearStoredUser()
  // 个人中心状态快照是按账号缓存的，退出/401 时必须一起清掉，
  // 否则下一个人登录会短暂看到上一个人的收藏与提醒状态
  resetMyState()
}

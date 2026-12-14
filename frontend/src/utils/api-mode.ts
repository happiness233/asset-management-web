/**
 * 接口层基础设施（v5.103：已移除 mock 双模式）
 *
 * 只保留两项仍在使用的能力：
 *   - API_BASE_URL：SSE / 请求层共用的接口前缀
 *   - clearDemoStorage：登录时一次性清理历史遗留的演示数据（localStorage），
 *     避免旧演示账号/资产与真实数据混在一起渲染。
 */

/** 真实接口前缀：dev 由 vite proxy 转发，生产由 Nginx 同域反代 */
export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL || '/api'

/**
 * 清理历史演示版留在 localStorage 的假数据。
 * 演示数据统一使用 `asset_platform_mock_` 前缀；另两个纯前端状态一并重置。
 * 登录快照在 localStorage（utils/auth-storage.ts）、凭证在 httpOnly Cookie，均不受影响。
 */
export function clearDemoStorage(): number {
  const toRemove: string[] = []
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i)
      if (!key) continue
      if (
        key.startsWith('asset_platform_mock_') ||
        key === 'asset_platform_admin_view_mode' ||
        key === 'asset_platform_force_disable_usage'
      ) {
        toRemove.push(key)
      }
    }
    toRemove.forEach((key) => localStorage.removeItem(key))
  } catch {
    // 隐私模式等场景 localStorage 可能不可用，忽略
  }
  return toRemove.length
}

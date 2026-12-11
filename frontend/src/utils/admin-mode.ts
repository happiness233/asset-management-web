/**
 * 系统管理员的后台视图模式。
 *
 * 单独成一个模块而不是放在 `api/index.ts` 里：
 * `utils/request.ts` 需要在请求头里带上当前模式，如果它反过来 import `@/api`，
 * 就会形成 `api → request → api` 的循环依赖——运行时可能拿到 undefined，
 * 表现为"切到管理模式但请求头没带上"，非常难查。
 */

/** 治理模式（默认）：只做账号治理与审计；管理模式：全部功能 */
export type AdminViewMode = 'GOVERNANCE' | 'MANAGEMENT'

const STORAGE_KEY_ADMIN_VIEW_MODE = 'asset_platform_admin_view_mode'

export function getAdminViewMode(): AdminViewMode {
  try {
    return localStorage.getItem(STORAGE_KEY_ADMIN_VIEW_MODE) === 'MANAGEMENT'
      ? 'MANAGEMENT'
      : 'GOVERNANCE'
  } catch {
    return 'GOVERNANCE'
  }
}

export function setAdminViewMode(mode: AdminViewMode): void {
  try {
    localStorage.setItem(STORAGE_KEY_ADMIN_VIEW_MODE, mode)
  } catch {
    /* 忽略：隐私模式等场景可能不可用 */
  }
}

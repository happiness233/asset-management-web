/**
 * 动态口令「信任设备」令牌的本地存取（v5.90，v5.91 加账号绑定）
 *
 * 放在 localStorage 而不是 sessionStorage：信任设备的意义就是"这台机器一段时间内免码"，
 * 关掉标签页就该继续有效；sessionStorage 一关就没了，等于没做。
 *
 * **按账号分键存**（`asset_mfa_device:<accountId>`）：
 * 同一个浏览器里换账号登录时，绝不能把上一个人的令牌带过去——
 * 服务端虽然有 accountId 校验会拒绝，但前端仍在"装作已信任"，用户会看到莫名其妙的失败。
 * 分键之后，A 的令牌只在 A 登录时被读到，B 登录读到的是 B 自己的（或空）。
 *
 * 令牌随请求以 `X-Mfa-Device` 头发出去，服务端只在敏感操作校验时读它——
 * 业务接口不需要感知，也不会写进 URL（否则会落进访问日志）。
 */
import { getStoredUser } from '@/utils/auth-storage'

const PREFIX = 'asset_mfa_device'
/** v5.90 早期版本的单键（不带账号），加载时清掉，避免被当成"任意账号通用" */
const LEGACY_KEY = 'asset_mfa_device_token'

function currentAccountId(): number | null {
  const user = getStoredUser<{ id?: number }>()
  return user?.id ?? null
}

function keyOf(accountId: number): string {
  return `${PREFIX}:${accountId}`
}

/** 到期时间单独存一个键：令牌本体保持纯字符串，早期数据（只有令牌）也能照常读 */
function expKeyOf(accountId: number): string {
  return `${PREFIX}_exp:${accountId}`
}

/** 当前登录账号的令牌；没有登录态、或该账号没信任过设备时返回空串 */
export function getMfaDeviceToken(): string {
  const id = currentAccountId()
  if (!id) return ''
  try {
    return localStorage.getItem(keyOf(id)) || ''
  } catch {
    return ''
  }
}

/**
 * 保存令牌。`accountId` 不传时取当前登录账号——
 * 调用方刚签发成功，账号一定在登录态里，不必再传一次。
 *
 * `expiresAt` 只是给界面用的：服务端才是过期判定的权威。存下来是为了让弹窗
 * 能提前把输入框锁掉，而不是等用户输完一次才被拒。
 */
export function setMfaDeviceToken(token: string, expiresAt?: string, accountId?: number): void {
  const id = accountId ?? currentAccountId()
  if (!id) return
  try {
    localStorage.setItem(keyOf(id), token)
    if (expiresAt) localStorage.setItem(expKeyOf(id), expiresAt)
    else localStorage.removeItem(expKeyOf(id))
  } catch {
    // 隐私模式下可能写不进去，忽略即可：下一次敏感操作会正常要求口令
  }
}

/** 清掉指定账号（默认当前账号）的令牌；解绑口令、撤销全部设备时调用 */
export function clearMfaDeviceToken(accountId?: number): void {
  const id = accountId ?? currentAccountId()
  if (!id) return
  try {
    localStorage.removeItem(keyOf(id))
    localStorage.removeItem(expKeyOf(id))
  } catch {
    /* 忽略 */
  }
}

/**
 * 本机是否处于「已信任」状态（界面用）。
 *
 * 只做两件事：有没有令牌、令牌记录的到期时间是否已过。
 * **权限判定仍然只认服务端**——这里返回 true 但令牌其实已被撤销时，
 * 敏感操作会拿到 400，调用方要负责清掉本地令牌并提示重新输入。
 */
export function isMfaDeviceTrusted(): boolean {
  const token = getMfaDeviceToken()
  if (!token) return false
  const id = currentAccountId()
  if (!id) return false
  let expiresAt = ''
  try {
    expiresAt = localStorage.getItem(expKeyOf(id)) || ''
  } catch {
    return false
  }
  if (!expiresAt) return true
  // 后端下发的是 `yyyy-MM-dd HH:mm:ss`，Safari 不认这个格式，换成 ISO 再解析
  const ts = Date.parse(expiresAt.replace(' ', 'T'))
  if (Number.isNaN(ts)) return true
  if (ts <= Date.now()) {
    clearMfaDeviceToken()
    return false
  }
  return true
}

/** 清掉早期版本遗留的"通用"令牌：它没有账号信息，无法判断归属 */
export function purgeLegacyMfaDeviceToken(): void {
  try {
    localStorage.removeItem(LEGACY_KEY)
  } catch {
    /* 忽略 */
  }
}

/** 给服务端的设备名（服务端也会按 UA 兜底，这里只是让名字更好认） */
export function deviceLabel(): string {
  const ua = navigator.userAgent
  const browser = ua.includes('Edg/') ? 'Edge'
    : ua.includes('Chrome/') ? 'Chrome'
      : ua.includes('Firefox/') ? 'Firefox'
        : ua.includes('Safari/') ? 'Safari' : '浏览器'
  const os = ua.includes('Windows') ? 'Windows'
    : ua.includes('Mac OS') ? 'macOS'
      : ua.includes('Android') ? 'Android'
        : ua.includes('iPhone') ? 'iOS'
          : ua.includes('Linux') ? 'Linux' : ''
  return os ? `${browser} · ${os}` : browser
}

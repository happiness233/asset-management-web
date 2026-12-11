import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import {
  login as loginApi, fetchCurrentUser, setCurrentOperator,
  revokeCurrentSession, fetchSecurityPolicy,
  type LoginResult, type SysUser
} from '@/api'
import { clearDemoStorage } from '@/utils/api-mode'
import {
  getToken, getStoredUser, setToken, setStoredUser, clearAuth, clearLegacyAuth
} from '@/utils/auth-storage'

/**
 * 用户状态（登录信息存 sessionStorage：**按标签页隔离**，详见 utils/auth-storage.ts）
 *
 * 为什么要按标签页隔离：
 *   之前用 localStorage，同源所有标签页共享，导致「一个标签页当普通用户、
 *   另一个标签页当管理员」互相顶号 —— 刷新一下就被重定向到对方首页。
 *   现在每个标签页各自持有登录态，可以同时开「用户 + 管理员」两个窗口对照验证。
 *
 * 角色说明：
 *   USER        普通用户 —— 浏览、收藏、提交意向
 *   ENTERPRISE  企业用户 —— 额外可发布资产（需后台审核通过）
 *   ADMIN       平台管理员 —— 审核企业、管理全部资产与线索
 *
 * 企业用户的发布权限由 enterpriseStatus 控制：
 *   NONE 未申请 / PENDING 待审核 / APPROVED 已认证（可发布） / REJECTED 已驳回
 */

// 清理旧版本写在 localStorage 的登录态（只做一次，避免与新机制混淆）
clearLegacyAuth()

export const useUserStore = defineStore('user', () => {
  const token = ref<string>(getToken() || '')
  const user = ref<SysUser | null>(getStoredUser<SysUser>())
  setCurrentOperator(user.value)

  const isLogin = computed(() => !!token.value)
  const isAdmin = computed(() => user.value?.role === 'ADMIN')
  /** 高级管理员（SYSTEM / SUPER）：可进入管理员治理、敏感信息免确认、系统管理菜单 */
  const isSuperAdmin = computed(() =>
    user.value?.role === 'ADMIN'
    && (user.value?.adminRole === 'SUPER' || user.value?.adminRole === 'SYSTEM')
  )
  /** 系统管理员：唯一最高层，负责账号治理，可管理超级管理员 */
  const isSystemAdmin = computed(() =>
    user.value?.role === 'ADMIN' && user.value?.adminRole === 'SYSTEM'
  )
  const isEnterprise = computed(() => user.value?.role === 'ENTERPRISE')

  /**
   * 账号级只读：可浏览后台各模块，但**不能写、不能看敏感明文**。
   * 服务端在 AdminPermissionInterceptor（写操作）与 FeatureSwitchInterceptor（敏感读）
   * 各拦一道；前端只负责把按钮置灰，让用户不必点下去才知道没权限。
   */
  const isReadOnly = computed(() => !!user.value?.readOnly)

  /** 是否具备「发布资产 / 法拍」权限（企业用户且资质已认证） */
  const canPublish = computed(
    () => isAdmin.value || (isEnterprise.value && user.value?.enterpriseStatus === 'APPROVED')
  )

  /** 企业认证状态（用于用户中心提示） */
  const enterpriseStatus = computed(() => user.value?.enterpriseStatus || 'NONE')

  const displayName = computed(() => user.value?.nickname || user.value?.username || '游客')

  /** 角色显示文案 */
  const roleLabel = computed(() => {
    if (!user.value) return '游客'
    if (isAdmin.value) return '平台管理员'
    if (isEnterprise.value) {
      return enterpriseStatus.value === 'APPROVED' ? '认证企业' : '企业用户（待认证）'
    }
    return '个人用户'
  })

  async function login(username: string, password: string) {
    const res = await loginApi(username, password)
    // 清掉历史遗留的本地假数据，避免与真实接口数据混渲染。
    clearDemoStorage()
    setLoginState(res)
    // 管理员登录后同步一次策略（密码强度 / 双人复核 / 空闲超时都读它）。
    // 必须在 setLoginState 之后：fetchSecurityPolicy 依赖 storage 里的新 token，
    // 早一步发请求会 401，拦截器会清登录态并跳回登录页。
    if (res.user.role === 'ADMIN') {
      await fetchSecurityPolicy().catch(() => { /* 策略拉取失败不阻断登录 */ })
    }
    return res
  }

  /** 直接写入登录态（注册成功后自动登录） */
  function setLoginState(res: LoginResult) {
    token.value = res.token
    user.value = res.user
    setToken(res.token)
    setStoredUser(res.user)
    setCurrentOperator(res.user)
  }

  /** 局部更新用户信息（如企业资质审核通过后的状态刷新） */
  function patchUser(patch: Partial<SysUser>) {
    if (!user.value) return
    user.value = { ...user.value, ...patch }
    setStoredUser(user.value)
  }

  /**
   * 拉取当前账号的最新资料（认证状态、封禁状态等）
   *
   * 为什么需要：后台在另一个标签页审核通过后，本标签页内存里的 user 还是旧值，
   * 于是出现「已经认证通过、点『我有意向』却提示请先完成认证」。
   * 这里主动向服务端 GET /api/auth/me 要一次最新数据并覆盖本地。
   */
  async function refreshProfile(): Promise<SysUser | null> {
    if (!token.value || !user.value) return null
    try {
      const fresh = await fetchCurrentUser()
      user.value = fresh
      setStoredUser(fresh)
      setCurrentOperator(fresh)
      return fresh
    } catch {
      return null
    }
  }

  function logout() {
    // 调 POST /admin/sessions/logout 吊销服务端会话（按 token 哈希标记 revoked）。
    // 不 await，避免拖慢退出动作。
    revokeCurrentSession()
    token.value = ''
    user.value = null
    setCurrentOperator(null)
    clearAuth()
  }

  return {
    token, user, isLogin, isAdmin, isSuperAdmin, isSystemAdmin, isEnterprise, isReadOnly, canPublish,
    enterpriseStatus, displayName, roleLabel,
    login, setLoginState, patchUser, refreshProfile, logout
  }
})

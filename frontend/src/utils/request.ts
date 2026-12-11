import axios, { type AxiosInstance, type AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import type { ApiResult } from '@/types/api'
import { getToken, clearAuth } from '@/utils/auth-storage'
import { API_BASE_URL } from '@/utils/api-mode'
import { getAdminViewMode } from '@/utils/admin-mode'
import { invalidateFeatures } from '@/utils/features'
import { getMfaDeviceToken } from '@/utils/mfa-device'

/**
 * Axios 统一封装
 * - baseURL：开发期由 vite proxy 转发到后端，生产期由 Nginx 同域反代
 * - 请求拦截：自动注入 JWT
 * - 响应拦截：统一处理 code / 401 / 网络错误
 *
 * token 的读写统一走 utils/auth-storage（sessionStorage，按标签页隔离），
 * 这里只做转发，避免两处存储逻辑不一致。
 */

export { getToken, setToken, clearToken } from '@/utils/auth-storage'

const service: AxiosInstance = axios.create({
  baseURL: API_BASE_URL,
  timeout: 20000,
  headers: { 'Content-Type': 'application/json;charset=utf-8' }
})

// ---------------- 请求拦截 ----------------
service.interceptors.request.use(
  (config) => {
    const token = getToken()
    if (token) {
      config.headers.Authorization = `Bearer ${token}`
    }
    // 系统管理员的「治理模式 / 管理模式」要告诉服务端，否则前端放开了按钮、
    // 后端仍按治理模式拒绝，用户只会看到一片 403。
    // 注意：不带这个头时服务端一律按**治理模式**判定（失败闭合）。
    // 信任设备令牌：服务端只在敏感操作校验时用，其它接口忽略即可
    const mfaDevice = getMfaDeviceToken()
    if (mfaDevice) {
      config.headers['X-Mfa-Device'] = mfaDevice
    }
    const adminMode = getAdminViewMode()
    if (adminMode === 'MANAGEMENT') {
      config.headers['X-Admin-Mode'] = 'MANAGEMENT'
    }
    return config
  },
  (error) => Promise.reject(error)
)

/**
 * 带 HTTP 状态码的错误。
 *
 * 页面除了文案有时还需要知道"是哪类失败"——例如详情页把 404 当作"资产不存在"
 * 渲染空态，而 500 应当报错。只看 message 字符串判断是不可靠的。
 */
export interface ApiError extends Error {
  status?: number
}

function apiError(message: string, status?: number): ApiError {
  const error = new Error(message) as ApiError
  error.status = status
  return error
}

// ---------------- 响应拦截 ----------------
service.interceptors.response.use(
  (response) => {
    const res = response.data as ApiResult
    // 后端约定 code = 0 为成功；正常错误都走 HTTP 状态码，这里是兜底
    if (res && typeof res.code === 'number' && res.code !== 0) {
      return Promise.reject(apiError(res.message || '请求失败', res.code))
    }
    return res as never
  },
  (error) => {
    const status = error?.response?.status as number | undefined
    const url = String(error?.config?.url || '')
    // 登录 / 注册本身的 401 是「账号密码不对」，不是「登录态过期」——
    // 若按通用逻辑跳转，用户会在登录页被反复刷新，刚输入的账号密码也一起丢掉。
    const isCredentialEntry = url.includes('/auth/login') || url.includes('/auth/register')
    const serverMessage: string | undefined = error?.response?.data?.message

    if (status === 401) {
      if (isCredentialEntry) {
        return Promise.reject(apiError(serverMessage || '用户名或密码错误', status))
      }
      ElMessage.error(serverMessage || '登录已过期，请重新登录')
      clearAuth()
      const redirect = encodeURIComponent(window.location.pathname + window.location.search)
      window.location.href = `/login?redirect=${redirect}`
      return Promise.reject(apiError(serverMessage || '登录已过期，请重新登录', status))
    }

    // 功能开关（423）：功能被后台停用/只读。让前端缓存立刻过期，
    // 下一次导航与菜单渲染就能拿到新状态，不至于反复点到同一个拦截。
    if (status === 423) {
      invalidateFeatures()
      return Promise.reject(apiError(serverMessage || '该功能升级维护中', status))
    }

    // 业务错误（400 / 403 / 404 / 409 等）：把服务端文案透传给调用方，**这里不弹提示**。
    // 原因：页面基本都会 `catch` 后自己 ElMessage.error(e.message)，
    // 拦截器再弹一次就会出现两条一模一样的红条。
    if (serverMessage) {
      return Promise.reject(apiError(serverMessage, status))
    }

    // 没有响应体才是真正的网络异常 / 5xx 兜底，此时页面拿不到任何信息，由拦截器提示
    ElMessage.error(status ? `服务异常（${status}），请稍后重试` : '网络异常，请检查后端是否已启动')
    return Promise.reject(apiError('网络异常', status))
  }
)

/** 通用请求方法，返回 data 部分 */
export async function request<T = unknown>(config: AxiosRequestConfig): Promise<T> {
  const res = (await service.request(config)) as unknown as ApiResult<T>
  return res.data
}

export default service

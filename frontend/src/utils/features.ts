/**
 * 功能开关（v5.87，v5.94 加按钮级锁定）
 *
 * 前端只负责"别把用户带进死胡同"，真正的拦截在服务端（`FeatureSwitchInterceptor`）。
 *
 * 四条约定：
 *  1. 缓存 15 秒，切页面不重复请求；收到 423 或自己改完开关时强制刷新；
 *  2. 拿不到数据时**按启用处理**——接口抖动不该让整站变成维护页；
 *  3. 前台读 `/api/portal/features`，后台读 `/api/admin/features/effective`，
 *     两份结果合并使用（系统管理员可能同一个会话里前后台都进）；
 *  4. `locked` 只是界面状态。用户手快点了、或者页面停留太久状态变了，仍会拿到 423，
 *     业务页照常提示即可——**不要因为按钮灰了就以为安全**。
 */
import { reactive } from 'vue'
import {
  fetchPortalFeatures, fetchAdminFeatureEffective,
  type PortalFeatureVO
} from '@/api'

/** 前台功能状态（只含不可用项） */
const portalFlags = reactive<Record<string, PortalFeatureVO>>({})
/** 后台功能状态（只含不可用项）；与前台分开存，避免互相覆盖 */
const adminFlags = reactive<Record<string, PortalFeatureVO>>({})

let portalLoadedAt = 0
let adminLoadedAt = 0
let portalInflight: Promise<void> | null = null
let adminInflight: Promise<void> | null = null
const TTL = 15_000

export type FeatureState = 'ON' | 'READONLY' | 'OFF'

/** 取某一功能的状态：后台口径优先（同一 code 在两边都存在时，后台那份更具体） */
function noticeOf(code?: string): PortalFeatureVO | undefined {
  if (!code) return undefined
  return adminFlags[code] || portalFlags[code]
}

export function featureState(code?: string): FeatureState {
  return noticeOf(code)?.state || 'ON'
}

export function isFeatureOff(code?: string): boolean {
  return featureState(code) === 'OFF'
}

export function isFeatureReadonly(code?: string): boolean {
  return featureState(code) === 'READONLY'
}

/** 维护页要展示的原因 / 预计恢复 */
export function featureNotice(code?: string): PortalFeatureVO | undefined {
  return noticeOf(code)
}

function fill(target: Record<string, PortalFeatureVO>, list: PortalFeatureVO[]) {
  Object.keys(target).forEach((key) => delete target[key])
  list.forEach((item) => { target[item.code] = item })
}

export async function loadFeatures(force = false): Promise<void> {
  if (!force && Date.now() - portalLoadedAt < TTL) return
  if (portalInflight) return portalInflight
  portalInflight = (async () => {
    try {
      fill(portalFlags, await fetchPortalFeatures())
      portalLoadedAt = Date.now()
    } catch {
      // 接口异常：保持上一次结果即可，不要误判成"全部停用"
    } finally {
      portalInflight = null
    }
  })()
  return portalInflight
}

/** 后台按钮锁定用：只返回后台/共用范围内不可用的功能 */
export async function loadAdminFeatures(force = false): Promise<void> {
  if (!force && Date.now() - adminLoadedAt < TTL) return
  if (adminInflight) return adminInflight
  adminInflight = (async () => {
    try {
      fill(adminFlags, await fetchAdminFeatureEffective())
      adminLoadedAt = Date.now()
    } catch {
      /* 同上：读不到就按启用处理 */
    } finally {
      adminInflight = null
    }
  })()
  return adminInflight
}

/** 收到 423 时调用：让缓存立刻过期，下次渲染/导航就能拿到新状态 */
export function invalidateFeatures(): void {
  portalLoadedAt = 0
  adminLoadedAt = 0
}

/** 维护页展示用的功能名（服务端只下发状态，不下发清单） */
export const FEATURE_LABELS: Record<string, string> = {
  ASSET_ZONE: '资产专区',
  PORTAL_HALL: '资产大厅',
  PORTAL_SALE: '出售',
  PORTAL_INVEST: '招商',
  FORECLOSURE: '法拍专区',
  AUCTION_SIGNUP: '法拍报名',
  LEAD_INTENT: '意向与锁定',
  INTENT_SUBMIT: '提交意向',
  ASSET_LOCK: '抢先锁定',
  SITE_ACCESS: '站点准入',
  REGISTER_CONTROL: '注册停用',
  REGISTER_PERSONAL: '用户注册',
  REGISTER_ENTERPRISE: '企业注册',
  SITE_LOGIN: '登录',
  SITE_MAINTENANCE: '维护页',
  USER_CENTER: '用户',
  CONSIGNMENT: '我的委托',
  CONSIGNMENT_APPLY: '提交委托申请',
  USER_CERT: '认证中心',
  USER_CS: '我的客服',
  USER_PROFILE: '账号资料',
  ENTERPRISE_CENTER: '企业',
  ENTERPRISE_PUBLISH: '我发布的资产',
  ENTERPRISE_PUBLISH_APPLY: '发布新资产',
  ENT_CERT: '认证中心',
  ENT_CS: '我的客服',
  ENT_PROFILE: '账号资料',
  ADMIN_LISTING_EDIT: '资产新建/编辑',
  ADMIN_REVIEW: '资产审核',
  ADMIN_BATCH: '批量操作',
  ADMIN_DEAL: '标记成交',
  ADMIN_REVEAL: '查看证件明文',
  CS_ADMIN: '客服工作台'
}

/**
 * 角色相关功能：同一页面个人与企业各自有独立开关。
 *
 * 路由里统一写个人码，企业账号在这里换成企业码——停用个人认证中心
 * 不会连带停掉企业的。与服务端 `FeatureCatalog.ROLE_VARIANTS` 保持一致。
 */
const ROLE_VARIANTS: Record<string, string> = {
  USER_CERT: 'ENT_CERT',
  USER_CS: 'ENT_CS',
  USER_PROFILE: 'ENT_PROFILE'
}

export function featureForRole(code?: string, isEnterprise = false): string | undefined {
  if (!code || !isEnterprise) return code
  return ROLE_VARIANTS[code] || code
}

/**
 * 「敏感读」功能：接口是 GET，但语义是读敏感数据，"只读"对它等于没停。
 * 与服务端 `FeatureCatalog.SENSITIVE_READ` 保持一致，改一边就要改另一边。
 */
const SENSITIVE_READ = new Set(['ADMIN_REVEAL'])

export interface FeatureLock {
  code?: string
  state: FeatureState
  /** 是否禁止当前这个动作 */
  locked: boolean
  reason: string
  eta: string
  /** 按钮旁的一行小字 */
  shortTip: string
  /** 页面顶部横幅的完整说明 */
  bannerTip: string
}

/**
 * 某个按钮当前能不能点。
 *
 * @param code  功能码
 * @param write 这个按钮是不是"写"动作（提交、保存、删除）。
 *              只读模式下写动作要锁、只读动作要放——**不能只按功能码判**，
 *              否则 `FORECLOSURE` 只读时"查看场次"也会被锁死。
 */
export function featureLock(code?: string, opts: { write?: boolean } = {}): FeatureLock {
  const write = opts.write !== false
  const notice = noticeOf(code)
  const state: FeatureState = notice?.state || 'ON'
  const reason = (notice?.reason || '').trim()
  const eta = (notice?.eta || '').trim()
  const name = code ? (FEATURE_LABELS[code] || code) : ''

  const locked = state === 'OFF'
    || (state === 'READONLY' && (write || (code ? SENSITIVE_READ.has(code) : false)))

  const etaText = eta ? `预计 ${eta} 恢复` : ''
  const parts = [reason, etaText].filter(Boolean).join('，')
  // 对用户统一说「维护中」：前台不出现"只读模式"这种系统术语。
  // 两者的区别在于——维护中仍能查看，只是不能提交；停用则是入口都不见了。
  const shortTip = locked
    ? (state === 'OFF'
      ? `已停用${parts ? '：' + parts : ''}`
      : `维护中，暂不能提交${parts ? '：' + parts : ''}`)
    : ''
  const bannerTip = state === 'OFF'
    ? `「${name}」正在维护${parts ? '：' + parts : ''}，相关操作已暂停`
    : state === 'READONLY'
      ? `「${name}」维护中${parts ? '：' + parts : ''}，可以查看，暂不能提交`
      : ''

  return { code, state, locked, reason, eta, shortTip, bannerTip }
}

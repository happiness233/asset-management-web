import {
  CATEGORY_LABELS, REGION_LABELS,
  LEAD_STATUS_LABELS, LEAD_STATUS_TAG, LEAD_TYPE_LABELS, PUBLISH_TYPE_LABELS,
  formatPrice, unitPrice, formatDateTime,
  type ListingVO, type LeadVO, type PublishType, type LeadStatus,
  type ListingStatus, type ReviewStatus,
  type AssetCategory, type Region, type LeadType,
  type AuctionSession, type AuctionSessionView, type AuctionSessionStatus,
  type AuctionSignup, type AuctionSignupStatus, type AuctionResult, type AuctionOutcome,
  type ConsignmentVO, type ConsignmentType, type ConsignmentStatus
} from '@/types/domain'
import {
   regionPathName, replaceRegionTree, setRegionAliases,
  type RegionNode
} from '@/types/domain'
import {
  ADMIN_PERMISSIONS, ALL_ADMIN_PERMISSIONS, DEFAULT_ADMIN_PERMISSIONS, PERMISSION_LABELS,
  type AdminPermission
} from '@/constants/adminPermissions'

/**
 * 统一从 @/api 出口转发字典与格式化函数，
 * 页面组件只需 import from '@/api' 一处，切换真实后端时无需改动引用路径。
 */
export {
  CATEGORY_LABELS, REGION_LABELS,
  LEAD_STATUS_LABELS, LEAD_STATUS_TAG, LEAD_TYPE_LABELS, PUBLISH_TYPE_LABELS,
  formatPrice, unitPrice
}
export type {
  ListingVO, LeadVO, PublishType, LeadStatus,
  ListingStatus, ReviewStatus,
  AssetCategory, Region, LeadType,
  AuctionSession, AuctionSessionView, AuctionSessionStatus,
  AuctionSignup, AuctionSignupStatus, AuctionResult, AuctionOutcome,
  ConsignmentVO, ConsignmentType, ConsignmentStatus,
  RegionNode, AdminPermission
}
export {
  ADMIN_PERMISSIONS, ALL_ADMIN_PERMISSIONS, DEFAULT_ADMIN_PERMISSIONS, PERMISSION_LABELS
}

/**
 * ===================================================================
 *  业务接口层（真实数据来自后端接口）
 *
 *  【切换真实后端的唯一入口】
 *  页面组件与类型定义只需 import from '@/api'，接入时**不改引用路径**。
 *
 *  v5.103 起已彻底移除 mock 双模式：所有接口直连真实后端。
 *  接口路径见《02-技术方案》第 4 节与《06-后端待实现清单》。
 * ===================================================================
 */
import { API_BASE_URL } from '@/utils/api-mode'
import { request } from '@/utils/request'
import { getStoredUser } from '@/utils/auth-storage'
import {
  applyMyState, markFavorite, markReminder, overviewFromState, resetMyState,
  myState, type MyStateSnapshot, type MyOverview
} from '@/utils/my-state'

export { API_BASE_URL, resetMyState }


// -------------------------------------------------------------------
//  个人中心状态快照（A 组）
//  6 个同步读函数不能改成 Promise，真实模式统一读 myState 响应式缓存。
//  页面加载 / 路由切换时 hydrate 一次，写操作后 refresh 一次。
// -------------------------------------------------------------------
let myStateInflight: Promise<void> | null = null

/** 拉取一次状态快照；并发调用共享同一个请求，失败静默降级为空缓存 */
export function hydrateMyState(): Promise<void> {
    if (myStateInflight) return myStateInflight
  myStateInflight = request<MyStateSnapshot>({ url: '/portal/my/state', method: 'get' })
    .then((snapshot) => { applyMyState(snapshot) })
    .catch(() => { /* 未登录 / 网络失败：同步函数按空缓存降级，不打断页面 */ })
    .finally(() => { myStateInflight = null })
  return myStateInflight
}

/** 写操作后重拉（不走 in-flight 共享，保证读到刚写入的结果） */
function refreshMyState(): void {
    void request<MyStateSnapshot>({ url: '/portal/my/state', method: 'get' })
    .then((snapshot) => { applyMyState(snapshot) })
    .catch(() => { /* 忽略 */ })
}

/** 真实模式写操作统一收尾：跨页刷新 + 状态缓存回写 */
function afterMyWrite<T>(value: T): T {
  notifyMockChange()
  refreshMyState()
  return value
}

// ===================================================================
//  一、登录、注册与企业认证（对应后端 /api/auth/**）
// ===================================================================

/** 角色：普通用户 / 企业用户 / 平台管理员 */
export type UserRole = 'USER' | 'ENTERPRISE' | 'ADMIN'

/** 企业资质状态：未申请 / 待审核 / 已认证 / 已驳回 */
export type EnterpriseStatus = 'NONE' | 'PENDING' | 'APPROVED' | 'REJECTED'

/** 实名认证状态：个人身份认证（所有用户都需要） */
export type IdentityStatus = 'NONE' | 'PENDING' | 'APPROVED' | 'REJECTED'

/** 账号类型（注册时选择） */
export type UserType = 'PERSONAL' | 'ENTERPRISE'

/**
 * 账号状态
 * NORMAL   正常
 * DISABLED 已封禁（可解封，数据保留）
 * DELETED  已注销/删除（逻辑删除：不可登录、默认不在列表展示，可恢复）
 */
export type AccountStatus = 'NORMAL' | 'DISABLED' | 'DELETED'

/**
 * 注销申请状态
 *
 * 为什么独立于 AccountStatus：
 *   注销有「冷静期」——用户申请后账号仍可正常使用并可撤回，
 *   审核通过才真正逻辑删除。若把它塞进 AccountStatus，会和封禁/删除语义重叠，
 *   登录拦截、列表筛选等逻辑都会误触发。
 */
export type CancelStatus = 'NONE' | 'PENDING' | 'APPROVED' | 'REJECTED'

/**
 * 后台管理员角色
 *   SUPER = 超级管理员：可管理其他管理员账号
 *   ADMIN = 运营管理员：只能用业务功能（审核、用户/企业管理等）
 * 两者 UserRole 都是 ADMIN，靠 adminRole 区分权限层级。
 */
export type AdminRole = 'SYSTEM' | 'SUPER' | 'ADMIN'

/**
 * 解封申请状态
 * 运营管理员没有直接解封权：提交申请 → 超级管理员复核。
 * 理由：封禁是风控结论，随便解封等于把风控结果推倒，必须留痕且有人复核。
 */
export type UnbanStatus = 'NONE' | 'PENDING' | 'APPROVED' | 'REJECTED'

export interface SysUser {
  id: number
  username: string
  nickname: string
  role: UserRole
  /** 注册时选择的账号类型 */
  userType: UserType
  phone?: string
  realName?: string
  company?: string
  /** 账号状态（封禁后不可登录、不可发布） */
  status: AccountStatus
  /** 封禁原因 */
  banReason?: string
  /** 企业资质状态（个人用户为 NONE） */
  enterpriseStatus: EnterpriseStatus
  /** 个人实名认证状态 */
  identityStatus: IdentityStatus
  /** 平台邀请码（企业注册时使用） */
  inviteCode?: string
  /** 统一社会信用代码（企业认证时提交，注册阶段不再采集） */
  creditCode?: string
  /** 联系人职务（企业） */
  contactTitle?: string
  /** 已驳回原因 */
  rejectReason?: string
  /** 实名认证驳回原因 */
  identityRejectReason?: string
  // ---- 注销申请（用户 / 企业自助发起） ----
  /** 管理员层级（超级管理员 / 运营管理员） */
  adminRole?: AdminRole
  cancelStatus?: CancelStatus
  cancelReason?: string
  cancelRequestedAt?: string
  cancelReviewRemark?: string
  createdAt?: string
  // ---- 密码轮换（服务端按 security_policy.password_max_age_days 判定） ----
  /** 密码到期时间；为空表示当前策略不启用轮换 */
  passwordExpireAt?: string
  /** 密码已过期：管理员写操作会被服务端拒绝，需先改密 */
  passwordExpired?: boolean
  // ---- 管理员权限（真实模式由 /api/auth/login 与 /api/auth/me 下发） ----
  /** 实际生效的模块权限（已扣掉过期授权） */
  permissions?: AdminPermission[]
  readOnly?: boolean
  scopeRegions?: Region[]
  permissionExpireAt?: string
  permissionExpired?: boolean
}

export interface LoginResult {
  token: string
  user: SysUser
}

export interface RegisterForm {
  userType: UserType
  username: string
  password: string
  phone: string
  nickname?: string
  realName?: string
  company?: string
  /** 企业注册必填：平台邀请码（统一社会信用代码改为注册后在「认证中心」提交） */
  inviteCode?: string
  /** 企业注册选填：联系人职务 */
  contactTitle?: string
}

// -------------------------------------------------------------------
// 登录态快照里的账号结构（字段由后端 LoginResult / SysUser 下发）
// -------------------------------------------------------------------
interface StoredAccount {
  id: number
  username: string
  password: string
  phone: string
  nickname: string
  realName?: string
  company?: string
  role: UserRole
  userType: UserType
  /** 账号状态：封禁/注销后不可登录，企业不可发布 */
  status: AccountStatus
  /** 封禁原因 */
  banReason?: string
  /** 封禁时间 */
  bannedAt?: string
  /** 实名认证提交时间（用于审核页展示"何时提交"） */
  identitySubmittedAt?: string
  /** 企业资质提交时间 */
  enterpriseSubmittedAt?: string
  // ---- 解封申请（运营管理员发起，超管复核） ----
  unbanStatus?: UnbanStatus
  unbanReason?: string
  unbanRequestedAt?: string
  unbanRequestedBy?: string
  unbanReviewRemark?: string
  unbanHandledAt?: string
  /** 管理员层级（仅 role=ADMIN 的账号有值） */
  adminRole?: AdminRole
  // ---- 权限治理（P1/P2，仅管理员账号使用） ----
  /** 细粒度模块权限：运营管理员走白名单；SYSTEM / SUPER 不受限 */
  permissions?: AdminPermission[]
  /** 临时授权到期时间，到期后权限自动回收（空 = 长期） */
  permissionExpireAt?: string
  /** 只读账号：可进入模块但不能写 */
  readOnly?: boolean
  /** 数据范围：负责区域（空 = 全部）；线索与资产按此过滤 */
  scopeRegions?: Region[]
  /** 最近登录时间 / IP / 设备（用于异地登录提醒与长期未登录体检） */
  lastLoginAt?: string
  lastLoginIp?: string
  lastLoginUa?: string
  /** 连续登录失败次数与锁定截止时间 */
  failedAttempts?: number
  lockedUntil?: string
  /** 是否启用 MFA（服务端 TOTP 校验，前端只保存开关状态） */
  mfaEnabled?: boolean
  /** 最近一次修改密码的时间（密码轮换提醒） */
  passwordChangedAt?: string
  /** 注销申请状态 */
  cancelStatus?: CancelStatus
  /** 申请注销的原因（用户自己填写） */
  cancelReason?: string
  /** 申请时间 */
  cancelRequestedAt?: string
  /** 审核意见（驳回时说明） */
  cancelReviewRemark?: string
  /** 审核处理时间 */
  cancelHandledAt?: string
  /** 注销（逻辑删除）原因 */
  deleteReason?: string
  /** 注销时间 */
  deletedAt?: string
  enterpriseStatus: EnterpriseStatus
  identityStatus: IdentityStatus
  inviteCode?: string
  creditCode?: string
  contactTitle?: string
  rejectReason?: string
  identityRejectReason?: string
  /** 个人实名认证信息 */
  idCard?: string
  /** 资质材料（服务端文件 URL） */
  idCardFrontUrl?: string
  /** 身份证国徽面（实名认证需正反面齐全） */
  idCardBackUrl?: string
  licenseUrl?: string
  authLetterUrl?: string
  createdAt: string
}



/**
 * 安全策略本地快照
 *   · SECURITY ：服务端下发的策略（空闲超时 / 失败锁定 / 密码强度 / MFA / 双人复核开关）
 *   其余治理状态（会话 / 复核 / 恢复码）全部在服务端，前端不持有。
 */
const STORAGE_KEY_SECURITY = 'asset_platform_mock_security'


// ===================================================================
//  邀请码（后台发放 → 企业注册时校验）
//  数据由服务端生成、发放、作废，并与企业账号绑定
// ===================================================================
export type InviteCodeStatus = 'UNUSED' | 'USED' | 'VOID' | 'EXPIRED'

/** 相对今天的日期（供前端展示文案计算相对时间） */

export interface InviteCode {
  id: number
  code: string
  status: InviteCodeStatus
  /** 有效期截止（yyyy-MM-dd） */
  expireAt: string
  /** 绑定的企业名称（已使用时） */
  boundCompany?: string
  /** 绑定的账号ID */
  boundAccountId?: number
  /** 备注：发放给谁 / 用途 */
  remark?: string
  createdAt: string
  usedAt?: string
  /** 作废原因 */
  voidReason?: string
  /** 逻辑删除：删除后不再出现在列表中（保留数据备查） */
  deleted?: boolean
  deletedAt?: string
}






// ===================================================================
//  进程内数据变更通知
//
//  用途：写操作完成后（afterMyWrite）通知本页各视图重新拉取列表/角标，
//        避免多处同步读函数各自缓存导致界面不一致。
//  说明：仅本标签页有效；跨标签页的一致性由服务端每次请求返回最新值保证。
// ===================================================================
type MockChangeListener = () => void
const mockChangeListeners = new Set<MockChangeListener>()

/** 订阅数据变更通知（返回取消订阅函数） */
export function onMockDataChange(cb: MockChangeListener): () => void {
  mockChangeListeners.add(cb)
  return () => mockChangeListeners.delete(cb)
}

function notifyMockChange() {
  mockChangeListeners.forEach((cb) => {
    try { cb() } catch { /* 单个订阅者异常不影响其他 */ }
  })
}



/**
 * 登录：POST /api/auth/login，返回 { token, user }。
 * 服务端做 BCrypt 校验、失败计数落库与锁定，前端不比对密码。
 */
export function login(username: string, password: string): Promise<LoginResult> {
  return request<LoginResult>({
      url: '/auth/login',
      method: 'post',
      data: { username, password }
    })
}

/**
 * 退出登录：调 POST /api/auth/logout，服务端写 Set-Cookie Max-Age=0 清掉 httpOnly Cookie。
 * 静默失败即可——即便网络异常，本地快照也会被 userStore.logout() 清掉。
 */
export function logoutCookie(): Promise<void> {
  return request<void>({ url: '/auth/logout', method: 'post' }).catch(() => undefined)
}

/**
 * 当前登录用户（GET /api/auth/me）
 *
 * 用途：刷新页面 / 新标签页恢复登录态时，用 token 换回**最新**资料——
 * 认证状态、封禁状态可能在别的标签页被后台改过，不能只信 sessionStorage 里的旧快照。
 *
 * token 失效时由请求拦截器统一清登录态。
 */
export function fetchCurrentUser(): Promise<SysUser> {
  return request<SysUser>({ url: '/auth/me', method: 'get' })
}

/** 用户名是否可用（注册页失焦校验；真实模式查库，含已注销账号占用的名字） */
export function checkUsername(username: string): Promise<{ available: boolean; message?: string }> {
  return request<{ available: boolean; message?: string }>({
      url: '/auth/username-available',
      method: 'get',
      params: { username }
    })
}

/** 手机号是否已注册（一手机号一账号） */
export function checkPhone(phone: string): Promise<{ available: boolean; message?: string }> {
  return request<{ available: boolean; message?: string }>({
      url: '/auth/phone-available',
      method: 'get',
      params: { phone }
    })
}

/**
 * 校验企业邀请码
 * 规则：必须存在于平台有效邀请码列表，且未被使用过
 *
 * 真实模式查 `sys_invite_code`：只有 UNUSED 且未过期才通过。
 * 占用（改成 USED）发生在注册接口内部，这里只做预检，不产生副作用。
 */
export function checkInviteCode(code: string): Promise<{ valid: boolean; message: string }> {
  return request<{ available: boolean; message: string }>({
      url: '/auth/invite-code',
      method: 'get',
      params: { code }
    }).then((res) => ({ valid: res.available, message: res.message || '邀请码有效' }))
}


/**
 * 注册（真实模式：POST /api/auth/register）
 *
 * 服务端负责：图形验证码校验与销毁、用户名/手机号唯一、邀请码有效性、
 * BCrypt 存密码、写欢迎站内信，并直接返回 token（注册即登录）。
 *
 * 注意：真实模式下**不再由前端判定验证码**——答案只在服务端，
 * 页面拿到的只是图片，输入后由后端裁决（见 docs/06 A7/A8）。
 */
export function register(
  form: RegisterForm,
  /** 图形验证码：短信通道未接入时注册以图片校验代替 */
  captcha?: { id: string; code: string },
  /** 短信验证码：通道已接入时服务端会强制校验并消费 */
  smsCode?: string
): Promise<LoginResult> {
  return request<LoginResult>({
      url: '/auth/register',
      method: 'post',
      data: {
        userType: form.userType,
        username: form.username,
        password: form.password,
        phone: form.phone,
        nickname: form.nickname,
        realName: form.realName,
        company: form.company,
        inviteCode: form.inviteCode,
        contactTitle: form.contactTitle,
        captchaId: captcha?.id || '',
        captchaCode: captcha?.code || '',
        smsCode: smsCode || undefined
      }
    })
}


// ===================================================================
//  认证中心（/api/portal/my/certification/**）
//  两层认证互相独立：
//    · 个人实名认证：所有用户（含企业经办人）都应完成
//    · 企业资质认证：仅企业用户，决定能否发布资产
//  具体实现见文件末尾「认证中心」段落
// ===================================================================

// -------------------------------------------------------------------
// 企业资质审核（后台：/api/admin/enterprises/**）
// -------------------------------------------------------------------
export interface EnterpriseApplication {
  id: number
  username: string
  company: string
  creditCode?: string
  contactName?: string
  phone: string
  contactTitle?: string
  inviteCode?: string
  status: EnterpriseStatus
  /** 实名认证状态（用于后台实名审核标签页） */
  identityStatus: IdentityStatus
  rejectReason?: string
  appliedAt: string
  reviewedAt?: string
  /** 该企业已发布资产数 */
  publishedCount: number
  /** 真实模式：营业执照与授权委托书是否齐备（列表不下发材料地址，只给这个布尔值） */
  materialsComplete?: boolean
}

/** 服务端申请记录 → 前端契约 */
function toEnterpriseApplication(r: Record<string, unknown>): EnterpriseApplication {
  return {
    id: Number(r.userId),
    username: String(r.username ?? ''),
    company: String(r.company ?? ''),
    creditCode: r.creditCodeMasked ? String(r.creditCodeMasked) : undefined,
    contactName: r.contactName ? String(r.contactName) : undefined,
    phone: String(r.contactPhoneMasked ?? ''),
    contactTitle: r.contactTitle ? String(r.contactTitle) : undefined,
    status: (r.status as EnterpriseStatus) || 'NONE',
    identityStatus: (r.identityStatus as IdentityStatus) || 'NONE',
    rejectReason: r.rejectReason ? String(r.rejectReason) : undefined,
    appliedAt: r.appliedAt ? String(r.appliedAt).replace('T', ' ').slice(0, 19) : '',
    reviewedAt: r.reviewedAt ? String(r.reviewedAt).replace('T', ' ').slice(0, 19) : undefined,
    publishedCount: Number(r.publishedCount ?? 0),
    materialsComplete: !!r.materialsComplete
  }
}

export function fetchEnterpriseApplications(
  query: { page?: number, size?: number } = {}
): Promise<PageData<EnterpriseApplication>> {
  const page = query.page ?? 1
  const size = query.size ?? 10
  return request<PageData<Record<string, unknown>>>({
      url: '/admin/enterprises/applications',
      method: 'get',
      params: { page, size }
    }).then((p) => ({
      list: (p.list ?? []).map(toEnterpriseApplication),
      total: Number(p.total ?? 0),
      page: Number(p.page ?? page),
      size: Number(p.size ?? size)
    }))
}



// ===================================================================
//  后台 · 账号管理（用户管理 / 企业管理分开）
//  说明：个人用户（含管理员）在「用户管理」；企业账号在「企业管理」。
//        两者字段与操作不同，刻意不混在同一张表里。
// ===================================================================
export interface AccountRow {
  id: number
  // ---- 解封申请 ----
  unbanStatus?: UnbanStatus
  unbanReason?: string
  unbanRequestedAt?: string
  unbanRequestedBy?: string
  unbanReviewRemark?: string
  /** 管理员层级（超级管理员 / 运营管理员），仅管理员账号有值 */
  adminRole?: AdminRole
  // ---- 权限治理（P1/P2，仅管理员账号有值） ----
  /** 配置的模块权限（未配置时按默认值） */
  permissions?: AdminPermission[]
  /** 实际生效的权限（已扣除过期授权） */
  permissionsInEffect?: AdminPermission[]
  /** 临时授权是否已到期（到期即回收） */
  permissionExpired?: boolean
  permissionExpireAt?: string
  readOnly?: boolean
  /** 数据范围：负责区域（空 = 全部） */
  scopeRegions?: Region[]
  lastLoginAt?: string
  lastLoginIp?: string
  /** 登录失败次数 / 锁定截止时间（账号治理页可见，便于排查"为什么登不上"） */
  failedAttempts?: number
  lockedUntil?: string
  mfaEnabled?: boolean
  /** 是否已生成离线恢复码（只显示有无，不显示内容） */
  hasRecoveryCode?: boolean
  username: string
  /** 展示名：个人取昵称，企业取单位名称 */
  displayName: string
  realName?: string
  phone: string
  role: UserRole
  status: AccountStatus
  banReason?: string
  bannedAt?: string
  /** 注销原因与时间 */
  deleteReason?: string
  deletedAt?: string
  createdAt: string
  /** 实名认证状态 */
  identityStatus: IdentityStatus
  /** 管理员层级（仅管理员账号有值）：SUPER 可管理管理员账号 */
  identityRejectReason?: string
  // ---- 实名认证提交的材料（审核人必须能看到） ----
  /** 身份证号（脱敏，完整值需单独鉴权获取） */
  idCardMasked?: string
  /** 身份证人像面（data URL 或 blob URL） */
  idCardFrontUrl?: string
  /** 身份证国徽面（与人像面一起作为实名审核证据） */
  idCardBackUrl?: string
  /** 实名认证提交时间 */
  identitySubmittedAt?: string
  /** 企业专属 */
  company?: string
  creditCode?: string
  contactTitle?: string
  enterpriseStatus?: EnterpriseStatus
  inviteCode?: string
  rejectReason?: string
  // ---- 企业资质提交的材料（审核人必须能看到） ----
  /** 营业执照（副本） */
  licenseUrl?: string
  /** 经办人授权委托书 */
  authLetterUrl?: string
  /** 企业资质提交时间 */
  enterpriseSubmittedAt?: string
  /** 企业已发布资产数 */
  publishedCount?: number
  /** 个人提交的意向数 */
  leadCount?: number
  /** 收藏（关注）的资产数 */
  favoriteCount?: number
  // ---- 注销申请（用户主动发起） ----
  cancelStatus?: CancelStatus
  cancelReason?: string
  cancelRequestedAt?: string
  cancelReviewRemark?: string
  cancelHandledAt?: string
  /** 冷静期剩余天数（申请后 7 天内可撤回） */
  cancelDaysLeft?: number
}

export interface AccountQuery {
  /** true=只看有待确认注销申请的账号 */
  cancelPending?: boolean
  /** true=只看有待确认解封申请的账号 */
  unbanPending?: boolean
  keyword?: string
  status?: '' | AccountStatus
  /** 认证状态筛选（个人=实名，企业=企业资质） */
  verifyStatus?: '' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'NONE'
}






/** 运营管理员代账号发起解封申请（真实模式：POST /api/admin/users/{id}/unban-request） */
export function requestUnban(accountId: number, reason: string): Promise<boolean> {
  return request<void>({
      url: `/admin/users/${accountId}/unban-request`, method: 'post', data: { reason }
    }).then(() => afterMyWrite(true))
}

/**
 * 被封禁账号自助申诉（登录页入口，匿名）。
 * 真实模式凭本人用户名 + 密码提交，服务端只写 unban_status=PENDING，复核仍在后台。
 */
export function requestMyUnban(username: string, password: string, reason: string): Promise<boolean> {
  return request<void>({
      url: '/auth/unban-request', method: 'post',
      data: { username: username.trim(), password, reason }
    }).then(() => true)
}





// ===================================================================
//  后台 · 操作日志（封禁、删除、审核等敏感操作留痕）
// ===================================================================
export type OperationType =
  | 'BAN' | 'UNBAN'
  | 'DELETE_ACCOUNT' | 'RESTORE_ACCOUNT'
  | 'REQUEST_CANCEL' | 'WITHDRAW_CANCEL' | 'REJECT_CANCEL'
  | 'DEAL_ASSET' | 'LOCK_ASSET' | 'RELEASE_LOCK' | 'CANCEL_LEAD' | 'DELETE_INVITE' | 'DELETE_LEAD'
  | 'DELETE_ASSET' | 'RESTORE_ASSET' | 'PURGE_ASSET' | 'BATCH_ASSET'
  | 'REVIEW_ASSET' | 'REVIEW_ENTERPRISE' | 'REVIEW_IDENTITY'
  | 'GENERATE_INVITE' | 'VOID_INVITE'
  | 'BATCH_LEAD'
  | 'SEND_MESSAGE' | 'ADMIN_NOTICE' | 'REMIND_REVIEW' | 'OFFLINE_ASSET'
  | 'AUCTION_SIGNUP' | 'REVIEW_AUCTION_SIGNUP' | 'AUCTION_RESULT' | 'DELETE_AUCTION'
  | 'CONSIGN_APPLY' | 'CONSIGN_ACCEPT' | 'CONSIGN_SUBMIT' | 'REVIEW_CONSIGNMENT'
  | 'CONSIGN_WITHDRAW' | 'CONSIGN_DELETE' | 'CONSIGN_PURGE' | 'CONSIGN_EXPIRE'
  | 'REVEAL'
  | 'CREATE_ADMIN' | 'UPDATE_ADMIN' | 'TOGGLE_ADMIN' | 'FORCE_DISABLE_ADMIN' | 'RESET_ADMIN_PWD' | 'DELETE_ADMIN'
  | 'REQUEST_UNBAN' | 'REVIEW_UNBAN'
  // ---- 权限治理（P0/P1/P2）----
  | 'SECURITY' | 'SECURITY_POLICY'
  | 'APPROVAL_REQUEST' | 'APPROVAL_REVIEW'
  | 'RECOVERY_CODE' | 'RECOVERY' | 'EXPORT_LOGS'
  // ---- 材料查看（v5.65：与"审核通过"分开记，回答"这份证件照被谁打开过"）----
  | 'VIEW_MATERIAL'
  // ---- 审计维护（v5.75：清理旧日志，仅系统管理员）----
  | 'PURGE_LOGS'
  // ---- v5.76：补齐此前后端在写、但前端没登记的类型（否则只能显示原始大写串）----
  | 'SAVE_ASSET' | 'PUBLISH_ASSET' | 'CLOSE_ASSET'
  | 'LEAD_STATUS' | 'LEAD_FOLLOW' | 'DEAL_LEAD'
  | 'REOPEN_AUCTION'
  | 'MFA_BIND' | 'MFA_UNBIND' | 'MFA_RECOVERY_REGENERATE' | 'MFA_RECOVERY_USED'
  | 'RECOVER_SYSTEM' | 'REVOKE_SESSION' | 'JOB_RUN' | 'REGION_IMPORT'
  // ---- 客服工单（v5.80）----
  | 'CS_ASSIGN' | 'CS_REPLY' | 'CS_CLOSE' | 'CS_REOPEN'
  | 'FEATURE_TOGGLE'
  | 'MFA_TRUST_DEVICE' | 'MFA_TRUST_REVOKE'
  | 'PASSWORD_RESET_APPROVE' | 'PASSWORD_RESET_REJECT' | 'PASSWORD_RESET_DONE'
  // ---- v5.107：只读越权尝试的精确类型；未登记动作统一落到 DENIED_WRITE ----
  | 'CHANGE_ASSET_STATUS' | 'APPROVAL_CANCEL' | 'DENIED_WRITE'

export type OperationDomain = 'ADMIN' | 'USER'

export interface OperationLog {
  id: number
  type: OperationType
  /** 日志域：后台管理操作 / 前台用户操作（列表默认看后台） */
  domain?: OperationDomain
  /** 操作对象类型：用户 / 企业 / 资产 */
  targetType: string
  targetName: string
  detail: string
  operator: string
  /** 操作人当时的层级（SUPER / SYSTEM / ADMIN），便于审计判断权限是否越级 */
  operatorRole?: AdminRole
  /** 来源 IP 与 UA（P0：审计必须能还原"谁从哪台设备做了什么"） */
  ip?: string
  ua?: string
  /** 操作前后值（敏感变更必须有 diff，便于回滚与举证） */
  before?: string
  after?: string
  /** 是否成功；只读账号越权尝试被拒为 false */
  success?: boolean
  /** 失败原因（越权尝试时写拒绝文案） */
  errorMsg?: string
  /** 日志只读、不可删除；保留字段便于后端强制约束 */
  immutable?: boolean
  createdAt: string
}


/**
 * 兼容旧调用：登录/刷新后由 user store 触发。
 * 真实模式下审计由服务端写，前端不再维护本地操作人快照，故为空实现。
 */
export function setCurrentOperator(_account?: unknown): void {}





/** 操作日志分页（真实模式：GET /api/admin/logs?page=&size=） */
export function fetchOperationLogsPage(query: {
  type?: '' | OperationType
  domain?: OperationDomain
  keyword?: string
  page?: number
  size?: number
} = {}): Promise<PageData<OperationLog>> {
  const page = query.page ?? 1
  const size = query.size ?? 20
  return request<PageData<OperationLog>>({
      url: '/admin/logs',
      method: 'get',
      params: {
        domain: query.domain,
        type: query.type || undefined,
        keyword: query.keyword || undefined,
        page,
        size
      }
    })
}

/** 日志清理预览结果 */
export interface LogPurgePreview {
  /** 按当前条件会删掉多少条 */
  matched: number
  /** 当前日志总数 */
  total: number
  /** 最早可清理到的时间（服务端按保留期算） */
  earliestAllowed: string
  /** 本次使用的截止时间 */
  cutoff: string
  /** 最少保留天数 */
  minRetentionDays: number
}

/**
 * 日志清理预览（真实模式：GET /api/admin/logs/purge-preview）。
 *
 * 只算不删——清理是不可逆操作，界面必须先让操作者看到"会删多少、还剩多少"，
 * 而不是点完才知道。
 */
export function fetchLogPurgePreview(
  params: { before: string; type?: '' | OperationType }
): Promise<LogPurgePreview> {
  return request<LogPurgePreview>({
      url: '/admin/logs/purge-preview',
      method: 'get',
      params: { before: params.before, type: params.type || undefined }
    })
}

/**
 * 清理日志（真实模式：DELETE /api/admin/logs?before=&type=）。
 *
 * 服务端只允许系统管理员调用，且只能按截止时间删、最近 N 天不可删；
 * 清理动作本身会写一条 `PURGE_LOGS` 记录（该类型永不被删除）。
 */
export function purgeOperationLogs(
  params: { before: string; type?: '' | OperationType }
): Promise<{ deleted: number; total: number }> {
  return request<{ deleted: number; total: number }>({
      url: '/admin/logs',
      method: 'delete',
      params: { before: params.before, type: params.type || undefined }
    })
}

export function fetchOperationLogs(query: { type?: '' | OperationType
  | 'CREATE_ADMIN'
  | 'UPDATE_ADMIN'
  | 'TOGGLE_ADMIN'
  | 'FORCE_DISABLE_ADMIN'
  | 'RESET_ADMIN_PWD'
  | 'DELETE_ADMIN'
  domain?: OperationDomain
  keyword?: string } = {}): Promise<OperationLog[]> {
  return request<PageData<OperationLog>>({
      url: '/admin/logs',
      method: 'get',
      params: {
        domain: query.domain,
        type: query.type || undefined,
        keyword: query.keyword || undefined,
        size: 200
      }
    }).then((r) => r.list ?? [])
}

// ===================================================================
//  用户中心（对应后端 /api/portal/my/**）
// ===================================================================


// --- 收藏 / 关注 ---
// 本地缓存形态与后端一致：都是 (userId, listingId) 维度。
const STORAGE_KEY_FAVORITES = 'asset_platform_mock_favorites'

/** userId → 收藏的 listingId 集合 */
const FAVORITES = new Map<number, Set<number>>()

function loadFavorites() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_FAVORITES)
    if (!raw) return
    const obj = JSON.parse(raw) as Record<string, number[]>
    Object.entries(obj).forEach(([uid, ids]) => {
      FAVORITES.set(Number(uid), new Set(ids))
    })
  } catch {
    /* 解析失败就从空开始 */
  }
}
















loadFavorites()


/** 某个账号的收藏资产（真实模式：归属按 token，忽略 userId） */
export function fetchMyFavorites(userId?: number): Promise<ListingVO[]> {
  return request<ListingVO[]>({ url: '/portal/my/favorites', method: 'get' }).then((rows) => {
      myState.favoriteIds.clear()
      rows.forEach((r) => myState.favoriteIds.add(r.id))
      myState.overview.favoriteCount = rows.length
      return rows
    })
}

/** 是否已收藏（同步：真实模式读状态快照缓存） */
export function isFavorite(listingId: number, userId?: number): boolean {
  return myState.favoriteIds.has(listingId)
  }

/** 收藏 / 取消收藏（真实模式归属按 token，返回最新状态与总数） */
export function toggleFavorite(
  listingId: number,
  userId?: number
): Promise<{ favorited: boolean; total: number }> {
  return request<{ favorited: boolean; total: number }>({
      url: `/portal/my/favorites/${listingId}/toggle`,
      method: 'post'
    }).then((res) => {
      markFavorite(listingId, res.favorited, res.total)
      return afterMyWrite(res)
    })
}

/**
 * 收藏数：口径必须与「我的关注」列表一致
 * 列表只展示已上架且未删除的资产，计数却统计全部的话，
 * 就会出现"角标 9 个、点进去只有 5 个"。
 */
export function favoriteCountOf(userId?: number): number {
  return myState.overview.favoriteCount
  }


/** 我对某个标的的意向（真实模式：GET /api/portal/my/leads/{listingId}） */
export function fetchMyLeadOfListing(listingId: number, userId?: number): Promise<LeadVO | null> {
  return request<LeadVO | null>({
      url: `/portal/my/leads/${listingId}`,
      method: 'get'
    }).then((lead) => lead || null)
}

/** 某资产的有效意向人数（按线索实时统计，不含已取消） */
export function leadCountOf(listingId: number): number {
  return myState.leadCounts.get(listingId) || 0
  // INVALID = 无效线索（重复/虚假），不计入"有意向人数"
  }

/** 某账号对该资产提交过几次意向（用于"第 N 次"与历史展示） */
export function myLeadTimesOf(listingId: number, userId?: number): number {
  return myState.myLeadTimes.get(listingId) || 0
  }

/**
 * 用户取消自己的意向
 * 仅允许取消进行中的线索（已成交/已关闭的不能取消），按账号归属校验。
 */
export function cancelMyLead(leadId: number, userId?: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/leads/${leadId}/cancel`, method: 'post' })
      .then(() => afterMyWrite(true))
}

/** 后台删除线索（逻辑删除，保留数据备查） */
export function deleteLead(leadId: number, reason?: string): Promise<unknown> {
  return request<void>({ url: `/admin/leads/${leadId}`, method: 'delete' })
}



/** 后台批量删除线索 */
export function batchDeleteLeads(ids: number[], reason?: string): Promise<{ count: number }> {
  return request<void>({
      url: '/admin/leads/batch-delete',
      method: 'post',
      data: { ids }
    }).then(() => ({ count: ids.length }))
}


/** 用户删除自己的意向（从「我的意向」移除） */
export function deleteMyLead(leadId: number, userId?: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/leads/${leadId}`, method: 'delete' })
      .then(() => afterMyWrite(true))
}

/** 某资产被收藏的次数（展示 "N 人关注"） */
export function listingFavoriteCount(listingId: number): number {
  return myState.favoriteCounts.get(listingId) || 0
  }

// --- 浏览历史 ---
export interface HistoryItem {
  listingId: number
  title: string
  publishType: PublishType
  coverUrl: string
  viewedAt: string
}

/** 记录一次浏览（详情页 fire-and-forget；归属由服务端按 token 判定） */
export function recordView(listingId: number): void {
  void request<void>({ url: `/portal/my/history/${listingId}`, method: 'post' })
    .catch(() => { /* 浏览记录失败不应影响详情页 */ })
}



export function fetchMyHistory(userId?: number): Promise<HistoryItem[]> {
  return request<HistoryItem[]>({ url: '/portal/my/history', method: 'get' })
      .then((rows) => rows.map((h) => ({ ...h, coverUrl: h.coverUrl || '' })))
}

/** 清空我的浏览记录 */
export function clearHistory(userId?: number): Promise<boolean> {
  return request<void>({ url: '/portal/my/history', method: 'delete' })
      .then(() => afterMyWrite(true))
}

// --- 系统消息 ---
export type MessageType = 'SYSTEM' | 'LEAD' | 'AUCTION' | 'ENTERPRISE' | 'IDENTITY'

export interface MessageItem {
  id: number
  /** 接收人账号ID：消息按用户归属，避免不同角色看到彼此的消息 */
  userId: number
  type: MessageType
  title: string
  content: string
  read: boolean
  createdAt: string
  /** 关联跳转 */
  link?: string
  /** 逻辑删除：用户删除的站内信不再展示 */
  deleted?: boolean
}




// ===================================================================
//  后台协同消息（管理员 ↔ 管理员）
//
//  为什么单独一套数据：
//   之前「解封申请 / 注销申请 / 资产待审 / 锁定提醒」都走 pushMessage(1, ...)
//   发给超管的前端「个人中心 → 系统消息」，链接还指向 /admin/**。
//   结果：用户端消息里混进后台通知、超管不看个人中心就收不到、
//   工作台待办又重复一遍。现在物理隔离：
//     · MESSAGES      → 只给个人 / 企业用户
//     · ADMIN_NOTICES → 只在后台顶栏「协同消息」出现
// ===================================================================
export type AdminNoticeKind =
  | 'UNBAN' | 'ASSET_REVIEW' | 'CANCEL' | 'LOCK' | 'CONSIGNMENT' | 'CS' | 'MANUAL' | 'SECURITY'

/** 接收范围：仅超管 / 仅运营管理员 / 全部管理员 */
export type AdminNoticeTarget = 'SYSTEM' | 'SUPER' | 'ADMIN' | 'ALL'

export interface AdminNotice {
  id: number
  kind: AdminNoticeKind
  title: string
  content: string
  link?: string
  /** 系统自动事件为「系统」，手动发送为操作人昵称 */
  from: string
  fromRole?: AdminRole
  /** 发送人账号 ID（来自 created_by）：系统通知为空，用于判断能否回复 */
  fromAccountId?: number | null
  target: AdminNoticeTarget
  /**
   * 定向接收人（账号 ID）。为空 = 按 target 层级广播。
   * 用于「权限变更通知被操作人」「新设备登录提醒本人」这类只该本人看到的系统消息。
   */
  toAccountIds?: number[]
  /** 已读人：按操作人隔离，避免 A 标记已读后 B 也看不到未读 */
  readBy: string[]
  createdAt: string
}








/**
 * 管理员主动给其他管理员发协同消息。
 *
 * 三种口径：
 *   · 按层级广播（target = ALL / SYSTEM / SUPER / ADMIN）
 *   · 指定接收人（toAccountIds），用于一对一沟通，例如「这份资质请你复核」
 *   · 两者同时给时**以指定人为准**：避免出现"以为只发给了张三，其实全员都收到"
 */
export function sendAdminNotice(
  title: string,
  content: string,
  target: AdminNoticeTarget,
  toAccountIds?: number[],
  /** 回复的原消息 ID：非空时服务端锁定接收人为原发送人，忽略 target/toAccountIds */
  replyTo?: number
) {
  return request({
      url: '/admin/notices',
      method: 'post',
      data: { title, content, target, toAccountIds, replyTo }
    })
}

/** 发送协同消息时的可选接收人（只返回启用中的管理员，不含手机号等敏感信息） */
export interface AdminContact {
  id: number
  username: string
  displayName: string
  adminRole: AdminRole
}

export function fetchAdminContacts(): Promise<AdminContact[]> {
  return request<AdminContact[]>({ url: '/admin/notices/contacts', method: 'get' })
}

export type AdminNoticeView = AdminNotice & { read: boolean }

/** 未读数缓存：顶栏角标在多个位置同步读取，真实模式由 fetchAdminNoticeUnread 刷新 */
let adminNoticeUnreadCache = 0

export function fetchAdminNotices(): Promise<AdminNoticeView[]> {
  return request<AdminNoticeView[]>({ url: '/admin/notices', method: 'get' })
}


/**
 * 拉取未读数并刷新缓存（真实模式：GET /api/admin/notices/unread-count）。
 *
 * 顶栏角标必须是服务端口径：本地缓存只负责渲染，不参与判定，
 * 否则「A 标记已读」会让 B 的角标也一起变——已读是按人隔离的。
 */
export async function fetchAdminNoticeUnread(): Promise<number> {
    const result = await request<{ count: number }>({
    url: '/admin/notices/unread-count',
    method: 'get'
  })
  adminNoticeUnreadCache = result?.count ?? 0
  return adminNoticeUnreadCache
}

export function markAdminNoticeRead(id: number) {
  return request({ url: `/admin/notices/${id}/read`, method: 'put' })
}

export function markAllAdminNoticesRead() {
  return request({ url: '/admin/notices/read-all', method: 'put' })
}

/** 清空已读：只从本人列表隐藏，不影响其他管理员（服务端按 token 归属） */
export function clearAdminNoticesRead(): Promise<{ count: number }> {
  return request({ url: '/admin/notices/read-clear', method: 'put' })
}

/** 当前用户的消息（真实模式：服务端按 token 归属过滤，忽略 userId） */
export function fetchMyMessages(userId: number): Promise<MessageItem[]> {
  return request<MessageItem[]>({ url: '/portal/my/messages', method: 'get' })
}

// ===================================================================
//  法拍开拍提醒
//  用户订阅某个法拍场次后，在开拍前（默认 3 天内）自动收到站内信提醒
// ===================================================================
/** 提前提醒的天数阈值 */
export const AUCTION_LEAD_DAYS = 3





/** 是否已订阅开拍提醒（同步：读状态快照缓存，归属由 token 决定） */
export function isAuctionReminded(listingId: number, _userId?: number): boolean {
  return myState.reminderIds.has(listingId)
}


/**
 * 到期的提醒立即推送（订阅时、以及每次进入应用时调用）
 * 返回本次新推送的条数
 */
export function dispatchAuctionReminders(_userId?: number): number {
  // 服务端按 (user, listing, auction_time) 幂等补推；返回值仅兼容旧签名
  void request<void>({ url: '/portal/my/auction-reminders/dispatch', method: 'post' })
    .catch(() => { /* 未登录 / 网络失败时静默 */ })
  return 0
}

/** 订阅 / 取消开拍提醒 */
export function setAuctionReminder(
  listingId: number,
  userId: number | undefined,
  enabled: boolean
): Promise<{ enabled: boolean }> {
  return request<{ enabled: boolean }>({
      url: `/portal/my/auction-reminders/${listingId}`,
      method: 'post',
      data: { enabled }
    }).then((res) => {
      markReminder(listingId, res.enabled)
      return afterMyWrite(res)
    })
}

/** 删除单条站内信（真实模式：服务端按 token 归属校验） */
export function deleteMessage(id: number, userId?: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/messages/${id}`, method: 'delete' })
      .then(() => afterMyWrite(true))
}

/** 清空站内信（默认只清已读，避免误删未读） */
export function clearMyMessages(userId: number, onlyRead = true): Promise<{ count: number }> {
  return request<{ count: number }>({
      url: '/portal/my/messages/clear',
      method: 'post',
      params: { onlyRead }
    }).then((res) => afterMyWrite(res))
}

export function markMessageRead(id: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/messages/${id}/read`, method: 'put' })
      .then(() => afterMyWrite(true))
}

export function markAllMessagesRead(userId: number): Promise<boolean> {
  return request<void>({ url: '/portal/my/messages/read-all', method: 'put' })
      .then(() => afterMyWrite(true))
}

/** 个人中心概览统计（真实模式复用 /portal/my/state，顺带 hydrate 同步读缓存） */
export function fetchMyOverview(accountId: number): Promise<MyOverview> {
  return request<MyStateSnapshot>({ url: '/portal/my/state', method: 'get' })
      .then((snapshot) => {
        applyMyState(snapshot)
        return overviewFromState()
      })
}

// -------------------------------------------------------------------
// 认证中心
// -------------------------------------------------------------------






// ===================================================================
//  二、前台接口（对应后端 /api/portal/**）
// ===================================================================
export interface ListingQuery {
  publishType?: PublishType
  /** 资产管理列表排除法拍（法拍由「法拍管理」页按场次展示） */
  excludeForeclosure?: boolean
  category?: AssetCategory
  /** 旧版单级地区（兼容保留） */
  region?: Region
  /** 三级行政区划筛选：优先用最细一级 */
  provinceCode?: string
  cityCode?: string
  districtCode?: string
  keyword?: string
  priceMin?: number
  priceMax?: number
  sort?: 'latest' | 'priceAsc' | 'priceDesc' | 'hot'
  page?: number
  size?: number
  /** 后台使用：是否包含草稿与已关闭 */
  includeAll?: boolean
  status?: string
}

export interface PageData<T> {
  list: T[]
  total: number
  page: number
  size: number
}


/**
 * 资产大厅列表（真实模式：GET /api/portal/listings）
 *
 * 服务端只返回对外可见状态（已发布 / 已锁定 / 已成交），分类、三级地区、
 * 关键词都先落到 asset 表再收敛 asset_id，价格按发布形式各用各的列比较。
 *
 * `includeAll` 只对后台列表有意义；真实模式的后台列表走
 * `fetchAdminListings`，两者不共用接口。
 */
export function fetchListings(query: ListingQuery = {}): Promise<PageData<ListingVO>> {
  return request<PageData<ListingVO>>({
      url: '/portal/listings',
      method: 'get',
      params: {
        publishType: query.publishType,
        category: query.category,
        region: query.region,
        provinceCode: query.provinceCode,
        cityCode: query.cityCode,
        districtCode: query.districtCode,
        keyword: query.keyword,
        priceMin: query.priceMin,
        priceMax: query.priceMax,
        sort: query.sort,
        page: query.page,
        size: query.size,
        status: query.status
      }
    })
}




/**
 * 资产详情
 * @param viewerId 当前查看者账号ID
 *
 * 规则：上架（PUBLISHED）的资产所有人都能看；
 *      草稿 / 待审核 / 已驳回 / 已下架 **只有发布方自己**能打开（用于"预览"），
 *      其他人访问视为不存在（前台不会因此看到未审核内容）。
 */
export function fetchListingDetail(
  id: number,
  viewerId?: number
): Promise<ListingVO | undefined> {
  return request<ListingVO>({ url: `/portal/listings/${id}`, method: 'get' })
      // 404 在旧契约里就是「看不到这条资产」（草稿/已下架/不存在），
      // 详情页据此渲染空态；其它错误照常抛出，别把 500 也吞成"不存在"
      .catch((e) => {
        if ((e as { status?: number }).status === 404) return undefined
        throw e
      })
}


/** 相关推荐（真实模式：GET /api/portal/listings/{id}/related，同发布形式、同类或同地区） */
export function fetchRelated(id: number, size = 3): Promise<ListingVO[]> {
  return request<ListingVO[]>({
      url: `/portal/listings/${id}/related`,
      method: 'get',
      params: { size }
    })
}


/** 提交意向（对应 POST /api/portal/leads） */
export interface LeadForm {
  listingId: number
  leadType: LeadType
  contactName: string
  contactPhone: string
  company?: string
  intentPrice?: number
  remark?: string
}

export interface LeadForm {
  listingId: number
  leadType: LeadType
  contactName: string
  contactPhone: string
  company?: string
  intentPrice?: number
  remark?: string
  /**
   * 提交人账号ID（必填）
   * 意向必须绑定登录账号：既用于「我的意向」，也避免同手机号代填导致归属混乱。
   * 后端对应 lead.user_id 外键。
   */
  userId?: number
}

/**
 * 提交意向（真实模式：POST /api/portal/leads）
 *
 * 服务端负责：归属账号取自 token（请求体里没有 userId）、24 小时去重、
 * 法拍与已成交拦截、生成线索号、`listing.lead_count` 自增。
 * 前端的这些校验只是双保险，权威判定在服务端。
 */
export function submitLead(form: LeadForm): Promise<{ leadNo: string }> {
  return request<LeadVO>({
      url: '/portal/leads',
      method: 'post',
      data: {
        listingId: form.listingId,
        leadType: form.leadType,
        contactName: form.contactName,
        contactPhone: form.contactPhone,
        company: form.company,
        intentPrice: form.intentPrice,
        remark: form.remark
      }
    }).then((lead) => ({ leadNo: lead.leadNo }))
}


// ===================================================================
//  法拍领域实体（v5.5 重构）
//
//  · 报名走 auction_signup，不再写 lead(lead_type=BID)
//  · 场次是实体，状态由报名/开拍时间窗推导，不再由列表投影硬编码 SIGNUP
//  · 成交结果由法院裁定录入，法拍记录永不进入 LOCKED / DEALT
//  · 三类业务共用 asset 主数据，但法拍的条款/报名/结果独立成实体




/** 状态由时间窗 + 结果推导，不再硬编码 */

const AUCTION_STATUS_LABELS: Record<AuctionSessionStatus, string> = {
  ANNOUNCED: '公告中', SIGNUP_OPEN: '报名中', SIGNUP_CLOSED: '报名已截止',
  AUCTION_ONGOING: '已开拍', ENDED: '已结束'
}
const AUCTION_SIGNUP_LABELS: Record<AuctionSignupStatus, string> = {
  PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回', CANCELED: '已取消'
}




/** 由 listingId 找到当前场次（详情页用） */



export interface AuctionSignupForm {
  sessionId: number
  userId?: number
  realName: string
  phone: string
  idCard: string
  company?: string
  remark?: string
}







/** 发布 / 编辑法拍时同步场次条款（服务端事务内完成） */

export { AUCTION_STATUS_LABELS, AUCTION_SIGNUP_LABELS }


export function fetchMyLeads(userId?: number): Promise<LeadVO[]> {
  return request<LeadVO[]>({ url: '/portal/my/leads', method: 'get' })
}

/**
 * 用户端「意向资产」：把「我」对同一资产的多次提交合并成一个资产组
 *
 * 为什么用户端也要聚合：
 *  - 同一资产允许超过 24 小时后「再次提交」，锁定也会生成线索，所以一个资产会有多条记录；
 *  - 页面本身叫「意向资产」，按条平铺会让同一套房出现多张卡，且各自状态不同，用户不知道该看哪张。
 * 与后台的区别：这里只服务「我的进度」，不统计待跟进、不做运营漏斗。
 */
export type MyLeadGroupState = 'ACTIVE' | 'DEAL' | 'SOLD' | 'CANCELLED' | 'INVALID'

export interface MyLeadGroupVO {
  listingId: number
  listingTitle: string
  publishType: PublishType
  coverUrl?: string
  categoryLabel?: string
  area?: number
  regionText?: string
  priceText?: string
  listingStatus?: ListingStatus
  listingDeleted?: boolean
  /** 我的全部提交记录（时间倒序） */
  leads: LeadVO[]
  /** 仍在进行中的那条（NEW / FOLLOWING / VALID），没有则为 null */
  activeLead: LeadVO | null
  /** 该资产组对「我」的最终状态 */
  state: MyLeadGroupState
  latestAt: string
  /** 我在这套资产上提交过几次 */
  totalRecords: number
  dealCount: number
  closedCount: number
}



/** 我的意向资产（服务端按 token 聚合） */
export function fetchMyLeadGroups(userId?: number): Promise<MyLeadGroupVO[]> {
  return request<MyLeadGroupVO[]>({ url: '/portal/my/lead-groups', method: 'get' })
}

// ===================================================================
//  三、后台接口（对应后端 /api/admin/**）
// ===================================================================
export interface LeadQuery {
  status?: LeadStatus
  leadType?: LeadType
  publishType?: PublishType
  keyword?: string
  /** 只看某个标的的全部意向（线索详情页使用） */
  listingId?: number
  /** 排序：最新在前（默认）/ 最早在前 / 出价高在前 */
  sort?: 'latest' | 'oldest' | 'price'
  page?: number
  size?: number
}

export function fetchLeads(query: LeadQuery = {}): Promise<PageData<LeadVO>> {
  return request<PageData<LeadVO>>({
      url: '/admin/leads',
      method: 'get',
      params: {
        listingId: query.listingId,
        keyword: query.keyword,
        status: query.status,
        leadType: query.leadType,
        publishType: query.publishType,
        sort: query.sort,
        page: query.page,
        size: query.size
      }
    })
}


/** 线索统计（真实模式：GET /api/admin/lead-stats，口径与列表一致） */
export function fetchLeadStats() {
  return request<{
      total: number; pending: number; following: number; valid: number
      deal: number; todayNew: number; groups: number
    }>({ url: '/admin/lead-stats', method: 'get' })
}


/**
 * 标的线索聚合卡片（后台线索管理的主视图）
 *
 * 为什么按标的聚合：运营的动作单位是「处置这套资产」，而不是「处理这条记录」。
 * 同一个资产有 5 个人问，正确做法是横向比较后择优跟进，而不是在 5 行表格里翻找。
 */
export interface LeadGroupVO {
  listingId: number
  listingTitle: string
  publishType: PublishType
  coverUrl?: string
  categoryLabel?: string
  area?: number
  regionText?: string
  address?: string
  /** 展示用价格文案（出售=售价 / 招商=租金 / 法拍=起拍价） */
  priceText?: string
  listingStatus?: ListingStatus
  /** 标的已进回收站：线索仍需跟进，但卡片要提示 */
  listingDeleted?: boolean
  /** 成交时间与备注（成交后详情页要明确「谁成交的、何时、什么条件」） */
  dealtAt?: string
  dealRemark?: string
  ownerName?: string
  /** 当前筛选条件下的线索数（卡片上的数字） */
  total: number
  /** 该标的全部线索数（不受筛选影响） */
  totalAll: number
  pending: number
  following: number
  valid: number
  deal: number
  /** 最近一条线索时间 */
  latestAt: string
  /** 最近一条线索（卡片上展示"谁刚来过"） */
  latestLead?: LeadVO
}

export interface LeadGroupQuery {
  keyword?: string
  status?: LeadStatus | ''
  leadType?: LeadType | ''
  publishType?: PublishType | ''
  /** 只看还有「新线索」没联系的标的 —— 运营每天的主战场 */
  onlyPending?: boolean
  sort?: 'pending' | 'latest' | 'leads'
  page?: number
  size?: number
}



/**
 * 后台线索管理 · 卡片列表
 *
 * 口径说明（与列表视图一致，文档 06 §8 已登记后端实现要求）：
 * - 已删除线索一律不计；
 * - 筛选项作用于「线索」，卡片只展示至少有 1 条命中线索的标的；
 * - 卡片上的数字是命中条数，另用 totalAll 展示该标的全部条数，
 *   避免"筛选后数字不变"的困惑。
 */
export function fetchLeadGroups(query: LeadGroupQuery = {}): Promise<PageData<LeadGroupVO>> {
  return request<PageData<LeadGroupVO>>({
      url: '/admin/lead-groups',
      method: 'get',
      params: {
        keyword: query.keyword,
        status: query.status,
        leadType: query.leadType,
        publishType: query.publishType,
        onlyPending: query.onlyPending,
        sort: query.sort,
        page: query.page,
        size: query.size
      }
    })
}


/** 单个标的的线索聚合（真实模式：GET /api/admin/lead-groups/{listingId}） */
export function fetchLeadGroup(listingId: number): Promise<LeadGroupVO | undefined> {
  return request<LeadGroupVO | null>({
      url: `/admin/lead-groups/${listingId}`,
      method: 'get'
    }).then((group) => group || undefined)
}


/**
 * 变更线索状态（真实模式：PUT /api/admin/leads/{id}/status）
 *
 * 服务端只接受 FOLLOWING / VALID / INVALID：成交必须走 `dealByLead`，
 * 否则会出现「线索已成交、资产还在售」的矛盾状态。
 * 带跟进内容时会额外写一条跟进记录（跟进方式的中文标签在这里转成枚举码）。
 */
export function updateLeadStatus(
  id: number,
  status: LeadStatus,
  followContent?: string,
  followType = 'PHONE'
): Promise<unknown> {
  return (async () => {
      await request<void>({
        url: `/admin/leads/${id}/status`,
        method: 'put',
        data: { status }
      })
      if (followContent && followContent.trim()) {
        await request<void>({
          url: `/admin/leads/${id}/follow`,
          method: 'post',
          data: { content: followContent.trim(), followType: leadFollowCode(followType) }
        })
      }
    })()
}

/** 跟进方式：库里只存英文码，中文只在界面出现（历史数据里两种写法都有，读的时候都要认） */
export const LEAD_FOLLOW_TYPE_LABELS: Record<string, string> = {
  PHONE: '电话', WECHAT: '微信', VISIT: '到访', OTHER: '其他',
  电话: '电话', 微信: '微信', 到访: '到访', 其他: '其他'
}

export function leadFollowLabel(value?: string): string {
  if (!value) return '其他'
  return LEAD_FOLLOW_TYPE_LABELS[value] || value
}

/** 中文 / 英文码统一成入库用的码，认不出来的落 OTHER */
export function leadFollowCode(value?: string): string {
  const raw = (value || '').trim()
  const map: Record<string, string> = {
    PHONE: 'PHONE', WECHAT: 'WECHAT', VISIT: 'VISIT', OTHER: 'OTHER',
    电话: 'PHONE', 微信: 'WECHAT', 到访: 'VISIT', 其他: 'OTHER'
  }
  return map[raw] || map[raw.toUpperCase()] || 'OTHER'
}


/** 工作台统计字段（后端 GET /admin/dashboard 返回） */
export interface DashboardVO {
  assetOnline: number
  assetDraft: number
  assetTotal: number
  assetPendingReview: number
  userPendingVerify: number
  entPendingVerify: number
  bannedCount: number
  unbanPendingCount: number
  cancelPendingCount: number
  assetDeleted: number
  leadTotal: number
  leadNew: number
  leadFollowing: number
  leadValid: number
  leadDeal: number
  leadInvalid: number
  auctionSignup: number
  convertRate: number
  totalArea: number
  recentLeads: LeadVO[]
}

/** 工作台统计（GET /api/admin/dashboard） */
export function fetchDashboard(): Promise<DashboardVO> {
  return request<DashboardVO>({
      url: '/admin/dashboard',
      method: 'get'
    })
}



/**
 * 资产侧「标记成交」（真实模式：PUT /api/admin/listings/{id}/deal）
 *
 * 服务端在一个事务里改发布状态、关闭同标的进行中线索、通知各方并写审计。
 * 状态变更由服务端裁决，前端不维护本地资产数组。
 */
export function dealListing(id: number, remark?: string) {
  return request({
      url: `/admin/listings/${id}/deal`,
      method: 'put',
      data: { remark, fromLock: false }
    })
}

// ===================================================================
//  抢先成交（用户先到先得锁定资产）
//
//  为什么不是"点一下就成交"：
//    成交涉及资金与合同，必须由运营确认。但多个用户同时看中同一资产时，
//    需要"先到先得"的确定性 —— 所以设计成「锁定 → 运营确认 → 成交」：
//      · 第一位点击的用户锁定期内独占（其他人无法再提交意向）
//      · 锁定期 24 小时，超时自动释放，避免恶意占坑
//      · 同一用户同时最多锁定 1 个资产，防止批量占坑
// ===================================================================
/** 锁定期（小时） */
export const LOCK_HOURS = 24


/**
 * 用户抢先锁定资产（真实模式：POST /api/portal/listings/{id}/lock）
 *
 * 服务的判定全部在服务端：实名、法拍拒绝、一人一锁、并发条件更新。
 * 前端只负责在成功后重新拉详情——不要用本地已知状态推算"锁成功了"。
 */
export function lockListingByUser(listingId: number, userId: number | undefined, remark?: string) {
  return request({ url: `/portal/listings/${listingId}/lock`, method: 'post', data: { remark } })
}

/** 用户取消自己的锁定 */
export function cancelMyLock(listingId: number, userId?: number) {
  return request({ url: `/portal/listings/${listingId}/lock/cancel`, method: 'post' })
}

/**
 * 标记成交（真实模式：PUT /api/admin/leads/{id}/deal）
 *
 * 服务端在一个事务里同时：线索 → DEAL、发布 → DEALT、同标的其他进行中线索 → CLOSED。
 * 法拍标的一律拒绝——成交结果只能由法院裁定录入。
 */
export function dealByLead(leadId: number, remark?: string): Promise<unknown> {
  return request<void>({
      url: `/admin/leads/${leadId}/deal`,
      method: 'put',
      data: { remark }
    })
}



/**
 * 用户抢先锁定后由运营确认成交（真实模式：PUT /api/admin/listings/{id}/deal，fromLock=true）
 *
 * 服务端会把锁定人的线索置 DEAL、其余进行中线索 CLOSED，
 * 并清掉锁定字段，保证「已成交」不会和「在售/跟进中」同时出现。
 */
export function confirmLockedDeal(id: number, remark?: string) {
  return request({
      url: `/admin/listings/${id}/deal`,
      method: 'put',
      data: { remark, fromLock: true }
    })
}

/** 运营释放锁定（真实模式：POST /api/admin/listings/{id}/release-lock） */
export function releaseLock(id: number, reason?: string) {
  return request({ url: `/admin/listings/${id}/release-lock`, method: 'post', data: { reason } })
}

/** 扫描超时锁定并自动释放（启动/进入应用时调用；真实模式交给服务端，幂等） */
export function expireLocks(): number {
  void request({ url: '/portal/my/locks/expire', method: 'post' }).catch(() => {})
  return 0
  }

/** 发布主体：区分企业自发布 / 个人委托（平台代发）/ 平台自营，用于卡片标识与上架权限 */
export type ListingOwnerKind = 'PLATFORM' | 'ENTERPRISE' | 'CONSIGNMENT' | 'USER'

export function listingOwnerKind(
  l: Pick<ListingVO, 'ownerAccountId' | 'publishSource' | 'ownerKind'>
): ListingOwnerKind {
  if (l.publishSource === 'CONSIGNMENT') return 'CONSIGNMENT'
  // 发布方由服务端判定后下发；缺字段时兜底为平台
  return l.ownerKind || 'PLATFORM'
}

export const LISTING_OWNER_LABELS: Record<ListingOwnerKind, string> = {
  PLATFORM: '平台自营',
  ENTERPRISE: '企业发布',
  CONSIGNMENT: '个人委托',
  USER: '个人账号（历史）'
}




// ===================================================================
//  资产审核（后台：/api/admin/listings/review/**）
//  企业自主发布的资产必须经平台审核后才能上架，防止发布不实信息
// ===================================================================


/** 审核队列类型：企业资质 / 实名认证 / 资产上架 */
export type ReviewQueueType = 'identity' | 'enterprise' | 'asset'

export interface ReviewQueueRow {
  id: number
  type: ReviewQueueType
  /** 主要识别信息：企业名 / 姓名 / 资产标题 */
  title: string
  /** 辅助信息：信用代码、手机号、发布方等 */
  subtitle: string
  submittedAt?: string
  /** 已等待小时数（越大越该先处理，列表按它倒序） */
  waitHours: number
  /** 附加提示：如「企业资质同时待审」 */
  extra?: string
}




// ===================================================================
//  个人委托资产处置（v5.9）
//
//  自然人委托平台（资产处置公司）代为出售 / 招商。与企业「自行发布」是两条
//  独立链路：企业自助发布 → 平台审核；个人提交委托 → 平台核验权属与授权 →
//  由平台生成 listing 并上架。个人不得直接调用 saveListing 发布。











/** 审核中心角标：待受理的申请 + 待审核的正式委托 */

export interface ConsignmentForm {
  userId?: number
  type: ConsignmentType
  title: string
  assetCode: string
  category: AssetCategory
  region?: Region
  provinceCode?: string
  cityCode?: string
  districtCode?: string
  regionPath?: string
  address: string
  area?: number
  expectedPrice?: number
  expectedRent?: number
  ownershipDocs: string[]
  authorizationDoc: string
  hasCoOwner: boolean
  coOwnerConsent?: string
  consignStart: string
  consignEnd: string
  remark?: string
}


















/**
 * 督促发布主体自行提交审核（真实模式：POST /api/admin/listings/{id}/remind-review）。
 * 提交审核是发布方对信息真实性负责的意思表示，平台后台不得代交：
 * 只发送站内信提醒 + 写审计日志，资产状态保持草稿 / 驳回不变。
 * 24 小时内不重复催办，避免刷屏（防重时间真实模式由服务端记录）。
 */
export function remindListingReview(id: number) {
  return request<void>({
      url: `/admin/listings/${id}/remind-review`,
      method: 'post'
    }).then(() => true)
}



// ===================================================================
//  后台 · 资产删除（逻辑删除 → 回收站，可恢复或彻底删除）
// ===================================================================


/**
 * 彻底删除（不可恢复，真实模式：DELETE /api/admin/listings/{id}/purge）
 * 仅系统管理员 / 超管；只能删回收站里的记录；服务端会同时清理收藏 / 浏览 / 开拍提醒，
 * 有关联成交线索时拒绝（成交凭证需可追溯）。
 */
export function purgeListing(id: number) {
  return request<void>({
      url: `/admin/listings/${id}/purge`,
      method: 'delete'
    }).then(() => true)
}

/**
 * 批量彻底删除（清空回收站，真实模式：POST /api/admin/listings/batch-purge）。
 * 服务端逐条处理：部分失败不回滚，返回实际删除条数与被跳过原因。
 */
export function purgeListings(ids: number[]): Promise<{ purged: number; skipped: Array<{ id: number, reason: string }> }> {
  return request<{ purged: number, skipped: Array<{ id: number, reason: string }> }>({
      url: '/admin/listings/batch-purge',
      method: 'post',
      data: { ids }
    })
}


/** 注销冷静期（天）：期间可撤回，后台也可据此判断是否已过冷静期 */
export const CANCEL_COOLING_DAYS = 7





/** 申请注销账号（真实模式：只置 PENDING，复核仍在后台） */
export function requestAccountCancel(accountId: number, reason: string): Promise<boolean> {
  return request<void>({
      url: '/portal/my/cancel-request', method: 'post', data: { reason }
    }).then(() => afterMyWrite(true))
}

/** 撤回注销申请（真实模式：按 token 归属） */
export function withdrawAccountCancel(accountId: number): Promise<boolean> {
  return request<void>({ url: '/portal/my/cancel-withdraw', method: 'post' })
      .then(() => afterMyWrite(true))
}




// ===================================================================
//  短信验证码（/api/auth/sms/**）
//  服务端生成、下发短信、校验并限流；通道未接入时入口锁定并展示原因。
// ===================================================================
export type SmsScene = 'REGISTER' | 'LOGIN' | 'RESET_PASSWORD' | 'BIND_PHONE' | 'CHANGE_PASSWORD'

interface SmsRecord {
  phone: string
  scene: SmsScene
  code: string
  expireAt: number
  /** 已尝试次数，防止暴力猜码 */
  attempts: number
  used: boolean
}

const SMS_STORE: SmsRecord[] = []


// -------------------------------------------------------------------
//  图形验证码（v5.35 起注册页使用，短信通道暂不支持）
//
//  服务端生成图片 + 一次性 token，前端只拿图片、绝不拿答案；
//  校验在服务端完成且一次失效，见《06-后端待实现清单》A7/A8。
// -------------------------------------------------------------------
export interface ImageCaptcha {
  id: string
  /** 验证码文本（真实模式恒为空，答案只存服务端） */
  text?: string
  /** 真实模式：服务端渲染好的 data URL，直接放进 <img src> */
  image?: string
  expireSeconds: number
}






/** 生成图形验证码（真实模式：GET /api/auth/captcha，答案留在服务端） */
export function generateImageCaptcha(): Promise<ImageCaptcha> {
  return request<ImageCaptcha>({ url: '/auth/captcha', method: 'get' })
}


/**
 * 供表单失焦时校验；注册成功后才真正消费。
 *
 * 真实模式调 POST /api/auth/captcha/verify：服务端只校验不销毁，
 * 否则用户输错一个字就得重新看图。
 */
export function verifyImageCaptcha(
  id: string,
  input: string
): Promise<{ valid: boolean; message: string }> {
  return request<{ valid: boolean; message: string }>({
      url: '/auth/captcha/verify',
      method: 'post',
      data: { id, code: input }
    })
}

/**
 * 短信通道状态（v5.99）。
 *
 * 前端据此决定「输入框可用」还是「锁住并显示原因」：
 * 未接入通信服务商时 `configured=false`，`reason` 是后端下发的人话原因。
 * 接上通道后无需改前端，状态自然变成可用。
 */
export interface SmsChannel {
  configured: boolean
  /** 通道名（排障用，界面可不展示） */
  provider?: string
  /** 不可用原因，直接展示给用户 */
  reason?: string
  codeMinutes: number
  resendSeconds: number
}

/** 账号类型展示配置（命名与能力标签由后端统一下发） */
export interface AccountProfile {
  code: 'PERSONAL' | 'ENTERPRISE'
  name: string
  badge: string
  tagline: string
  capabilities: string[]
}

export function fetchAccountProfiles(): Promise<AccountProfile[]> {
  return request<{ profiles: AccountProfile[] }>({
    url: '/auth/account-profiles', method: 'get'
  }).then((r) => r.profiles || [])
}

export function fetchSmsChannel(): Promise<SmsChannel> {
  return request<SmsChannel>({ url: '/auth/sms/channel', method: 'get' })
}

/**
 * 发送短信验证码
 *
 * 真实接口**不返回验证码**，只告诉前端有效期与冷却时间；
 * 通道未接入时入口锁定并展示服务端下发的原因。
 * 通道未接入时后端会返回明确原因，前端入口应处于锁定状态。
 */
export function sendSmsCode(
  phone: string,
  scene: SmsScene = 'REGISTER'
): Promise<{ success: boolean; expireSeconds: number; resendSeconds: number }> {
  return request<{ success: boolean; expireSeconds: number; resendSeconds: number }>({
      url: '/auth/sms/send',
      method: 'post',
      data: { phone, scene }
    })
}


/** 校验短信验证码（不消费，由调用方校验成功后 commitSmsCode） */
export function verifySmsCode(
  phone: string,
  code: string,
  scene: SmsScene = 'REGISTER'
): Promise<{ valid: boolean; message: string }> {
  return request<{ valid: boolean; message: string }>({
      url: '/auth/sms/verify',
      method: 'post',
      data: { phone, scene, code }
    })
}


/** 消费验证码（校验通过后调用，避免重复使用） */
export function commitSmsCode(phone: string, scene: SmsScene = 'REGISTER') {
  const rec = SMS_STORE.find((r) => r.phone === phone && r.scene === scene && !r.used)
  if (rec) rec.used = true
}

// ===================================================================
//  文件上传（/api/upload）
//  multipart 上传到服务端，返回可访问的文件 URL。
// ===================================================================
export interface UploadResult {
  /** 文件访问地址（存进业务表的裸 URL） */
  url: string
  /** 真实模式：带短期签名的即时预览地址（不入库，仅本次会话展示用） */
  previewUrl?: string
  /** 真实模式：缩略图地址（原地址 + `?thumb=1`，未生成时为 null） */
  thumbUrl?: string | null
  /** 原始文件名 */
  name: string
  /** 文件大小（字节） */
  size: number
  /** 文件类型 */
  contentType: string
  /** 本地预览标记：true 表示文件仅在当前浏览器可用 */
  local?: boolean
  /**
   * 是否可预览
   * false：PDF 或超大文件（用 blob URL），只在提交页有效，后台看不到内容
   */
  previewable?: boolean
}

export interface UploadOptions {
  /** 允许的扩展名 */
  accept?: string[]
  /** 单文件大小上限（MB） */
  maxSizeMb?: number
  /** 业务用途，用于服务端分目录存储 */
  bizType?: 'ASSET_IMAGE' | 'LICENSE' | 'ID_CARD' | 'AUTH_LETTER' | 'OTHER'
}






/**
 * 上传单个文件
 *
 * 真实模式：`POST /api/files`（multipart），返回 `/files/{yyyy}/{MM}/{uuid}.ext`，
 * 库里只存元数据，不再把 base64 塞进业务表。
 */
export function uploadFile(
  file: File,
  options: UploadOptions = {}
): Promise<UploadResult> {
  return (() => {
      const form = new FormData()
      form.append('file', file)
      if (options.bizType) form.append('bizType', options.bizType)
      return request<{
        url: string, name: string, size: number, contentType: string,
        previewUrl?: string, thumbUrl?: string | null
      }>({
        url: '/files',
        method: 'post',
        data: form,
        headers: { 'Content-Type': 'multipart/form-data' }
      }).then((r) => ({
        url: r.url,
        previewUrl: r.previewUrl,
        thumbUrl: r.thumbUrl,
        name: r.name,
        size: r.size,
        contentType: r.contentType,
        local: false
      }))
    })()
}


// ===================================================================
//  账号安全（/api/portal/my/password）
// ===================================================================
/** 修改密码 */
/**
 * 修改登录密码：除原密码外还需当前手机验证码。
 * accountId 仅作占位，归属只认 token、不传给后端。
 */
export function changePassword(
  accountId: number,
  oldPassword: string,
  newPassword: string,
  code?: string
): Promise<true> {
  return request<void>({
      url: '/portal/my/password',
      method: 'put',
      data: { oldPassword, newPassword, code }
    }).then(() => afterMyWrite(true as const))
}

/** 改密发码：向当前绑定手机号发验证码（后端不向前端暴露手机号） */
export function sendPasswordCode(): Promise<{ success: boolean; expireSeconds: number; resendSeconds: number }> {
  return request({
    url: '/portal/my/password/code',
    method: 'post'
  })
}

/** 修改展示资料（昵称 / 单位名称）。真实姓名由实名认证同步、手机号走换绑流程 */
export function updateMyProfile(profile: {
  nickname: string
  company?: string
}): Promise<true> {
  return request<void>({
    url: '/portal/my/profile',
    method: 'put',
    data: profile
  }).then(() => afterMyWrite(true as const))
}

/** 换绑手机-发验证码（发到当前绑定手机；短信通道未接入时返回不可用提示） */
export function sendPhoneBindCode(): Promise<{ expireSeconds: number; resendSeconds: number; message: string }> {
  return request<{ expireSeconds: number; resendSeconds: number; message: string }>({
    url: '/portal/my/phone/code',
    method: 'post'
  }).then((r) => afterMyWrite(r))
}

/** 换绑手机-提交（验证码发给当前手机，通过后换成新号） */
export function bindPhone(newPhone: string, code: string): Promise<true> {
  return request<void>({
    url: '/portal/my/phone',
    method: 'put',
    data: { newPhone, code }
  }).then(() => afterMyWrite(true as const))
}

// ===================================================================
//  实名唯一性校验
//  一个身份证号只能绑定一个账号，防止「换马甲」绕过认证与风控

// ===================================================================
//  后台 · 邀请码管理（发放 / 作废 / 查询）
// ===================================================================
export interface InviteCodeQuery {
  status?: '' | InviteCodeStatus
  keyword?: string
}

/**
 * 邀请码列表（真实模式：GET /api/admin/invite-codes）
 *
 * {@code EXPIRED} / {@code VOID} 由服务端推导（库里只有 UNUSED/USED/DISABLED），
 * 前端不再自己算过期，避免两边对"今天到期算不算过期"判断不一致。
 */
export function fetchInviteCodes(query: InviteCodeQuery = {}): Promise<InviteCode[]> {
  return request<InviteCode[]>({
      url: '/admin/invite-codes',
      method: 'get',
      params: { status: query.status || undefined, keyword: query.keyword || undefined }
    })
}

// ===================================================================
//  管理员账号管理（系统管理 → 超级管理员）
// ===================================================================
/**
 * 管理员列表（真实模式：GET /api/admin/accounts）
 *
 * 服务端的 VO 与 {@link AccountRow} 结构一致，页面不需要做字段映射。
 * 列表本身是只读的，但只有 SYSTEM / SUPER 能查——权限在服务端按 token 判定，
 * 前端隐藏菜单只是体验，不是防线。
 */
export function fetchAdmins(): Promise<AccountRow[]> {
  return request<AccountRow[]>({ url: '/admin/accounts', method: 'get' })
}


export interface AdminForm {
  username: string
  nickname: string
  phone?: string
  password?: string
  adminRole: AdminRole
  /** 细粒度模块权限（仅运营管理生效，默认全部业务模块） */
  permissions?: AdminPermission[]
  /** 临时授权到期时间（到期自动回收） */
  permissionExpireAt?: string
  /** 只读账号 */
  readOnly?: boolean
  /** 数据范围（负责区域） */
  scopeRegions?: Region[]
}

/**
 * 当前登录管理员
 *
 * P0：以**服务端会话**（token → 账号）为准，不再信任页面传入的任何角色。
 * 服务端按同样口径查库，前端只展示结果。
 */
function actingAdmin(): { id: number | null; role: AdminRole | null } {
  // 账号来自后端登录响应，直接读登录快照，不再查本地账号表。
  const u = getStoredUser<SysUser>()
  if (!u || u.role !== 'ADMIN' || !u.id) return { id: null, role: null }
  if (u.status === 'DELETED' || u.status === 'DISABLED') return { id: null, role: null }
  return { id: u.id, role: u.adminRole || 'ADMIN' }
  }

/** 当前登录的管理员账号对象（拿权限 / 数据范围用） */
function currentAdminAccount(): StoredAccount | undefined {
  const u = getStoredUser<SysUser>()
  if (!u || u.role !== 'ADMIN' || !u.id) return undefined
  return {
      ...u,
      id: u.id,
      role: 'ADMIN',
      adminRole: u.adminRole,
      status: u.status,
      permissions: u.permissions,
      readOnly: u.readOnly,
      scopeRegions: u.scopeRegions,
      permissionExpireAt: u.permissionExpireAt
    } as unknown as StoredAccount
  }

/** 当前管理员**实际生效**的权限（读登录态快照，服务端仍会二次裁决）。 */
function liveEffectivePermissions(): AdminPermission[] | null {
    const u = getStoredUser<SysUser>()
  if (!u || u.role !== 'ADMIN') return []
  if (u.adminRole === 'SYSTEM' || u.adminRole === 'SUPER') return [...ALL_ADMIN_PERMISSIONS]
  if (u.permissionExpired) return []
  return [...(u.permissions ?? [])]
}



/**
 * 新增管理员（真实模式：POST /api/admin/accounts）
 *
 * 层级限制由服务端按登录者身份裁决：SYSTEM 可建 SUPER / ADMIN，
 * SUPER 只能建 ADMIN，SYSTEM 不可新增。前端 `roleOptions` 只是提前把不可选项藏起来。
 */
export function createAdmin(form: AdminForm): Promise<unknown> {
  return request<number>({
      url: '/admin/accounts',
      method: 'post',
      data: {
        username: form.username,
        nickname: form.nickname,
        phone: form.phone,
        password: form.password,
        adminRole: form.adminRole,
        permissions: form.permissions,
        permissionExpireAt: form.permissionExpireAt,
        readOnly: form.readOnly,
        scopeRegions: form.scopeRegions
      }
    })
}


/**
 * 修改管理员（真实模式：PUT /api/admin/accounts/{id}）
 *
 * 部分更新：patch 里没出现的字段服务端不动（undefined 在 JSON 里会被丢掉），
 * 空数组表示"清空权限"，空串表示"清除授权到期时间"。
 */
export function updateAdmin(
  id: number,
  patch: {
    nickname?: string
    phone?: string
    adminRole?: AdminRole
    permissions?: AdminPermission[]
    permissionExpireAt?: string
    readOnly?: boolean
    scopeRegions?: Region[]
    /** 动态口令 / 恢复码：编辑与权限变更属敏感操作，由服务端校验 */
    mfaCode?: string
  }
): Promise<unknown> {
  return request<void>({
      url: `/admin/accounts/${id}`,
      method: 'put',
      data: patch
    })
}


/**
 * 停用 / 启用管理员（真实模式：PATCH /api/admin/accounts/{id}/status）
 *
 * `operatorId` 在真实模式下被忽略：服务端只认 token 里的身份，
 * 不接受请求体声明"我是谁"——否则任何人都能冒充系统管理员操作。
 */
export function toggleAdmin(id: number, enabled: boolean, operatorId?: number): Promise<unknown> {
  return request<void>({
      url: `/admin/accounts/${id}/status`,
      method: 'patch',
      data: { enabled }
    })
}


/** 重置管理员密码（真实模式：POST /api/admin/accounts/{id}/reset-password） */
export function resetAdminPassword(
  id: number,
  password: string,
  mfaCode?: string
): Promise<unknown> {
  return request<void>({
      url: `/admin/accounts/${id}/reset-password`,
      method: 'post',
      data: { password, mfaCode }
    })
}


/**
 * 删除管理员（真实模式：DELETE /api/admin/accounts/{id}）
 *
 * 服务端为逻辑删除：列表立刻消失，但历史操作日志仍能关联到该账号；
 * 用户名不会被释放（防止同名冒用）。
 */
export function deleteAdmin(
  id: number,
  mfaCode?: string,
  operatorId?: number
): Promise<unknown> {
  return request<void>({
      url: `/admin/accounts/${id}`,
      method: 'delete',
      // 删除是不可逆的权限变更：策略开启时必须带动态口令（或备用恢复码）
      data: { mfaCode }
    })
}




// -------------------------------------------------------------------
// 1. 会话（P0：按 token 判定层级，不信任请求体里的角色）
// -------------------------------------------------------------------



/** 退出登录：只吊销当前标签页的 token */
export function revokeCurrentSession(): void {
  // 服务端按 token 哈希吊销当前会话；不 await，避免拖慢退出动作
  void request<void>({ url: '/admin/sessions/logout', method: 'post' }).catch(() => {})
}

// -------------------------------------------------------------------
//  服务端会话台账（真实模式）
// -------------------------------------------------------------------
export interface AdminSessionRow {
  id: number
  username: string
  accountId: number
  adminRole: string
  ip?: string
  userAgent?: string
  issuedAt?: string
  lastActiveAt?: string
  expiresAt?: string
  /** 是否当前正在用的这条 */
  current: boolean
  /** token_version 已变 / 账号被停用：仍展示但标记失效 */
  stale: boolean
}

function toSessionRow(r: Record<string, unknown>): AdminSessionRow {
  const dt = (v: unknown) => (v ? String(v).replace('T', ' ').slice(0, 19) : undefined)
  return {
    id: Number(r.id),
    username: String(r.username ?? ''),
    accountId: Number(r.accountId ?? 0),
    adminRole: String(r.adminRole ?? ''),
    ip: r.ip ? String(r.ip) : undefined,
    userAgent: r.userAgent ? String(r.userAgent) : undefined,
    issuedAt: dt(r.issuedAt),
    lastActiveAt: dt(r.lastActiveAt),
    expiresAt: dt(r.expiresAt),
    current: !!r.current,
    stale: !!r.stale
  }
}

/** 在线会话列表（SYSTEM 看全平台，其他管理员只看自己） */
export function fetchAdminSessions(): Promise<AdminSessionRow[]> {
  return request<Record<string, unknown>[]>({ url: '/admin/sessions', method: 'get' })
      .then((rows) => rows.map(toSessionRow))
}

/** 踢掉某一条会话（只影响那个 token） */
export function revokeAdminSession(id: number): Promise<void> {
  return request<void>({ url: `/admin/sessions/${id}/revoke`, method: 'post' })
}

/** 退出其他设备，返回被吊销的条数 */
export function revokeOtherSessions(): Promise<number> {
  return request<number>({ url: '/admin/sessions/revoke-others', method: 'post' })
}




// -------------------------------------------------------------------
// 2. 安全策略（空闲超时 / 失败锁定 / 密码强度 / MFA / 双人复核）
// -------------------------------------------------------------------
export interface SecurityPolicy {
  /** 空闲多少分钟后自动登出（0 = 不超时） */
  idleMinutes: number
  /** 连续失败多少次锁定 */
  maxFailedAttempts: number
  /** 锁定时长（分钟） */
  lockMinutes: number
  /** 密码最小长度 */
  passwordMinLength: number
  /** 是否要求特殊字符 */
  requireComplexity: boolean
  /** 关键操作是否校验动态口令 */
  mfaForSensitive: boolean
  /** 信任设备天数：0 = 关闭（绑定口令后本机可免二次验证） */
  trustedDeviceDays: number
  /** 关键操作是否需要双人复核 */
  dualApproval: boolean
  /** 密码最长使用天数（到期提醒轮换，0 = 不限制） */
  passwordMaxAgeDays: number
}

const DEFAULT_SECURITY_POLICY: SecurityPolicy = {
  idleMinutes: 30,
  maxFailedAttempts: 5,
  lockMinutes: 10,
  passwordMinLength: 8,
  requireComplexity: true,
  mfaForSensitive: true,
  trustedDeviceDays: 0,
  dualApproval: true,
  passwordMaxAgeDays: 90
}

let SECURITY_POLICY: SecurityPolicy = { ...DEFAULT_SECURITY_POLICY }

function persistSecurityPolicy() {
  try {
    localStorage.setItem(STORAGE_KEY_SECURITY, JSON.stringify(SECURITY_POLICY))
  } catch { /* 忽略 */ }
}


export function getSecurityPolicy(): SecurityPolicy {
  return { ...SECURITY_POLICY }
}

/**
 * 从服务端拉取安全策略并写入本地缓存（真实模式）。
 *
 * 为什么还要本地缓存：`passwordPolicyError` / `needsDualApproval` 是**同步**函数，
 * 在表单校验与按钮判定里被同步调用，没法改成 Promise。所以真实模式在登录后与进入后台时
 * 拉一次快照，同步函数读快照；写策略后立即回写，避免"改了但页面还是旧阈值"。
 */
/** 后台：账号类型能力标签管理 */
export interface AdminAccountCapability {
  id: number
  accountCode: 'PERSONAL' | 'ENTERPRISE'
  label: string
  sortNo: number
  enabled: number
  createdAt?: string
  updatedAt?: string
}

export function fetchAccountCapabilities(): Promise<AdminAccountCapability[]> {
  return request<AdminAccountCapability[]>({ url: '/admin/account-capabilities', method: 'get' })
}

export function createAccountCapability(data: {
  accountCode: string; label: string; sortNo?: number
}): Promise<AdminAccountCapability> {
  return request<AdminAccountCapability>({
    url: '/admin/account-capabilities', method: 'post', data
  })
}

export function updateAccountCapability(id: number, data: {
  label?: string; sortNo?: number; enabled?: number
}): Promise<void> {
  return request<void>({ url: '/admin/account-capabilities/' + id, method: 'put', data })
}

export function deleteAccountCapability(id: number): Promise<void> {
  return request<void>({ url: '/admin/account-capabilities/' + id, method: 'delete' })
}

export async function fetchSecurityPolicy(): Promise<SecurityPolicy> {
  // 没有 token 就不发请求：本函数会在登录流程里被调用，早于 token 落库时请求必然 401，
  // 而 401 拦截器会清登录态 + 整页跳登录页（会把刚登录成功的会话打掉）
  if (!getStoredUser()) return getSecurityPolicy()
  const data = await request<Partial<SecurityPolicy>>({
    url: '/admin/security-policy',
    method: 'get'
  })
  SECURITY_POLICY = { ...DEFAULT_SECURITY_POLICY, ...data }
  persistSecurityPolicy()
  return getSecurityPolicy()
}

/** 修改安全策略（真实模式：PUT /api/admin/security-policy，仅系统管理员） */
export function updateSecurityPolicy(patch: Partial<SecurityPolicy>) {
  return (async () => {
      const data = await request<Partial<SecurityPolicy>>({
        url: '/admin/security-policy',
        method: 'put',
        data: patch
      })
      SECURITY_POLICY = { ...DEFAULT_SECURITY_POLICY, ...data }
      persistSecurityPolicy()
      return getSecurityPolicy()
    })()
}


/** 密码强度校验（P1）：长度 + 字母数字 + 特殊字符 + 禁用弱口令 */
export function passwordPolicyError(pwd: string): string | null {
  const p = getSecurityPolicy()
  if (!pwd) return '请输入密码'
  if (pwd.length < p.passwordMinLength) return `密码至少 ${p.passwordMinLength} 位`
  if (!/[A-Za-z]/.test(pwd) || !/\d/.test(pwd)) return '密码需同时包含字母与数字'
  if (p.requireComplexity && !/[^A-Za-z0-9]/.test(pwd)) return '密码需包含特殊字符（如 !@#$%）'
  if (/^(admin|password|qwerty|123456)/i.test(pwd)) return '密码过于简单，请更换'
  return null
}


/**
 * MFA 口令格式预检：只校验"6 位数字"，真正的 TOTP / 恢复码校验在服务端。
 * 保留此函数是因为表单校验是同步的，无法直接 await 后端结果。
 */
export function verifyMfa(code: string): boolean {
  return /^\d{6}$/.test(code.trim())
}

// -------------------------------------------------------------------
// 2.1 动态口令（TOTP）——真实模式绑定 / 解绑 / 查询
// -------------------------------------------------------------------
export interface MfaStatus {
  bound: boolean
  boundAt?: string
  /** 策略是否要求敏感操作校验口令（对应 sys_security_policy.mfa_for_sensitive） */
  required: boolean
  issuer?: string
  /** 剩余可用的一次性恢复码数量（v5.72） */
  recoveryRemaining?: number
  /** 恢复码格式提示，如 XXXX-XXXX */
  recoveryFormat?: string
  /** 信任设备天数（策略配置），0 = 未开启 */
  trustedDeviceDays?: number
  /** 当前已信任的设备台数 */
  trustedDeviceCount?: number
}

export interface MfaSecret {
  secret: string
  otpauthUri: string
  digits: number
  period: number
}

/** 当前账号的动态口令状态 */
export function fetchMfaStatus(): Promise<MfaStatus> {
  return request<Record<string, unknown>>({ url: '/admin/me/mfa', method: 'get' })
      .then((r) => ({
        bound: !!r.bound,
        boundAt: r.boundAt ? String(r.boundAt).replace('T', ' ').slice(0, 19) : undefined,
        required: !!r.required,
        issuer: (r.issuer as string) || undefined,
        recoveryRemaining: r.recoveryRemaining == null ? 0 : Number(r.recoveryRemaining),
        recoveryFormat: (r.recoveryFormat as string) || undefined,
        trustedDeviceDays: r.trustedDeviceDays == null ? 0 : Number(r.trustedDeviceDays),
        trustedDeviceCount: r.trustedDeviceCount == null ? 0 : Number(r.trustedDeviceCount)
      }))
}

/** 生成密钥（此时尚未绑定，需要再提交一次验证码完成绑定） */
export function startMfaBind(): Promise<MfaSecret> {
  return request<MfaSecret>({ url: '/admin/me/mfa/secret', method: 'post' })
}

/**
 * 完成绑定：用刚生成的密钥校验一次验证码。
 *
 * 绑定成功会**同时签发一批一次性恢复码**（手机丢了用它过二次验证），
 * 明文只有这一次，界面必须原样展示给用户保存。
 */
export function bindMfa(code: string): Promise<string[]> {
  return request<{ recoveryCodes?: string[] }>({
      url: '/admin/me/mfa/bind', method: 'post', data: { code }
    }).then((r) => r.recoveryCodes ?? [])
}

/** 重新生成恢复码：需要当前口令（或一个未使用的恢复码）证明设备仍在手上 */
export function regenerateMfaRecovery(code: string): Promise<string[]> {
  return request<{ recoveryCodes?: string[] }>({
      url: '/admin/me/mfa/recovery', method: 'post', data: { code }
    }).then((r) => r.recoveryCodes ?? [])
}

/** 解绑：必须再输一次有效口令，证明设备还在手上 */
export function unbindMfa(code: string): Promise<true> {
  return request<void>({ url: '/admin/me/mfa', method: 'delete', data: { code } })
      .then(() => true as const)
}

// ---------------- 信任设备（v5.90） ----------------
export interface TrustedDeviceVO {
  id: number
  label?: string
  /** 签发时的 IP */
  ip?: string
  /** 最近一次使用的 IP（与签发时不同说明换过网络） */
  lastIp?: string
  /** 是否发生过 IP 变化 */
  ipChanged?: boolean
  createdAt?: string
  lastUsedAt?: string
  expiresAt?: string
}

export function fetchMfaDevices(): Promise<TrustedDeviceVO[]> {
  return request<TrustedDeviceVO[]>({ url: '/admin/me/mfa/devices', method: 'get' })
}

/** 信任当前设备：必须带一次口令（或恢复码），返回的 token 只此一次 */
export function trustMfaDevice(
  code: string,
  label: string,
  days: number
): Promise<{ token: string; days: number; expiresAt?: string }> {
  return request<{ token: string; days: number; expiresAt?: string }>({
      url: '/admin/me/mfa/devices',
      method: 'post',
      data: { code, label, days }
    })
}

export function revokeMfaDevice(id: number): Promise<void> {
  return request<void>({ url: `/admin/me/mfa/devices/${id}`, method: 'delete' })
}

export function revokeAllMfaDevices(): Promise<number> {
  return request<{ revoked?: number }>({ url: '/admin/me/mfa/devices', method: 'delete' })
      .then((r) => Number(r?.revoked ?? 0))
}

// -------------------------------------------------------------------
// 3. 登录失败锁定（P1）



// -------------------------------------------------------------------
// 4. 细粒度模块权限 + 职责分离 + 数据范围（P0 / P1）
// -------------------------------------------------------------------
function permissionExpired(acc: StoredAccount): boolean {
  if (!acc.permissionExpireAt) return false
  const end = new Date(acc.permissionExpireAt.replace(/-/g, '/')).getTime()
  return Date.now() > end
}

function effectivePermissionsOf(acc: StoredAccount): AdminPermission[] {
  if (acc.role !== 'ADMIN') return []
  if (acc.adminRole === 'SYSTEM' || acc.adminRole === 'SUPER') return [...ALL_ADMIN_PERMISSIONS]
  if (permissionExpired(acc)) return [] // 临时授权到期自动回收
  // undefined = 历史账号 / 未配置 → 默认业务模块；[] = 显式全部撤销
  if (acc.permissions === undefined) return [...DEFAULT_ADMIN_PERMISSIONS]
  return [...acc.permissions]
}

/** 当前登录管理员是否拥有某模块权限（UI 菜单 / 路由 / 按钮共用） */
export function hasAdminPermission(perm: AdminPermission): boolean {
  const live = liveEffectivePermissions()
  if (live !== null) return live.includes(perm)
  const acc = currentAdminAccount()
  if (!acc) return false
  return effectivePermissionsOf(acc).includes(perm)
}

/** 数据范围：当前管理员负责的区域（空数组 = 全部） */
function currentAdminScope(): Region[] {
  const u = getStoredUser<SysUser>()
  return (u?.scopeRegions as Region[] | undefined) || []
  }

/** 顶栏展示用：数据范围文案 */
export function currentDataScopeText(): string {
  const scope = currentAdminScope()
  if (!scope.length) return '全部区域'
  return scope.map((r) => REGION_LABELS[r]).join('、')
}

/**
 * 系统管理员的后台视图模式：治理模式（默认，仅账号治理 + 审计）/ 管理模式（全部功能）。
 *
 * 实现在 `utils/admin-mode`：`utils/request.ts` 也要读它来注入 `X-Admin-Mode`
 * 请求头，放在这里会形成 `api → request → api` 的循环依赖。
 */
export type { AdminViewMode } from '@/utils/admin-mode'
export { getAdminViewMode, setAdminViewMode } from '@/utils/admin-mode'


// -------------------------------------------------------------------
// 5. 敏感操作双人复核（P1）
// -------------------------------------------------------------------
export type SensitiveAction =
  | 'DELETE_ADMIN' | 'TOGGLE_ADMIN' | 'RESET_ADMIN_PWD' | 'CLEAR_DATA'


export interface ApprovalRequest {
  id: number
  action: SensitiveAction
  targetId?: number
  targetName: string
  summary: string
  /** 执行所需的参数（敏感值由服务端加密存储） */
  payload?: { password?: string; enabled?: boolean; mode?: 'data' | 'account' | 'wipe' }
  requestedBy: string
  requestedById: number | null
  requestedAt: string
  expiresAt: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'EXECUTED' | 'FAILED'
  reviewedBy?: string
  reviewedById?: number | null
  reviewedAt?: string
  remark?: string
  mfaVerified: boolean
  /** 执行结果（成功为空，失败为原因） */
  result?: string
}





/** 某类操作是否需要双人复核（页面据此决定直接执行还是走复核） */
export function needsDualApproval(
  action: SensitiveAction,
  target?: { adminRole?: AdminRole }
): boolean {
  // v5.54：复核流水线已落库（sys_sensitive_approval），批准后由服务端真实执行，
  // 所以真实模式不再短路——否则策略里的"双人复核"永远不生效。
  if (!getSecurityPolicy().dualApproval) return false
  const me = actingAdmin()
  // 系统管理员是账号治理的最终责任人：停用 / 删除直接执行，只记日志
  if (me.role === 'SYSTEM') return false
  if (action === 'RESET_ADMIN_PWD' || action === 'CLEAR_DATA') return true
  // 停用 / 删除管理员一律复核；系统管理员账号本身受保护
  if (action === 'TOGGLE_ADMIN' || action === 'DELETE_ADMIN') {
    return target?.adminRole !== 'SYSTEM'
  }
  return false
}

/**
 * 超级管理员「强制停用」额度：默认每天 5 次（可被安全策略覆盖），免复核但必须留日志。
 * 额度按「操作人 + 自然日」计，跨天自动重置；用完只能走复核。
 *
 * 真实模式：次数由服务端按审计记录统计（`FORCE_DISABLE_ADMIN`），
 * 强制停用额度由服务端计数，清缓存不影响限制。
 */
export const FORCE_DISABLE_DAILY_LIMIT = 5

/** 真实模式下的额度快照：同步函数 forceDisableQuota() 读它，异步 fetch 后回写 */
let FORCE_QUOTA_CACHE: ForceDisableQuota | null = null




export interface ForceDisableQuota {
  /** 每日上限；-1 表示不受限（系统管理员） */
  limit: number
  used: number
  remaining: number
  date: string
  /** 策略是否开启强制停用（关闭后只能走复核） */
  enabled?: boolean
}

/** 当前登录超管的强制停用额度（系统管理员不受限，返回 limit = -1） */
export function forceDisableQuota(): ForceDisableQuota {
  return FORCE_QUOTA_CACHE ?? {
      limit: 0,
      used: 0,
      remaining: 0,
      date: formatDateTime(new Date()).slice(0, 10),
      enabled: false
    }
  }

/** 从服务端拉取额度并回写快照（真实模式；页面进入时调用一次） */
export async function fetchForceDisableQuota(): Promise<ForceDisableQuota> {
    const data = await request<Record<string, unknown>>({
    url: '/admin/accounts/force-disable-quota',
    method: 'get'
  })
  FORCE_QUOTA_CACHE = {
    limit: Number(data.limit),
    used: Number(data.used),
    remaining: Number(data.remaining),
    date: String(data.date || ''),
    enabled: !!data.enabled
  }
  return FORCE_QUOTA_CACHE
}

/** 超管强制停用（免复核，占用当日额度，写审计日志） */
export function forceDisableAdmin(id: number, operatorId?: number) {
  return (async () => {
      const data = await request<Record<string, unknown>>({
        url: `/admin/accounts/${id}/force-disable`,
        method: 'post'
      })
      const remaining = Number(data.remaining)
      FORCE_QUOTA_CACHE = {
        limit: Number(data.limit),
        used: Number(data.used),
        remaining,
        date: String(data.date || ''),
        enabled: true
      }
      return { remaining }
    })()
}


export interface ApprovalView extends ApprovalRequest {
  actionLabel: string
  expired: boolean
  canReview: boolean
}


export function fetchApprovals(): Promise<ApprovalView[]> {
  return request<Record<string, unknown>[]>({ url: '/admin/approvals', method: 'get' })
      .then((rows) => rows.map((r) => toApprovalRequest(r) as unknown as ApprovalView))
}


/** 真实模式下的待复核数量快照：顶栏角标是同步读，登录后/切页时由 fetchApprovalPendingCount 回写 */
let APPROVAL_PENDING_CACHE = 0

export function pendingApprovalCount(): number {
  return APPROVAL_PENDING_CACHE
  }

/** 从服务端拉待复核数量（真实模式）；失败时保留上一次快照，不弹错打断页面 */
export async function fetchApprovalPendingCount(): Promise<number> {
    try {
    const r = await request<{ count: number }>({
      url: '/admin/approvals/pending-count', method: 'get'
    })
    APPROVAL_PENDING_CACHE = Number(r.count ?? 0)
  } catch { /* 保留缓存 */ }
  return APPROVAL_PENDING_CACHE
}

export interface ApprovalInput {
  action: SensitiveAction
  targetId?: number
  targetName: string
  summary: string
  payload?: ApprovalRequest['payload']
  mfaCode: string
}

/** 服务端复核单 → 前端契约（时间统一成 `yyyy-MM-dd HH:mm:ss`，页面直接展示） */
function toApprovalRequest(raw: Record<string, unknown>): ApprovalRequest {
  const dt = (v: unknown) => (v ? String(v).replace('T', ' ').slice(0, 19) : undefined)
  return {
    id: Number(raw.id),
    action: raw.action as SensitiveAction,
    targetId: raw.targetId == null ? undefined : Number(raw.targetId),
    targetName: (raw.targetName as string) || '',
    summary: (raw.summary as string) || '',
    requestedBy: (raw.requestedBy as string) || '',
    requestedById: raw.requestedById == null ? null : Number(raw.requestedById),
    requestedAt: dt(raw.requestedAt) || '',
    expiresAt: dt(raw.expiresAt) || '',
    status: raw.status as ApprovalRequest['status'],
    reviewedBy: (raw.reviewedBy as string) ?? undefined,
    reviewedById: raw.reviewedById == null ? null : Number(raw.reviewedById),
    reviewedAt: dt(raw.reviewedAt),
    remark: (raw.remark as string) ?? undefined,
    mfaVerified: !!raw.mfaVerified,
    result: (raw.result as string) ?? undefined
  }
}

/**
 * 发起复核（真实模式：POST /api/admin/approvals）。
 * 服务端会校验策略开关、动态口令，并落库成 `sys_sensitive_approval` 单据；
 * 密码类参数由服务端加密存储，执行完立即清空。
 */
export function requestApproval(input: ApprovalInput): Promise<ApprovalRequest> {
  return request<Record<string, unknown>>({
      url: '/admin/approvals',
      method: 'post',
      data: {
        action: input.action,
        targetId: input.targetId,
        targetName: input.targetName,
        summary: input.summary,
        payload: input.payload,
        mfaCode: input.mfaCode
      }
    }).then(toApprovalRequest)
}


/** 批准 / 驳回：批准后立即执行，执行结果写回复核单 */
export function reviewApproval(
  id: number,
  approve: boolean,
  remark?: string
): Promise<{ action: SensitiveAction }> {
  return request<Record<string, unknown>>({
      url: `/admin/approvals/${id}/review`,
      method: 'post',
      data: { approve, remark }
    }).then((raw) => {
      const vo = toApprovalRequest(raw)
      // 服务端把执行失败记在单据上（FAILED + result）：页面要看到原因，而不是静默成功
      if (vo.status === 'FAILED') {
        throw new Error('复核已批准，但执行失败：' + (vo.result || '未知原因'))
      }
      return { action: vo.action }
    })
}


/** 撤回自己发起的复核 */
export function cancelApproval(id: number) {
  return request<void>({ url: `/admin/approvals/${id}/cancel`, method: 'post' })
      .then(() => true)
}



// -------------------------------------------------------------------
// 6. 权限变更通知 / 权限体检（P2）


/** 通知其他高级管理员（权限变更留痕，便于相互监督） */

export interface AdminHealthItem {
  accountId: number
  username: string
  displayName: string
  adminRole: AdminRole
  level: 'HIGH' | 'MEDIUM'
  issue: string
  suggestion: string
}


/** 权限体检：孤儿账号、过期授权、长期未登录的高权限账号、锁定账号 */
let ADMIN_HEALTH_CACHE: AdminHealthItem[] = []

/** 从服务端现算权限体检结果（真实模式） */
export async function fetchAdminHealth(): Promise<AdminHealthItem[]> {
    try {
    const rows = await request<Record<string, unknown>[]>({
      url: '/admin/accounts/health', method: 'get'
    })
    ADMIN_HEALTH_CACHE = rows.map((r) => ({
      accountId: Number(r.accountId ?? 0),
      username: String(r.username ?? ''),
      displayName: String(r.displayName ?? ''),
      adminRole: (r.adminRole as AdminRole) || 'ADMIN',
      level: (r.level as AdminHealthItem['level']) || 'MEDIUM',
      issue: String(r.issue ?? ''),
      suggestion: String(r.suggestion ?? '')
    }))
  } catch { /* 保留上一次快照 */ }
  return ADMIN_HEALTH_CACHE
}


// -------------------------------------------------------------------
// 7. 应急恢复通道（P2：SYSTEM 被锁定时的离线双人恢复）






/** 生成一次性恢复码（真实模式：POST /api/admin/recovery-codes，仅 SYSTEM，明文只返回一次） */
export function generateRecoveryCode(): Promise<string> {
  return request<{ code: string }>({ url: '/admin/recovery-codes', method: 'post' })
      .then((r) => r.code)
}


export interface RecoveryInput {
  username: string
  code: string
  approverUsername: string
  approverPassword: string
  newPassword: string
}

/**
 * 应急恢复：恢复码 + 另一名高级管理员账号密码（双人）。
 * 用于 SYSTEM 忘记密码 / 被锁死，避免单点锁死后台没人能进。
 */
export function recoverSystemAccount(input: RecoveryInput): Promise<void> {
  return request<void>({
      url: '/auth/recover-system',
      method: 'post',
      data: {
        username: input.username,
        code: input.code,
        approverUsername: input.approverUsername,
        approverPassword: input.approverPassword,
        newPassword: input.newPassword
      }
    })
}


// -------------------------------------------------------------------
// 8. 审计日志导出（P0：日志只读不可删，SYSTEM 可导出）
// -------------------------------------------------------------------
/**
 * 审计日志导出（真实模式：GET /api/admin/logs/export）
 *
 * 服务端按当前筛选条件生成 CSV（封顶 5000 条）并带回文件名；
 * 前端只负责造 Blob 下载。**只有系统管理员可导出**，服务端同样校验。
 */
export function exportOperationLogsCsv(
  domain?: OperationDomain
): Promise<{ filename: string; content: string }> {
  return request<{ filename: string; content: string }>({
      url: '/admin/logs/export',
      method: 'get',
      params: { domain }
    })
}



/**
 * 生成邀请码（真实模式：POST /api/admin/invite-codes/generate）
 *
 * 校验全部在服务端：数量上限、有效期、唯一性（撞码会重试）、写审计日志。
 * 前端只做表单层面的即时提示。
 */
export function generateInviteCodes(
  count: number,
  validDays: number,
  remark?: string
) {
  return request<InviteCode[]>({
      url: '/admin/invite-codes/generate',
      method: 'post',
      data: { count, validDays, remark }
    })
}

/**
 * 删除邀请码（逻辑删除）
 *
 * 与「作废」的区别：
 *   · 作废 = 让码失效，但记录保留在列表里（有审计价值）
 *   · 删除 = 从列表移除（发错了、测试码、重复生成等场景）
 * 已使用的码关联了企业，删除会丢线索，因此界面需二次确认。
 */
export function deleteInviteCode(id: number) {
  return request({ url: `/admin/invite-codes/${id}`, method: 'delete' })
}

/** 作废邀请码（真实模式：POST /api/admin/invite-codes/{id}/void） */
export function voidInviteCode(id: number, reason: string) {
  return request({
      url: `/admin/invite-codes/${id}/void`,
      method: 'post',
      data: { reason }
    })
}

// ===================================================================
//  后台 · 批量操作
// ===================================================================


/**
 * 批量分配线索跟进人（真实模式：POST /api/admin/leads/batch-assign）
 *
 * 跟进人必须是启用中的管理员，这里传的是**账号 ID**。
 * 服务端会把 NEW 推进到 FOLLOWING，并记录操作日志。
 */
export function batchAssignLeads(ids: number[], handlerId: number | undefined, handlerName?: string) {
  return request<{ count: number }>({
      url: '/admin/leads/batch-assign',
      method: 'post',
      data: { ids, handlerId }
    }).then((r) => r.count)
}

// ===================================================================
//  后台 · 回收站保留策略（30 天后自动彻底删除）
// ===================================================================
/** 回收站保留天数 */
export const TRASH_RETENTION_DAYS = 30

/** 剩余可恢复天数（可为负，负数表示已超期待清理） */
export function trashDaysLeft(deletedAt?: string): number {
  if (!deletedAt) return TRASH_RETENTION_DAYS
  const del = new Date(deletedAt.replace(/-/g, '/')).getTime()
  if (Number.isNaN(del)) return TRASH_RETENTION_DAYS
  const passed = Math.floor((Date.now() - del) / (24 * 3600 * 1000))
  return TRASH_RETENTION_DAYS - passed
}

/** 清理超期资产（进入回收站超过 30 天；真实模式与定时任务 trashExpired 同一口径） */
export function purgeExpiredListings(): Promise<number> {
  return request<{ count: number }>({
      url: '/admin/listings/purge-expired',
      method: 'post'
    }).then((r) => r.count ?? 0)
}


// ===================================================================
//  后台 · 账号关联数据 + 敏感信息管控
// ===================================================================
/** 登录记录（用于判断账号是否存在异常登录） */
export interface LoginRecord {
  at: string
  ip: string
  device: string
  success: boolean
}





/** 手机号脱敏：139****0000 */
export function maskPhone(phone?: string): string {
  if (!phone || phone.length < 7) return phone || '-'
  return `${phone.slice(0, 3)}****${phone.slice(-4)}`
}


/**
 * 查看完整手机号 / 身份证号。
 *
 * 服务端每次调用都写一条 REVEAL 审计（含操作人、对象、时间）；身份证号在库里是
 * AES-GCM 密文，这是唯一解密出口。**审计留痕 ≠ 二次鉴权**，权限仍由接口守卫判定。
 */
export function revealSensitive(accountId: number, field: 'phone' | 'idCard') {
  return (async () => {
      const value = await request<string>({
        url: `/admin/identities/${accountId}/sensitive`,
        method: 'get',
        params: { field }
      })
      return value ?? ''
    })()
}

// ===================================================================
//  行政区划（省 - 市/州 - 区县，GB/T 2260）
//
//  设计取舍（方案 D）：
//    · 行政区划**不放进通用字典**（sys_dict_item）：数据量 3400+、
//      来源是国标而非自定、每年调整、需要整批导入，字典表扛不住
//    · 单独一张 sys_region 表，code 用国标 6 位码，parent_code 建树
//    · 资产存 province_code / city_code / district_code + 冗余 region_path
//      （只存字符串会导致筛选走 LIKE、聚合口径混乱）
//
//  区划数据由服务端 /regions 接口下发；
//  正式环境必须导入国标全量，见《06-后端待实现清单》§8.10
// ===================================================================

/**
 * 区划拉取：整棵树一次拿完（全量约 180KB），
 * 比级联选择器每展开一级打一次请求快，也不会出现"点到第三级才发现缺数据"。
 */
function toRegionNode(raw: Record<string, unknown>): RegionNode {
  return {
    code: String(raw.code),
    name: String(raw.name),
    parentCode: raw.parentCode ? String(raw.parentCode) : undefined,
    level: Number(raw.level) as 1 | 2 | 3,
    pinyin: raw.pinyin ? String(raw.pinyin) : undefined,
    children: Array.isArray(raw.children)
      ? (raw.children as Record<string, unknown>[]).map(toRegionNode)
      : undefined
  }
}

/** 省级列表（含下级树，用于级联选择器） */
export function fetchRegionTree(): Promise<RegionNode[]> {
  return request<Record<string, unknown>[]>({ url: '/regions/tree', method: 'get' })
      .then((rows) => rows.map(toRegionNode))
}

/** 撤并别名（真实模式：GET /api/regions/aliases，匿名） */
export async function fetchRegionAliases(): Promise<
  { code: string, mergedTo: string, name?: string }[]
> {
  return request<Record<string, unknown>[]>({ url: '/regions/aliases', method: 'get' })
    .then((rows) => rows.map((r) => ({
      code: String(r.code ?? ''),
      mergedTo: String(r.mergedTo ?? ''),
      name: r.name ? String(r.name) : undefined
    })))
}

export async function hydrateRegions(): Promise<void> {
    try {
    const [tree, aliases] = await Promise.all([
      fetchRegionTree(),
      fetchRegionAliases().catch(() => [])
    ])
    setRegionAliases(aliases)
    if (!tree.length) return
    const flat: RegionNode[] = []
    const walk = (nodes: RegionNode[]) => {
      nodes.forEach((n) => {
        flat.push({ code: n.code, name: n.name, parentCode: n.parentCode, level: n.level, pinyin: n.pinyin })
        if (n.children?.length) walk(n.children)
      })
    }
    walk(tree)
    replaceRegionTree(flat)
  } catch {
    /* 保持内置数据 */
  }
}

/** 拼接完整地区名（省 / 市 / 区县） */
export function buildRegionPath(
  provinceCode?: string,
  cityCode?: string,
  districtCode?: string
): string {
  return regionPathName(provinceCode, cityCode, districtCode)
}

/**
 * 资产展示用地区文案
 * 优先用三级 regionPath，没有则回退旧的 region 枚举
 */
export function assetRegionText(asset: {
  regionPath?: string
  region?: Region
}): string {
  if (asset.regionPath) return asset.regionPath
  return asset.region ? REGION_LABELS[asset.region] : '-'
}

/**
 * 城市代码 → 旧版 region 枚举
 * 用于在过渡期同时维护「三级 code」与「单级枚举」，保证旧逻辑（按 region 筛选）仍可用
 */
export function regionEnumOfCity(cityCode?: string): Region {
  switch (cityCode) {
    case '330100': return 'HANGZHOU'
    case '310100': return 'SHANGHAI'
    case '110100': return 'BEIJING'
    case '440300': return 'SHENZHEN'
    case '440100': return 'GUANGZHOU'
    case '320100': return 'NANJING'
    case '510100': return 'CHENGDU'
    case '420100': return 'WUHAN'
    case '610100': return 'XIAN'
    default: return 'OTHER'
  }
}

// ===================================================================
//  模块初始化（必须在所有 const 声明之后执行）
//
//  这里集中调用，避免再次出现"初始化写在声明之前 → TDZ 报错被吞"的问题。
// ===================================================================




// ===================================================================
//  认证中心 · 真实接口（v5.41）
//
//  个人实名：提交 → 待审 → 通过/驳回。以下四个函数切换真实接口，
//  企业资质认证由服务端处理。
// ===================================================================

/** 我的认证状态字段（后端 GET /portal/my/certification 返回） */
export interface MyCertificationVO {
  role: string
  userType: string
  identityStatus: IdentityStatus
  identityRejectReason?: string
  realName?: string
  idCardMasked: string
  idCardFrontUrl?: string
  idCardBackUrl?: string
  identitySubmittedAt?: string
  enterpriseStatus: EnterpriseStatus
  rejectReason?: string
  company?: string
  creditCode?: string
  contactTitle?: string
  inviteCode?: string
  licenseUrl?: string
  authLetterUrl?: string
  enterpriseSubmittedAt?: string
  phone?: string
  createdAt?: string
}

/** 我的认证状态（GET /api/portal/my/certification） */
export function fetchMyCertification(accountId: number): Promise<MyCertificationVO> {
  return request<MyCertificationVO>({ url: '/portal/my/certification', method: 'get' })
}

/**
 * 提交个人实名（真实模式：POST /api/portal/my/certification/identity）
 *
 * 服务端负责：身份证号 AES 加密落库、哈希做一证一号、校验位校验、
 * 两张证件照必传、置 PENDING 并等审核；前端校验只是预检。
 */
export function submitIdentityVerify(
  accountId: number,
  realName: string,
  idCard: string,
  idCardFrontUrl?: string,
  idCardBackUrl?: string
): Promise<unknown> {
  return request<void>({
      url: '/portal/my/certification/identity',
      method: 'post',
      data: { realName, idCard, idCardFrontUrl, idCardBackUrl }
    }).then(() => true)
}

/** 身份证号是否可用（真实模式：GET /portal/my/certification/identity/id-card-available） */
export function checkIdCardAvailable(
  idCard: string,
  currentAccountId: number
): Promise<{ available: boolean; message: string }> {
  return request<{ available: boolean; message: string }>({
      url: '/portal/my/certification/identity/id-card-available',
      method: 'get',
      params: { idCard }
    })
}

/**
 * 审核实名（真实模式：PUT /api/admin/identities/{accountId}/review）
 *
 * 通过 → APPROVED；驳回必填原因，且服务端会释放身份证占用，
 * 否则被驳回的人自己也重提不了。
 */
export function reviewIdentity(
  accountId: number,
  approved: boolean,
  rejectReason?: string,
  remark?: string
): Promise<unknown> {
  return request<void>({
      url: `/admin/identities/${accountId}/review`,
      method: 'put',
      data: { approved, rejectReason, remark }
    }).then(() => true)
}

/**
 * 审核待办队列（真实模式：GET /api/admin/reviews/queue?type=...）
 *
 * identity / enterprise / asset / consignment 四类都取真实数据，口径与角标一致：
 * 企业以 sys_user.enterprise_status 为准（角标同源），资产取 listing.review_status=PENDING，
 * 委托取 APPLIED / SUBMITTED / REVIEWING。显示 0 就是真的 0。
 */
export function fetchReviewQueue(type: ReviewQueueType): Promise<ReviewQueueRow[]> {
  return request<ReviewQueueRow[]>({
      url: '/admin/reviews/queue',
      method: 'get',
      params: { type }
    })
}

/** 四类待审计数（真实模式：GET /api/admin/reviews/counts） */
export function fetchReviewCounts(): Promise<{
  identity: number
  enterprise: number
  asset: number
  consignment: number
  total: number
}> {
  return request<{ identity: number; enterprise: number; asset: number; consignment: number }>({
      url: '/admin/reviews/counts',
      method: 'get'
    }).then((c) => ({
      identity: c.identity,
      enterprise: c.enterprise,
      asset: c.asset,
      consignment: c.consignment,
      total: c.identity + c.enterprise + c.asset + c.consignment
    }))
}

/** 账号详情聚合（`GET /api/admin/users/{id}` 的 data 形状） */
interface AccountDetailPayload {
  account?: AccountRow
  leads?: LeadVO[]
  listings?: ListingVO[]
  favorites?: ListingVO[]
  history?: ListingVO[]
  logins?: LoginRecord[]
}

/**
 * 账号详情（用户管理 / 企业管理抽屉）。
 *
 * ⚠️ 服务端返回的是**聚合对象** `{ account, leads, listings, favorites, history, logins }`，
 * 不是扁平账号行。之前这里把整个聚合对象当成 account 用（`detail as AccountRow`），
 * 表现就是抽屉里姓名/身份证号/证件照全部为空——数据其实都在，只是取错了一层。
 */
export function fetchAccountDetail(accountId: number) {
  return (async () => {
      const detail = await request<AccountDetailPayload>({
        url: `/admin/users/${accountId}`,
        method: 'get'
      })
      return {
        account: detail.account ?? ({} as AccountRow),
        leads: detail.leads ?? [],
        listings: detail.listings ?? [],
        favorites: detail.favorites ?? [],
        history: detail.history ?? [],
        logins: detail.logins ?? []
      }
    })()
}

/**
 * 审核材料（审核中心抽屉专用）。
 *
 * 走 `GET /api/admin/identities/{userId}` 而不是账号详情：审核员可能只有 `REVIEW`、
 * 没有账号治理的 `USER/ENTERPRISE` 权限，用账号详情接口会被 403 挡成"空白抽屉"。
 * 这个接口的返回体是扁平的用户 + 认证材料，需要映射成 `AccountRow` 供抽屉复用。
 */
export function fetchReviewTarget(accountId: number): Promise<AccountRow> {
  return (async () => {
      const d = await request<Record<string, unknown>>({
        url: `/admin/identities/${accountId}`,
        method: 'get'
      })
      const str = (k: string) => (d[k] == null ? undefined : String(d[k]))
      return {
        id: Number(d.id),
        username: str('username') ?? '',
        // 展示名与列表同口径：企业取单位名称，个人取昵称，兜底用户名
        displayName: str('company') || str('nickname') || str('username') || '',
        realName: str('realName'),
        phone: str('phone') ?? '',
        role: (d.role as AccountRow['role']) ?? 'USER',
        status: (d.status as AccountRow['status']) ?? 'NORMAL',
        createdAt: str('createdAt') ?? '',
        identityStatus: (d.identityStatus as AccountRow['identityStatus']) ?? 'NONE',
        identityRejectReason: str('identityRejectReason'),
        idCardMasked: str('idCardMasked'),
        idCardFrontUrl: str('idCardFrontUrl'),
        idCardBackUrl: str('idCardBackUrl'),
        identitySubmittedAt: str('identitySubmittedAt'),
        company: str('company'),
        creditCode: str('creditCode'),
        contactTitle: str('contactTitle'),
        enterpriseStatus: (d.enterpriseStatus as AccountRow['enterpriseStatus']) ?? 'NONE',
        inviteCode: str('inviteCode'),
        rejectReason: str('enterpriseRejectReason'),
        licenseUrl: str('licenseUrl'),
        authLetterUrl: str('authLetterUrl'),
        enterpriseSubmittedAt: str('enterpriseSubmittedAt')
      }
    })()
}

// ===================================================================
//  后台资产管理 · 真实接口（v5.42）
//
//  发布 / 编辑 / 上下架 / 审核 / 回收站。服务端三条硬约束：
//    ① 企业·委托资产未审核通过不得直接上架；
//    ② 下架必须填原因，并记 time + reason（发布主体看得到）；
//    ③ 审核通过即上架，驳回退回草稿（不留在待审队列里）。
// ===================================================================

/** 后台发布列表（真实模式：GET /api/admin/listings） */
export function fetchAdminListings(query: ListingQuery = {}): Promise<PageData<ListingVO>> {
  return request<PageData<ListingVO>>({
      url: '/admin/listings',
      method: 'get',
      params: {
        publishType: query.publishType,
        excludeForeclosure: query.excludeForeclosure,
        category: query.category,
        status: query.status || undefined,
        keyword: query.keyword,
        cityCode: query.cityCode,
        districtCode: query.districtCode,
        page: query.page,
        size: query.size ?? 10
      }
    })
}

/**
 * 发布 / 编辑（真实模式：POST /api/admin/listings）
 *
 * 资产管理两张表一起写，但**资产只建一次**：改价、上下架都不会产生新资产。
 */
export function saveListing(
  payload: Partial<ListingVO> & { id?: number; ownerAccountId?: number }
): Promise<ListingVO> {
  return (() => {
      // 同一套发布弹窗被两个角色共用，入口按登录角色分流：
      //   管理员在后台发（可指定发布主体，走审核后的上架规则）
      //   企业/个人在自己页面发（归属只认 token，服务端强制草稿 + 待审）
      const isAdmin = getStoredUser<SysUser>()?.role === 'ADMIN'
      if (!isAdmin) {
        // 新建与编辑必须走不同方法：功能开关要靠路径区分"停新发布"与"仍可编辑"。
        // 两者共用 POST 基路径时，停新发布会把编辑一起停掉。
        return payload.id
          ? request<ListingVO>({
            url: `/portal/my/listings/${payload.id}`,
            method: 'put',
            data: payload
          })
          : request<ListingVO>({ url: '/portal/my/listings', method: 'post', data: payload })
      }
      return request<ListingVO>({
        url: '/admin/listings',
        method: 'post',
        data: payload
      })
    })()
}

/** 变更上架状态（后台走 /admin，发布主体走 /portal/my，按登录角色分流） */
export function changeListingStatus(
  id: number,
  status: 'PUBLISHED' | 'DRAFT' | 'CLOSED' | 'OFFLINE',
  reason?: string
): Promise<unknown> {
  return (() => {
      const isAdmin = getStoredUser<SysUser>()?.role === 'ADMIN'
      return request<void>({
        url: isAdmin ? `/admin/listings/${id}/status` : `/portal/my/listings/${id}/status`,
        method: 'put',
        data: { status, reason }
      }).then(() => true)
    })()
}

/** 删除到回收站（真实模式：DELETE /api/admin/listings/{id}） */
export function deleteListing(id: number, reason?: string): Promise<unknown> {
  return request<void>({
      url: `/admin/listings/${id}`,
      method: 'delete',
      params: { reason }
    }).then(() => true)
}

/** 从回收站恢复（真实模式：POST /api/admin/listings/{id}/restore，恢复后是草稿） */
export function restoreListing(id: number): Promise<unknown> {
  return request<void>({ url: `/admin/listings/${id}/restore`, method: 'post' }).then(() => true)
}

/** 回收站列表（真实模式：GET /api/admin/listings?includeDeleted=true） */
export function fetchDeletedListings(): Promise<ListingVO[]> {
  return request<PageData<ListingVO>>({
      url: '/admin/listings',
      method: 'get',
      params: { includeDeleted: true }
    }).then((page) => page.list)
}

/** 审核列表（真实模式：GET /api/admin/listings/review） */
export function fetchReviewListings(status: '' | ReviewStatus = 'PENDING'): Promise<ListingVO[]> {
  return request<ListingVO[]>({
      url: '/admin/listings/review',
      method: 'get',
      params: { status: status || undefined }
    })
}

/** 审核资产（真实模式：PUT /api/admin/listings/{id}/review） */
export function reviewListing(id: number, approved: boolean, remark?: string): Promise<unknown> {
  return request<void>({
      url: `/admin/listings/${id}/review`,
      method: 'put',
      data: { approved, remark }
    }).then(() => true)
}

/**
 * 批量变更状态（真实模式：逐条调用状态接口）
 *
 * 刻意不做"一个请求改 30 条"：
 * 每条都要过"是否已审核通过""是否法拍"的独立判断，失败原因也不一样，
 * 合并成一个批量接口只会让错误提示变成一句含糊的"部分失败"。
 */
export function batchChangeListingStatus(
  ids: number[],
  status: 'PUBLISHED' | 'DRAFT' | 'CLOSED' | 'OFFLINE',
  reason?: string
): Promise<number> {
  return (async () => {
      let ok = 0
      let lastError: Error | null = null
      for (const id of ids) {
        try {
          await request<void>({
            url: `/admin/listings/${id}/status`,
            method: 'put',
            data: { status, reason }
          })
          ok += 1
        } catch (e) {
          lastError = e as Error
        }
      }
      if (ok === 0 && lastError) throw lastError
      return ok
    })()
}

/** 批量删除到回收站（真实模式：POST /api/admin/listings/batch-delete） */
export function batchDeleteListings(ids: number[], reason?: string): Promise<number> {
  return request<void>({
      url: '/admin/listings/batch-delete',
      method: 'post',
      data: { ids, reason }
    }).then(() => ids.length)
}

// ===================================================================
//  企业资质认证 + 企业自助发布 · 真实接口（v5.43）
//
//  两道门在这个文件之外（服务端）判定：
//    ① 企业资质未通过 → 不能发布（403）；
//    ② 未审核通过的资产 → 不能上架，自己点"上架"也不行。
// ===================================================================

/** 提交企业资质（真实模式：POST /api/portal/my/certification/enterprise） */
export function submitEnterpriseVerify(
  accountId: number,
  payload: {
    company: string
    creditCode: string
    contactTitle?: string
    licenseUrl?: string
    authLetterUrl?: string
  }
): Promise<unknown> {
  return request<void>({
        url: '/portal/my/certification/enterprise',
        method: 'post',
        data: payload
      }).then(() => true)
}

/** 审核企业资质（真实模式：PUT /api/admin/enterprises/{accountId}/review） */
export function reviewEnterprise(
  accountId: number,
  approved: boolean,
  rejectReason?: string,
  remark?: string
): Promise<unknown> {
  return request<void>({
        url: `/admin/enterprises/${accountId}/review`,
        method: 'put',
        data: { approved, rejectReason, remark }
      }).then(() => true)
}

/**
 * 我发布的资产（真实模式：GET /api/portal/my/listings）
 *
 * 服务端按 token 判定归属，`accountId` 仅保留在签名里，不参与查询——
 * 否则把参数一改就能翻别人的发布列表。
 */
export function fetchMyListings(accountId: number): Promise<ListingVO[]> {
  return request<ListingVO[]>({ url: '/portal/my/listings', method: 'get' })
}

/**
 * 提交审核（真实模式：POST /api/portal/my/listings/{id}/submit-review）
 *
 * 只有「草稿 / 已驳回 / 已下架」能提交；提交后内容锁定，要改必须先撤回。
 */
export function submitListingForReview(id: number): Promise<unknown> {
  return request<void>({
        url: `/portal/my/listings/${id}/submit-review`,
        method: 'post'
      }).then(() => true)
}

/** 撤回审核（真实模式：POST /api/portal/my/listings/{id}/withdraw，回到草稿） */
export function withdrawReview(id: number): Promise<unknown> {
  return request<void>({
        url: `/portal/my/listings/${id}/withdraw`,
        method: 'post'
      }).then(() => true)
}

// ===================================================================
//  账号治理（用户管理 / 企业管理）· 真实接口（v5.44）
//
//  两个页面共用同一套接口，只靠 type 区分：字段与动作本来就是同一批，
//  拆两套只会让"用户在左页能封、企业在右页不能封"这种差异悄悄长出来。
// ===================================================================

/** 账号列表（真实模式：GET /api/admin/users） */
export function fetchUsers(query: AccountQuery = {}): Promise<AccountRow[]> {
  return fetchAccountList('PERSONAL', query)
}

/** 企业列表（真实模式：GET /api/admin/users?type=ENTERPRISE） */
export function fetchEnterprises(query: AccountQuery = {}): Promise<AccountRow[]> {
  return fetchAccountList('ENTERPRISE', query)
}

function fetchAccountList(
  type: 'PERSONAL' | 'ENTERPRISE',
  query: AccountQuery
): Promise<AccountRow[]> {
    return request<AccountRow[]>({
        url: '/admin/users',
        method: 'get',
        params: {
          type,
          keyword: query.keyword || undefined,
          status: query.status || undefined,
          verifyStatus: query.verifyStatus || undefined,
          cancelPending: query.cancelPending || undefined,
          unbanPending: query.unbanPending || undefined
        }
      })
}

/** 封禁账号（真实模式：POST /api/admin/users/{id}/ban，默认连带下架在售资产） */
export function banAccount(
  accountId: number,
  reason: string,
  offlineAssets = true
): Promise<{ offlineCount: number }> {
  return request<{ offlineCount: number }>({
        url: `/admin/users/${accountId}/ban`,
        method: 'post',
        data: { reason, offlineAssets }
      })
}

/** 解封账号（真实模式：POST /api/admin/users/{id}/unban） */
export function unbanAccount(accountId: number): Promise<unknown> {
  return request<void>({ url: `/admin/users/${accountId}/unban`, method: 'post' }).then(() => true)
}

/** 复核解封申请（真实模式：POST /api/admin/users/{id}/unban-review） */
export function reviewUnban(
  accountId: number,
  approved: boolean,
  remark?: string
): Promise<unknown> {
  return request<void>({
        url: `/admin/users/${accountId}/unban-review`,
        method: 'post',
        data: { approved, remark }
      }).then(() => true)
}

/** 复核注销申请（真实模式：POST /api/admin/users/{id}/cancel-review） */
export function reviewAccountCancel(
  accountId: number,
  approved: boolean,
  remark?: string,
  offlineAssets = true
): Promise<{ offlineCount: number }> {
  return request<{ offlineCount: number }>({
        url: `/admin/users/${accountId}/cancel-review`,
        method: 'post',
        data: { approved, remark, offlineAssets }
      })
}

/** 删除账号（真实模式：DELETE /api/admin/users/{id}，逻辑删除可恢复） */
export function deleteAccount(
  accountId: number,
  reason: string,
  offlineAssets = true
): Promise<{ offlineCount: number }> {
  return request<{ offlineCount: number }>({
        url: `/admin/users/${accountId}`,
        method: 'delete',
        params: { reason, offlineAssets }
      })
}

/** 恢复账号（真实模式：POST /api/admin/users/{id}/restore） */
export function restoreAccount(accountId: number): Promise<unknown> {
  return request<void>({ url: `/admin/users/${accountId}/restore`, method: 'post' }).then(() => true)
}

/** 后台发站内信（真实模式：POST /api/admin/users/{id}/messages） */
export function sendAdminMessage(
  accountId: number,
  title: string,
  content: string,
  type: MessageType = 'SYSTEM'
): Promise<unknown> {
  return request<void>({
        url: `/admin/users/${accountId}/messages`,
        method: 'post',
        data: { title, content, type }
      }).then(() => true)
}

// ===================================================================
//  首页数据 · 真实接口（v5.44）
//
//  首页概览与精选都读真实挂牌数据。
// ===================================================================

/** 首页精选（真实模式：GET /api/portal/listings/recommend） */
export function fetchRecommend(size = 6): Promise<ListingVO[]> {
  return request<ListingVO[]>({
      url: '/portal/listings/recommend',
      method: 'get',
      params: { size }
    })
}

/** 首页数据概览（真实模式：GET /api/portal/overview） */
export function fetchOverview(): Promise<{
  total: number
  sale: number
  invest: number
  foreclosure: number
  area: number
  leadCount: number
}> {
  return request<{
        total: number
        sale: number
        invest: number
        foreclosure: number
        area: number
        leadCount: number
      }>({ url: '/portal/overview', method: 'get' })
}

// ===================================================================
//  个人委托 + 法拍 + 登录口径 · 真实接口（v5.45）
//
//  委托走「申请受理制」两段式；法拍是独立领域（报名不写 lead、结果不改 listing 为 DEALT）。
//  开拍提醒（isAuctionReminded / setAuctionReminder）读状态快照，
//  等订阅链路接通再切，避免放一个"点了没反应"的假接口。
// ===================================================================

/** 我的委托（真实模式：GET /api/portal/my/consignments） */
export function fetchMyConsignments(userId?: number): Promise<ConsignmentVO[]> {
  return request<ConsignmentVO[]>({ url: '/portal/my/consignments', method: 'get' })
}

/** 后台委托列表（真实模式：GET /api/admin/consignments） */
export function fetchAdminConsignments(status?: ConsignmentStatus): Promise<ConsignmentVO[]> {
  return request<ConsignmentVO[]>({
      url: '/admin/consignments', method: 'get', params: { status: status || undefined }
    })
}

/** 提交委托申请（申请阶段不要求材料） */
export function submitConsignment(form: ConsignmentForm): Promise<{ consignNo: string }> {
  return request<{ consignNo: string }>({
      url: '/portal/my/consignments', method: 'post', data: form
    }).then((v) => ({ consignNo: v.consignNo }))
}

/** 编辑 / 补材料 / 重新申请；action=SAVE 仅保存，不取消撤回计时 */
export function updateConsignment(
  id: number,
  form: ConsignmentForm,
  action: 'SAVE' | 'SUBMIT' | 'REAPPLY'
): Promise<boolean> {
  return request<void>({
      url: `/portal/my/consignments/${id}`, method: 'put', data: { form, action }
    }).then(() => true)
}

export function withdrawConsignment(id: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/consignments/${id}/withdraw`, method: 'post' }).then(() => true)
}

export function deleteConsignment(id: number, userId?: number): Promise<boolean> {
  return request<void>({ url: `/portal/my/consignments/${id}`, method: 'delete' }).then(() => true)
}

/** 受理申请（第一段） */
export function acceptConsignment(id: number, approved: boolean, remark?: string): Promise<boolean> {
  return request<void>({
      url: `/admin/consignments/${id}/accept`, method: 'post', data: { approved, remark }
    }).then(() => true)
}

/** 核验（第二段）：通过后由平台生成并上架发布 */
export function reviewConsignment(id: number, approved: boolean, remark?: string): Promise<boolean> {
  return request<void>({
      url: `/admin/consignments/${id}/review`, method: 'put', data: { approved, remark }
    }).then(() => true)
}

// -------------------------------------------------------------------
//  法拍
// -------------------------------------------------------------------

export function fetchAuctionSessions(): Promise<AuctionSessionView[]> {
  return request<AuctionSessionView[]>({ url: '/portal/auction-sessions', method: 'get' })
}

export function fetchAuctionSession(id: number): Promise<AuctionSessionView | null> {
  return request<AuctionSessionView | null>({ url: `/portal/auction-sessions/${id}`, method: 'get' })
}

export function fetchAuctionSessionByListing(listingId: number): Promise<AuctionSessionView | null> {
  return request<AuctionSessionView | null>({
      url: `/portal/auction-sessions/by-listing/${listingId}`, method: 'get'
    })
}

export function fetchAdminListingById(id: number): Promise<ListingVO | undefined> {
  return request<ListingVO>({ url: `/admin/listings/${id}`, method: 'get' })
}

export function fetchMyAuctionSignups(userId?: number): Promise<AuctionSignup[]> {
  return request<AuctionSignup[]>({ url: '/portal/my/auction-signups', method: 'get' })
}

export function fetchAdminAuctionSignups(sessionId?: number): Promise<AuctionSignup[]> {
  return request<AuctionSignup[]>({
      url: '/admin/auction-signups', method: 'get', params: { sessionId }
    })
}

/** 报名登记：服务端只认 token 里的 userId，不写线索、不锁定资产 */
export function submitAuctionSignup(form: AuctionSignupForm): Promise<{ signupNo: string }> {
  return request<{ signupNo: string }>({
      url: '/portal/auction-signups', method: 'post', data: form
    }).then((v) => ({ signupNo: v.signupNo }))
}

/** 取消报名：仅本人、初核阶段、报名截止前可取消 */
export function cancelAuctionSignup(signupId: number): Promise<void> {
  return request<void>({ url: `/portal/auction-signups/${signupId}`, method: 'delete' })
}

export function reviewAuctionSignup(
  signupId: number,
  approved: boolean,
  remark?: string
): Promise<unknown> {
  return request<void>({
      url: `/admin/auction-signups/${signupId}/review`, method: 'put', data: { approved, remark }
    }).then(() => true)
}

/** 依法院裁定录入结果：只写 auction_result，不改 listing 为 DEALT */
export function recordAuctionResult(
  sessionId: number,
  outcome: AuctionOutcome,
  dealPrice?: number,
  buyerSignupId?: number
): Promise<unknown> {
  return request<void>({
      url: `/admin/auction-sessions/${sessionId}/result`,
      method: 'post',
      data: { outcome, dealPrice, buyerSignupId }
    }).then(() => true)
}

export function reopenAuctionSession(sessionId: number): Promise<unknown> {
  return request<void>({ url: `/admin/auction-sessions/${sessionId}/reopen`, method: 'post' }).then(() => true)
}

export function deleteAuctionSession(sessionId: number, reason?: string): Promise<unknown> {
  return request<void>({
      url: `/admin/auction-sessions/${sessionId}`, method: 'delete', params: { reason }
    }).then(() => true)
}


// ===================================================================
//  国标行政区划导入（后台 /api/admin/regions，v5.63）
// ===================================================================
export interface RegionStats {
  total: number
  enabled: number
  provinces: number
  cities: number
  districts: number
  merged: number
}

export interface RegionImportResult {
  total: number
  inserted: number
  updated: number
  disabled: number
  provinces: number
  cities: number
  districts: number
  mode: 'MERGE' | 'REPLACE'
}

/** 当前库里的区划统计 */
export function fetchRegionStats(): Promise<RegionStats> {
  return request<RegionStats>({ url: '/admin/regions/stats', method: 'get' })
}

/**
 * 导入国标区划 CSV。
 * 服务端先全量校验再一次事务写入，任何坏行都会整批拒绝（不会导一半）。
 */
export function importRegions(
  file: File,
  mode: 'MERGE' | 'REPLACE' = 'MERGE'
): Promise<RegionImportResult> {
  const form = new FormData()
  form.append('file', file)
  return request<RegionImportResult>({
    url: '/admin/regions/import',
    method: 'post',
    params: { mode },
    data: form,
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}

/** CSV 模板（带 BOM，Excel 打开不乱码） */
export const REGION_CSV_TEMPLATE = '\uFEFFcode,parent_code,level,name,short_name,pinyin,sort_no,enabled,merged_to\n' +
  '110000,,1,北京市,北京,bj,10,1,\n' +
  '110100,110000,2,北京市辖区,,bjsxq,10,1,\n' +
  '110101,110100,3,东城区,东城,dc,10,1,\n'

// ===================================================================
//  客服工单（v5.80）
//  右下角图标 / 「我的客服」/ 后台客服工作台共用这一组接口。
//  这里没有 WebSocket：新消息靠进入页面、手动刷新或定时拉取 REST 获取。
// ===================================================================

export type CsCategory = 'ASSET' | 'QUALIFICATION' | 'AUCTION' | 'CONSIGN' | 'OTHER'
export type CsStatus = 'NEW' | 'FOLLOWING' | 'RESOLVED' | 'CLOSED'

export interface CsTicketVO {
  id: number
  ticketNo: string
  userId?: number
  userName?: string | null
  category: CsCategory
  subject: string
  status: CsStatus
  handlerName?: string | null
  listingId?: number | null
  sessionId?: number | null
  priority: string
  unread: number
  lastContent?: string | null
  lastAt?: string | null
  createdAt: string
  closedAt?: string | null
}

export interface CsMessageVO {
  id: number
  senderType: 'USER' | 'ADMIN' | 'SYSTEM'
  senderName: string
  content: string
  internalOnly: boolean
  createdAt: string
}

export interface CsDetailVO {
  ticket: CsTicketVO
  messages: CsMessageVO[]
}

export const CS_CATEGORY_LABELS: Record<CsCategory, string> = {
  ASSET: '资产咨询',
  QUALIFICATION: '资质认证',
  AUCTION: '法拍咨询',
  CONSIGN: '委托咨询',
  OTHER: '其它问题'
}

export const CS_STATUS_LABELS: Record<CsStatus, string> = {
  NEW: '待受理',
  FOLLOWING: '跟进中',
  RESOLVED: '已解决',
  CLOSED: '已关闭'
}

/** 用户发起咨询 */
export function createCsTicket(input: {
  category: CsCategory
  subject: string
  content: string
  listingId?: number | null
  sessionId?: number | null
}): Promise<{ id: number }> {
  return request<{ id: number }>({ url: '/cs/tickets', method: 'post', data: input })
}

/** 我的工单列表 */
export function fetchMyCsTickets(query: { status?: CsStatus; page?: number; size?: number } = {}): Promise<PageData<CsTicketVO>> {
  const page = query.page ?? 1
  const size = query.size ?? 20
  return request<PageData<CsTicketVO>>({ url: '/cs/tickets', method: 'get', params: { ...query, page, size } })
}

/** 我的未读数（右下角图标角标） */
export function fetchMyCsUnread(): Promise<number> {
  return request<{ unread: number }>({ url: '/cs/unread', method: 'get' }).then((r) => r.unread ?? 0)
}

/** 工单详情（服务端返回完整消息列表） */
export function fetchCsDetail(id: number, admin = false): Promise<CsDetailVO> {
  return request<CsDetailVO>({ url: admin ? `/admin/cs/tickets/${id}` : `/cs/tickets/${id}`, method: 'get' })
}

/** 用户追加回复 */
export function replyCsTicket(id: number, content: string): Promise<void> {
  return request<void>({ url: `/cs/tickets/${id}/reply`, method: 'post', data: { content } })
}

/** 用户关闭咨询 */
export function closeMyCsTicket(id: number): Promise<void> {
  return request<void>({ url: `/cs/tickets/${id}/close`, method: 'patch' })
}

/** 后台工单列表 */
export function fetchAdminCsTickets(query: {
  status?: CsStatus; handlerId?: number; onlyUnread?: boolean; page?: number; size?: number
} = {}): Promise<PageData<CsTicketVO>> {
  const page = query.page ?? 1
  const size = query.size ?? 20
  return request<PageData<CsTicketVO>>({ url: '/admin/cs/tickets', method: 'get', params: { ...query, page, size } })
}

/** 后台未读工单数 */
export function fetchAdminCsUnread(): Promise<number> {
  return request<{ unread: number }>({ url: '/admin/cs/unread', method: 'get' }).then((r) => r.unread ?? 0)
}

/** 坐席认领 / 转交 */
export function assignCsTicket(id: number, handlerId?: number): Promise<void> {
  return request<void>({ url: `/admin/cs/tickets/${id}/assign`, method: 'post', data: { handlerId } })
}

/** 坐席回复 / 内部备注 */
export function replyCsAsAdmin(id: number, content: string, internalOnly = false): Promise<void> {
  return request<void>({ url: `/admin/cs/tickets/${id}/reply`, method: 'post', data: { content, internalOnly } })
}

/** 坐席关闭 / 重开 */
export function closeCsAsAdmin(id: number, result?: string): Promise<void> {
  return request<void>({ url: `/admin/cs/tickets/${id}/close`, method: 'patch', data: { result } })
}

export function reopenCsTicket(id: number): Promise<void> {
  return request<void>({ url: `/admin/cs/tickets/${id}/reopen`, method: 'patch' })
}

// ------------------------------------------------------------------
// 功能开关（v5.87）
//
// 后台可以在迭代期间把某个功能停用/只读，不必改代码重启。
// 前端只做"隐藏入口 + 维护页"，真正的拦截在服务端拦截器里。
// ------------------------------------------------------------------
export type FeatureState = 'ON' | 'READONLY' | 'OFF'

/** 前台只拿得到不可用的功能（启用中的不返回） */
export interface PortalFeatureVO {
  code: string
  state: FeatureState
  reason?: string | null
  eta?: string | null
}

export interface AdminFeatureVO {
  code: string
  name: string
  parent?: string | null
  scope: string
  desc: string
  /** 管理页分组：PORTAL / ADMIN / CS（一个功能可同时出现在多个分组） */
  tabs?: string[]
  /** 自身状态 */
  state: FeatureState
  /** 叠加父级之后的实际状态（父级停用时这里会是 OFF，但自身状态没变） */
  effectiveState: FeatureState
  reason?: string | null
  eta?: string | null
  updatedBy?: string | null
  updatedAt?: string | null
}

export function fetchPortalFeatures(): Promise<PortalFeatureVO[]> {
    return request<PortalFeatureVO[]>({ url: '/portal/features', method: 'get' })
}

/** 站点维护状态（独立于功能开关） */
export interface MaintenanceVO {
  enabled: boolean
  reason?: string | null
  eta?: string | null
  windowStart?: string | null
  windowEnd?: string | null
}

/** 站点维护态（匿名可读）：维护中时前端据此直接进全屏维护页 */
export function fetchMaintenance(): Promise<MaintenanceVO> {
  return request<MaintenanceVO>({ url: '/portal/maintenance', method: 'get' })
}

/** 后台：读取 / 设置站点维护（独立于功能开关的 ON/OFF 语义） */
export function fetchAdminMaintenance(): Promise<MaintenanceVO> {
  return request<MaintenanceVO>({ url: '/admin/maintenance', method: 'get' })
}
export function updateAdminMaintenance(data: MaintenanceVO): Promise<void> {
  return request<void>({ url: '/admin/maintenance', method: 'put', data })
}
/** 设置维护时段：到点自动开/关；传 null 清空 */
export function updateMaintenanceWindow(data: {
  windowStart: string | null; windowEnd: string | null; reason?: string | null
}): Promise<void> {
  return request<void>({ url: '/admin/maintenance/window', method: 'put', data })
}

export function fetchAdminFeatures(): Promise<AdminFeatureVO[]> {
  return request<AdminFeatureVO[]>({ url: '/admin/features', method: 'get' })
}

/**
 * 后台不可用功能（登录即可读，不需要 FEATURE 权限）。
 *
 * 完整清单 `fetchAdminFeatures()` 要 FEATURE 权限，运营管理员没有；
 * 但他们的页面要能显示「标记成交维护中」，所以单独开这条窄接口，
 * 只返回后台/共用范围内非启用的项。
 */
export function fetchAdminFeatureEffective(): Promise<PortalFeatureVO[]> {
    return request<PortalFeatureVO[]>({ url: '/admin/features/effective', method: 'get' })
}

export function updateFeature(
  code: string,
  payload: { state: FeatureState; reason?: string; eta?: string | null }
): Promise<void> {
  return request<void>({
    url: `/admin/features/${encodeURIComponent(code)}`,
    method: 'put',
    data: payload
  })
}


// ------------------------------------------------------------------
// 忘记密码（v5.100）
//
// 两条通道：
//   · 手机验证码自助（个人账号）：发码 → 验码换票据 → 凭票改密；
//     企业账号只走人工（注册手机号常是经办人个人号，离职后不该还能重置企业账号）。
//   · 人工核实：提交申请 → 客服电话核实 → 一次性重置码 → 自助设新密码。
// 三方匿名接口都按 IP 限流；申请/发码都不区分手机号是否注册。
// ------------------------------------------------------------------
export type PasswordResetStatus = 'INVALID' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'USED'

/** 来源：MANUAL 人工核实 / SMS 手机验证码自助 */
export type PasswordResetSource = 'MANUAL' | 'SMS'

export interface PasswordResetStatusVO {
  requestNo: string
  status: PasswordResetStatus
  statusText: string
  createdAt?: string | null
  reviewedAt?: string | null
  /** 驳回/未通过时给用户看的原因 */
  remark?: string | null
  tip?: string | null
}

export interface PasswordResetRowVO {
  id: number
  requestNo: string
  username: string
  userType?: string | null
  contactPhone: string
  identityTail?: string | null
  note?: string | null
  /** 来源：MANUAL 人工核实 / SMS 手机验证码自助 */
  source?: PasswordResetSource
  sourceText?: string
  status: PasswordResetStatus
  statusText: string
  invalidReason?: string | null
  reviewRemark?: string | null
  reviewedBy?: string | null
  reviewedAt?: string | null
  resetExpiresAt?: string | null
  usedAt?: string | null
  createdAt?: string | null
}

export function applyPasswordReset(payload: {
  username: string
  contactPhone: string
  identityTail: string
  note?: string
}): Promise<{ requestNo: string; tip: string }> {
  return request<{ requestNo: string; tip: string }>({
    url: '/auth/password-reset/request',
    method: 'post',
    data: payload
  })
}

export function fetchPasswordResetStatus(
  requestNo: string,
  phoneTail: string
): Promise<PasswordResetStatusVO> {
  return request<PasswordResetStatusVO>({
    url: '/auth/password-reset/status',
    method: 'get',
    params: { requestNo, phoneTail }
  })
}

export function confirmPasswordReset(payload: {
  requestNo: string
  phoneTail: string
  code: string
  newPassword: string
}): Promise<void> {
  return request<void>({ url: '/auth/password-reset/confirm', method: 'post', data: payload })
}

export function fetchAdminPasswordResets(params: {
  status?: string
  source?: string
  keyword?: string
  page?: number
  size?: number
}): Promise<PageData<PasswordResetRowVO>> {
  return request<PageData<PasswordResetRowVO>>({
    url: '/admin/password-resets',
    method: 'get',
    params
  })
}

/** 批准并生成一次性重置码——返回的 code 只出现这一次 */
export function approvePasswordReset(id: number): Promise<{
  code: string
  expiresAt: string
  username: string
  phone: string
}> {
  return request<{ code: string; expiresAt: string; username: string; phone: string }>({
    url: `/admin/password-resets/${id}/approve`,
    method: 'post'
  })
}

export function rejectPasswordReset(id: number, remark: string): Promise<void> {
  return request<void>({
    url: `/admin/password-resets/${id}/reject`,
    method: 'post',
    data: { remark }
  })
}

// ---------------- 手机验证码自助重置（个人账号） ----------------

/**
 * 发送重置验证码。
 *
 * 后端对未注册手机号也返回同样的成功形状（防探测），只是不会真的发短信；
 * 通道未接入时返回 400 并带明确原因，页面上入口本身是锁定的。
 */
export function sendResetSmsCode(phone: string): Promise<{
  sent: boolean
  message: string
  expireSeconds: number
  resendSeconds: number
}> {
  return request({
    url: '/auth/password-reset/sms/send',
    method: 'post',
    data: { phone }
  })
}

/** 校验验证码换一次性票据（10 分钟有效，凭它改密） */
export function verifyResetSmsCode(phone: string, code: string): Promise<{
  requestNo: string
  ticket: string
  expiresAt: string
  tip: string
}> {
  return request({
    url: '/auth/password-reset/sms/verify',
    method: 'post',
    data: { phone, code }
  })
}

/** 凭票据设置新密码；成功后所有会话强制下线 */
export function confirmResetSms(payload: {
  requestNo: string
  ticket: string
  newPassword: string
}): Promise<void> {
  return request<void>({
    url: '/auth/password-reset/sms/confirm',
    method: 'post',
    data: payload
  })
}

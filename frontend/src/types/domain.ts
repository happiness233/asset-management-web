/**
 * 领域类型与共用工具（v5.103）
 *
 * 已从 src/mock/ 迁出：只放类型、标签常量、格式化函数和区划工具，
 * 不含任何演示数据。真实数据全部来自后端接口。
 */
export type PublishType = 'SALE' | 'INVEST' | 'FORECLOSURE'

/**
 * 发布状态
 * - DRAFT            草稿（仅发布方可见）
 * - PENDING_REVIEW   待平台审核（企业自主发布后进入此状态，前台不可见）
 * - PUBLISHED        已上架（前台可见）
 * - REJECTED         审核未通过（退回给发布方，可修改后重新提交）
 * - CLOSED           已关闭
 */
/** 发布状态：草稿 / 待审核 / 已上架 / 已驳回 / 已下架(封禁连带) / 已关闭 */
export type ListingStatus =
  | 'DRAFT' | 'PENDING_REVIEW' | 'PUBLISHED' | 'REJECTED' | 'OFFLINE' | 'CLOSED'
  /** 已成交：锁定，不再接受新的意向 */
  | 'DEALT'
  /** 已被用户抢先锁定（待运营确认成交），期间不接受其他意向 */
  | 'LOCKED'

/** 审核状态（企业自主发布的资产需平台二次审核，防止发布不实信息） */
export type ReviewStatus = 'NONE' | 'PENDING' | 'APPROVED' | 'REJECTED'
export type LeadType = 'PURCHASE' | 'RENT' | 'BID'
export type LeadStatus =
  | 'NEW' | 'FOLLOWING' | 'VALID' | 'INVALID' | 'DEAL'
  /** 用户主动取消意向 */
  | 'CANCELLED'
  /** 该资产已被别人成交，本条自动关闭 */
  | 'CLOSED'
export type AssetCategory =
  | 'RESIDENTIAL' | 'SHOP' | 'OFFICE' | 'FACTORY' | 'LAND' | 'PARKING' | 'EQUITY' | 'OTHER'
export type Region =
  | 'BEIJING' | 'SHANGHAI' | 'GUANGZHOU' | 'SHENZHEN' | 'HANGZHOU'
  | 'NANJING' | 'CHENGDU' | 'WUHAN' | 'XIAN' | 'OTHER'

/** 资产基础信息（与后端 asset 表对应） */
export interface AssetVO {
  id: number
  assetCode: string
  name: string
  category: AssetCategory
  /**
   * 旧版单级地区枚举（10 个城市，保留用于兼容与"热门城市"快筛）
   * 新数据请使用下面的三级行政区划代码
   */
  region: Region
  /** 省代码（GB/T 2260，如 330000） */
  provinceCode?: string
  /** 市代码（主要筛选维度，如 330100） */
  cityCode?: string
  /** 区县代码（如 330106） */
  districtCode?: string
  /** 冗余完整地区名：「浙江省 / 杭州市 / 西湖区」，用于展示与搜索 */
  regionPath?: string
  address: string
  area: number
  floorInfo?: string
  yearBuilt?: number
  orientation?: string
  structure?: string
  ownerName?: string
  coverUrl: string
  images: string[]
  /**
   * 权属证明材料（房产证 / 土地证 / 法院裁定书 / 授权委托书等）
   * 平台审核的依据：没有材料就无法判断"这条发布是否真实、是否有权处置"
   */
  ownershipDocs?: string[]
  description: string
  status: 'DRAFT' | 'ONLINE' | 'OFFLINE'
}

/** 发布信息（与后端 listing 表对应），详情页由后端组装为 VO */
export interface ListingVO {
  id: number
  publishType: PublishType
  title: string
  summary?: string
  /** 售价 / 租金 */
  price?: number
  priceUnit?: string
  negotiable?: boolean
  rentPrice?: number
  rentUnit?: string
  leaseTerm?: string
  investCondition?: string
  /** 法拍专属 */
  startPrice?: number
  deposit?: number
  signupStart?: string
  signupEnd?: string
  auctionTime?: string
  courtName?: string
  caseNo?: string
  /** 法拍辅助服务依据（由法拍场次表单录入） */
  entrustNo?: string
  announcementSource?: string
  /** 状态与统计 */
  status: ListingStatus
  viewCount: number
  leadCount: number
  isTop?: boolean
  publishedAt: string
  /**
   * 审核状态
   * - NONE     平台运营发布，无需审核
   * - PENDING  企业提交，待审核
   * - APPROVED 审核通过
   * - REJECTED 审核未通过（查看 reviewRemark）
   */
  reviewStatus?: ReviewStatus
  /** 成交时间（成交后资产锁定，不再接受意向） */
  dealtAt?: string
  // ---- 用户抢先锁定（先到先得） ----
  /** 锁定该资产的用户 */
  lockedByUserId?: number
  /** 锁定时间 */
  lockedAt?: string
  /** 锁定期到期时间（超时自动释放） */
  lockExpiresAt?: string
  /** 成交来源：运营标记 / 用户抢先锁定 */
  dealSource?: 'ADMIN' | 'USER_FIRST'
  /** 成交备注（成交价、付款方式、依据等），运营必填，便于事后追溯 */
  dealRemark?: string
  /** 驳回原因 / 审核备注 */
  reviewRemark?: string
  /** 提交审核时间 */
  submittedReviewAt?: string
  /** 最近一次「督促提交审核」时间（24 小时内不重复催办） */
  lastReviewReminderAt?: string
  /** 下架原因（平台下架 / 资产方自行下架 / 封禁联动，须告知发布主体） */
  offlineReason?: string
  /** 下架时间 */
  offlineAt?: string
  /** 发布方账号ID（服务端下发，用于「我发布的资产」归属判断） */
  ownerAccountId?: number
  /** 发布方名称（平台运营 / 企业名称），由接口层补全，便于审核追溯 */
  ownerAccountName?: string
  /** 个人委托处置：关联的委托单ID */
  consignmentId?: number
  /** 发布来源：SELF 自行发布 / CONSIGNMENT 平台受托发布 */
  publishSource?: 'SELF' | 'CONSIGNMENT'
  /** 发布主体类型：由服务端下发（平台 / 企业 / 委托 / 个人） */
  ownerKind?: 'PLATFORM' | 'ENTERPRISE' | 'CONSIGNMENT' | 'USER'
  /**
   * 发布方展示名：平台运营 / 企业名称 / 受托处置 / 个人。
   * 服务端只下发这类安全文案，**不含账号 ID 与昵称**。
   */
  ownerName?: string
  /**
   * 逻辑删除标记
   * 删除后进入「回收站」，前台与常规列表均不可见，可恢复或彻底删除
   */
  deleted?: boolean
  deletedAt?: string
  /** 删除原因（后台留痕） */
  deleteReason?: string
  /** 关联资产基础信息 */
  asset: AssetVO
}

/** 意向线索 */
export interface LeadVO {
  id: number
  leadNo: string
  /**
   * 提交人账号ID（意向强制绑定登录账号）
   * 「我的意向」与后台「该用户提交了几条意向」都以此为准，不再用手机号反查
   */
  userId?: number
  listingId: number
  listingTitle: string
  publishType: PublishType
  leadType: LeadType
  contactName: string
  contactPhone: string
  company?: string
  intentPrice?: number
  remark?: string
  status: LeadStatus
  handlerName?: string
  createdAt: string
  follows?: { content: string; followType: string; operatorName: string; createdAt: string }[]
  /** 逻辑删除（删除后不再出现在列表与统计中，可保留数据以备审计） */
  deleted?: boolean
  deletedAt?: string
  deleteReason?: string
}

/** 个人委托处置：自然人委托平台代为出售 / 招商 */
export type ConsignmentType = 'SALE' | 'INVEST'
/** 个人委托状态：先申请受理，再补齐材料送审；撤回 3 天未再提交自动删除 */
export type ConsignmentStatus =
  | 'APPLIED' | 'ACCEPTED' | 'APPLY_REJECTED'
  | 'SUBMITTED' | 'REVIEWING' | 'APPROVED' | 'REJECTED' | 'PUBLISHED'
  | 'WITHDRAWN' | 'EXPIRED' | 'CLOSED'

export interface ConsignmentVO {
  id: number
  consignNo: string
  userId: number
  /** 产权人姓名（与实名认证一致） */
  ownerName: string
  /** 证件号只存脱敏值 */
  idCardMasked: string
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
  /** 权属证明（不动产权证 / 房产证等） */
  ownershipDocs: string[]
  /** 委托授权书 */
  authorizationDoc: string
  hasCoOwner: boolean
  /** 共有权人同意处置材料 */
  coOwnerConsent?: string
  consignStart: string
  consignEnd: string
  status: ConsignmentStatus
  listingId?: number
  reviewRemark?: string
  reviewer?: string
  reviewedAt?: string
  /** 受理时间（平台确认接受委托申请） */
  acceptedAt?: string
  /** 不予受理理由 */
  applyRemark?: string
  /** 撤回时间：撤回后 3 天内未重新提交将自动删除 */
  withdrawnAt?: string
  /** 自动 / 手动删除时间 */
  deletedAt?: string
  submittedAt: string
  publishedAt?: string
  createdAt: string
  remark?: string
  deleted?: boolean
}

/** 法拍场次状态：按报名/开拍时间窗流转，结果由法院裁定 */
export type AuctionSessionStatus =
  | 'ANNOUNCED' | 'SIGNUP_OPEN' | 'SIGNUP_CLOSED' | 'AUCTION_ONGOING' | 'ENDED'
export type AuctionOutcome = 'SOLD' | 'UNSOLD' | 'WITHDRAWN'
export type AuctionSignupStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELED'

/** 法拍场次（实体，不再从 LISTINGS 投影） */
export interface AuctionSession {
  id: number
  listingId: number
  title: string
  /** 轮次：1 一拍 2 二拍 3 变卖 */
  round: number
  startPrice: number
  deposit: number
  evaluationPrice?: number
  bidIncrement?: number
  signupStart: string
  signupEnd: string
  auctionTime: string
  courtName: string
  caseNo: string
  announcementUrl?: string
  /** 法院 / 处置机构委托编号（辅助机构受托依据） */
  entrustNo?: string
  /** 公告来源：法院公告发布的平台或渠道 */
  announcementSource?: string
  rulingUrl?: string
  status: AuctionSessionStatus
  createdAt: string
  /** 软删除：法院撤回裁定后场次作废，记录保留可追溯但不再展示 */
  deleted?: boolean
  deletedAt?: string
  deleteReason?: string
}

/** 法拍报名（独立于 lead，含资格审核状态） */
export interface AuctionSignup {
  id: number
  signupNo: string
  sessionId: number
  listingId: number
  userId: number
  realName: string
  phone: string
  /** 只存脱敏值，列表接口永不返回完整证件号 */
  idCardMasked: string
  company?: string
  depositPaid: boolean
  bidderNo?: string
  signupStatus: AuctionSignupStatus
  reviewRemark?: string
  reviewer?: string
  /** 资格初核经办人（辅助机构） */
  preCheckBy?: string
  reviewedAt?: string
  remark?: string
  createdAt: string
  deleted?: boolean
}

/** 法院裁定结果（平台只记录，不做在线成交） */
export interface AuctionResult {
  sessionId: number
  outcome: AuctionOutcome
  dealPrice?: number
  buyerSignupId?: number
  rulingUrl?: string
  confirmedBy: string
  confirmedAt: string
}

/** 场次视图：带上实时推导的状态与报名数 */
/** 同标的的历史轮次摘要（详情页展示流拍/成交轨迹） */
export interface AuctionRoundHistory {
  sessionId: number
  round: number
  outcome?: AuctionOutcome
  dealPrice?: number
  auctionTime?: string
  confirmedAt?: string
}

export interface AuctionSessionView extends AuctionSession {
  /** 关联标的封面（后台卡片展示用） */
  coverUrl?: string
  signupCount: number
  canSignup: boolean
  result?: AuctionResult
  /** 同标的各轮次摘要（按轮次升序） */
  history?: AuctionRoundHistory[]
}

// -------------------------------------------------------------------
// 日期占位符说明（历史遗留，真实数据均为绝对时间）
//   @D-5 09:00:00  → 5 天前 09:00:00
//   @D+18 17:00:00 → 18 天后 17:00:00
// -------------------------------------------------------------------

/** 格式化为 yyyy-MM-dd HH:mm:ss */
export function formatDateTime(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ` +
    `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/** 解析单个日期占位符 */
export function resolveDateExpr(expr: string): string {
  const m = /^@D([+-]\d+)\s+(\d{2}):(\d{2}):(\d{2})$/.exec(expr)
  if (!m) return expr
  const d = new Date()
  d.setDate(d.getDate() + Number(m[1]))
  d.setHours(Number(m[2]), Number(m[3]), Number(m[4]), 0)
  return formatDateTime(d)
}

/** 递归解析对象中的日期占位符 */

// -------------------------------------------------------------------
// 字典
// -------------------------------------------------------------------
export const CATEGORY_LABELS: Record<AssetCategory, string> = {
  RESIDENTIAL: '住宅', SHOP: '商铺', OFFICE: '写字楼', FACTORY: '厂房/仓库',
  LAND: '土地', PARKING: '车位', EQUITY: '股权/债权', OTHER: '其他'
}

export const REGION_LABELS: Record<Region, string> = {
  BEIJING: '北京市', SHANGHAI: '上海市', GUANGZHOU: '广州市', SHENZHEN: '深圳市',
  HANGZHOU: '杭州市', NANJING: '南京市', CHENGDU: '成都市', WUHAN: '武汉市',
  XIAN: '西安市', OTHER: '其他地区'
}

export const PUBLISH_TYPE_LABELS: Record<PublishType, string> = {
  SALE: '出售', INVEST: '招商', FORECLOSURE: '法拍'
}

export const LEAD_TYPE_LABELS: Record<LeadType, string> = {
  PURCHASE: '购买意向', RENT: '承租意向', BID: '参拍意向（历史数据，已废弃）'
}

export const LEAD_STATUS_LABELS: Record<LeadStatus, string> = {
  NEW: '新线索', FOLLOWING: '跟进中', VALID: '有效', INVALID: '无效', DEAL: '已成交',
  // CLOSED = 该资产被别人成交，本条意向随之关闭。叫「未成交」才能与 DEAL「已成交」区分开；
  // 「资产已成交」听起来像这条线索也成交了，运营容易误判。
  CANCELLED: '用户已取消', CLOSED: '未成交'
}

/** 线索状态对应的 Element Plus 标签类型 */
export const LEAD_STATUS_TAG: Record<LeadStatus, string> = {
  NEW: 'danger', FOLLOWING: 'warning', VALID: 'primary', INVALID: 'info', DEAL: 'success',
  CANCELLED: 'info', CLOSED: 'info'
}

// -------------------------------------------------------------------
// 价格格式化
// -------------------------------------------------------------------
export function formatPrice(l: ListingVO): string {
  if (l.publishType === 'SALE') {
    if (l.negotiable) return '价格面议'
    return l.price ? `${l.price} 万元` : '价格面议'
  }
  if (l.publishType === 'INVEST') {
    if (l.negotiable && !l.rentPrice) return '条件面议'
    return l.rentPrice ? `${l.rentPrice} ${l.rentUnit || ''}` : '条件面议'
  }
  return l.startPrice ? `起拍价 ${l.startPrice} 万元` : '价格待定'
}

/** 每平米单价（仅「有明确售价」的出售类资产展示） */
export function unitPrice(l: ListingVO): string {
  if (l.publishType !== 'SALE' || !l.price || l.negotiable || !l.asset.area) return ''
  return `约 ${Math.round((l.price * 10000) / l.asset.area)} 元/㎡`
}

// -------------------------------------------------------------------
// 资产与发布数据（14 条，覆盖三类业务与多种资产类型）
// -------------------------------------------------------------------

// -------------------------------------------------------------------
// 行政区划：同步工具（数据由服务端 /regions 灌入内存表）
// -------------------------------------------------------------------
/** 行政区划节点 */
export interface RegionNode {
  /** GB/T 2260 代码（6 位） */
  code: string
  name: string
  /** 上级代码，省级为 undefined */
  parentCode?: string
  /** 1 省 / 2 市（州）/ 3 区县 */
  level: 1 | 2 | 3
  /** 拼音首字母（用于快速搜索） */
  pinyin?: string
  /** 该节点是撤并后跟随过来的：值为原始旧码 */
  mergedFrom?: string
  children?: RegionNode[]
}

/** 扁平表：code → 节点 */
export const REGION_MAP = new Map<string, RegionNode>()

/** 撤并别名：旧码 → { mergedTo, name }（真实模式由服务端 /regions/aliases 灌入） */
export interface RegionAlias {
  mergedTo: string
  name?: string
}
export const REGION_ALIASES = new Map<string, RegionAlias>()

/** 用服务端撤并数据替换本地别名表 */
export function setRegionAliases(list: { code: string, mergedTo: string, name?: string }[]) {
  REGION_ALIASES.clear()
  list.forEach((a) => {
    if (a.code && a.mergedTo && a.code !== a.mergedTo) {
      REGION_ALIASES.set(a.code, { mergedTo: a.mergedTo, name: a.name })
    }
  })
}

/** 省级列表（树的根） */
export const REGION_TREE: RegionNode[] = []

/**
 * 用服务端数据替换本地区划缓存（真实模式启动时调用）。
 *
 * 为什么是"就地替换"而不是让组件改成异步：`findRegion` / `searchRegions` / `regionPathName`
 * 被大量同步调用（筛选器、卡片、表单校验），改成 Promise 会牵动几十处。
 * 这里保持同一套结构与函数签名，只把数据源换成 `sys_region` ——将来导入国标全量时前端零改动。
 */
export function replaceRegionTree(flat: RegionNode[]) {
  REGION_MAP.clear()
  REGION_TREE.splice(0, REGION_TREE.length)
  const nodes: RegionNode[] = flat.map((n) => ({
    code: n.code,
    name: n.name,
    parentCode: n.parentCode,
    level: n.level,
    pinyin: n.pinyin
  }))
  nodes.forEach((n) => REGION_MAP.set(n.code, n))
  nodes.forEach((n) => {
    if (!n.parentCode) {
      REGION_TREE.push(n)
      return
    }
    const parent = REGION_MAP.get(n.parentCode)
    if (!parent) {
      REGION_TREE.push(n)
      return
    }
    ;(parent.children ||= []).push(n)
  })
}

/** 按代码取节点 */
export function findRegion(code?: string | null): RegionNode | undefined {
  if (!code) return undefined
  const direct = REGION_MAP.get(code)
  if (direct) return direct
  // 撤并跟随时顺便防环：最多跟 3 跳，遇到重复码立即停下
  let current = code
  const seen = new Set<string>()
  for (let i = 0; i < 3; i++) {
    if (seen.has(current)) return undefined
    seen.add(current)
    const alias = REGION_ALIASES.get(current)
    if (!alias) return undefined
    current = alias.mergedTo
    const node = REGION_MAP.get(current)
    if (node) return { ...node, mergedFrom: code }
  }
  return undefined
}

/**
 * 占位层级名称：直辖市下的「市辖区」、省直辖县的「省直辖县级行政区划」
 * 展示时应当跳过，否则会出现「上海市 / 市辖区 / 浦东新区」这种别扭写法
 */
const PLACEHOLDER_NAMES = new Set(['市辖区', '省直辖县级行政区划', '县'])

function isPlaceholder(name?: string): boolean {
  return !!name && PLACEHOLDER_NAMES.has(name)
}

/** 取完整路径名称：浙江省 / 杭州市 / 西湖区（自动跳过占位层） */
export function regionPathName(provinceCode?: string, cityCode?: string, districtCode?: string): string {
  return [findRegion(provinceCode)?.name, findRegion(cityCode)?.name, findRegion(districtCode)?.name]
    .filter((n): n is string => !!n && !isPlaceholder(n))
    .join(' / ')
}

/**
 * 搜索（名称包含 或 拼音前缀）
 * @param keyword 关键词（中文或拼音首字母）
 * @param limit 返回条数上限
 */
export function searchRegions(keyword: string, limit = 20): RegionNode[] {
  const kw = keyword.trim().toLowerCase()
  if (!kw) return []
  const out: RegionNode[] = []
  for (const node of REGION_MAP.values()) {
    const nameHit = node.name.includes(keyword.trim())
    const pyHit = !!node.pinyin && node.pinyin.startsWith(kw)
    if (nameHit || pyHit) {
      out.push(node)
      if (out.length >= limit) break
    }
  }
  return out
}


/**
 * 管理员的细粒度模块授权（P1）
 *
 * 设计原则：
 *   · 权限点是「模块级」，不是按钮级——按钮级授权维护成本高，
 *     而运营实际分工是按模块（谁审资质、谁跟线索）切的。
 *   · SYSTEM / SUPER 不受模块表限制（SYSTEM 只做治理与审计，业务模块直接拦，
 *     见 api 的职责分离校验）；ADMIN 走 permissions 白名单。
 *   · 过期时间 `permissionExpireAt` 到期后权限自动回收（临时授权），
 *     不需要人工再去点一次「收回」。
 *   · 只有「能进哪个模块」由它控制；能不能看到完整手机号仍由
 *     `useSensitiveReveal` 按层级判定，两件事不要混。
 */
export type AdminPermission =
  | 'REVIEW'
  | 'ASSET'
  | 'LEAD'
  | 'AUCTION'
  | 'USER'
  | 'ENTERPRISE'
  | 'CONSIGN'
  | 'INVITE'
  | 'LOG'
  | 'SERVICE'
  | 'ADMIN'
  | 'FEATURE'

export interface PermissionMeta {
  key: AdminPermission
  label: string
  desc: string
  /** 对应后台路由；无独立路由的（如委托审核）留空，由所属页面控制 */
  route?: string
}

export const ADMIN_PERMISSIONS: PermissionMeta[] = [
  { key: 'REVIEW', label: '审核中心', desc: '企业资质、实名认证、资产上架审核', route: '/admin/reviews' },
  { key: 'ASSET', label: '资产与发布', desc: '上下架、成交、删除、回收站', route: '/admin/listings' },
  { key: 'LEAD', label: '线索管理', desc: '跟进、分配、成交、删除线索', route: '/admin/leads' },
  { key: 'AUCTION', label: '法拍场次', desc: '场次发布、报名审核、结果录入', route: '/admin/auctions' },
  { key: 'USER', label: '用户管理', desc: '实名审核、封禁解封、账号注销', route: '/admin/users' },
  { key: 'ENTERPRISE', label: '企业管理', desc: '企业资质审核、封禁、关联资产', route: '/admin/enterprises' },
  { key: 'CONSIGN', label: '委托审核', desc: '个人委托的受理与核验（审核中心内）' },
  { key: 'INVITE', label: '邀请码管理', desc: '生成、作废、删除邀请码', route: '/admin/invite-codes' },
  { key: 'LOG', label: '操作日志', desc: '审计日志查看与导出', route: '/admin/logs' },
  { key: 'SERVICE', label: '客服工作台', desc: '用户咨询的认领、回复与关闭', route: '/admin/cs' },
  { key: 'ADMIN', label: '管理员治理', desc: '管理员账号的增删改与授权', route: '/admin/admins' },
  { key: 'FEATURE', label: '功能开关', desc: '迭代期间停用/只读某个功能（默认仅系统管理员）', route: '/admin/features' }
]

export const ALL_ADMIN_PERMISSIONS: AdminPermission[] = ADMIN_PERMISSIONS.map((p) => p.key)

/** 运营管理员默认权限：除「管理员治理」「功能开关」外的业务模块（新建账号时可在弹窗里改） */
export const DEFAULT_ADMIN_PERMISSIONS: AdminPermission[] = ALL_ADMIN_PERMISSIONS.filter(
  (p) => p !== 'ADMIN' && p !== 'FEATURE'
)

export const PERMISSION_LABELS: Record<AdminPermission, string> = ADMIN_PERMISSIONS.reduce(
  (acc, p) => {
    acc[p.key] = p.label
    return acc
  },
  {} as Record<AdminPermission, string>
)

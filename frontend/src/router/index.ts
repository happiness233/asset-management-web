import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { hasAdminPermission, getAdminViewMode,
  type AdminPermission } from '@/api'
import { loadFeatures, isFeatureOff, featureForRole } from '@/utils/features'
import { fetchMaintenance } from '@/api'

/**
 * 路由结构（MVP 一个工程、两个路由区）
 * - 前台：/            使用 PortalLayout
 * - 后台：/admin       使用 AdminLayout，需 ADMIN 角色
 */
const routes: RouteRecordRaw[] = [
  // ---------------- 前台 ----------------
  {
    path: '/',
    component: () => import('@/layouts/PortalLayout.vue'),
    children: [
      { path: '', name: 'Home', component: () => import('@/views/portal/HomeView.vue'), meta: { title: '首页' } },
      { path: 'listings', name: 'Listings', component: () => import('@/views/portal/ListingsView.vue'), meta: { title: '资产大厅', feature: 'ASSET_ZONE' } },
      { path: 'listings/:id', name: 'ListingDetail', component: () => import('@/views/portal/ListingDetailView.vue'), meta: { title: '资产详情', feature: 'ASSET_ZONE' } },
      { path: 'foreclosure', name: 'Foreclosure', component: () => import('@/views/portal/ForeclosureView.vue'), meta: { title: '法拍专区', feature: 'FORECLOSURE' } },
      { path: 'maintenance', name: 'Maintenance', component: () => import('@/views/portal/MaintenanceView.vue'), meta: { title: '功能维护中' } },
      // 用户中心（独立布局：左侧菜单 + 右侧内容）
      {
        path: 'my',
        component: () => import('@/layouts/UserCenterLayout.vue'),
        meta: { requiresAuth: true },
        children: [
          { path: '', name: 'UserCenter', component: () => import('@/views/user/UserCenterView.vue'), meta: { title: '个人中心' } },
          { path: 'leads', name: 'UserLeads', component: () => import('@/views/user/UserLeadsView.vue'), meta: { title: '意向资产', feature: 'LEAD_INTENT' } },
          { path: 'consignments', name: 'UserConsignments', component: () => import('@/views/user/UserConsignmentsView.vue'), meta: { title: '我的委托', feature: 'CONSIGNMENT' } },
          { path: 'auction-signups', name: 'UserAuctionSignups', component: () => import('@/views/user/UserAuctionSignupsView.vue'), meta: { title: '我的法拍报名', feature: 'FORECLOSURE' } },
          { path: 'favorites', name: 'UserFavorites', component: () => import('@/views/user/UserFavoritesView.vue'), meta: { title: '我的关注' } },
          { path: 'history', name: 'UserHistory', component: () => import('@/views/user/UserHistoryView.vue'), meta: { title: '浏览记录' } },
          { path: 'messages', name: 'UserMessages', component: () => import('@/views/user/UserMessagesView.vue'), meta: { title: '系统消息' } },
          { path: 'cs', name: 'UserCs', component: () => import('@/views/user/UserCsView.vue'), meta: { title: '我的客服', feature: 'USER_CS' } },
          { path: 'certification', name: 'UserCertification', component: () => import('@/views/user/UserCertificationView.vue'), meta: { title: '认证中心', feature: 'USER_CERT' } },
          { path: 'profile', name: 'UserProfile', component: () => import('@/views/user/UserProfileView.vue'), meta: { title: '账号资料', feature: 'USER_PROFILE' } },
          {
            path: 'listings',
            name: 'UserListings',
            component: () => import('@/views/user/UserListingsView.vue'),
            meta: { title: '我发布的资产', requiresEnterprise: true, feature: 'ENTERPRISE_PUBLISH' }
          }
        ]
      }
    ]
  },

  // ---------------- 登录 / 注册 ----------------
  { path: '/login', name: 'Login', component: () => import('@/views/LoginView.vue'), meta: { title: '登录' } },
  { path: '/register', name: 'Register', component: () => import('@/views/RegisterView.vue'), meta: { title: '注册' } },
  // 找回密码：匿名可访问——登录不了的人才会用它，不能被登录守卫挡住
  { path: '/forgot-password', name: 'ForgotPassword', component: () => import('@/views/ForgotPasswordView.vue'), meta: { title: '找回密码' } },

  // ---------------- 后台 ----------------
  {
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    meta: { requiresAuth: true, requiresAdmin: true },
    children: [
      { path: '', redirect: '/admin/dashboard' },
      { path: 'dashboard', name: 'AdminDashboard', component: () => import('@/views/admin/DashboardView.vue'), meta: { title: '工作台' } },
      { path: 'reviews', name: 'AdminReviews', component: () => import('@/views/admin/AdminReviewCenterView.vue'), meta: { title: '审核中心', perm: 'REVIEW', business: true } },
      // 资产审核已并入「审核中心」，旧链接保留重定向，避免书签/外链 404
      { path: 'asset-review', redirect: (to) => ({ path: '/admin/reviews', query: { ...to.query, tab: 'asset' } }) },
      { path: 'listings', name: 'AdminListings', component: () => import('@/views/admin/AdminListingsView.vue'), meta: { title: '资产管理', perm: 'ASSET', business: true } },
      { path: 'leads', name: 'AdminLeads', component: () => import('@/views/admin/AdminLeadsView.vue'), meta: { title: '线索管理', perm: 'LEAD', business: true } },
      { path: 'auctions', name: 'AdminAuctions', component: () => import('@/views/admin/AdminAuctionView.vue'), meta: { title: '法拍管理', perm: 'AUCTION', business: true } },
      { path: 'auctions/:id', name: 'AdminAuctionDetail', component: () => import('@/views/admin/AdminAuctionDetailView.vue'), meta: { title: '法拍场次详情', perm: 'AUCTION', business: true } },
      { path: 'leads/:listingId', name: 'AdminLeadDetail', component: () => import('@/views/admin/AdminLeadDetailView.vue'), meta: { title: '标的线索详情', perm: 'LEAD', business: true } },
      // 用户 / 企业属于「账号治理」：治理模式下同样可用，不加 business 标记
      { path: 'users', name: 'AdminUsers', component: () => import('@/views/admin/AdminUsersView.vue'), meta: { title: '用户管理', perm: 'USER' } },
      { path: 'enterprises', name: 'AdminEnterprises', component: () => import('@/views/admin/AdminEnterprisesView.vue'), meta: { title: '企业管理', perm: 'ENTERPRISE' } },
      { path: 'admins', name: 'AdminAdmins', component: () => import('@/views/admin/AdminAdminsView.vue'), meta: { title: '管理员', requiresSuper: true, perm: 'ADMIN' } },
      { path: 'approvals', name: 'AdminApprovals', component: () => import('@/views/admin/AdminApprovalsView.vue'), meta: { title: '敏感操作复核', requiresSuper: true, perm: 'ADMIN' } },
          { path: 'invite-codes', name: 'AdminInviteCodes', component: () => import('@/views/admin/AdminInviteCodesView.vue'), meta: { title: '邀请码管理', perm: 'INVITE' } },
      { path: 'logs', name: 'AdminLogs', component: () => import('@/views/admin/AdminLogsView.vue'), meta: { title: '操作日志', perm: 'LOG' } },
      { path: 'cs', name: 'AdminCs', component: () => import('@/views/admin/AdminCsView.vue'), meta: { title: '客服工作台', perm: 'SERVICE', business: true } },
      { path: 'features', name: 'AdminFeatures', component: () => import('@/views/admin/AdminFeaturesView.vue'), meta: { title: '功能开关', perm: 'FEATURE' } },
      // 密码找回：个人与企业的申请同一张表，用户管理或企业管理任一权限都可处理
      { path: 'password-resets', name: 'AdminPasswordResets', component: () => import('@/views/admin/AdminPasswordResetsView.vue'), meta: { title: '密码找回', perm: 'USER' } },
      { path: 'regions', name: 'AdminRegions', component: () => import('@/views/admin/AdminRegionsView.vue'), meta: { title: '区划数据', requiresSuper: true, perm: 'ADMIN' } }
    ]
  },

  { path: '/:pathMatch(.*)*', name: 'NotFound', component: () => import('@/views/NotFoundView.vue'), meta: { title: '页面不存在' } }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

/** 全局前置守卫：登录与角色校验 */
router.beforeEach(async (to) => {
  const userStore = useUserStore()

  // 全站维护：路由层面先把人带到维护页（服务端拦截器仍会把 API 请求 423）。
  // 放行维护页本身避免死循环；SYSTEM 管理员穿透，才能进后台把开关关掉。
  // 查询失败按"未维护"处理——接口抖动不该让整站变成维护页。
  if (to.path !== '/maintenance' && !userStore.isSystemAdmin) {
    try {
      const mt = await fetchMaintenance()
      if (mt?.state === 'ON') return { path: '/maintenance' }
    } catch { /* 读不到就按正常访问 */ }
  }

  if (to.meta.requiresAuth && !userStore.isLogin) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  // 系统管理 → 管理员：仅超级管理员可进（真正拦截仍在后端）
  if (to.meta.requiresSuper && !userStore.isSuperAdmin) {
    ElMessage?.warning?.('该页面仅超级管理员可访问')
    return { path: '/admin/dashboard' }
  }
  if (to.meta.requiresAdmin && !userStore.isAdmin) {
    return { path: '/login', query: { redirect: to.fullPath, needAdmin: '1' } }
  }
  if (to.meta.requiresAdmin && userStore.isAdmin) {
    // 进入后台前拉一次最新资料。后台刚给这个管理员改了权限时，
    // 不必重新登录就能看到新菜单；服务端裁决本来就是现查库，前端得跟上。
    await userStore.refreshProfile()
    // 会话安全（空闲超时 / 账号停用）由服务端 SessionGuard 在每个请求上权威判定，
    // 超时返回 401，请求拦截器统一清登录态并跳登录页；前端不再做本地会话判定。
    // 系统管理员视图模式：治理模式（默认）只看系统管理，管理模式放行全部业务页
    if (userStore.isSystemAdmin && getAdminViewMode() === 'GOVERNANCE') {
      // 工作台是只读概览，治理模式下也允许停留；业务页（审核 / 资产 / 线索 / 法拍）拦下
      if (to.meta.business) {
        ElMessage?.warning?.('当前为治理模式：只能做账号治理与审计，业务操作请先切换到管理模式')
        return { path: '/admin/dashboard' }
      }
    }
    // P1 细粒度模块授权：没有该模块权限不能进
    const perm = to.meta.perm as AdminPermission | undefined
    if (perm && !hasAdminPermission(perm)) {
      ElMessage?.warning?.('当前账号未开通该模块权限，请联系系统管理员授权')
      return { path: '/admin/dashboard' }
    }
  }
  // 企业专属页面：非企业账号回个人中心
  if (to.meta.requiresEnterprise && !userStore.isEnterprise) {
    return { path: '/my' }
  }
  // 前台个人功能：管理员不需要（意向、关注、浏览、委托、法拍报名、实名认证）
  const USER_ONLY_PATHS = [
    '/my/leads', '/my/consignments', '/my/auction-signups',
    '/my/favorites', '/my/history', '/my/certification'
  ]
  if (userStore.isAdmin && USER_ONLY_PATHS.includes(to.path)) {
    ElMessage?.warning?.('管理员账号不参与前台个人业务，请前往运营后台')
    return { path: '/my' }
  }
  // 委托是个人业务，企业账号不适用
  if (userStore.isEnterprise && to.path === '/my/consignments') {
    return { path: '/my' }
  }
  // 已登录用户访问登录页/注册页 → 回首页
  if ((to.name === 'Login' || to.name === 'Register') && userStore.isLogin) {
    return { path: userStore.isAdmin ? '/admin/dashboard' : '/' }
  }

  // 功能开关：迭代期间被停用的功能，直接把用户带到维护页。
  // 这里只是体验层——真正的拦截在服务端拦截器，前端绕不过去。
  // 认证中心 / 我的客服 / 账号资料 三个页面个人与企业各自有独立开关，
  // 这里按登录身份换码（与服务端 FeatureCatalog.forRole 同一套规则）。
  const feature = to.meta.feature as string | undefined
  if (feature) {
    await loadFeatures()
    const code = featureForRole(feature, userStore.isEnterprise)
    if (isFeatureOff(code)) {
      return { path: '/maintenance', query: { feature: code } }
    }
  }

  document.title = to.meta.title ? `${to.meta.title} · 资产处置平台` : '资产处置平台'
  return true
})

export default router

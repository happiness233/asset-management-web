/**
 * 个人中心「同步读函数」的服务端数据缓存（真实模式专用）。
 *
 * 为什么需要它：api/index.ts 里有 6 个同步函数（isFavorite / isAuctionReminded /
 * listingFavoriteCount / favoriteCountOf / leadCountOf / myLeadTimesOf），其中
 * leadCountOf 还在 ListingCard 的模板里直接调用，签名不可能改成 Promise。
 * 真实模式改为页面加载时拉一次 `/api/portal/my/state` 快照放进响应式缓存，
 * 同步函数读缓存、写操作后同步更新缓存，页面无需改动交互。
 *
 * 用 Vue reactive 包 Set/Map：模板里的同步读会被依赖收集，快照到达后自动重渲染，
 * 不会出现「首屏显示 0 人有意向、刷新才对」的中间态。
 */
import { reactive } from 'vue'

export interface MyStateSnapshot {
  favoriteIds: number[]
  favoriteCounts: Record<string, number>
  leadCounts: Record<string, number>
  myLeadTimes: Record<string, number>
  reminderIds: number[]
  favoriteCount: number
  historyCount: number
  messageUnread: number
  leadCount: number
  leadAssetCount: number
  myListingCount: number
  myListingOnline: number
  myListingPendingReview: number
  identityStatus: string
  enterpriseStatus: string
}

export interface MyOverview {
  favoriteCount: number
  historyCount: number
  messageUnread: number
  leadCount: number
  leadAssetCount: number
  myListingCount: number
  myListingOnline: number
  myListingPendingReview: number
  identityStatus: string
  enterpriseStatus: string
}

function emptyOverview(): MyOverview {
  return {
    favoriteCount: 0, historyCount: 0, messageUnread: 0,
    leadCount: 0, leadAssetCount: 0, myListingCount: 0,
    myListingOnline: 0, myListingPendingReview: 0,
    identityStatus: 'NONE', enterpriseStatus: 'NONE'
  }
}

export const myState = reactive({
  favoriteIds: new Set<number>(),
  reminderIds: new Set<number>(),
  favoriteCounts: new Map<number, number>(),
  leadCounts: new Map<number, number>(),
  myLeadTimes: new Map<number, number>(),
  overview: emptyOverview(),
  hydrated: false
})

function replaceSet(target: Set<number>, values?: number[]) {
  target.clear()
  ;(values || []).forEach((v) => target.add(Number(v)))
}

function replaceMap(target: Map<number, number>, values?: Record<string, number>) {
  target.clear()
  Object.entries(values || {}).forEach(([k, v]) => target.set(Number(k), Number(v)))
}

/** 应用服务端快照（每次 hydrate / fetchMyOverview 都会覆盖，不做增量合并） */
export function applyMyState(s: MyStateSnapshot) {
  replaceSet(myState.favoriteIds, s.favoriteIds)
  replaceSet(myState.reminderIds, s.reminderIds)
  replaceMap(myState.favoriteCounts, s.favoriteCounts)
  replaceMap(myState.leadCounts, s.leadCounts)
  replaceMap(myState.myLeadTimes, s.myLeadTimes)
  Object.assign(myState.overview, {
    favoriteCount: Number(s.favoriteCount) || 0,
    historyCount: Number(s.historyCount) || 0,
    messageUnread: Number(s.messageUnread) || 0,
    leadCount: Number(s.leadCount) || 0,
    leadAssetCount: Number(s.leadAssetCount) || 0,
    myListingCount: Number(s.myListingCount) || 0,
    myListingOnline: Number(s.myListingOnline) || 0,
    myListingPendingReview: Number(s.myListingPendingReview) || 0,
    identityStatus: s.identityStatus || 'NONE',
    enterpriseStatus: s.enterpriseStatus || 'NONE'
  })
  myState.hydrated = true
}

/** 收藏写操作后立刻回写缓存，避免等下一次接口往返 */
export function markFavorite(listingId: number, favorited: boolean, total?: number) {
  if (favorited) myState.favoriteIds.add(listingId)
  else myState.favoriteIds.delete(listingId)
  myState.favoriteCounts.set(listingId, Math.max(0, (myState.favoriteCounts.get(listingId) || 0) + (favorited ? 1 : -1)))
  myState.overview.favoriteCount = typeof total === 'number' ? total : myState.favoriteIds.size
}

export function markReminder(listingId: number, enabled: boolean) {
  if (enabled) myState.reminderIds.add(listingId)
  else myState.reminderIds.delete(listingId)
}

/** 退出登录 / 切换账号时清空，避免把上一个人的收藏状态带给下一个人 */
export function resetMyState() {
  myState.favoriteIds.clear()
  myState.reminderIds.clear()
  myState.favoriteCounts.clear()
  myState.leadCounts.clear()
  myState.myLeadTimes.clear()
  Object.assign(myState.overview, emptyOverview())
  myState.hydrated = false
}

/** fetchMyOverview 的返回契约（11 个字段） */
export function overviewFromState(): MyOverview {
  return { ...myState.overview }
}

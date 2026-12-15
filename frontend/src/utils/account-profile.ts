/**
 * 账号类型展示配置：名称、徽标、能力标签统一来自后端 `/api/auth/account-profiles`。
 *
 * 为什么有兜底：这是纯展示配置，接口抖动时不能让注册页/资料页变空白；
 * 兜底值只保证可读，后端连通后会被真实配置覆盖。
 */
import { fetchAccountProfiles, type AccountProfile } from '@/api'

const FALLBACK: AccountProfile[] = [
  {
    code: 'PERSONAL', name: '个人账号', badge: '个人', tagline: '面向个人用户的资产服务入口',
    capabilities: ['资产委托', '意向对接', '法拍报名']
  },
  {
    code: 'ENTERPRISE', name: '企业账号', badge: '企业', tagline: '面向机构用户的资产处置入口',
    capabilities: ['资产发布', '机构处置', '资质审核']
  }
]

let cache: AccountProfile[] | null = null
let inflight: Promise<AccountProfile[]> | null = null

/** 拉取并缓存；调用方不必关心并发与失败 */
export async function loadAccountProfiles(force = false): Promise<AccountProfile[]> {
  if (cache && !force) return cache
  if (inflight) return inflight
  inflight = fetchAccountProfiles()
    .then((list) => (cache = list?.length ? list : FALLBACK))
    .catch(() => (cache = FALLBACK))
    .finally(() => { inflight = null })
  return inflight
}

/** 同步读取当前缓存（未加载时返回兜底，适合模板里直接用） */
export function accountProfile(code: 'PERSONAL' | 'ENTERPRISE'): AccountProfile {
  return (cache || FALLBACK).find((p) => p.code === code) || FALLBACK[0]
}

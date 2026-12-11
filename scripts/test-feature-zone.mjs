// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  资产专区（父）与 资产大厅 / 出售 / 招商（子）的开关语义（v5.97）
//
//  结构：ASSET_ZONE（父，接口总开关）
//        ├ PORTAL_HALL（资产大厅 = 无筛选的"全部"视图）
//        ├ PORTAL_SALE（出售）
//        └ PORTAL_INVEST（招商）
//
//  口径：
//   · 停父级 → 列表接口 423（整块维护），子项原因取父级那条
//   · 停「出售 / 招商」→ 列表与推荐里不再出现该类资产，**详情仍可直达**
//   · 停「资产大厅」→ 默认（全部）视图为空，出售/招商分区照常可用
//  跑完把全部开关复位。
// ===================================================================
/**
 * 验证：资产专区（父）+ 资产大厅/出售/招商（子）的开关语义
 */
import { ADMIN_PASS } from './e2e-admin.mjs'
import { execSync } from 'node:child_process'

const BASE = 'http://127.0.0.1:8081'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const sql = (q) => execSync(`${MYSQL} ${JSON.stringify(q.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()

const checks = []
const check = (n, ok, extra = '') => { checks.push(ok); console.log(`  ${ok ? '✓' : '✗'} ${n}${extra ? '  → ' + extra : ''}`) }

async function api(path, token, { method = 'GET', body } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const t = await r.text(); let j = null; try { j = JSON.parse(t) } catch {}
  return { status: r.status, json: j, text: t }
}

const login = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
const token = login.json.data.token

// 从确定的"全部启用"开始：直改库不会清服务端 5 秒缓存，
// 上一套用例刚停过某个开关时会读到旧值（表现为"停用前数据就不对"）。
sql("UPDATE sys_feature_switch SET state='ON', reason=NULL, eta=NULL")

const setState = async (code, state, reason = '验证：分区开关') => {
  const r = await api(`/api/admin/features/${code}`, token, { method: 'PUT', body: { state, reason: state === 'ON' ? undefined : reason } })
  if (r.json?.code !== 0) throw new Error(`${code}=${state} 失败：${r.json?.message}`)
  await new Promise((s) => setTimeout(s, 900))
  return r
}
// 调一次开关接口把服务端缓存删掉（内容仍是启用，只为刷缓存）
await setState('ASSET_ZONE', 'ON')

const totalOf = async (qs = '') => {
  const r = await api(`/api/portal/listings?page=1&size=5${qs}`, '', {})
  return { status: r.status, total: r.json?.data?.total, list: r.json?.data?.list || [] }
}

console.log('\n【1】清单结构：资产专区下挂三项')
const list = (await api('/api/admin/features', token)).json.data
check('功能总数 27', list.length === 27, `${list.length}`)
const zone = list.find((x) => x.code === 'ASSET_ZONE')
check('资产专区是顶级、前台', zone && !zone.parent && zone.scope === 'PORTAL', JSON.stringify(zone && { p: zone.parent, s: zone.scope }))
const kids = list.filter((x) => x.parent === 'ASSET_ZONE').map((x) => x.code)
check('子项为 资产大厅/出售/招商',
  kids.length === 3 && ['PORTAL_HALL', 'PORTAL_SALE', 'PORTAL_INVEST'].every((c) => kids.includes(c)),
  kids.join(','))

console.log('\n【2】停用「出售」：列表与推荐里不再出现，详情仍可访问')
const saleId = sql("SELECT id FROM listing WHERE publish_type='SALE' AND status='PUBLISHED' AND deleted=0 LIMIT 1")
await setState('PORTAL_SALE', 'OFF', '验证：出售类资产盘点中')
const all = await totalOf()
check('全部列表仍有数据（只是不含出售）', all.status === 200 && all.total > 0, `total=${all.total}`)
check('列表里没有出售类资产', !all.list.some((x) => x.publishType === 'SALE'),
  all.list.map((x) => x.publishType).join(','))
const saleOnly = await totalOf('&publishType=SALE')
check('按出售筛选结果为空', saleOnly.status === 200 && saleOnly.total === 0, `total=${saleOnly.total}`)
if (saleId) {
  const detail = await api(`/api/portal/listings/${saleId}`, '', {})
  check('出售资产详情仍可直达（不 404）', detail.status === 200, `status=${detail.status}`)
}
const rec = await api('/api/portal/listings/recommend?size=12', '', {})
check('推荐位也不含出售类', !(rec.json?.data || []).some((x) => x.publishType === 'SALE'),
  (rec.json?.data || []).map((x) => x.publishType).join(','))
await setState('PORTAL_SALE', 'ON')

console.log('\n【3】停用「资产大厅」（全部视图）：默认视图为空，出售/招商仍可用')
await setState('PORTAL_HALL', 'OFF', '验证：大厅首页改版中')
const def = await totalOf()
check('默认（全部）视图为空', def.status === 200 && def.total === 0, `total=${def.total}`)
const invest = await totalOf('&publishType=INVEST')
check('招商分区仍能访问', invest.status === 200 && invest.total > 0, `total=${invest.total}`)
await setState('PORTAL_HALL', 'ON')

console.log('\n【4】停用父级「资产专区」：整块 423')
await setState('ASSET_ZONE', 'OFF', '验证：资产专区整体改造')
const blocked = await totalOf()
check('列表接口 423', blocked.status === 423, `status=${blocked.status}`)
const blockedSale = await totalOf('&publishType=SALE')
check('出售/招商也一并 423', blockedSale.status === 423, `status=${blockedSale.status}`)
const feats = await api('/api/portal/features', '', {})
const codes = (feats.json?.data || []).map((x) => x.code)
check('前台状态同时下发父级与三个子项',
  ['ASSET_ZONE', 'PORTAL_HALL', 'PORTAL_SALE', 'PORTAL_INVEST'].every((c) => codes.includes(c)),
  codes.join(','))
const zoneNotice = (feats.json?.data || []).find((x) => x.code === 'PORTAL_HALL')
check('子项原因取父级那条', zoneNotice?.reason === '验证：资产专区整体改造', zoneNotice?.reason)

sql("UPDATE sys_feature_switch SET state='ON', reason=NULL, eta=NULL")
sql("DELETE FROM sys_operation_log WHERE operation_type='FEATURE_TOGGLE' AND params LIKE '%验证%'")
check('已复位', Number(sql("SELECT COUNT(*) FROM sys_feature_switch WHERE state<>'ON'")) === 0)

const failed = checks.filter((c) => !c).length
console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
if (failed) process.exitCode = 1

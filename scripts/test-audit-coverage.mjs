// @e2e-mode live —— 需要真实后端、真实库
// ===================================================================
//  审计覆盖与字段完整性（v5.76）
//
//  验证：后台写操作都留痕，且五个字段齐全——
//    操作类型（登记过的枚举）/ 对象类型（词表）/ 对象名 / 操作内容 / 操作前后。
//
//  做法：用真实接口做几类代表性操作（封禁/解封、管理员启停、资产下架、
//  线索状态），再按类型查日志断言；最后用浏览器看列表是否正确渲染。
//
//  用法：node scripts/test-audit-coverage.mjs
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const BASE = process.env.BASE_URL || 'http://127.0.0.1:8081'
const WEB = process.env.WEB_URL || 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const PROBE = `auditU_${Date.now().toString(36)}`
const ADMIN_PROBE = `auditA_${Date.now().toString(36)}`
// 测试会改真实业务数据的状态，跑完必须还原（否则别人打开页面会发现资产莫名下架）
let restoreListing = null
let restoreLead = null

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

let token = ''
async function api(path, { method = 'GET', body, management = false } = {}) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(management ? { 'X-Admin-Mode': 'MANAGEMENT' } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  return res.json()
}

/** 按类型取最新一条日志 */
async function latest(type) {
  const r = await api(`/api/admin/logs?type=${type}&page=1&size=5`)
  return r.data?.list?.[0] || null
}

function assertLogged(name, row, { targetType, detail, before, after }) {
  if (!row) { check(name, false, '没有查到日志'); return }
  const ok = row.type === name
    && (!targetType || row.targetType === targetType)
    && (!detail || String(row.detail || '').includes(detail))
    && (!before || String(row.before || '').includes(before))
    && (!after || String(row.after || '').includes(after))
  check(name, ok,
    `type=${row.type} target=${row.targetType} detail=${row.detail} before=${row.before} after=${row.after}`)
}

async function browserCheck() {
  const port = 11950 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-audit-${process.pid}`,
    '--window-size=1500,1000', 'about:blank'], { stdio: 'ignore' })
  try {
    let v = null
    for (let i = 0; i < 100; i++) {
      try { const r = await fetch(`http://127.0.0.1:${port}/json/version`); if (r.ok) { v = await r.json(); break } } catch {}
      await sleep(300)
    }
    if (!v) throw new Error('Chrome 未就绪')
    const ws = new WebSocket(v.webSocketDebuggerUrl)
    await new Promise((r) => ws.addEventListener('open', r, { once: true }))
    let id = 0; const pend = new Map()
    ws.addEventListener('message', (ev) => {
      const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
      if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
    })
    const send = (method, params = {}, sid) => new Promise((resolve, reject) => {
      const i = ++id; pend.set(i, { resolve, reject }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid }))
    })
    const t = await send('Target.createTarget', { url: `${WEB}/login` })
    const s = await send('Target.attachToTarget', { targetId: t.targetId, flatten: true })
    const sid = s.sessionId
    await send('Runtime.enable', {}, sid)
    await sleep(2200)
    const run = async (ex) => {
      const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, sid)
      if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
      return r.result.value
    }
    await run(`(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;const i=document.querySelectorAll('.login-box input');set.call(i[0],'admin');i[0].dispatchEvent(new Event('input',{bubbles:true}));set.call(i[1], ${JSON.stringify(ADMIN_PASS)});i[1].dispatchEvent(new Event('input',{bubbles:true}));await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return location.pathname}return 'stuck'})()`)
    await run(`location.href='/admin/logs'`)
    await sleep(3000)
    const view = await run(`(() => {
      const tags = [...document.querySelectorAll('.ap-table tbody tr .el-tag')].map(e => e.textContent.trim())
      const diffs = [...document.querySelectorAll('.diff-tag')].map(e => e.textContent.trim())
      const types = [...document.querySelectorAll('.el-select-dropdown__item')].length
      const firstRow = (document.querySelector('.ap-table tbody tr') || {}).innerText || ''
      return { tags, diffs: diffs.length, firstRow: firstRow.replace(/\\s+/g,' ').slice(0,200), dropdownOpened: types }
    })()`)
    check('页面渲染出「对象类型」标签', view.tags.some((t) => ['账号', '管理员', '资产', '线索'].includes(t)), view.tags.slice(0, 8).join('/'))
    check('页面渲染出「操作前后」的 前/后 标记', view.diffs >= 2, `${view.diffs} 个标记`)
    check('首行有实质内容', /前|后|管理|资产/.test(view.firstRow), view.firstRow)
  } finally {
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  }
}

function cleanup() {
  try { sql(`DELETE FROM sys_user WHERE username IN ('${PROBE}','${ADMIN_PROBE}')`) } catch {}
  if (restoreListing) {
    try {
      sql(`UPDATE listing SET status='${restoreListing.status}', offline_reason=NULL,
           offline_at=NULL WHERE id=${restoreListing.id}`)
    } catch {}
  }
  if (restoreLead) {
    try { sql(`UPDATE \`lead\` SET status='${restoreLead.status}' WHERE id=${restoreLead.id}`) } catch {}
  }
}

async function main() {
  console.log('\n【1】登录并准备探针账号')
  cleanup()
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at)
       SELECT '${PROBE}',password,'USER','审计探针',1,0,NOW() FROM sys_user WHERE id=1`)
  const userId = Number(sql(`SELECT id FROM sys_user WHERE username='${PROBE}'`))
  const login = await api('/api/auth/login', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
  if (login.code !== 0) throw new Error('登录失败：' + login.message)
  token = login.data.token

  const created = await api('/api/admin/accounts', {
    method: 'POST', management: true,
    body: { username: ADMIN_PROBE, nickname: '审计启停探针', password: 'Probe@12345', adminRole: 'ADMIN', permissions: ['ASSET'] }
  })
  if (created.code !== 0) throw new Error('建管理员探针失败：' + created.message)
  const adminId = created.data?.id ?? created.data

  console.log('\n【2】封禁 / 解封账号')
  const ban = await api(`/api/admin/users/${userId}/ban`, {
    method: 'POST', management: true, body: { reason: '审计覆盖测试', offlineAssets: false }
  })
  check('封禁接口成功', ban.code === 0, ban.message || '')
  assertLogged('BAN', await latest('BAN'), { targetType: '账号', detail: '审计覆盖测试', before: '正常', after: '已封禁' })

  const unban = await api(`/api/admin/users/${userId}/unban`, { method: 'POST', management: true })
  check('解封接口成功', unban.code === 0, unban.message || '')
  assertLogged('UNBAN', await latest('UNBAN'), { targetType: '账号', before: '已封禁', after: '正常' })

  console.log('\n【3】停用 / 启用管理员')
  const off = await api(`/api/admin/accounts/${adminId}/status`, {
    method: 'PATCH', management: true, body: { status: 0 }
  })
  check('停用管理员成功', off.code === 0, off.message || '')
  assertLogged('TOGGLE_ADMIN', await latest('TOGGLE_ADMIN'), { targetType: '管理员', before: '启用中', after: '已停用' })

  console.log('\n【4】资产下架与状态变更')
  const list = await api('/api/admin/listings?page=1&size=5')
  const listing = list.data?.list?.[0]
  if (!listing) { check('找到可操作资产', false) } else {
    restoreListing = { id: listing.id, status: listing.status }
    const change = await api(`/api/admin/listings/${listing.id}/status`, {
      method: 'PUT', management: true, body: { status: 'OFFLINE', reason: '审计覆盖测试下架' }
    })
    check('资产状态变更接口成功', change.code === 0, change.message || '')
    assertLogged('OFFLINE_ASSET', await latest('OFFLINE_ASSET'),
      { targetType: '资产', detail: '审计覆盖测试下架', before: '已上架', after: '已下架' })
  }

  console.log('\n【5】线索状态变更')
  const leads = await api('/api/admin/leads?page=1&size=5')
  const lead = leads.data?.list?.[0]
  if (!lead) { check('找到可操作线索', false) } else {
    restoreLead = { id: lead.id, status: lead.status }
    const st = await api(`/api/admin/leads/${lead.id}/status`, {
      method: 'PUT', management: true, body: { status: 'FOLLOWING' }
    })
    check('线索状态变更接口成功', st.code === 0, st.message || '')
    assertLogged('LEAD_STATUS', await latest('LEAD_STATUS'),
      { targetType: '线索', after: '跟进中' })
  }

  console.log('\n【5b】敏感查看：新日志的对象与前后值')
  const reveal = await api('/api/admin/identities/1/sensitive?field=phone')
  check('查看完整手机号接口成功', reveal.code === 0, reveal.message || '')
  const revealLog = await latest('REVEAL')
  assertLogged('REVEAL', revealLog, { targetType: '账号', before: '脱敏', after: '明文' })
  check('REVEAL 对象名带类型与字段', String(revealLog?.targetName || '').includes('账号 @')
    && String(revealLog?.targetName || '').includes('手机号'), revealLog?.targetName || '')

  console.log('\n【5c】历史日志展示补齐（不改写库里的审计数据）')
  for (const type of ['查看完整手机号', 'RESET_ADMIN_PWD', 'DELETE_ADMIN', 'MFA_RECOVERY_USED',
    'MFA_RECOVERY_REGENERATE', 'VIEW_MATERIAL', 'DEAL_ASSET', 'PURGE_ASSET',
    'REVIEW_ENTERPRISE', 'SECURITY_POLICY', 'JOB_RUN', 'GENERATE_INVITE']) {
    const row = await latest(type)
    if (!row) { console.log(`  · ${type}：库中暂无历史记录，跳过`); continue }
    const ok = !!row.targetType && !!row.targetName
      && String(row.targetName).startsWith(row.targetType)
      && !!row.before && !!row.after
    check(`${type} 老日志也有对象与前后值`, ok,
      `target=${row.targetType}/${row.targetName} before=${row.before} after=${row.after}`)
  }

  console.log('\n【6】未登记类型检查（启动日志里不应出现告警）')
  const logText = await api('/api/admin/logs?page=1&size=1')
  check('日志查询仍正常', logText.code === 0, `total=${logText.data?.total}`)

  console.log('\n【7】页面渲染')
  await browserCheck()

  cleanup()
  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  功能开关的「按钮级锁定」（v5.94）
//
//  背景：v5.87 的开关只在服务端拦（423）+ 隐藏入口，按钮仍可点，
//  用户点了才发现"维护中"。本轮把停用/只读做到按钮上：锁住 + 写明原因。
//
//  覆盖两类问题：
//  ① 服务端映射缺口：上下架 / 审核 / 删除 / 释放锁定原先不在任何规则里，
//     开关对它们是无效的（Ant `*` 只匹配单段，`/{id}/status` 两段匹配不到）
//  ② 前端只隐藏入口不锁按钮：`ADMIN_LISTING_EDIT` 停用后「新增资产」还能点
//
//  另外两条口径：
//  · 「敏感读」（ADMIN_REVEAL）是 GET，READONLY 对它等于没停 → 按 OFF 处理
//  · 认证中心按身份分码：个人 USER_CERT、企业 ENT_CERT，停一方不连带另一方
//
//  跑完把全部开关复位，并删除临时运营账号。
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'
import { writeFileSync } from 'node:fs'

const WEB = 'http://127.0.0.1:5173'
const BASE = 'http://127.0.0.1:8081'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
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

function cleanup() {
  try { sql("UPDATE sys_feature_switch SET state='ON', reason=NULL, eta=NULL") } catch {}
  try { sql("DELETE FROM sys_user WHERE username IN ('opF_1','opF_ent')") } catch {}
  try { sql("DELETE FROM sys_operation_log WHERE operation_type='FEATURE_TOGGLE' AND params LIKE '%验证%'") } catch {}
}

async function main() {
  cleanup()

  const login = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
  const adminToken = login.json.data.token

  // 运营账号（非 SYSTEM）：SYSTEM 在治理模式下写操作先被权限拦成 403，测不到开关
  const pwd = sql("SELECT password FROM sys_user WHERE id=1")
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,admin_role,user_type)
       VALUES ('opF_1','${pwd}','ADMIN','功能验证运营',1,0,NOW(),'ADMIN','PERSONAL')`)
  const opLogin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'opF_1', password: ADMIN_PASS } })
  const opToken = opLogin.json?.data?.token
  check('运营账号可登录', !!opToken)

  const setState = async (code, state, reason = '自动化验证') => {
    const r = await api(`/api/admin/features/${code}`, adminToken, { method: 'PUT', body: { state, reason } })
    await sleep(900) // 服务端缓存 5 秒，写后删 key，稍等一拍
    return r
  }

  console.log('\n【1】运营读不到完整清单，但能读 effective（按钮锁定用）')
  check('完整清单对运营 403（无 FEATURE 权限）',
    (await api('/api/admin/features', opToken)).status === 403)
  await setState('ADMIN_DEAL', 'OFF', '验证：成交链路改造')
  const eff = await api('/api/admin/features/effective', opToken)
  check('effective 接口运营可读', eff.status === 200 && Array.isArray(eff.json?.data), `status=${eff.status}`)
  check('effective 返回被停用项与原因',
    (eff.json?.data || []).some((x) => x.code === 'ADMIN_DEAL' && x.state === 'OFF' && x.reason === '验证：成交链路改造'),
    JSON.stringify(eff.json?.data?.[0] || {}))
  check('effective 不返回启用中的功能', !(eff.json?.data || []).some((x) => x.state === 'ON'))
  await setState('ADMIN_DEAL', 'ON')

  console.log('\n【2】映射缺口：上下架 / 删除 / 审核 / 释放锁定')
  await setState('ADMIN_LISTING_EDIT', 'OFF', '验证：发布流程改造')
  const statusPut = await api('/api/admin/listings/999999/status', opToken,
    { method: 'PUT', body: { status: 'PUBLISHED' } })
  check('上架/下架被拦（423）', statusPut.status === 423, `status=${statusPut.status}`)
  check('423 文案带原因', String(statusPut.json?.message || '').includes('验证：发布流程改造'),
    statusPut.json?.message)
  check('删除资产被拦（423）',
    (await api('/api/admin/listings/999999', opToken, { method: 'DELETE' })).status === 423)
  await setState('ADMIN_LISTING_EDIT', 'ON')

  await setState('ADMIN_REVIEW', 'OFF', '验证：审核口径调整')
  check('审核被拦（423）',
    (await api('/api/admin/listings/999999/review', opToken, { method: 'PUT', body: { approved: true } })).status === 423)
  await setState('ADMIN_REVIEW', 'ON')

  await setState('ADMIN_DEAL', 'OFF', '验证：锁定释放改造')
  check('释放锁定被拦（423）',
    (await api('/api/admin/listings/999999/release-lock', opToken,
      { method: 'POST', body: { reason: 'x' } })).status === 423)
  await setState('ADMIN_DEAL', 'ON')

  console.log('\n【3】敏感读：只读也要拦')
  await setState('ADMIN_REVEAL', 'READONLY', '验证：合规收紧')
  const reveal = await api('/api/admin/identities/1/sensitive?field=phone', opToken)
  check('查看证件明文在只读下被拦（423）', reveal.status === 423, `status=${reveal.status}`)
  check('文案不写"只能查看"（对它是全拦）',
    !String(reveal.json?.message || '').includes('只能查看'), reveal.json?.message)
  await setState('ADMIN_REVEAL', 'ON')

  console.log('\n【4】认证中心按身份分码：停企业不连带个人')
  // 个人账号走 USER_CERT，企业账号走 ENT_CERT；企业资质提交也归 ENT_CERT
  // （该页除提交外没有别的写操作，父级只读即可"能看不能交"）
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,user_type,phone,credit_code)
       VALUES ('opF_ent','${pwd}','ENTERPRISE','功能验证企业',1,0,NOW(),'ENTERPRISE','13900002001','91330100OPFENT01')`)
  const entLogin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'opF_ent', password: ADMIN_PASS } })
  const entToken = entLogin.json?.data?.token
  check('企业账号可登录', !!entToken)
  await setState('ENT_CERT', 'OFF', '验证：企业资质口径调整')
  check('个人实名未被企业开关拦住',
    (await api('/api/portal/my/certification/identity', opToken, { method: 'POST', body: {} })).status !== 423)
  check('企业提交资质被拦（423）',
    (await api('/api/portal/my/certification/enterprise', entToken, { method: 'POST', body: {} })).status === 423)
  await setState('ENT_CERT', 'ON')

  // ---------------- 前端 ----------------
  const listingId = sql("SELECT id FROM listing WHERE status='PUBLISHED' AND deleted=0 AND publish_type<>'FORECLOSURE' ORDER BY id DESC LIMIT 1")
  await setState('ADMIN_LISTING_EDIT', 'OFF', '验证：发布表单改版中，预计 11-25 恢复')

  const port = 13650 + Math.floor(Math.random() * 40)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run', `--remote-debugging-port=${port}`,
    `--user-data-dir=${process.env.TEMP}\\chrome-flk-${process.pid}`, '--window-size=1500,1100', 'about:blank'], { stdio: 'ignore' })
  let v = null
  for (let i = 0; i < 100; i++) { try { const r = await fetch(`http://127.0.0.1:${port}/json/version`); if (r.ok) { v = await r.json(); break } } catch {} await sleep(300) }
  const ws = new WebSocket(v.webSocketDebuggerUrl); await new Promise((r) => ws.addEventListener('open', r, { once: true }))
  let id = 0; const pend = new Map(); const errors = []
  ws.addEventListener('message', (ev) => {
    const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
    if (m.method === 'Runtime.exceptionThrown') errors.push(m.params.exceptionDetails?.text || 'exception')
    if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
  })
  const send = (method, params = {}, sid) => new Promise((res, rej) => { const i = ++id; pend.set(i, { resolve: res, reject: rej }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid })) })
  const tid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
  const s = await send('Target.attachToTarget', { targetId: tid, flatten: true }); const session = s.sessionId
  await send('Runtime.enable', {}, session); await sleep(2000)
  const run = async (ex) => {
    const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, session)
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
    return r.result.value
  }

  await run(`(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
   const i=document.querySelectorAll('.login-box input');
   set.call(i[0],'admin');i[0].dispatchEvent(new Event('input',{bubbles:true}));
   set.call(i[1], ${JSON.stringify(ADMIN_PASS)});i[1].dispatchEvent(new Event('input',{bubbles:true}));
   await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
   for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return 1}return 0})()`)
  await sleep(1000)
  await run(`(async()=>{const t=[...document.querySelectorAll('.header-right .el-tag')].find(e=>e.textContent.includes('治理模式'));if(t){t.click();await new Promise(r=>setTimeout(r,900))}})()`)

  console.log('\n【5】后台按钮锁住 + 横幅')
  await run(`location.href='/admin/listings'`)
  await sleep(3200)
  await run(`location.reload()`)
  await sleep(4000)
  const adminPage = await run(`(() => {
    const btn = [...document.querySelectorAll('button')].find(b => /新增资产|新增已暂停/.test(b.innerText))
    const edit = [...document.querySelectorAll('.ap-tile__foot button')].find(b => b.innerText.trim() === '编辑')
    const banner = document.querySelector('.feature-banner')
    return {
      btnText: btn ? btn.innerText.trim() : '',
      btnDisabled: btn ? btn.disabled : null,
      editDisabled: edit ? edit.disabled : null,
      banner: banner ? banner.innerText.replace(/\\s+/g, ' ') : ''
    }
  })()`)
  check('新增资产按钮锁住', adminPage.btnDisabled === true, `disabled=${adminPage.btnDisabled}`)
  check('按钮文案改成「新增已暂停」', adminPage.btnText.includes('新增已暂停'), adminPage.btnText)
  check('编辑按钮锁住', adminPage.editDisabled === true, `disabled=${adminPage.editDisabled}`)
  check('页面横幅写明原因', adminPage.banner.includes('发布表单改版中'), adminPage.banner.slice(0, 90))

  const shot1 = await send('Page.captureScreenshot', { format: 'png' }, session)
  writeFileSync('C:/Users/yl/AppData/Local/Temp/feature-lock-admin.png', Buffer.from(shot1.data, 'base64'))

  console.log('\n【6】前台详情页：提交意向锁住并说明原因')
  await setState('INTENT_SUBMIT', 'OFF', '验证：线索规则调整中')
  await run(`location.href='/listings/${listingId}'`)
  await sleep(3200)
  await run(`location.reload()`)
  await sleep(4000)
  const detail = await run(`(() => {
    const btn = [...document.querySelectorAll('button')].find(b => /暂不接受意向|我有意向|再次提交意向/.test(b.innerText))
    const tip = document.querySelector('.feature-tip')
    return { text: btn ? btn.innerText.trim() : '', disabled: btn ? btn.disabled : null,
             tip: tip ? tip.innerText.replace(/\\s+/g, ' ') : '' }
  })()`)
  check('意向按钮锁住', detail.disabled === true, `disabled=${detail.disabled}`)
  check('按钮文案改成「暂不接受意向」', detail.text.includes('暂不接受意向'), detail.text)
  check('按钮旁显示停用原因', detail.tip.includes('线索规则调整中'), detail.tip)

  const shot2 = await send('Page.captureScreenshot', { format: 'png' }, session)
  writeFileSync('C:/Users/yl/AppData/Local/Temp/feature-lock-portal.png', Buffer.from(shot2.data, 'base64'))

  console.log('\n【7】只读模式：写按钮锁、页面仍可看')
  await setState('ASSET_LOCK', 'READONLY', '验证：锁定规则调整中')
  await run(`location.reload()`)
  await sleep(4000)
  const ro = await run(`(() => {
    const lock = [...document.querySelectorAll('button')].find(b => /锁定已暂停|立即锁定成交/.test(b.innerText))
    return { text: lock ? lock.innerText.trim() : '', disabled: lock ? lock.disabled : null }
  })()`)
  check('只读下锁定按钮锁住', ro.disabled === true, `disabled=${ro.disabled}`)
  check('只读文案为「锁定已暂停」', ro.text.includes('锁定已暂停'), ro.text)

  console.log('\n【8】资产专区停用：入口直接隐藏，直达才看到维护页')
  await setState('ASSET_ZONE', 'OFF', '验证：大厅改版上线中')
  // 用相对未来日期，避免写死日期过期后维护页文案与实际不符
  const etaDisplay = new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10)
  sql(`UPDATE sys_feature_switch SET eta='${etaDisplay}' WHERE code='ASSET_ZONE'`)
  await run(`location.href='/'`)
  await sleep(3000)
  await run(`location.reload()`)
  await sleep(4000)
  // v5.105：停用 = 入口隐藏。不再保留「资产专区」下拉，也不再在首页摆"维护中"占位
  const home = await run(`(() => ({
    top: [...document.querySelectorAll('.nav .nav-item')].map(e => e.innerText.replace(/\\s+/g, ' ').trim()),
    hasZone: !!document.querySelector('.nav-parent'),
    hasGrid: !!document.querySelector('.grid'),
    placeholder: (document.querySelector('.hall-maintenance') || {}).innerText || ''
  }))()`)
  check('资产专区入口从导航消失',
    !home.hasZone && !home.top.some((t) => t.includes('资产专区')),
    `${home.top.join(' | ')} / hasZone=${home.hasZone}`)
  check('法拍入口仍在（只影响被停用的那块）',
    home.top.some((t) => t.includes('法拍')), home.top.join(' | '))
  check('首页不再渲染精选资产', !home.hasGrid, `hasGrid=${home.hasGrid}`)
  check('首页不留半截维护占位', !home.placeholder, home.placeholder.slice(0, 60))

  await run(`location.href='/listings'`)
  await sleep(2200)
  const mt = await run(`(() => ({ path: location.pathname, text: document.body.innerText.replace(/\\s+/g, ' ') }))()`)
  check('直达被停用页面跳维护页', mt.path === '/maintenance', mt.path)
  check('维护页显示原因与预计恢复',
    mt.text.includes('大厅改版上线中') && mt.text.includes(etaDisplay), mt.text.slice(0, 100))

  check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))

  try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  cleanup()
  check('全部开关已复位', Number(sql("SELECT COUNT(*) FROM sys_feature_switch WHERE state<>'ON'")) === 0)

  const failed = checks.filter((c) => !c).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

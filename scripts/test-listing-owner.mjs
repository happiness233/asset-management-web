// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  资产与发布：发布主体必须标对（v5.85）
//
//  背景：企业发的资产在后台被一律显示成「平台自营」。
//  根因是前端拿 ownerAccountId 去演示用的账号名单里找，真实企业账号不在名单里 → 回退 PLATFORM。
//
//  ① 接口下发 ownerKind（服务端判定），企业资产 = ENTERPRISE，平台资产 = PLATFORM
//  ② 卡片上出现「发布方：企业名称」，封面徽标是「企业发布」而不是「平台自营」
//  ③ 平台自营的卡片仍然显示「平台运营」
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const BASE = process.env.BASE_URL || 'http://127.0.0.1:8081'
const WEB = process.env.WEB_URL || 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

async function api(path, token, { method = 'GET', body, management = false } = {}) {
  const r = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(management ? { 'X-Admin-Mode': 'MANAGEMENT' } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  return r.json()
}

async function login(username, password) {
  const r = await api('/api/auth/login', '', { method: 'POST', body: { username, password } })
  if (r.code !== 0) throw new Error(`登录 ${username} 失败：${r.message}`)
  return r.data.token
}

// 找一条「企业账号发布 + 已上架」的资产；库里没有就临时造一条，跑完自动删除
let ent = sql(`SELECT l.id, l.title, u.company FROM listing l
  JOIN sys_user u ON u.id = l.owner_account_id
  WHERE l.deleted = 0 AND u.user_type = 'ENTERPRISE'
  ORDER BY l.id DESC LIMIT 1`)

let tempIds = null
function cleanupTemp() {
  if (!tempIds) return
  try {
    sql(`DELETE FROM listing WHERE id = ${tempIds.listingId}`)
    sql(`DELETE FROM asset WHERE id = ${tempIds.assetId}`)
  } catch {}
}
process.on('exit', cleanupTemp)

if (!ent) {
  console.log('库里没有企业账号发布的资产，临时造一条（跑完自动删除）')
  const entId = sql(`SELECT u.id FROM sys_user u
    JOIN sys_enterprise_apply e ON e.user_id = u.id
    WHERE u.user_type = 'ENTERPRISE' AND e.status = 'APPROVED' AND u.status = 1 LIMIT 1`)
  if (!entId) {
    console.error('没有资质已通过的企业账号，无法造样本')
    process.exit(1)
  }
  const code = `E2E-OWN-${Date.now()}`
  const title = `企业发布样本-${Date.now()}`
  const srcId = sql(`SELECT id FROM asset ORDER BY id LIMIT 1`)
  sql(`INSERT INTO asset (asset_code, name, category, region_path, address, owner_account_id, created_by, status)
    SELECT '${code}', '${title}', category, region_path, address, ${entId}, ${entId}, 'ONLINE'
    FROM asset WHERE id = ${srcId}`)
  const assetId = sql(`SELECT id FROM asset WHERE asset_code = '${code}'`)
  sql(`INSERT INTO listing (asset_id, publish_type, title, status, owner_account_id, created_by, published_at, review_status)
    VALUES (${assetId}, 'SALE', '${title}', 'PUBLISHED', ${entId}, ${entId}, NOW(), 'APPROVED')`)
  const listingId = sql(`SELECT id FROM listing WHERE asset_id = ${assetId} LIMIT 1`)
  tempIds = { assetId, listingId }
  const company = sql(`SELECT company FROM sys_user WHERE id = ${entId}`)
  ent = `${listingId}\t${title}\t${company}`
}

const [ENT_ID, ENT_TITLE, ENT_COMPANY] = ent.split('\t')
const plat = sql(`SELECT id FROM listing WHERE deleted = 0
  AND (owner_account_id IS NULL OR owner_account_id = 1) ORDER BY id DESC LIMIT 1`)

async function browserCheck() {
  const port = 12350 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-owner-${process.pid}`,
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
    let id = 0; const pend = new Map(); const errors = []
    ws.addEventListener('message', (ev) => {
      const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
      if (m.method === 'Runtime.exceptionThrown') errors.push(m.params.exceptionDetails?.text || 'exception')
      if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
    })
    const send = (method, params = {}, sid) => new Promise((resolve, reject) => {
      const i = ++id; pend.set(i, { resolve, reject }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid }))
    })
    const sid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
    const s = await send('Target.attachToTarget', { targetId: sid, flatten: true })
    const session = s.sessionId
    await send('Runtime.enable', {}, session)
    await sleep(1800)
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
      for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return location.pathname}return 'stuck'})()`)
    await sleep(1200)
    await run(`(async()=>{const t=[...document.querySelectorAll('.header-right .el-tag')].find(e=>e.textContent.includes('治理模式'));if(t){t.click();await new Promise(r=>setTimeout(r,900))}})()`)
    await run(`location.href='/admin/listings'`)

    let tiles = []
    for (let i = 0; i < 20; i++) {
      await sleep(600)
      tiles = await run(`[...document.querySelectorAll('.ap-tile')].map(t => ({
        title: (t.querySelector('.ap-tile__title')||{}).textContent||'',
        badge: (t.querySelector('.ap-tile__owner')||{}).textContent || '',
        pub: (t.querySelector('.ap-tile__publisher')||{}).textContent || ''
      }))`)
      if (tiles.length > 0) break
    }
    check('资产与发布渲染出卡片', tiles.length > 0, `${tiles.length} 张`)

    const entTile = tiles.find((t) => t.title.trim() === ENT_TITLE.trim())
    check('找到企业发布的那张卡片', !!entTile, ENT_TITLE.slice(0, 18))
    check('企业资产的徽标是「企业发布」', entTile?.badge.trim() === '企业发布', entTile?.badge || '未找到')
    check('卡片写明发布方企业名称',
      !!entTile && entTile.pub.includes('发布方') && entTile.pub.includes(ENT_COMPANY),
      entTile?.pub || '')
    check('企业资产不再被标成「平台自营」', entTile?.badge.trim() !== '平台自营', entTile?.badge || '')

    if (plat) {
      const platTile = tiles.find((t) => t.badge.trim() === '平台自营')
      check('平台自营卡片仍标「平台运营」',
        !!platTile && platTile.pub.includes('平台运营'), platTile?.pub || '未找到平台卡片')
    }

    // 前台资产大厅：卡片也要标明发布方
    await run(`location.href='/listings'`)
    let cards = []
    for (let i = 0; i < 20; i++) {
      await sleep(600)
      cards = await run(`[...document.querySelectorAll('.card')].map(c => ({
        title: (c.querySelector('.title')||{}).textContent||'',
        pub: (c.querySelector('.publisher')||{}).textContent||'',
        cls: (c.querySelector('.publisher')||{}).className||''
      }))`)
      if (cards.length > 0) break
    }
    check('前台大厅渲染出卡片', cards.length > 0, `${cards.length} 张`)
    const entCard = cards.find((c) => c.title.trim() === ENT_TITLE.trim())
    check('前台卡片标出企业发布方',
      !!entCard && entCard.pub.includes('发布方') && entCard.pub.includes(ENT_COMPANY)
        && entCard.cls.includes('publisher--enterprise'),
      `${entCard?.pub || '未找到'} / ${entCard?.cls || ''}`)
    const platCard = cards.find((c) => c.cls.includes('publisher--platform'))
    check('前台平台资产标「平台运营」',
      !!platCard && platCard.pub.includes('平台运营'), platCard?.pub || '未找到平台卡片')

    check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))
  } finally {
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  }
}

async function main() {
  console.log(`\n企业资产：${ENT_ID} ${ENT_TITLE}（${ENT_COMPANY}）`)
  const adminToken = await login('admin', ADMIN_PASS)
  const res = await api('/api/admin/listings?page=1&size=50', adminToken, { management: true })
  const list = res.data?.list || []
  const entRow = list.find((x) => String(x.id) === ENT_ID)
  check('接口对企业资产下发 ownerKind=ENTERPRISE', entRow?.ownerKind === 'ENTERPRISE',
    `ownerKind=${entRow?.ownerKind} owner=${entRow?.ownerAccountName}`)
  check('接口附带发布方名称', !!entRow?.ownerAccountName, entRow?.ownerAccountName || '')
  const platRow = list.find((x) => x.ownerKind === 'PLATFORM')
  check('平台资产 ownerKind=PLATFORM', !!platRow, platRow ? `id=${platRow.id}` : '无平台资产')

  // 功能开关缓存 5 秒：前一套脚本刚复位开关时，前台列表可能仍被旧状态拦成 423。
  // 这里对「列表里出现本条资产」做几次短重试，避免套间连跑时假失败。
  let pub = await api('/api/portal/listings?page=1&size=20')
  for (let i = 0; i < 3 && !(pub.data?.list || []).some((x) => String(x.id) === ENT_ID); i++) {
    await sleep(1500)
    pub = await api('/api/portal/listings?page=1&size=20')
  }
  if (process.env.E2E_DEBUG) console.log('前台列表原始响应:', JSON.stringify(pub).slice(0, 400))
  const pubEnt = (pub.data?.list || []).find((x) => String(x.id) === ENT_ID)
  check('前台接口也下发 ownerKind / ownerName',
    pubEnt?.ownerKind === 'ENTERPRISE' && pubEnt?.ownerName === ENT_COMPANY,
    `${pubEnt?.ownerKind} / ${pubEnt?.ownerName}`)

  await browserCheck()

  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); process.exit(1) })

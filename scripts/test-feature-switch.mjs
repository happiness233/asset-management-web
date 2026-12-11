// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  功能开关（v5.87）
//
//  ① 后台能列出全部功能，初始全启用
//  ② 停用模块：前台接口 423 + 原因/预计恢复可读，其他模块不受影响
//  ③ 只读：读放行、写 423（提示"暂时只能查看"）
//  ④ 父级停用时子功能一并失效，原因取父级那条
//  ⑤ 开关管理接口自己永不被拦
//  ⑥ 缺原因 → 400
//  ⑦ 页面：后台功能开关页可操作；前台导航隐藏入口、直接访问跳维护页
//  ⑧ 审计留痕 FEATURE_TOGGLE
//  跑完把所有开关恢复启用。
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const BASE = process.env.BASE_URL || 'http://127.0.0.1:8081'
const WEB = process.env.WEB_URL || 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const REASON = `功能开关自动化-${Date.now().toString(36)}`

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

async function raw(path, token, { method = 'GET', body, management = true } = {}) {
  const r = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(management ? { 'X-Admin-Mode': 'MANAGEMENT' } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const text = await r.text()
  let json = null
  try { json = JSON.parse(text) } catch { /* 非 JSON（如 CSV） */ }
  return { status: r.status, json, text }
}

async function login(username, password) {
  const r = await raw('/api/auth/login', '', { method: 'POST', body: { username, password }, management: false })
  if (r.json?.code !== 0) throw new Error(`登录 ${username} 失败：${r.json?.message}`)
  return r.json.data.token
}

async function setFeature(token, code, state, reason = REASON, eta = null) {
  const r = await raw(`/api/admin/features/${code}`, token, {
    method: 'PUT',
    body: { state, reason: state === 'ON' ? undefined : reason, eta }
  })
  if (r.json?.code !== 0) throw new Error(`设置 ${code}=${state} 失败：${r.json?.message || r.status}`)
  // 服务端缓存 5 秒，这里等一下让状态确实落稳
  await sleep(800)
}

function restoreAll() {
  try {
    sql("UPDATE sys_feature_switch SET state='ON', reason=NULL, eta=NULL")
  } catch {}
}

async function main() {
  console.log('\n【1】准备')
  restoreAll()
  const token = await login('admin', ADMIN_PASS)
  // restoreAll() 是直改库，**不会清服务端的 5 秒开关缓存**：
  // 上一套用例刚停用过某个功能时，这里会读到旧状态（表现为"停用前接口就 423"）。
  // 调一次开关接口把缓存删掉，让本轮从确定的全启用状态开始。
  await setFeature(token, 'ASSET_ZONE', 'ON')
  const list0 = await raw('/api/admin/features', token)
  const items = list0.json?.data || []
  check('后台能列出全部功能', list0.status === 200 && items.length === 27, `${items.length} 项`)
  check('初始全部启用', items.every((x) => x.state === 'ON' && x.effectiveState === 'ON'),
    items.filter((x) => x.state !== 'ON').map((x) => x.code).join(',') || 'all ON')
  check('模块与子功能都在清单里',
    items.some((x) => x.code === 'ASSET_ZONE' && !x.parent)
    && items.some((x) => x.code === 'PORTAL_HALL' && x.parent === 'ASSET_ZONE')
    && items.some((x) => x.code === 'PORTAL_SALE' && x.parent === 'ASSET_ZONE')
    && items.some((x) => x.code === 'INTENT_SUBMIT' && x.parent === 'LEAD_INTENT'))

  console.log('\n【2】停用模块：接口拦截 + 原因可读')
  // eta 必须用「未来日期」：写死后一旦日期过去，【6】的 featureRestore 会把它也一并恢复，count 变成 2
  const etaFuture = new Date(Date.now() + 14 * 86400000).toISOString().slice(0, 10)
  const before = await raw('/api/portal/listings?page=1&size=2', '', { management: false })
  check('停用前大厅接口正常', before.status === 200, `status=${before.status}`)
  await setFeature(token, 'ASSET_ZONE', 'OFF', REASON, etaFuture)
  const blocked = await raw('/api/portal/listings?page=1&size=2', '', { management: false })
  check('停用后大厅接口被拦（423）', blocked.status === 423, `status=${blocked.status}`)
  check('拦截响应带原因与预计恢复',
    blocked.json?.data?.reason === REASON && blocked.json?.data?.eta === etaFuture,
    `${blocked.json?.data?.reason} / ${blocked.json?.data?.eta}`)
  const notice = await raw('/api/portal/features', '', { management: false })
  check('前台能读到不可用功能列表',
    (notice.json?.data || []).some((x) => x.code === 'ASSET_ZONE' && x.state === 'OFF'),
    JSON.stringify(notice.json?.data || []))
  const other = await raw('/api/portal/auction-sessions?page=1&size=2', '', { management: false })
  check('其他模块不受影响', other.status === 200, `法拍 status=${other.status}`)
  check('开关管理接口自己不被拦',
    (await raw('/api/admin/features', token)).status === 200)

  console.log('\n【3】只读：读放行、写拦截')
  await setFeature(token, 'FORECLOSURE', 'READONLY')
  const readOk = await raw('/api/portal/auction-sessions?page=1&size=2', '', { management: false })
  check('只读时 GET 仍然放行', readOk.status === 200, `status=${readOk.status}`)
  const writeBlocked = await raw('/api/portal/auction-signups', token, {
    method: 'POST', body: {}, management: false
  })
  check('只读时写操作被拦（423）', writeBlocked.status === 423, `status=${writeBlocked.status}`)
  check('只读提示说明"只能查看"',
    String(writeBlocked.json?.message || '').includes('只能查看'), writeBlocked.json?.message)

  console.log('\n【4】父级停用：子功能一并失效，原因取父级')
  await setFeature(token, 'FORECLOSURE', 'ON')
  await setFeature(token, 'LEAD_INTENT', 'OFF', `${REASON}-父级`)
  const after = await raw('/api/admin/features', token)
  const child = (after.json?.data || []).find((x) => x.code === 'INTENT_SUBMIT')
  check('子功能自身仍写"启用"', child?.state === 'ON', `state=${child?.state}`)
  check('生效状态随父级变成停用', child?.effectiveState === 'OFF', `effective=${child?.effectiveState}`)
  const submit = await raw('/api/portal/leads', token, {
    method: 'POST', body: { listingId: 1, contactName: 'x', contactPhone: '13800000000' }, management: false
  })
  check('子功能接口也被拦（423）', submit.status === 423, `status=${submit.status}`)
  check('原因取的是父级那条',
    String(submit.json?.data?.reason || '').includes('父级'),
    submit.json?.data?.reason || 'null')

  console.log('\n【5】参数校验')
  const noReason = await raw('/api/admin/features/PORTAL_HALL', token, {
    method: 'PUT', body: { state: 'OFF' }
  })
  check('停用不填原因被拒（400）', noReason.status === 400, `status=${noReason.status}`)
  const badState = await raw('/api/admin/features/PORTAL_HALL', token, {
    method: 'PUT', body: { state: 'PAUSED', reason: 'x' }
  })
  check('非法状态被拒（400）', badState.status === 400, `status=${badState.status}`)

  console.log('\n【6】到期自动恢复')
  const yesterday = new Date(Date.now() - 86400000).toISOString().slice(0, 10)
  await raw(`/api/admin/features/PORTAL_HALL`, token, {
    method: 'PUT', body: { state: 'OFF', reason: `${REASON}-到期`, eta: yesterday }
  })
  await sleep(800)
  check('可设置过去的预计恢复日（待自动恢复）',
    (await raw('/api/portal/features', '', { management: false })).json?.data
      ?.some((x) => x.code === 'PORTAL_HALL' && x.eta === yesterday) === true)
  const jobRun = await raw('/api/admin/jobs/run', token, { method: 'POST' })
  const restoredJob = (jobRun.json?.data?.jobs || []).find((j) => j.name === 'featureRestore')
  check('定时任务里含 featureRestore 且本轮恢复 1 个',
    restoredJob?.count === 1, `job=${JSON.stringify(restoredJob)}`)
  const afterJob = (await raw('/api/admin/features', token)).json?.data
    ?.find((x) => x.code === 'PORTAL_HALL')
  check('到期功能已自动恢复启用', afterJob?.state === 'ON', `state=${afterJob?.state}`)
  check('恢复后原因与预计恢复已清空',
    !afterJob?.reason && !afterJob?.eta, `${afterJob?.reason} / ${afterJob?.eta}`)
  const restoreLogs = await raw('/api/admin/logs?type=FEATURE_TOGGLE&page=1&size=10', token)
  check('自动恢复写了系统审计',
    JSON.stringify(restoreLogs.json?.data?.list || []).includes('自动恢复'),
    `total=${restoreLogs.json?.data?.total}`)

  console.log('\n【7】页面')
  await browserCheck()

  console.log('\n【8】审计')
  const logs = await raw('/api/admin/logs?type=FEATURE_TOGGLE&page=1&size=5', token)
  const text = JSON.stringify(logs.json?.data?.list || [])
  check('调整开关写了 FEATURE_TOGGLE 审计',
    (logs.json?.data?.total || 0) > 0 && text.includes('功能'), `total=${logs.json?.data?.total}`)

  restoreAll()
  const left = sql("SELECT COUNT(*) FROM sys_feature_switch WHERE state <> 'ON'")
  check('跑完已恢复全部启用', Number(left) === 0, `异常行=${left}`)

  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

async function browserCheck() {
  const port = 12750 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-feat-${process.pid}`,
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

    // 后台功能开关页
    await run(`location.href='/admin/features'`)
    let page = { title: '', rows: 0 }
    for (let i = 0; i < 20; i++) {
      await sleep(600)
      page = await run(`(() => ({
        title: (document.querySelector('.ap-page-title')||{}).textContent||'',
        rows: document.querySelectorAll('.ap-table .el-table__row').length,
        hasMenu: [...document.querySelectorAll('.el-menu-item')].some(e=>e.textContent.includes('功能开关'))
      }))()`)
      if (page.rows > 0) break
    }
    check('后台出现「功能开关」菜单与页面',
      page.title === '功能开关' && page.rows === 21 && page.hasMenu,
      `${page.title} / ${page.rows} 行 / menu=${page.hasMenu}`)
    const tabs = await run(`[...document.querySelectorAll('.el-tabs__item')].map(e=>e.innerText.trim())`)
    check('前台 / 后台 / 客服 分成三个标签页',
      tabs.some((t) => t.startsWith('前台功能'))
      && tabs.some((t) => t.startsWith('后台功能'))
      && tabs.some((t) => t.startsWith('客服')),
      tabs.join(' | '))

    // 父子折叠：展开 21 行；收起后剩 5 行 = 5 个顶层模块
    // （资产专区 / 法拍 / 意向与锁定 / 用户 / 企业，二级以下全部隐藏）
    // 树形表格收起时子行是 display:none，仍在 DOM 里，必须只数可见行
    const rowCount = async () => run(`[...document.querySelectorAll('.ap-table .el-table__row')]
      .filter(r => r.offsetParent !== null).length`)
    const full = await rowCount()
    await run(`[...document.querySelectorAll('.head-actions button')].find(b=>b.innerText.trim()==='全部收起').click()`)
    await sleep(700)
    const collapsed = await rowCount()
    await run(`[...document.querySelectorAll('.head-actions button')].find(b=>b.innerText.trim()==='全部展开').click()`)
    await sleep(700)
    const reExpanded = await rowCount()
    check('父功能可折叠/展开（收起只剩下钻节点）',
      full === 21 && collapsed === 5 && reExpanded === 21, `${full}→${collapsed}→${reExpanded}`)

    // v5.96：点整行就能展开/收起，不必去点左侧那个小三角
    const clickRow = (name) => run(`(() => {
      const row = [...document.querySelectorAll('.ap-table .el-table__row')]
        .find(r => r.offsetParent !== null && r.innerText.includes(${JSON.stringify(name)}))
      if (!row) return 'no-row'
      ;(row.querySelector('.feat-line') || row.querySelector('td')).click()
      return 'ok'
    })()`)
    check('点击父行（意向与锁定）', (await clickRow('意向与锁定')) === 'ok')
    await sleep(700)
    const rowCollapsed = await rowCount()
    check('点行即收起子树（21 → 19）', rowCollapsed === 19, `${rowCollapsed}`)
    await clickRow('意向与锁定')
    await sleep(700)
    const rowExpanded = await rowCount()
    check('再点行即展开回来', rowExpanded === 21, `${rowExpanded}`)

    // 切到「后台功能」：只剩 6 个后台开关，统计卡跟着变
    await run(`[...document.querySelectorAll('.el-tabs__item')].find(e=>e.innerText.includes('后台功能')).click()`)
    await sleep(900)
    const adminTab = await run(`(() => ({
      rows: [...document.querySelectorAll('.ap-table .el-table__row')].filter(r=>r.offsetParent!==null).length,
      total: (document.querySelector('.stat .num')||{}).textContent||''
    }))()`)
    check('后台标签页只显示后台功能', adminTab.rows === 6 && adminTab.total === '6',
      `${adminTab.rows} 行 / 统计 ${adminTab.total}`)
    await run(`[...document.querySelectorAll('.el-tabs__item')].find(e=>e.innerText.includes('前台功能')).click()`)
    await sleep(900)

    // 用页面上的按钮把资产大厅停掉：验证交互链路（原因必填 → 确认 → 保存）
    await run(`(() => {
      const rows=[...document.querySelectorAll('.ap-table .el-table__row')]
      // v5.97：资产大厅/出售/招商 收进「资产专区」，接口总开关在父级上，
      // 页面上要停的是父行，停子项只影响各自的筛选结果
      const target=rows.find(r=>r.innerText.includes('资产专区'))
      const btn=target && [...target.querySelectorAll('button')].find(b=>b.innerText.trim()==='调整')
      if(btn) btn.click(); return !!btn
    })()`)
    await sleep(900)
    await run(`(async()=>{
      const d=[...document.querySelectorAll('.el-dialog')].find(e=>e.offsetParent!==null)
      if(!d) return false
      const off=[...d.querySelectorAll('.el-radio-button')].find(b=>b.innerText.trim()==='停用')
      off.click(); await new Promise(r=>setTimeout(r,300))
      const ta=d.querySelector('textarea')
      const set=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value').set
      set.call(ta, ${JSON.stringify(REASON + '-页面')})
      ta.dispatchEvent(new Event('input',{bubbles:true}))
      await new Promise(r=>setTimeout(r,300))
      const submit=[...d.querySelectorAll('.el-dialog__footer button')].find(b=>b.innerText.trim()==='确认调整')
      submit.click(); await new Promise(r=>setTimeout(r,700))
      return true
    })()`)
    await sleep(800)
    // 二次确认弹窗
    await run(`(() => {
      const box=[...document.querySelectorAll('.el-message-box')].find(e=>e.offsetParent!==null)
      if(!box) return false
      const ok=[...box.querySelectorAll('button')].find(b=>b.innerText.trim()==='确认')
      if(ok) ok.click(); return !!ok
    })()`)
    await sleep(1600)
    const offRow = await run(`(() => {
      const row=[...document.querySelectorAll('.ap-table .el-table__row')].find(r=>r.innerText.includes('资产大厅'))
      return row ? row.innerText.replace(/\\s+/g,' ') : ''
    })()`)
    check('页面上停用成功并显示原因',
      offRow.includes('停用') && offRow.includes('功能开关自动化'), offRow.slice(0, 80))

    // 前台：停用 = **入口直接隐藏**（v5.105 改回）。
    // 早先是"保留入口 + 维护中标记"，点进去才发现不能用，等于多一次无效点击。
    await run(`location.href='/'`)
    await sleep(2600)
    const nav = await run(`(() => ({
      top: [...document.querySelectorAll('.nav .nav-item')].map(e => e.innerText.replace(/\s+/g, ' ').trim()),
      hasZone: !!document.querySelector('.nav-parent')
    }))()`)
    check('资产专区停用后导航入口消失',
      !nav.hasZone && !nav.top.some((t) => t.includes('资产专区')),
      `${nav.top.join(' | ')} / hasZone=${nav.hasZone}`)
    check('法拍不受影响，仍在导航里',
      nav.top.some((t) => t.includes('法拍')), nav.top.join(' | '))
    await run(`location.href='/listings'`)
    await sleep(2600)
    const mt = await run(`(() => ({
      path: location.pathname,
      text: (document.querySelector('.maintenance')||{}).innerText||''
    }))()`)
    check('直接访问被停用页面跳维护页',
      mt.path === '/maintenance' && mt.text.includes('该功能升级维护中'), `${mt.path}`)
    check('维护页展示后台填的原因',
      mt.text.includes('功能开关自动化'), mt.text.replace(/\s+/g, ' ').slice(0, 80))

    check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))
  } finally {
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
    restoreAll()
  }
}

main().catch((e) => { console.error('运行失败：', e); restoreAll(); process.exit(1) })

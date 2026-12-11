// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  客服工单闭环（v5.80）
//
//  ① 用户提交咨询 → 后台工作台能看到、认领、回复（含内部备注）→ 关闭
//  ② 用户端详情能看到普通回复，**看不到内部备注**
//  ③ 回复会写站内信；关闭后不能再追回复
//  ④ 门户右下角有客服图标，点击展开面板（REST，不依赖 WebSocket）
//  ⑤ 后台菜单出现「客服工作台」（SERVICE 权限）
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const BASE = process.env.BASE_URL || 'http://127.0.0.1:8081'
const WEB = process.env.WEB_URL || 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const USER = `csU_${Date.now().toString(36)}`
const SUBJECT = `工单自动化-${USER}`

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

/** 打开 SSE 流，事件累积在 state.events；state.close() 断开 */
function openSse(path, token, management = false) {
  const state = { events: [], close: () => {} }
  const ac = new AbortController()
  const headers = { Accept: 'text/event-stream' }
  if (token) headers.Authorization = `Bearer ${token}`
  if (management) headers['X-Admin-Mode'] = 'MANAGEMENT'
  state.ready = fetch(`${BASE}${path}`, { headers, signal: ac.signal }).then(async (r) => {
    if (!r.ok || !r.body) throw new Error(`SSE ${r.status}`)
    const reader = r.body.getReader()
    const decoder = new TextDecoder()
    let buf = ''
    ;(async () => {
      try {
        for (;;) {
          const { done, value } = await reader.read()
          if (done) break
          buf += decoder.decode(value, { stream: true })
          let i
          while ((i = buf.indexOf('\n\n')) >= 0) {
            const frame = buf.slice(0, i)
            buf = buf.slice(i + 2)
            const line = frame.split('\n').find((l) => l.startsWith('data:'))
            if (!line) continue
            try { state.events.push(JSON.parse(line.slice(5).trim())) } catch { /* hello 帧是纯文本 */ }
          }
        }
      } catch { /* 主动 abort 会走到这里 */ }
    })()
  })
  state.close = () => { try { ac.abort() } catch {} }
  return state
}

function cleanup() {
  try { sql(`DELETE FROM sys_message WHERE title='客服咨询有新回复' AND user_id IN (SELECT id FROM sys_user WHERE username='${USER}')`) } catch {}
  try { sql(`DELETE FROM cs_ticket_message WHERE ticket_id IN (SELECT id FROM cs_ticket WHERE user_id IN (SELECT id FROM sys_user WHERE username='${USER}'))`) } catch {}
  try { sql(`DELETE FROM cs_ticket WHERE user_id IN (SELECT id FROM sys_user WHERE username='${USER}')`) } catch {}
  try { sql(`DELETE FROM sys_user WHERE username='${USER}'`) } catch {}
  // 管理员端「后台协同消息」写在 sys_admin_notice，不带 user_id，
  // 不按标题清会留下"工单已删、通知还在"的孤儿，点「去处理」扑空。
  try { sql(`DELETE FROM sys_admin_notice_read WHERE notice_id IN (SELECT id FROM sys_admin_notice WHERE kind='CS' AND title='有新的客服咨询' AND content LIKE '%工单自动化-csU%')`) } catch {}
  try { sql(`DELETE FROM sys_admin_notice WHERE kind='CS' AND title='有新的客服咨询' AND content LIKE '%工单自动化-csU%'`) } catch {}
}

async function browserCheck() {
  const port = 12150 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-cs-${process.pid}`,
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
    let id = 0; const pend = new Map(); const errors = []; const httpErrors = []; const reqs = []
    ws.addEventListener('message', (ev) => {
      const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
      if (m.method === 'Runtime.exceptionThrown') errors.push(m.params.exceptionDetails?.text || 'exception')
      if (m.method === 'Network.requestWillBeSent') {
        const u = m.params.request.url
        if (u.includes('/api/')) reqs.push(`→ ${m.params.request.method} ${u.replace(WEB, '')}`)
      }
      if (m.method === 'Network.loadingFailed') {
        reqs.push(`✗ failed ${m.params.errorText} (${m.params.blockedReason || ''})`)
      }
      if (m.method === 'Network.responseReceived' && m.params.response.status >= 400) {
        httpErrors.push(`${m.params.response.status} ${m.params.response.url.replace(WEB, '')}`)
      }
      if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
    })
    const send = (method, params = {}, sid) => new Promise((resolve, reject) => {
      const i = ++id; pend.set(i, { resolve, reject }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid }))
    })
    const sid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
    const s = await send('Target.attachToTarget', { targetId: sid, flatten: true })
    const session = s.sessionId
    await send('Runtime.enable', {}, session)
    await send('Network.enable', {}, session)
    await sleep(1800)
    const run = async (ex) => {
      const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, session)
      if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
      return r.result.value
    }
    const doLogin = (u, p) => `(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
      const i=document.querySelectorAll('.login-box input');
      set.call(i[0],'${u}');i[0].dispatchEvent(new Event('input',{bubbles:true}));
      set.call(i[1],'${p}');i[1].dispatchEvent(new Event('input',{bubbles:true}));
      await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
      for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return location.pathname}return 'stuck'})()`

    await run(doLogin(USER, ADMIN_PASS))
    await sleep(1200)
    await run(`location.href='/'`)
    await sleep(2600)
    const fab = await run(`(() => {
      const b=document.querySelector('.cs-fab')
      return { exists: !!b, title: b ? b.title : '' }
    })()`)
    check('门户右下角有客服图标', fab.exists === true, fab.title)
    await run(`document.querySelector('.cs-fab').click()`)
    await sleep(1200)
    const panel = await run(`(() => {
      const p=document.querySelector('.cs-panel')
      return p ? { title:(p.querySelector('.cs-panel-head b')||{}).textContent||'',
                   hasForm: p.querySelectorAll('input,textarea').length>=2,
                   hasList: !!p.querySelector('.cs-panel-list') } : { error:'面板未出现' }
    })()`)
    check('点击图标展开客服面板（含留言表单）', panel.hasForm === true && panel.hasList === true,
      panel.error || panel.title)
    check('面板标题是「在线客服」', panel.title === '在线客服', panel.title)

    await run(`location.href='/my/cs'`)
    await sleep(2600)
    const mine = await run(`(() => ({
      title: (document.querySelector('.ap-page-title')||{}).textContent||'',
      hasSubject: document.body.innerText.includes(${JSON.stringify(SUBJECT)}),
      menu: [...document.querySelectorAll('.uc-menu a, .uc-menu .menu-item, aside a')].some(e=>e.textContent.includes('我的客服'))
    }))()`)
    check('我的客服页面渲染出刚提交的工单', mine.title === '我的客服' && mine.hasSubject,
      `${mine.title} / ${mine.hasSubject}`)

    // 管理员：菜单与工作台
    await run(`(async()=>{sessionStorage.clear();location.href='/login'})()`)
    await sleep(2200)
    await run(doLogin('admin', ADMIN_PASS))
    await sleep(1200)
    // SYSTEM 默认治理模式，业务菜单隐藏；先切到管理模式再验证工作台
    const switched = await run(`(async()=>{
      const tag=[...document.querySelectorAll('.header-right .el-tag')]
        .find(e=>e.textContent.includes('治理模式'))
      if(!tag) return 'no-tag'
      tag.click(); await new Promise(r=>setTimeout(r,900))
      return location.pathname
    })()`)
    check('系统管理员可切到管理模式', switched !== 'no-tag', String(switched))
    await run(`location.href='/admin/cs'`)
    // 列表是异步拉的，首次进入还可能并发建 SSE 连接，改成等条件成立而不是死等固定时长
    let admin = { title: '', hasSubject: false, menu: false }
    for (let i = 0; i < 20; i++) {
      await sleep(600)
      admin = await run(`(() => ({
        title: (document.querySelector('.ap-page-title')||{}).textContent||'',
        hasSubject: document.body.innerText.includes(${JSON.stringify(SUBJECT)}),
        menu: [...document.querySelectorAll('.el-menu-item')].some(e=>e.textContent.includes('客服工作台')),
        table: (document.querySelector('.el-table__body')||{}).innerText||'',
        loading: !!document.querySelector('.el-loading-mask'),
        empty: document.body.innerText.includes('暂无数据'),
        res: performance.getEntriesByType('resource')
          .filter(e=>e.name.includes('/api/admin/cs')||e.name.includes('cs/events'))
          .map(e=>({u:e.name.split('/api')[1], d:Math.round(e.duration), s:e.responseStatus}))
      }))()`)
      if (admin.title === '客服工作台' && admin.hasSubject) break
    }
    check('后台菜单出现「客服工作台」', admin.menu === true)
    check('工作台能看到用户提交的工单', admin.title === '客服工作台' && admin.hasSubject,
      `${admin.title} / ${admin.hasSubject}${admin.hasSubject ? '' : ' / 表格：' + (admin.table || '').slice(0, 120)}`)
    if (!admin.hasSubject) {
      console.log('    接口失败：' + (httpErrors.join(' | ') || '无 4xx/5xx'))
      console.log('    现场：loading=' + admin.loading + ' empty=' + admin.empty + ' res=' + JSON.stringify(admin.res))
      console.log('    请求：' + reqs.slice(-12).join(' | '))
    }
    const rowOps = await run(`(() => ({
      heads:[...document.querySelectorAll('th')].map(e=>e.innerText.trim()),
      labels:[...document.querySelectorAll('td .el-button')].map(e=>e.innerText.trim()).filter(x=>['认领','回复','查看'].includes(x))
    }))()`)
    check('列表有直接的「认领 / 回复」操作按钮',
      rowOps.heads.includes('操作') && rowOps.labels.includes('回复'), rowOps.labels.join(','))
    await run(`(() => {
      const b=[...document.querySelectorAll('td .el-button')].find(x=>x.innerText.trim()==='回复')
      if(b) b.click(); return !!b
    })()`)
    await sleep(1200)
    const footer = await run(`(() => {
      const d=[...document.querySelectorAll('.el-dialog')].find(e=>e.offsetParent!==null)
      return d ? { text:d.innerText, send:[...d.querySelectorAll('.el-dialog__footer button')].map(b=>b.innerText.trim()) } : { send:[] }
    })()`)
    check('点「回复」进详情后底部有发送按钮', footer.send?.includes('发送') === true,
      (footer.send || []).join(','))
    check('详情显示认领人', footer.text?.includes('认领人'), '')

    check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))
  } finally {
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  }
}

async function main() {
  console.log('\n【1】准备用户与登录')
  cleanup()
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at)
       SELECT '${USER}',password,'USER','工单自动化用户',1,0,NOW() FROM sys_user WHERE id=1`)
  const userToken = await login(USER, ADMIN_PASS)
  const adminToken = await login('admin', ADMIN_PASS)

  console.log('\n【2】用户提交咨询')
  const created = await api('/api/cs/tickets', userToken, {
    method: 'POST',
    body: { category: 'ASSET', subject: SUBJECT, content: '请问这套资产什么时候可以看样？' }
  })
  check('提交咨询成功', created.code === 0, created.message || '')
  const ticketId = created.data?.id
  const listed = await api('/api/cs/tickets', userToken)
  check('我的工单列表出现该咨询', JSON.stringify(listed.data?.list || []).includes(SUBJECT),
    `total=${listed.data?.total}`)

  console.log('\n【3】用户越权校验')
  const otherToken = await login('admin', ADMIN_PASS)
  const denied = await api(`/api/cs/tickets/${ticketId}`, otherToken)
  check('管理员账号不能以普通用户身份查看他人咨询', denied.code !== 0, denied.message || `code=${denied.code}`)

  console.log('\n【4】坐席认领与回复')
  const adminList = await api('/api/admin/cs/tickets', adminToken)
  check('后台工单列表能看到该咨询', JSON.stringify(adminList.data?.list || []).includes(SUBJECT),
    `total=${adminList.data?.total}`)
  const assigned = await api(`/api/admin/cs/tickets/${ticketId}/assign`, adminToken, { method: 'POST', body: {}, management: true })
  check('认领工单成功', assigned.code === 0, assigned.message || '')
  const internal = await api(`/api/admin/cs/tickets/${ticketId}/reply`, adminToken, {
    method: 'POST', body: { content: '内部备注：需核实看样安排', internalOnly: true }, management: true
  })
  check('内部备注写入成功', internal.code === 0, internal.message || '')
  const replied = await api(`/api/admin/cs/tickets/${ticketId}/reply`, adminToken, {
    method: 'POST', body: { content: '您好，看样时间已确认，请留意站内信。', internalOnly: false }, management: true
  })
  check('对外回复成功', replied.code === 0, replied.message || '')

  console.log('\n【5】用户端可见性与站内信')
  const userDetail = await api(`/api/cs/tickets/${ticketId}`, userToken)
  const text = JSON.stringify(userDetail.data || {})
  check('用户能看到坐席回复', text.includes('看样时间已确认'))
  check('用户看不到内部备注', !text.includes('内部备注：需核实看样安排'))
  const msgs = sql(`SELECT COUNT(*) FROM sys_message WHERE title='客服咨询有新回复' AND user_id=(SELECT id FROM sys_user WHERE username='${USER}')`)
  check('回复触发站内信通知', Number(msgs) === 1, `sys_message=${msgs}`)

  console.log('\n【6】SSE 实时提醒')
  const anon = await fetch(`${BASE}/api/cs/events`, { headers: { Accept: 'text/event-stream' } })
  check('未登录不能订阅客服 SSE', anon.status === 401 || anon.status === 403, `status=${anon.status}`)

  const userSse = openSse('/api/cs/events', userToken)
  await userSse.ready
  await sleep(600)
  const adSse = openSse('/api/admin/cs/events', adminToken, true)
  await adSse.ready
  await sleep(600)

  const beforeUser = userSse.events.length
  const beforeAd = adSse.events.length
  await api(`/api/admin/cs/tickets/${ticketId}/reply`, adminToken, {
    method: 'POST', body: { content: '补充：看样地点在 1 号楼大厅。', internalOnly: false }, management: true
  })
  await sleep(1500)
  const userEvents = userSse.events.slice(beforeUser).filter((e) => e.type === 'MESSAGE' && e.ticketId === ticketId)
  const adEvents = adSse.events.slice(beforeAd).filter((e) => e.type === 'MESSAGE' && e.ticketId === ticketId)
  check('坐席回复后用户端收到 SSE 提醒', userEvents.length === 1, JSON.stringify(userEvents[0] || {}))
  check('坐席端也收到 SSE 提醒', adEvents.length === 1, `n=${adEvents.length}`)

  const quiet = userSse.events.length
  await api(`/api/admin/cs/tickets/${ticketId}/reply`, adminToken, {
    method: 'POST', body: { content: '内部备注：这条不该推给用户', internalOnly: true }, management: true
  })
  await sleep(1200)
  check('内部备注不推送用户（连"有更新"都不发）', userSse.events.length === quiet,
    `${quiet} -> ${userSse.events.length}`)
  userSse.close()
  adSse.close()
  await sleep(300)

  console.log('\n【7】关闭后不可追回复')
  const closed = await api(`/api/admin/cs/tickets/${ticketId}/close`, adminToken, {
    method: 'PATCH', body: { result: '已答复看样时间' }, management: true
  })
  check('坐席关闭工单成功', closed.code === 0, closed.message || '')
  const afterClose = await api(`/api/cs/tickets/${ticketId}/reply`, userToken, {
    method: 'POST', body: { content: '再问一下' }
  })
  check('关闭后用户不能再回复', afterClose.code !== 0, afterClose.message || `code=${afterClose.code}`)

  console.log('\n【8】页面与图标')
  // 第 6 节刚把工单关掉，重新打开以便验证行内「回复」入口
  const reopened = await api(`/api/admin/cs/tickets/${ticketId}/reopen`, adminToken, { method: 'PATCH', management: true })
  check('重新打开工单成功', reopened.code === 0, reopened.message || '')
  await browserCheck()

  console.log('\n【9】审计留痕')
  const logs = await api('/api/admin/logs?type=CS_REPLY&page=1&size=5', adminToken)
  const logText = JSON.stringify(logs.data?.list || [])
  check('回复写了 CS_REPLY 审计', logText.includes('工单') || logText.includes(SUBJECT),
    `total=${logs.data?.total}`)

  cleanup()
  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

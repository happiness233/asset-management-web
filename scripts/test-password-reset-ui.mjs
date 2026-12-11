// @e2e-mode live —— 真实后端 + 真实库 + 无头浏览器
// ===================================================================
//  忘记密码页面（v5.100 双通道版）
//
//  页面结构：两个 Tab
//    ① 手机验证码重置（短信通道未接入时整块锁定，标「未接入」）
//    ② 人工核实（内部分三步：提交申请 / 查询进度 / 重置密码）
//
//  断言：
//  ① 登录页有「忘记密码」入口，能到 /forgot-password
//  ② 页面两个 Tab；短信 Tab 带通道状态标签；未接入时默认落人工核实
//  ③ 人工核实有 3 个步骤标题
//  ④ 提交申请 → 拿到 PR 开头编号
//  ⑤ 查询进度 → 显示「待核实」
//  ⑥ 后台「密码找回」列表可见，点「核实通过」弹出 6 位重置码
//  ⑦ 用编号 + 手机后四位 + 重置码设置新密码 → 新密码可登录
//  跑完删除临时用户与申请记录。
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

const USER = 'fpU_1'
const PHONE = '13800005678'
const TAIL = '5678'
const NEW_PWD = 'FindBack2026!'

async function api(path, token, { method = 'GET', body } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const t = await r.text(); let j = null; try { j = JSON.parse(t) } catch {}
  return { status: r.status, json: j }
}

function cleanup() {
  try { sql(`DELETE FROM sys_password_reset_request WHERE username='${USER}'`) } catch {}
  try { sql(`DELETE FROM sys_admin_session WHERE account_id IN (SELECT id FROM sys_user WHERE username='${USER}')`) } catch {}
  try { sql(`DELETE FROM sys_user WHERE username='${USER}'`) } catch {}
}

cleanup()
const pwdHash = sql('SELECT password FROM sys_user WHERE id=1')
sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,user_type,phone,credit_code)
     VALUES ('${USER}','${pwdHash}','USER','找回UI测试',1,0,NOW(),'PERSONAL','${PHONE}','91330100UI5678')`)

const port = 14250 + Math.floor(Math.random() * 40)
const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run', `--remote-debugging-port=${port}`,
  `--user-data-dir=${process.env.TEMP}\\chrome-fp-${process.pid}`, '--window-size=1400,1200', 'about:blank'], { stdio: 'ignore' })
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
await send('Runtime.enable', {}, session); await sleep(2200)
const run = async (ex) => {
  const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, session)
  if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
  return r.result.value
}

/**
 * 在「当前可见的 tab-pane」内按顺序填 input，并点指定按钮。
 * 两个 Tab 的 DOM 同时存在（未激活的 display:none），必须用 offsetParent 过滤，
 * 否则会填进隐藏的短信表单。
 */
const fillPane = (vals, btnText) => run(`(() => {
  const pane=[...document.querySelectorAll('.el-tab-pane')].find(p=>p.offsetParent!==null)
  if(!pane) return 'no-visible-pane'
  const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set
  const inputs=[...pane.querySelectorAll('input')]
  const vals=${JSON.stringify(vals)}
  vals.forEach((v,i)=>{ if(!inputs[i])return; set.call(inputs[i],v); inputs[i].dispatchEvent(new Event('input',{bubbles:true})) })
  const want=${JSON.stringify(btnText || '')}
  if(want){
    const key=want.replace(/\\s/g,'')
    const btn=[...pane.querySelectorAll('button')].find(b=>b.innerText.replace(/\\s/g,'').includes(key))
    if(!btn) return 'no-btn:'+inputs.length
    btn.click()
  }
  return 'ok:'+inputs.length
})()`)

const clickInPane = (text) => run(`(() => {
  const pane=[...document.querySelectorAll('.el-tab-pane')].find(p=>p.offsetParent!==null)
  if(!pane) return false
  const key=${JSON.stringify(text)}.replace(/\\s/g,'')
  const btn=[...pane.querySelectorAll('button')].find(b=>b.innerText.replace(/\\s/g,'').includes(key))
  if(btn) btn.click()
  return !!btn
})()`)

console.log('\n【1】登录页入口 → 找回页')
const link = await run(`(() => {
  const a=[...document.querySelectorAll('a,button')].find(e=>e.innerText.includes('忘记密码'))
  return a ? a.getAttribute('href') || a.innerText.trim() : 'none'
})()`)
check('登录页有「忘记密码」入口', String(link).includes('/forgot-password') || String(link).includes('忘记密码'), String(link))
await run(`location.href='/forgot-password'`)
await sleep(2400)

console.log('\n【2】页面结构：双 Tab + 3 步骤')
const page = await run(`(() => ({
  title: (document.querySelector('.fp-title')||{}).innerText||'',
  tabs: [...document.querySelectorAll('.el-tabs__item')].map(e=>e.innerText.replace(/\\s+/g,' ').trim()),
  activeTab: (document.querySelector('.el-tabs__item.is-active')||{}).innerText||'',
  steps: [...document.querySelectorAll('.fp-steps .el-step__title')].map(e=>e.innerText.trim())
}))()`)
check('找回页标题', page.title === '找回密码', page.title)
check('两个通道 Tab', page.tabs.length === 2, page.tabs.join(' | '))
const smsTab = page.tabs[0] || ''
check('短信 Tab 带通道状态标签', /未接入|推荐/.test(smsTab), smsTab)
check('未接入时默认落在人工核实', page.activeTab.includes('人工核实'), page.activeTab.replace(/\s+/g, ' '))
check('人工核实 3 个步骤', page.steps.join('/') === '提交申请/查询进度/重置密码', page.steps.join(' → '))

// 显式切到人工核实（将来短信接入后默认会变，脚本仍要稳定）
await run(`(() => {
  const t=[...document.querySelectorAll('.el-tabs__item')].find(e=>e.innerText.includes('人工核实'))
  if(t) t.click(); return !!t
})()`)
await sleep(700)

console.log('\n【3】提交申请 → 拿到编号')
const submitRet = await fillPane([USER, PHONE, TAIL], '提交申请')
check('提交表单填 3 项并触发', String(submitRet).startsWith('ok:3'), submitRet)
await sleep(2000)
const appliedNo = await run(`(() => {
  const b=document.querySelector('.fp-result .mono')
  return b ? b.innerText.trim() : ''
})()`)
check('页面显示申请编号', /^PR\d{14}$/.test(appliedNo), appliedNo)

console.log('\n【4】查询进度')
const toStatus = await clickInPane('查询进度')
check('进入第 2 步', toStatus === true)
await sleep(800)
await fillPane([appliedNo, TAIL], '查询')
await sleep(1800)
const statusBlock = await run(`(() => {
  const b=document.querySelector('.fp-status')
  return b ? b.innerText.replace(/\\s+/g,' ').trim() : ''
})()`)
check('查询显示「待核实」', statusBlock.includes('待核实'), statusBlock.slice(0, 80))

console.log('\n【5】后台页面：列表与重置码')
const admin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
check('管理员接口登录成功', admin.json?.code === 0, `status=${admin.status}`)
await run(`location.href='/login'`)
await sleep(2200)
await run(`(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
 const i=document.querySelectorAll('.login-box input');
 set.call(i[0],'admin');i[0].dispatchEvent(new Event('input',{bubbles:true}));
 set.call(i[1], ${JSON.stringify(ADMIN_PASS)});i[1].dispatchEvent(new Event('input',{bubbles:true}));
 await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
 for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return 1}return 0})()`)
await sleep(1400)
// 治理模式下部分写操作才放行，先切过去
await run(`(async()=>{const t=[...document.querySelectorAll('.header-right .el-tag')].find(e=>e.textContent.includes('治理模式'));if(t){t.click();await new Promise(r=>setTimeout(r,900))}})()`)
await run(`location.href='/admin/password-resets'`)
await sleep(3400)
const adminPage = await run(`(() => ({
  title: (document.querySelector('.ap-page-title')||{}).innerText||'',
  rows: [...document.querySelectorAll('.ap-table .el-table__row')].filter(r=>r.offsetParent!==null).length,
  text: document.body.innerText.replace(/\\s+/g,' ').slice(0, 400)
}))()`)
check('后台页面可打开', adminPage.title === '密码找回', adminPage.title)
check('列表能看到刚提交的申请', adminPage.text.includes(USER), `rows=${adminPage.rows}`)

// 点「核实通过」→ 确认 → 弹出重置码
await run(`(() => {
  const row=[...document.querySelectorAll('.ap-table .el-table__row')].find(r=>r.offsetParent!==null && r.innerText.includes('${USER}'))
  const btn=row && [...row.querySelectorAll('button')].find(b=>b.innerText.includes('核实通过'))
  if(btn) btn.click(); return !!btn
})()`)
await sleep(900)
const confirmed = await run(`(() => {
  const box=[...document.querySelectorAll('.el-message-box')].find(e=>e.offsetParent!==null)
  const ok=box && [...box.querySelectorAll('button')].find(b=>b.innerText.replace(/\\s/g,'')==='确认已核实')
  if(ok) ok.click(); return !!ok
})()`)
check('弹出确认框并确认', confirmed === true)
await sleep(2000)
const codeShown = await run(`(() => {
  const box=document.querySelector('.code-box')
  return box ? box.innerText.trim() : ''
})()`)
check('弹窗显示 6 位重置码', /^\d{6}$/.test(codeShown), codeShown)
const shot = await send('Page.captureScreenshot', { format: 'png' }, session)
writeFileSync('C:/Users/yl/AppData/Local/Temp/password-reset-code.png', Buffer.from(shot.data, 'base64'))

console.log('\n【6】回前台完成重置')
await run(`location.href='/forgot-password'`)
await sleep(2400)
await run(`(() => {
  const t=[...document.querySelectorAll('.el-tabs__item')].find(e=>e.innerText.includes('人工核实'))
  if(t) t.click(); return !!t
})()`)
await sleep(700)
// 页面刷新后 manualStep 复位为 0：重走 提交 → 下一步 → 下一步
await fillPane([USER, PHONE, TAIL], '提交申请')
await sleep(1600)
await clickInPane('查询进度')
await sleep(700)
const toConfirm = await clickInPane('重置密码')
check('进入第 3 步', toConfirm === true)
await sleep(800)
const filled = await fillPane([appliedNo, TAIL, codeShown, NEW_PWD, NEW_PWD], '设置新密码')
check('填写 5 项并提交', String(filled).startsWith('ok:5'), filled)
await sleep(2600)
const after = await run(`(() => ({
  path: location.pathname,
  toast: [...document.querySelectorAll('.el-message')].map(e=>e.innerText.trim()).join(' | ')
}))()`)
// 浏览器里当前是已登录的管理员，跳 /login 会被守卫重定向；这里只验「提示成功」
check('重置成功后提示去登录', after.toast.includes('密码已重置'), `${after.path} / ${after.toast}`)
const relogin = await api('/api/auth/login', '', { method: 'POST', body: { username: USER, password: NEW_PWD } })
check('新密码可登录', relogin.json?.code === 0, `status=${relogin.status}`)

check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))

cleanup()
try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
const failed = checks.filter((c) => !c).length
console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
if (failed) process.exitCode = 1

// @e2e-mode live —— 走真实后端
// ===================================================================
//  列表页快捷站内信 + 顶栏协同消息提示（v5.79）
//
//  ① 用户管理 / 企业管理的操作列有「站内信」按钮，点开弹窗即锁定该行对象
//  ② 弹窗能真的发出消息（用户端 sys_message 里能查到）
//  ③ 顶栏铃铛左边有「协同消息」文字提示与未读条数
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = process.env.BASE_URL || 'http://127.0.0.1:5173'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const PROBE = `msgQ_${Date.now().toString(36)}`

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

function cleanup() {
  try { sql(`DELETE FROM sys_user WHERE username='${PROBE}'`) } catch {}
  try { sql(`DELETE FROM sys_message WHERE title='快捷消息自动化探针'`) } catch {}
}

async function launch() {
  const port = 12050 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-qmsg-${process.pid}`,
    '--window-size=1500,1000', 'about:blank'], { stdio: 'ignore' })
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
  const page = async (url) => {
    const t = await send('Target.createTarget', { url })
    const s = await send('Target.attachToTarget', { targetId: t.targetId, flatten: true })
    await send('Runtime.enable', {}, s.sessionId)
    return s.sessionId
  }
  const run = async (ex, sid) => {
    const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, sid)
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
    return r.result.value
  }
  return { page, run, close: () => { try { ws.close() } catch {}; try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {} }, errors }
}

async function main() {
  cleanup()
  // 造一个能收到消息的真实账号
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at)
       SELECT '${PROBE}',password,'USER','快捷消息探针',1,0,NOW() FROM sys_user WHERE id=1`)

  const s = await launch()
  try {
    const sid = await s.page(`${BASE}/login`)
    await sleep(1500)
    await s.run(`(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
      const i=document.querySelectorAll('.login-box input');
      set.call(i[0],'admin');i[0].dispatchEvent(new Event('input',{bubbles:true}));
      set.call(i[1], ${JSON.stringify(ADMIN_PASS)});i[1].dispatchEvent(new Event('input',{bubbles:true}));
      await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
      for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return location.pathname}return 'stuck'})()`, sid)

    console.log('\n【1】顶栏协同消息提示')
    const header = await s.run(`(() => ({
      text: (document.querySelector('.notice-hint-text')||{}).textContent||'',
      count: (document.querySelector('.notice-hint-count')||{}).textContent||'',
      bell: !!document.querySelector('.notice-btn')
    }))()`, sid)
    check('铃铛左边有「协同消息」文字', header.text.trim() === '协同消息', header.text)
    check('文字旁显示未读条数或「暂无未读」', /未读/.test(header.count), header.count)
    check('铃铛仍在', header.bell === true)

    console.log('\n【2】用户管理行内站内信')
    await s.run(`location.href='/admin/users'`, sid)
    await sleep(3000)
    const userFlow = await s.run(`(async()=>{
      const sleep=(ms)=>new Promise(r=>setTimeout(r,ms))
      const row=[...document.querySelectorAll('.ap-table tbody tr')].find(r=>r.innerText.includes(${JSON.stringify(PROBE)}))
      if(!row) return {error:'列表里找不到探针账号'}
      const btn=[...row.querySelectorAll('button')].find(b=>b.textContent.trim()==='站内信')
      if(!btn) return {error:'行内没有「站内信」按钮', buttons:[...row.querySelectorAll('button')].map(b=>b.textContent.trim())}
      btn.click(); await sleep(900)
      const dlg=[...document.querySelectorAll('.el-dialog')].find(d=>d.innerText.includes('发送站内信'))
      if(!dlg) return {error:'弹窗没出现'}
      return { receiver: (dlg.querySelector('.el-alert__title')||{}).innerText||'', hasInputs: dlg.querySelectorAll('input').length>=2 }
    })()`, sid)
    check('用户行有「站内信」按钮并打开弹窗', !userFlow.error && userFlow.hasInputs,
      userFlow.error || (userFlow.buttons || []).join('/'))
    check('弹窗已锁定该行账号', String(userFlow.receiver || '').includes('快捷消息探针'), userFlow.receiver)

    const sent = await s.run(`(async()=>{
      try {
      const sleep=(ms)=>new Promise(r=>setTimeout(r,ms))
      const dlg=[...document.querySelectorAll('.el-dialog')].find(d=>d.innerText.includes('发送站内信'))
      const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set
      const inputs=[...dlg.querySelectorAll('input')]
      const title=inputs.find(i=>i.placeholder && i.placeholder.includes('请补充'))
      const area=dlg.querySelector('textarea')
      if(title){set.call(title,'快捷消息自动化探针');title.dispatchEvent(new Event('input',{bubbles:true}))}
      if(area){const setArea=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value').set;
        setArea.call(area,'自动化验证：行内快捷发信');area.dispatchEvent(new Event('input',{bubbles:true}))}
      await sleep(300)
      const ok=[...dlg.querySelectorAll('button')].find(b=>b.textContent.includes('发送'))
      if(!ok) return {error:'没有发送按钮'}
      ok.click(); await sleep(1500)
      return { toast:(document.querySelector('.el-message')||{}).innerText||'' }
      } catch(e) { return { error: String(e) + ' @ ' + (e.stack||'') } }
    })()`, sid)
    check('点击发送后给出成功提示', /已发送|成功/.test(sent.toast || ''), sent.error || sent.toast)
    const saved = sql(`SELECT COUNT(*) FROM sys_message WHERE title='快捷消息自动化探针'`)
    check('消息真的写进了库', Number(saved) === 1, `sys_message=${saved}`)

    console.log('\n【3】企业管理行内站内信')
    await s.run(`location.href='/admin/enterprises'`, sid)
    await sleep(3000)
    const entFlow = await s.run(`(async()=>{
      const sleep=(ms)=>new Promise(r=>setTimeout(r,ms))
      const row=[...document.querySelectorAll('.ap-table tbody tr')].find(r=>[...r.querySelectorAll('button')].some(b=>b.textContent.trim()==='站内信'))
      if(!row) return {error:'没有带站内信按钮的行'}
      const btn=[...row.querySelectorAll('button')].find(b=>b.textContent.trim()==='站内信')
      btn.click(); await sleep(900)
      const dlg=[...document.querySelectorAll('.el-dialog')].find(d=>d.innerText.includes('发送站内信'))
      return dlg ? { receiver:(dlg.querySelector('.el-alert__title')||{}).innerText||'' } : {error:'弹窗没出现'}
    })()`, sid)
    check('企业行也能一步打开站内信弹窗', !entFlow.error && /接收人/.test(entFlow.receiver || ''),
      entFlow.error || entFlow.receiver)

    console.log('\n【4】运行时异常')
    check('控制台无未捕获异常', s.errors.length === 0, s.errors.slice(0, 2).join(' | '))
  } finally {
    s.close()
    cleanup()
  }

  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

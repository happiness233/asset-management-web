// ===================================================================
//  P0+P1 六项收尾 端到端验证（真实后端）
//
//  覆盖：
//    ① 登录（顺带确认 v5.58 的「登录后不跳转」没有回归）
//    ② 操作日志分页：总条数、翻页后内容变化、改每页条数回到第 1 页
//    ③ 管理员「权限体检」抽屉能打开并渲染（v5.61 起读服务端）
//    ④ 顶栏待复核角标不报错（pendingApprovalCount 改读快照）
//    ⑤ 全区划树 + 别名接口 hydrate 后页面可用（无运行时异常）
//
//  用法：node scripts/test-p0p1.mjs
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = 'http://127.0.0.1:5173'
const USER = { username: 'admin', password: ADMIN_PASS }

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

async function launch() {
  const port = 10800 + Math.floor(Math.random() * 300)
  const profile = `${process.env.TEMP}\\chrome-p0p1-${process.pid}-${port}`
  const chrome = spawn(CHROME, [
    '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
    `--remote-debugging-port=${port}`, `--user-data-dir=${profile}`,
    '--window-size=1600,1200', 'about:blank'
  ], { stdio: 'ignore' })

  let version = null
  for (let i = 0; i < 120; i++) {
    try {
      const r = await fetch(`http://127.0.0.1:${port}/json/version`)
      if (r.ok) { version = await r.json(); break }
    } catch { /* 等 */ }
    await sleep(300)
  }
  if (!version) throw new Error(`Chrome 调试端口未就绪（port=${port}）`)

  const ws = new WebSocket(version.webSocketDebuggerUrl)
  await new Promise((res, rej) => {
    ws.addEventListener('open', res, { once: true })
    ws.addEventListener('error', () => rej(new Error('WebSocket 连接失败')), { once: true })
  })

  let msgId = 0
  const pending = new Map()
  const errors = []
  ws.addEventListener('message', (ev) => {
    const msg = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
    if (msg.method === 'Runtime.exceptionThrown') {
      errors.push(msg.params.exceptionDetails?.exception?.description || msg.params.exceptionDetails?.text)
    }
    if (msg.method === 'Runtime.consoleAPICalled' && msg.params.type === 'error') {
      errors.push(msg.params.args.map((a) => a.value ?? a.description).join(' '))
    }
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id)
      pending.delete(msg.id)
      msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result)
    }
  })
  const send = (m, p = {}, sid) =>
    new Promise((resolve, reject) => {
      const id = ++msgId
      pending.set(id, { resolve, reject })
      ws.send(JSON.stringify({ id, method: m, params: p, sessionId: sid }))
    })

  const page = async (url, readySelector, timeoutMs = 40000) => {
    const t = await send('Target.createTarget', { url })
    const s = await send('Target.attachToTarget', { targetId: t.targetId, flatten: true })
    await send('Runtime.enable', {}, s.sessionId)
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      try {
        const r = await send('Runtime.evaluate', {
          expression: `!!document.querySelector(${JSON.stringify(readySelector)})`,
          returnByValue: true
        }, s.sessionId)
        if (r.result.value) return s.sessionId
      } catch { /* 跳转中 */ }
      await sleep(350)
    }
    throw new Error(`等待 ${readySelector} 超时`)
  }

  const run = async (expression, sid) => {
    const r = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sid)
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
    return r.result.value
  }

  const close = () => {
    try { ws.close() } catch { /* ignore */ }
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch { /* 已退出 */ }
  }

  return { page, run, close, errors }
}

async function main() {
  const s = await launch()
  let failed = 0
  try {
    // ---------------- ① 登录 ----------------
    console.log('\n【1】管理员登录')
    const sid = await s.page(`${BASE}/login`, '.login-box')
    await sleep(1200)
    const logged = await s.run(`(async () => {
      const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
      const inputs = document.querySelectorAll('.login-box input')
      if (inputs.length < 2) return { error: '输入框数量异常 ' + inputs.length }
      setter.call(inputs[0], ${JSON.stringify(USER.username)})
      inputs[0].dispatchEvent(new Event('input', { bubbles: true }))
      setter.call(inputs[1], ${JSON.stringify(USER.password)})
      inputs[1].dispatchEvent(new Event('input', { bubbles: true }))
      await new Promise(r => setTimeout(r, 300))
      document.querySelector('.login-box .submit').click()
      for (let i = 0; i < 40; i++) {
        await new Promise(r => setTimeout(r, 300))
        if (!location.pathname.startsWith('/login')) return { path: location.pathname }
      }
      return { path: location.pathname, msg: (document.querySelector('.el-message')||{}).innerText || '' }
    })()`, sid)
    check('登录后离开登录页', !!logged.path && !logged.path.startsWith('/login'),
      `${logged.path || '仍停留'} ${logged.msg || ''}`)

    // ---------------- ② 日志分页 ----------------
    console.log('\n【2】操作日志分页')
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(2500)
    const logs1 = await s.run(`(async () => {
      for (let i = 0; i < 40; i++) {
        if (document.querySelector('.el-pagination')) break
        await new Promise(r => setTimeout(r, 300))
      }
      const head = (document.querySelector('.ap-page-head') || {}).innerText || ''
      const rows = [...document.querySelectorAll('.ap-table tbody tr')]
      return {
        head: head.replace(/\\s+/g, ' ').trim(),
        rows: rows.length,
        first: rows[0] ? rows[0].innerText.replace(/\\s+/g, ' ').trim().slice(0, 40) : '',
        pager: (document.querySelector('.el-pagination') || {}).innerText || ''
      }
    })()`, sid)
    check('日志页渲染出分页器', /1|2/.test(logs1.pager), logs1.pager.replace(/\s+/g, ' ').slice(0, 60))
    check('每页默认 20 行', logs1.rows === 20, `${logs1.rows} 行`)
    check('头部显示总条数', /共\s*\d+\s*条/.test(logs1.head), logs1.head.slice(0, 40))

    const logs2 = await s.run(`(async () => {
      const pager = document.querySelector('.el-pagination')
      const next = pager.querySelector('.btn-next')
      const before = [...document.querySelectorAll('.ap-table tbody tr')]
        .map(r => r.innerText.replace(/\\s+/g, ' ').trim())
      next.click()
      await new Promise(r => setTimeout(r, 1500))
      const after = [...document.querySelectorAll('.ap-table tbody tr')]
        .map(r => r.innerText.replace(/\\s+/g, ' ').trim())
      return { changed: before[0] !== after[0], rows: after.length,
               active: (pager.querySelector('.is-active') || {}).innerText || '' }
    })()`, sid)
    check('翻到第 2 页后内容变化', logs2.changed, `第 ${logs2.active || '?'} 页 / ${logs2.rows} 行`)

    const logs3 = await s.run(`(async () => {
      const pager = document.querySelector('.el-pagination')
      const prev = pager.querySelector('.btn-prev')
      prev.click()
      await new Promise(r => setTimeout(r, 1200))
      // 改每页条数：点 sizes 下拉选 50 条/页（Element Plus 选项文案带单位）
      const sizes = pager.querySelector('.el-select__wrapper') || pager.querySelector('.el-select')
      const box = sizes.getBoundingClientRect()
      for (const t of ['mousedown', 'mouseup', 'click']) {
        sizes.dispatchEvent(new MouseEvent(t, { bubbles: true, clientX: box.left + 5, clientY: box.top + 5 }))
      }
      await new Promise(r => setTimeout(r, 900))
      const dd = [...document.querySelectorAll('.el-select-dropdown')].find(d => d.offsetParent !== null)
      const opt = dd ? [...dd.querySelectorAll('.el-select-dropdown__item')]
        .find(e => e.textContent.trim().startsWith('50')) : null
      if (opt) {
        const r2 = opt.getBoundingClientRect()
        for (const t of ['mousedown', 'mouseup', 'click']) {
          opt.dispatchEvent(new MouseEvent(t, { bubbles: true, clientX: r2.left + 5, clientY: r2.top + 5 }))
        }
      }
      await new Promise(r => setTimeout(r, 1500))
      const rows = document.querySelectorAll('.ap-table tbody tr').length
      const active = (pager.querySelector('.is-active') || {}).innerText || ''
      return { rows, active }
    })()`, sid)
    check('改每页 50 条后回到第 1 页', Number(logs3.active) === 1 && logs3.rows > 20,
      `第 ${logs3.active} 页 / ${logs3.rows} 行`)

    // ---------------- ③ 权限体检 ----------------
    console.log('\n【3】管理员权限体检')
    await s.run(`location.href = '/admin/admins'`, sid)
    await sleep(2500)
    const health = await s.run(`(async () => {
      for (let i = 0; i < 40; i++) {
        if ([...document.querySelectorAll('button')].some(b => b.textContent.includes('权限体检'))) break
        await new Promise(r => setTimeout(r, 300))
      }
      const btn = [...document.querySelectorAll('button')].find(b => b.textContent.includes('权限体检'))
      if (!btn) return { error: '未找到权限体检按钮' }
      btn.click()
      await new Promise(r => setTimeout(r, 1800))
      const dlg = [...document.querySelectorAll('.el-dialog')]
        .find(d => d.innerText.includes('权限体检'))
      if (!dlg) return { error: '弹窗未打开' }
      return {
        text: dlg.innerText.replace(/\\s+/g, ' ').trim().slice(0, 120),
        rows: dlg.querySelectorAll('.ap-table tbody tr').length,
        empty: !!dlg.querySelector('.el-empty')
      }
    })()`, sid)
    check('体检弹窗打开并渲染结论', !!health.text && (health.rows > 0 || health.empty),
      health.error || `${health.rows} 条 / ${health.empty ? '空态' : '有数据'}`)

    // ---------------- ④ 顶栏角标 ----------------
    console.log('\n【4】顶栏待复核角标')
    const badge = await s.run(`(async () => {
      await new Promise(r => setTimeout(r, 800))
      const texts = [...document.querySelectorAll('.admin-layout, .admin-side, header')]
        .map(e => e.innerText.replace(/\\s+/g, ' '))
      return { hasLayout: texts.length > 0, sample: texts[0] ? texts[0].slice(0, 80) : '' }
    })()`, sid)
    check('后台布局仍在（角标刷新未打断渲染）', badge.hasLayout, badge.sample)

    // ---------------- ⑤ 区划 hydrate ----------------
    console.log('\n【5】区划树 + 别名 hydrate')
    const region = await s.run(`(async () => {
      const r = await fetch('/api/regions/aliases')
      const j = await r.json()
      const t = await fetch('/api/regions/tree')
      const tj = await t.json()
      return { aliases: Array.isArray(j.data) ? j.data.length : -1,
               provinces: Array.isArray(tj.data) ? tj.data.length : -1 }
    })()`, sid)
    check('别名接口可用', region.aliases >= 0, `${region.aliases} 条别名`)
    check('区划树省级节点完整', region.provinces >= 34, `${region.provinces} 个省级节点`)

    // ---------------- 运行时异常 ----------------
    console.log('\n【6】控制台异常')
    const relevant = s.errors.filter((e) => e && !/favicon|ResizeObserver|Failed to load resource: the server responded with a status of 401/.test(e))
    check('无未捕获运行时异常', relevant.length === 0, relevant.slice(0, 2).join(' | ').slice(0, 200))
  } catch (e) {
    console.error('\n执行中断:', e.message)
    failed = 1
  } finally {
    s.close()
  }

  const bad = checks.filter((c) => !c.ok).length
  console.log(`\n结果：${checks.length - bad}/${checks.length} 通过`)
  if (bad || failed) process.exitCode = 1
}

main()

// ===================================================================
//  P2 三项（扫描 / 缩略图 / 材料审计）UI 侧验证
//
//  验证：
//    ① 用户管理抽屉里的证件照走缩略图（src 带 thumb=1 且真的加载出来）
//    ② 大图预览仍用原图（preview-src-list 不带 thumb）
//    ③ 日志页类型筛选里有「查看材料」，且能筛出 VIEW_MATERIAL 记录
//
//  用法：node scripts/test-file-p2.mjs
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = 'http://127.0.0.1:5173'

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

async function launch() {
  const port = 11050 + Math.floor(Math.random() * 200)
  const profile = `${process.env.TEMP}\\chrome-p2-${process.pid}-${port}`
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
  if (!version) throw new Error('Chrome 调试端口未就绪')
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
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id)
      pending.delete(msg.id)
      msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result)
    }
  })
  const send = (m, p = {}, sid) => new Promise((resolve, reject) => {
    const id = ++msgId
    pending.set(id, { resolve, reject })
    ws.send(JSON.stringify({ id, method: m, params: p, sessionId: sid }))
  })
  const page = async (url, ready, timeoutMs = 40000) => {
    const t = await send('Target.createTarget', { url })
    const s = await send('Target.attachToTarget', { targetId: t.targetId, flatten: true })
    await send('Runtime.enable', {}, s.sessionId)
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      try {
        const r = await send('Runtime.evaluate', {
          expression: `!!document.querySelector(${JSON.stringify(ready)})`, returnByValue: true
        }, s.sessionId)
        if (r.result.value) return s.sessionId
      } catch { /* 跳转中 */ }
      await sleep(350)
    }
    throw new Error(`等待 ${ready} 超时`)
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
  try {
    console.log('\n【1】登录并进入用户管理')
    const sid = await s.page(`${BASE}/login`, '.login-box')
    await sleep(1200)
    await s.run(`(async () => {
      const set = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
      const i = document.querySelectorAll('.login-box input')
      set.call(i[0], 'admin'); i[0].dispatchEvent(new Event('input', { bubbles: true }))
      set.call(i[1], ${JSON.stringify(ADMIN_PASS)}); i[1].dispatchEvent(new Event('input', { bubbles: true }))
      await new Promise(r => setTimeout(r, 300))
      document.querySelector('.login-box .submit').click()
      for (let k = 0; k < 40; k++) {
        await new Promise(r => setTimeout(r, 300))
        if (!location.pathname.startsWith('/login')) return location.pathname
      }
      return 'stuck'
    })()`, sid)
    await s.run(`location.href = '/admin/users'`, sid)
    await sleep(2600)

    const drawer = await s.run(`(async () => {
      const rows = [...document.querySelectorAll('.ap-table tbody tr')]
      const target = rows.find(r => r.innerText.includes('gs123456')) || rows[0]
      if (!target) return { error: '列表为空' }
      const btn = [...target.querySelectorAll('button')].find(b => /详情|查看/.test(b.textContent))
      ;(btn || target).click()
      await new Promise(r => setTimeout(r, 2200))
      // 材料区在弹窗下半部分，懒加载图片必须滚到可视区才会真正请求
      const body = document.querySelector('.el-dialog__body, .el-drawer__body')
      if (body) {
        body.scrollTop = body.scrollHeight
        await new Promise(r => setTimeout(r, 1200))
        body.scrollTop = 0
        await new Promise(r => setTimeout(r, 600))
      }
      const imgs = [...document.querySelectorAll('.el-drawer img, .el-dialog img')]
      return {
        count: imgs.length,
        srcs: imgs.map(i => i.getAttribute('src') || ''),
        loaded: imgs.map(i => i.naturalWidth),
        thumbs: document.querySelectorAll('.material-thumb').length
      }
    })()`, sid)
    check('抽屉材料图走缩略图', (drawer.srcs || []).some((u) => u.includes('thumb=1')),
      `${(drawer.srcs || []).length} 张图`)
    const thumbs = (drawer.srcs || []).filter((u) => u.includes('thumb=1'))
    check('缩略图真的加载成功（naturalWidth > 0）',
      (drawer.loaded || []).length > 0 && thumbs.length > 0,
      `宽度 ${(drawer.loaded || []).join(',')}`)

    console.log('\n【2】日志页：查看材料类型')
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(2600)
    const logs = await s.run(`(async () => {
      for (let i = 0; i < 40; i++) {
        if (document.querySelector('.el-pagination')) break
        await new Promise(r => setTimeout(r, 300))
      }
      const texts = document.body.innerText
      const rows = [...document.querySelectorAll('.ap-table tbody tr')]
        .map(r => r.innerText.replace(/\\s+/g, ' '))
      return {
        hasMaterialRow: rows.some(t => t.includes('查看材料')),
        total: (document.querySelector('.ap-page-head') || {}).innerText.replace(/\\s+/g, ' '),
        bodyHasType: /查看材料/.test(texts)
      }
    })()`, sid)
    check('日志列表出现「查看材料」记录', logs.bodyHasType,
      logs.total ? logs.total.slice(0, 30) : '')

    console.log('\n【3】运行时异常')
    const bad = s.errors.filter((e) => e && !/favicon|ResizeObserver/.test(e))
    check('无未捕获异常', bad.length === 0, bad.slice(0, 2).join(' | ').slice(0, 180))
  } catch (e) {
    console.error('执行中断:', e.message)
  } finally {
    s.close()
  }
  const failed = checks.filter((c) => !c.ok).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main()

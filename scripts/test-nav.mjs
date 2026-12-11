// ===================================================================
//  顶部导航高亮 端到端测试
//
//  背景：资产大厅 / 出售 / 招商 共用 `/listings` 路径，只靠 publishType 区分，
//        router-link 的 active 判定不看 query，曾导致三个入口同时高亮。
//  v5.96：三者收进「资产专区」下拉，顶级导航只剩 首页 / 资产专区 / 法拍；
//        高亮变成"父级亮 + 下拉子项亮"，且下拉用点击展开。
//
//  验证（同一时刻只能有一个子项高亮）：
//    ① /                      → 只有「首页」，资产专区不亮
//    ② /listings              → 父级「资产专区」+ 子项「资产大厅」
//    ③ /listings?publishType=SALE    → 父级 + 子项「出售」
//    ④ /listings?publishType=INVEST  → 父级 + 子项「招商」
//    ⑤ /listings?keyword=xx   → 父级 + 子项「资产大厅」（关键词筛选不算发布形式）
//    ⑥ /foreclosure           → 只有「法拍」，资产专区不亮
//    ⑦ 点击下拉子项跳转后，下拉自动收起
//
//  用法：node scripts/test-nav.mjs
// ===================================================================
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = 'http://127.0.0.1:5173'
let portSeed = 11800 + Math.floor(Math.random() * 300)

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

async function launch() {
  const port = portSeed++
  const profile = `${process.env.TEMP}\\chrome-nav-${process.pid}-${port}`
  const chrome = spawn(CHROME, [
    '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
    `--remote-debugging-port=${port}`, `--user-data-dir=${profile}`,
    '--window-size=1500,950', 'about:blank'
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
  ws.addEventListener('message', (ev) => {
    const msg = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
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
  const runSafe = async (expression, sid, retries = 8) => {
    let lastErr
    for (let i = 0; i < retries; i++) {
      try { return await run(expression, sid) } catch (e) { lastErr = e; await sleep(400) }
    }
    throw lastErr
  }

  const close = () => {
    try { ws.close() } catch { /* ignore */ }
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch { /* 已退出 */ }
  }

  return { page, run, runSafe, close }
}

/**
 * 取当前高亮：顶层项 + 下拉子项（v5.96 起资产大厅/出售/招商收进「资产专区」）
 * top 里去掉箭头字符与空白，避免 "资产专区▾" 这种文本影响断言。
 */
const ACTIVE_QUERY = `(() => ({
  top: [...document.querySelectorAll('.nav .nav-item.is-active')]
    .map(e => (e.querySelector('.nav-parent-label')?.textContent || e.innerText).trim()),
  sub: [...document.querySelectorAll('.nav .nav-drop-item.is-active')].map(e => e.innerText.trim())
}))()`

async function main() {
  console.log('\n【1】导航高亮互斥（同一时刻只有一个）')
  {
    const s = await launch()
    try {
      // ① 首页
      const sid = await s.page(`${BASE}/`, '.portal')
      await sleep(1500)
      let active = await s.run(ACTIVE_QUERY, sid)
      check('首页 → 只有「首页」高亮，资产专区不亮',
        active.top.length === 1 && active.top[0] === '首页' && active.sub.length === 0,
        JSON.stringify(active))

      // ② 资产大厅（全部）
      const sid2 = await s.page(`${BASE}/listings`, '.listings')
      await sleep(2000)
      active = await s.run(ACTIVE_QUERY, sid2)
      check('资产大厅 → 父级「资产专区」高亮 + 子项「资产大厅」',
        active.top.some((t) => t.includes('资产专区')) && active.sub.length === 1 && active.sub[0] === '资产大厅',
        JSON.stringify(active))

      // ③ 出售
      const sid3 = await s.page(`${BASE}/listings?publishType=SALE`, '.listings')
      await sleep(2000)
      active = await s.run(ACTIVE_QUERY, sid3)
      check('出售 → 父级高亮 + 子项「出售」',
        active.top.some((t) => t.includes('资产专区')) && active.sub.length === 1 && active.sub[0] === '出售',
        JSON.stringify(active))

      // ④ 招商
      const sid4 = await s.page(`${BASE}/listings?publishType=INVEST`, '.listings')
      await sleep(2000)
      active = await s.run(ACTIVE_QUERY, sid4)
      check('招商 → 父级高亮 + 子项「招商」',
        active.top.some((t) => t.includes('资产专区')) && active.sub.length === 1 && active.sub[0] === '招商',
        JSON.stringify(active))

      // ⑤ 关键词筛选（仍属于大厅）
      const sid5 = await s.page(`${BASE}/listings?keyword=%E4%BD%8F%E5%AE%85`, '.listings')
      await sleep(2000)
      active = await s.run(ACTIVE_QUERY, sid5)
      check('关键词筛选 → 仍高亮「资产大厅」',
        active.top.some((t) => t.includes('资产专区')) && active.sub.length === 1 && active.sub[0] === '资产大厅',
        JSON.stringify(active))

      // ⑥ 法拍
      const sid6 = await s.page(`${BASE}/foreclosure`, '.portal')
      await sleep(1800)
      active = await s.run(ACTIVE_QUERY, sid6)
      check('法拍 → 只有「法拍」高亮，资产专区不亮',
        active.top.length === 1 && active.top[0] === '法拍' && active.sub.length === 0,
        JSON.stringify(active))
    } finally { s.close() }
  }

  console.log('\n【2】点击导航后高亮跟随（SPA 内跳转）')
  {
    const s = await launch()
    try {
      const sid = await s.page(`${BASE}/listings`, '.listings')
      await sleep(2000)

      const clicked = await s.runSafe(`(async () => {
        const sleep = (ms) => new Promise(r => setTimeout(r, ms))
        // v5.96：先点开「资产专区」下拉，再点子项
        const parent = [...document.querySelectorAll('.nav .nav-item')]
          .find(e => e.textContent.includes('资产专区'))
        parent.click()
        await sleep(400)
        const link = [...document.querySelectorAll('.nav-drop-item')]
          .find(e => e.textContent.trim() === '出售')
        link.click()
        await sleep(1600)
        const active = ${ACTIVE_QUERY}
        return { active, url: location.pathname + location.search, open: !!document.querySelector('.nav-dropdown')?.offsetParent }
      })()`, sid)
      check('点击「出售」后父级亮 + 子项亮',
        clicked.active.top.some((t) => t.includes('资产专区'))
        && clicked.active.sub.length === 1 && clicked.active.sub[0] === '出售',
        JSON.stringify(clicked.active))
      check('跳转后下拉自动收起', clicked.open === false, `open=${clicked.open}`)
      check('URL 带上 publishType=SALE', /publishType=SALE/.test(clicked.url), clicked.url)

      const clicked2 = await s.runSafe(`(async () => {
        const sleep = (ms) => new Promise(r => setTimeout(r, ms))
        const parent = [...document.querySelectorAll('.nav .nav-item')]
          .find(e => e.textContent.includes('资产专区'))
        parent.click()
        await sleep(400)
        const link = [...document.querySelectorAll('.nav-drop-item')]
          .find(e => e.textContent.trim() === '资产大厅')
        link.click()
        await sleep(1600)
        const active = ${ACTIVE_QUERY}
        return { active, url: location.pathname + location.search }
      })()`, sid)
      check('再点「资产大厅」后子项切换',
        clicked2.active.sub.length === 1 && clicked2.active.sub[0] === '资产大厅',
        JSON.stringify(clicked2.active))
      check('切换后 publishType 被清空', !/publishType=/.test(clicked2.url), clicked2.url || '(空)')
    } finally { s.close() }
  }

  console.log('\n==================== 测试汇总 ====================')
  const passed = checks.filter((c) => c.ok).length
  console.log(`  通过 ${passed}/${checks.length}`)
  checks.filter((c) => !c.ok).forEach((c) => console.log(`  ✗ 未通过：${c.name}`))
  return passed === checks.length ? 0 : 1
}

let code = 1
try {
  code = await main()
} catch (e) {
  console.error('\n[异常]', e.message)
} finally {
  try {
    execSync(
      `powershell -NoProfile -Command "Get-ChildItem $env:TEMP -Directory -Filter 'chrome-nav-*' | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue"`,
      { stdio: 'ignore' }
    )
  } catch { /* ignore */ }
}
process.exit(code)

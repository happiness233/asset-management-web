// ===================================================================
//  前端按需引入（Element Plus + 图标）回归
//
//  背景：main.ts 原先 `app.use(ElementPlus)` 全量注册 + 全量图标，主 chunk 1.47MB。
//  改成组件/指令按需 + 28 个图标显式注册后，需要确认没把界面搞坏：
//    ① 侧栏菜单图标（按名字动态用 <component :is>）确实渲染
//    ② v-loading 指令仍生效（这是从 app.use(ElementPlus) 拿到的全局指令）
//    ③ ElMessage 提示能正常弹出（含样式，不依赖全量 JS）
//    ④ 中文语言包生效（分页文案「条/页」而非 "per page"）
//
//  用法：node scripts/test-frontend-split.mjs
// ===================================================================
import { spawn, execSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { setTimeout as sleep } from 'node:timers/promises'
import { ADMIN_PASS } from './e2e-admin.mjs'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
// 默认测 dev server；要验生产包就 `BASE_URL=http://127.0.0.1:4173 node ...`（先 npm run preview）
const BASE = process.env.BASE_URL || 'http://127.0.0.1:5173'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
/** 读写库：仅用于「补足日志页分页数据」这类测试前置，跑完清理 */
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

async function launch() {
  const port = 11150 + Math.floor(Math.random() * 200)
  const profile = `${process.env.TEMP}\\chrome-split-${process.pid}-${port}`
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
  return { page, run, close, errors, send }
}

async function main() {
  const s = await launch()
  try {
    console.log('\n【1】登录后台')
    const sid = await s.page(`${BASE}/login`, '.login-box')
    await sleep(1000)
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
    await s.run(`location.href = '/admin/listings'`, sid)
    await sleep(2600)

    console.log('\n【2】菜单与图标')
    const menu = await s.run(`(() => {
      const items = [...document.querySelectorAll('.el-menu-item, .el-sub-menu__title')]
      const svgs = items.map(i => i.querySelectorAll('svg').length)
      return { items: items.length, withIcon: svgs.filter(n => n > 0).length,
               emptyNames: items.filter(i => !i.innerText.trim()).length }
    })()`, sid)
    check('后台菜单项渲染', menu.items >= 6, `${menu.items} 项`)
    check('菜单图标按需注册后仍在', menu.withIcon === menu.items, `${menu.withIcon}/${menu.items} 项带 svg`)

    console.log('\n【3】v-loading 指令（按需注册后最容易漏的一项）')
    // 组件与指令是按 SFC 局部引入的，不挂在全局注册表上，只能按行为验证：
    // 先正常进页面，再把网络调慢，然后触发一次翻页——loading 会持续到接口返回。
    // 日志页分页依赖「日志多于一页」；test-log-purge 会把旧日志清空（只剩个位数），
    // 这时分页器不出现、loading 断言必然失败 —— **必须在打开页面前**补足探针行，跑完再删。
    try {
      const cnt = Number(sql('SELECT COUNT(*) FROM sys_operation_log'))
      if (cnt < 25) {
        sql(`INSERT INTO sys_operation_log (user_id,username,operator_role,module,operation_type,target_type,target_name,domain,operation,method,request_uri,created_at)
          SELECT 1,'admin','SYSTEM','系统运维','VIEW_MATERIAL','账号',CONCAT('分页探针-',ROW_NUMBER() OVER ()),'ADMIN','分页探针','GET','/probe',NOW()
          FROM information_schema.columns LIMIT 30`)
      }
    } catch { /* 补数据失败时退化为原行为 */ }
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(2600)
    await s.send('Network.enable', {}, sid)
    await s.send('Network.emulateNetworkConditions', {
      offline: false, latency: 1500, downloadThroughput: 200 * 1024, uploadThroughput: 200 * 1024
    }, sid)
    await s.run(`(() => {
      const next = document.querySelector('.el-pagination .btn-next')
      if (next) next.click()
      return true
    })()`, sid)
    await sleep(500)
    const masks = await s.run(`document.querySelectorAll('.el-loading-mask').length`, sid)
    await s.send('Network.emulateNetworkConditions', {
      offline: false, latency: 0, downloadThroughput: -1, uploadThroughput: -1
    }, sid)
    await sleep(2500)
    const masksAfter = await s.run(`document.querySelectorAll('.el-loading-mask').length`, sid)
    check('翻页等待时出现 loading 遮罩', masks > 0, `${masks} 个遮罩`)
    check('加载完成后遮罩消失', masksAfter === 0, `${masksAfter} 个遮罩`)

    console.log('\n【4】ElMessage 与中文语言包')
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(2600)
    // v5.75 起日志页去掉了「清理图片缓存」，改用「导出审计日志」触发一次提示
    const msg = await s.run(`(async () => {
      const btn = [...document.querySelectorAll('.head-tools button')].find(b => b.textContent.includes('导出'))
      if (btn) btn.click()
      for (let i = 0; i < 20; i++) {
        await new Promise(r => setTimeout(r, 300))
        const m = document.querySelector('.el-message')
        if (m && m.innerText.trim()) return { text: m.innerText.trim(), style: getComputedStyle(m).position }
      }
      return { text: '', style: '' }
    })()`, sid)
    check('ElMessage 弹出且带样式', !!msg.text && msg.style === 'fixed',
      `${msg.text || '无'} / position=${msg.style || '-'}`)

    const pager = await s.run(`(document.querySelector('.el-pagination') || {}).innerText || ''`, sid)
    check('分页文案为中文（语言包生效）', /条\/页|共\s*\d+\s*条/.test(pager), pager.replace(/\s+/g, ' ').slice(0, 40))

    console.log('\n【5】关键页面巡检（按需引入后最容易漏组件的地方）')
    const routes = ['/', '/listings', '/admin/listings', '/admin/admins', '/admin/reviews', '/admin/regions', '/my']
    const visited = []
    for (const r of routes) {
      await s.run(`location.href = ${JSON.stringify(r)}`, sid)
      await sleep(2200)
      // 不同页面标题类名不一致（后台 ap-page-title、前台 hero、个人中心 uc-*），
      // 所以按"正文是否有实质内容"判断渲染成功，再附上标题便于定位
      const info = await s.run(`(() => {
        const title = document.querySelector('.ap-page-title, .hero-title, .uc-title, h1, h2')
        const text = (document.body.innerText || '').replace(/\\s+/g, '')
        return { title: title ? title.innerText.trim().slice(0, 16) : '', len: text.length }
      })()`, sid)
      visited.push(`${r}:${info.len}字/${info.title || '-'}`)
    }
    check('七个关键页面都有实质内容渲染', visited.every((v) => Number(v.split(':')[1].split('字')[0]) > 200), visited.join(' | '))

    console.log('\n【5b】文案：认证中心与账号资料')
    await s.run(`location.href = '/my/certification'`, sid)
    await sleep(2400)
    const certText = await s.run(`(document.body.innerText || '').replace(/\\s+/g, '')`, sid)
    check('认证中心不再出现「需要发布资产或法拍」', !/需要发布资产或法拍/.test(certText))
    check('认证中心不再出现「演示」字样', !/演示/.test(certText))

    // 账号资料页的「资产发布」只在非管理员角色下渲染，而这条自动化线是以管理员登录的，
    // 所以这里直接校验组件源码里的标签文案（渲染路径由角色决定，文案本身是编译期事实）。
    const profileSrc = readFileSync(new URL('../frontend/src/views/user/UserProfileView.vue', import.meta.url), 'utf8')
    const certSrc = readFileSync(new URL('../frontend/src/views/user/UserCertificationView.vue', import.meta.url), 'utf8')
    check('账号资料标签改为「资产发布」',
      profileSrc.includes('label="资产发布"') && !profileSrc.includes('label="发布权限"'))
    check('认证中心同步改用「资产发布」口径',
      certSrc.includes('label="资产发布"') && !certSrc.includes('label="发布权限"'))
    check('个人账号不再显示「未开通」', !/const canPublish.*未开通/.test(profileSrc)
      && !profileSrc.includes("'未开通'"))

    console.log('\n【6】运行时异常')
    const bad = s.errors.filter((e) => e && !/favicon|ResizeObserver/.test(e))
    check('无未捕获异常', bad.length === 0, bad.slice(0, 2).join(' | ').slice(0, 180))
  } catch (e) {
    console.error('执行中断:', e.message)
  } finally {
    s.close()
  }
  try { sql("DELETE FROM sys_operation_log WHERE target_name LIKE '分页探针-%'") } catch { /* 清理失败不影响结果 */ }
  const failed = checks.filter((c) => !c.ok).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main()

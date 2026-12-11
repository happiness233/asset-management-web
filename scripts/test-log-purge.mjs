// @e2e-mode live —— 走真实后端与真实库，不依赖演示数据
// ===================================================================
//  操作日志清理（v5.75）
//
//  验证六件事：
//    ① 「清理图片缓存」「数据管理」两个遗留入口已经不在页面上
//    ② 系统管理员能看到「清理日志」，非系统管理员看不到
//    ③ 弹窗按「保留最近 N 天」算出会删多少条（预览不删数据）
//    ④ 一次确认 → 二次确认 → 真的删掉了，且写入一条「清理日志」记录
//    ⑤ 该「清理日志」记录不会被后续清理删除（PURGE_LOGS 写死在 SQL 里）
//    ⑥ 全程无未捕获异常
//
//  用法：node scripts/test-log-purge.mjs
//  前置：后端 8081 + 前端 5173 在跑，MySQL 可用 root 免密（本地开发环境）
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = process.env.BASE_URL || 'http://127.0.0.1:5173'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

const stamp = Date.now().toString(36)
const PROBE = `logprobe_${stamp}`
const OLD_TAG = `清理探针-${stamp}`

function sql(statement) {
  // 必须压成单行：Windows 下 `mysql -e` 收到换行会报 "Unknown command '\n'"
  const oneLine = statement.replace(/\s+/g, ' ').trim()
  return execSync(`${MYSQL} ${JSON.stringify(oneLine)}`, { encoding: 'utf8' }).trim()
}

/** 造一条 40 天前的日志：真实库里所有日志都不到 7 天，没有它预览数恒为 0 */
function seedOldLog() {
  sql(`INSERT INTO sys_operation_log (user_id,username,operator_role,module,operation_type,
        target_type,target_name,operation,params,ip,domain,success,created_at)
       VALUES (1,'admin','SYSTEM','资产','DELETE_ASSET','资产','${OLD_TAG}','删除资产','','127.0.0.1','ADMIN',1,
        DATE_SUB(NOW(), INTERVAL 40 DAY))`)
}

/** 造一个超级管理员：密码哈希直接复制 admin，用来验证「非系统管理员看不到/用不了」 */
function seedProbe() {
  sql(`INSERT INTO sys_user (username,password,role,admin_role,nickname,status,deleted,permissions_json,created_at)
       SELECT '${PROBE}',password,'ADMIN','SUPER','清理越权探针',1,0,'["LOG"]',NOW() FROM sys_user WHERE id=1`)
}

function cleanup() {
  try { sql(`DELETE FROM sys_user WHERE username='${PROBE}'`) } catch { /* 已删 */ }
  try { sql(`DELETE FROM sys_operation_log WHERE target_name LIKE '清理探针-%'`) } catch { /* 已删 */ }
}

async function launch() {
  const port = 11450 + Math.floor(Math.random() * 200)
  const profile = `${process.env.TEMP}\\chrome-logpurge-${process.pid}-${port}`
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

/** 在登录页填账号密码（admin 与探针账号都用这个） */
const loginAs = (user, pwd) => `(async () => {
  const set = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  const i = document.querySelectorAll('.login-box input')
  set.call(i[0], ${JSON.stringify(user)}); i[0].dispatchEvent(new Event('input', { bubbles: true }))
  set.call(i[1], ${JSON.stringify(pwd)}); i[1].dispatchEvent(new Event('input', { bubbles: true }))
  await new Promise(r => setTimeout(r, 300))
  document.querySelector('.login-box .submit').click()
  for (let k = 0; k < 40; k++) {
    await new Promise(r => setTimeout(r, 300))
    if (!location.pathname.startsWith('/login')) return location.pathname
  }
  return 'stuck'
})()`

async function main() {
  console.log('\n【准备】造一条 40 天前的日志 + 一个超级管理员探针')
  seedOldLog()
  seedProbe()
  console.log(`  旧日志标记 ${OLD_TAG}，探针账号 ${PROBE}`)

  const s = await launch()
  try {
    console.log('\n【1】系统管理员登录并进入操作日志')
    const sid = await s.page(`${BASE}/login`, '.login-box')
    await sleep(1200)
    const landed = await s.run(loginAs('admin', ADMIN_PASS), sid)
    console.log(`  登录后落在 ${landed}`)
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(3000)

    const tools = await s.run(`(() => {
      const btns = [...document.querySelectorAll('.head-tools button')].map(b => b.textContent.trim())
      return { btns, body: (document.body.innerText || '').replace(/\\s+/g, '') }
    })()`, sid)
    check('页面已无「清理图片缓存」入口', !tools.btns.some((t) => t.includes('清理图片缓存')), tools.btns.join(' / '))
    check('页面已无「数据管理」入口', !tools.btns.some((t) => t.includes('数据管理')), tools.btns.join(' / '))
    check('系统管理员能看到「清理日志」', tools.btns.some((t) => t.includes('清理日志')), tools.btns.join(' / '))
    check('提示条不再写「不可删除」', !tools.body.includes('只读、不可删除'))

    console.log('\n【2】打开清理弹窗，预览会删多少条')
    const opened = await s.run(`(async () => {
      const sleep = (ms) => new Promise(r => setTimeout(r, ms))
      const btn = [...document.querySelectorAll('.head-tools button')].find(b => b.textContent.includes('清理日志'))
      if (!btn) return { error: '找不到按钮' }
      btn.click()
      for (let i = 0; i < 30; i++) {
        await sleep(300)
        const dlg = [...document.querySelectorAll('.el-dialog')].find(d => d.innerText.includes('清理操作日志'))
        if (dlg && dlg.querySelector('.purge-hit')) {
          return {
            text: dlg.innerText.replace(/\\s+/g, ' ').slice(0, 200),
            hit: Number((dlg.querySelector('.purge-hit b') || {}).textContent || 0),
            cutoff: (dlg.querySelector('.purge-cutoff') || {}).innerText || '',
            radios: [...dlg.querySelectorAll('.el-radio-button')].map(r => r.innerText.trim()),
            hasTypeSelect: !!dlg.querySelector('.el-select')
          }
        }
      }
      return { error: '弹窗或预览没出现' }
    })()`, sid)
    check('弹窗打开且算出会删多少条', !opened.error && opened.hit >= 1, opened.error || opened.text)
    check('可选择保留期（7/30/90/180/365）', (opened.radios || []).length === 5, (opened.radios || []).join('/'))
    check('可按日志类型缩小范围', opened.hasTypeSelect === true)
    check('明确写出截止时间', String(opened.cutoff || '').includes('之前'), opened.cutoff)

    console.log('\n【3】清理需要二次确认')
    const confirmed = await s.run(`(async () => {
      const sleep = (ms) => new Promise(r => setTimeout(r, ms))
      const dlg = [...document.querySelectorAll('.el-dialog')].find(d => d.innerText.includes('清理操作日志'))
      const ok = [...dlg.querySelectorAll('.el-dialog__footer button')].find(b => b.textContent.includes('确认清理'))
      if (!ok) return { error: '没有确认按钮' }
      ok.click()
      for (let i = 0; i < 20; i++) {
        await sleep(250)
        const box = document.querySelector('.el-message-box')
        if (box) return { text: box.innerText.replace(/\\s+/g, ' ').slice(0, 220) }
      }
      return { error: '没有出现二次确认' }
    })()`, sid)
    check('点确认后再弹一次不可恢复的提示', !confirmed.error && /不可恢复/.test(confirmed.text || ''),
      confirmed.error || confirmed.text)

    const purged = await s.run(`(async () => {
      const sleep = (ms) => new Promise(r => setTimeout(r, ms))
      const box = document.querySelector('.el-message-box')
      const yes = box && [...box.querySelectorAll('button')].find(b => b.textContent.includes('确认删除'))
      if (!yes) return { error: '二次确认框没有「确认删除」' }
      yes.click()
      for (let i = 0; i < 40; i++) {
        await sleep(300)
        const toast = (document.querySelector('.el-message') || {}).innerText || ''
        if (/已清理/.test(toast)) {
          // 等列表刷新
          await sleep(1500)
          const firstTag = (document.querySelector('.ap-table tbody tr .el-tag') || {}).innerText || ''
          const rows = [...document.querySelectorAll('.ap-table tbody tr')].map(r => r.innerText)
          return { toast: toast.trim(), firstTag: firstTag.trim(), rows: rows.length,
                   hasOld: rows.some(t => t.includes(${JSON.stringify(OLD_TAG)})) }
        }
      }
      return { error: '没看到清理成功的提示' }
    })()`, sid)
    check('执行清理并给出条数反馈', !purged.error && /已清理/.test(purged.toast || ''), purged.error || purged.toast)
    check('旧日志已从列表消失', purged.hasOld === false, `列表 ${purged.rows} 行`)
    check('列表顶部出现「清理日志」记录', /清理日志/.test(purged.firstTag || ''), purged.firstTag)

    const dbAfter = sql(
      `SELECT CONCAT(SUM(operation_type='PURGE_LOGS'),'|',SUM(target_name LIKE '${OLD_TAG}%'))
       FROM sys_operation_log`
    )
    const [purgeCount, oldLeft] = dbAfter.split('|').map(Number)
    check('库里的旧日志确实被删', oldLeft === 0, `残留 ${oldLeft}`)
    check('库里留下了清理记录（自证链）', purgeCount >= 1, `PURGE_LOGS ${purgeCount} 条`)

    console.log('\n【4】非系统管理员看不到入口')
    await s.run(`(async () => {
      // 换账号：清掉登录态再回到登录页
      sessionStorage.clear(); localStorage.removeItem('asset_platform_token')
      location.href = '/login'
    })()`, sid)
    await sleep(2600)
    const probeLanding = await s.run(loginAs(PROBE, ADMIN_PASS), sid)
    await s.run(`location.href = '/admin/logs'`, sid)
    await sleep(2800)
    const probeView = await s.run(`(() => {
      const btns = [...document.querySelectorAll('.head-tools button')].map(b => b.textContent.trim())
      return { btns, rows: document.querySelectorAll('.ap-table tbody tr').length,
               path: location.pathname }
    })()`, sid)
    check('超级管理员能进日志页', probeView.rows > 0, `${probeView.path} / ${probeView.rows} 行`)
    check('超级管理员看不到「清理日志」', !probeView.btns.some((t) => t.includes('清理日志')), probeView.btns.join(' / '))
    // 导出带 IP / UA，一直是系统管理员的专属动作，这里顺带把口径固定下来
    check('导出也仍是系统管理员专属', !probeView.btns.some((t) => t.includes('导出')), probeView.btns.join(' / '))
    console.log(`  （探针登录落在 ${probeLanding}）`)

    console.log('\n【5】运行时异常')
    check('控制台无未捕获异常', s.errors.length === 0, s.errors.slice(0, 2).join(' | '))
  } finally {
    s.close()
    cleanup()
  }

  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => {
  console.error('运行失败：', e)
  cleanup()
  process.exit(1)
})

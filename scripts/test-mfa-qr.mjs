// ===================================================================
//  动态口令（TOTP）绑定：状态角标 + 二维码
//
//  验证三件事：
//    ① 「未绑定」角标在**进页面时**就显示，不需要先点开弹窗（这是原来的 bug）
//    ② 点「生成二维码」后确实画出二维码
//    ③ 二维码能被**独立的解码器**（jsQR）解出正确的 otpauth URI
//       —— 自编码自解码不算证明，所以这里换一个实现来解
//
//  用法：node scripts/test-mfa-qr.mjs
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { setTimeout as sleep } from 'node:timers/promises'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const BASE = process.env.BASE_URL || 'http://127.0.0.1:5173'
const JSQR = 'C:\\Users\\yl\\AppData\\Local\\Temp\\jsqr\\package\\dist\\jsQR.js'

const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'

/**
 * 前置：把 SYSTEM 管理员清回「未绑定」并确保策略要求敏感操作校验。
 *
 * <p>这个用例验的是"未绑定时的入口行为"，跑过一轮或别的用例动过之后可能残留绑定态，
 * 那 5 条检查会全部失败在错误的点上（0/6）。与其怀疑产品，不如先把前置条件摆正。
 * 注意：这会清掉 admin 的绑定，属于测试库上的既定代价（用例本身最后也会解绑）。
 */
function prepare() {
  const run = (sql) => {
    try {
      execSync(`${MYSQL} ${JSON.stringify(sql)}`, { stdio: 'ignore' })
    } catch { /* 库连不上时让后面的检查如实失败 */ }
  }
  run("UPDATE sys_user SET mfa_secret=NULL, mfa_bound_at=NULL, mfa_enabled=0 WHERE deleted=0 AND role='ADMIN' AND admin_role='SYSTEM'")
  run("DELETE FROM sys_mfa_recovery_code WHERE account_id IN (SELECT id FROM sys_user WHERE deleted=0 AND role='ADMIN' AND admin_role='SYSTEM')")
  run("UPDATE sys_security_policy SET mfa_for_sensitive=1 WHERE id=1")
}

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}

async function launch() {
  const port = 11250 + Math.floor(Math.random() * 200)
  const profile = `${process.env.TEMP}\\chrome-mfa-${process.pid}-${port}`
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
  prepare()
  const s = await launch()
  try {
    console.log('\n【1】登录并进入管理员页')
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

    await s.run(`location.href = '/admin/admins'`, sid)
    await sleep(2600)

    // ① 角标：不点任何东西就应该在
    const badge = await s.run(`(async () => {
      for (let i = 0; i < 30; i++) {
        const b = [...document.querySelectorAll('button')].find(x => x.textContent.includes('我的动态口令'))
        if (b && b.querySelector('.badge')) {
          return { text: b.innerText.replace(/\\s+/g, ' ').trim(), badge: b.querySelector('.badge').textContent.trim() }
        }
        await new Promise(r => setTimeout(r, 300))
      }
      const b = [...document.querySelectorAll('button')].find(x => x.textContent.includes('我的动态口令'))
      return { text: b ? b.innerText.trim() : '按钮未找到', badge: null }
    })()`, sid)
    check('进页面即显示「未绑定」角标（无需先点开弹窗）', badge.badge === '未绑定',
      `${badge.text}`)

    // ① b 未绑定时点「重置密码 / 编辑 / 权限」应直接弹出绑定窗口，而不是一句提示
    const guard = await s.run(`(async () => {
      const sleep = (ms) => new Promise(r => setTimeout(r, ms))
      const results = {}
      for (const label of ['重置密码', '编辑', '权限', '删除']) {
        // 行内按钮按角色/目标不同而不同（例如 SYSTEM 自己没有「权限」），所以要逐行找
        const rows = [...document.querySelectorAll('.ap-table tbody tr')]
        let btn = null
        for (const row of rows) {
          btn = [...row.querySelectorAll('button')].find(b => b.textContent.trim() === label)
          if (btn) break
        }
        if (!btn) {
          results[label] = 'no-button:' + rows
            .map(r => [...r.querySelectorAll('button')].map(b => b.textContent.trim()).join('/'))
            .join(' | ')
          continue
        }
        btn.click()
        await sleep(900)
        const dlg = [...document.querySelectorAll('.el-dialog')]
          .find(d => d.innerText.includes('我的动态口令'))
        const notices = dlg ? [...dlg.querySelectorAll('.el-alert__title')] : []
        results[label] = dlg
          ? 'mfa-dialog:' + (notices.length === 1
              ? notices[0].textContent.trim().slice(0, 18)
              : 'alerts=' + notices.length)
          : 'other'
        // 关掉，继续测下一个
        const close = dlg && [...dlg.querySelectorAll('.el-dialog__footer button')]
          .find(b => b.textContent.trim() === '关闭')
        if (close) close.click()
        await sleep(600)
      }
      return results
    })()`, sid)
    for (const [label, value] of Object.entries(guard)) {
      check(`未绑定时点「${label}」直接打开绑定窗口`, String(value).startsWith('mfa-dialog:'),
        String(value))
    }

    // ② 生成二维码
    const dialog = await s.run(`(async () => {
      const btn = [...document.querySelectorAll('button')].find(x => x.textContent.includes('我的动态口令'))
      btn.click()
      await new Promise(r => setTimeout(r, 1800))
      const dlg = [...document.querySelectorAll('.el-dialog')].find(d => d.innerText.includes('动态口令'))
      if (!dlg) return { error: '弹窗未打开' }
      const start = [...dlg.querySelectorAll('button')].find(b => b.textContent.includes('生成二维码'))
      if (!start) return { error: '未找到「生成二维码」按钮', text: dlg.innerText.slice(0, 80) }
      start.click()
      await new Promise(r => setTimeout(r, 2000))
      const img = dlg.querySelector('img.mfa-qr')
      const manual = dlg.querySelector('textarea')
      return {
        hasImg: !!img,
        src: img ? img.getAttribute('src').slice(0, 40) : '',
        natural: img ? img.naturalWidth : 0,
        uri: manual ? manual.value : '',
        steps: (dlg.querySelector('.mfa-steps') || {}).innerText || ''
      }
    })()`, sid)
    check('生成后画出二维码', dialog.hasImg && dialog.natural > 0,
      dialog.error || `${dialog.natural}px / ${dialog.src}…`)
    check('有扫码步骤说明', /扫描二维码/.test(dialog.steps), dialog.steps.replace(/\s+/g, ' ').slice(0, 40))

    // ③ 用独立解码器解二维码
    const jsqrSource = readFileSync(JSQR, 'utf8')
    await s.run(`${jsqrSource}\n;window.__jsqrOK = typeof jsQR === 'function'`, sid)
    const decoded = await s.run(`(function () {
      const img = document.querySelector('img.mfa-qr')
      if (!img) return { error: '没有二维码' }
      const canvas = document.createElement('canvas')
      canvas.width = img.naturalWidth
      canvas.height = img.naturalHeight
      const ctx = canvas.getContext('2d')
      ctx.drawImage(img, 0, 0)
      const data = ctx.getImageData(0, 0, canvas.width, canvas.height)
      if (typeof window.jsQR !== 'function') return { error: 'jsQR 未注入' }
      const res = window.jsQR(data.data, data.width, data.height)
      return { text: res ? res.data : null, size: canvas.width }
    })()`, sid)
    check('二维码可被独立解码器识别', !!decoded.text, decoded.error || `${decoded.size}px`)
    const uriOk = /^otpauth:\/\/totp\/.+secret=[A-Z2-7]+/.test(decoded.text || '')
    check('扫描内容是合法 otpauth URI', uriOk, (decoded.text || '').slice(0, 60) + '…')
    check('扫码内容与页面展示的链接一致', !!dialog.uri && decoded.text === dialog.uri,
      decoded.text === dialog.uri ? '完全一致' : `页面=${(dialog.uri || '').slice(0, 30)}…`)

    console.log('\n【4】绑定 → 一次性恢复码弹窗')
    // 在页面里算 TOTP：二维码里的密钥 → base32 → HMAC-SHA1，避免用后端实现"自己批改作业"
    const bindFlow = await s.run(`(async () => {
      const dlg = [...document.querySelectorAll('.el-dialog')].find(d => d.innerText.includes('动态口令'))
      if (!dlg) return { error: '弹窗不在了' }
      const uri = (dlg.querySelector('textarea') || {}).value || ''
      const m = /secret=([A-Z2-7]+)/.exec(uri)
      if (!m) return { error: '取不到密钥' }
      window.__mfaSecret = m[1]
      const alpha = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
      let bits = 0, value = 0
      const bytes = []
      for (const ch of m[1]) {
        value = (value << 5) | alpha.indexOf(ch); bits += 5
        if (bits >= 8) { bytes.push((value >>> (bits - 8)) & 0xff); bits -= 8; value &= (1 << bits) - 1 }
      }
      const key = await crypto.subtle.importKey('raw', new Uint8Array(bytes),
        { name: 'HMAC', hash: 'SHA-1' }, false, ['sign'])
      const counter = Math.floor(Date.now() / 30000)
      const buf = new ArrayBuffer(8)
      const view = new DataView(buf)
      view.setUint32(0, Math.floor(counter / 2 ** 32)); view.setUint32(4, counter % 2 ** 32)
      const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, buf))
      const off = sig[sig.length - 1] & 0x0f
      const num = ((sig[off] << 24) | (sig[off + 1] << 16) | (sig[off + 2] << 8) | sig[off + 3]) & 0x7fffffff
      const code = String(num % 1000000).padStart(6, '0')

      const input = [...dlg.querySelectorAll('input')].find(i => /口令/.test(i.placeholder || ''))
      const set = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
      set.call(input, code); input.dispatchEvent(new Event('input', { bubbles: true }))
      await new Promise(r => setTimeout(r, 300))
      const done = [...document.querySelectorAll('.el-dialog__footer button')].find(b => b.textContent.includes('完成绑定'))
      if (!done) return { error: '没有「完成绑定」按钮', code }
      done.click()
      for (let i = 0; i < 30; i++) {
        await new Promise(r => setTimeout(r, 300))
        // 注意：主弹窗里也有"备用恢复码还剩 N 个"字样，不能只按文字匹配
        const grid = document.querySelector('.recovery-grid')
        if (grid) {
          const codes = [...grid.querySelectorAll('code')].map(c => c.textContent.trim())
          const rd = grid.closest('.el-dialog')
          window.__mfaTotp = async (secret) => {
            const alpha = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
            let bits = 0, value = 0
            const bytes = []
            for (const ch of secret) {
              value = (value << 5) | alpha.indexOf(ch); bits += 5
              if (bits >= 8) { bytes.push((value >>> (bits - 8)) & 0xff); bits -= 8; value &= (1 << bits) - 1 }
            }
            const key = await crypto.subtle.importKey('raw', new Uint8Array(bytes),
              { name: 'HMAC', hash: 'SHA-1' }, false, ['sign'])
            const counter = Math.floor(Date.now() / 30000)
            const buf = new ArrayBuffer(8)
            const view = new DataView(buf)
            view.setUint32(0, Math.floor(counter / 2 ** 32)); view.setUint32(4, counter % 2 ** 32)
            const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, buf))
            const off = sig[sig.length - 1] & 0x0f
            const num = ((sig[off] << 24) | (sig[off + 1] << 16) | (sig[off + 2] << 8) | sig[off + 3]) & 0x7fffffff
            return String(num % 1000000).padStart(6, '0')
          }
          return { code, count: codes.length, sample: codes[0] || '', secret: m[1],
                   hasWarn: /只显示这一次/.test((rd || {}).innerText || ''),
                   toast: (document.querySelector('.el-message') || {}).innerText || '' }
        }
      }
      return { error: '恢复码弹窗没出现', code,
               toast: (document.querySelector('.el-message') || {}).innerText || '' }
    })()`, sid)
    check('绑定后弹出恢复码', !bindFlow.error && bindFlow.count === 8,
      bindFlow.error || `${bindFlow.count} 个（首个 ${bindFlow.sample}）`)
    check('恢复码格式为 XXXX-XXXX', /^[A-Z2-9]{4}-[A-Z2-9]{4}$/.test(bindFlow.sample || ''), bindFlow.sample || '')
    check('弹窗有「只显示这一次」提醒', bindFlow.hasWarn === true)

    console.log('\n【4b】删除管理员也要口令（弹框 + 校验）')
    // 分两步：先在页面里建账号（不跳转），再由 Node 触发导航，最后执行删除交互。
    // 全塞进一个 evaluate 会在 location.href 那一刻丢掉执行上下文（Inspected target navigated）。
    const prep = await s.run(`(async () => {
      const token = sessionStorage.getItem('asset_platform_token') || localStorage.getItem('asset_platform_token')
      const uname = 'uiDel_' + Date.now().toString(36)
      const created = await fetch('/api/admin/accounts', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify({ username: uname, nickname: '删除口令 UI 探针',
                               password: 'Probe@12345', adminRole: 'ADMIN', permissions: ['ASSET'] })
      }).then(r => r.json())
      if (created.code !== 0) return { error: '建账号失败: ' + created.message }
      for (const label of ['我已保存', '关闭']) {
        const b = [...document.querySelectorAll('.el-dialog__footer button')]
          .find(x => x.textContent.trim() === label)
        if (b) b.click()
        await new Promise(r => setTimeout(r, 500))
      }
      return { uname }
    })()`, sid)
    check('准备删除测试账号', !prep.error, prep.error || prep.uname)

    await s.run(`location.href = '/admin/admins'`, sid)
    await sleep(2800)

    const delFlow = await s.run(`(async () => {
      const sleep = (ms) => new Promise(r => setTimeout(r, ms))
      const uname = ${JSON.stringify(prep.uname || '')}
      const secret = ${JSON.stringify(bindFlow.secret || '')}
      const totpOf = async (sec) => {
        const alpha = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
        let bits = 0, value = 0
        const bytes = []
        for (const ch of sec) {
          value = (value << 5) | alpha.indexOf(ch); bits += 5
          if (bits >= 8) { bytes.push((value >>> (bits - 8)) & 0xff); bits -= 8; value &= (1 << bits) - 1 }
        }
        const key = await crypto.subtle.importKey('raw', new Uint8Array(bytes),
          { name: 'HMAC', hash: 'SHA-1' }, false, ['sign'])
        const counter = Math.floor(Date.now() / 30000)
        const buf = new ArrayBuffer(8)
        const view = new DataView(buf)
        view.setUint32(0, Math.floor(counter / 2 ** 32)); view.setUint32(4, counter % 2 ** 32)
        const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, buf))
        const off = sig[sig.length - 1] & 0x0f
        const num = ((sig[off] << 24) | (sig[off + 1] << 16) | (sig[off + 2] << 8) | sig[off + 3]) & 0x7fffffff
        return String(num % 1000000).padStart(6, '0')
      }
      const set = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set

      const row = [...document.querySelectorAll('.ap-table tbody tr')]
        .find(r => r.innerText.includes(uname))
      if (!row) return { error: '列表里找不到新建账号' }
      const btn = [...row.querySelectorAll('button')].find(b => /删除/.test(b.textContent))
      if (!btn) return { error: '行内没有删除按钮' }
      btn.click()
      await sleep(900)

      const box = document.querySelector('.el-message-box')
      if (!box) return { error: '没有弹出确认框' }
      const input = box.querySelector('input')
      const mentions = /动态口令|恢复码/.test(box.innerText)

      // 先输错误口令：应被拦下、账号还在
      if (input) { set.call(input, '000000'); input.dispatchEvent(new Event('input', { bubbles: true })) }
      const ok1 = [...box.querySelectorAll('button')].find(b => /确认删除/.test(b.textContent))
      if (ok1) ok1.click()
      await sleep(1400)
      const still = [...document.querySelectorAll('.ap-table tbody tr')].some(r => r.innerText.includes(uname))
      const errMsg = (document.querySelector('.el-message') || {}).innerText || ''

      // 再用正确口令
      const row2 = [...document.querySelectorAll('.ap-table tbody tr')].find(r => r.innerText.includes(uname))
      if (!row2) return { hasInput: !!input, mentions, wrongBlocked: still, errMsg, deleted: false, uname }
      const btn2 = [...row2.querySelectorAll('button')].find(b => /删除/.test(b.textContent))
      if (btn2) { btn2.click(); await sleep(900) }
      const box2 = document.querySelector('.el-message-box')
      const input2 = box2 ? box2.querySelector('input') : null
      if (input2) {
        const code = await totpOf(secret)
        set.call(input2, code); input2.dispatchEvent(new Event('input', { bubbles: true }))
      }
      const ok2 = box2 ? [...box2.querySelectorAll('button')].find(b => /确认删除/.test(b.textContent)) : null
      if (ok2) ok2.click()
      await sleep(1800)
      const gone = ![...document.querySelectorAll('.ap-table tbody tr')].some(r => r.innerText.includes(uname))
      return { hasInput: !!input, mentions, wrongBlocked: still, errMsg, deleted: gone, uname }
    })()`, sid)
    check('删除弹出输入口令的确认框', delFlow.hasInput === true && delFlow.mentions === true,
      delFlow.error || '')
    check('错误口令被拦下且账号仍在', delFlow.wrongBlocked === true, delFlow.errMsg || '')
    check('正确口令可完成删除', delFlow.deleted === true, delFlow.uname || '')

    // 收尾：解绑，把账号恢复成未绑定（否则下次跑第一步就会因"已绑定"失败）
    const cleanup = await s.run(`(async () => {
      const token = sessionStorage.getItem('asset_platform_token') || localStorage.getItem('asset_platform_token')
      const secret = ${JSON.stringify(bindFlow.secret || '')}
      if (!secret) return 'no-secret'
      const alpha = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
      let bits = 0, value = 0
      const bytes = []
      for (const ch of secret) {
        value = (value << 5) | alpha.indexOf(ch); bits += 5
        if (bits >= 8) { bytes.push((value >>> (bits - 8)) & 0xff); bits -= 8; value &= (1 << bits) - 1 }
      }
      const key = await crypto.subtle.importKey('raw', new Uint8Array(bytes),
        { name: 'HMAC', hash: 'SHA-1' }, false, ['sign'])
      const counter = Math.floor(Date.now() / 30000)
      const buf = new ArrayBuffer(8)
      const view = new DataView(buf)
      view.setUint32(0, Math.floor(counter / 2 ** 32)); view.setUint32(4, counter % 2 ** 32)
      const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, buf))
      const off = sig[sig.length - 1] & 0x0f
      const num = ((sig[off] << 24) | (sig[off + 1] << 16) | (sig[off + 2] << 8) | sig[off + 3]) & 0x7fffffff
      const code = String(num % 1000000).padStart(6, '0')
      const res = await fetch('/api/admin/me/mfa', {
        method: 'DELETE',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify({ code })
      })
      return 'unbind=' + res.status
    })()`, sid)
    check('收尾解绑成功', cleanup === 'unbind=200', String(cleanup))

    console.log('\n【5】运行时异常')
    const bad = s.errors.filter((e) => e && !/favicon|ResizeObserver/.test(e))
    check('无未捕获异常', bad.length === 0, bad.slice(0, 2).join(' | ').slice(0, 160))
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

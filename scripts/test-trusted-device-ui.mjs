// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  信任设备：敏感操作弹窗不再要求输入口令（v5.93）
//
//  服务端一直认 `X-Mfa-Device`，但前端四个弹窗（编辑 / 权限 / 重置密码 / 删除）
//  还在强制要求输入口令，导致"已信任设备却每次都要输"。本用例固化这条链路：
//  ① 已信任：四个入口的口令框都是 disabled + 「已信任设备，当前无需输入」
//  ② 不填口令直接保存 → 落库成功（服务端认设备令牌）
//  ③ 本地令牌清掉后输入框恢复可输入，占位回到「6 位口令 / XXXX-XXXX 恢复码」
//  ④ 删除管理员改成确认框（不再有输入框），文案写明本机已信任
//  跑完删临时管理员、撤销信任设备、解绑 admin 的口令。
// ===================================================================
/**
 * 验证：已信任设备后，敏感操作弹窗不再要求输入口令（v5.93）
 */
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'
import { writeFileSync } from 'node:fs'
import crypto from 'node:crypto'

const WEB = 'http://127.0.0.1:5173'
const BASE = 'http://127.0.0.1:8081'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const sql = (q) => execSync(`${MYSQL} ${JSON.stringify(q.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()

const checks = []
const check = (n, ok, extra = '') => { checks.push(ok); console.log(`  ${ok ? '✓' : '✗'} ${n}${extra ? '  → ' + extra : ''}`) }

function b32(s) {
  const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
  let bits = 0, v = 0; const o = []
  for (const c of s.replace(/=+$/, '').toUpperCase()) {
    const i = a.indexOf(c); if (i < 0) continue
    v = (v << 5) | i; bits += 5
    if (bits >= 8) { o.push((v >>> (bits - 8)) & 255); bits -= 8 }
  }
  return Buffer.from(o)
}
function totp(sec) {
  const k = b32(sec)
  const c = Math.floor(Date.now() / 30000)
  const b = Buffer.alloc(8)
  b.writeUInt32BE(Math.floor(c / 2 ** 32), 0); b.writeUInt32BE(c % 2 ** 32, 4)
  const s = crypto.createHmac('sha1', k).update(b).digest()
  const off = s[s.length - 1] & 0x0f
  const n = ((s[off] & 0x7f) << 24) | (s[off + 1] << 16) | (s[off + 2] << 8) | s[off + 3]
  return String(n % 1e6).padStart(6, '0')
}
async function api(path, token, { method = 'GET', body, device } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(device ? { 'X-Mfa-Device': device } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const text = await r.text()
  let json = null; try { json = JSON.parse(text) } catch {}
  return { status: r.status, json, text }
}

function cleanup(adminId) {
  try { sql("DELETE FROM sys_user WHERE username LIKE 'trE_%'") } catch {}
  try { sql(`UPDATE sys_mfa_trusted_device SET revoked_at=NOW(), revoked_reason='验证清理' WHERE account_id=${adminId} AND revoked_at IS NULL`) } catch {}
  try { sql(`UPDATE sys_user SET mfa_secret=NULL, mfa_bound_at=NULL WHERE username='admin'`) } catch {}
}

async function main() {
  const login = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
  const token = login.json.data.token
  const me = await api('/api/auth/me', token)
  const adminId = me.json.data.id

  cleanup(adminId)

  console.log('\n【准备】绑定口令 + 签发 30 天设备令牌 + 建临时管理员')
  const secret = (await api('/api/admin/me/mfa/secret', token, { method: 'POST' })).json.data.secret
  const bound = await api('/api/admin/me/mfa/bind', token, { method: 'POST', body: { code: totp(secret) } })
  check('绑定动态口令', bound.json?.code === 0, bound.json?.message)
  const issued = await api('/api/admin/me/mfa/devices', token, {
    method: 'POST', body: { code: totp(secret), label: '验证机', days: 30 }
  })
  const device = issued.json?.data?.token
  const expiresAt = issued.json?.data?.expiresAt
  check('签发信任设备令牌（含到期时间）', !!device && !!expiresAt, `expiresAt=${expiresAt}`)

  const pwd = sql("SELECT password FROM sys_user WHERE id=1")
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,admin_role,user_type)
       VALUES ('trE_1','${pwd}','ADMIN','待编辑','1',0,NOW(),'ADMIN','PERSONAL')`)
  const targetId = sql("SELECT id FROM sys_user WHERE username='trE_1'")
  check('临时管理员已创建', !!targetId, `id=${targetId}`)

  const port = 13350 + Math.floor(Math.random() * 40)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run', `--remote-debugging-port=${port}`,
    `--user-data-dir=${process.env.TEMP}\\chrome-tv-${process.pid}`, '--window-size=1500,1100', 'about:blank'], { stdio: 'ignore' })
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
  const sid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
  const s = await send('Target.attachToTarget', { targetId: sid, flatten: true }); const session = s.sessionId
  await send('Runtime.enable', {}, session); await sleep(2000)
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
   for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return 1}return 0})()`)
  await sleep(1000)

  // 注入信任设备令牌（同 origin，等价于用户点过「信任当前设备」）
  await run(`(() => {
    localStorage.setItem('asset_mfa_device:${adminId}', ${JSON.stringify(device)});
    localStorage.setItem('asset_mfa_device_exp:${adminId}', ${JSON.stringify(expiresAt)});
    return 1
  })()`)

  await run(`(async()=>{const t=[...document.querySelectorAll('.header-right .el-tag')].find(e=>e.textContent.includes('治理模式'));if(t){t.click();await new Promise(r=>setTimeout(r,900))}})()`)
  await run(`location.href='/admin/admins'`)
  await sleep(3000)

  const openEditOf = async () => {
    const opened = await run(`(() => {
      const rows = [...document.querySelectorAll('.el-table__row')]
      const row = rows.find(r => r.innerText.includes('trE_1'))
      if (!row) return 'no-row'
      const btn = [...row.querySelectorAll('button')].find(b => b.innerText.trim() === '编辑')
      if (!btn) return 'no-btn'
      btn.click(); return 'ok'
    })()`)
    await sleep(1000)
    return opened
  }

  console.log('\n【1】已信任设备：编辑弹窗的口令框锁定')
  const opened = await openEditOf()
  const dlg = await run(`(() => {
    const box = document.querySelector('.ap-modal')
    if (!box) return { ok: false }
    const labels = [...box.querySelectorAll('.el-form-item')]
    const item = labels.find(li => li.innerText.includes('动态口令'))
    const input = item ? item.querySelector('input') : null
    return {
      ok: !!input,
      disabled: input ? input.disabled : null,
      placeholder: input ? input.placeholder : '',
      tip: item ? item.innerText.replace(/\\s+/g, ' ') : ''
    }
  })()`)
  check('编辑弹窗打开', opened === 'ok', opened)
  check('口令输入框被锁定', dlg.disabled === true, `disabled=${dlg.disabled}`)
  check('占位文案提示已信任', (dlg.placeholder || '').includes('已信任') && (dlg.placeholder || '').includes('无需输入'), dlg.placeholder)
  check('说明文字标出免输口令', (dlg.tip || '').includes('已信任本设备'), dlg.tip?.slice(0, 60))

  const shot1 = await send('Page.captureScreenshot', { format: 'png' }, session)
  writeFileSync('C:/Users/yl/AppData/Local/Temp/trusted-edit.png', Buffer.from(shot1.data, 'base64'))

  console.log('\n【2】不填口令直接保存 → 服务端认设备令牌')
  await run(`(() => {
    const box = document.querySelector('.ap-modal')
    const set = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
    const item = [...box.querySelectorAll('.el-form-item')].find(li => li.innerText.includes('显示名称'))
    const input = item.querySelector('input')
    set.call(input, '已信任改名')
    input.dispatchEvent(new Event('input', { bubbles: true }))
    return 1
  })()`)
  await sleep(300)
  await run(`(() => {
    const box = document.querySelector('.ap-modal')
    const btn = [...box.querySelectorAll('button')].find(b => b.innerText.trim() === '保存')
    btn.click(); return 1
  })()`)
  await sleep(2200)
  const saved = await run(`(() => ({
    closed: !document.querySelector('.ap-modal'),
    toast: [...document.querySelectorAll('.el-message')].map(e=>e.innerText.trim()).join(' | ')
  }))()`)
  const dbName = sql(`SELECT nickname FROM sys_user WHERE id=${targetId}`)
  check('免输口令保存成功（落库）', dbName === '已信任改名', `nickname=${dbName}`)
  check('弹窗已关闭且提示成功', saved.closed && /已保存/.test(saved.toast), `closed=${saved.closed} toast=${saved.toast}`)

  console.log('\n【3】清掉本地令牌 → 输入框恢复可输入')
  await run(`(() => {
    localStorage.removeItem('asset_mfa_device:${adminId}')
    localStorage.removeItem('asset_mfa_device_exp:${adminId}')
    return 1
  })()`)
  await openEditOf()
  const dlg2 = await run(`(() => {
    const box = document.querySelector('.ap-modal')
    const item = [...box.querySelectorAll('.el-form-item')].find(li => li.innerText.includes('动态口令'))
    const input = item ? item.querySelector('input') : null
    return { disabled: input ? input.disabled : null, placeholder: input ? input.placeholder : '' }
  })()`)
  check('无令牌时输入框可输入', dlg2.disabled === false, `disabled=${dlg2.disabled}`)
  check('无令牌时占位恢复为口令提示', (dlg2.placeholder || '').includes('6 位口令'), dlg2.placeholder)

  const shot2 = await send('Page.captureScreenshot', { format: 'png' }, session)
  writeFileSync('C:/Users/yl/AppData/Local/Temp/untrusted-edit.png', Buffer.from(shot2.data, 'base64'))
  await run(`(() => { document.querySelector('.ap-modal .el-dialog__headerbtn')?.click(); return 1 })()`)
  await sleep(600)

  // 重新注入令牌，继续测其余三个入口
  await run(`(() => {
    localStorage.setItem('asset_mfa_device:${adminId}', ${JSON.stringify(device)});
    localStorage.setItem('asset_mfa_device_exp:${adminId}', ${JSON.stringify(expiresAt)});
    return 1
  })()`)

  const openRowAction = async (action) => {
    const r = await run(`(() => {
      const row = [...document.querySelectorAll('.el-table__row')].find(r => r.innerText.includes('trE_1'))
      if (!row) return 'no-row'
      const btn = [...row.querySelectorAll('button')].find(b => b.innerText.trim() === ${JSON.stringify(action)})
      if (!btn) return 'no-btn'
      btn.click(); return 'ok'
    })()`)
    await sleep(1100)
    return r
  }
  const mfaItemState = () => run(`(() => {
    const box = document.querySelector('.ap-modal')
    if (!box) return {}
    const item = [...box.querySelectorAll('.el-form-item')].find(li => li.innerText.includes('动态口令'))
    const input = item ? item.querySelector('input') : null
    return { has: !!item, disabled: input ? input.disabled : null, placeholder: input ? input.placeholder : '', tip: item ? item.innerText.replace(/\s+/g,' ') : '' }
  })()`)

  console.log('\n【4】权限弹窗')
  check('权限弹窗打开', (await openRowAction('权限')) === 'ok')
  const perm = await mfaItemState()
  check('权限弹窗口令框锁定', perm.disabled === true, `disabled=${perm.disabled}`)
  check('权限弹窗提示已信任', (perm.tip || '').includes('已信任本设备'), perm.tip?.slice(0, 50))
  await run(`(() => { document.querySelector('.ap-modal .el-dialog__headerbtn')?.click(); return 1 })()`)
  await sleep(600)

  console.log('\n【5】重置密码弹窗')
  check('重置密码弹窗打开', (await openRowAction('重置密码')) === 'ok')
  const reset = await mfaItemState()
  check('重置密码口令框锁定', reset.disabled === true, `disabled=${reset.disabled}`)
  await run(`(() => { document.querySelector('.ap-modal .el-dialog__headerbtn')?.click(); return 1 })()`)
  await sleep(600)

  console.log('\n【6】删除管理员：改成确认框，不再要求输入')
  check('删除入口已点击', (await openRowAction('删除')) === 'ok')
  const delDlg = await run(`(() => {
    const box = document.querySelector('.el-message-box')
    if (!box) return { open: false }
    return {
      open: true,
      // 只看可见元素：message-box 容器里可能残留隐藏的 input / 无文案的关闭按钮
      hasInput: [...box.querySelectorAll('input')].some(i => i.offsetParent !== null),
      text: box.innerText.replace(/\s+/g, ' '),
      buttons: [...box.querySelectorAll('button')].map(b => b.innerText.trim()).filter(Boolean)
    }
  })()`)
  check('弹出确认框（不是输入框）', delDlg.open === true && delDlg.hasInput === false,
    `open=${delDlg.open} input=${delDlg.hasInput}`)
  check('确认框说明本机已信任', (delDlg.text || '').includes('已信任'), delDlg.text?.slice(0, 80))
  check('按钮为取消 / 确认删除', (delDlg.buttons || []).join(',') === '取消,确认删除', (delDlg.buttons || []).join(','))
  await run(`(() => { const b=[...document.querySelectorAll('.el-message-box button')].find(x=>x.innerText.trim()==='取消'); if(b)b.click(); return 1 })()`)
  await sleep(500)

  check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))

  try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  cleanup(adminId)
  const failed = checks.filter((c) => !c).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); process.exit(1) })

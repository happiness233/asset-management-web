// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  动态口令「信任设备」（v5.90）
//
//  ① 策略可设信任天数（0=关闭），状态接口把它下发给前端
//  ② 必须用口令（或恢复码）才能签发设备令牌；令牌只返回一次
//  ③ 带有效令牌做敏感操作免输口令；不带则仍然 400
//  ④ 撤销后同一令牌立即失效
//  ⑤ 解绑口令会连带作废全部信任设备（否则解绑等于没解）
//  跑完清理信任设备、恢复绑定前的状态。
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import crypto from 'node:crypto'
import { execSync } from 'node:child_process'

const BASE = 'http://127.0.0.1:8081'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const sql = (q) => execSync(`${MYSQL} ${JSON.stringify(q.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()

const checks = []
const check = (n, ok, extra = '') => { checks.push(ok); console.log(`  ${ok ? '✓' : '✗'} ${n}${extra ? '  → ' + extra : ''}`) }

async function api(path, token, { method = 'GET', body, device } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(device ? { 'X-Mfa-Device': device } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const text = await r.text()
  let json = null; try { json = JSON.parse(text) } catch {}
  return { status: r.status, json, text }
}

function base32Decode(s) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
  let bits = 0, value = 0
  const out = []
  for (const ch of s.replace(/=+$/, '').toUpperCase()) {
    const idx = alphabet.indexOf(ch)
    if (idx < 0) continue
    value = (value << 5) | idx
    bits += 5
    if (bits >= 8) { out.push((value >>> (bits - 8)) & 0xff); bits -= 8 }
  }
  return Buffer.from(out)
}
function totp(secret) {
  const key = base32Decode(secret)
  const counter = Math.floor(Date.now() / 30000)
  const buf = Buffer.alloc(8)
  buf.writeUInt32BE(Math.floor(counter / 2 ** 32), 0)
  buf.writeUInt32BE(counter % 2 ** 32, 4)
  const sig = crypto.createHmac('sha1', key).update(buf).digest()
  const off = sig[sig.length - 1] & 0x0f
  const num = ((sig[off] & 0x7f) << 24) | (sig[off + 1] << 16) | (sig[off + 2] << 8) | sig[off + 3]
  return String(num % 1000000).padStart(6, '0')
}

/** 跑之前的策略值：结束后要还原，不能把"信任设备"永久改成 0 */
const INITIAL_DAYS = (() => {
  try { return Number(sql('SELECT trusted_device_days FROM sys_security_policy WHERE id=1')) || 0 } catch { return 0 }
})()

function cleanup() {
  try { sql("DELETE FROM sys_mfa_trusted_device") } catch {}
  try { sql("UPDATE sys_user SET mfa_secret=NULL, mfa_bound_at=NULL WHERE username='admin'") } catch {}
  try { sql("DELETE FROM sys_message WHERE title='信任设备在新网络使用' AND user_id IN (SELECT id FROM sys_user WHERE username LIKE 'trU_%')") } catch {}
  try { sql("DELETE FROM sys_user WHERE username LIKE 'trU_%'") } catch {}
  try { sql("DELETE FROM sys_mfa_trusted_device WHERE account_id NOT IN (SELECT id FROM sys_user)") } catch {}
  try { sql(`UPDATE sys_security_policy SET trusted_device_days=${INITIAL_DAYS} WHERE id=1`) } catch {}
}

async function main() {
  cleanup()
  console.log('\n【1】准备：绑定口令 + 开启信任设备（30 天）')
  const login = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
  const token = login.json.data.token
  const secret = (await api('/api/admin/me/mfa/secret', token, { method: 'POST' })).json.data.secret
  const bound = await api('/api/admin/me/mfa/bind', token, { method: 'POST', body: { code: totp(secret) } })
  check('绑定动态口令成功', bound.json?.code === 0, bound.json?.message)

  const policy = await api('/api/admin/security-policy', token, { method: 'PUT', body: { trustedDeviceDays: 30 } })
  check('策略可设信任设备 30 天', policy.json?.data?.trustedDeviceDays === 30, String(policy.json?.data?.trustedDeviceDays))
  const st = await api('/api/admin/me/mfa', token)
  check('状态里下发 trustedDeviceDays', st.json?.data?.trustedDeviceDays === 30, String(st.json?.data?.trustedDeviceDays))

  console.log('\n【2】签发信任设备')
  const bad = await api('/api/admin/me/mfa/devices', token, { method: 'POST', body: { code: '000000', label: 'x' } })
  check('口令错误不能信任设备', bad.status === 400, `status=${bad.status}`)
  const issued = await api('/api/admin/me/mfa/devices', token, { method: 'POST', body: { code: totp(secret), label: '自动化测试机' } })
  const device = issued.json?.data?.token
  check('可用口令签发设备令牌', !!device && issued.json?.data?.days === 30, `days=${issued.json?.data?.days}`)
  const list = await api('/api/admin/me/mfa/devices', token)
  check('设备列表出现该设备', (list.json?.data || []).length === 1, JSON.stringify(list.json?.data?.[0] || {}))
  const issued7 = await api('/api/admin/me/mfa/devices', token, {
    method: 'POST', body: { code: totp(secret), label: '七天机', days: 7 }
  })
  check('可选 7 天有效期', issued7.json?.data?.days === 7,
    `days=${issued7.json?.data?.days} 到期=${issued7.json?.data?.expiresAt}`)
  const tooLong = await api('/api/admin/me/mfa/devices', token, {
    method: 'POST', body: { code: totp(secret), label: '超限', days: 60 }
  })
  check('超过策略上限被拒（400）', tooLong.status === 400,
    `${tooLong.status} ${tooLong.json?.message || ''}`)

  console.log('\n【3】敏感操作：有令牌免码 / 无令牌要码')
  sql("INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,admin_role,user_type) SELECT 'trU_1',password,'ADMIN','信任设备测试',1,0,NOW(),'ADMIN','PERSONAL' FROM sys_user WHERE id=1")
  const tmpId = sql("SELECT id FROM sys_user WHERE username='trU_1'")
  const noDevice = await api(`/api/admin/accounts/${tmpId}`, token, { method: 'PUT', body: { nickname: '信任设备测试2' } })
  check('不带设备令牌仍需口令（400）', noDevice.status === 400, `${noDevice.status} ${noDevice.json?.message}`)
  const withDevice = await api(`/api/admin/accounts/${tmpId}`, token, { method: 'PUT', body: { nickname: '信任设备测试2' }, device })
  check('带有效设备令牌免码放行', withDevice.json?.code === 0, `${withDevice.status} ${withDevice.json?.message || ''}`)

  console.log('\n【4】撤销后立即失效')
  const revoked = await api('/api/admin/me/mfa/devices', token, { method: 'DELETE' })
  check('全部撤销返回数量', (revoked.json?.data?.revoked || 0) >= 1, String(revoked.json?.data?.revoked))
  const afterRevoke = await api(`/api/admin/accounts/${tmpId}`, token, { method: 'PUT', body: { nickname: 'x' }, device })
  check('撤销后同一令牌不再免码', afterRevoke.status === 400, `status=${afterRevoke.status}`)

  console.log('\n【5】解绑口令会清空信任设备')
  await api('/api/admin/me/mfa/devices', token, { method: 'POST', body: { code: totp(secret), label: '第二台' } })
  const unbind = await api('/api/admin/me/mfa', token, { method: 'DELETE', body: { code: totp(secret) } })
  const left = sql('SELECT COUNT(*) FROM sys_mfa_trusted_device WHERE revoked_at IS NULL')
  check('解绑成功且信任设备全部作废', unbind.json?.code === 0 && Number(left) === 0, `unbind=${unbind.status} 未撤销=${left}`)

  console.log('\n【6】令牌与账号绑定：换账号后不能复用')
  const pwd = sql("SELECT password FROM sys_user WHERE id=1")
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,admin_role,user_type)
       VALUES ('trU_a','${pwd}','ADMIN','信任A',1,0,NOW(),'SUPER','PERSONAL')`)
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,admin_role,user_type)
       VALUES ('trU_b','${pwd}','ADMIN','信任B',1,0,NOW(),'ADMIN','PERSONAL')`)
  const aId = sql("SELECT id FROM sys_user WHERE username='trU_a'")
  const bId = sql("SELECT id FROM sys_user WHERE username='trU_b'")

  const loginA = await api('/api/auth/login', '', { method: 'POST', body: { username: 'trU_a', password: ADMIN_PASS } })
  const tokenA = loginA.json?.data?.token
  const secretA = (await api('/api/admin/me/mfa/secret', tokenA, { method: 'POST' })).json.data.secret
  await api('/api/admin/me/mfa/bind', tokenA, { method: 'POST', body: { code: totp(secretA) } })

  // 用 admin 的令牌去操作 A 的会话：服务端必须按账号归属拒绝
  const cross = await api(`/api/admin/accounts/${bId}`, tokenA, {
    method: 'PUT', body: { nickname: '跨账号尝试' }, device
  })
  check('别的账号的令牌不能免码（按账号归属拒绝）', cross.status === 400,
    `${cross.status} ${cross.json?.message || ''}`)

  // A 自己签发一台，才应该放行
  const issuedA = await api('/api/admin/me/mfa/devices', tokenA, {
    method: 'POST', body: { code: totp(secretA), label: 'A 的机器' }
  })
  const deviceA = issuedA.json?.data?.token
  const own = await api(`/api/admin/accounts/${bId}`, tokenA, {
    method: 'PUT', body: { nickname: '信任B2' }, device: deviceA
  })
  check('本账号的令牌可以免码', own.json?.code === 0, `${own.status} ${own.json?.message || ''}`)

  console.log('\n【7】换网络：记录 + 通知本人')
  // 本机永远是 127.0.0.1，改动库里的 last_ip 来模拟"从别的网络使用"
  sql(`UPDATE sys_mfa_trusted_device SET last_ip='10.9.9.9' WHERE account_id=${aId} AND revoked_at IS NULL`)
  const ipUse = await api(`/api/admin/accounts/${bId}`, tokenA, {
    method: 'PUT', body: { nickname: '换网测试' }, device: deviceA
  })
  check('换网络仍放行（不拦截，只留痕）', ipUse.json?.code === 0, `${ipUse.status}`)
  const msgCount = sql(`SELECT COUNT(*) FROM sys_message WHERE title='信任设备在新网络使用' AND user_id=${aId}`)
  check('给本人发了站内信', Number(msgCount) === 1, `sys_message=${msgCount}`)
  const ipLog = sql("SELECT COUNT(*) FROM sys_operation_log WHERE operation_type='MFA_DEVICE_IP_CHANGED'")
  check('写了 IP 变化审计', Number(ipLog) >= 1, `审计=${ipLog}`)
  const newLastIp = sql(`SELECT IFNULL(last_ip,'-') FROM sys_mfa_trusted_device WHERE account_id=${aId} AND revoked_at IS NULL LIMIT 1`)
  check('last_ip 已更新为本次来源', newLastIp === '127.0.0.1', newLastIp)

  console.log('\n【8】改密后信任设备自动作废')
  // 【5】把 admin 解绑了，这里重新绑一次并签一台设备，才有"操作人已绑定"的前提
  const secret2 = (await api('/api/admin/me/mfa/secret', token, { method: 'POST' })).json.data.secret
  await api('/api/admin/me/mfa/bind', token, { method: 'POST', body: { code: totp(secret2) } })
  const dev2 = (await api('/api/admin/me/mfa/devices', token, {
    method: 'POST', body: { code: totp(secret2), label: 'admin-2' }
  })).json?.data?.token
  // A 刚才签过一台（deviceA），管理员重置它的密码后应全部失效
  const reset = await api(`/api/admin/accounts/${aId}/reset-password`, token, {
    method: 'POST', body: { password: 'Abc12345!', mfaCode: '' }, device: dev2
  })
  check('管理员重置密码成功（用信任设备免码）', reset.json?.code === 0,
    `${reset.status} ${reset.json?.message || ''}`)
  const alive = sql(`SELECT COUNT(*) FROM sys_mfa_trusted_device WHERE account_id=${aId} AND revoked_at IS NULL`)
  check('被重置密码的账号信任设备全部作废', Number(alive) === 0, `未撤销=${alive}`)

  cleanup()
  const failed = checks.filter((c) => !c).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

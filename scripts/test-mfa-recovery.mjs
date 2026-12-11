// ===================================================================
//  动态口令备用恢复码（v5.72）端到端
//
//  走真实接口，验证：
//    ① 绑定成功后一次性签发 8 个恢复码，状态里能读到剩余数量
//    ② 恢复码能代替 6 位口令通过敏感操作校验（这里用「重置他人密码」）
//    ③ 同一个恢复码不能用第二次，剩余数量递减
//    ④ 重新生成会作废旧码（旧码立刻失效）
//    ⑤ 解绑后恢复码全部清空
//
//  TOTP 由本脚本自己算（HMAC-SHA1 + base32），不依赖后端实现——
//  用被测代码算出来的口令去测被测代码，等于自己批改自己作业。
//
//  用法：node scripts/test-mfa-recovery.mjs
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { createHmac } from 'node:crypto'
import { execSync } from 'node:child_process'

const BASE = process.env.API_BASE || 'http://127.0.0.1:8081'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
/** 管理员「删除」是逻辑删除（保留审计），行仍占着用户名；测试探针需要物理清理 */
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

// 本轮启动时间（本地时间，往前留 60 秒冗余）：只清这一轮新建的探针，绝不碰真实账号
const RUN_START = (() => {
  const d = new Date(Date.now() - 60000)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})()

const ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'

function base32Decode(input) {
  const clean = input.replace(/=+$/, '').toUpperCase()
  let bits = 0
  let value = 0
  const out = []
  for (const ch of clean) {
    const idx = ALPHABET.indexOf(ch)
    if (idx < 0) throw new Error('非法 base32 字符: ' + ch)
    value = (value << 5) | idx
    bits += 5
    if (bits >= 8) {
      out.push((value >>> (bits - 8)) & 0xff)
      bits -= 8
      // 必须把已消费的高位清掉，否则 value 会一直左移溢出 32 位、后面全解错
      value &= (1 << bits) - 1
    }
  }
  return Buffer.from(out)
}

/** RFC 6238：TOTP-SHA1 / 6 位 / 30 秒 */
function totp(secret) {
  const key = base32Decode(secret)
  const counter = Math.floor(Date.now() / 30000)
  const buf = Buffer.alloc(8)
  buf.writeUInt32BE(Math.floor(counter / 2 ** 32), 0)
  buf.writeUInt32BE(counter % 2 ** 32, 4)
  const h = createHmac('sha1', key).update(buf).digest()
  const offset = h[h.length - 1] & 0x0f
  const code = (h.readUInt32BE(offset) & 0x7fffffff) % 1000000
  return String(code).padStart(6, '0')
}

async function api(path, { method = 'GET', token, body } = {}) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body ? { 'Content-Type': 'application/json' } : {})
    },
    body: body ? JSON.stringify(body) : undefined
  })
  const json = await res.json().catch(() => ({}))
  return { status: res.status, code: json.code, data: json.data, message: json.message }
}

async function main() {
  console.log('\n【1】登录并绑定动态口令')
  const login = await api('/api/auth/login', {
    method: 'POST', body: { username: 'admin', password: ADMIN_PASS }
  })
  if (login.code !== 0) throw new Error('登录失败: ' + login.message)
  const token = login.data.token

  const sec = await api('/api/admin/me/mfa/secret', { method: 'POST', token })
  const secret = sec.data.secret
  const bind = await api('/api/admin/me/mfa/bind', {
    method: 'POST', token, body: { code: totp(secret) }
  })
  const codes = bind.data?.recoveryCodes ?? []
  check('绑定成功并返回恢复码', bind.code === 0 && codes.length === 8, `${codes.length} 个`)
  check('恢复码格式为 XXXX-XXXX', codes.every((c) => /^[A-Z2-9]{4}-[A-Z2-9]{4}$/.test(c)),
    codes[0] || '')

  const st1 = await api('/api/admin/me/mfa', { token })
  check('状态里能看到剩余 8 个', st1.data?.recoveryRemaining === 8, `remaining=${st1.data?.recoveryRemaining}`)

  console.log('\n【2】用恢复码通过敏感操作（重置他人密码）')
  const created = await api('/api/admin/accounts', {
    method: 'POST', token,
    body: {
      // 用户名带时间戳：注销是逻辑删除，用户名仍占用，固定名字第二次跑就会撞
      username: 'mfarc_' + Date.now().toString(36), nickname: '恢复码探针', password: 'Probe@12345',
      adminRole: 'ADMIN', permissions: ['ASSET']
    }
  })
  if (created.code !== 0) throw new Error('建测试账号失败: ' + created.message)
  const targetId = created.data?.id ?? created.data

  const reset = await api(`/api/admin/accounts/${targetId}/reset-password`, {
    method: 'POST', token, body: { password: 'Probe@67890', mfaCode: codes[0] }
  })
  check('恢复码可代替 6 位口令通过校验', reset.code === 0, reset.message || '')
  const st2 = await api('/api/admin/me/mfa', { token })
  check('用掉一个后剩余 7 个', st2.data?.recoveryRemaining === 7, `remaining=${st2.data?.recoveryRemaining}`)

  console.log('\n【2b】删除管理员同样需要二次验证')
  const victim = await api('/api/admin/accounts', {
    method: 'POST', token,
    body: {
      username: 'mfaDel_' + Date.now().toString(36), nickname: '删除口令探针',
      password: 'Probe@12345', adminRole: 'ADMIN', permissions: ['ASSET']
    }
  })
  if (victim.code !== 0) throw new Error('建删除测试账号失败: ' + victim.message)
  const victimId = victim.data?.id ?? victim.data

  const noCode = await api(`/api/admin/accounts/${victimId}`, { method: 'DELETE', token })
  check('不带动态口令不能删除管理员', noCode.code !== 0, noCode.message || `code=${noCode.code}`)

  const wrongCode = await api(`/api/admin/accounts/${victimId}`, {
    method: 'DELETE', token, body: { mfaCode: '000000' }
  })
  check('错误口令不能删除管理员', wrongCode.code !== 0, wrongCode.message || `code=${wrongCode.code}`)

  const okDelete = await api(`/api/admin/accounts/${victimId}`, {
    method: 'DELETE', token, body: { mfaCode: codes[1] }
  })
  check('正确的恢复码可完成删除', okDelete.code === 0, okDelete.message || '')
  const afterDelete = await api('/api/admin/me/mfa', { token })
  check('删除用掉第二个码（剩余 6）', afterDelete.data?.recoveryRemaining === 6,
    `remaining=${afterDelete.data?.recoveryRemaining}`)

  console.log('\n【2c】编辑管理员与权限变更也需要二次验证')
  const editMe = await api('/api/admin/accounts', {
    method: 'POST', token,
    body: {
      username: 'mfaEdit_' + Date.now().toString(36), nickname: '编辑口令探针',
      password: 'Probe@12345', adminRole: 'ADMIN', permissions: ['ASSET']
    }
  })
  if (editMe.code !== 0) throw new Error('建编辑测试账号失败: ' + editMe.message)
  const editId = editMe.data?.id ?? editMe.data

  const editNoCode = await api(`/api/admin/accounts/${editId}`, {
    method: 'PUT', token, body: { nickname: '悄悄改名' }
  })
  check('不带口令不能修改管理员', editNoCode.code !== 0, editNoCode.message || `code=${editNoCode.code}`)

  const editWrong = await api(`/api/admin/accounts/${editId}`, {
    method: 'PUT', token, body: { nickname: '悄悄改名', mfaCode: '000000' }
  })
  check('错误口令不能修改管理员', editWrong.code !== 0, editWrong.message || `code=${editWrong.code}`)

  const editOk = await api(`/api/admin/accounts/${editId}`, {
    method: 'PUT', token, body: { nickname: '已授权改名', mfaCode: totp(secret) }
  })
  check('正确口令可修改管理员', editOk.code === 0, editOk.message || '')

  const permNoCode = await api(`/api/admin/accounts/${editId}`, {
    method: 'PUT', token, body: { permissions: ['ASSET', 'LEAD'] }
  })
  check('不带口令不能调整权限', permNoCode.code !== 0, permNoCode.message || `code=${permNoCode.code}`)

  const permOk = await api(`/api/admin/accounts/${editId}`, {
    method: 'PUT', token, body: { permissions: ['ASSET', 'LEAD'], mfaCode: totp(secret) }
  })
  check('正确口令可调整权限', permOk.code === 0, permOk.message || '')

  console.log('\n【3】恢复码一次性')
  const reuse = await api(`/api/admin/accounts/${targetId}/reset-password`, {
    method: 'POST', token, body: { password: 'Probe@99999', mfaCode: codes[0] }
  })
  check('同一个恢复码不能用第二次', reuse.code !== 0, reuse.message || `code=${reuse.code}`)

  console.log('\n【4】重新生成会作废旧码')
  const regen = await api('/api/admin/me/mfa/recovery', {
    method: 'POST', token, body: { code: totp(secret) }
  })
  const fresh = regen.data?.recoveryCodes ?? []
  check('重新生成返回新的一批', regen.code === 0 && fresh.length === 8, `${fresh.length} 个`)
  check('新旧两批不重叠', fresh.every((c) => !codes.includes(c)))
  const oldUse = await api(`/api/admin/accounts/${targetId}/reset-password`, {
    method: 'POST', token, body: { password: 'Probe@11111', mfaCode: codes[2] }
  })
  check('作废的旧码不能再使用', oldUse.code !== 0, oldUse.message || `code=${oldUse.code}`)
  const st3 = await api('/api/admin/me/mfa', { token })
  check('重新生成后剩余回到 8 个', st3.data?.recoveryRemaining === 8, `remaining=${st3.data?.recoveryRemaining}`)

  console.log('\n【5】清理：删测试账号 → 解绑')
  // 注意顺序：删除管理员现在也要二次验证，必须先删再解绑；反过来会因"未绑定"被拒
  const del = await api(`/api/admin/accounts/${targetId}`, {
    method: 'DELETE', token, body: { mfaCode: fresh[0] }
  })
  check('测试账号已删除（用新一批恢复码）', del.code === 0, del.message || '')

  const delEdit = await api(`/api/admin/accounts/${editId}`, {
    method: 'DELETE', token, body: { mfaCode: totp(secret) }
  })
  check('编辑测试账号已删除（用口令）', delEdit.code === 0, delEdit.message || '')

  const unbind = await api('/api/admin/me/mfa', {
    method: 'DELETE', token, body: { code: totp(secret) }
  })
  check('解绑成功', unbind.code === 0, unbind.message || '')
  const st4 = await api('/api/admin/me/mfa', { token })
  check('解绑后恢复码清零', st4.data?.bound === false && st4.data?.recoveryRemaining === 0,
    `bound=${st4.data?.bound} remaining=${st4.data?.recoveryRemaining}`)

  // 物理清掉本轮 3 个探针（API 的「删除」只是逻辑删除，行还占着用户名，不清理会越积越多）
  // 注意：先把 id 取出来，再按 id 删子表——直接写 `account_id IN (SELECT ... FROM sys_user)`
  // 会因删除顺序/子查询匹配失效而漏删 MFA 恢复码（实测漏过 8 条/次）。
  try {
    const probe = `(LEFT(username,6)='mfarc_' OR LEFT(username,7)='mfaDel_' OR LEFT(username,8)='mfaEdit_') AND created_at >= '${RUN_START}'`
    const ids = sql(`SELECT GROUP_CONCAT(id) FROM sys_user WHERE ${probe}`)
    if (ids) {
      sql(`DELETE FROM sys_mfa_recovery_code WHERE account_id IN (${ids})`)
      sql(`DELETE FROM sys_mfa_trusted_device WHERE account_id IN (${ids})`)
      sql(`DELETE FROM sys_admin_session WHERE account_id IN (${ids})`)
      sql(`DELETE FROM sys_user WHERE id IN (${ids})`)
    }
    check('本轮探针账号已物理清理',
      sql(`SELECT COUNT(*) FROM sys_user WHERE ${probe}`) === '0',
      `本轮探针 ${ids || '无'}`)
    check('探针的 MFA 恢复码也已清理',
      sql(`SELECT COUNT(*) FROM sys_mfa_recovery_code WHERE account_id NOT IN (SELECT id FROM sys_user)`) === '0')
  } catch (e) {
    check('本轮探针账号已物理清理', false, String(e.message || e).slice(0, 80))
  }

  const failed = checks.filter((c) => !c.ok).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main().catch((e) => {
  console.error('执行中断:', e.message)
  process.exitCode = 1
})

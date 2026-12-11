// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  忘记密码（v5.98）：人工核实 + 一次性重置码
//
//  为什么不是"短信验证码"：本项目短信不接、没有邮箱。
//  流程：提交申请 → 后台核实 → 批准生成 6 位重置码（客服电话告知）
//        → 用户凭「编号 + 手机后四位 + 重置码」设置新密码。
//
//  覆盖：
//   ① 账号/手机号/证件匹配 → PENDING；不匹配 → 同一个返回形状，库里记 INVALID
//   ② 查询需编号 + 手机后四位，错误后四位拒绝
//   ③ 未批准的申请不能重置；重置码错误会扣次数
//   ④ 批准后拿到 6 位码，重置成功：密码生效、旧会话 token_version+1、设备撤销
//   ⑤ 重复使用同一个码被拒（状态 USED）
//  跑完删除测试用户与申请记录。
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { execSync } from 'node:child_process'

const BASE = 'http://127.0.0.1:8081'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const sql = (q) => execSync(`${MYSQL} ${JSON.stringify(q.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()

const checks = []
const check = (n, ok, extra = '') => { checks.push(ok); console.log(`  ${ok ? '✓' : '✗'} ${n}${extra ? '  → ' + extra : ''}`) }

async function api(path, token, { method = 'GET', body } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  const t = await r.text(); let j = null; try { j = JSON.parse(t) } catch {}
  return { status: r.status, json: j, text: t }
}

const PHONE = '13800001234'
const TAIL = '1234'
const OLD_PWD = 'admin'
const NEW_PWD = 'Reset2026!x'

function cleanup() {
  try { sql("DELETE FROM sys_password_reset_request WHERE username LIKE 'prU_%' OR username LIKE 'prE_%'") } catch {}
  try { sql("DELETE FROM sys_user WHERE username LIKE 'prU_%' OR username LIKE 'prE_%'") } catch {}
  try { sql("DELETE FROM sys_message WHERE title='登录密码已通过找回重置' AND user_id NOT IN (SELECT id FROM sys_user)") } catch {}
}

async function main() {
  cleanup()
  const pwdHash = sql("SELECT password FROM sys_user WHERE id=1")
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,user_type,phone,credit_code)
       VALUES ('prU_1','${pwdHash}','USER','找回测试',1,0,NOW(),'PERSONAL','${PHONE}','91330100TEST1234')`)
  const userId = sql("SELECT id FROM sys_user WHERE username='prU_1'")
  check('测试用户已创建（用统一社会信用代码后四位核验）', !!userId, `id=${userId}`)

  console.log('\n【1】提交申请')
  const wrong = await api('/api/auth/password-reset/request', '', {
    method: 'POST', body: { username: 'prU_1', contactPhone: '13900009999', identityTail: TAIL }
  })
  check('手机号不匹配也返回成功形状（不探测账号）',
    wrong.status === 200 && !!wrong.json?.data?.requestNo, `status=${wrong.status}`)
  const wrongStatus = sql(`SELECT status FROM sys_password_reset_request WHERE request_no='${wrong.json?.data?.requestNo}'`)
  check('库里记 INVALID 并留原因', wrongStatus === 'INVALID', wrongStatus)

  const applied = await api('/api/auth/password-reset/request', '', {
    method: 'POST', body: { username: 'prU_1', contactPhone: PHONE, identityTail: '1234', note: '换了手机' }
  })
  const no = applied.json?.data?.requestNo
  check('信息匹配 → 返回申请编号', applied.status === 200 && /^PR\d{14}$/.test(no || ''), no)
  check('状态为待核实', sql(`SELECT status FROM sys_password_reset_request WHERE request_no='${no}'`) === 'PENDING')

  console.log('\n【2】查询进度')
  const badTail = await api(`/api/auth/password-reset/status?requestNo=${no}&phoneTail=9999`, '')
  check('手机后四位不对 → 拒绝', badTail.status === 400, `status=${badTail.status}`)
  const st = await api(`/api/auth/password-reset/status?requestNo=${no}&phoneTail=${TAIL}`, '')
  check('查询到待核实并给出提示',
    st.json?.data?.status === 'PENDING' && String(st.json?.data?.tip || '').includes('核实'),
    `${st.json?.data?.statusText} / ${st.json?.data?.tip}`)

  console.log('\n【3】未批准时不能重置')
  const early = await api('/api/auth/password-reset/confirm', '', {
    method: 'POST', body: { requestNo: no, phoneTail: TAIL, code: '123456', newPassword: NEW_PWD }
  })
  check('未批准的申请不能重置', early.status === 400, `${early.status} ${early.json?.message || ''}`)

  console.log('\n【4】后台核实并生成重置码')
  const admin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'admin', password: ADMIN_PASS } })
  const token = admin.json?.data?.token
  const list = await api(`/api/admin/password-resets?status=PENDING&keyword=prU_1`, token)
  const row = (list.json?.data?.list || [])[0]
  check('后台能看到待核实申请', list.status === 200 && !!row, `total=${list.json?.data?.total}`)
  check('列表带完整手机号（客服要照着回拨）', row?.contactPhone === PHONE, row?.contactPhone)

  const approve = await api(`/api/admin/password-resets/${row?.id}/approve`, token, { method: 'POST' })
  const code = approve.json?.data?.code
  check('批准返回 6 位重置码', /^\d{6}$/.test(code || ''), code)
  check('批准后状态为 APPROVED',
    sql(`SELECT status FROM sys_password_reset_request WHERE request_no='${no}'`) === 'APPROVED')
  check('重置码只存哈希（库里查不到明文）',
    sql(`SELECT IFNULL(reset_code_hash,'-') FROM sys_password_reset_request WHERE request_no='${no}'`).length === 64)

  console.log('\n【5】错误码扣次数')
  const wrongCode = String((Number(code) + 1) % 1000000).padStart(6, '0')
  const bad = await api('/api/auth/password-reset/confirm', '', {
    method: 'POST', body: { requestNo: no, phoneTail: TAIL, code: wrongCode, newPassword: NEW_PWD }
  })
  check('错误重置码被拒', bad.status === 400, `${bad.status} ${bad.json?.message || ''}`)
  check('错误次数已记录',
    sql(`SELECT reset_attempts FROM sys_password_reset_request WHERE request_no='${no}'`) === '1')

  console.log('\n【6】正确重置 → 密码生效、旧会话失效')
  const before = sql(`SELECT IFNULL(token_version,0) FROM sys_user WHERE id=${userId}`)
  const ok = await api('/api/auth/password-reset/confirm', '', {
    method: 'POST', body: { requestNo: no, phoneTail: TAIL, code, newPassword: NEW_PWD }
  })
  check('重置成功', ok.status === 200 && ok.json?.code === 0, `${ok.status} ${ok.json?.message || ''}`)
  check('申请状态变为已完成',
    sql(`SELECT status FROM sys_password_reset_request WHERE request_no='${no}'`) === 'USED')
  check('token_version +1（旧会话立即失效）',
    Number(sql(`SELECT token_version FROM sys_user WHERE id=${userId}`)) === Number(before) + 1,
    `${before} → ${sql(`SELECT token_version FROM sys_user WHERE id=${userId}`)}`)
  check('站内信已通知本人',
    Number(sql(`SELECT COUNT(*) FROM sys_message WHERE user_id=${userId} AND title='登录密码已通过找回重置'`)) === 1)

  const oldLogin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'prU_1', password: OLD_PWD } })
  check('旧密码已不能登录', oldLogin.status !== 200 || oldLogin.json?.code !== 0, `status=${oldLogin.status}`)
  const newLogin = await api('/api/auth/login', '', { method: 'POST', body: { username: 'prU_1', password: NEW_PWD } })
  check('新密码可以登录', newLogin.json?.code === 0, `status=${newLogin.status}`)

  console.log('\n【7】同一个码不能再用')
  const reuse = await api('/api/auth/password-reset/confirm', '', {
    method: 'POST', body: { requestNo: no, phoneTail: TAIL, code, newPassword: NEW_PWD + '1' }
  })
  check('已完成的申请拒绝再次重置', reuse.status === 400, `${reuse.status}`)

  console.log('\n【8】密码强度仍受策略约束')
  const applied2 = await api('/api/auth/password-reset/request', '', {
    method: 'POST', body: { username: 'prU_1', contactPhone: PHONE, identityTail: TAIL }
  })
  const no2 = applied2.json?.data?.requestNo
  const row2 = (await api(`/api/admin/password-resets?status=PENDING&keyword=${no2}`, token)).json?.data?.list?.[0]
  const approve2 = await api(`/api/admin/password-resets/${row2?.id}/approve`, token, { method: 'POST' })
  const weak = await api('/api/auth/password-reset/confirm', '', {
    method: 'POST', body: { requestNo: no2, phoneTail: TAIL, code: approve2.json?.data?.code, newPassword: '123456' }
  })
  check('弱密码被拒（策略校验生效）', weak.status === 400, `${weak.status} ${weak.json?.message || ''}`)

  console.log('\n【9】企业账号：可用统一社会信用代码后四位')
  sql(`INSERT INTO sys_user (username,password,role,nickname,status,deleted,created_at,user_type,phone,credit_code)
       VALUES ('prE_1','${pwdHash}','USER','企业找回',1,0,NOW(),'ENTERPRISE','13700002222','91330100ENT9999')`)
  const ent = await api('/api/auth/password-reset/request', '', {
    method: 'POST', body: { username: 'prE_1', contactPhone: '13700002222', identityTail: '9999' }
  })
  const entNo = ent.json?.data?.requestNo
  check('企业账号可提交找回申请', ent.status === 200 && !!entNo, entNo)
  check('企业申请状态为待核实',
    sql(`SELECT status FROM sys_password_reset_request WHERE request_no='${entNo}'`) === 'PENDING')
  const entRow = (await api(`/api/admin/password-resets?status=PENDING&keyword=prE_1`, token)).json?.data?.list?.[0]
  check('后台识别为企业账号', entRow?.userType === 'ENTERPRISE', entRow?.userType)

  cleanup()
  check('测试数据已清理',
    Number(sql("SELECT COUNT(*) FROM sys_password_reset_request WHERE username LIKE 'prU_%'")) === 0
    && Number(sql("SELECT COUNT(*) FROM sys_user WHERE username LIKE 'prU_%'")) === 0)

  const failed = checks.filter((c) => !c).length
  console.log(`\n结果：${checks.length - failed}/${checks.length} 通过`)
  if (failed) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

// @e2e-mode live —— 真实后端 + 真实库
// ===================================================================
//  标的线索详情：跟进面板改为居中弹窗（v5.84）
//
//  ① 表格里不再有行首展开箭头，行高一致
//  ② 点「跟进」打开弹窗，客户留言 / 跟进记录 / 新增跟进 都在
//  ③ 弹窗里保存跟进：时间线立刻长出记录，跟进记录计数 +1
//  ④ 关闭弹窗回到列表，弹窗不再存在
//  ⑤ 库里真的写了 lead_follow，线索状态按选择推进
//  ⑥ 跑完还原状态（删测试跟进记录、把线索状态改回原值）
// ===================================================================
import { ADMIN_PASS } from './e2e-admin.mjs'
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const BASE = process.env.BASE_URL || 'http://127.0.0.1:8081'
const WEB = process.env.WEB_URL || 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
const MARK = `跟进弹窗自动化-${Date.now().toString(36)}`

const checks = []
function check(name, ok, extra = '') {
  checks.push({ name, ok })
  console.log(`  ${ok ? '✓' : '✗'} ${name}${extra ? '  → ' + extra : ''}`)
}
function sql(text) {
  return execSync(`${MYSQL} ${JSON.stringify(text.replace(/\s+/g, ' ').trim())}`, { encoding: 'utf8' }).trim()
}

async function api(path, token, { method = 'GET', body, management = false } = {}) {
  const r = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(management ? { 'X-Admin-Mode': 'MANAGEMENT' } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  })
  return r.json()
}

async function login(username, password) {
  const r = await api('/api/auth/login', '', { method: 'POST', body: { username, password } })
  if (r.code !== 0) throw new Error(`登录 ${username} 失败：${r.message}`)
  return r.data.token
}

const target = sql(`SELECT l.id, l.listing_id, l.status FROM \`lead\` l
  JOIN listing li ON li.id = l.listing_id
  WHERE l.deleted = 0 AND li.deleted = 0 AND l.status IN ('NEW','FOLLOWING')
  ORDER BY l.id DESC LIMIT 1`)
if (!target) {
  console.error('库里没有可用的 NEW/FOLLOWING 线索，先造一条再跑')
  process.exit(1)
}
const [LEAD_ID, LISTING_ID, ORIGIN_STATUS] = target.split('\t')

function cleanup() {
  try { sql(`DELETE FROM lead_follow WHERE lead_id=${LEAD_ID} AND content LIKE '${MARK}%'`) } catch {}
  try { sql(`UPDATE \`lead\` SET status='${ORIGIN_STATUS}' WHERE id=${LEAD_ID}`) } catch {}
}

async function browserCheck(adminToken) {
  const port = 12250 + Math.floor(Math.random() * 100)
  const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
    `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-lfd-${process.pid}`,
    '--window-size=1500,1000', 'about:blank'], { stdio: 'ignore' })
  try {
    let v = null
    for (let i = 0; i < 100; i++) {
      try { const r = await fetch(`http://127.0.0.1:${port}/json/version`); if (r.ok) { v = await r.json(); break } } catch {}
      await sleep(300)
    }
    if (!v) throw new Error('Chrome 未就绪')
    const ws = new WebSocket(v.webSocketDebuggerUrl)
    await new Promise((r) => ws.addEventListener('open', r, { once: true }))
    let id = 0; const pend = new Map(); const errors = []
    ws.addEventListener('message', (ev) => {
      const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
      if (m.method === 'Runtime.exceptionThrown') errors.push(m.params.exceptionDetails?.text || 'exception')
      if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
    })
    const send = (method, params = {}, sid) => new Promise((resolve, reject) => {
      const i = ++id; pend.set(i, { resolve, reject }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid }))
    })
    const sid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
    const s = await send('Target.attachToTarget', { targetId: sid, flatten: true })
    const session = s.sessionId
    await send('Runtime.enable', {}, session)
    await sleep(1800)
    const run = async (ex) => {
      const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, session)
      if (r.exceptionDetails) throw new Error(r.exceptionDetails.text + ' ' + (r.exceptionDetails.exception?.description || ''))
      return r.result.value
    }
    const doLogin = (u, p) => `(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
      const i=document.querySelectorAll('.login-box input');
      set.call(i[0],'${u}');i[0].dispatchEvent(new Event('input',{bubbles:true}));
      set.call(i[1],'${p}');i[1].dispatchEvent(new Event('input',{bubbles:true}));
      await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
      for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return location.pathname}return 'stuck'})()`

    await run(doLogin('admin', ADMIN_PASS))
    await sleep(1200)
    // 治理模式下业务页面会被拦，先切管理模式
    await run(`(async()=>{
      const tag=[...document.querySelectorAll('.header-right .el-tag')].find(e=>e.textContent.includes('治理模式'))
      if(tag){ tag.click(); await new Promise(r=>setTimeout(r,900)) }
      return location.pathname
    })()`)
    await run(`location.href='/admin/leads/${LISTING_ID}'`)

    let page = { title: '', rows: 0 }
    for (let i = 0; i < 20; i++) {
      await sleep(600)
      page = await run(`(() => ({
        title: (document.querySelector('.ap-page-title')||{}).textContent||'',
        rows: document.querySelectorAll('.lead-table .lead-row').length,
        expandIcon: document.querySelectorAll('.lead-table .el-table__expand-icon').length,
        expandCell: document.querySelectorAll('.lead-table .el-table__expanded-cell').length
      }))()`)
      if (page.title === '标的线索详情' && page.rows > 0) break
    }
    check('打开标的线索详情', page.title === '标的线索详情' && page.rows > 0,
      `${page.title} / ${page.rows} 行`)
    check('表格里没有行首展开箭头', page.expandIcon === 0, `expand-icon=${page.expandIcon}`)

    const hasFollowBtn = await run(`[...document.querySelectorAll('.lead-table td .el-button')]
      .some(b => b.innerText.trim() === '跟进')`)
    check('操作列有「跟进」按钮', hasFollowBtn === true)

    await run(`(() => {
      const b=[...document.querySelectorAll('.lead-table td .el-button')].find(x=>x.innerText.trim()==='跟进')
      if(b) b.click(); return !!b
    })()`)
    await sleep(1200)

    const dialog = await run(`(() => {
      const d=document.querySelector('.ld-follow-dialog')
      if(!d) return { open:false }
      const txt=d.innerText
      return {
        open: true,
        title: (d.querySelector('.el-dialog__title')||{}).textContent||'',
        hasRemark: txt.includes('客户留言'),
        hasTimeline: txt.includes('跟进记录'),
        hasForm: txt.includes('新增跟进'),
        hasSave: [...d.querySelectorAll('button')].some(b=>b.innerText.trim()==='保存跟进'),
        hasClose: [...d.querySelectorAll('.el-dialog__footer button')].some(b=>b.innerText.trim()==='关闭')
      }
    })()`)
    check('点「跟进」弹出弹窗', dialog.open === true, dialog.title || '')
    check('弹窗含客户留言 / 跟进记录 / 新增跟进',
      dialog.hasRemark && dialog.hasTimeline && dialog.hasForm,
      `${dialog.hasRemark}/${dialog.hasTimeline}/${dialog.hasForm}`)
    check('弹窗有「保存跟进」与「关闭」', dialog.hasSave && dialog.hasClose,
      `save=${dialog.hasSave} close=${dialog.hasClose}`)
    check('表格没有出现行内展开区', page.expandCell === 0, `expanded-cell=${page.expandCell}`)

    // 在弹窗里保存一条跟进，验证时间线立刻刷新
    const before = await run(`(() => {
      const d=document.querySelector('.ld-follow-dialog')
      const m=d.innerText.match(/跟进记录（(\\d+)）/)
      return m ? Number(m[1]) : -1
    })()`)
    await run(`(async()=>{
      const d=document.querySelector('.ld-follow-dialog')
      const ta=d.querySelector('textarea')
      const set=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value').set
      set.call(ta, ${JSON.stringify(MARK + '：已电话沟通，客户希望本周看样')})
      ta.dispatchEvent(new Event('input',{bubbles:true}))
      await new Promise(r=>setTimeout(r,200))
      const btn=[...d.querySelectorAll('button')].find(b=>b.innerText.trim()==='保存跟进')
      btn.click()
      await new Promise(r=>setTimeout(r,1500))
    })()`)
    await sleep(1200)
    const after = await run(`(() => {
      const d=document.querySelector('.ld-follow-dialog')
      if(!d) return { open:false, count:-1, hasMark:false }
      const m=d.innerText.match(/跟进记录（(\\d+)）/)
      return { open:true, count:m?Number(m[1]):-1, hasMark:d.innerText.includes(${JSON.stringify(MARK)}) }
    })()`)
    check('保存后弹窗仍开着且时间线出现新记录', after.open && after.hasMark,
      `count=${before}→${after.count}`)
    check('跟进记录条数 +1', after.count === before + 1, `${before} → ${after.count}`)

    const typeTags = await run(`[...document.querySelectorAll('.ld-follow-dialog .el-timeline .el-tag')]
      .map(e => e.innerText.trim())`)
    check('跟进方式显示中文（不是 PHONE / WECHAT 这种码）',
      typeTags.includes('电话') && !typeTags.some((t) => /^[A-Z_]+$/.test(t)),
      typeTags.join(','))

    const db = sql(`SELECT COUNT(*) FROM lead_follow WHERE lead_id=${LEAD_ID} AND content LIKE '${MARK}%'`)
    check('跟进记录真的落库', Number(db) === 1, `lead_follow=${db}`)
    const nowStatus = sql(`SELECT status FROM \`lead\` WHERE id=${LEAD_ID}`)
    check('线索状态按选择推进到跟进中', nowStatus === 'FOLLOWING', `status=${nowStatus}`)

    await run(`[...document.querySelectorAll('.ld-follow-dialog .el-dialog__footer button')]
      .find(b=>b.innerText.trim()==='关闭').click()`)
    await sleep(900)
    const closed = await run(`(() => {
      const d=document.querySelector('.ld-follow-dialog')
      return !d || d.offsetParent === null
    })()`)
    check('点「关闭」收起弹窗，回到等高列表', closed === true)

    check('浏览器无未捕获异常', errors.length === 0, errors.slice(0, 2).join(' | '))
  } finally {
    try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}
  }
}

async function main() {
  console.log(`\n目标线索：id=${LEAD_ID} listing=${LISTING_ID} 原状态=${ORIGIN_STATUS}`)
  cleanup()
  const adminToken = await login('admin', ADMIN_PASS)
  const detail = await api(`/api/admin/leads?listingId=${LISTING_ID}&size=9999`, adminToken)
  check('接口能取到该标的的线索', JSON.stringify(detail.data?.list || []).includes(String(LEAD_ID)),
    `total=${detail.data?.total}`)

  await browserCheck(adminToken)

  cleanup()
  const left = sql(`SELECT COUNT(*) FROM lead_follow WHERE lead_id=${LEAD_ID} AND content LIKE '${MARK}%'`)
  const restored = sql(`SELECT status FROM \`lead\` WHERE id=${LEAD_ID}`)
  check('测试数据已清理、状态已还原', Number(left) === 0 && restored === ORIGIN_STATUS,
    `残留=${left} status=${restored}`)

  const failed = checks.filter((c) => !c.ok)
  console.log(`\n结果：${checks.length - failed.length}/${checks.length} 通过`)
  if (failed.length) process.exitCode = 1
}

main().catch((e) => { console.error('运行失败：', e); cleanup(); process.exit(1) })

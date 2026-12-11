// 临时诊断：停用 USER_PROFILE 后访问 /my/profile，看是否被守卫拦住（跑完即删）
import { spawn, execSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'

const WEB = 'http://127.0.0.1:5173'
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const port = 14390 + Math.floor(Math.random() * 30)
const chrome = spawn(CHROME, ['--headless=new', '--disable-gpu', '--no-first-run',
  `--remote-debugging-port=${port}`, `--user-data-dir=${process.env.TEMP}\\chrome-bug-${process.pid}`,
  '--window-size=1400,1000', 'about:blank'], { stdio: 'ignore' })
let v = null
for (let i = 0; i < 100; i++) { try { const r = await fetch(`http://127.0.0.1:${port}/json/version`); if (r.ok) { v = await r.json(); break } } catch {} await sleep(300) }
const ws = new WebSocket(v.webSocketDebuggerUrl); await new Promise((r) => ws.addEventListener('open', r, { once: true }))
let id = 0; const pend = new Map()
ws.addEventListener('message', (ev) => {
  const m = JSON.parse(typeof ev.data === 'string' ? ev.data : ev.data.toString())
  if (m.id && pend.has(m.id)) { const p = pend.get(m.id); pend.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result) }
})
const send = (method, params = {}, sid) => new Promise((res, rej) => { const i = ++id; pend.set(i, { resolve: res, reject: rej }); ws.send(JSON.stringify({ id: i, method, params, sessionId: sid })) })
const tid = (await send('Target.createTarget', { url: `${WEB}/login` })).targetId
const s = await send('Target.attachToTarget', { targetId: tid, flatten: true }); const session = s.sessionId
await send('Runtime.enable', {}, session); await sleep(2500)
const run = async (ex) => {
  const r = await send('Runtime.evaluate', { expression: ex, awaitPromise: true, returnByValue: true }, session)
  if (r.exceptionDetails) throw new Error(r.exceptionDetails.text)
  return r.result.value
}

// 用个人账号登录（密码已在上一步改成 Admin2026!x）
await run(`(async()=>{const set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;
 const i=document.querySelectorAll('.login-box input');
 set.call(i[0],'bug_p');i[0].dispatchEvent(new Event('input',{bubbles:true}));
 set.call(i[1],'Admin2026!x');i[1].dispatchEvent(new Event('input',{bubbles:true}));
 await new Promise(r=>setTimeout(r,300));document.querySelector('.login-box .submit').click();
 for(let k=0;k<40;k++){await new Promise(r=>setTimeout(r,300));if(!location.pathname.startsWith('/login'))return 1}return 0})()`)
await sleep(1500)
console.log('登录后路径:', await run(`location.pathname`))
await run(`location.href='/my/profile'`)
await sleep(2600)
console.log('访问 /my/profile 后路径:', await run(`location.pathname`))
console.log('页面可见按钮:', await run(`[...document.querySelectorAll('button')].map(b=>b.innerText.trim()).filter(Boolean).slice(0,8).join(' | ')`))
// 测试页面上直接改密能不能成功
await run(`location.href='/my/messages'`)
await sleep(1200)
try { execSync(`taskkill /F /T /PID ${chrome.pid}`, { stdio: 'ignore' }) } catch {}

#!/usr/bin/env node
/**
 * E2E 统一入口：把 scripts/ 下的无头浏览器脚本收成一次可重复执行的回归。
 *
 * 为什么需要它：这些脚本是十几轮迭代里逐个加出来的，命名、登录方式、前置条件都不一样，
 * 谁也不敢一次全跑——结果就是"只有最近改的那套被验证过"。这里统一预检、超时、汇总，
 * 让"跑一遍全量"变成一条命令。
 *
 * v5.104 起只剩一种运行方式：
 *   · 全部走真实后端 —— 前端 mock 层、演示登录页（__demo-login）、VITE_USE_MOCK 开关都已删除，
 *     脚本不再有 live/demo 之分，也不再有"临时移走 frontend/.env.local 转演示模式"这一步。
 *   · 若 scripts/ 下又冒出依赖演示数据的脚本（含 mock-token / __demo-login / @e2e-mode demo），
 *     调度器会显式点名拒绝运行 —— 让它跑只会得一堆 401，还把 live 回归拖红，看不出真因。
 *
 * 用法：
 *   node scripts/e2e.mjs                    # 跑全部
 *   node scripts/e2e.mjs --only=p0p1         # 只跑文件名包含 p0p1 的
 *   node scripts/e2e.mjs --list              # 只看清单
 *   node scripts/e2e.mjs --retry=1           # 失败重试一次（UI 脚本偶发抖动时用，默认不重试）
 *   node scripts/e2e.mjs --timeout=600       # 单套超时秒数（默认 300）
 *   node scripts/e2e.mjs --base=http://127.0.0.1:4173   # 换了端口或对着构建产物跑
 */
import { spawn, execSync } from 'node:child_process'
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(HERE, '..')
const LOG_DIR = join(ROOT, '.workbuddy', 'logs')

const args = process.argv.slice(2)
const opt = (name, fallback) => {
  const hit = args.find((a) => a.startsWith(`--${name}=`))
  return hit ? hit.slice(name.length + 3) : fallback
}
const flag = (name) => args.includes(`--${name}`)

const BASE = opt('base', 'http://127.0.0.1:5173')
const ONLY = opt('only', '')
const RETRY = Number(opt('retry', '0'))
const TIMEOUT_MS = Number(opt('timeout', '300')) * 1000

const COLOR = process.stdout.isTTY && !process.env.NO_COLOR
const c = (code, text) => (COLOR ? `\u001b[${code}m${text}\u001b[0m` : text)
const gray = (t) => c('90', t)
const green = (t) => c('32', t)
const red = (t) => c('31', t)
const yellow = (t) => c('33', t)
const bold = (t) => c('1', t)

/**
 * 历史遗迹判定：mock 层与演示登录页已删除，这类脚本跑起来必然全挂。
 * 与其让它把 live 回归拖红、还要人去猜"是不是又回归了"，不如在这里拦下点名。
 */
function isLegacyDemo(file) {
  const text = readFileSync(file, 'utf8')
  if (/^\s*\/\/\s*@e2e-mode\s+demo/m.test(text)) return true
  return /mock-token|__demo-login/.test(text)
}

function discover() {
  return readdirSync(HERE)
    .filter((f) => /^test-.*\.mjs$/.test(f))
    .sort()
    .map((f) => {
      const path = join(HERE, f)
      return { name: f.replace(/\.mjs$/, ''), file: path, legacy: isLegacyDemo(path) }
    })
}

async function reachable(url) {
  try {
    const r = await fetch(url, { signal: AbortSignal.timeout(4000) })
    return r.status
  } catch {
    return 0
  }
}

async function preflight() {
  const page = await reachable(BASE)
  const api = await reachable(`${BASE}/api/regions/tree`)
  if (page !== 200) {
    console.error(red(`前端不可达：${BASE}（先 npm run dev）`))
    return false
  }
  if (api !== 200) {
    console.warn(yellow(`后端接口异常：${BASE}/api/regions/tree → ${api}（后端没起或代理不通，脚本会全挂）`))
  }
  return true
}

/** 单脚本执行；返回 { code, output, duration } */
function runScript(item) {
  return new Promise((resolveRun) => {
    const started = Date.now()
    const child = spawn(process.execPath, [item.file], {
      cwd: ROOT,
      env: { ...process.env, BASE_URL: BASE, E2E: '1' },
      stdio: ['ignore', 'pipe', 'pipe']
    })
    let output = ''
    let timer = setTimeout(() => {
      output += `\n[e2e] 超时 ${TIMEOUT_MS / 1000}s，已终止\n`
      child.kill('SIGKILL')
    }, TIMEOUT_MS)
    const collect = (chunk) => {
      const text = chunk.toString()
      output += text
      // 透传但加缩进，便于看是哪套脚本的输出
      for (const line of text.split(/\r?\n/)) {
        if (line.trim()) process.stdout.write(gray('    │ ') + line + '\n')
      }
    }
    child.stdout.on('data', collect)
    child.stderr.on('data', collect)
    child.on('close', (code) => {
      clearTimeout(timer)
      timer = null
      resolveRun({ code: code ?? 1, output, duration: Date.now() - started })
    })
  })
}

/** 解析脚本自报的 "结果：x/y 通过"（没有就只看退出码） */
function parseResult(output) {
  // 各脚本汇总格式不完全一样：新脚本写「结果：11/11 通过」，早期脚本写「通过 10/10」
  const m = [...output.matchAll(/(?:结果：|通过)\s*(\d+)\s*\/\s*(\d+)/g)].pop()
  if (!m) return null
  return { passed: Number(m[1]), total: Number(m[2]) }
}

function writeReport(results, startedAt) {
  if (!existsSync(LOG_DIR)) mkdirSync(LOG_DIR, { recursive: true })
  const stamp = startedAt.toISOString().replace(/[:.]/g, '-')
  const file = join(LOG_DIR, `e2e-${stamp}.md`)
  const lines = [
    `# E2E 回归报告 ${startedAt.toLocaleString('zh-CN')}`,
    '',
    `- 前端：${BASE}`,
    `- 脚本：${results.length} 套（通过 ${results.filter((r) => r.ok).length}）`,
    '',
    '| 脚本 | 断言 | 耗时 | 结果 |',
    '|---|---|---|---|'
  ]
  for (const r of results) {
    const assertions = r.parsed ? `${r.parsed.passed}/${r.parsed.total}` : '—'
    lines.push(`| ${r.name} | ${assertions} | ${(r.duration / 1000).toFixed(1)}s | ${r.ok ? '✅' : '❌'} |`)
  }
  const failed = results.filter((r) => !r.ok)
  if (failed.length) {
    lines.push('', '## 失败输出', '')
    for (const r of failed) {
      lines.push(`### ${r.name}`, '', '```', r.output.trim().slice(-3000), '```', '')
    }
  }
  writeFileSync(file, lines.join('\n'), 'utf8')
  return file
}

async function main() {
  const all = discover()
  const legacy = all.filter((s) => s.legacy)

  if (flag('list')) {
    for (const s of all) {
      console.log(s.legacy ? yellow(`[待删] ${s.name}`) : `${green('[live]')} ${s.name}`)
    }
    console.log(`\n共 ${all.length} 套${legacy.length ? `（其中 ${legacy.length} 套依赖已删除的演示数据）` : ''}`)
    if (legacy.length) {
      console.log(yellow(`\n这些脚本引用了已删除的 mock 层/演示登录页，请直接删掉：\n  ${legacy.map((s) => s.name).join('\n  ')}`))
    }
    return
  }

  const selected = all.filter((s) => !s.legacy && (!ONLY || s.name.includes(ONLY)))

  if (!selected.length) {
    console.error(red(`没有可跑的脚本${ONLY ? `（only=${ONLY}）` : ''}`))
    process.exitCode = 1
    return
  }

  if (!(await preflight())) {
    process.exitCode = 1
    return
  }

  if (legacy.length) {
    console.warn(yellow(`已跳过 ${legacy.length} 套依赖演示数据的脚本：${legacy.map((s) => s.name).join('、')}`))
  }

  const startedAt = new Date()
  const results = []
  console.log(bold(`\nE2E：${selected.length} 套脚本，单套超时 ${TIMEOUT_MS / 1000}s\n`))

  for (const [index, item] of selected.entries()) {
    const seq = `[${index + 1}/${selected.length}]`
    console.log(bold(`${seq} ${item.name} `))
    let attempt = 0
    let run
    do {
      attempt++
      run = await runScript(item)
      const parsed = parseResult(run.output)
      const ok = run.code === 0 && (!parsed || parsed.passed === parsed.total)
      run.parsed = parsed
      run.ok = ok
      if (!ok && attempt <= RETRY) {
        console.log(yellow(`    ↻ 失败，重试（${attempt}/${RETRY}）`))
      }
      if (ok || attempt > RETRY) break
    } while (true)
    results.push({ ...item, ...run })
    const size = run.parsed ? `${run.parsed.passed}/${run.parsed.total}` : '—'
    console.log(`    ${run.ok ? green('✓ 通过') : red('✗ 失败')} ${gray(`${size} 断言 · ${(run.duration / 1000).toFixed(1)}s`)}\n`)
  }

  const failed = results.filter((r) => !r.ok)
  console.log(bold('——— 汇总 ———'))
  for (const r of results) {
    const size = r.parsed ? `${r.parsed.passed}/${r.parsed.total}` : '—'
    console.log(`${r.ok ? green('✓') : red('✗')} ${r.name.padEnd(26)} ${gray(size.padEnd(8))} ${(r.duration / 1000).toFixed(1)}s`)
  }
  const totalAssertions = results.reduce((sum, r) => sum + (r.parsed?.total ?? 0), 0)
  const passedAssertions = results.reduce((sum, r) => sum + (r.parsed?.passed ?? 0), 0)
  console.log(
    `\n${failed.length ? red(`${failed.length} 套失败`) : green('全部通过')}｜` +
    `${results.length - failed.length}/${results.length} 套｜断言 ${passedAssertions}/${totalAssertions}`
  )
  cleanupDbOrphans()
  const report = writeReport(results, startedAt)
  console.log(gray(`报告：${report}`))
  if (failed.length) process.exitCode = 1
}

/**
 * 全量跑完的库兜底清理。
 *
 * 各套脚本会造临时账号：有的只调 API「删除」，而管理员删除是**逻辑删除**（保留审计行、用户名仍占用）；
 * 有的删了账号却漏删其 MFA 恢复码 / 信任设备 / 会话。结果就是每跑一轮多几行脏数据，长期积累。
 * 这里统一清掉「指向已不存在账号」的记录——只删孤儿，不碰任何现存账号。
 */
function cleanupDbOrphans() {
  const MYSQL = 'mysql -uroot --default-character-set=utf8mb4 asset_platform -N -B -e'
  const stmts = [
    'DELETE FROM sys_mfa_recovery_code WHERE account_id NOT IN (SELECT id FROM sys_user)',
    'DELETE FROM sys_mfa_trusted_device WHERE account_id NOT IN (SELECT id FROM sys_user)',
    'DELETE FROM sys_admin_session WHERE account_id NOT IN (SELECT id FROM sys_user)'
  ]
  for (const s of stmts) {
    try { execSync(`${MYSQL} ${JSON.stringify(s)}`, { stdio: 'ignore' }) } catch {}
  }
}

main()

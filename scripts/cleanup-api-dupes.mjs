/**
 * 清理 src/api/index.ts 中重复的旧注册代码块（已被新版企业注册实现取代）
 * 用法：node scripts/cleanup-api-dupes.mjs
 */
import { readFileSync, writeFileSync } from 'node:fs'

const FILE = 'G:/资产管理网/frontend/src/api/index.ts'
const lines = readFileSync(FILE, 'utf8').split('\n')

// 定位旧块：从「// 注册（对应 POST /api/auth/register）」的注释分隔行开始
// 到下一个「// 二、前台接口」的分隔块之前结束
let start = -1
let end = -1
for (let i = 0; i < lines.length; i++) {
  if (lines[i].includes('注册（对应 POST /api/auth/register）')) {
    // 往上找到该注释上方的分隔线起点
    start = i - 1
    while (start > 0 && lines[start].startsWith('// ---')) start--
    break
  }
}
for (let i = start + 1; i < lines.length; i++) {
  if (lines[i].includes('二、前台接口')) {
    end = i - 1
    while (end > 0 && lines[end].startsWith('// ---') === false && lines[end].trim() === '') end--
    // 定位到分隔线块的第一行
    let k = i - 1
    while (k > 0 && (lines[k].startsWith('// ---') || lines[k].startsWith('//  ') || lines[k].trim() === '')) k--
    end = k + 1
    break
  }
}

if (start < 0 || end < 0 || end <= start) {
  console.error(`定位失败 start=${start} end=${end}`)
  process.exit(1)
}

console.log('将删除的行范围:', start + 1, '~', end)
console.log('首行:', JSON.stringify(lines[start]))
console.log('末行:', JSON.stringify(lines[end - 1]))
console.log('保留的下一行:', JSON.stringify(lines[end]), JSON.stringify(lines[end + 1]))

const kept = [...lines.slice(0, start), ...lines.slice(end)]
writeFileSync(FILE, kept.join('\n'), 'utf8')
console.log(`已删除 ${end - start} 行，剩余 ${kept.length} 行`)

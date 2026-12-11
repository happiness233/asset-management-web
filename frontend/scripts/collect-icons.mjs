import fs from 'node:fs'
import path from 'node:path'
import * as icons from '@element-plus/icons-vue'

const names = Object.keys(icons)
const files = []
const walk = (dir) => {
  for (const entry of fs.readdirSync(dir)) {
    const p = path.join(dir, entry)
    if (fs.statSync(p).isDirectory()) walk(p)
    else if (/\.(vue|ts)$/.test(entry)) files.push(p)
  }
}
walk('src')

const used = new Set()
for (const file of files) {
  const text = fs.readFileSync(file, 'utf8')
  for (const name of names) {
    if (new RegExp('<' + name + '[\\s/>]').test(text)) used.add(name)
  }
  for (const m of text.matchAll(/icon:\s*'([A-Za-z]+)'/g)) if (names.includes(m[1])) used.add(m[1])
  for (const m of text.matchAll(/:is="'([A-Za-z]+)'"/g)) if (names.includes(m[1])) used.add(m[1])
}

console.log('icons in package:', names.length)
console.log('used (' + used.size + '):', [...used].sort().join(' '))
fs.writeFileSync(process.env.TEMP + '/used-icons.json', JSON.stringify([...used].sort(), null, 2))

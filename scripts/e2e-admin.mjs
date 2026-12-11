/**
 * E2E 管理员凭据。
 *
 * 为什么单独放这里：系统管理员密码不能写进公开仓库（项目已推 GitHub），
 * 但 19 套脚本几乎都要用系统管理员登录。所以：
 *   1. 优先读环境变量 `E2E_ADMIN_USER` / `E2E_ADMIN_PASS`；
 *   2. 其次读同目录下 `e2e-secrets.json`（**已 gitignore，只在本地存在**）；
 *   3. 都没有才回退到历史默认 `admin / admin`（新克隆的仓库若未改密码可直接跑）。
 *
 * 本机初始化：在同目录建 `e2e-secrets.json`：
 *   { "adminUser": "admin", "adminPass": "你的密码" }
 */
import { readFileSync } from 'node:fs'

let secrets = {}
try {
  secrets = JSON.parse(readFileSync(new URL('./e2e-secrets.json', import.meta.url), 'utf8'))
} catch {
  // 文件不存在或格式错误都按空处理，走环境变量 / 默认值
}

export const ADMIN_USER = process.env.E2E_ADMIN_USER || secrets.adminUser || 'admin'
export const ADMIN_PASS = process.env.E2E_ADMIN_PASS || secrets.adminPass || 'admin'

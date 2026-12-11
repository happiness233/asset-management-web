# E2E 回归入口（scripts/e2e.mjs）

把 `scripts/` 下的无头浏览器脚本收成一次可重复执行的回归。以前它们是十几轮迭代里逐个加的，
命名、登录方式、前置条件都不一样，没人敢一次全跑——结果只有"最近改的那套"被验证过。

## 用法

```bash
cd frontend
npm run e2e            # 跑全部（走真实后端，需要 .env.local 指向 8081）
npm run e2e:list       # 只列清单

# 更细的控制
node ../scripts/e2e.mjs --only=p0p1           # 只跑文件名含 p0p1 的
node ../scripts/e2e.mjs --retry=1             # 失败重试一次（UI 抖动时用，默认不重试）
node ../scripts/e2e.mjs --timeout=240         # 单套超时（秒），默认 300
node ../scripts/e2e.mjs --base=http://127.0.0.1:4173   # 对着构建产物跑（先 npm run preview）
```

前置：前端 dev server（`npm run dev`）必须已经起来，后端 8081 也要在跑。
脚本会先探测 `GET /api/regions/tree`，后端不通会明确告警，而不是让所有套件红得莫名其妙。

## 只有一种模式（v5.104 起）

前端 mock 层、演示登录页（`__demo-login.html`）、`VITE_USE_MOCK` 开关都已删除，脚本不再有
live / demo 之分，也不再需要"跑前临时移走 `.env.local` 转演示模式"那一步——演示模式本身已经不存在了。

为了不让死脚本混进回归，调度器会扫描每个文件：命中 `// @e2e-mode demo`、`mock-token` 或
`__demo-login` 的，判为"依赖已删除的演示数据"，`--list` 里标 `[待删]`，实际运行时**跳过并点名警告**。
这类脚本跑起来只会得一堆 401，把 live 回归拖红，看不出真因。遇到就直接删掉。

## 输出

- 控制台：逐套透传脚本输出（带 `│` 前缀）+ 结尾汇总表；
- 报告：`.workbuddy/logs/e2e-<时间戳>.md`，含每套的断言数、耗时、失败脚本的最后 3000 字输出。

## 当前基线（2026-11-21，v5.104）

| 结果 | 说明 |
|---|---|
| **18/19 套、336/336 断言**（上一轮全量实测） | 删除前端 mock 层后的 live 回归；主 chunk gzip 从 191.85KB 降到 135.85KB |
| 找回密码套已补跑通过 | 忘记密码页在 v5.100 改成双 Tab（手机验证码 / 人工核实），旧脚本按"三个步骤 Tab"写必然失败。已重写并单独复跑 **20/20 断言通过**：两 Tab 结构、短信 Tab 状态标签、未接入时默认落人工、人工核实三步骤，以及"提交 → 查询 → 后台出码 → 前台改密 → 新密码可登录"全链路。至此 19 套都有绿的结果，但**未在同一轮里一次性全量跑过** |

19 套清单：`test-audit-coverage`、`test-cs-ticket`、`test-feature-lock`、`test-feature-switch`、
`test-feature-zone`、`test-file-p2`、`test-frontend-split`、`test-lead-follow-dialog`、
`test-listing-owner`、`test-log-purge`、`test-mfa-qr`、`test-mfa-recovery`、`test-mfa-trusted-device`、
`test-nav`、`test-p0p1`、`test-password-reset`、`test-password-reset-ui`、`test-quick-message`、
`test-trusted-device-ui`。

准入门槛：全量 e2e 绿 + `npx vue-tsc --noEmit --noUnusedLocals` 0 error + `mvn package` 通过。

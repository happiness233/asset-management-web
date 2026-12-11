# 资产处置平台 · 前端（asset-platform-frontend）

> Vue 3 + TypeScript + Vite 5 + Element Plus
> 一个工程、两个路由区：前台（`/`）与运营后台（`/admin`）

---

## 一、环境要求

| 组件 | 版本 | 说明 |
|---|---|---|
| Node.js | v24.21.0 | 由 DSH 运行时提供，**未加入 PATH** |
| pnpm | 11.7.0 | 同上 |

命令写法（本机专用）：

```powershell
$node = "C:\Users\yl\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin\node.exe"
$pnpm = "C:\Users\yl\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\pnpm\bin\pnpm.mjs"

cd G:\资产管理网\frontend
& $node $pnpm install
& $node $pnpm dev
```

> 若把 Node 加入 PATH 后，可直接用 `pnpm install` / `pnpm dev`。
> 注意：部分依赖的 postinstall 脚本会调用 `node` 命令，
> 因此安装时**最好先把 Node 目录加入 PATH**：
> ```powershell
> $env:PATH = "C:\Users\yl\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin;$env:PATH"
> ```

---

## 二、常用命令

| 命令 | 作用 |
|---|---|
| `pnpm dev` | 启动开发服务器 http://127.0.0.1:5173 |
| `pnpm build` | 类型检查 + 生产构建，产物在 `dist/` |
| `pnpm build:only` | 跳过类型检查直接构建 |
| `pnpm type-check` | 仅执行 `vue-tsc` 类型检查 |
| `pnpm preview` | 预览生产构建结果 |

---

## 三、开发约定

### 接口调用
- 统一通过 `src/utils/request.ts`（Axios 封装）
- 自动注入 JWT（localStorage key：`asset_platform_token`）
- 统一处理后端响应体 `{ code, message, data }`，`code !== 0` 自动弹错
- `401` 自动清 token 并跳登录页

### 接口地址
- 开发期：`/api/**` 由 Vite 代理到 `http://127.0.0.1:8080`，**不要写死完整域名**
- 生产期：Nginx 同域反向代理 `/api`

### 组件与 API 自动引入
`unplugin-auto-import` + `unplugin-vue-components` 已配置，
`ref`、`computed`、`useRouter`、`ElButton` 等**无需手工 import**。
类型声明自动生成在 `src/types/auto-imports.d.ts`、`src/types/components.d.ts`。

### 样式约定
全局变量定义在 `src/styles/index.css`：
- 主色 `--ap-primary`（深蓝，商务风）
- 三类业务标识色：`--ap-sale`（出售/蓝）、`--ap-invest`（招商/绿）、`--ap-foreclosure`（法拍/红）
- 通用类：`.ap-container`、`.ap-card`、`.ap-page-title`、`.ap-tag--sale|invest|foreclosure`
- 组件内样式一律使用 `<style scoped>`

---

## 四、目录结构

```
frontend/
├─ index.html
├─ package.json / tsconfig.json / vite.config.ts
├─ pnpm-workspace.yaml        # pnpm 配置（放行 esbuild 构建脚本）
├─ .npmrc                     # 包源镜像与超时
└─ src/
   ├─ main.ts                 # 入口：Pinia / Router / Element Plus(zh-cn)
   ├─ App.vue
   ├─ api/                    # 接口封装（按模块拆分）
   ├─ layouts/                # PortalLayout（前台） / AdminLayout（后台）
   ├─ router/                 # 路由 + 登录守卫
   ├─ stores/                 # Pinia（S7 补充用户状态）
   ├─ styles/                 # 全局样式与主题变量
   ├─ types/                  # 类型定义 + 自动生成的声明文件
   ├─ utils/request.ts        # Axios 封装
   └─ views/
      ├─ portal/              # 前台页面（首页 / 资产大厅 / 详情 / 我的意向）
      ├─ admin/               # 后台页面（工作台 / 资产 / 发布 / 线索 / 字典）
      └─ NotFoundView.vue
```

---

## 五、当前进度

- ✅ **S1**：工程脚手架、请求封装、路由与守卫、前后台两套布局
- ✅ **S9′ 演示版**：全部前台与后台页面（mock 数据），含注册页与图形验证码
  - 前台：首页、资产大厅、资产详情（出售/招商/法拍三形态）、法拍专区、登录、**注册**、我的意向
  - 后台：工作台、资产与发布管理、线索管理
- ⏳ **S7~S9**：把上述页面从 mock 切换到真实接口（页面无需重写，只改 `src/api/index.ts`）

> 注册流程有自动化端到端测试：`node ../scripts/test-register.mjs`（使用 Chrome CDP，零第三方依赖）。
> 演示辅助页 `/__demo-login.html?to=/admin/dashboard` 可预置登录态，接入后端后可删除。

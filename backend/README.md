# 资产处置平台 · 后端（asset-platform-backend）

> Spring Boot 3.2.4 + Java 17 + MyBatis-Plus + MySQL 8.4
> 业务范围：资产**出售**、**招商**、**司法拍卖**

---

## 一、环境要求

| 组件 | 版本 | 本机状态 |
|---|---|---|
| JDK | 17 | ✅ Oracle JDK 17.0.12 |
| MySQL | 8.x | ✅ 8.4.11（服务名 `MySQL84`，root 空密码） |
| IntelliJ IDEA | 2023+ | ✅ 2026.1.3 |
| Maven | 3.9.x | ⚠️ 未加入 PATH，见下方说明 |

### Maven 说明（重要）

本机 `mvn` 未加入 PATH，有两种用法，任选其一：

**方式 A：IDEA 内置 Maven（推荐，日常开发用这个）**
`Settings → Build, Execution, Deployment → Build Tools → Maven` → `Maven home` 选 `Bundled (Maven 3)`，`User settings file` 选 `G:\资产管理网\.mvn\settings.xml`。

**方式 B：命令行调用已解压的 Maven 3.9.9**

```powershell
$mvn = "C:\Users\yl\.m2\wrapper\dists\apache-maven-3.9.9-bin\4nf9hui3q3djbarqar9g711ggc\apache-maven-3.9.9\bin\mvn.cmd"
# 离线构建（本机已缓存全部依赖，速度快且不依赖网络）
& $mvn -s G:\资产管理网\.mvn\settings.xml -o clean package
# 需要引入新依赖时，去掉 -o 跑一次联网解析
```

> 若要把 Maven 加入 PATH：
> `setx PATH "$env:PATH;C:\Users\yl\.m2\wrapper\dists\apache-maven-3.9.9-bin\4nf9hui3q3djbarqar9g711ggc\apache-maven-3.9.9\bin"`

---

## 二、启动步骤

### 1. 初始化数据库

数据库 `asset_platform` 会在首次连接时自动创建（JDBC 参数 `createDatabaseIfNotExist=true`），但**表结构需要手工执行一次**：

**IDEA 操作**：`View → Tool Windows → Database` → `+` → `Data Source → MySQL`
- Host `localhost`，Port `3306`，User `root`，Password 留空
- 连接成功后，右键该连接 → `Run SQL Script...` → 选择
  `src/main/resources/db/schema.sql`（**37 张表，幂等可重复执行**）

> ⚠️ **不要执行 `db/demo/` 下的脚本**。`data.sql` / `region-seed.sql` 是演示种子，
> 会写入示例账号、示例资产与 3351 条区划，**仅供本地演示与自动化测试**。
> 当前本地库保留系统管理员账号（密码存 BCrypt 哈希，**不对外提供**）与**只读**演示账号 `demo_viewer`，业务数据须由真实流程产生。
> 正式环境需要的是国标全量行政区划（见 `docs/04-本地运行与部署.md`）。

**命令行方式**（⚠️ 必须用文件重定向；PowerShell 管道会按 GBK 转码导致中文乱码）：

```bash
MYSQL="/c/Program Files/MySQL/MySQL Server 8.4/bin/mysql.exe"
cd "g:/资产管理网"
"$MYSQL" -h 127.0.0.1 -u root --default-character-set=utf8mb4 < backend/src/main/resources/db/schema.sql
```

连接参数、备份与排错见 `docs/04 §五`。

#### 1.1 库账号与最小权限（v5.69，生产必做）

应用默认用 `root` 连库（本地方便），**生产必须换成应用专用账号**——尤其审计表
（`sys_operation_log` / `sys_user_login_log`）只应允许追加与读取，否则出事时
"账本"和"被审计的应用"在同一把钥匙下，追溯就没有约束力。

```bash
# 建账号 + 授最小权限（可重复执行；先跑完 schema.sql）
"$MYSQL" -h 127.0.0.1 -u root --default-character-set=utf8mb4 < backend/src/main/resources/db/grants.sql
```

| 账号 | 用途 | 权限 |
|---|---|---|
| `asset_app` | 应用运行 | 业务表 `SELECT/INSERT/UPDATE/DELETE`；审计表**只 `SELECT/INSERT`**，无 DDL |
| `asset_auditor` | 合规查审计 | 四张审计相关表的 `SELECT`，不能写 |
| `asset_migrator` | 建表/改表/重跑授权 | 整库 `ALL`（只在发布时人工用） |

启动时用环境变量切过去：

```bash
DB_USER=asset_app DB_PASSWORD=<随机值> java -jar target/asset-platform-backend.jar
```

**两点注意**：
1. MySQL 不支持"库级授权 + 表级收回"（REVOKE 只能收回同层级显式授予的权限），所以脚本用存储过程逐表 `GRANT`，跳过两张审计表。
2. **新增表后要重跑 `grants.sql`**，否则应用账号对新表没有权限（表现为启动正常、用到就 `1142 command denied`）。

已实测：用 `asset_app` 启动后登录、日志分页、审计写入、文件上传、素材审计等全链路正常；
`UPDATE/DELETE sys_operation_log` 返回 `ERROR 1142`，`CREATE TABLE` 同样被拒。

### 2. 启动后端

- **IDEA**：打开 `G://资产管理网//backend` 目录 → 运行 `AssetPlatformApplication`
- **命令行**：`& $mvn -s G://资产管理网//.mvn//settings.xml -o spring-boot:run`
- **双击脚本**：`启动后端.cmd`（默认端口 8081，见下方端口说明）

启动成功后访问：
- 健康检查：http://localhost:8081/api/health
- 接口文档：http://localhost:8081/swagger-ui.html

> **端口**：本机 `8080` 被 Steam 占用，`启动后端.cmd` 里 `set "PORT=8081"`；
> 命令行请加 `--server.port=8081`。前端 `frontend/.env.local` 的 `VITE_PROXY_TARGET` 需指向同一端口。

### 3. 当前账号

库里只有一个系统管理员账号，密码以 BCrypt 哈希存储，登录后进入「账号治理」页：

| 用户名 | 密码 | 角色 |
|---|---|---|
| `admin` | `admin` | 系统管理员（`admin_role=SYSTEM`） |

> 其余账号走 `/register` 自助注册（个人直接注册；企业需要有效邀请码）。
> `db/demo/data.sql` 里的种子账号只用于本地演示，与真实流程产生的数据不要混用。

### 4. 已实现的接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/health` | 健康检查（公开） |
| POST | `/api/auth/login` | 登录，返回 `{token, user}`（公开） |
| POST | `/api/auth/register` | 注册（个人 / 企业凭邀请码），成功即返回 `{token, user}`（公开） |
| GET | `/api/auth/captcha` | 图形验证码，返回 `{id, image, expireSeconds}`（公开，**答案只在服务端**） |
| POST | `/api/auth/captcha/verify` | 校验图形验证码，只校验不销毁（公开） |
| GET | `/api/auth/username-available?username=` | 用户名是否可用（公开） |
| GET | `/api/auth/phone-available?phone=` | 手机号是否可用（公开） |
| GET | `/api/auth/invite-code?code=` | 企业邀请码是否可用（公开） |
| GET | `/api/auth/me` | 当前登录用户（需 `Authorization: Bearer <token>`） |
| POST | `/api/auth/logout` | 退出（无状态 JWT，服务端不销毁会话） |
| GET | `/api/admin/accounts` | 管理员列表（需 ADMIN 角色 + 「管理员治理」权限） |
| POST | `/api/admin/accounts` | 新增管理员 |
| PUT | `/api/admin/accounts/{id}` | 修改管理员（部分更新） |
| PATCH | `/api/admin/accounts/{id}/status` | 停用 / 启用，body `{enabled}` |
| GET | `/api/admin/accounts/force-disable-quota` | 我的强制停用额度（`limit=-1` 表示系统管理员不受限） |
| POST | `/api/admin/accounts/{id}/force-disable` | 强制停用（**仅 SUPER**；占用当日额度、免复核、写 `FORCE_DISABLE_ADMIN`） |
| POST | `/api/admin/accounts/{id}/reset-password` | 重置密码 |
| DELETE | `/api/admin/accounts/{id}` | 删除（逻辑删除，日志保留） |
| GET | `/api/portal/listings` | 资产大厅列表（公开，支持发布形式/分类/三级地区/关键词/价格/排序/分页） |
| GET | `/api/portal/listings/{id}` | 资产详情（公开，未发布状态一律 404，浏览量自增） |
| GET | `/api/portal/listings/{id}/related` | 相关推荐（公开，同发布形式 + 同类或同地区） |
| POST | `/api/portal/leads` | 提交意向（需登录；同账号同标的 24h 内仅一次；法拍需走报名） |
| GET | `/api/portal/my/leads` | 我的意向 |
| GET | `/api/portal/my/leads/{listingId}` | 我对某个标的的意向 |
| GET | `/api/admin/lead-groups` | 标的线索聚合（分页单位是标的，卡片显示各状态计数） |
| GET | `/api/admin/lead-groups/{listingId}` | 单个标的的线索聚合 |
| GET | `/api/admin/lead-stats` | 线索统计（顶部数字条） |
| GET | `/api/admin/leads` | 线索列表（带 `listingId` 返回该标的全部，否则筛选分页；手机号脱敏） |
| GET | `/api/admin/leads/{id}` | 线索详情（完整手机号） |
| PUT | `/api/admin/leads/{id}/status` | 变更状态（仅 `FOLLOWING`/`VALID`/`INVALID`） |
| POST | `/api/admin/leads/{id}/follow` | 追加跟进记录 |
| PUT | `/api/admin/leads/{id}/deal` | 标记成交（发布置 `DEALT`，同标的其他线索置 `CLOSED`） |
| DELETE | `/api/admin/leads/{id}` | 删除线索（逻辑删除） |
| POST | `/api/admin/leads/batch-delete` | 批量删除 |
| GET | `/api/portal/my/certification` | 我的认证状态（身份证只返回脱敏值） |
| POST | `/api/portal/my/certification/identity` | 提交个人实名（姓名 + 身份证号 + 两张证件照，AES 加密落库） |
| GET | `/api/portal/my/certification/identity/id-card-available` | 身份证号预检（格式 + 校验位 + 一证一号） |
| GET | `/api/admin/reviews/queue?type=` | 待审队列：`identity` / `enterprise` / `asset` / `consignment`，四类均有真实数据且与计数同口径 |
| GET | `/api/admin/reviews/counts` | 四类待审计数 |
| GET | `/api/admin/identities/{userId}` | 审核材料（实名/企业通用：证件照、执照、委托书；只需 REVIEW 权限） |
| GET | `/api/admin/identities/{userId}/sensitive?field=phone\|idCard` | 查看完整手机号 / 身份证号（每次写一条 REVEAL 审计） |
| PUT | `/api/admin/identities/{userId}/review` | 审核实名（通过/驳回；驳回必填原因并释放身份证占用） |
| GET | `/api/admin/listings` | 后台发布列表（`includeDeleted=true` 返回回收站） |
| GET | `/api/admin/listings/review` | 资产审核列表 |
| POST | `/api/admin/listings` | 发布 / 编辑（资产与发布一起写，资产只建一次） |
| PUT | `/api/admin/listings/{id}/status` | 上架 / 草稿 / 下架（原因必填）/ 关闭 |
| PUT | `/api/admin/listings/{id}/deal` | 标记成交（`{remark, fromLock}`）：发布 → DEALT、同标的进行中线索 CLOSED；`fromLock=true` 要求当前 LOCKED，把锁定人线索置 DEAL 并清锁定字段；法拍拒绝、运营备注必填、写 DEAL_ASSET 审计 |
| PUT | `/api/admin/listings/{id}/review` | 审核（通过即上架；驳回必填原因并退回草稿） |
| DELETE | `/api/admin/listings/{id}` | 删除到回收站 |
| POST | `/api/admin/listings/{id}/restore` | 从回收站恢复（回到草稿） |
| POST | `/api/admin/listings/batch-delete` | 批量删除到回收站 |
| DELETE | `/api/admin/listings/{id}/purge` | 彻底删除（**仅回收站内**；有 `DEAL` 线索拒绝；同事务清理收藏/浏览/提醒、未结束线索置 `CLOSED`；**仅 SYSTEM/SUPER**） |
| POST | `/api/admin/listings/batch-purge` | 批量彻底删除，逐条处理返回 `{purged, skipped:[{id, reason}]}`（单条失败不回滚整批） |
| POST | `/api/admin/listings/purge-expired` | 手动清理超期回收站（与定时任务 `trashExpired` 同一方法，默认 30 天，返回条数） |
| POST | `/api/admin/listings/{id}/remind-review` | 督促发布主体自行提交审核（只发站内信 + `REMIND_REVIEW` 审计，24 小时防重，**不改状态与审核结论**） |
| POST | `/api/portal/my/certification/enterprise` | 提交企业资质（营业执照 + 授权委托书必传，一码一企） |
| PUT | `/api/admin/enterprises/{userId}/review` | 审核企业资质（通过后才具备发布权限） |
| GET | `/api/admin/enterprises/applications?page=&size=` | 企业资质申请记录（分页 `{list,total,page,size}`；含已通过 / 已驳回历史；脱敏、不含材料地址；`size` ≤100） |
| GET | `/api/portal/my/listings` | 我发布的资产（含审核状态 / 驳回原因 / 下架原因） |
| POST | `/api/portal/my/listings` | 企业自助发布 / 编辑（归属取 token；编辑后审核结论归零） |
| PUT | `/api/portal/my/listings/{id}/status` | 自助上下架（上架需审核已通过；下架必填原因） |
| POST | `/api/portal/my/listings/{id}/submit-review` | 提交审核（草稿 / 已驳回 / 已下架 → 待审核） |
| POST | `/api/portal/my/listings/{id}/withdraw` | 撤回审核（回到草稿，撤回后才能改内容） |
| GET | `/api/portal/overview` | 首页数据概览（在售/在招、出售、招商、法拍、总面积、累计意向） |
| GET | `/api/portal/listings/recommend` | 首页精选（置顶 → 浏览量 → 发布时间） |
| GET | `/api/admin/users` | 账号列表（`type=PERSONAL/ENTERPRISE`，默认不列已注销；支持关键词/状态/认证状态/待办筛选） |
| GET | `/api/admin/users/{id}` | 账号详情（含意向、发布、收藏、浏览记录、最近登录） |
| POST | `/api/admin/users/{id}/ban` | 封禁（原因必填；默认连带下架并返回 `offlineCount`） |
| POST | `/api/admin/users/{id}/unban` | 解封 |
| POST | `/api/admin/users/{id}/unban-review` | 复核解封申请 |
| POST | `/api/admin/users/{id}/cancel-review` | 复核注销申请（通过即逻辑删除 + 连带下架） |
| DELETE | `/api/admin/users/{id}` | 删除账号（逻辑删除，可在「已注销」筛选恢复） |
| POST | `/api/admin/users/{id}/restore` | 恢复已注销账号 |
| POST | `/api/admin/users/{id}/messages` | 给单个账号发站内信 |
| GET | `/api/portal/my/consignments` | 我的委托（返回前惰性清理撤回满 3 天未再提交的单据） |
| POST | `/api/portal/my/consignments` | 提交委托申请（申请阶段不要求材料） |
| PUT | `/api/portal/my/consignments/{id}` | 编辑 / 补齐材料送审 / 重新申请（action=SAVE/SUBMIT/REAPPLY） |
| POST | `/api/portal/my/consignments/{id}/withdraw` | 撤回委托（已上架的同时关闭挂牌） |
| DELETE | `/api/portal/my/consignments/{id}` | 删除委托 |
| GET | `/api/admin/consignments` | 委托审核列表 |
| POST | `/api/admin/consignments/{id}/accept` | 受理委托申请（不予受理必填原因） |
| PUT | `/api/admin/consignments/{id}/review` | 核验委托（通过后由平台生成并上架发布） |
| GET | `/api/portal/auction-sessions` | 法拍场次列表（状态按时间窗实时推导） |
| GET | `/api/portal/auction-sessions/{id}` | 场次详情 |
| POST | `/api/portal/auction-signups` | 报名参拍（仅资格登记，不写线索、不锁定资产） |
| GET | `/api/portal/my/auction-signups` | 我的报名 |
| GET | `/api/admin/auction-sessions` `/api/admin/auction-signups` | 后台场次与报名列表 |
| PUT | `/api/admin/auction-signups/{id}/review` | 报名资格初核 |
| POST | `/api/admin/auction-sessions/{id}/result` | 依法院裁定录入结果（不改 listing 为 DEALT） |
| POST | `/api/admin/auction-sessions/{id}/reopen` | 流拍后重新开拍 |
| DELETE | `/api/admin/auction-sessions/{id}` | 作废场次（仅裁定撤回） |
| GET | `/api/admin/listings/{id}` | 后台发布详情 |

### 个人中心（v5.47）

以下接口全部需要登录，用户归属**只从 token 取**，请求体里没有 `userId`。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/portal/my/state`（别名 `/overview`） | 概览 11 字段 + 收藏/提醒 ID + 各标的关注数/意向数/本人提交次数 |
| GET | `/api/portal/my/messages` | 我的站内信（按 `user_id` 过滤，不含已逻辑删除） |
| PUT | `/api/portal/my/messages/{id}/read` `.../read-all` | 单条 / 全部已读 |
| DELETE | `/api/portal/my/messages/{id}` | 删除单条（逻辑删除） |
| POST | `/api/portal/my/messages/clear?onlyRead=true` | 清空（默认只清已读），返回 `{count}` |
| GET | `/api/portal/my/favorites` | 我的关注（只返回大厅可见状态） |
| POST | `/api/portal/my/favorites/{id}/toggle` | 收藏 / 取消，返回 `{favorited, total}` |
| GET | `/api/portal/my/history` | 浏览记录（同一标的只留最近一次，上限 30） |
| POST | `/api/portal/my/history/{id}` | 记录一次浏览 |
| DELETE | `/api/portal/my/history[/{id}]` | 清空 / 删除单条 |
| GET | `/api/portal/my/lead-groups` | 我的意向按标的聚合（含 `activeLead` / `state` / 双口径计数） |
| POST | `/api/portal/my/leads/{id}/cancel` `DELETE /api/portal/my/leads/{id}` | 取消 / 删除自己的意向（已成交不可删） |
| PUT | `/api/portal/my/password` | 改密码（校验原密码与强度，写站内信） |
| POST | `/api/portal/my/cancel-request` `.../cancel-withdraw` | 申请注销 / 撤回（只置 `PENDING`，复核在后台） |
| GET | `/api/portal/my/auction-reminders` | 我订阅的法拍场次 |
| POST | `/api/portal/my/auction-reminders/{id}` | 订阅 / 取消（`{"enabled": true}`，仅 FORECLOSURE） |
| POST | `/api/portal/my/auction-reminders/dispatch` | 补推到期提醒，按 `(user, listing, auction_time)` 幂等 |
| POST | `/api/auth/unban-request` | **匿名**：被封禁账号凭本人用户名 + 密码提交解封申诉 |
| POST | `/api/admin/users/{id}/unban-request` | 运营管理员代账号申请解封（需 `USER` 或 `ENTERPRISE` 权限） |

### 抢先锁定 / 线索分配 / 协同消息 / 工作台（v5.48）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/portal/listings/{id}/lock` | 抢先锁定（需实名；一人一锁；法拍拒绝；24 小时；条件更新保证并发原子性） |
| POST | `/api/portal/listings/{id}/lock/cancel` | 取消自己的锁定 |
| POST | `/api/portal/my/locks/expire` | 清理自己的过期锁定（幂等，进入应用时调用） |
| POST | `/api/admin/listings/{id}/release-lock` | 运营释放锁定（需 `ASSET`；原因进站内信与操作日志） |
| POST | `/api/admin/listings/expire-locks` | 清理全部过期锁定，返回 `{count}` |
| POST | `/api/admin/leads/batch-assign` | 批量分配跟进人（`{ids, handlerId}`，跟进人须为启用管理员，单次 ≤ 200，NEW→FOLLOWING） |
| GET | `/api/admin/notices` | 协同消息列表（服务端按 `to_account_ids` / `target_role` 过滤，`read` 按本人计算） |
| GET | `/api/admin/notices/unread-count` | 顶栏角标未读数 |
| GET | `/api/admin/notices/contacts` | 可选接收人（启用中的管理员，不含手机号） |
| POST | `/api/admin/notices` | 发送协同消息（指定接收人时忽略广播范围） |
| PUT | `/api/admin/notices/{id}/read` `.../read-all` | 标记已读（幂等；不是自己的消息返回 404） |
| GET | `/api/admin/dashboard` | 工作台统计（20 字段；线索排除已删除，法拍报名单独统计） |

> **锁定会同时落一条线索**（联系人/电话取账号资料，同标的已有未结束线索则跳过），否则运营在线索管理里找不到锁定人。
> 锁定期间 `POST /api/portal/leads` 会拒收新意向；过期释放有两条路径——惰性触发（用户进入应用 / 详情页 / 运营列表）与
> v5.51 的 `lockExpired` 定时任务，两者共用 `LockService.expireAll`，重复执行幂等。
>
> **协同消息与用户站内信分表分接口**：`sys_admin_notice` 只在后台顶栏出现，`/api/portal/my/messages` 永不返回管理员待办。
> 解封 / 注销 / 资产待审 / 委托 / 锁定五类待办由服务端在业务事务内写入。

> 开拍提醒只写 `sys_auction_reminder` 与 `sys_message`：**不写 lead、不改 listing 状态**；法院改期后按新开拍时间重新计时。
> 前端 6 个同步读函数（`isFavorite` / `isAuctionReminded` / `leadCountOf` 等）由 `GET /api/portal/my/state` 的响应式快照支撑。

统一响应体 `{code, message, data}`，`code=0` 为成功，401/403 也返回同一结构。

> **资产大厅的数据来源**：正式环境由发布流程产生；当前库里没有资产，本地联调可执行
> `src/main/resources/db/samples/asset-sample.sql`（6 资产 / 7 发布，id ≥ 9001，含 1 条草稿用于验证不可见）。
> 它是**可选脚本**，不是 `db/demo/` 的演示种子；清空时执行文件末尾的两条 DELETE 即可，不碰真实数据。

> **注册的两个前提**：
> 1. **图形验证码是单机内存存储**——多实例部署前必须换成 Redis，否则请求落到另一台机器就会「验证码已失效」。
> 2. **企业注册需要 `sys_invite_code` 里有可用邀请码**（`status='UNUSED'` 且未过期）；当前库为空，直接注册企业会提示「企业邀请码无效」。
>    个人注册无需邀请码，可直接在 `/register` 完成。
>
### 管理员会话 / 应急恢复（v5.61）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/sessions` | 在线会话（SYSTEM 看全平台，其他只看自己；含 `current` / `stale` 标记） |
| POST | `/api/admin/sessions/{id}/revoke` | 吊销指定会话（只让这一个 token 失效） |
| POST | `/api/admin/sessions/revoke-others` | 退出其他设备，返回吊销条数 |
| POST | `/api/admin/sessions/logout` | 主动登出当前会话 |
| POST | `/api/admin/recovery-codes` | 生成一次性恢复码（仅 SYSTEM，明文只返回一次） |
| POST | `/api/auth/recover-system` | 匿名双人恢复（恢复码 + 另一名 SUPER 的账号密码） |

> **会话 ID 是 `SHA-256(token)`**：不改 JWT 结构，库里也不存 token 明文；升级前签发的老 token
> 在表里没有行，按「老会话」放行，不会把在线用户全部踢下线。活跃时间 60 秒节流落库
> （每请求写一次会把库打满）。`token_version` 不匹配时顺手把会话行标成失效，避免「幽灵在线」。
>
> **JWT 必须带 `jti`**：`iat`/`exp` 是秒级，同一秒内连续登录会签出完全相同的 token，
> 会话台账按哈希去重就只剩一条，单会话吊销会误伤。
>
> **恢复码三条**：只存 `sha256(accountId:code)`、7 天有效、生成即作废旧码且用完不可复用；
> 复核人必须是另一名启用中的 SUPER 且密码正确；成功后复用 `resetPasswordDirect`
> （密码强度 + `token_version + 1`），写 `RECOVER_SYSTEM` 审计并给双方发告警站内信。
> 匿名接口按 IP 每小时限 10 次尝试。

> **会话吊销（v5.53）**：JWT 里带 `tv`（会话版本号），过滤器与 `sys_user.token_version` 比对，对不上即视为未登录。
> 改密 / 管理端重置密码 / 封禁 / 注销 / 删除都会把该值 +1，**已签发 token 立刻失效**；老 token 没有 `tv` 按 0 处理，
> 与库默认值一致，升级不会把在线用户全部踢下线。
>
> **空闲超时与密码轮换（v5.57）**：`security/SessionGuard` 是这两项的执行点，过滤器每请求判定一次。
> 空闲超时用内存记「账号 → 最后活跃时间」（写库会成为每请求一次写操作），超 `idle_minutes` 直接 401；
> **多实例部署必须换 Redis**，否则用户在 A 实例活跃、B 实例会按"很久没动"把他踢掉。
> 密码轮换以 `sys_user.password_changed_at` 起算（为空回退 `created_at`），过期后**只拦非 GET**——
> 整站 403 会让管理员连改密入口都打不开。`/my/password` 与 `/api/auth/**` 始终放行。
>
> **强制停用额度（v5.57）**：上限读 `sys_security_policy.force_disable_daily_limit`（0 = 关闭），
> 计数落 `sys_force_disable_usage`（`account_id + usage_date`）。占额用
> `INSERT … ON DUPLICATE KEY UPDATE used_count = IF(used_count < ?, used_count + 1, used_count)`：
> 先查后改会让两个并发请求都通过检查、把当日额度用超；语句返回 0 行即代表满额。
> 占额与停用在同一个事务里，停用影响 0 行会连同额度一起回滚。仅 SUPER 可用，SYSTEM 直接停用不受额度限制。
>
> **登录限流（v5.53）**：账号维度「连续 5 次失败锁 10 分钟」（`sys_security_policy`）之外，再按来源 IP 加窗口限流——
> 统计 `sys_user_login_log` 中该 IP 在 `lock_minutes` 内的失败数（**不存在的用户名也计入**），
> 超过 `max_failed_attempts × 4`（下限 20）返回 **429**。账号锁定挡不住换用户名撞库；只按用户名限流又会变成
> 「知道对方账号就能锁死他」，所以两道并用。注意：限流在密码校验之前，命中时正确密码同样被拦。
>
> **审核队列数据范围（v5.60）**：队列与角标共用 `pendingXxx(scope)` 四个数据源。
> `scope_regions` 生效口径与其他模块一致：SYSTEM / SUPER / 未配置 = 不限；资产按 `asset.region`；
> 账号按名下资产区域，**名下无资产的新账号放行**（否则新企业永远进不了待办）；
> 委托在建资产之前 `region_path` 与 `asset.region` 口径不同，暂不按区域收敛——漏审比多显示严重。
>
> **审核队列口径（v5.59）**：队列与角标必须同源——企业数 `sys_user.enterprise_status=PENDING`
> （再按 userId 补申请单信息，申请单缺失也要出行并标注），资产数 `listing.review_status=PENDING`，
> 委托数 `APPLIED/SUBMITTED/REVIEWING`。`identity`/`enterprise` 行的 `id` 是账号 ID，
> `asset`/`consignment` 行的 `id` 是业务对象 ID——前端只对前两类打开审核抽屉。
> 申请记录列表一律脱敏且不下发材料地址；材料只在 `GET /api/admin/identities/{userId}` 按需返回。
> 审核结论写 `REVIEW_ENTERPRISE` / `REVIEW_IDENTITY` 结构化审计（前后状态、驳回原因、备注）。
>
> **管理员权限口径（v5.46）**：`POST /api/auth/login` 与 `GET /api/auth/me` 的 `user` 里带
> `permissions`（**实际生效**，已扣掉过期授权）、`readOnly`、`scopeRegions`、`permissionExpireAt`、
> `permissionExpired`。前端菜单/路由据此展示；服务端每次请求仍现查库裁决，因此授权变更对旧 token 立即生效。
> `permissions=[]` 表示"撤销全部权限"，只有 `permissions_json` 为 NULL 才使用默认业务模块集合。
> SYSTEM 可授予任意模块；SUPER 可调整运营管理员权限，但不能授予「管理员治理（ADMIN）」，也不能改 SYSTEM / 同级 SUPER。
>
> **治理模式 / 管理模式**：系统管理员（SYSTEM）默认处于治理模式，只能做账号治理（管理员 / 用户 / 企业 / 邀请码）与审计（操作日志）。
> 前端切到「管理模式」后会带 `X-Admin-Mode: MANAGEMENT` 请求头，服务端才放行业务写操作。**不带头一律按治理模式拒绝**（失败闭合）。
>
> **审核实名与标记成交都需要超级管理员**：系统管理员按职责分离只能做账号治理与审计，这两类业务写操作会返回 403。
>
> **标记成交需要超级管理员**：系统管理员按「职责分离」只能做账号治理与审计，调用成交接口会返回 403。
>
> **彻底删除也是 SYSTEM/SUPER**：运营管理员只能删到回收站。物理删除前会拦「有成交线索」的标的——成交凭证要可追溯，
> 不能因为标的被删就变成一条没有对象的成交记录。库里没有外键约束，所以收藏 / 浏览历史 / 开拍提醒由服务端主动清理，
> 否则「我的关注」里会留下点进去 404 的死链。
> 本地验证时用 `admin` 在「管理员」页建一个超级管理员（或直接 SQL 插入 `admin_role='SUPER'` 并登录）即可。
>
### 操作日志 / 邀请码 / 数据范围（v5.49）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/logs` | 审计日志（`domain` / `type` / `keyword` / `from` / `to` / 分页）；**无新增/修改接口**，权限点 `LOG` |
| GET | `/api/admin/logs/export` | 导出 CSV（带 BOM、封顶 5000 条），返回 `{filename, content, count}`（仅系统管理员） |
| GET | `/api/admin/logs/purge-preview` | 清理预览：`{matched, total, earliestAllowed, cutoff, minRetentionDays}`（仅系统管理员） |
| DELETE | `/api/admin/logs?before=&type=` | 按截止时间清理日志，返回 `{deleted, total}`（仅系统管理员） |
| GET | `/api/admin/invite-codes` | 邀请码列表（`status=UNUSED\|USED\|VOID\|EXPIRED`，后两者由服务端推导） |
| POST | `/api/admin/invite-codes/generate` | 批量生成（`count` ≤ 50、`validDays`、`remark`），返回新码 |
| POST | `/api/admin/invite-codes/{id}/void` | 作废（仅未使用，原因必填） |
| DELETE | `/api/admin/invite-codes/{id}` | 逻辑删除（**仅 SYSTEM/SUPER**；已使用的不可删） |

> **数据范围（`scopeRegions`）在服务端生效**：运营管理员若配置了 `scope_regions`，后台资产列表 / 审核列表 / 回收站、
> 线索列表 / 聚合 / 统计、工作台的资产与线索部分都只返回其区域内数据。SYSTEM / SUPER 与未配置者不受限；
> 区域值经白名单校验后才拼进 SQL。该限制**只影响读取**，写入仍按业务规则判断。

### 文件上传 / 行政区划（v5.55）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/files` | 上传（multipart：`file` + `bizType`），返回 `{id, url, previewUrl, name, size, contentType}`；`url` 存业务表，`previewUrl` 仅供即时预览 |
| DELETE | `/api/files/{id}` | 删除（**仅上传者本人或系统管理员**） |
| GET | `/files/{yyyy}/{MM}/{uuid}.ext` | 静态读取（匿名；地址不可猜，`<img src>` 直接加载） |
| GET | `/api/regions/tree` | 整棵区划树（匿名；已导入国标全量 3351 条） |
| GET | `/api/admin/regions/stats` | 区划统计（仅管理员） |
| POST | `/api/admin/regions/import?mode=MERGE\|REPLACE` | 导入国标 CSV（**仅 SYSTEM**；全量校验后事务 upsert） |
| GET | `/api/regions/children?parentCode=` | 下一级区划 |
| GET | `/api/regions/search?keyword=` | 名称包含 / 拼音前缀，最多 50 条 |
| GET | `/files/{key}?thumb=1` | 缩略图（长边 640 JPEG；无缩略图时退回原图） |
| GET | `/api/admin/logs?type=VIEW_MATERIAL` | 材料查看审计（与审核动作分开记） |
| GET | `/api/regions/aliases` | 撤并关系 `[{code, mergedTo, name}]`（匿名；已撤并的旧码 → 新码） |
| GET | `/api/admin/accounts/health` | 管理员权限体检（五类风险，按库现算） |
| GET | `/api/admin/approvals/pending-count` | 待复核单据数量（顶栏角标） |

> **国标区划导入（v5.63）**：CSV 列
> `code,parent_code,level,name,short_name,pinyin,sort_no,enabled,merged_to`。
> UTF-8（失败回退 GBK）与 BOM 都支持；服务端**先全量校验再一次事务写入**，坏行整批 400 并回滚；
> 6 位码、层级父级、重复码、**父级自引用**（东莞/中山/儋州这类不设区地级市的原始表占位）、
> 撤并目标都要过。`MERGE` 只动文件里的行；`REPLACE` 把旧码置 `enabled=0` 而不删除，
> 历史资产引用的旧代码仍可追溯。模板与全量数据在
> `backend/src/main/resources/db/demo/region-full.csv`，重生成脚本 `scripts/build-region-csv.py`。
>
> **审计日志清理（v5.75）**：日志会无限增长，但"能清"不等于"给 DELETE"。
> `db/grants.sql` 里 `asset_app` 在 `sys_operation_log` 上仍然只有 `SELECT/INSERT`，
> 删除被封进存储过程 `sp_purge_operation_log`（`SQL SECURITY DEFINER`），应用只拿到 `EXECUTE`。
> 过程内部写死三个条件：`created_at < p_before`、`p_before` 不能为空、
> `operation_type <> 'PURGE_LOGS'` —— 清理记录永不被删，可据此追溯每次清理。
> 业务侧再加两道闸：仅系统管理员（`isSystem()`）、最近 `app.audit.min-retention-days`（默认 7）天不可清。
>
> ⚠️ **两个必须记住的运维细节**：
> 1. 过程参数会取**创建时连接的排序规则**。用 `mysql` 客户端建过程时得到的是 `utf8mb4_general_ci`，
>    而列是 `utf8mb4_0900_ai_ci`，直接比较会 `Illegal mix of collations (1267)`。
>    过程内必须显式写 `COLLATE utf8mb4_general_ci`（schema.sql 里已经这么写）。
> 2. **`DROP PROCEDURE` 会连带撤掉例程级授权**。重建过程后必须重跑 `db/grants.sql`
>    （或单独 `GRANT EXECUTE`），否则接口报 `execute command denied`（表现为 500）。
>
> **本机 Redis（v5.70）**：`application-dev.yml` 已把 `app.cache.mode` 默认设为 `redis`，
> 指向 `127.0.0.1:6379`（无密码、库 0），可用 `CACHE_MODE / REDIS_HOST / REDIS_PORT / REDIS_PASSWORD / REDIS_DATABASE` 覆盖。
> 这样本地就能真实验证跨实例行为；**没装 Redis 的机器不会启动失败**，`CacheConfig` 自检失败会打一条 ERROR
> 并降级为单机内存。生产请显式设 `CACHE_MODE=redis`。
>
> **多实例部署（v5.66）**：`com.asset.common.cache.CacheStore` 统一了四类"进程内状态"——
> 图形验证码答案与失败次数、匿名接口频控计数、管理员空闲计时、会话 `last_active_at` 打点节流。
> 默认 `CACHE_MODE=memory`（单机，行为与改造前一致）；多实例设 `CACHE_MODE=redis` 即共享。
> **Redis 客户端是自己写的**（`RedisCacheStore`，RESP2 + 一命令一连接），因为本机构建环境离线、
> 本地仓库只有 Boot 2.6 版 starter，和 Boot 3.2 不兼容；只用到 GET / SET / SET NX / DEL / INCR / PEXPIRE。
> 连不上时**不阻止启动**，记 ERROR 后降级为内存——代价是限流额度按实例数翻倍，启动日志会打印当前模式。
> 定时任务由 `DistributedLock`（`SET NX PX`，TTL 10 分钟）互斥，抢不到返回 `skipped:true`，不是失败。
> 本机验证可用 `scripts/fake-redis.py 6390` 起一个假 Redis（只实现用到的命令），
> 再以 `CACHE_MODE=redis REDIS_PORT=6390` 起两个实例观察跨实例行为。
>
> **内容扫描（v5.65）**：`ContentScanService` 在落库前扫一遍内容，默认是启发式——
> 可执行头（PE/ELF/Mach-O/class/shebang）、PDF 内的 `/JavaScript` `/OpenAction` `/EmbeddedFile`、
> OLE2 里的 VBA 工程、ZIP 内嵌 `vbaProject.bin`、图片前 2KB 的脚本标签。命中即**删除文件并 400**，
> 结论写 `sys_upload_file.scan_status / scan_engine / scan_at`（`CLEAN` / `INFECTED` / `UNAVAILABLE`）。
> 要真病毒库就把 `app.scan.clamav.enabled=true`（INSTREAM 走 3310 端口），
> 并把 `fail-closed=true` 打开——否则引擎挂了等于没有闸门。历史文件 `scan_status` 为空属正常。
>
> **缩略图（v5.65）**：上传时用 ImageIO 生成长边 640 的 JPEG，存 `<upload.path>/thumb/`；
> 访问方式是**原地址加 `thumb=1`**，由 `ThumbnailFilter` 直接输出字节。这样设计的原因：
> 签名只覆盖 path，前端拿到的签名地址追加参数仍然验签通过，**不必给每个 VO 加 thumb 字段**。
> 没有缩略图（PDF / WebP / 历史文件 / 生成失败）时放行原图，降级而不是裂图。
> 注意 `FileCleanupService` 必须跳过 `thumb/` 目录并用「同目录同基名」比对原图，
> 否则每次清理都会把缩略图当孤儿删光。
>
> **匿名接口频控（v5.64）**：`security/AnonRateLimitFilter`（`HIGHEST_PRECEDENCE + 30`）对
> `/api/auth/register`、`/api/auth/captcha`、`/api/auth/captcha/verify`、`/api/auth/username-available`、
> `/api/auth/phone-available`、`/api/auth/invite-code`、`/api/auth/unban-request`、`/api/auth/recover-system`
> 八个匿名路径按 **`IP + 路径` 自然分钟**计数，超 `app.security.anon-rate-limit-per-minute`（默认 60）返回 429。
> 登录不在此列，仍由 `LoginThrottleService` 按失败次数限流。**新增匿名接口要同步加进 `AnonRateLimitFilter.GUARDED`**，
> 否则等于开了一个没有闸门的枚举口子。计数与图形验证码一样是**进程内存**，多实例部署需换 Redis。
>
> **线索详情越权（v5.64）**：`GET /api/admin/leads/{id}` 也走 `DataScopeService.RegionScope`（按线索所属资产的
> `asset.region`），越界与不存在统一 404「线索不存在」；此前列表/聚合收敛了、详情仍按 id 直查，是最典型的越权漏点。
>
> **文件治理（v5.62）**：
> ① 上传读前 16 字节做魔数校验（`MagicBytes`），扩展名与真实类型不符直接 400；
> ② `/files/**` 由 `FileAccessFilter` 校验 `exp + sig`（HMAC-SHA256，默认 30 分钟），
>    裸链 / 过期 / 篡改一律 403；`FileUrlSigner` 的密钥复用 `app.jwt.secret`，生产建议换独立密钥；
> ③ **签名在 Jackson 序列化层统一完成**：`SignedUrlModuleConfig` 注册 `String` 序列化器，
>    给所有响应里 `/files/` 开头的地址自动加签——十几个 VO 不用逐个改，也不会漏下发点；
>    **上传接口响应按请求路径跳过签名**，否则前端会把带过期的链接存进业务表；
>    `FileController` 另下发 `previewUrl`（带签名）供 `FileUpload` 组件即时预览缩略图；
> ④ `FILE_SIGNED_URL_ENABLED=false`（重启）可整体回滚；开启后旧页面需刷新一次；
> ⑤ 定时任务 `orphanFiles` 清「磁盘有、元数据无」且超 24 小时的文件，可在 `/api/admin/jobs` 手动触发。
>
> **文件服务四道约束**：扩展名白名单读配置（**不信客户端 `Content-Type`**）；文件名不参与路径
> （存 `yyyy/MM/uuid.ext`，原文件名只入库展示，防目录穿越）；单文件上限 `app.upload.max-size-mb`（默认 5MB，
> 与 Tomcat 的 10MB 双保险）；删除只允许上传者本人或 SYSTEM。
>
> **为什么材料是公开链接**：`<img src>` / PDF 预览无法带 Authorization 头，改成下载接口就要在每个
> `<img>` 前 fetch 成 blob URL，页面代码会脏得没法维护。折中：文件 key 是 UUID（不可猜），且
> **材料地址只在详情接口下发、列表一律不返回**。需要更强隔离时再换临时签名 URL。

### 客服工单（v5.80，v5.83 加 SSE 提醒）

| 端 | 方法 | 路径 | 说明 |
|---|---|---|---|
| 用户 | POST | `/api/cs/tickets` | 发起咨询，归属只认 token |
| 用户 | GET | `/api/cs/tickets` | 我的工单列表 |
| 用户 | GET | `/api/cs/unread` | 我的未读数（右下角图标角标） |
| 用户 | GET | `/api/cs/events` | **SSE** 新回复/状态提醒（`text/event-stream`） |
| 用户 | GET | `/api/cs/tickets/{id}` | 详情，内部备注不下发 |
| 用户 | POST | `/api/cs/tickets/{id}/reply` | 追加回复 |
| 用户 | PATCH | `/api/cs/tickets/{id}/close` | 关闭咨询 |
| 后台 | GET | `/api/admin/cs/tickets` | 工单列表，按 `scopeRegions` 收敛 |
| 后台 | GET | `/api/admin/cs/unread` | 坐席未读工单数 |
| 后台 | GET | `/api/admin/cs/events` | **SSE** 坐席端提醒 |
| 后台 | GET | `/api/admin/cs/tickets/{id}` | 详情，可见内部备注 |
| 后台 | POST | `/api/admin/cs/tickets/{id}/assign` | 认领 / 转交 |
| 后台 | POST | `/api/admin/cs/tickets/{id}/reply` | 回复（`internalOnly=true` 为内部备注） |
| 后台 | PATCH | `/api/admin/cs/tickets/{id}/close` | 关闭 |
| 后台 | PATCH | `/api/admin/cs/tickets/{id}/reopen` | 重新打开 |

> **事实源仍是库表**：`cs_ticket_message` 落库后，SSE 只推
> `{type: NEW_TICKET|MESSAGE|STATUS, ticketId, at}` 这点元数据，前端收到再回 REST 拉列表/详情。
> 这样做的好处是内部备注的过滤逻辑只有详情接口一处，推送通道即使被误听也不会带出 `internal_only` 内容——
> 内部备注根本不推用户端（连"有更新"都不发）。
>
> **必须有心跳**：`CsSseService` 每 20 秒发一个 `:ping` 注释帧，写失败即回收连接。
> 浏览器单域名只有 6 个并发连接，页面跳转后旧 SSE 在浏览器侧已废、服务端却要等下一次写才知道；
> 没有心跳只能等 5 分钟 emitter 超时，用户切几次页面就会把连接池占满，
> 表现为"整页一直转圈、所有接口都不返回"。前端同时监听 `pagehide` 主动 abort。
>
> **仍是单实例广播**：当前是进程内 Map 广播，够本机用；多实例部署要把 `publish` 换成 Redis pub/sub
> （`CacheStore` 目前只有 get/set，没有订阅能力），前端不用改。
> 前端用 `fetch + ReadableStream`（`src/utils/cs-sse.ts`）而不是原生 `EventSource`，
> 因为后者带不了 `Authorization` 与 `X-Admin-Mode` 头。
> 状态流转写 `CS_ASSIGN/CS_REPLY/CS_CLOSE/CS_REOPEN` 审计。

### 忘记密码（v5.98）

| 端 | 方法 | 路径 | 说明 |
|---|---|---|---|
| 匿名 | POST | `/api/auth/password-reset/request` | 账号 + 注册手机号 + 证件后四位 |
| 匿名 | GET | `/api/auth/password-reset/status` | `requestNo` + `phoneTail`，返回状态与驳回原因 |
| 匿名 | POST | `/api/auth/password-reset/confirm` | 编号 + 手机后四位 + 6 位重置码 + 新密码 |
| 后台 | GET | `/api/admin/password-resets` | 默认只看待核实；`status` / `keyword` / 分页 |
| 后台 | POST | `/api/admin/password-resets/{id}/approve` | 生成 6 位重置码，**明文只返回一次** |
| 后台 | POST | `/api/admin/password-resets/{id}/reject` | 必须填原因，用户查询页可见 |

> **为什么不是"发验证码自助重置"**：短信本期不接、也没有邮箱。任何"发码到手机"的方案都落不了地，
> 所以走人工核实：后台看成实名资料与注册手机号，必要时电话回拨，确认本人后生成重置码，
> 由客服电话或当面告知。

> **不探测账号**：申请接口无论信息是否匹配都返回同一个形状（编号 + 同一句提示），
> 不匹配的落 `INVALID` 只给后台看；用户只有在"编号 + 手机后四位"都对时才查得到状态。

> **重置码**：`sha256(request_no + ":" + code)` 落库，10 分钟有效，错 5 次作废；
> 已批准但过期可重新生成，不必让用户重填申请。

> **重置成功**：`token_version + 1`（所有旧会话立即失效）+ 撤销该账号的信任设备
> （免二次验证的旁路不能留着）+ 站内信通知。密码强度复用 `PasswordRules`，
> 与注册、管理员重置同一套规则。

> **一个事务坑**：`confirm` 不能整段 `@Transactional`——重置码错误时抛异常会把
> "错误次数 +1"一起回滚，等于给了无限次尝试。现在方法本身不开事务，只把
> "改密码 + 标记完成 + 撤销设备 + 写审计"包进 `TransactionTemplate`，计数立即落库。

> 新表 `sys_password_reset_request` 已加入 `grants.sql`；重跑 `schema.sql` 后记得重跑授权，否则 1142。

### 资产专区的层级与"发布形式"开关（v5.97）

```
ASSET_ZONE（资产专区，父）        ← 接口总开关：/api/portal/listings/**
  ├ PORTAL_HALL（资产大厅）        ← 无筛选的"全部"视图
  ├ PORTAL_SALE（出售）            ← publishType=SALE
  └ PORTAL_INVEST（招商）          ← publishType=INVEST
```

> **接口总开关挂在父级**：资产大厅/出售/招商共用同一个列表接口，拦截器只能按路径判，
> 所以「整块 423」由 `ASSET_ZONE` 负责；子项**不能**也挂规则，否则停"出售"会把整个列表页拦掉。

> **子项靠查询层过滤**：`PortalListingService.hiddenPublishTypes()` 读 `PORTAL_SALE/PORTAL_INVEST`，
> 停用时在 list 与 recommend 的 wrapper 上加 `notIn(publishType, ...)`。
> **详情不拦**——收藏、外链、历史记录还能打开，否则用户会觉得"资产被删了"。

> **「资产大厅」= 无筛选的"全部"视图**：它停用时，`publishType` 为空的请求返回空页，
> 但出售/招商（带 publishType）照常可用。三者是**兄弟**，不是父子——别把它当成页面总开关。

> 新增发布形式（比如"出租"）时要同步三处：`FeatureCatalog.ALL` 加子项、
> `hiddenPublishTypes()` 加映射、前台导航/首页入口换功能码。

### 功能开关的按钮级锁定（v5.94）

| 端 | 方法 | 路径 | 说明 |
|---|---|---|---|
| 后台 | GET | `/api/admin/features/effective` | **登录即可读**（不需要 `FEATURE`）；只返回后台/共用范围内非启用的功能 |

> **为什么要这条窄接口**：完整清单 `/api/admin/features` 要 `FEATURE` 权限，运营管理员的默认权限里没有，
> 但他们的页面要能显示「标记成交维护中」。所以另开一条只给「不可用项 + 原因 + 恢复日」的接口，
> 不下发清单和内部说明。

> **映射必须完整，否则开关是假的**：`AntPathMatcher` 的 `*` 只匹配**单段**，
> 早期规则写的是 `PUT /api/admin/listings/*`，于是 `/{id}/status`（上下架）、`/{id}/review`（审核）、
> `DELETE /{id}`（删除）、`/{id}/restore`、`/{id}/release-lock`、`/{id}/purge`、`purge-expired`
> **全部漏在规则外**——开关停用了，这些动作照样能过。新增接口后必须回来补规则，否则又是一个洞。

> **`ADMIN_REVIEW` 单独成码**：审核与「新建/编辑」是两拨人、两个场景。共用一个开关的话，
> 停"发布表单"会把审核一起停掉，属于误伤。

> **敏感读**：`ADMIN_REVEAL` 映射的是 `GET /api/admin/identities/*/sensitive`，
> 而 `READONLY` 的语义是"只放 GET"——对它等于没停。`FeatureCatalog.SENSITIVE_READ` 里的功能
> 在 `READONLY` 下按 `OFF` 拦，提示文案也不写"只能查看"。**这类功能只有启用/停用两态。**

> **实名认证不挂开关**：`POST /api/portal/my/certification/identity` 故意不在任何规则里。
> 它是提交意向、抢先锁定、法拍报名的前置条件，停掉会连带锁死另外三个功能，而实名本身
> 没有"迭代期间先停一停"的场景。

> **前端只锁按钮不是防线**：`utils/features.ts` 的 `featureLock(code,{write})` 只是把"点了才报错"
> 变成"事前可见"。真正的裁决仍在 `FeatureSwitchInterceptor`；用户手快、页面停留过久、直接构造请求，
> 都会拿到 423，业务页照常提示。

### 动态口令的信任设备（v5.90）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/me/mfa/devices` | 当前账号仍有效的信任设备 |
| POST | `/api/admin/me/mfa/devices` | `{code,label}` 信任当前设备，返回令牌（**仅此一次**） |
| DELETE | `/api/admin/me/mfa/devices/{id}` | 撤销一台 |
| DELETE | `/api/admin/me/mfa/devices` | 撤销全部 |

> **解决什么**：策略开启 `mfa_for_sensitive` 后，改个昵称、删条日志都要掏手机，二次验证很快退化成
> 机械动作。信任设备让**同一台浏览器**在 N 天内免码，换设备即失效。
>
> **为什么不做"自定义口令"**：TOTP 的 6 位码是「密钥 + 时间」的哈希，用户改不了（改了任何验证器都对不上）；
> 让用户自填密钥必然出现弱密钥；做成静态 PIN 等于把第二因子降级成"又一个密码"。这三条都是"看起来方便、
> 实际把安全性还回去"。要少掏手机，正确做法是缩短验证**频率**，不是降低验证**强度**。
>
> **安全约定**：① 只存令牌 SHA-256，明文只在签发时返回一次；② 签发必须**先验一次口令或恢复码**——
> 凭登录态就能开通的话，会话被盗即等于永久免密；③ 失效点：到期、手动撤销、**解绑口令**（`unbind` 里
> `revokeAll`，否则解绑等于没解）、改密/删号。
>
> **账号绑定**：校验时要求 `token.account_id == 当前账号`，不一致直接拒绝并 WARN
（"令牌属于账号 A、当前账号 B"）——同一浏览器换账号后带上一个人的令牌会走到这里。
对外提示统一为「请输入 6 位动态口令」，不暴露"令牌有效只是账号不对"，避免被当成探测工具。
前端也按账号分键存（`asset_mfa_device:<accountId>`），不会把上一个人的令牌带进新会话。

**传递方式**：前端把令牌放 `X-Mfa-Device` 请求头（不放 URL，避免落进访问日志），
> `MfaService.verifySensitive` 用 `RequestContextHolder` 读取——业务入口不必多传参数。
> `last_used_at` 按 60 秒节流写库，免密操作不会变成每秒一次 UPDATE。
>
> 策略项 `trusted_device_days`（默认 30，`0` 关闭，上限 90）是**上限**：签发时前端给 7 / 14 / 30 三档，
> 服务端校验 `1 ≤ days ≤ 上限`，超限 400。
>
> **换网络**：令牌被使用时比较本次 IP 与 `last_ip`，变化则更新、写 `MFA_DEVICE_IP_CHANGED` 审计
> （前后值为两个 IP）、并发站内信告知本人——**不拦截**。出差、切 4G、公司出口 IP 漂移都会变 IP，
> 拦了会把正常使用挡在门外；发现异常让人自己去撤销，比系统替他判断更靠谱。

### 功能开关（v5.87）

| 端 | 方法 | 路径 | 说明 |
|---|---|---|---|
| 后台 | GET | `/api/admin/features` | 全部功能：自身状态 + 叠加父级后的生效状态（`FEATURE` 权限） |
| 后台 | PUT | `/api/admin/features/{code}` | `{state: ON\|READONLY\|OFF, reason, eta}`，停用/只读必填原因 |
| 前台 | GET | `/api/portal/features` | 匿名；只返回**不可用**的前台功能（状态/原因/预计恢复） |

> **做的是"功能存不存在"，不是"你有没有权限"**：权限撤销后用户看到「无权限」是正常业务语义；
> 开关停用后应看到「功能升级维护中」。两者混在一起，被撤权的人会来报故障，
> 被停用的人会去申请权限。所以单独建表 `sys_feature_switch`，不复用模块权限。
>
> **判定只在服务端**：`FeatureSwitchInterceptor` 覆盖 `/api/**`，按
> `FeatureCatalog.RULES`（方法 + Ant 路径，顺序优先）解析功能码。前端隐藏菜单只是体验，
> 收藏链接、历史标签页、手搓请求都能绕过。
>
> **三态**：`OFF` 拦全部方法；`READONLY` 只放 `GET/HEAD/OPTIONS`——按**方法**判而不是按路径，
> 否则"只读"会把详情页一起挡掉。命中返回 `423`（不是 403：403 会被理解成没权限），
> body 带 `feature/name/state/reason/eta`，前端直接拿去渲染维护页。
>
> **父子短路**：`LEAD_INTENT` 停用时 `INTENT_SUBMIT`/`ASSET_LOCK` 一并失效，
> 但库里子功能仍写着 ON——列表要同时返回 `state` 与 `effectiveState`，
> 否则运营会以为开关坏了。原因取"真正导致不可用的那一行"（通常是父级），不然维护页只剩通用文案。
>
> **不能把自己锁在门外**：开关管理接口不在任何规则里；`SYSTEM` 对 `GET` 可穿透（排查要看现场），
> 但写操作照样拦。真出意外还有一条裸 SQL 兜底：
> `UPDATE sys_feature_switch SET state='ON'`。
>
> **到点自动恢复**：`FeatureSwitchService.restoreExpired()` 扫描 `state<>'ON' AND eta <= 今天`，
> 条件更新改回启用并清空原因/恢复日（人工刚好在跑批时恢复也不会被覆盖），按功能各写一条
> `FEATURE_TOGGLE` 审计（操作人「系统任务」）。挂在 `ScheduledJobService` 的第 7 个 job
> `featureRestore` 上（默认每 5 分钟），`app.jobs.feature-restore=false` 可单独关。
> 语义是"到期即恢复"，不是"到期提醒人来看"——`eta` 是对外承诺，到期还挂着维护页比不写日期更糟。
>
> **缓存 5 秒**（`CacheStore`，写后立刻删 key）：每个请求都要判一次，直查等于把开关变成压测工具；
> 多实例最多 5 秒收敛。读不到开关时按"全部启用"处理——库抖动不该让整站变维护页。
>
> 新增功能必须同步两处：`FeatureCatalog.ALL`（清单与父子）与 `FeatureCatalog.RULES`（路径映射），
> 否则开关对它是无效的。

### 操作审计：写全五个字段（v5.76）

后台写操作统一由 `AdminOperationLogger` 落 `sys_operation_log`。一条好日志要回答
「谁 / 什么时候 / 对什么对象 / 做了什么 / 从什么变成什么」，因此五个字段都要写：

| 字段 | 口径 |
|---|---|
| `operation_type` | 只能是 `AuditActions` 登记过的类型码，与前端 `OperationType` / `TYPE_META` 一一对应；未登记写入时告警 |
| `target_type` | 只能用 `AuditTarget` 的词表（账号 / 管理员 / 资产 / 线索 / 委托 / 法拍场次…），不要再造同义词 |
| `target_name` | 业务对象展示名：账号名、挂牌标题、委托单号、线索号 + 联系人 |
| `operation` + `params` | 前者是人话动作，后者是结构化参数；列表展示时合成「动作（参数）」 |
| `before_value` / `after_value` | **中文**前后值，如「待处理 → 跟进中」「已上架 → 已下架」，不写 `NEW → FOLLOWING` |

推荐写法（字段多，链式比 9 个位置参数更难写错）：

```java
operationLogger.entry(actor, "资产", AuditActions.OFFLINE_ASSET)
        .target(AuditTarget.ASSET, listing.getTitle())
        .detail("下架原因：" + reason)
        .diff("已上架", "已下架")
        .write();
```

> **批量操作只留一条汇总**：逐条写 `DELETE_ASSET` 会把审计淹没，批量删除写一条
> `BATCH_ASSET` + 条数即可。系统自动触发（定时任务）不记到管理员名下。

### 动态口令（TOTP）绑定与备用恢复码（v5.71 / v5.72）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/me/mfa` | 状态：`bound` / `required` / `boundAt` / `recoveryRemaining` |
| POST | `/api/admin/me/mfa/secret` | 生成密钥，返回 `secret` 与 `otpauthUri`（此时**未绑定**） |
| POST | `/api/admin/me/mfa/bind` | 提交 6 位口令完成绑定，**同时签发 8 个一次性恢复码**（响应 `{recoveryCodes}`，明文只此一次） |
| DELETE | `/api/admin/me/mfa` | 解绑（需当前口令），**恢复码一并清空** |
| GET | `/api/admin/me/mfa/recovery` | 剩余恢复码数量 |
| POST | `/api/admin/me/mfa/recovery` | 重新生成（需当前口令或一个未使用的恢复码），旧批立即作废 |

> **需要动态口令的操作**：重置他人密码（`POST /{id}/reset-password`）、**修改管理员**（`PUT /api/admin/accounts/{id}`，
> 含层级/模块权限/数据范围）、**删除管理员**（`DELETE /api/admin/accounts/{id}`）、发起敏感操作复核（`POST /api/admin/approvals`）。删除的请求体是可选的 `{mfaCode}`：
> 策略关闭时可以整个省略；复核执行器走 `deleteDirect`，不再重复校验（否则"批完还要批"）。
>
> **前端绑定方式**：二维码。`otpauth` URI 由前端用 `qrcode-generator`（vendoring 在 `src/vendor/`，
> 零依赖）编码成 SVG data URL，手机扫码直接添加；扫不了可展开手动输入密钥。
>
> **恢复码口径**：`XXXX-XXXX`，只存 `sha256(accountId:code)`，一次性；用条件更新
> `used_at IS NULL` 消费，并发下只有一个请求成功。敏感操作校验时**按格式分流**——
> 6 位纯数字走 TOTP，其它按恢复码处理并写 `MFA_RECOVERY_USED` 审计。解绑会连恢复码一起删，
> 因为它是绕过 TOTP 的旁路，留着等于绑定白解。
>
> ⚠️ **新增这张表后必须重跑 `db/grants.sql`**：`asset_app` 是逐表授权，
> 新表没有权限时表现为接口 500（`SELECT command denied`），本轮就踩了一次。

### 安全策略 / 动态口令 / 双人复核（v5.54）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/security-policy` | 读取策略（`ADMIN` 权限即可读） |
| PUT | `/api/admin/security-policy` | 修改策略（**仅 SYSTEM**；只传要改的项，越界 400） |
| GET | `/api/admin/me/mfa` | 我的动态口令状态（`bound` / `required`） |
| POST | `/api/admin/me/mfa/secret` | 生成 TOTP 密钥，返回 `{secret, otpauthUri}`（此时**尚未绑定**） |
| POST | `/api/admin/me/mfa/bind` | 用 6 位口令完成绑定 |
| DELETE | `/api/admin/me/mfa` | 解绑（需再输一次有效口令） |
| GET | `/api/admin/approvals` | 复核单列表（顺手把超期 PENDING 置 EXPIRED） |
| GET | `/api/admin/approvals/pending-count` | 待复核数量 |
| POST | `/api/admin/approvals` | 发起复核（`action` / `targetId` / `payload` / `mfaCode`） |
| POST | `/api/admin/approvals/{id}/review` | 批准（**即执行**）或驳回 |
| POST | `/api/admin/approvals/{id}/cancel` | 撤回（仅本人、仅 PENDING） |

> **策略是服务端唯一事实源**：登录锁定、IP 限流、密码强度、MFA 与双人复核开关都现读 `sys_security_policy`，
> 改完立即生效。只有系统管理员能改——让运营改等于给业务方一把关掉审计的钥匙。越界值直接 400，不静默截断。
>
> **TOTP 是真实算法**（RFC 6238，6 位 / 30 秒 / ±1 时间片），密钥 AES-GCM 加密存 `sys_user.mfa_secret`。
> `mfa_bound_at` 为空表示"生成了密钥但没验证过"，**不能拿来校验**（否则点一下生成就等于完成了两步验证）。
> 只作用于本人：不提供"给他人重置口令"的接口，那等于给绕过二次验证开后门。
>
> **双人复核三条**：发起人不能自批；批准即由服务端事务执行并把结果写回单据（失败记 `FAILED` + 原因，不静默成功）；
> 密码类参数以密文存 `payload_json`，执行完立即清空。策略关掉双人复核后不允许再发起。

### 定时任务（v5.51）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/jobs` | 调度状态（`enabled` / `cron` / `trashRetentionDays` / 五项开关 / `lastRun`），权限点 `ADMIN` |
| POST | `/api/admin/jobs/run` | 手动执行，`{"job":"lockExpired"}` 只跑一个、不传 `job` 跑全部；未知任务 400 |

五个任务：`consignmentExpired`（委托撤回满 3 天软删除 + 站内信）、`trashExpired`（回收站超保留期物理删除）、
`lockExpired`（锁定超 24 小时回到在售）、`permissionExpired`（**只读统计已过期授权**，生效判定仍在 `AdminPrincipal`，
不清空 `permissions_json`）、`auctionReminder`（开拍前 3 天全局补推，按 `(user, listing, auction_time)` 幂等）。

> **三条工程约束**：① 单个任务抛异常不影响其余（各自 try/catch）；② 全部幂等，重复执行不产生重复数据；
> ③ **只在有处理量或出错时写一条 `JOB_RUN` 汇总审计**——空跑也写会让日志表每 5 分钟多 5 条噪声。
> 新增任务一律挂到 `ScheduledJobService.runAll` 的 Runner 上（同时补进 `JOB_NAMES` 与单项开关），不要再散写 `@Scheduled`。

> 企业资质申请队列、安全策略服务端化、TOTP 与双人复核、文件服务、回收站彻底删除、会话吊销等**均已实现**。
> 接口全集以 `/swagger-ui.html` 为准，业务规则见 `docs/02-业务规则与状态机.md`。

## 三、配置说明

| 配置项 | 默认值 | 说明 |
|---|---|---|
| 服务端口 | 8081 | 环境变量 `SERVER_PORT`（本机 8080 被 Steam 占用） |
| 数据库 | `127.0.0.1:3306/asset_platform` | `DB_HOST/DB_PORT/DB_NAME/DB_USER/DB_PASSWORD` |
| JWT 密钥 | 开发用默认值 | 生产必须用 `JWT_SECRET` 覆盖 |
| 敏感字段加密密钥 | 开发用默认值 | **生产必须用 `CRYPTO_SECRET` 覆盖**（对应 `app.crypto.secret`）；用于身份证号 AES-GCM 加密，换密钥会导致已存密文解不开 |
| 上传目录 | `G:/资产管理网/upload` | 环境变量 `UPLOAD_PATH` |
| 跨域来源 | `http://localhost:5173` | 环境变量 `CORS_ALLOWED_ORIGINS` |
| 定时任务 | 开启，每 5 分钟 | `JOBS_ENABLED=true` / `JOBS_CRON=0 */5 * * * *`；五项任务可单独用 `JOB_*` 关停，回收站保留天数 `TRASH_RETENTION_DAYS=30` |

敏感配置通过环境变量注入，模板见根目录 `.env.example`。

---

## 四、目录结构

```
backend/
├─ pom.xml
└─ src/
   ├─ main/
   │  ├─ java/com/asset/
   │  │  ├─ AssetPlatformApplication.java   启动类
   │  │  └─ common/controller/              通用控制器（健康检查）
   │  └─ resources/
   │     ├─ application.yml                 主配置
   │     ├─ application-dev.yml             开发环境
   │     ├─ application-prod.yml            生产环境
   │     └─ db/
   │        ├─ schema.sql                   建表脚本（37 张表，幂等）
   │        └─ demo/                        ⚠️ 仅演示/测试，禁止生产执行
   │           ├─ data.sql                  示例账号 / 资产 / 线索种子
   │           └─ region-seed.sql           3351 条国标三级区划
   └─ test/java/com/asset/                  单元测试
```

> 业务包（`asset` / `listing` / `lead` / `auction` / `system`）在后续步骤（S3~S6）逐步补充。

---

## 五、常见问题

**Q：启动报 `Access denied for user 'root'@'localhost'`**
A：你的 MySQL root 有密码。设置环境变量 `DB_PASSWORD`，或修改 `application-dev.yml`。

**Q：启动报 `Unknown database 'asset_platform'`**
A：检查 JDBC URL 是否保留了 `createDatabaseIfNotExist=true`。

**Q：Maven 报 `Could not resolve dependencies`**
A：加 `-o` 用离线模式；若确实缺依赖，去掉 `-o` 联网解析一次（需要能访问 Maven 中央仓库或阿里云镜像）。

**Q：中文乱码**
A：确认库表字符集为 `utf8mb4`（脚本已指定），IDEA 文件编码设为 UTF-8，`.sql` 文件读取时用 `-Encoding UTF8`。

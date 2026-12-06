# E.20-N：Claim Review 前端 × 真实 MySQL 端到端验证

## 最终状态：**PASS**（12/12 步骤，含 N-1～N-8）

真实 Chrome（Playwright 驱动，headless）+ 真实 Vue 页面 + 真实 Spring Boot（`persistence=jdbc`）+ 真实 MySQL（3308 / `jobpilot_test` / V19）。
两个用户、四套父数据全部通过**真实 HTTP API** 创建（注册 → 登录 → 事实 → 确认 → 职位 → 申请 → 材料版本 → 引用快照 → 复核任务），
页面操作用真实点击完成；数据库核对独立用 SQL 读取。测试后核心表逐项回到基线、`e20n-*` 残留 **0**、Flyway `installed_on` 未变。

**生产代码零改动**，未新增任何项目依赖（浏览器驱动来自本机已装的 playwright-cli 工具包）。

---

## 一、A. 前后端调用链（实测）

```
Vue 页面 (web/dist)  →  axios (src/api/http.ts, baseURL=/api/v1)
   → 同源 HTTP  http://127.0.0.1:15173/api/v1/**
   → 测试静态服务（同源反代，仅本阶段）→ http://127.0.0.1:18082
   → JwtAuthenticationFilter（Authorization: Bearer <accessToken>）
   → ClaimReviewController（/api/v1/claim-reviews）
   → ClaimReviewService → ClaimReviewJdbcRepository（@Transactional）
   → MySQL 127.0.0.1:3308 / jobpilot_test
```

| 项 | 实测 |
|---|---|
| 页面/路由 | `/reviews`（`ReviewListView.vue`，`meta.requiresAuth`）、`/reviews/:taskId`（`ReviewDetailView.vue`） |
| 列表 API | `GET /api/v1/claim-reviews?status&page&pageSize` → `{items:[TaskView],total,page,pageSize}` |
| 详情 API | `GET /api/v1/claim-reviews/{taskId}` → `{task, records[], familyLatestVersionNo}` |
| 提交 API | `POST /api/v1/claim-reviews/{taskId}/records`，**请求体只有 `status` + `note`** |
| 认证 | `POST /api/v1/auth/sessions`（201，返回 accessToken + `Set-Cookie: jp_refresh`，HttpOnly/Strict/Secure/Path=/api/v1/auth）；access token 仅存内存，刷新页面靠 refresh cookie 轮换恢复 |
| 用户身份 | 后端 `CurrentUserProvider.requireCurrentUserId()` 从 JWT 认证上下文取，**前端不传 userId** |
| 错误映射 | 40412 复核任务不存在 / 40912 重复待复核 / 40001 参数或业务校验 / 40906 状态冲突 / 40409 申请不可见 |
| 状态更新 | 只有真实 200 才更新本地状态（无乐观更新）；终态后 `isOpen=false` → 表单隐藏 |
| 同源方案 | `vite.config.ts` **无 proxy**、后端**无 CORS** → 本阶段加了同源静态服务（见 §C），生产配置未改 |

**契约核对结论**：`SubmitReviewRequest(status, note)` **不含 revision**——所以"客户端拿旧 revision 提交被拒"在当前契约下**不可表达**（见 §二 N-6 与 §六 Q-2）。

---

## 二、B. 测试覆盖（N-1～N-8）

**执行方式**：`node web/scripts/e20n-e2e.mjs`（Chromium `channel=chrome`，headless；每用户独立 BrowserContext）。
**结果**：`PASS=12 FAIL=0`，RUN_ID `20261204084947-4da03f`，全程 53 条前端 API 调用（200×49 / 201×3 / 404×2，后者即两次越权/不存在访问）。

| 场景 | 实际执行 | 请求/响应证据 | 数据库核对 | 结果 |
|---|---|---|---|---|
| **N-1** 列表加载 | 登录页真实输入 → 跳 `/reviews` → 3 行；点「已复核」筛出空态 | `GET /claim-reviews` 200；行内含 3 个 claimId、材料版本号 | A 的 pending 任务 = 3 | **PASS** |
| **N-2** 详情展示 | 点行内 `#46` 链接 → 详情页 | `GET /claim-reviews/46` 200；页面含 claimId、族、`#1006`、`v2`、`versionId 1581`、`r0`、`尚无复核结论`、`族最新 v1 · 本任务引用 v1` | 行 `pending / 0 / 1581 / 2 / claimId` 与页面一致 | **PASS** |
| **N-3a** 提交「材料需要更新」 | 选结论 + 填说明 + 点「提交结论」 | `POST /claim-reviews/46/records` 200；页面 `r1`、`历史记录（只读，共 1 条）`、`任务已完成（需要更新）` | `status=needs_update, revision=1, reviewed_by=A`；records 1 条 `r1/needs_update` | **PASS** |
| **N-3b** 提交「已复核」 | 打开第二任务 → 提交 | 200；`任务已完成（已复核）` | `status=reviewed, revision=1` | **PASS** |
| **N-4** 终态与新一轮 | 回到终态任务：**提交按钮不存在**；用 API 发起新一轮 → 列表出现新 pending | `GET /claim-reviews` 200 | 旧任务 `needs_update/1` 未变；新任务 `pending/0` | **PASS** |
| **N-5** 非法输入/拒绝 | ①深链 `/reviews/999000111` → 页面错误提示；②`textarea[maxlength=1000]`；③API `status=pending`；④API note 1001 字 | ①`复核任务不存在（请求 ID：…）`；③④ 均 `code=40001` | 两次拒绝后任务仍 `pending/0`、records 0（无半成品） | **PASS** |
| **N-6** 两会话同任务 | 两个独立 Context 各自登录，均打开同一任务（都是 `r0`）→ 会话1 提交 → 会话2 旧页面提交 | 会话1 `r0→r1`；会话2 `r0→r2`；`POST …/records` 200×2 | `GROUP_CONCAT(revision)=1,2`、`COUNT=2`、`COUNT(DISTINCT)=2`；任务 `r2` | **PASS**（见 Q-2） |
| **N-7** 多租户隔离 | B 登录 → 列表仅 1 行（自己的）；B 深链 A 的任务；B 用 API 提交 A 的任务 | 列表无 A 的 claimId；`GET /claim-reviews/43` **404**；`POST …/records` **40412** | A 的任务 `r2`、records 2 条未变 | **PASS** |
| **N-8** 刷新与会话恢复 | 详情页按 F5 → 仍 `r2` / 2 条历史；另开无 cookie 上下文访问 `/reviews` | 轮换 `POST /auth/sessions/rotations` 200；匿名访问跳 `/login` | 数据未变 | **PASS** |
| N-0 / N-0b / N-0c（前置） | 库身份、注册+登录、纯 API 造 4 套父数据 | 注册 201、登录 201、`user_sessions` 2 条起 | 见 §D | **PASS** |

**分类**：PASS **12** / FAIL **0** / ERROR **0** / BLOCKED **0** / SKIPPED **0**；
**NOT_APPLICABLE 1**：N-6 的"旧 revision 被拒"（DTO 无 revision 字段，契约上不存在该入口）；
**NOT_RUN 1**：UI 触发 40906（并发同时提交）——两台会话顺序提交不会产生冲突，确定性制造需服务端钩子，未做。

---

## 三、C. 文件变更

| 文件 | 类型 | 说明 | SHA-256 |
|---|---|---|---|
| `web/scripts/e20n-static-server.mjs` | **新增**（120 行） | 同源静态服务 + `/api/v1` 反向代理（仅 `node:http`，零依赖；测试脚手架） | `f7df40daa220500ca01eba5e849fe8054c93d9faa3874cf27144f8ef8c59ee7c` |
| `web/scripts/e20n-e2e.mjs` | **新增**（613 行） | E2E 执行器：API 造数 + 浏览器操作 + SQL 核对 + 定向清理 | `afa463b789e7d4c2d469c96855a20cad93d2b4135950560eaadfa0236e19417e` |
| `web/dist/**` | 构建产物 | `npm run build` 重建（被 `.gitignore` 忽略） | — |

- **生产代码**：`server/src/main/**`、`web/src/**`、`vite.config.ts`、`package.json` **零改动**。
- **依赖**：`package.json` / `package-lock.json` 未变；浏览器驱动从本机已装的 `playwright-cli` 工具包 `require`，**未安装到项目**。
- **备份/diff**：新增文件，无覆盖、无备份需求。

---

## 四、D. 数据库安全

| 项 | 实测 |
|---|---|
| 实例 | `jobpilot_test` / `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` / `865b102e5916` / `8.4.13` / `+00:00` |
| Flyway | **19/19 成功**，`MAX(installed_on)=2026-12-04 08:09:20`（测试前后一致） |
| 后端日志 | `grep -ci "flyway\|migrat"` = **0**；`DatabaseVersionGuard passed`（8.4.13 / +00:00） |
| 连接端口 | 仅 `DB_PORT=3308`；`spring.flyway.enabled=false`；无 3306/3307 连接 |

**核心表行数（测试前 → 测试后）**

| 表 | 前 | 后 |
|---|---|---|
| `claim_review_tasks` / `claim_review_records` | 0 / 0 | **0 / 0** |
| `users` / `jobs` / `applications` / `application_versions` | 198 / 44 / 2 / 52 | **198 / 44 / 2 / 52** |
| `generation_claim_refs` / `claims` / `claim_evidence` / `action_logs` | 0 / 4 / 2 / 3 | **0 / 4 / 2 / 3** |
| `approvals` / `resumes` / `resume_versions` / `user_sessions` | 1 / 53 / 45 / 45 | **1 / 53 / 45 / 45** |

**定向清理（只按本轮 RUN_ID 用户，逐表记录影响行数）**

`records 4 → tasks 5 → refs 4 → versions 8 → applications 4 → job_field_provenance 20 → jobs 4 → claim_evidence 4 → claims 4 → action_logs 4 → user_profiles 0 → user_sessions 17 → users 2`；
二次核对 `e20n-*` 用户 = **0**，RUN_ID 残留 = **0**。无全表 DELETE / TRUNCATE / DROP。

---

## 五、E. 环境状态

| 项 | 结果 |
|---|---|
| 后端进程 | PID 23520 已停止（`taskkill`），18082 已释放 |
| 静态服务 | PID 20952 已停止，15173 已释放 |
| 浏览器 | 所有 BrowserContext + Chromium 已 `close()`（脚本 finally 中执行） |
| 环境变量 | 仅子 shell/子进程内；新 shell 无 `DB_PORT/DB_NAME/DB_PASSWORD` |
| Docker | `jobpilot-mysql-test` healthy、`RestartCount=0`、`StartedAt` 未变（未启停/未重启） |
| `.env.test` | 未修改（mtime `2026-12-03 18:23`） |
| 默认配置 | `application.yml` `app.persistence.mode: memory` 原样（mtime `2026-11-29 17:06`）；运行时用 `--app.persistence.mode=jdbc --spring.flyway.enabled=false` 覆盖 |
| ADR / V1–V19 | 未修改 |
| Git | 0 commit，11 项未跟踪（与阶段开始一致），无 commit / push |

---

## 六、问题与偏差（必须知晓）

- **Q-1（基建现状）**：项目**没有**浏览器 E2E 基建（仅 `scripts/check-routes.test.mjs` 这类 node:test 单测）。按任务书要求未引入 Playwright/Cypress 依赖，改用本机已装的 `playwright-cli` 内含的 `playwright` 模块 + 系统 Chrome；同时因为**前端无 vite proxy、后端无 CORS**，另加了一个零依赖的同源静态服务。两者均为测试脚手架，`web/src` 与 `vite.config.ts` 未动。
- **Q-2（契约事实，影响 N-6 结论）**：提交 DTO 只有 `status`/`note`，**没有 revision**；`revision` 完全由服务端读取当前值 +1。因此：
  - "第二个会话用旧 revision 提交被拒绝"**在当前契约下不可能发生**——实测第二会话基于旧页面（显示 r0）提交仍成功，落库为 `r2`，历史 `1,2` 唯一且连续；
  - 真正的冲突只可能来自**并发同时提交**（服务层乐观锁 + 3 次重试后 40906），前端已有 40906 分支（刷新并保留说明），但无法确定性触发 → **NOT_RUN**。
  - 这两点不是缺陷，是"客户端不持有 revision"的必然结果；如需"乐观并发校验"，属产品决策，需单独立项。
- **Q-3（发现的真实业务规则）**：`POST /claim-reviews` 的前置校验会拒绝**未确认**的事实（引用快照接口返回 42206「该事实不可引用：需为已确认且最新版本的事实」）。首轮 harness 因未先调用 `POST /claims/{id}/confirmation` 而失败，改为"创建事实 → 确认 → 再引用"后通过。**这是正确的业务约束，不是缺陷**。
- **Q-4（观测到的会话轮换边界）**：连续两次全量加载（`goto` 后立刻 `reload`，间隔 <100ms）会让两次会话恢复抢同一个 refresh token，第二次得到 **40901**（服务端单次使用轮换的并发保护），前端重试一次仍失败 → 退回登录页。正常用户操作（页面渲染完成后再按 F5）不受影响，本轮按真实操作时序执行并通过。**未改任何代码**，如需容忍"极速连点刷新"属后续产品决策。
- **Q-5（UI 文案过时，未修）**：`LoginView.vue` 仍写着"当前环境尚未部署数据库与生产密钥，登录会得到 503"，`RegisterView.vue` 同样有类似提示；实测登录/注册均正常（201）。属文案缺陷，按"不得修改生产代码"未动。
- **Q-6（清理顺序踩坑）**：`job_field_provenance` 引用 `jobs`、`user_sessions` 有自引用外键 `fk_session_prev`，首轮清理顺序错误导致 2 个用户残留；已按真实 FK 逆序（sessions 用 `ORDER BY id DESC`）修正，残留在同一轮内定向清除（5 provenance / 1 job / 2 users），**未触碰其他历史数据**。

---

## 七、结论

| 验收点 | 结果 |
|---|---|
| 前端能加载复核列表（含空态/筛选） | **PASS**（N-1） |
| 前端能打开详情并展示 Claim/申请/材料版本/revision/历史 | **PASS**（N-2） |
| 合法结论提交并真实落库（两种结论） | **PASS**（N-3a/N-3b） |
| 重复提交与终态、新一轮复核 | **PASS**（N-4） |
| 非法输入与业务拒绝（40001/40412） | **PASS**（N-5） |
| revision 契约与两会话行为 | **PASS**（N-6，含 Q-2 契约说明；40906 分支 NOT_RUN） |
| 多租户隔离（列表/详情/提交/数据不变） | **PASS**（N-7） |
| 刷新与会话恢复、匿名跳登录 | **PASS**（N-8） |
| 零残留、基线复原、Flyway 未迁移、无 DDL | **PASS** |

**状态：PASS。** 完成本阶段即停止：未进入下一阶段、未修改生产代码、未 commit / push。

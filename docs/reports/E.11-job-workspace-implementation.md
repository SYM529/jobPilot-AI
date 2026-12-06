# E.11：Job Workspace & Job Management 实施报告

- 阶段：E.11（直接代码实施，非设计阶段）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`
- 执行时间：2026-11-30 19:28–20:05（GMT+8）
- 环境：Docker **未启动**；**未连接数据库、未执行任何 SQL、未运行 Flyway**
- 结果：后端全量 **1120 运行 / 1043 通过 / 0 失败 / 0 错误 / 77 跳过**；前端 `vue-tsc` 与 `vite build` 通过。
  冻结边界未被触碰（V1–V18 逐字节一致、无 V19、ADR 未变、`persistence=memory` / `reliable=false` 保持、Git 仍 0 提交）。

---

## 1. 功能完成清单

| 编号 | 功能 | 状态 | 说明 |
|---|---|---|---|
| **E11-1** | 求职工作台首页 | **完成** | 新增 `GET /api/v1/dashboard/summary`（职位总数/进行中/已有匹配/高匹配/待处理材料）+ 首页"职位概览"卡片 + 最近更新职位 + 最近匹配结果；`/dashboard` 作为 `/` 的别名。**"待查看职位"无正式口径 → 显式说明而不伪造数字**。 |
| **E11-2** | 职位管理中心 | **完成（删除除外）** | 分页、状态筛选、**关键词检索（职位名/公司名，后端执行）**、空态/错误态、重复点击防抖（loading 锁）、详情/新建/编辑均可用。**删除未实现**：D.2.4 只有 `deleted_at` 软删除列，没有删除 API 与业务规则，按"设计未明确支持则不擅自实现"处理（归档用 `lifecycle_status=closed`，已支持）。 |
| **E11-3** | 职位新增与编辑 | **完成** | 沿用既有 `POST /jobs`、`PUT /jobs/{id}`、`PUT /jobs/{id}/status`；前后端双重校验（必填/长度）、保存失败保留输入、`source_type=user_edit` 留痕、不冒充平台验证。 |
| **E11-4** | 职位详情与 AI 匹配结果 | **完成** | 新增页面 `/jobs/:jobId`：基本信息 + 完整 JD + 字段来源 + 最近匹配（分数/整体判定/五类逐条分组/证据可追溯到 claim、evidence）。**不重算分数、不合并 insufficient 与 not_matched**。 |
| **E11-5** | 从职位进入定制材料流程 | **完成** | 新增 `POST /api/v1/applications/by-job/{jobId}`（幂等取用申请）+ 详情页"为此职位生成求职材料"按钮 → 跳转既有材料审查页；**复用**既有 Application/Claim 准入/生成/Approval，无第二套实现。 |

---

## 2. 新增 / 修改文件清单

### 2.1 新增（9）

| # | 文件 | 作用 |
|---|---|---|
| 1 | `server/.../dashboard/repository/DashboardRepository.java` | 工作台只读计数端口（口径写在 javadoc） |
| 2 | `server/.../dashboard/repository/JdbcDashboardRepository.java` | 5 条聚合 SQL（全部带 `user_id`） |
| 3 | `server/.../dashboard/service/DashboardService.java` | 透传计数 + 口径标识 |
| 4 | `server/.../dashboard/web/DashboardController.java` | `GET /api/v1/dashboard/summary` |
| 5 | `server/.../dashboard/config/DashboardConfiguration.java` | Service Bean |
| 6 | `server/src/test/.../dashboard/service/DashboardServiceTest.java` | 4 例（透传/口径/空数据/非法 userId） |
| 7 | `server/src/test/.../dashboard/repository/DashboardSqlContractTest.java` | 3 例（只读+租户+无分数阈值） |
| 8 | `web/src/api/dashboard.ts` | 工作台 API 客户端 + 口径文案映射 |
| 9 | `web/src/views/JobDetailView.vue` | 职位详情 + 匹配面板 + 材料入口 |

### 2.2 修改（15 个已备份，其中 1 个实际未改）

| # | 文件 | 变更 |
|---|---|---|
| 1 | `job/repository/JobRepository.java` | `Query` 增 `keyword`（含转义约定 javadoc） |
| 2 | `job/repository/JdbcJobRepository.java` | 关键词 LIKE 过滤 + `likePattern` 转义 |
| 3 | `job/service/JobService.java` | `list` 重载加 `keyword`、长度上限校验 |
| 4 | `job/web/JobController.java` | `GET /jobs` 增 `keyword` 参数 |
| 5 | `job/config/JobConfiguration.java` | **备份但未改动**（哈希未变，见 §3） |
| 6 | `application/service/ApplicationService.java` | 新增 `ensureForJob` + `EnsuredApplication` |
| 7 | `application/web/ApplicationController.java` | 新增 `POST /applications/by-job/{jobId}` + `EnsureForJobView` |
| 8 | `test/.../job/repository/InMemoryJobRepository.java` | 关键词过滤（与 JDBC 同语义） |
| 9 | `test/.../job/repository/JdbcJobRepositoryTest.java` | `Query` 构造补第 6 参数 |
| 10 | `test/.../job/service/JobServiceTest.java` | +3 例关键词用例 |
| 11 | `web/src/api/jobs.ts` | `listJobs` 增 `keyword` |
| 12 | `web/src/api/applications.ts` | `ensureApplicationForJob` |
| 13 | `web/src/views/HomeView.vue` | 职位概览 + 最近职位/最近匹配 |
| 14 | `web/src/views/JobsView.vue` | 关键词搜索 + 详情页入口 |
| 15 | `web/src/router/index.ts` | `/dashboard` 别名 + `/jobs/:jobId` 路由 |

> **未新增任何数据库迁移**；未新增结构化字段；未新增依赖（`pom.xml` / `package.json` 均未改）。

---

## 3. 文件备份与 SHA-256

备份目录：`backups/E11-20261130T112910Z/`（**15 个文件**，改前状态，未覆盖任何历史备份）

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| JobRepository.java | `395f5bd76a295f5fa0d8bcff6fa163461db09007e6a8f329a0bec73a9d473ce8` | `b777e8eac13265d69280ed045bd6b743b23bef1a50d002a4992ac94bef4a2cc2` | 13 |
| JdbcJobRepository.java | `48e3caff72550b91ac1090b7b311569d7225f609666a260cabdf07fb3af9df58` | `82759b4706d0b5386a1e2be69fc1c9ba60dd7cf24f7593ab551ae37272983bef` | 48 |
| JobService.java | `a52e8f308fa63afd5d307d73ed939f56d667ef4af9bc3bd6ec9c85fe321b294e` | `f219537dd111d896efbb8894a2f59224497d780bfee28e66f1871ae0254c9f5f` | 36 |
| JobController.java | `182d64242c5ebe0dc4f46bdf2f35fa1467582de22134b9e25318ca71a9c67d32` | `95b15e992b57a869ed659ba98a8bdbfd091062cc62f0d8503a2666ad8e8a1066` | 5 |
| JobConfiguration.java | `aa8336c3580ac1dfe31c468f18875c4f4912999a5cd29b9c9cb96a9d60004e3c` | `aa8336c3580ac1dfe31c468f18875c4f4912999a5cd29b9c9cb96a9d60004e3c` | **0（未改）** |
| ApplicationService.java | `28f2e1ba4686d07b8c642c41aad8ee6fbd67ee9d297e071b2615e87836b811fb` | `1333241957abc44c98c4190b563e31bfe7f10a444b689b5faee6dc9d8a971149` | 47 |
| ApplicationController.java | `ecec411f1620285114ac2a1c9ebf6878c67e3204d12a013750ff19547fd9eae3` | `888545a6a6ebcbe8fd30896ec6038f325de7c5920021b87465b132f5fdecf726` | 34 |
| InMemoryJobRepository.java | `78a1b8d1f6de59dbc361d82ecd6908d171cefbccf66b8d8ff67f6d818ebfd556` | `0dd581465ea51dad3510e8bb238920d22f4dba9d1cc52889cbcf51ea2a7590d5` | 7 |
| JdbcJobRepositoryTest.java | `a4f2395377fa5ff7371d11f29bd6c321f67cf5928b73c249c635f917dc43e449` | `70d94e43c8b5c6e9d03e23efbaf63081f5062da8bd9b32763c71d440c5b34eef` | 8 |
| JobServiceTest.java | `6eebdca5cb92177c1ac945202b974a321b14d15b5b0acb441047937a9524cf7f` | `c07543c994bac6684dc18c0a7966a328696215dc4ec2e6180c0b66b4c896f716` | 56 |
| jobs.ts | `e12a93026ba8f058cec69b220013fa8076e029349488392b43c924acadec60e3` | `b87ca7fe803357918f4c41d473cb9d7770f64de859d4cf9c9cdaf24cb0fc9a13` | 2 |
| applications.ts | `55944fe84985dead8c6f23b4781ef5e413208b7e5b48d515592143a84c0c5328` | `d806fac3587dc40cb9e352018aed7c2b7361eda6d567a1c7e9fdcdbea954789b` | 21 |
| HomeView.vue | `7c53d2715cba85605e165a5b26c366a34873bd036b7efb05c9e827f98b6bcfe2` | `881bb7bb07e0dcf2fd143122b2cf82da30c3d0c99e34222800a5f575b0ecfcbb` | 236 |
| JobsView.vue | `ade17ace485c047cea9cf7f7b15422afaaedbc7176ce146ffa5670a1779cb0ad` | `a140516fb54e1bdd3fc50a0d08cd6c8e429d12ec9c7e9595caac3c20a8461fba` | 36 |
| router/index.ts | `a090f95d6bd1c3ca6152c9b17fba4c108b1fce3087e4452a0485d15109ac44c2` | `b9b7872a498a6a32a83c237154326a2c44e77c25273596507851c18ef513c161` | 11 |

新增文件（无 BEFORE）：

| 文件 | AFTER | 行数 |
|---|---|---|
| DashboardRepository.java | `cd392a803440bf9f51c64562d6849e9640647b48a93b727a7c7490871414a7f5` | 49 |
| JdbcDashboardRepository.java | `ece98791085cc1176d26d993f8e134e31daf083f89f79ebb92290b0fb7df786d` | 87 |
| DashboardService.java | `e5622aa3a3bc4442a1f0fab41de125a064f71452ab607a03b59797dfe86e0959` | 47 |
| DashboardController.java | `246eaf9f44f535e1e28b469f46bffad1211b529847f0724545277721dc16893f` | 72 |
| DashboardConfiguration.java | `41099c1641dde33998f973f4fd96e531ddb33e12f8ceeb93f09ed02647d09893` | 17 |
| DashboardServiceTest.java | `6d932e700d6265cdc90d688bfd6f29329970c658e7a9e703b9063369cdee4c24` | 97 |
| DashboardSqlContractTest.java | `e6cf664501f2eb6f0574de8ecba1e796df8356f87fda6d707fed83aa9970a5f4` | 72 |
| dashboard.ts | `750b28ca36ba8132ab98d6fc0569d05e817f2527419f55f25fd1ee7e6b9de3a0` | 35 |
| JobDetailView.vue | `d6a973889f222c7ca85317deddc96bd069540505223f4f586575de5ac9adcf49` | 480 |

> `JobConfiguration.java` 备份是预防性操作，实际未修改（哈希相同）。如不需要可丢弃该备份，不构成"改了但没记"。

---

## 4. 新增 API 清单

### 4.1 `GET /api/v1/dashboard/summary`

请求：无参数（userId 来自认证上下文）。响应：

```json
{
  "code": 0,
  "message": "OK",
  "data": {
    "jobTotal": 12,
    "jobActive": 9,
    "jobClosed": 2,
    "jobMatched": 5,
    "jobHighMatch": 3,
    "matchTotal": 21,
    "applicationDraft": 4,
    "highMatchRule": "latest_match_verdict_matched"
  },
  "timestamp": "2026-11-30T12:00:00.000Z",
  "requestId": "…"
}
```

口径（服务端固定，前端不改写）：

| 字段 | 口径 |
|---|---|
| `jobTotal` | `jobs` 未软删除条数 |
| `jobActive` / `jobClosed` | `lifecycle_status = active / closed` |
| `jobMatched` | `job_matches` 中去重后的 `job_id` 数 |
| `jobHighMatch` | **每个职位最新一次匹配**的 `verdict = 'matched'`——**不使用任何分数阈值** |
| `matchTotal` | 匹配记录总数 |
| `applicationDraft` | 状态 `drafted` 的申请数（材料待处理） |

### 4.2 `POST /api/v1/applications/by-job/{jobId}`

请求：无 body。响应（幂等，始终 200）：

```json
{ "code": 0, "message": "OK",
  "data": { "applicationId": 42, "jobId": 7, "status": "drafted", "created": false },
  "timestamp": "…", "requestId": "…" }
```

- 职位不存在/非本人 → `404 40405`；不存在性不泄露。
- `created=false` 表示复用了既有申请（`uk_applications_user_job`）；并发落败方同样返回既有记录。

### 4.3 `GET /api/v1/jobs?...&keyword=`

新增可选参数 `keyword`（≤100 字符，超出 400 40001）。在 `title` / `company` 上做包含匹配，`%`/`_`/`\` 已转义；`total` 为过滤后真实总数。

```json
{ "data": { "items": [...], "page": 1, "pageSize": 20, "total": 2, "totalPages": 1 } }
```

---

## 5. 页面与路由清单

| 路由 | 页面 | 状态 |
|---|---|---|
| `/`（别名 `/dashboard`） | `HomeView.vue`（工作台，新增职位概览区） | 完成 |
| `/jobs` | `JobsView.vue`（列表 + 关键词 + 内联新增/编辑/详情） | 完成 |
| `/jobs/:jobId` | `JobDetailView.vue`（**新增**：详情 + 匹配 + 材料入口） | 完成 |
| `/applications/:applicationId` | 既有材料审查页（E.10-C 已交付） | 复用 |
| `/matches` | 既有匹配页（完整报告） | 复用 |

**偏差（如实说明）**：产品建议的 `/jobs/new`、`/jobs/:jobId/edit` 未单独建页——本项目既有 `JobsView` 用"卡片内联表单"完成新增与编辑，另建路由会形成两套编辑入口与重复校验。按"优先沿用当前项目实际结构"处理，详情页的新增/编辑仍回到 `/jobs`。

---

## 6. D.2.4 字段映射（jobs / job_field_provenance）

| 界面元素 | 数据库列（V7/V8） | 备注 |
|---|---|---|
| 职位名称 | `jobs.title` | 必填，≤255 |
| 公司 | `jobs.company` / `company_normalized` | 必填；归一化列仅服务端计算 |
| 工作地点 | `jobs.location` | 可空 |
| 薪资 | `jobs.salary_text` | 可空（文本，不解析数值） |
| 职位描述 | `jobs.jd_text` + `jd_text_hash` | 必填；哈希服务端算 |
| 来源平台 | `jobs.source_platform` | 缺省 `manual` |
| 原始链接 | `jobs.source_url` | 可空；**仅在非空时渲染** |
| 状态 | `jobs.lifecycle_status`（active/closed/unknown） | 冻结三值，不扩值 |
| 创建/更新时间 | `jobs.created_at` / `updated_at` | 直接展示 |
| 首次/最近发现 | `jobs.first_seen` / `last_seen` | 详情页展示 |
| 字段来源 | `job_field_provenance`（field_name/source_type/source_ref/version_no/changed_at） | 只展示，不推断 |

**未使用的列**（不为了界面自造语义）：`jobs.raw_payload`、`canonical_url`、`source_job_id`、`dedupe_key`（内部去重）、`deleted_at`（软删除，本阶段无删除入口）。

---

## 7. 多租户隔离实现证据

| 层 | 实现 | 证据 |
|---|---|---|
| 身份来源 | 仅 `CurrentUserProvider.requireCurrentUserId()`；**所有请求 DTO 无 userId 字段** | `DashboardController.summary(HttpServletRequest)` 无 userId 参数；`JobController` 既有模式未变；`EnsureForJobView` 无 userId |
| 职位读 | `JobRepository.findByIdAndUserId` / `findByUserId` | `JobService.requireJob` 统一 40405；`JobServiceTest.isolation` 断言他人 404 |
| 职位列表关键词 | SQL `WHERE user_id = ?` + 关键词 | `JobServiceTest.list_keywordMatchesTitleOrCompany` 断言他人职位（8L）不出现在 7L 的结果里 |
| 工作台计数 | 5 条 SQL 全部 `user_id = ?` | `DashboardSqlContractTest.everyStatementIsReadOnlyAndTenantScoped` 逐条断言 |
| 工作台服务 | 不替换、不推断 userId，非法 id 直接拒绝 | `DashboardServiceTest.summary_rejectsInvalidUserId`（非法参数**不触达仓储**） |
| 职位→申请 | 先校验职位归属再创建 | `ApplicationServiceTest.ensureForJob_rejectsForeignOrMissingJob`（他人职位/不存在 → 40405 且不留申请） |
| 错误语义 | 跨用户与不存在同为 404，不泄露存在性 | 同上 + 既有 `JobServiceTest` / `JobEndpointTest` |

---

## 8. 职位 → 材料生成的调用链

```
用户点击「为此职位生成求职材料」
  → POST /api/v1/applications/by-job/{jobId}          [ApplicationController]
  → ApplicationService.ensureForJob(userId, jobId)    [@Transactional]
      ├─ applications.findByUserIdAndJobId → 命中则 created=false
      ├─ 未命中 → create(jobId, "", null)（既有编排：校验职位归属 40405 → UQ 检查 → 写申请 → 写首版本 drafted）
      └─ 并发 40908 → 回读赢家记录（created=false）
  → 返回 applicationId
  → 前端 router.push(`/applications/{id}`)            [既有 E.10-C 材料审查页]
  → 生成仍走 POST /applications/{id}/generate        [既有 MaterialGenerationService]
      └─ Claim 准入 / 证据锚点校验 / 服务端组装 / 引用快照（未改动）
  → 审批仍走 POST /applications/{id}/approvals        [既有 ApprovalService，N-1/N-7/N-8/N-9 规则未动]
```

**没有**新增材料生成实现、没有前端拼接 Claim、没有绕过准入/审批、没有自动批准或投递。

---

## 9. 测试统计

命令：`cd jobpilot/server && ./mvnw -o test`（Docker 未运行）

| 指标 | 数值 |
|---|---|
| 测试类 | 100 |
| 运行 | **1120** |
| **PASS** | **1043** |
| **FAIL** | **0** |
| **ERROR** | **0** |
| **SKIPPED** | **77** |
| BUILD | **SUCCESS** |

与上一轮（1107/1030/0/0/77）相比：**+13 运行、+13 PASS、跳过数不变**。

| 分类 | 数量 | 说明 |
|---|---|---|
| PASS | 1043 | 含本轮新增 13 例：`JobServiceTest` +3、`DashboardServiceTest` 4、`DashboardSqlContractTest` 3、`ApplicationServiceTest` +3 |
| FAIL / ERROR | 0 | — |
| **BLOCKED** | **27** | 既有真实 MySQL 用例（审批并发 18 + 材料生成 JDBC 6 + 版本上限 3） |
| **NOT_RUN** | 3 项 | ①本轮新增工作台 5 条 SQL 的真实执行（无库）；②浏览器端页面行为；③前端自动化测试（无框架） |

本轮新增/修改类的逐类结果：

| 类 | 运行 | 通过 | 跳过 |
|---|---|---|---|
| `JobServiceTest` | 14 | 14 | 0 |
| `DashboardServiceTest` | 4 | 4 | 0 |
| `DashboardSqlContractTest` | 3 | 3 | 0 |
| `ApplicationServiceTest` | 21 | 21 | 0 |
| `JobEndpointTest` | 9 | 9 | 0 |
| `ApplicationEndpointTest` | 11 | 11 | 0 |
| `JdbcJobRepositoryTest` | 6 | 0 | **6（BLOCKED，真实 MySQL）** |

---

## 10. 前端构建结果

| 检查 | 命令 | 结果 |
|---|---|---|
| TypeScript | `npx vue-tsc --noEmit` | **通过（exit 0）** |
| 构建 | `npm run build` | **通过**（`✓ built in 1.68s`；`index-*.js` 880.62 kB，chunk 体积警告为既有现象） |
| 浏览器运行时 | — | **NOT_RUN**（需后端 + MySQL；Docker 未授权） |
| 前端自动化测试 | — | **NOT_RUN**（项目无测试框架，安装框架属新增依赖，已被禁止） |

---

## 11. V1–V18 SHA-256 对比

18/18 与基线一致（前缀列表）：

`V1 9c1fbb91c2d4` · `V2 b90002ece85a` · `V3 604febdb27ef` · `V4 f53cc1c49b01` · `V5 2a86579f53a2` · `V6 9a78bb865296` · `V7 cf3c32564868` · `V8 8f8200e3a7dc` · `V9 e8b0f9c94ded` · `V10 60cfdfd9df6d` · `V11 7643f6def0b8` · `V12 d8d90da19cc3` · `V13 d8b6c228da4a` · `V14 7cd1fe64dcc3` · `V15 f71eada25247` · `V16 b6b98e2d3db6` · `V17 c2dd81bc1e09` · `V18 47b1a6eb12b0`

**未修改任何迁移文件。**

## 12. V19 是否存在

**否。** 迁移目录文件数 = 18，最大版本 V18；本轮未新建迁移，未执行 Flyway。

## 13. Accepted ADR 是否变化

**未变化。** `docs/adr/` 三份 Accepted ADR 的 mtime 仍为 **2026-11-23**（本轮未写入）。

## 14. `persistence=memory` / `reliable=false`

| 项 | 值 | 是否改动 |
|---|---|---|
| `app.persistence.mode` | `memory`（`application.yml:38`） | 未改 |
| API `persistence` | `in_memory`（`ApprovalController` L167） | 未改 |
| API `reliable` | `false`（同处下一行） | 未改 |

## 15. Docker / 数据库 / SQL

| 检查 | 结果 |
|---|---|
| Docker | `docker info` → `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine…`；**未启动、未停止** |
| 数据库连接 | **无**（本轮只编译与跑非 DB 单测） |
| SQL / Flyway | **未执行**（无 migrate/repair/clean/DML/DDL） |
| 数据写入 | 无；唯一写入为源码 24 个文件（15 改 + 9 新增）、备份 15 个文件、`target/`、`web/dist/`、本报告 |
| Git | 0 提交，未 `git add` |

---

## 16. 未完成项与下一阶段建议

### 16.1 未完成 / 明确不做

| # | 项 | 状态 | 原因 |
|---|---|---|---|
| 1 | 职位删除 | **未实现** | D.2.4 只有 `deleted_at`，没有删除 API 与业务规则（是否允许删除、删了是否影响申请/匹配的追溯都没裁决）。归档请用 `lifecycle_status=closed`。**不为 UI 临时发明删除语义。** |
| 2 | "待查看职位"统计 | **不提供数字** | 模型无"是否已查看"记录；伪造一个点击计数会变成第二份真相 |
| 3 | "高匹配"的分数阈值 | **不使用** | 项目未裁决分数线，改用既有 `verdict`（最新一次 = matched）并在页面明确写出该口径 |
| 4 | `/jobs/new`、`/jobs/:id/edit` 独立路由 | **未创建** | 沿用既有内联表单，避免两套编辑入口（产品文档允许按现有结构落地） |
| 5 | 工作台 SQL 的真实执行 | **BLOCKED** | 无数据库；`DashboardSqlContractTest` 只保证静态性质（只读/租户/无阈值） |
| 6 | 前端自动化测试 | **NOT_RUN** | 无测试框架，装框架=新增依赖 |
| 7 | 职位详情"发起匹配"一键入口 | 未做 | 匹配需要选择简历版本（`POST /matches` 需 resumeId+resumeVersionId），详情页只提供跳转到匹配页，不在前端替用户选简历 |

### 16.2 下一阶段建议（E.12 候选，未实施）

1. **真实库联调**：27 例既有 BLOCKED + 工作台 5 条 SQL 的 `EXPLAIN`（重点看 `job_matches` 的"最新一次"子查询代价）。
2. **职位删除/归档的正式裁决**：需要确定"删除是否影响既有申请与匹配记录的追溯"，再决定软删除入口与审计。
3. **工作台增强**：`待处理材料` 目前用 `drafted` 申请数近似；若产品要"待审批"口径，应先在领域层定义（谁算"待审批"），不要在前端拼。
4. **匹配详情下沉**：现在详情页复用了匹配列表+详情的两次调用；若后端能提供 `GET /jobs/{id}/latest-match`，可省一次往返（属可选优化，非缺陷）。

---

## 附：合规自检

| 约束 | 状态 |
|---|---|
| 未修改 V1–V18 / 未创建 V19 | ✅ |
| 未修改 Accepted ADR | ✅ |
| 未改 Claim 准入 / `content_hash` / 40910/40911/42210/42211 / N-1 / N-7 / N-9 | ✅（相关模块零改动，既有测试全绿） |
| 未改 `persistence` / `reliable` | ✅ |
| 无自动登录/投递/发送/提交申请 | ✅（代码中无相关调用；材料入口只创建申请并跳转） |
| 未绕过人工审批 | ✅ |
| 未新增依赖 / Redis / MQ / LangGraph | ✅ |
| 未提交 Git | ✅ |
| 未启动 Docker / 未连库 / 未执行 SQL | ✅ |

**E.11 完成，停止，等待验收。**

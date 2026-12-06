# E.20-A：材料版本对比（首个业务功能交付）

- 阶段：E.20-A（代码开发主线启动，首个功能交付）
- 执行时间：2026-12-03 20:34–20:44（GMT+8）
- 交付内容：材料版本对比（正文行级差异 + 引用集合差异）——后端 1 个只读端点 + 前端版本抽屉对比面板 + 22 例新测试
- **最终验收状态：PARTIAL**（核心代码与已授权验证全部通过；真实 MySQL 与浏览器端到端验证未执行，见 §F）

---

## A. 功能选择

### A.1 最终选定

**材料版本对比**：给定某申请的两个材料版本，返回

1. 正文行级差异（新增 / 删除 / 未变，含两侧行号）；
2. 引用集合差异（新增引用 / 移除引用 / 保持引用）；
3. 以 `content_hash` 为准的"内容是否变化"结论。

端点：`GET /api/v1/applications/{applicationId}/versions/{versionId}/diff[?baseVersionId=]`
（省略 `baseVersionId` 时自动取同 `kind` 的上一版；没有则返回 `base=null` + 说明）。

### A.2 选择理由

- **业务边界明确且已有规格支撑**：审批绑定 `content_hash`、单次消费、历史版本不可变（V16 + ADR 冻结设计）。用户在批准 v3 之前必须能看清"相对 v2 改了什么"，这是审批语义的直接前提，不是新增业务概念。
- **零数据库变更**：版本表 `application_versions` 与引用表 `generation_claim_refs` 字段已足够，不需要新列、新索引、新迁移（V19 未创建、未执行）。
- **零新增依赖**：差分是纯函数，不引入 Redis/MQ/LangGraph，也不需要新的三方库。
- **可独立测试**：算法层可纯单测；端点层可用 `@WebMvcTest` + 内存替身验证（不连库、不启容器）。
- **补的是真实空白**：改造前全仓 grep 无任何版本对比能力，前端只能逐个版本打开正文人工比对，无法回答"引用的事实换了没有"。

### A.3 其他候选与未选原因

| 候选 | 当前实现程度（实测） | 未选原因 |
|---|---|---|
| Claim / Evidence 管理 | `ClaimController` + `ClaimEvidenceController` + 批量复核 + 证据定位齐全；前端 `ClaimsView` 910 行已接线 | 无明确功能缺口；`pending_identity` 解除能力属**已登记的未裁决业务决策**（D-3 类），不得由本阶段自行定义语义 |
| Job 信息与匹配 | `JobController` 5 端点、`MatchController`、`MatchingEngine`、维度分与 reasons/gaps 齐全，前端已接线 | 无明确缺口 |
| 材料生成 / 版本管理 / 引用展示 | 四类 kind（resume/cover/greeting/reply）均已实现；模板生成器明确标识规则生成；追溯 `trace` 齐全 | 生成链路已完整；**版本对比是其中唯一空白子能力** → 选它 |
| Application 进度与时间线 | `timeline` + `report` 端点齐全，`user_reported` / `platform_verified` 严格区分，前端已接线 | 无明确缺口 |
| Approval 人工审批 | 12 端点：approve/void/consume/audit，哈希绑定 + 单次消费 + 并发保护（E.19-B2 已实测 18/18） | 已验收，不应重做 |
| 前端与后端接口完整连接 | 14 个 api 模块；仅 6 个导出函数未被视图引用，其中 3 个是 store 内部/基础设施函数 | 不存在"大面积未接线"，无独立交付价值 |

> 判定方法：不依赖历史报告结论，而是实测 —— 后端 16 个 Controller / 62 个端点、前端 14 个 api 模块与 14 个视图逐一对照；四个 kind 的生成器分支、`ApplicationStatus` 七值、`Verifier`/`ai_tasks` 等 MVP 条目逐项核对（`ai_tasks` 表确实不存在，但补表需 V19 → 按约束不做）。

### A.4 当前实现与目标实现的差距（改造前）

| 维度 | 改造前 | 交付后 |
|---|---|---|
| 看单版本 | `GET /versions/{id}` 返回完整正文 | 不变 |
| 看两版差异 | **不存在任何接口** | `GET /versions/{id}/diff` |
| 看引用变化 | 只能分别打开两版 `trace` 人工比对 | 返回 added/removed/kept 三个集合 |
| 判断"内容是否变了" | 前端自行比较字符串（不可靠，且与审批口径不一致） | 服务端以 `content_hash` 为准返回 `contentChanged` |

---

## B. 代码修改

备份目录：`backups/E20-A-20261203T123453Z/`（5 个被改文件的原件 + BEFORE/AFTER 哈希清单）

### B.1 修改文件（5）

| 文件 | 修改目的 | 修改前 SHA-256 | 修改后 SHA-256 | 行数 |
|---|---|---|---|---|
| `server/.../application/service/MaterialsOverviewService.java` | 新增 `diff()`：基准解析、kind 校验、引用集合差异、差分行截断；新增 `MaterialDiff`/`DiffVersion`/`DiffLineView` 三个加性 DTO | `d196495668f121ce…` | `db0311cb3f746896…` | 377 → 530 |
| `server/.../application/web/MaterialsController.java` | 新增 `GET /applications/{id}/versions/{vid}/diff` | `5c5645a2792d00d6…` | `2519a25b032388a7…` | 108 → 138 |
| `server/src/test/.../web/MaterialsEndpointTest.java` | 新增 10 例端点用例（200/401/404/400/无基准/同内容） | `80de70f051046e80…` | `32a3a7acb1f3e19a…` | 299 → 445 |
| `web/src/api/applications.ts` | 新增 `getVersionDiff()` 与 `VersionDiff`/`VersionDiffPointer`/`VersionDiffLine` 类型 | `d1355460ea4a6e21…` | `9c81d294437f534e…` | 504 → 563 |
| `web/src/views/ApplicationDetailView.vue` | 版本抽屉新增"与上一版对比"面板 + 样式 | `f72f260d1453775c…` | `6feedf9f8c7328aa…` | 1020 → 1166 |

diff 规模：+479 / −1 行。**唯一的删除行是 TS 导入列表里的 `type TimelineEvent`**（改为 `TimelineEvent,` 并追加 `type VersionDiff`），不是删代码。

### B.2 新增文件（2）

| 文件 | 目的 | SHA-256 |
|---|---|---|
| `server/.../application/service/MaterialVersionDiffEngine.java` | 纯函数行级差分器（LCS + 公共前后缀裁剪 + 大文本降级） | `a2c1703a22ce26b8…` |
| `server/src/test/.../service/MaterialVersionDiffEngineTest.java` | 差分器 12 例单测 | `3136db3f7bf347ca…` |

### B.3 删除文件

无。

### B.4 核心实现说明

**1. 为什么把对比放进 `MaterialsOverviewService` 而不是 `ApplicationService`**

`MaterialsOverviewService` 已持有 `ApplicationMaterialRepository`（版本 + 引用的组合端口）与 `ApplicationRepository`，是"只读聚合"的既有归属。放这里意味着**零新增依赖、零 Bean 装配变更**——`MaterialsController` 构造签名不变，`MaterialsEndpointTest` 的 Fixture 也不用改，不会牵动其它测试。

**2. 差分算法（`MaterialVersionDiffEngine`）**

- 按 `\n` 切行（兼容 `\r\n`/`\r`），**空正文是 0 行**，末尾换行如实体现为空行差异；
- 先裁剪公共前缀与公共后缀 → 只对中段求 LCS；
- 中段 `base行数 × target行数 ≤ 250000` 时走 LCS 明细，否则**降级为"整段删除 + 整段新增"**——正确但非最小，绝不漏变化、不编造变化；
- 输出保持文档顺序，行号 1-based，不适用侧为 `null`。

**3. 业务判断的边界（刻意不做的事）**

| 事项 | 处理 |
|---|---|
| "内容是否变了" | 以 `content_hash` 为准（`contentChanged`），**不用行差分推断**——行差分只是展示 |
| 跨材料类型对比 | 拒绝，`400 40001`（行号与引用不可比） |
| 与自身对比 | 拒绝，`400 40001` |
| 没有更早版本 | 返回 `base=null` + `note`，**不**把整篇正文当作"新增"（否则会给出一个假的"全文重写"结论） |
| 引用比较口径 | 比较两个版本各自的**引用快照**（`findRefs(versionId)`），不拿当前 Claim 集合替代 |
| 明细长度 | 超过 1000 行截断并置 `linesTruncated=true`，统计数字仍按全量计算 |
| 错误码 | 全部复用既有 `40001 INVALID_ARGUMENT` / `40409 APPLICATION_NOT_FOUND` / `40410 APPLICATION_VERSION_NOT_FOUND`，**未新增任何业务错误码** |

**4. 租户隔离**

`requireApplication(userId, applicationId)` 先行（跨用户 → `40409`，不泄露存在性），随后 `store.findVersion(userId, applicationId, versionId)` 二次校验（不存在 → `40410`）。`userId` 只来自 `CurrentUserProvider`，端点无任何接受 `userId` 的入参。

**5. 前端**

- `openVersion()` 在加载版本详情与追溯后追加 `loadVersionDiff()`，与既有加载模式一致（`diffLoading` / `diffError` 三态）；
- 三种状态都有明确呈现：加载中（`v-loading`）、无基准（`el-empty` + 后端 `note`）、失败（`el-alert` + `ApiError.toDisplayText()`）；
- 差异按 `unchanged/added/removed` 着色（`--el-color-success-light-9` / `--el-color-danger-light-9`），左侧双行号列；
- 引用变化用 tag 列出（新增/移除），未变化时显示"引用集合与上一版一致（N 条），变化只在正文表述上"。

**未改动的既有行为**：生成、编辑、审批、消费、追溯路径一行未改；`VersionView` 等既有 DTO 未改（新 DTO 为纯加性）。

---

## C. 测试结果

### C.1 执行命令与结果

| # | 命令 | 退出码 | tests | PASS | FAIL | ERROR | SKIPPED | 耗时 |
|---|---|---|---|---|---|---|---|---|
| 1 | `./mvnw -q -Dtest=MaterialVersionDiffEngineTest test` | 0 | 12 | 12 | 0 | 0 | 0 | 0.188 s |
| 2 | `./mvnw -q -Dtest=MaterialsEndpointTest test` | 0 | 16 | 16 | 0 | 0 | 0 | 4.204 s |
| 3 | `./mvnw -Dtest='MaterialVersionDiffEngineTest,MaterialsOverviewServiceTest,MaterialsEndpointTest,ApplicationEndpointTest,ApplicationApprovalWorkflowTest,ApplicationTrackingEndpointTest,ApplicationServiceTest' test` | 0 | 79 | 79 | 0 | 0 | 0 | 16 s（BUILD SUCCESS） |
| 4 | `./mvnw -Dtest=FrontendApiContractTest test` | 0 | 1 | 1 | 0 | 0 | 0 | 0.119 s |
| 5 | `npm run typecheck`（vue-tsc --noEmit） | 0 | — | — | — | — | — | 7 s |
| 6 | `npm run build`（vue-tsc + vite build） | 0 | — | — | — | — | — | 2.08 s |
| 7 | `node scripts/check-routes.mjs`（在 `web/` 下） | 0 | — | PASS：`routes=14 aliases=2 nav=9` | — | — | — | <1 s |

**没有使用 `-DskipTests`，没有跳过任何测试，没有修改任何既有断言。**

### C.2 新增测试清单（22 例，全部 PASS）

**差分器 12 例**（`MaterialVersionDiffEngineTest`，纯函数，不启 Spring、不连库）

| # | 用例 | 覆盖点 |
|---|---|---|
| 1 | `identicalContents` | 完全一致 → `identical=true`，行号两侧对齐 |
| 2 | `insertedLine` | 中间插入 1 行：added=1，行号正确 |
| 3 | `removedLine` | 删除 1 行：removed=1，基准行号保留 |
| 4 | `replacedLine` | 行替换 = removed + added |
| 5 | `emptySides` | 空基准 / 空目标 / 双空 |
| 6 | `emptyContentHasNoLines` | 空正文 = 0 行（不是 1 个空行） |
| 7 | `crlfEqualsLf` | 换行符归一；**不**归一空格 |
| 8 | `trailingNewlineIsVisible` | 尾部换行如实体现，不静默吞掉 |
| 9 | `cjkPreserved` | CJK/标点原样保留 |
| 10 | `deterministic` | 同输入两次结果一致（无隐式状态） |
| 11 | `degradesButStaysCorrect` | 600×600 超上限 → 降级，计数仍正确 |
| 12 | `degradationKeepsCommonEdges` | 降级分支仍保留公共前后缀 |

**端点 10 例**（`MaterialsEndpointTest` 新增，`@WebMvcTest` + 内存替身）

| # | 用例 | 断言 |
|---|---|---|
| 1 | `diffAnonymousRejected` | 匿名 → 401 `40101` |
| 2 | `diffAgainstPreviousVersion` | 200；`base.versionNo=1`、`target.versionNo=2`、`contentChanged=true`、`contentHashEqual=false`、added=1/removed=0/unchanged=1、`lines[1].targetLineNo=2` 且 `baseLineNo` 缺失 |
| 3 | `diffSameContentNotChanged` | 正文相同 → `contentChanged=false`、`contentHashEqual=true`、added=removed=0 |
| 4 | `diffFirstVersionHasNoBase` | 首版 → `note` 非空、`contentChanged=false`、`lines` 为空（不伪造全文新增） |
| 5 | `diffExplicitBase` | `baseVersionId` 生效，`base.versionId` 命中 |
| 6 | `diffCrossUserRejected` | 跨用户 → 404 `40409` |
| 7 | `diffMissingVersionRejected` | 版本不存在 → 404 |
| 8 | `diffCrossKindRejected` | 跨材料类型 → 400 `40001` |
| 9 | `diffSelfAndInvalidBaseRejected` | 与自身对比 → 400；`baseVersionId=0` → 400 |

> 既有 6 例（`overviewReturnsRealFields`、`currentVersionsReturnsPointer`、`traceReturnsStructure`、`crossUserRejected`、`missingVersionRejected`、`invalidStatusRejected`）全部保持 PASS，未修改。

### C.3 未运行的项目及原因

| 项目 | 状态 | 原因 |
|---|---|---|
| 真实 MySQL 上的版本对比（JDBC 路径） | **NOT_RUN** | 本阶段不授权连接数据库；且版本/引用当前由 `memory` 模式的内存 Store 承载，JDBC 适配器未装配 |
| 启动 Server 做手工 HTTP 调用 | **NOT_RUN** | 不授权启动服务；端点正确性由 `@WebMvcTest` 覆盖 |
| 浏览器端到端点击验证 | **NOT_RUN** | 不授权启动容器/服务；前端仅通过 typecheck + build + 路由静态检查 |
| E.19-B2 全量 76 例 JDBC 套件 | **NOT_RUN** | 与本次改动无关且需连库，按任务书 §四 不重复运行 |
| AI 服务（FastAPI）相关测试 | **NOT_RUN** | 本次未改动 AI 侧 |

### C.4 实际发现的问题

1. **`check-routes.mjs` 必须在 `web/` 下执行**：在仓库根直接跑会 `ENOENT`（脚本按相对路径打开 `src/router/index.ts`），且**退出码仍是 0**——这是个容易误判"通过"的坑，本次已在 `web/` 下重跑确认真实通过。
2. 前端无测试框架（`package.json` 无 vitest/jest），因此前端只能做类型检查与构建，无法对对比面板写单测——如实记为能力缺口，未擅自引入新依赖。

---

## D. 安全与业务约束核验

| 约束 | 结论 | 依据 |
|---|---|---|
| userId 租户隔离 | **保持** | `userId` 仅来自 `CurrentUserProvider`；先 `requireApplication(userId, applicationId)`（跨用户 40409），再 `findVersion(userId, applicationId, versionId)`；端点入参无 `userId` |
| 人工审批边界 | **保持** | 对比是纯只读；不批准、不消费、不投递、不发送；未触碰 `ApprovalService` 一行 |
| 审计要求 | **保持** | 只读操作不产生审计行（既有约定：审计只记录状态变更）；未新增审计写路径 |
| 事务一致性 | **保持** | 无写操作，无事务边界变更；未修改任何 `@Transactional` |
| 冻结数据库迁移 | **未触及** | V1–V18 共 18 个文件，哈希未变；**未创建 V19**，未执行任何 SQL/Flyway |
| ADR | **未修改** | `ADR-001/002/003` 哈希仍为 `a389d693…` / `4891502b…` / `8082a60b…` |
| `persistence=memory` | **未修改** | `application.yml` 仍为 `mode: memory` |
| 依赖 | **未新增** | `server/pom.xml`（2026-11-29 16:21）、`web/package.json`（2026-11-23 21:52）、`package-lock.json`（2026-11-23 21:53）mtime 均未变 |
| Redis / MQ / LangGraph | **未引入** | 无相关依赖或代码 |
| 数据库 / 容器副作用 | **无** | 本阶段未启动/停止任何容器，未连接 MySQL，未执行 SQL/Flyway，未改动测试遗留数据（R-4 未执行） |
| 生成/审计/批准/执行分离 | **保持** | 对比只读，不产生任何"生成"或"执行"语义 |
| 平台伪验证 | **未触碰** | 未涉及 `platform_verified` 任何写入 |

**一处需要主动交代的副作用**：执行 `npm run build` 重新生成了 `web/dist/`（该目录被 `.gitignore` 第 20 行 `dist/` 忽略，不产生 git 变更）。但既有 nginx 容器挂载了 `web/dist`，因此**运行中的前端所服务的 bundle 已被更新为包含本次对比面板**。这是任务书 §四.4 明确允许的"前端构建"，但确实改变了一个运行中容器的静态内容，特此声明。未重启任何容器。

---

## E. Git 状态

| 项 | 值 |
|---|---|
| 仓库 | `E:/WorkBuddy/JobPilot AI/jobpilot` |
| 分支 | `main` |
| commit 数量 | **0**（未 commit、未 push） |
| 未跟踪文件 | 595 → **597**（+2：新增的差分器与其单测；工作区全量未跟踪，因本仓 0 commit） |
| 折叠口径 | 11 项（与阶段前一致） |
| 修改文件 | 5 个（见 §B.1），已全部备份 |
| 新增文件 | 2 个（见 §B.2） |
| 意外修改 | **无**。本阶段窗口内 `find -newermt` 仅命中：备份目录 2 个清单 + 上述 7 个源文件；`server/src/main` 中除 `MaterialsOverviewService`/`MaterialsController`/`MaterialVersionDiffEngine` 外无任何改动 |

> 说明：本仓库 0 commit，所有源码均为 `??` 未跟踪状态，因此"是否意外修改"以 **mtime + 逐文件 SHA-256 对比备份** 为准，而非 `git status`。

---

## F. 最终验收状态

### **PARTIAL**

| 判定项 | 状态 |
|---|---|
| 功能实现完成（后端端点 + 前端面板） | **PASS** |
| 差分器单测 12/12 | **PASS** |
| 端点测试 16/16（含新增 10 例） | **PASS** |
| 模块回归 79/79（7 个类） | **PASS** |
| 前后端契约测试 1/1 | **PASS** |
| 前端类型检查 + 生产构建 + 路由检查 | **PASS** |
| 真实 MySQL 上的对比验证 | **NOT_RUN**（无数据库授权；版本目前在 memory Store） |
| 浏览器端到端点击验证 | **NOT_RUN**（无服务启动授权） |
| 前端组件单测 | **NOT_RUN**（项目无前端测试框架，未擅自引入） |
| 冻结项 / 依赖 / 无数据库与容器操作 | **PASS** |

**为什么是 PARTIAL 而不是 PASS**：代码与"已授权范围内"的验证全部通过，但本阶段拿不到两类证据——① 真实 MySQL + JDBC 装配下的对比结果；② 浏览器里真实点击后的渲染效果。两者都需要单独授权（连库 / 启服务），因此不能记为 PASS。

### 遗留与建议（不擅自推进）

1. **数据库变更需求：无。** 本功能不需要任何新列/索引/约束，V19 依然不需要为它创建。
2. **前端测试框架缺失**：若后续要对 `diffSummaryText` / 对比面板写测试，需要先引入 vitest（属新增依赖，需单独授权）。
3. **`check-routes.mjs` 的静默成功**：在错误目录执行时 `ENOENT` 但退出码 0，建议后续加固（`process.exit(1)`），本阶段未改。
4. **`web/dist` 被重建**：如需保持运行中前端与仓库产物严格一致，可在下次发布时统一重建；本阶段未重启容器。

---

## 审计信息

### 命令与退出码

| 命令 | 退出码 |
|---|---|
| `./mvnw -q compile` | 0 |
| `./mvnw -q -Dtest=MaterialVersionDiffEngineTest test` | 0 |
| `./mvnw -q -Dtest=MaterialsEndpointTest test` | 0 |
| `./mvnw -Dtest='<7 个类>' test` | 0（79 tests） |
| `./mvnw -Dtest=FrontendApiContractTest test` | 0 |
| `npm run typecheck` | 0 |
| `npm run build` | 0 |
| `node scripts/check-routes.mjs`（web/） | 0（`PASS: 路由静态检查通过`） |

日志：`/tmp/e20a_compile.log`、`/tmp/e20a_diffengine.log`、`/tmp/e20a_ep.log`、`/tmp/e20a_batch.log`、`/tmp/e20a_contract.log`、`/tmp/e20a_tsc.log`、`/tmp/e20a_build.log`

### 备份与报告

| 项 | 路径 / 值 |
|---|---|
| 备份目录 | `backups/E20-A-20261203T123453Z/`（5 个原件 + `SHA256SUMS-BEFORE.txt` + `SHA256SUMS-AFTER.txt`） |
| 备份完整性 | 5/5 与 BEFORE 清单 **MATCH**（逐文件复核通过） |
| 本报告 | `docs/reports/E.20-A-material-version-diff.md`（SHA-256 见同名 `.sha256` 旁文件） |

### 冻结项最终复核

```
compose     = 4bcc9e581b5a8c2c / aa4a17bf1d72b5ff   （未变）
ADR         = a389d693ae0703db, 4891502b55cf0901, 8082a60bc71ec7ca （未变）
migrations  = 18 个，V19 = none                     （未变）
mode        = memory                                （未变）
pom/package = mtime 2026-11-29 / 2026-11-23         （未变）
commits     = 0
```

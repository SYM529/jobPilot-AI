# E.10-C（N-7 / N-8 / N-9）阶段零：只读基线核验报告

- 性质：**只读核验**。未修改任何源码、测试、配置、迁移、前端文件；未启动/停止 Docker；未连接数据库；未执行 SQL 或 Flyway；未安装依赖；未提交 Git；未开始 E.10-D。
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`
- 核验时间：2026-11-30 19:14–19:18（GMT+8）
- 本轮唯一新增文件：本报告
- **零改动证据**：`find server/src web/src -newermt "2026-11-30 19:14"` 无输出；源码最近修改时间为 `2026-11-30T19:05`（`ApplicationVersionLockProtocolTest.java`），早于核验开始时间。

## 总结论

| 核验项 | 判定 | 依据摘要 |
|---|---|---|
| 1. Git 与工作区基线 | **PASS** | 分支 `main`，**0 提交**，10 项未跟踪；三份前置报告 + 本轮实施报告齐备 |
| 2. 备份完整性 | **PASS** | 目录存在，**14 个文件**，名称/大小/SHA-256 齐全，全部可映射到现存源文件，**无缺失、无多余**；14 个 BEFORE 哈希与实施报告 §4 逐一相等 |
| 3. 冻结边界 | **PASS** | V1–V18 **18/18 哈希一致**；**无 V19**；ADR 未变（mtime 2026-11-23）；`persistence=memory`、`reliable=false` 保持；Git 仍 0 提交 |
| 4. 环境状态 | **BLOCKED（预期）** | Docker daemon 不可达（未启动）；因此 27 例真实库测试不具备运行条件 |
| 5. 报告与测试证据核对 | **PASS（含 2 处口径精度问题）** | 独立解析 98 个 Surefire XML：1107/1030/0/0/77，与报告完全一致；2 处措辞精度问题见 §7 |
| 6. 前端验证证据 | **PARTIAL** | `vue-tsc` / `vite build` 通过仅有报告记录 + `web/dist` 产物时间旁证（19:01:38），**无留存日志**；浏览器运行时与前端映射测试均 NOT_RUN |

---

## 1. Git 与工作区基线

| 项 | 实测值 | 判定 |
|---|---|---|
| 仓库根 | `E:\WorkBuddy\JobPilot AI\jobpilot`（存在 `.git`） | — |
| 当前分支 | `main`（`git symbolic-ref --short HEAD`） | — |
| **提交数** | **0** —— `git rev-list --count HEAD` → `fatal: ambiguous argument 'HEAD': unknown revision or path not in the working tree.` / `your current branch 'main' does not have any commits yet` | 与基线一致（如实报告：仓库从未提交） |
| 工作区状态 | 10 项，**全部为未跟踪**（`??`），无已跟踪文件被修改/删除 | 见下 |
| 未跟踪清单 | `.env.example`、`.gitattributes`、`.gitignore`、`ai/`、`docker-compose.yml`、`docs/`、`nginx/`、`scripts/`、`server/`、`web/` | — |

> **限制说明**：因仓库 0 提交，`git status` 无法表达"本轮改了哪些文件"。本轮"改了什么"只能由 **mtime + SHA-256 + 备份**证明，不能由 Git 证明。

### 1.1 报告清单（`docs/reports/`）

| 报告 | 大小 | mtime (UTC) | 存在 |
|---|---|---|---|
| `E.10-C-approval-material-baseline.md`（第一阶段基线） | 42,086 B | 2026-11-30T18:02:41Z | ✅ |
| `E.10-C-approval-material-implementation.md`（第二阶段实施） | 37,837 B | 2026-11-30T18:20:44Z | ✅ |
| `E.10-C-approval-material-followup-audit.md`（补充审计） | 40,457 B | 2026-11-30T18:27:35Z | ✅ |
| `E.10-C-approval-material-lock-and-limit-fix.md`（**本轮 N-7/N-8/N-9 实施**） | 39,702 B | 2026-11-30T19:08:00Z | ✅ |
| `E.10-C-N7-N8-N9-phase0-baseline.md`（本报告） | 本轮新增 | — | ✅ |

---

## 2. 备份完整性

目录：`backups/E10-C-2-FIX-20261130T105335Z/`

| 项 | 结果 |
|---|---|
| 是否存在 | **是** |
| 文件数 | **14**（`find -type f | wc -l`） |
| 是否覆盖/移动/删除旧备份 | **否**（本轮只读；目录 mtime 仍为创建时） |

### 2.1 逐文件清单（名称 / 大小 / SHA-256 / 映射 / 与当前文件关系）

| # | 备份文件（相对备份根） | 大小(B) | SHA-256 | 映射到的现文件 | 与现文件 |
|---|---|---|---|---|---|
| 1 | `server/app-repo/ApplicationRepository.java` | 1,853 | `43a236eb417759af4823fa3ee14599b6e2be6870859f3bc89832562f27dd579d` | `server/src/main/java/com/jobpilot/application/repository/ApplicationRepository.java` | 不同（备份=改前） |
| 2 | `server/app-repo/ApplicationVersionRepository.java` | 4,444 | `8f0a80ac3b845f542116e320a05bd34ec1c255efb07e8148f44f121d35bfe441` | `.../application/repository/ApplicationVersionRepository.java` | 不同 |
| 3 | `server/app-repo/JdbcApplicationRepository.java` | 6,874 | `66531a6dae1c30809c725d6b7a0d2498ea4a33966f21253815df905dc8257cda` | `.../repository/JdbcApplicationRepository.java` | 不同 |
| 4 | `server/app-repo/JdbcApplicationVersionRepository.java` | 11,670 | `e528c14fa044d5b0f33a27e0ad802021cd64c6c7cddc5adce7bb48531820132a` | `.../repository/JdbcApplicationVersionRepository.java` | 不同 |
| 5 | `server/app-service/ApplicationMaterialStore.java` | 11,625 | `f22384d86db8ba955c56d9e8adc8740c05e800299d811c71cc5866fba2d11da9` | `.../application/service/ApplicationMaterialStore.java` | 不同 |
| 6 | `server/app-service/ApplicationService.java` | 17,217 | `e6f82e8717d4f9b71b85717794867c42a4c5e65b6b82b40927144cc38116896c` | `.../service/ApplicationService.java` | 不同 |
| 7 | `server/app-service/MaterialGenerationService.java` | 18,051 | `2457f4570075dc7310edba4bbc6ec3d8243f46a7a4b1306c23ed59d527cccaa6` | `.../service/MaterialGenerationService.java` | 不同 |
| 8 | `server/common/ApiErrorCode.java` | 17,733 | `5a2a4541ec0388bb156a379dd33434ad605c01e3929b236db9f270056ed5b540` | `.../common/api/ApiErrorCode.java` | 不同 |
| 9 | `test/app-repo/InMemoryApplicationRepository.java` | 4,031 | `f2dcae38651c5ddbe58fd899e4ce10ee739242a2d6a0c68a5c550666cc6f3d1c` | `server/src/test/java/.../application/repository/InMemoryApplicationRepository.java` | 不同 |
| 10 | `test/app-repo/JdbcAdapterSqlContractTest.java` | 5,735 | `766cebdeb8ae5694a75b901fda602728de6b50a8a54fd0c8a2e90e7c33b87a99` | `.../repository/JdbcAdapterSqlContractTest.java` | 不同 |
| 11 | `test/app-service/ApplicationConsistencyTest.java` | 32,369 | `18b14797a51c083cae63fc9839dd0efdd2151e2581a00caef8dc42f7f6829450` | `.../application/service/ApplicationConsistencyTest.java` | 不同 |
| 12 | `test/common/GlobalExceptionHandlerTest.java` | 10,292 | `aeb6153f41d1a0439f9a0abfffac2136843e0a80481d474f1776fbe3a4330e50` | `.../common/exception/GlobalExceptionHandlerTest.java` | 不同 |
| 13 | `web/ApplicationDetailView.vue` | 23,684 | `33a3a9b389401215a987e31c2145127194f33df24f72d5c7806cf34f51e536b2` | `web/src/views/ApplicationDetailView.vue` | 不同 |
| 14 | `web/applications.ts` | 5,526 | `3da78bc4312a8f74965d433b291f175cef465f27601dae44a663d7bc9116e379` | `web/src/api/applications.ts` | 不同 |

### 2.2 映射完整性

| 检查 | 结果 |
|---|---|
| 14 个备份是否都能映射到现存文件 | **是，14/14** |
| 是否有备份缺失（应备份但未备份的"既有且被修改"文件） | **无**：本轮共修改 **16** 个文件 = 14 个既有文件（全部有备份）+ **2 个新增文件**（`ApplicationVersionLockProtocolTest.java`、`VersionLimitJdbcIntegrationTest.java`，按规则不产生 BEFORE 备份） |
| 是否有无法映射的多余备份 | **无** |
| 备份哈希是否等于各文件的"修改前状态" | **是**：14 个哈希与 `E.10-C-approval-material-lock-and-limit-fix.md` §4 的 BEFORE 列**逐一相等**（已程序化比对） |

> 结论：**备份完整、可回滚、无缺口**。PASS。

---

## 3. 冻结边界

### 3.1 V1–V18 SHA-256（18/18 一致）

比对基线：`E.10-C-approval-material-baseline.md` §1.2 记录的 18 个哈希（该组值在后续三份报告中重复出现且从未变化）。

| 文件 | SHA-256（实测） | 判定 |
|---|---|---|
| V1__create_users.sql | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` | MATCH |
| V2__create_user_sessions.sql | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` | MATCH |
| V3__create_user_profiles.sql | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` | MATCH |
| V4__create_resumes.sql | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` | MATCH |
| V5__create_resume_versions.sql | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` | MATCH |
| V6__alter_resumes_add_current_version_fk.sql | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` | MATCH |
| V7__create_jobs.sql | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` | MATCH |
| V8__create_job_field_provenance.sql | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` | MATCH |
| V9__create_job_matches.sql | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` | MATCH |
| V10__alter_jobs_add_user_id_unique.sql | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` | MATCH |
| V11__alter_job_matches_decisions.sql | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` | MATCH |
| V12__create_action_logs.sql | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` | MATCH |
| V13__create_claims.sql | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` | MATCH |
| V14__create_claim_evidence.sql | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | MATCH |
| V15__create_applications.sql | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` | MATCH |
| V16__create_application_versions.sql | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` | MATCH |
| V17__create_generation_claim_refs.sql | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` | MATCH |
| V18__create_approvals.sql | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` | MATCH |

**统计：matched=18，mismatched=0，total=18。**

### 3.2 V19

**不存在。** 迁移目录文件数 = **18**；无任何 `V19*` 文件；本轮未执行 Flyway（未连接数据库）。

### 3.3 Accepted ADR

| 文件 | 大小(B) | SHA-256 | mtime (UTC) | 判定 |
|---|---|---|---|---|
| ADR-001-spring-boot-version.md | 8,658 | `a389d693ae0703dbec26c0e82a4510ddd49339391c511812dead08df25cce558` | 2026-11-23T20:08:39Z | 未变（mtime 早于本轮 6 天） |
| ADR-002-user-sessions.md | 20,852 | `4891502b55cf09018a6833daafaecccbe9dd017c5fc386cfc3bbe55d6b3229d3` | 2026-11-23T20:00:46Z | 未变 |
| ADR-003-mysql-version.md | 9,108 | `8082a60bc71ec7ca08462d59ccfbe44c2625722793db626543d6976265f57e71` | 2026-11-23T20:12:06Z | 未变 |
| ADR-003-mysql-version.md.bak | 8,822 | （备份副本，未纳入 Accepted 集） | 2026-11-23T20:11:54Z | 未变 |

> **核实限制（如实说明）**：仓库 0 提交，ADR **没有版本控制基线哈希**；历史报告也只记录了 mtime，未记录 ADR 的 SHA-256。因此"未变化"的判定依据是 **mtime 全部停留在 2026-11-23 + 多轮报告一致记录**，属**间接证据**，不是哈希级基线比对。本轮已把当前 ADR 的 SHA-256 写入本报告，供后续轮次做**哈希级**比对。

### 3.4 `persistence` / `reliable`

| 项 | 实测 | 位置 | 判定 |
|---|---|---|---|
| `app.persistence.mode` | `memory` | `server/src/main/resources/application.yml` L36-38 | 保持 |
| API `persistence` | `"in_memory"` | `ApprovalController.java`（`ApprovalView.from`，紧随 `createdAt` 之后两行） | 保持 |
| API `reliable` | `false` | 同上（下一行） | 保持 |

### 3.5 Git 提交数

**仍为 0**（与基线一致；本轮未 `git add`、未 commit、未 push）。

---

## 4. 环境状态

| 检查 | 命令 | 结果 |
|---|---|---|
| Docker daemon 可达性 | `docker info --format '{{.ServerVersion}}'` | **不可达**：`failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine; ... The system cannot find the file specified.` |
| 是否启动 Docker | — | **否**（仅此一次只读查询） |
| 是否连接 MySQL | — | **否** |
| 是否执行 SQL / Flyway | — | **否** |

**影响**：所有依赖真实 MySQL 的用例（27 例，见 §5.4）本轮**不具备运行条件** → **BLOCKED**，不是 FAIL，也不得计入 PASS。

---

## 5. 原始报告与测试证据核对

### 5.1 报告存在性

见 §1.1，四份报告（含本轮实施报告）**全部存在**，大小与 mtime 已记录。

### 5.2 报告记载的关键数字 vs 独立统计

**统计方法**：直接解析 `server/target/surefire-reports/TEST-*.xml` 的根节点 `tests/failures/errors/skipped` 属性并求和；**未重新运行测试**（遵守只读要求）。XML 目录 mtime = 19:06，与最终全量运行一致；98 个 XML 文件。

| 指标 | 报告记载 | 独立统计（XML） | 一致性 |
|---|---|---|---|
| 测试类数 | 98 | **98** | ✅ |
| 运行 | 1107 | **1107** | ✅ |
| 通过 | 1030 | **1030**（1107−0−0−77） | ✅ |
| 失败 | 0 | **0** | ✅ |
| 错误 | 0 | **0** | ✅ |
| 跳过 | 77 | **77** | ✅ |

### 5.3 逐类统计（关键类，XML 实测）

| 类 | tests | fail | err | skip | pass |
|---|---|---|---|---|---|
| `ApplicationVersionLockProtocolTest` | 9 | 0 | 0 | 0 | **9** |
| `VersionLimitJdbcIntegrationTest` | 3 | 0 | 0 | **3** | 0 |
| `ApplicationConsistencyTest` | 16 | 0 | 0 | 0 | 16 |
| `JdbcAdapterSqlContractTest` | 6 | 0 | 0 | 0 | 6 |
| `GlobalExceptionHandlerTest` | 11 | 0 | 0 | 0 | 11 |
| `ApiErrorCodeContractTest` | 102 | 0 | 0 | 0 | 102 |
| `ApplicationEndpointTest` | 11 | 0 | 0 | 0 | 11 |
| `ApplicationApprovalWorkflowTest` | 2 | 0 | 0 | 0 | 2 |
| `MaterialGenerationServiceTest` | 28 | 0 | 0 | 0 | 28 |
| `ApprovalServiceTest` | 23 | 0 | 0 | 0 | 23 |
| `ApprovalJdbcConcurrencyIntegrationTest` | 18 | 0 | 0 | **18** | 0 |
| `MaterialGenerationJdbcIntegrationTest` | 7 | 0 | 0 | **6** | 1（装配用例） |

### 5.4 "12 项非数据库测试" / "3 项新增 JDBC" / "27 项 BLOCKED"

| 报告口径 | 核对结果 | 说明 |
|---|---|---|
| 12 项非数据库新用例 | **数字正确，但口径需精确化** | 12 = `ApplicationVersionLockProtocolTest` **9 个新增测试方法** + `GlobalExceptionHandlerTest` **1 个新增方法** + `ApiErrorCodeContractTest` **2 次参数化执行**。后者不是新写方法，而是 `@EnumSource` 对新增枚举常量自动多跑 2 次。**实际新增测试方法 10 个，执行数 +12**。（实施报告 §13.1 表述为"锁协议 9 例 + 映射 1 例 + Contract +2"其实已说明三者构成，但"新增 12 例"若被读作"12 个新方法"会有偏差。） |
| 3 项新增 JDBC 测试 BLOCKED | **正确** | `VersionLimitJdbcIntegrationTest` 3 例全部 skipped；XML 的 `<skipped>` 未携带 message，原因由源码 `@BeforeEach` 的 `assumeTrue(dbAvailable, "BLOCKED：MySQL 不可达——…")` 确定 |
| 27 项真实库测试 BLOCKED | **正确** | 18（审批并发）+ 6（材料生成 JDBC）+ 3（版本上限 JDBC）= **27**，与 XML 跳过数一致 |

### 5.5 前端

| 项 | 报告记载 | 可核实证据 | 判定 |
|---|---|---|---|
| `npx vue-tsc --noEmit` | 通过（exit 0） | **无留存日志**；无独立证据 | **PARTIAL**（仅报告自述） |
| `npm run build` | 通过（`✓ built in 1.93s`） | `web/dist/index.html` 与 `web/dist/assets/ApplicationDetailView-*.js` mtime = **2026-11-30T19:01:38Z**，处于本轮实施窗口内，可作**旁证** | **PARTIAL**（产物存在，构建日志缺失） |
| 浏览器运行时验证 | NOT_RUN | — | **NOT_RUN**（与报告一致） |
| 前端错误映射自动化测试 | NOT_RUN | `web/package.json` 仅有 `dev/build/typecheck/preview`，无测试框架 | **NOT_RUN**（与报告一致，理由是"引入框架=新增依赖"） |

### 5.6 报告 §4 哈希与现文件一致性

程序化比对 16 个文件的**当前** SHA-256 是否出现在实施报告中：**16/16 命中**（14 个修改文件 + 2 个新增文件）。即报告记录的 AFTER 值与磁盘现状一致，报告未过期。

---

## 6. 逐项判定

| # | 核验项 | 判定 | 关键证据 |
|---|---|---|---|
| 1 | Git 分支/提交数/工作区 | **PASS** | `main`；0 提交；10 项未跟踪 |
| 2 | 备份目录存在且 14 文件 | **PASS** | 14/14，名称/大小/SHA-256 齐全 |
| 3 | 备份可映射、无缺失/多余 | **PASS** | 14↔14 既有文件；2 个新增文件本不应有备份 |
| 4 | V1–V18 哈希一致 | **PASS** | 18/18 MATCH，0 mismatch |
| 5 | 无 V19 | **PASS** | 目录 18 文件 |
| 6 | ADR 未变 | **PASS（间接证据）** | mtime 均 2026-11-23；无哈希基线（0 提交） |
| 7 | persistence=memory / reliable=false | **PASS** | `application.yml` L38；`ApprovalController` 两行字面量 |
| 8 | Git 提交数 0 | **PASS** | `rev-list` 报 HEAD 不存在 |
| 9 | Docker 未启动/未连库/未执行 SQL | **PASS（合规）** | daemon 不可达；本轮无 DB 操作 |
| 10 | 真实库验证可执行性 | **BLOCKED** | 27 例因环境不可用跳过 |
| 11 | 报告数字与 XML 一致 | **PASS** | 98/1107/1030/0/0/77 |
| 12 | "12 项非 DB 测试"表述 | **PARTIAL** | 实际新增方法 10 个、执行 +12（含 2 次参数化扩展） |
| 13 | 前端 typecheck/build 证据 | **PARTIAL** | 无日志；仅报告自述 + dist 产物 mtime |
| 14 | 前端运行时 / 映射测试 | **NOT_RUN** | 需后端+MySQL；无测试框架 |
| 15 | 报告 AFTER 哈希未过期 | **PASS** | 16/16 命中 |

---

## 7. 发现的口径精度问题（只记录，不修改报告）

| 编号 | 问题 | 位置 | 影响 | 建议 |
|---|---|---|---|---|
| **P-1** | "新增 12 例非 DB 用例"中，2 例是 `ApiErrorCodeContractTest` 的**参数化执行扩展**（枚举新增常量自动多跑），不是新增测试方法 | `E.10-C-approval-material-lock-and-limit-fix.md` §13 / §13.1 | 统计"测试方法数"时会多算 2 | 后续表述改为"新增测试方法 10 个，执行数 +12（含 2 次参数化扩展）" |
| **P-2** | `NOT_RUN 3 项`中第三项写作"真实库 27 例补测"，与同表 `BLOCKED 27` 重复计数 | 同上 §13.1 | 分类边界模糊（27 例应只归 BLOCKED） | 建议 NOT_RUN 只保留"前端浏览器运行时""前端错误映射自动化测试"两项 |

> 两处均为**口径/措辞**问题，不影响任何数字的事实正确性（1107/1030/0/0/77 与 27 BLOCKED 均经独立核验成立）。

---

## 8. 未能核实的内容及原因

| # | 内容 | 原因 | 标记 |
|---|---|---|---|
| U-1 | 前端 `vue-tsc` / `vite build` 的实际输出 | 命令输出未留存为日志文件；本轮只读，不重跑 | **PARTIAL** |
| U-2 | 浏览器端页面行为（版本抽屉、审批状态列、42211 提示） | 需后端 + MySQL；Docker 未授权 | **NOT_RUN** |
| U-3 | 前端错误码映射的自动化断言 | 项目无前端测试框架 | **NOT_RUN** |
| U-4 | ADR 的哈希级"未变" | 仓库 0 提交，无历史基线哈希；仅有 mtime 与报告记录 | **PARTIAL（间接）** |
| U-5 | 本轮"只改了 16 个文件"的 Git 级证明 | 0 提交，git 无法表达 diff | 已用 mtime（>18:52 共 16 个）+ 备份 14 + 新增 2 交叉证明；**PARTIAL（间接）** |
| U-6 | 27 例真实库测试的真实并发/锁行为 | Docker 不可达 | **BLOCKED** |
| U-7 | 后端"编译成功"的独立证据 | 无留存 `mvn` 日志；但 Surefire 能产出 98 个 XML 本身就意味着 test-compile 与运行成功（**强旁证**） | **PASS（旁证）** |

---

## 9. 结论

**阶段零核验：PASS（含 2 项 PARTIAL、2 项 NOT_RUN、1 项 BLOCKED，均已如实标注）。**

- 冻结边界未被触碰：V1–V18 逐字节一致、无 V19、ADR mtime 未变、`persistence=memory` / `reliable=false` 保持、Git 仍 0 提交。
- 备份完整可回滚：14 个既有文件全部有改前副本，哈希与实施报告 BEFORE 列逐一相等，无缺口、无多余。
- 测试证据自洽：独立解析 98 个 Surefire XML 得到 1107/1030/0/0/77，与报告完全一致；27 例真实库用例确为 BLOCKED（非 PASS）。
- 唯一实质缺口仍是环境：**Docker 未授权 → 27 例真实库验证无法执行**（对应实施报告 R-1）。

**建议的下一步（仅建议，未执行）**：授权启动 Docker 后跑
`./mvnw -o test -Dtest=VersionLimitJdbcIntegrationTest,ApprovalJdbcConcurrencyIntegrationTest,MaterialGenerationJdbcIntegrationTest`，
再决定是否进入 E.10-D。

**本报告结束。等待验收与下一步指示。**

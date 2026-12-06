# E.10-C 第二阶段补强：N-7 / N-8 / N-9 实施报告

- 阶段性质：**有授权的代码实施 + 非数据库验证**
- 依据裁决：用户正式补充裁决 N-7 / N-8 / N-9（见 §1）
- 执行时间：2026-11-30 18:52–19:08（GMT+8）
- Docker：**未启动**（`docker info` 报 daemon 不可达，仅只读查询）；**未连接任何数据库、未执行任何 SQL、未运行 Flyway**
- 结果：N-7 / N-8 / N-9 全部实施；后端全量 **1107 运行 / 1030 通过 / 0 失败 / 0 错误 / 77 跳过**；前端 typecheck + build 通过。真实 MySQL 用例 **27 例 BLOCKED**，未计入 PASS。

---

## 1. 用户正式裁决（本轮依据）

| 编号 | 裁决内容 | 本轮落实 |
|---|---|---|
| **N-7** | 所有改变 ApplicationVersion 版本水位的写入路径，统一在同一事务内先锁 application 父行 | 三条写路径（create / editContent / generate）全部改为「父行锁 → 水位读 → 上限判定 → 写入」；补偿删除位于同一持锁事务内 |
| **N-8** | 使用容量专用错误码 `42211`，HTTP 422，名称 `APPLICATION_VERSION_LIMIT_REACHED` | 新增常量并落地；消息「材料版本数量已达上限（50），无法继续创建」；前端按业务码给出针对性引导 |
| **N-9** | memory 与 JDBC 统一最多 50 个材料版本，并发创建不得突破上限 | 上限口径统一为「每个 application × 每个 kind 各 50」；JDBC 侧在父行锁下用**当前读整组 version_no** 判数量；memory 侧在同一 `synchronized` 临界区完成"判数量 → 分配号 → 写入" |

> 本轮**没有**修改 V1–V18、没有创建 V19、没有改 ADR、没有改 Claim 准入、没有改 `content_hash` 语义、没有改 40911/40910/42210 规则、没有让编辑自动 void 旧审批（N-3 保持）、没有改 `persistence=memory` / `reliable=false`、没有新增依赖、没有提交 Git、未开始 E.10-D。

---

## 2. 阶段零基线

| 项 | 值 |
|---|---|
| 仓库根 | `E:\WorkBuddy\JobPilot AI\jobpilot` |
| Git 分支 | `main` |
| 提交数 | **0**（`fatal: ambiguous argument 'HEAD'`；分支尚无提交） |
| `git status --short` | 10 项未跟踪（`.env.example`、`.gitattributes`、`.gitignore`、`ai/`、`docker-compose.yml`、`docs/`、`nginx/`、`scripts/`、`server/`、`web/`） |
| 上一轮实施报告 | 存在（`docs/reports/E.10-C-approval-material-implementation.md`，37,837 B） |
| 上一轮补充审计 | 存在（`docs/reports/E.10-C-approval-material-followup-audit.md`） |
| 上一轮备份 | `backups/E10-C-2-20261130T100634Z/` **18 个文件**完整（server 10 / test 5 / web 3） |
| `app.persistence.mode` | `memory`（`application.yml` L38） |
| `reliable` | `false`（`ApprovalController` L167-168 `"in_memory"`, `false`） |
| Docker daemon | 不可达（未启动） |
| 42211 占用情况 | **未占用**（全仓 `grep -rn "42211"` 在 `server/src`、`web/src`、`docs/adr` 零命中） |

### 2.1 审查范围（实际文件，已逐一核对）

生产：`ApplicationService`（create/editContent）、`MaterialGenerationService`（generate/removeVersion 调用点）、`ApplicationMaterialStore`（内存实现）、`JdbcApplicationVersionRepository`、`JdbcApplicationMaterialRepository`、`ApplicationRepository`、`JdbcApplicationRepository`、`ApprovalService`（approve/consume，未改）、`ApiErrorCode`、`GlobalExceptionHandler`（未改，复用）。
前端：`web/src/api/applications.ts`、`web/src/views/ApplicationDetailView.vue`。
测试：`ApplicationConsistencyTest`、`JdbcAdapterSqlContractTest`、`GlobalExceptionHandlerTest`、`InMemoryApplicationRepository`（替身）、新增 2 个类。

§3 的矩阵是对全仓 `appendVersion(` / `INSERT INTO application_versions` / `removeVersion(` 的**穷举**结果，不是抽样。

---

## 3. 修改文件与备份清单

### 3.1 备份

```
backups/E10-C-2-FIX-20261130T105335Z/
├── server/app-repo/      ApplicationRepository.java
│                         ApplicationVersionRepository.java
│                         JdbcApplicationRepository.java
│                         JdbcApplicationVersionRepository.java
├── server/app-service/   ApplicationMaterialStore.java
│                         ApplicationService.java
│                         MaterialGenerationService.java
├── server/common/        ApiErrorCode.java
├── test/app-repo/        InMemoryApplicationRepository.java
│                         JdbcAdapterSqlContractTest.java
├── test/app-service/     ApplicationConsistencyTest.java
├── test/common/          GlobalExceptionHandlerTest.java
└── web/                  ApplicationDetailView.vue
                          applications.ts
                                                 合计 14 个既有文件
```

- 备份在**任何修改之前**创建（18:53），独立时间戳目录，**未覆盖**上一轮 `E10-C-2-…` 或任何历史备份。
- 两个**新增**文件无 BEFORE 哈希（`ApplicationVersionLockProtocolTest.java`、`VersionLimitJdbcIntegrationTest.java`），不伪造。

### 3.2 修改与新增一览（16 个文件）

| # | 文件 | 类型 | 关联 |
|---|---|---|---|
| 1 | `application/repository/ApplicationRepository.java` | 修改 | N-7 新增抽象 `lockByIdAndUserId` |
| 2 | `application/repository/JdbcApplicationRepository.java` | 修改 | N-7 `LOCK_ROW_SQL` + 实现 |
| 3 | `application/repository/ApplicationVersionRepository.java` | 修改 | N-9 `MAX_VERSIONS_PER_KIND` + 调用约束 javadoc |
| 4 | `application/repository/JdbcApplicationVersionRepository.java` | 修改 | N-9 上限 + N-7 当前读整组 version_no |
| 5 | `application/service/ApplicationMaterialStore.java` | 修改 | N-9 按 kind 计数 + 42211 |
| 6 | `application/service/ApplicationService.java` | 修改 | N-7 create 显式锁；editContent `@Transactional` + 锁 |
| 7 | `application/service/MaterialGenerationService.java` | 修改 | N-7 锁置于准备阶段之后、水位读取之前；`findCurrentForUpdate` |
| 8 | `common/api/ApiErrorCode.java` | 修改 | N-8 新增 42211 |
| 9 | `test/.../InMemoryApplicationRepository.java` | 修改 | 实现 no-op 锁（抽象方法强制） |
| 10 | `test/.../JdbcAdapterSqlContractTest.java` | 修改 | SQL 契约跟随（`MAX(version_no)` → 当前读整组） |
| 11 | `test/.../ApplicationConsistencyTest.java` | 修改 | 错误码断言 42201 → 42211 |
| 12 | `test/.../GlobalExceptionHandlerTest.java` | 修改 | 新增 42211 映射探针与断言 |
| 13 | `test/.../ApplicationVersionLockProtocolTest.java` | **新增** | N-7 顺序 5 例 + 事务代理边界 1 例 + N-9 memory 上限/并发 3 例（共 9 例） |
| 14 | `test/.../VersionLimitJdbcIntegrationTest.java` | **新增** | N-9 真实 MySQL 3 例（BLOCKED） |
| 15 | `web/src/api/applications.ts` | 修改 | N-8 前端码映射 `isVersionLimitError` |
| 16 | `web/src/views/ApplicationDetailView.vue` | 修改 | N-8 针对性提示（编辑/生成） |

---

## 4. BEFORE / AFTER SHA-256

### 4.1 生产代码

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| ApplicationRepository.java | `43a236eb417759af4823fa3ee14599b6e2be6870859f3bc89832562f27dd579d` | `0647de7e7a8fd7cccf67dbbab2341148803164defaa869f88c3ea1c6aba06ea8` | 31 |
| JdbcApplicationRepository.java | `66531a6dae1c30809c725d6b7a0d2498ea4a33966f21253815df905dc8257cda` | `d3575293a50f9697a5e674c02af1af3b8240edde8938a09b6f56f97315751f79` | 21 |
| ApplicationVersionRepository.java | `8f0a80ac3b845f542116e320a05bd34ec1c255efb07e8148f44f121d35bfe441` | `0963cd911905f7b8e4b19365a7390d0c2d13ce977c15756da7d974b8b830297d` | 17 |
| JdbcApplicationVersionRepository.java | `e528c14fa044d5b0f33a27e0ad802021cd64c6c7cddc5adce7bb48531820132a` | `e72336c9469e56b651609326215fcaa670ca9fabccbfa8442adaae196300592b` | 70 |
| ApplicationMaterialStore.java | `f22384d86db8ba955c56d9e8adc8740c05e800299d811c71cc5866fba2d11da9` | `935a7231bef9b9d90dd78c9ce90e896b6cee18d2240d255515cc48f42c6473ab` | 48 |
| ApplicationService.java | `e6f82e8717d4f9b71b85717794867c42a4c5e65b6b82b40927144cc38116896c` | `28f2e1ba4686d07b8c642c41aad8ee6fbd67ee9d297e071b2615e87836b811fb` | 29 |
| MaterialGenerationService.java | `2457f4570075dc7310edba4bbc6ec3d8243f46a7a4b1306c23ed59d527cccaa6` | `63e0110b7dec292af7e97a1ad1c7fc7d442593811461460fbb2b78249dd73fa5` | 16 |
| ApiErrorCode.java | `5a2a4541ec0388bb156a379dd33434ad605c01e3929b236db9f270056ed5b540` | `073a44a213f4f5563b015a4505dc620414673d51b1d17bdbcac76a09ba0fdd83` | 19 |

### 4.2 测试代码

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| InMemoryApplicationRepository.java | `f2dcae38651c5ddbe58fd899e4ce10ee739242a2d6a0c68a5c550666cc6f3d1c` | `983d7843d054e50ec19a6c110de3ab1eb8cf29529745e27ec46d971ee657effa` | 15 |
| JdbcAdapterSqlContractTest.java | `766cebdeb8ae5694a75b901fda602728de6b50a8a54fd0c8a2e90e7c33b87a99` | `06099802b8d812833096786530b3ca49cf2bf853dda116e0574112d72532f5a3` | 11 |
| ApplicationConsistencyTest.java | `18b14797a51c083cae63fc9839dd0efdd2151e2581a00caef8dc42f7f6829450` | `1947f78029f9020ecf2637c61a66248fbeba87a89685d5835b775c7ec99ea86a` | 4 |
| GlobalExceptionHandlerTest.java | `aeb6153f41d1a0439f9a0abfffac2136843e0a80481d474f1776fbe3a4330e50` | `8711953d13bb08d33ada8145185b71a3c5b2273d9436ad5b83dbf0cc826190e2` | 21 |
| ApplicationVersionLockProtocolTest.java | **（新增）** | `6547dfea30822465eea832e8a176d52b38ceb3f977b4c5256ac44c8a67deaa54` | 504 行 |
| VersionLimitJdbcIntegrationTest.java | **（新增）** | `f93f65eb10555302f0b1f1345882f6dfeeb3a34baf5d939dbdc73dca2798608c` | 268 行 |

### 4.3 前端

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| applications.ts | `3da78bc4312a8f74965d433b291f175cef465f27601dae44a663d7bc9116e379` | `55944fe84985dead8c6f23b4781ef5e413208b7e5b48d515592143a84c0c5328` | 16 |
| ApplicationDetailView.vue | `33a3a9b389401215a987e31c2145127194f33df24f72d5c7806cf34f51e536b2` | `6b015fd7ad0a130d8c94d14aa0cc15cfc43e7f8af4a60d0e75d38d3e120b7346` | 17 |

---

## 5. N-7：所有版本写入路径的锁协议矩阵

### 5.1 全仓穷举（生产代码）

| 搜索 | 结果 |
|---|---|
| `appendVersion(` 调用点 | `ApplicationService:153`（create）、`ApplicationService:260`（editContent）、`MaterialGenerationService:227`（generate）；实现：`ApplicationMaterialStore:92`、`JdbcApplicationMaterialRepository:64`、`JdbcApplicationVersionRepository:143` |
| `INSERT INTO application_versions` | 仅 `JdbcApplicationVersionRepository.INSERT_SQL`（一处） |
| `removeVersion(` | `MaterialGenerationService:240`（补偿）→ `JdbcApplicationMaterialRepository:95` → `JdbcApplicationVersionRepository:255`；内存 `ApplicationMaterialStore:216` |
| `ai/`、`scripts/`、`nginx/` | **0 命中**（无第二套写入实现） |

### 5.2 矩阵

| # | 写入路径 | 实现 | 先锁 application | 锁类型 | 锁与写入的事务边界 | 绕过路径 |
|---|---|---|---|---|---|---|
| 1 | 创建申请 + 首版本 | `ApplicationService.create`（`@Transactional` L101）→ `store.appendVersion` | **是**（L152 `applications.lockByIdAndUserId`，紧跟 L132 的 INSERT 之后、L153 的 append 之前） | JDBC `SELECT id FROM applications ... FOR UPDATE`；内存 no-op | 同一事务：申请 INSERT + 首版本写入 + 锁同提交/回滚 | 无（新行本已由 INSERT 持排他锁，显式锁是"协议显式化"） |
| 2 | 手动编辑 | `ApplicationService.editContent`（**新增 `@Transactional(rollbackFor=Exception.class)`** L245） | **是**（锁 L259，位于 L260 的 `appendVersion` 之前） | 同上 | 本次新增事务：锁 + 上限判定 + 版本 INSERT 同事务 | 无（原先**完全绕过**，本图已修复） |
| 3 | 重新生成 | `MaterialGenerationService.generate`（`@Transactional` L147） | **是**（L217，位于生成器调用之后、L223 的水位当前读之前） | 同上 | 同一事务（⑥–⑦ 提交阶段） | 无 |
| 4 | 生成失败补偿删除 | `MaterialGenerationService:240` → `removeVersion` | **继承**（调用时已持有父行锁，同一事务） | 同上 | `REQUIRED` 加入外层事务；回滚由事务保证 | 若被独立调用（无外层事务）则不满足协议，属使用方缺陷（已写入 javadoc） |
| 5 | 内存实现 | `ApplicationMaterialStore.appendVersion`（`synchronized`） | 不适用（无 DB 事务） | JVM 方法级 `synchronized`（粗粒度，理由见 §9.3） | 临界区内完成计数/判上限/分配/写入 | 不适用 |

### 5.3 关键结论（与上一轮审计的差别）

上一轮审计的 F-1（"父行锁保护并发版本创建不成立"）**已修复**：

- 之前：三条写路径**都不取**父锁，`editContent` 连事务都没有；
- 现在：三条写路径**都**在同一事务内先取同一父行（`applications` 表同一主键行）；
- 因此"N-2 靠间隙锁"这一不确定依赖被**替换为**"靠共同父行锁串行化"——与优化器选哪个索引、锁多少间隙无关。

> 仍然成立的前提：**所有写者都必须走这三个 Service 入口**。绕过 Service 直连 SQL 写 `application_versions` 的外部程序不在此协议内（见 §20 R-3）。

---

## 6. 每条路径的锁位置与事务边界（精确行号）

| 路径 | 锁调用位置 | 事务声明 | 事务内顺序 |
|---|---|---|---|
| `create` | `ApplicationService.java:152` | `@Transactional(rollbackFor = Exception.class)` L101 | INSERT application（L132）→ **lock（L152）** → appendVersion（L153） → 失败时 softDelete 标记（同事务） |
| `editContent` | `ApplicationService.java:259` | **新增** `@Transactional(rollbackFor = Exception.class)`（L245） | requireApplication（L247）→ 空白/长度校验（L248-256）→ **lock（L259）** → appendVersion（L260） |
| `generate` | `MaterialGenerationService.java:217` | `@Transactional(rollbackFor = Exception.class)` L147 | ①上下文 ②事实准入 ③锚点校验 ④生成器选择（可能 HTTP）⑤组装 → **lock（L217）** → `findCurrentForUpdate`（L223）→ appendVersion（L227）→ 写引用（L234） |
| 补偿 `removeVersion` | 无独立锁调用 | `REQUIRED`（加入 generate 事务） | 版本创建成功后写引用失败 → `removeVersion`（L240）在**同一持锁事务**内删引用+删版本 |

**Spring 代理生效性**：`ApplicationService` 由 `ApplicationConfiguration#applicationService`（`@Bean`）注册，Controller 注入的是代理；`editContent` 无同类内部 self-invocation（`create` 直接调 `store.appendVersion`，不调 `this.editContent`）。已在 javadoc 写明"若改为 `this.editContent(...)` 会静默失效"。

**代理与事务边界的实测证据（不需要数据库）**：新增用例 `editContentRunsInsideRealTransactionBoundary` 用"计数型事务管理器 + `@EnableTransactionManagement`"装配真实 Bean，断言
`AopUtils.isAopProxy(applicationService) == true`、成功调用 `begun=1/committed=1/rolledBack=0`、业务异常 `begun=2/rolledBack=1` 且零写入。这证明 `@Transactional` **不是**装饰性注解。

**不把外部调用纳入锁范围**：`generate` 的锁刻意放在生成器选择之后（④ 可能是一次 AI 服务 HTTP 调用的位置），准备阶段不持锁——满足"不得为简单而扩大锁范围到外部网络调用"。

---

## 7. consume / approve 与版本写入的统一锁顺序证明

### 7.1 统一顺序

```
approve :  applications(FOR UPDATE) → approvals(identity/kind FOR UPDATE) → application_versions(当前版本 FOR UPDATE) → INSERT
consume :  applications(FOR UPDATE) → approvals(id FOR UPDATE)            → application_versions(当前版本 FOR UPDATE) → UPDATE(CAS)
edit    :  applications(FOR UPDATE) →                                       application_versions(整组 FOR UPDATE)     → INSERT
generate:  applications(FOR UPDATE) →                                       application_versions(当前版本 FOR UPDATE) → INSERT → refs INSERT → (可选) DELETE
```

四条路径的**首把锁都是 `applications` 同一行**，均未出现 `approvals → applications` 或 `application_versions → applications` 的反向获取。

### 7.2 代码证据

| 项 | 位置 |
|---|---|
| `approve` 父行锁在最前 | `ApprovalService.approve` L141（在 ② 存在性校验与 ③ 历史判定之前） |
| `consume` 父行锁在决策读之前 | `ApprovalService.consume` L253（其后 L255 审批行当前读、L278 水位当前读） |
| 版本写入父行锁 | `ApplicationService:150/246`、`MaterialGenerationService:208` |
| 两处使用**同一 SQL 形状** | `JdbcApprovalRepository.LOCK_APPLICATION_SQL`（`SELECT id FROM applications WHERE user_id=? AND id=? FOR UPDATE`）与新增 `JdbcApplicationRepository.LOCK_ROW_SQL`（同一条语句、同一索引 `uk_applications_user_row (user_id, id)`） |

### 7.3 测试证据（断言本体）

| 测试 | 断言 |
|---|---|
| `create_locksParentBeforeFirstVersion` | `assertThat(events).containsExactly("lock", "append")` |
| `editContent_locksParentBeforeAppend` | `assertThat(events).containsExactly("lock", "append")`；空白内容场景 `assertThat(events).isEmpty()` |
| `generate_locksAfterGeneratorAndBeforeWatermark` | `assertThat(events).containsExactly("generate", "lock", "watermark", "append")`（证明锁晚于生成器、早于水位读与写入） |
| `consume_keepsUnifiedLockOrder` | `assertThat(events).startsWith("app-lock", "approval-read", "watermark", "cas")`；并断言 `indexOf("app-lock") < indexOf("approval-read")` 与 `< indexOf("watermark")` |
| `bothPaths_lockSameApplicationRow` | 版本写入路径 `containsExactly("lock","append")`；审批路径 `contains("app-lock")` 且 `indexOf("app-lock") < indexOf("watermark")` |
| `editContentRunsInsideRealTransactionBoundary` | `assertThat(AopUtils.isAopProxy(proxied)).isTrue()`；成功调用后 `begun == 1 && committed == 1 && rolledBack == 0`；业务异常后 `begun == 2 && rolledBack == 1`，且版本数不变（`hasSize(before)`） |

> 这些断言证明的是**调用顺序**，不是真实数据库阻塞。真实阻塞见 §11（BLOCKED）。

---

## 8. N-8：42211 未占用核验与全链路映射

### 8.1 占用核验（实施前）

| 检查 | 结果 |
|---|---|
| `grep -rn "42211" server/src web/src docs/adr` | **0 命中**（常量、测试、接口、文档均未占用） |
| `ApiErrorCode` 现有 422 段 | 42201–42210 已用；42211 紧接其后，未冲突 |
| 契约测试约束 | `ApiErrorCodeContractTest` 要求"前三位 == HTTP 状态"与"码值唯一"→ `42211/100 = 422` ✔ |

### 8.2 新增常量

`common/api/ApiErrorCode.java`（插在 42210 之后）：

```java
APPLICATION_VERSION_LIMIT_REACHED(42211,
        "材料版本数量已达上限（50），无法继续创建", HttpStatus.UNPROCESSABLE_ENTITY),
```

javadoc 记录了两条理由：为什么单列（42201 已承载 ≥4 类语义、前端无法给针对性引导）、为什么 422 而非 409（重试无意义）。

### 8.3 全链路映射

| 层 | 行为 | 证据 |
|---|---|---|
| 抛出 | `BusinessException(APPLICATION_VERSION_LIMIT_REACHED, defaultMessage())` | 内存 `ApplicationMaterialStore:112-117`；JDBC `JdbcApplicationVersionRepository:160-166` |
| 映射 | `GlobalExceptionHandler.handleBusiness` 使用 `ex.httpStatus()`（422）与 `ex.getMessage()` | `GlobalExceptionHandler:49-61`（未改） |
| 响应体 | `{code:42211, message:"材料版本数量已达上限（50），无法继续创建", data:null, timestamp, requestId}` | `ApiResponse.error` L47-56 |
| 前端识别 | `isVersionLimitError(error)` → `error.code === 42211` | `web/src/api/applications.ts`（新增 `APPLICATION_VERSION_LIMIT_CODE = 42211`） |
| 前端提示 | 编辑：**「该材料类型的版本已达上限（50 个），无法再保存为新版本。你当前的编辑内容仍保留在下方输入框中（不会丢失）；历史 50 个版本完整保留，如需继续修改请新建申请。」** 生成：提示无法继续生成并建议新建申请 | `ApplicationDetailView.vue` 的 `saveEdit` / `generateDraft` catch |
| 与 42201 的关系 | **未改动**任何既有 42201 使用点（9 处） | `grep ApiErrorCode.BUSINESS_ERROR` 仍为 9 处 |

### 8.4 测试

| 测试 | 断言 | 结果 |
|---|---|---|
| `GlobalExceptionHandlerTest.versionLimitReached_usesDedicatedCode` | HTTP 422 + `$.code=42211` + `$.message` 精确等于「材料版本数量已达上限（50），无法继续创建」+ `data` 不存在 + `requestId` 非空 + 响应体不含 `"code":42201` | **PASS** |
| `ApiErrorCodeContractTest` | 新增码满足五位制、前三位==HTTP、码值唯一、消息非空 | **PASS**（102 例） |
| `ApplicationConsistencyTest` / `ApplicationVersionLockProtocolTest` | 服务层抛出的 errorCode 精确等于 `APPLICATION_VERSION_LIMIT_REACHED` | **PASS** |
| 前端映射测试 | **NOT_RUN**——项目无前端测试框架，引入 vitest/jest 属"新增依赖"（被禁）。仅以 `vue-tsc` + `vite build` 静态验证；见 §20 R-5 | **NOT_RUN** |

---

## 9. N-9：memory / JDBC 统一 50 版本上限

### 9.1 统一口径

- 权威常量：`ApplicationVersionRepository.MAX_VERSIONS_PER_KIND = 50`（端口层唯一来源）。
- 口径：**每个 `(application, kind)` 各 50**（不是每申请 50）。
- `ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION` 保留为**别名**（`= MAX_VERSIONS_PER_KIND`），避免破坏既有测试与调用点。
- 达到上限 → 42211；**不删除、不覆盖、不静默裁剪**；失败发生在分配 versionNo/id **之前**。

### 9.2 memory 实现

`ApplicationMaterialStore.appendVersion`（`synchronized`）：

```java
long sameKind = versions.values().stream()
        .filter(version -> version.userId() == userId && version.kind() == kind)
        .count();
if (sameKind >= ApplicationVersionRepository.MAX_VERSIONS_PER_KIND) {
    throw new BusinessException(APPLICATION_VERSION_LIMIT_REACHED, ...defaultMessage());
}
int nextVersionNo = ... max(versionNo) + 1;   // 之后才分配 id/写入
```

- "计数 → 判上限 → 分配号 → 写入"在**同一临界区**（方法整体 `synchronized`）内，并发不可能越过上限。
- 计数同时按 `userId` 过滤（申请本就属于单一用户，此过滤是冗余的严格化）。

### 9.3 memory 锁粒度（按要求说明原因与影响）

采用**方法级粗锁**（跨 application 串行），理由：

1. 本类共享全局 `versionSequence` / `refSequence`，细粒度锁仍需对序列加锁；
2. 每 application 一把锁需要淘汰策略，否则锁对象随申请数无限增长（易引入生命周期缺陷）；
3. 内存模式本身是单实例开发态（重启丢失，`persistence=memory`），写并发极低。

**影响**：多申请并发写会在进程内排队；不影响正确性，也不跨进程。已在类 javadoc 写明"若未来内存模式承载真实并发，应改为分段/每申请锁并配套淘汰"。

### 9.4 JDBC 实现（原子性来源）

```java
// 调用方已持有 applications 父行锁（N-7）
List<Integer> existing = jdbc.query(VERSION_NOS_FOR_UPDATE_SQL, ...);   // 当前读整组
if (existing.size() >= MAX_VERSIONS_PER_KIND) throw 42211;
int versionNo = existing.max().orElse(0) + 1;
INSERT ...
```

- `VERSION_NOS_FOR_UPDATE_SQL` = `SELECT version_no FROM application_versions WHERE user_id=? AND application_id=? AND kind=? FOR UPDATE`
  - 替换了原 `SELECT COALESCE(MAX(version_no),0)+1`：**聚合查询无法加锁定子句**，且普通聚合在 RR 下读快照；
  - 一次返回该组全部 version_no（≤50 个 int），同时得到"数量"与"下一个号"，**数量与号同源**（避免"数量已满但 MAX 未满"的错位，例如补偿删除后两者不等）。
- **为什么不再依赖 `LIMIT 1` 间隙锁**：上限正确性由"所有写者共用同一父行锁"串行化保证；`FOR UPDATE` 在此是纵深防御 + 解决"快照早于锁"的旧水位问题。
- 保留 `DuplicateKeyException` 重试（≤5 次）；重算同样走当前读，因此重试不会再被固定快照卡住。

---

## 10. 50 / 51 边界测试

| 编号 | 场景 | 断言 | 类型 | 结果 |
|---|---|---|---|---|
| B-1 | 第 1–50 个成功、第 51 个 42211、50 个历史完整、首尾正文与哈希不变、无第 51 号 | `ApplicationConsistencyTest.versionCapRejectsFiftyFirstVersionAndKeepsHistory`：`hasSize(50)`、版本号 1..50 无缺号、`errorCode == APPLICATION_VERSION_LIMIT_REACHED`、`first.contentHash == sha256("初稿")`、末版内容/hash 一致、`noneMatch(versionNo > 50)` | 内存 | **PASS** |
| B-2 | 上限按 application 隔离（A 满不影响 B、不影响另一用户） | `ApplicationConsistencyTest.versionCapIsPerApplicationAndPerUser` | 内存 | **PASS** |
| B-3 | 上限按 kind 独立（resume 满 50 后 cover 从 v1 起） | `ApplicationVersionLockProtocolTest.limitIsPerKind`：`cover.versionNo() == 1`、`cover.kind() == COVER` | 内存 | **PASS** |
| B-4 | 第 51 个 42211 + 历史 50 完整 + 首尾未被改写 | `ApplicationVersionLockProtocolTest.fiftyFirstVersionRejectedWithDedicatedCode` | 内存 | **PASS** |
| B-5 | 失败不消耗版本号 | B-1/B-4 均断言 `max(versionNo) == 50` 且不存在 51 号；`ApplicationConsistencyTest` 另断言 `noneMatch(versionNo > MAX)` | 内存 | **PASS** |
| B-6 | 失败不创建 Approval / Claim 引用 | 该路径**不调用**审批端口与引用端口（`appendVersion` 只写版本）——属结构性不可能；测试以"零新增版本"覆盖 | 内存 | **PASS（结构性）** |
| B-7 | JDBC 50/51 边界 + 哈希不变 | `VersionLimitJdbcIntegrationTest.fiftyVersionsSucceedAndFiftyFirstRejected` | 真实 MySQL | **BLOCKED** |
| B-8 | JDBC 上限按 kind 独立 | `VersionLimitJdbcIntegrationTest.limitIsPerKindInJdbc` | 真实 MySQL | **BLOCKED** |

---

## 11. 并发测试结果及测试类型

| 编号 | 场景 | 实现 | 类型 | 结果 |
|---|---|---|---|---|
| C-1 | memory 60 并发创建，最多写下 50 | `ApplicationVersionLockProtocolTest.concurrentEditNeverExceedsLimit`：16 线程池、60 任务、`CountDownLatch` 同起点；断言 `success == 49`（已有 v1）、`limited == 11`、其余失败为 0、`hasSize(50)`、versionNo 去重后仍 50、`max == 50` | **进程内并发（真实线程）** | **PASS** |
| C-2 | JDBC 60 并发在父行锁下不越界 | `VersionLimitJdbcIntegrationTest.concurrentAppendNeverExceedsLimit`：16 线程 × 60 任务，每任务在 `TransactionTemplate` 内 `lockByIdAndUserId` + `appendVersion`；断言 `success == 50`、`limited == 10`、无其他异常、`COUNT(*) == 50`、`COUNT(DISTINCT version_no) == 50` | **真实 MySQL 并发** | **BLOCKED** |
| C-3 | 真实两连接阻塞/时序（上一轮 N-2 探针） | `ApprovalJdbcConcurrencyIntegrationTest` 18 例（含 `approveWaitsForConcurrentVersionInsert_thenRejects`、`consumeWaitsForConcurrentVersionInsert_thenRejects`） | 真实 MySQL | **BLOCKED** |
| C-4 | 并发批准/消费语义 | `ApprovalServiceTest.⑩⑩a` | 进程内并发 | **PASS** |

> C-1 是"真正的多线程并发"（不是 mock），但内存实现无数据库锁，因此它只证明 **Store 临界区** 的正确性；"父行锁在真实 InnoDB 上的串行化"只有 C-2/C-3 能证明，二者均为 BLOCKED。**未把任一 Skipped 计入 PASS。**

---

## 12. 生成失败补偿测试

| 测试 | 断言 | 类型 | 结果 |
|---|---|---|---|
| `MaterialGenerationServiceTest.C20` | 引用写入失败 → 本次版本被精确移除，历史版本不受影响 | 内存 | **PASS** |
| `MaterialGenerationServiceTest.C21` | 补偿本身失败 → 原始异常为主、补偿异常为 suppressed | 内存 | **PASS** |
| `MaterialGenerationServiceTest.C19` | 版本创建失败 → 原始异常传播、零 refs | 内存 | **PASS** |
| `ApplicationVersionLockProtocolTest.generate_locksAfterGeneratorAndBeforeWatermark` | 生成路径锁在生成器之后、水位与写之前（补偿发生在同一持锁事务内） | 内存 | **PASS** |
| `MaterialGenerationJdbcIntegrationTest.C`（真实 FK 冲突回滚，零版本零引用） | 两条语句同事务回滚 | 真实 MySQL | **BLOCKED** |

**未削弱补偿行为**：`MaterialGenerationService` 的失败分支（L233-242）**未改动**；`removeVersion` 仅新增 javadoc，逻辑与事务注解不变。补偿仍按**精确 versionId** 删除（`DELETE ... WHERE user_id=? AND application_id=? AND id=?`），不可能误删并发请求创建的版本。

---

## 13. 全量测试统计

命令：`cd jobpilot/server && ./mvnw -o test`（2026-11-30 19:06 执行，Docker 未运行）

| 指标 | 数值 |
|---|---|
| 测试类 | **98**（上一轮 96，+2 新增类） |
| 运行 | **1107** |
| **PASS** | **1030** |
| **FAIL** | **0** |
| **ERROR** | **0** |
| **SKIPPED** | **77** |
| BUILD | **SUCCESS** |

与上一轮（1092 / 1018 / 0 / 0 / 74）相比：**+15 运行、+12 PASS、+3 SKIPPED**（新增 12 例非 DB 用例全部通过；新增 3 例真实库用例全部跳过）。

### 13.1 分类

| 分类 | 数量 | 说明 |
|---|---|---|
| PASS | 1030 | 含本轮新增：锁协议/事务边界 9 例、42211 异常映射 1 例、`ApiErrorCodeContractTest` +2（参数化） |
| FAIL | 0 | — |
| ERROR | 0 | — |
| SKIPPED | 77 | 见下 |
| **BLOCKED** | **27** | 审批并发 18 + 材料生成 JDBC 6 + 版本上限 JDBC 3（全部需真实 MySQL） |
| **NOT_RUN** | 3 项 | 前端浏览器运行时、前端错误映射自动化测试（无框架）、真实库 27 例补测 |

跳过分解（77 = 上一轮 74 + 3）：

| 类 | 数量 |
|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest` | 18 |
| `JdbcResumeRepositoryTest` | 10 |
| `JdbcClaimRepositoryTest` | 8 |
| `JdbcJobMatchRepositoryTest` | 7 |
| `MaterialGenerationJdbcIntegrationTest` | 6 |
| `JdbcSessionRepositoryTest` | 6 |
| `JdbcJobRepositoryTest` | 6 |
| `JdbcUserProfileRepositoryTest` | 6 |
| `JdbcUserRepositoryTest` | 5 |
| **`VersionLimitJdbcIntegrationTest`** | **3（本轮新增）** |
| `AuthEndpointTest` | 1 |
| `JobPilotApplicationTests` | 1 |

### 13.2 关键类逐类结果

| 类 | 运行 | 通过 | 跳过 |
|---|---|---|---|
| `ApplicationVersionLockProtocolTest` | 9 | **9** | 0 |
| `ApplicationConsistencyTest` | 16 | 16 | 0 |
| `JdbcAdapterSqlContractTest` | 6 | 6 | 0 |
| `GlobalExceptionHandlerTest` | 11 | 11 | 0 |
| `ApiErrorCodeContractTest` | 102 | 102 | 0 |
| `ApplicationEndpointTest` | 11 | 11 | 0 |
| `ApplicationApprovalWorkflowTest` | 2 | 2 | 0 |
| `MaterialGenerationServiceTest` | 28 | 28 | 0 |
| `ApprovalServiceTest` | 23 | 23 | 0 |
| `VersionLimitJdbcIntegrationTest` | 3 | 0 | **3（BLOCKED）** |
| `ApprovalJdbcConcurrencyIntegrationTest` | 18 | 0 | **18（BLOCKED）** |
| `MaterialGenerationJdbcIntegrationTest` | 7 | 1（装配） | **6（BLOCKED）** |

---

## 14. 前端检查与构建

| 检查 | 命令 | 结果 |
|---|---|---|
| TypeScript | `npx vue-tsc --noEmit` | **通过**（exit 0） |
| 构建 | `npm run build` | **通过**（`✓ built in 1.93s`；`index-*.js` 880.34 kB，chunk 体积警告为既有现象） |
| 浏览器运行时 | — | **NOT_RUN**（需后端 + MySQL；Docker 未授权） |
| 错误映射自动化测试 | — | **NOT_RUN**（项目无前端测试框架；新增测试框架 = 新增依赖，被禁） |

---

## 15. V1–V18 SHA-256 对比

| 文件 | SHA-256 | 与基线 |
|---|---|---|
| V1 | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` | 一致 |
| V2 | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` | 一致 |
| V3 | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` | 一致 |
| V4 | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` | 一致 |
| V5 | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` | 一致 |
| V6 | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` | 一致 |
| V7 | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` | 一致 |
| V8 | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` | 一致 |
| V9 | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` | 一致 |
| V10 | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` | 一致 |
| V11 | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` | 一致 |
| V12 | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` | 一致 |
| V13 | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` | 一致 |
| V14 | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | 一致 |
| V15 | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` | 一致 |
| V16 | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` | 一致 |
| V17 | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` | 一致 |
| V18 | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` | 一致 |

---

## 16. V19 是否存在

**否。** `server/src/main/resources/db/migration/` 内文件数 = **18**，最大版本号为 V18；本轮未新建任何迁移文件，也未执行 Flyway。

## 17. ADR 是否变化

**未变化。** `docs/adr/` 四个文件（ADR-001、ADR-002、ADR-003、ADR-003 .bak）mtime 均为 **2026-11-23**，早于本轮。

## 18. persistence / reliable 状态

| 项 | 值 | 是否改动 |
|---|---|---|
| `app.persistence.mode` | `memory`（`application.yml:38`） | 未改 |
| API `persistence` | `in_memory`（`ApprovalController:167`） | 未改 |
| API `reliable` | `false`（`ApprovalController:168`） | 未改 |
| 响应头 | `X-JobPilot-Approval-Persistence: in_memory` / `-Reliable: false` | 未改 |

## 19. 未启动 Docker / 未连库 / 未执行 SQL 的证据

| 检查 | 证据 |
|---|---|
| Docker | `docker info --format '{{.ServerVersion}}'` → `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine ... The system cannot find the file specified.`（本轮仅此一次只读查询，未启动） |
| 数据库连接 | 无连接：`VersionLimitJdbcIntegrationTest` 在 `@BeforeAll` 仅做 `TestDatabases.reachable()` 探测（失败即 false），`@BeforeEach` 的 `assumeTrue` 使 3 例全部跳过；`ApprovalJdbcConcurrencyIntegrationTest` 18 例、`MaterialGenerationJdbcIntegrationTest` 6 例同样跳过 |
| SQL 执行 | 本轮未执行任何 SQL（无 migrate/repair/clean/DROP/TRUNCATE/恢复/DML） |
| Flyway | 未运行 |
| 数据库写入 | 无。唯一写入为源码 16 个文件、备份 14 个文件、`target/` 编译产物、`web/dist/` 构建产物、本报告 |

---

## 20. 未解决问题与真实 MySQL 后续补测清单

### 20.1 未解决问题

| # | 问题 | 状态 | 影响 |
|---|---|---|---|
| R-1 | 真实库并发/阻塞未经运行验证（27 例 BLOCKED） | 未关闭 | N-7 父行锁与 N-9 上限的**数据库层**行为缺运行证据 |
| R-2 | `findCurrentForUpdate` 的锁范围/执行计划仍未 EXPLAIN | 未关闭（影响已降低） | 上限正确性已不依赖它（改由父行锁串行化）；但 `consume` 的水位判定仍依赖它 + 父锁组合 |
| R-3 | 绕过 Service 层直连 SQL 写 `application_versions` 可越过上限/锁协议 | 设计外 | 本系统所有写路径均已收敛；外部脚本不在协议内 |
| R-4 | memory 采用方法级粗锁（跨申请串行） | 已接受并说明 | 仅内存开发态；不影响正确性 |
| R-5 | 前端错误映射无自动化测试 | 未关闭 | 仅静态验证；需引入测试框架（新依赖，待裁决） |
| R-6 | JDBC 上限依赖"所有写者先取父行锁"的调用约定（Port javadoc 已声明，非编译期强制） | 已文档化 | 新增写路径若忘记加锁会退化 |

### 20.2 真实 MySQL 补测清单（待授权启动环境）

固定 `TestDatabases` → `jobpilot_test`，禁止指向 `jobpilot`。

| # | 用例 | 预期 |
|---|---|---|
| 1 | `VersionLimitJdbcIntegrationTest.fiftyVersionsSucceedAndFiftyFirstRejected` | 50 成功、51 个 42211、零残留、首尾哈希不变 |
| 2 | `VersionLimitJdbcIntegrationTest.limitIsPerKindInJdbc` | resume 满后 cover 从 v1 起 |
| 3 | `VersionLimitJdbcIntegrationTest.concurrentAppendNeverExceedsLimit` | 50 成功 / 10 个 42211 / 无死锁 / version_no 1..50 唯一 |
| 4 | `ApprovalJdbcConcurrencyIntegrationTest`（18 例，含 N-1/N-2 时序探针） | 全绿 |
| 5 | `MaterialGenerationJdbcIntegrationTest`（6 例） | 事务回滚/补偿/隔离 |
| 6 | 新增建议：`EXPLAIN` 确认 `VERSION_NOS_FOR_UPDATE_SQL` 使用 `uk_appver_app_kind_no` | 命中该唯一索引 |
| 7 | 新增建议：`performance_schema.data_locks` 观测父行锁与版本行锁的持有范围 | 符合预期 |
| 8 | 新增建议：两连接并发 `editContent` 真阻塞实验（一连接持父锁） | 另一连接阻塞至提交 |
| 9 | 新增建议：JDBC 路径 `content_hash == sha256(正文)` 列值断言（上一轮遗留） | 相等 |

命令（授权后）：

```
./mvnw -o test -Dtest=VersionLimitJdbcIntegrationTest,ApprovalJdbcConcurrencyIntegrationTest,MaterialGenerationJdbcIntegrationTest
```

---

## 附 A：审计偏差（如实登记）

| 编号 | 偏差 | 原因 |
|---|---|---|
| D-1 | `NEXT_VERSION_NO_SQL`（`MAX(version_no)+1`）被 `VERSION_NOS_FOR_UPDATE_SQL`（当前读整组）替换，并同步修改 `JdbcAdapterSqlContractTest` 的静态断言 | 聚合查询不能加锁定子句；且上限需要"数量"而非"MAX"。既有契约测试因此调整断言（不是放宽：新增了 `FOR UPDATE` 与 `kind = ?` 的断言） |
| D-2 | `ApplicationConsistencyTest` 的错误码断言由 42201 改为 42211 | N-8 裁决直接导致；同一用例其余断言（50 个保留、首尾不变、无 51 号）不变 |
| D-3 | 内存上限口径从"每申请 50"改为"每申请每 kind 50" | N-9 裁决。既有用例 `versionCapIsPerApplicationAndPerUser` 只用单一 kind，故不受影响并仍通过 |
| D-4 | `create` 增加了一次显式 `lockByIdAndUserId` 调用（对本事务已持锁的行重复加锁） | 让"每条写路径都调用父行锁端口"可被测试断言；无副作用、无额外事务 |
| D-5 | `MAX_VERSIONS_PER_APPLICATION` 保留为 `MAX_VERSIONS_PER_KIND` 的别名 | 兼容既有测试/调用点，避免大范围改名 |
| D-6 | 前端错误映射测试未落地 | 无前端测试框架；引入属新增依赖（禁止） |
| D-7 | `InMemoryApplicationRepository`（测试替身）新增 no-op 锁 | 端口方法为**抽象方法**（不给 default 空实现），避免 JDBC 变体静默退化为无锁；代价是替身必须显式实现 |

## 附 B：冻结边界自检

| 约束 | 状态 |
|---|---|
| 未修改 V1–V18 | ✅（§15 逐条一致） |
| 未创建 V19 | ✅（18 文件） |
| 未修改 Accepted ADR | ✅（mtime 2026-11-23） |
| 未修改 Claim 准入规则 | ✅（`ClaimService`/`ClaimAdmissionPolicy` 零改动） |
| 未修改 `content_hash` 语义 | ✅（仍 SHA-256(UTF-8 正文)，仍服务端计算） |
| 未修改 40911 / 40910 / 42210 语义 | ✅（`ApprovalService` 本轮零改动，相关测试全绿） |
| 未改变 N-3（编辑/再生成不自动 void） | ✅（`editContent`/`generate` 无审批交互） |
| 未自动登录/投递/发送 | ✅（无相关调用；前端仍无消费入口） |
| 未改 `persistence=memory` / `reliable=false` | ✅ |
| 未新增 Redis/MQ/LangGraph/依赖 | ✅（`pom.xml`、`package.json` 未改） |
| 未提交 Git | ✅（0 commits，未 add） |
| 未启动 Docker / 未连库 / 未执行 SQL | ✅（§19） |
| 未开始 E.10-D | ✅ |

**本阶段结束，停止。等待验收。**

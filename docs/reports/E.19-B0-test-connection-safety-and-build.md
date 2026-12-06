# E.19-B0 测试连接安全加固与构建准备报告

- 阶段：E.19-B0
- 执行时间：2026-12-03 17:56–18:05（CST）
- 上游：E.19-A-R（配置隔离已接受）
- 备份目录：`backups/E19-B0-20261203T095734Z/`（3 个被改文件的 BEFORE 副本 + `SHA256SUMS-BEFORE.txt` + `SHA256SUMS-BACKUP-COPY.txt`）
- 报告文件：`docs/reports/E.19-B0-test-connection-safety-and-build.md`

> 状态口径：PASS = 已执行且通过；FAIL = 已执行且失败；ERROR = 执行出错；SKIPPED / BLOCKED / NOT_RUN 一律**不计入** PASS。

---

## 1. 阶段目标与授权边界

**目标**：根除"测试代码遗漏 `DB_PORT` 时静默连 3307 开发库"的风险；建立端口白名单与实例指纹校验；完成 Server 构建。

**已执行**（均在授权内）：读代码、改测试代码（最小）、新增测试、跑纯单元测试、`mvnw clean package`。

**未执行**（严格遵守）：未启动/停止任何容器；未 `docker compose up/down/build`；未连接任何 MySQL；未执行 SQL/Flyway；未创建数据库或用户；未加载夹具；未运行 JDBC 集成测试；未启动 JAR；未改业务代码/迁移/ADR；未 commit。

---

## 2. 修改前真实基线（实测）

| 项 | 实测 | 判定 |
|---|---|---|
| Git 根 / 分支 / 提交数 | `E:/WorkBuddy/JobPilot AI/jobpilot` / `main` / **0** | PASS |
| 未跟踪 | `-uall` **572**，折叠 **11** | 与 E.19-A-R 结束时一致 |
| E.19-A-R 报告 | 存在 | PASS |
| `docker-compose.test.yml` | 存在，`aa4a17bf1d72b5ff…` | 与 E.19-A-R 交付一致 |
| `docker-compose.yml` | `4bcc9e581b5a8c2c…` | 与 E.19-A-R BEFORE 一致 |
| ADR-001/002/003 | `a389d693…` / `4891502b…` / `8082a60b…` | 未变 |
| V1–V18 | 18 个文件，**无 V19** | 未变 |
| `app.persistence.mode` | `application.yml:38 → memory` | 未变 |

---

## 3. 3307 静默回退的完整调用链（修改前）

### 3.1 调用链

```
[10 个 JDBC 测试类]
   ├─ @BeforeAll: TestDatabases.reachable()        ← 决定是否 assumeTrue 跳过
   ├─ @BeforeAll/@BeforeEach:
   │     ├─ TestDatabases.openConnection()          ← DriverManager.getConnection(url(), …)
   │     └─ TestDatabases.dataSource()              ← DriverManagerDataSource(url())
   └─ 少数类静态字段: private static final String URL = TestDatabases.url();
                       ↓
              TestDatabases.url()
                = "jdbc:mysql://" + env("DB_HOST","127.0.0.1")
                  + ":" + env("DB_PORT", "3307")     ← ★ 静默回退点（唯一）
                  + "/jobpilot_test?..."
                       ↓
              JDBC 驱动 → 实际连接 127.0.0.1:3307/jobpilot_test
```

### 3.2 逐项查清（任务书 §四 的 6 个问题）

| # | 问题 | 结论 | 证据 |
|---|---|---|---|
| 1 | 哪些代码用 3307 作默认端口 | **仅 1 处**：`TestDatabases.url()` 的 `env("DB_PORT","3307")`（另 2 处是注释） | `grep -rn 3307 server/src` 仅命中 `TestDatabases.java:23,47` |
| 2 | 哪些测试能覆盖默认值 | 全部 10 个 JDBC 测试类都**不能**覆盖——它们只调用 `url()`/`dataSource()`/`openConnection()`，端口一律来自该 `env` | 见 §3.3 引用清单 |
| 3 | 环境变量未设置是否自动回退 | **是**（这是本次要消除的缺陷） | 同上 |
| 4 | 是否有测试类自行硬编码地址 | **无硬编码端口**；但 2 个类自建 `SimpleDriverDataSource`，只用 `TestDatabases.url()/user()/password()`，**绕过了类内的库名/UUID 校验** | `JdbcClaimRepositoryTest:286`、`JdbcJobMatchRepositoryTest:77`（修改前） |
| 5 | 是否有绕过 `TestDatabases` 的连接路径 | **有 2 条**，均非"运行期静默连接"：① `PersistenceModeWiringTest` 用 `jdbc:mysql://127.0.0.1:3306/jobpilot_unused` 构造 `DriverManagerDataSource`，但**从不取连接**（懒连接，仅用于装配断言）；② `JobPilotApplicationTests` 由 `@EnabledIfEnvironmentVariable(JOBPILOT_RUN_STARTUP_TEST=true)` 门控，启用后走 `application.yml` 的 `spring.datasource`（`DB_HOST` 默认 `mysql`），**完全不经 `TestDatabases`** | 见两文件源码注释与用法 |
| 6 | 是否有测试启动时自动连库 | **无强制连接**。10 个 JDBC 类在 `@BeforeAll` 先探测；`JobPilotApplicationTests` 默认未启用 | Surefire：77 SKIPPED |

### 3.3 受影响的测试类（10 个）

`JdbcUserRepositoryTest`、`JdbcUserProfileRepositoryTest`、`JdbcResumeRepositoryTest`、`JdbcJobRepositoryTest`、`JdbcJobMatchRepositoryTest`、`JdbcClaimRepositoryTest`、`JdbcSessionRepositoryTest`、`VersionLimitJdbcIntegrationTest`、`MaterialGenerationJdbcIntegrationTest`、`ApprovalJdbcConcurrencyIntegrationTest`。

**确认完整后才开始修改**——本节即修改前完成的调用链证据。

---

## 4. 修改方案与安全边界

### 4.1 三道防线

| 防线 | 位置 | 行为 |
|---|---|---|
| ① 端口必填 + 白名单 | `TestDatabaseGuard.requireHostPort` ← `TestDatabases.port()` | `null/空/非数字/越界` → `TEST_DB_PORT_REQUIRED` / `TEST_DB_PORT_INVALID`；非 3308 → `TEST_DB_PORT_NOT_ALLOWED`。**无任何默认值** |
| ② 连接后实例指纹 | `TestDatabases.verifyTarget(Connection)` | 一条 SQL 取 `DATABASE(), @@server_uuid, @@hostname, @@port`，逐项校验：库名必须精确 `jobpilot_test`、`@@port` 必须 3306（容器内）、`@@server_uuid` 必须等于环境变量 `TEST_DB_SERVER_UUID`、可选 `TEST_DB_HOSTNAME` 比对 |
| ③ 校验早于写入 | `VerifiedTestDataSource.getConnection()` | 数据源包装后，**首个** `getConnection()` 即完成校验；未通过则关闭连接并抛出。测试类拿到连接时必然已校验 |

**关键设计**：预期指纹只能来自环境变量，**代码中不存在任何硬编码 UUID**——无法用固定值绕过。

### 4.2 语义边界（明确区分）

| 情形 | 行为 | 理由 |
|---|---|---|
| 配置非法（无 `DB_PORT`、非 3308、缺 `TEST_DB_SERVER_UUID`） | **抛 `IllegalStateException` → 测试 ERROR** | 配置错误必须响；"跳过"会掩盖误配置 |
| 配置合法但实例不可达（容器没起） | `reachable()` 返回 `false` → 调用方 `assumeTrue` → **SKIPPED** | 环境缺失属既有的"如实跳过"语义，不改 |
| 连上了但不是预期实例 | **抛异常 → 测试 ERROR**，连接被关闭 | 安全边界，绝不降级 |

### 4.3 生产侧零影响

- `TestDatabaseGuard` / `VerifiedTestDataSource` / 改动全部位于 `src/test/java`，**不进 JAR**
- `application.yml` 未改；`spring.datasource` 的 `DB_PORT` 默认值 3306 与本次无关
- 默认开发流程（`mvn spring-boot:run`、`docker compose up`）不读取任何 `TEST_*` 变量

---

## 5. 文件变更与备份记录

备份目录：`backups/E19-B0-20261203T095734Z/`（按原相对路径存放，未覆盖任何历史备份）

### 5.1 修改（3 个既有文件）

| 文件 | BEFORE SHA-256 | AFTER SHA-256 | 备份校验 |
|---|---|---|---|
| `server/src/test/java/com/jobpilot/testsupport/TestDatabases.java` | `ea81a2b00e73d828…` | `ba6401807e95a51d…` | MATCH（备份=原文） |
| `server/src/test/java/com/jobpilot/claim/repository/JdbcClaimRepositoryTest.java` | `f563ef86aaef9f36…` | `9aa9514194378353…` | MATCH |
| `server/src/test/java/com/jobpilot/match/repository/JdbcJobMatchRepositoryTest.java` | `7b8f2eed2d2aaa09…` | `10038ae45b7fba85…` | MATCH |

### 5.2 新增（3 个文件）

| 文件 | AFTER SHA-256 | 说明 |
|---|---|---|
| `.../testsupport/TestDatabaseGuard.java` | `d85c5c915d0235a6…` | 纯函数校验（端口/库名/端口/指纹/hostname） |
| `.../testsupport/VerifiedTestDataSource.java` | `550b6b82f5c71cc0…` | "取连接即校验"的数据源包装（Spring `DelegatingDataSource`） |
| `.../testsupport/TestDatabaseGuardTest.java` | `c6f2a5422256c324…` | 20 个纯单元测试 |

### 5.3 行尾 / 编码 / BOM

| 文件 | 修改前 | 修改后 | 变化 |
|---|---|---|---|
| `TestDatabases.java` | 89 行，CR=89，**无 BOM**（首 3 字节 `70 61 63`=“pac”） | 191 行，CR=191，无 BOM | **行尾 CRLF 与无 BOM 均保持** |
| `JdbcClaimRepositoryTest.java` | 300 行，CR=300，无 BOM | 306 行，CR=306，无 BOM | 同上 |
| `JdbcJobMatchRepositoryTest.java` | 187 行，CR=187，无 BOM | 193 行，CR=193，无 BOM | 同上 |
| 3 个新增文件 | — | 全 CRLF、无 BOM（与仓库工作区一致；`.gitattributes` 提交时归一化为 LF） | — |

---

## 6. 完整 diff 摘要

### 6.1 `TestDatabases.java`（+102 / −8 行主体）
- `url()`：`env("DB_HOST","127.0.0.1") + ":" + env("DB_PORT","3307")` → `host() + ":" + port()`
- 新增 `port()`（委托 `TestDatabaseGuard.requireHostPort`）、`host()`
- `dataSource()`：返回 `verified(driverManager)`（包装校验）
- 新增 `verified(DataSource)` 工厂
- `openConnection()`：连接后 `verifyTarget()`，失败即关闭并抛出
- `reachable()`：先 `port()`（配置非法直接抛），再探测；区分"非法 → 抛"与"不可达 → false"
- 新增 `verifyTarget(Connection)`（指纹查询 + 委托 Guard 判定）
- `SCHEMA` 改为引用 `TestDatabaseGuard.REQUIRED_SCHEMA`（值仍为 `jobpilot_test`，不改变语义）

### 6.2 `JdbcClaimRepositoryTest.java` / `JdbcJobMatchRepositoryTest.java`（各 +9 / −4）
```diff
-    private static SimpleDriverDataSource dataSource() {
-        return new SimpleDriverDataSource(new Driver(), URL, TestDatabases.user(), TestDatabases.password());
+    private static DataSource dataSource() {
+        return TestDatabases.verified(new SimpleDriverDataSource(new Driver(), URL, TestDatabases.user(), TestDatabases.password()));
```
仅包装 + 返回类型从 `SimpleDriverDataSource` 改为 `DataSource`（唯一调用点是 `new JdbcTemplate(dataSource())`，签名兼容）。连接串、账号来源、行为均未变。

---

## 7. 新增单元测试与结果

命令：`./mvnw -Dtest=TestDatabaseGuardTest -DfailIfNoTests=false test`

```
Tests run: 20, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

| # | 场景 | 预期 | 结果 |
|---|---|---|---|
| 1 | `DB_PORT` 缺失 | 拒绝（`TEST_DB_PORT_REQUIRED`，含指定原文） | PASS |
| 2 | `DB_PORT` 为空 / 空白 | 拒绝 | PASS |
| 3 | `DB_PORT` 非数字（`33O8`、`3308.0`） | 拒绝（`INVALID`） | PASS |
| 4 | `DB_PORT` 越界（0/-1/65536/70000） | 拒绝（`INVALID`） | PASS |
| 5 | `DB_PORT=3306` | 拒绝（`NOT_ALLOWED`） | PASS |
| 6 | `DB_PORT=3307` | 拒绝，消息指明只允许 3308 | PASS |
| 7 | `DB_PORT=3308`（含前后空格） | 通过并返回 3308 | PASS |
| 8 | 预期指纹缺失 / 空白 | 拒绝（`FINGERPRINT_REQUIRED`） | PASS |
| 9 | 实际指纹缺失 | 拒绝（`FINGERPRINT_MISSING`） | PASS |
| 10 | 指纹不匹配 | 拒绝（`FINGERPRINT_MISMATCH`） | PASS |
| 11 | 库名 `jobpilot` / 其它 `*_test` / 空 | 分别拒绝（`SCHEMA_INVALID` / `SCHEMA_MISMATCH` / `SCHEMA_MISSING`） | PASS |
| 12 | `@@port` ≠ 3306 或缺失 | 拒绝（`SERVER_PORT_MISMATCH` / `MISSING`） | PASS |
| 13 | **真实入口**：未设 `DB_PORT` 时 `TestDatabases.url()` | 抛 `TEST_DB_PORT_REQUIRED`，且消息不含 `:3307/` | PASS（本机确未设置该变量，断言真实执行） |
| 14 | 可选 hostname 未配置则跳过、配置则强制 | 通过 | PASS |
| 15 | 异常消息不含凭据（password/passwd/连接串） | 通过 | PASS |
| 16 | 指纹/库名一致（大小写与空白不敏感） | 通过 | PASS |

"新增测试数量"：**20 个**（1 个类）。

> 这些用例全部是纯函数断言，**不建立任何连接**；第 13 例在 `DB_PORT` 缺失时于连接前抛错，故也不触网。

---

## 8. Maven 构建结果

### 8.1 构建前确认（防止触发数据库）

| 风险 | 确认 |
|---|---|
| 默认生命周期会执行 JDBC 测试吗 | **会**：`mvnw test` 会执行 10 个 JDBC 类的 `@BeforeAll` → 探测端口（改造后为"配置非法即抛"） |
| 因此采取的方式 | `./mvnw clean package -DskipTests` —— **明确跳过全部测试执行**，只做编译 + 打包 |
| 是否修改 Skip 条件/删测试 | **否**。未改任何 `@Disabled`/`Assumptions`/`surefire` 配置；仅以命令行开关跳过执行 |
| 排除范围（如实报告） | **全部 1188 个测试均未执行**，包括新增的 20 个（后者另行单独执行，见 §7） |

### 8.2 结果

| 项 | 值 |
|---|---|
| 命令 | `./mvnw clean package -DskipTests` |
| 退出码 | **0** |
| 结果 | **BUILD SUCCESS**，Total time 19.048 s |
| 测试统计 | `Tests are skipped.`（执行 0；`target/surefire-reports` 为空目录计数 0） |
| SKIPPED | 0（未执行不等于 SKIPPED；本次是"未运行"） |
| JAR 路径 | `server/target/jobpilot-server-0.0.1-SNAPSHOT.jar` |
| JAR 大小 | **38,210,699 字节** |
| JAR SHA-256 | `ccaea833059cba339d13a873925ed3d95fc5be57f443a678894f18a6af820f5f` |
| 是否启动 JAR | **未启动**（授权禁止） |

> 两次构建（18:00 与 18:02）产物字节数相同、SHA-256 不同（`d3c84f8b…` → `ccaea833…`），原因是 Spring Boot repackage 写入构建时间戳；最终以最后一次构建的哈希为准。

---

## 9. ADR / V1–V18 冻结审计

| 项 | 结果 |
|---|---|
| `docker-compose.yml` | `4bcc9e581b5a8c2c…`，与 E.19-A-R BEFORE **一致** → PASS |
| `docker-compose.test.yml` | `aa4a17bf1d72b5ff…`，**未修改** → PASS |
| `.env` | mtime 早于本阶段，**未修改** → PASS |
| `.env.example` | `665049b5ec5104d8…`，**未修改** → PASS |
| ADR-001/002/003 | `a389d693…` / `4891502b…` / `8082a60b…`，**未修改** → PASS |
| V1–V18 | 18 个，哈希未变；**无 V19** → PASS |
| `application.yml` `persistence.mode` | 仍 `memory` → PASS |
| 新增依赖 | 无（`pom.xml` mtime 2026-11-29、`package.json` 2026-11-23、`requirements.*` 2026-11-27，均早于本阶段） → PASS |
| 新增错误码 / 业务状态 | 无（新增的 `TEST_DB_*` 是**测试期异常消息前缀**，不是 `ApiErrorCode`，不对外暴露） → PASS |
| 业务 API 行为变化 | 无（改动全在 `src/test/java`，不进 JAR） → PASS |
| Git | **0 commits**，未 add/commit/push → PASS |

**本阶段窗口内被改动的文件（穷举）**：3 个测试文件 + 3 个新增测试文件 + `backups/E19-B0-…/` 下 2 个清单文件。**无其它文件**。

---

## 10. Docker / 数据库操作确认

| 操作 | 状态 |
|---|---|
| 启动/停止/重启容器 | **未执行** |
| `docker compose up/down/build` | **未执行**（仅前一阶段用过 `config`，本阶段未用） |
| 连接 MySQL（任何端口） | **未执行** |
| 执行 SQL / Flyway | **未执行** |
| 创建数据库 / 用户 | **未执行** |
| 加载夹具 | **未执行** |
| JDBC 集成测试 | **未执行**（`-DskipTests`；新增用例为纯函数断言） |
| 启动 JAR | **未执行** |

> 补充：即使 Docker 当前显示多个容器 Up，本阶段也未对其做任何操作或连接。

---

## 11. 行为变化（必须知晓）

| 场景 | 改造前 | 改造后 |
|---|---|---|
| 未设 `DB_PORT` 时跑 JDBC 测试 | 静默连 **3307**/jobpilot_test（危险） | **ERROR**：`TEST_DB_PORT_REQUIRED` |
| `DB_PORT=3307` 跑 JDBC 测试 | 正常执行（连开发库） | **ERROR**：`TEST_DB_PORT_NOT_ALLOWED` |
| `DB_PORT=3308` 但容器未起 | SKIPPED | SKIPPED（不变） |
| `DB_PORT=3308` 且连到别的实例 | 无感知，照常写入 | **ERROR**：`TEST_DB_FINGERPRINT_MISMATCH` |
| 日常 `mvn test`（无测试库配置） | 77 SKIPPED、其余通过 | **11 个测试类 ERROR**（其余通过） |

**第 5 行是本次的刻意取舍**：宁可让未配置的环境红，也不允许"悄悄连到开发库"。若团队需要"无测试库也能全绿"，应显式设置 `DB_PORT=3308`（并有实例）或使用 `-DskipTests`，而不是恢复默认值。

---

## 12. 剩余风险与 E.19-B1 前置条件

### 12.1 剩余风险

| ID | 风险 | 说明 / 缓解 |
|---|---|---|
| R-1 | 两条旁路未被本阶段收口 | `PersistenceModeWiringTest`（3306 惰性数据源，从不取连接）与 `JobPilotApplicationTests`（受环境变量门控，走 `application.yml`）。二者都不是"运行期静默连接"，但**未纳入指纹校验**；E.19-B1 禁用 `JOBPILOT_RUN_STARTUP_TEST` 即可 |
| R-2 | `DB_USER`/`DB_PASSWORD` 仍可默认 `root`/空 | 本阶段未强制（任务书只要求端口显式）。建议 E.19-B1 显式传测试专用账号 |
| R-3 | 指纹校验为 JVM 级缓存 | 同一 JVM 内首个连接通过后不再重复校验；端口与库名仍由每次 `url()` 校验，故"换成另一实例"不会静默通过 |
| R-4 | 未验证真实连库行为 | 指纹 SQL 与错误路径**只有静态/单元证据**，真实库行为需 E.19-B1 实测（本阶段禁止连库） |
| R-5 | 构建跳过了全部 1188 个测试 | jar 只证明"可编译可打包"，**不证明**功能无回归；回归证据需在有测试库后重跑（E.19-B1） |

### 12.2 E.19-B1 前置条件（清单）

1. 授权启动 `docker compose -f docker-compose.test.yml up -d`（独立测试实例，3308）
2. 采集并登记测试实例指纹：`SELECT @@server_uuid, @@hostname, @@port, DATABASE();`
3. 在 `jobpilot_test` 上初始化 V1–V18（空库 → 迁移 → 16 表校验）
4. 加载 `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql`
5. 以显式环境变量运行 JDBC 测试：
   ```
   DB_PORT=3308 TEST_DB_SERVER_UUID=<实测UUID> DB_HOST=127.0.0.1 \
   DB_USER=<测试账号> DB_PASSWORD=<测试口令> ./mvnw -Dtest='*Jdbc*' test
   ```
6. 采集指纹前后快照，证明"测试前后连的是同一实例、且不是开发库"

### 12.3 判定

- 安全加固：**PASS**（20/20 单元测试通过；调用链已收口到单一入口）
- 构建：**PASS**（BUILD SUCCESS、JAR 已产出并记录哈希）
- 真实库行为：**BLOCKED**（本阶段禁止连库）
- 全量回归：**NOT_RUN**（构建跳过测试执行，结论有限）

---

## 13. 停止确认

E.19-B0 已完成并**停止**。未启动 Docker、未连接 MySQL、未执行 SQL、未创建数据库、未执行 Flyway、未运行 JDBC 测试、未启动 Server、未进入 E.19-B1。等待人工验收与下一阶段单独授权。

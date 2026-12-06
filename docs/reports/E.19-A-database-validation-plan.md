# E.19-A 数据库验证执行方案（E.19-B 待授权执行）

- 编制时间：2026-12-03（CST）
- 适用阶段：**E.19-B**（本文件只是方案，**本阶段未执行任何一步**）
- 前置输入：`E.19-A-phase0-baseline.md`、`E.19-A-environment-readiness.md`
- 原则：内存测试结果不得替代真实库结论；SKIPPED/BLOCKED/NOT_RUN 不计 PASS；不为了让验证通过而修改生产代码、测试断言或库约束

---

## 0. 执行前必须取得的授权（缺一不可）

| # | 授权项 | 为什么必须 | 最小范围 |
|---|---|---|---|
| A-1 | 允许**重新构建** server 镜像并运行 `mvnw -B clean package` | 当前运行镜像为 2026-11-24 构建，jar 早于 E.7-E～E.18；且 `target/*.jar` 不存在 | 仅 `server/` 目录，产出 jar + 本地镜像 |
| A-2 | 允许**启动/重建** `jobpilot` compose 栈（含 `docker compose up -d`、`build`） | 现有栈为旧镜像，不能作为验证对象 | 仅 `jobpilot-mysql` / `jobpilot-server` 两服务；nginx/ai 可选 |
| A-3 | 允许**创建 `jobpilot_test` schema 并对其执行 V1–V18 迁移** | 77 例 JDBC 测试的前提；当前 schema 状态 UNKNOWN | 仅 `jobpilot_test`，**不得触碰 `jobpilot`** |
| A-4 | 允许**运行 77 例 JDBC 集成测试**（会写入/删除 `jobpilot_test` 内数据） | 真实 Repository/并发/事务验证 | 仅 `-Dtest=*Jdbc*` 白名单 |
| A-5 | 允许**重启 `jobpilot-server` 容器**（持久化验证 §15/§16） | 重启持久化无法在无重启条件下证明 | 仅重启容器，不 `down -v` |
| D-1 | **业务决策**：接受"schema 级隔离"还是要求"实例级隔离" | 决定 §2 走方案 A 还是方案 B（B 需改 compose） | 二选一 |
| D-2 | **业务决策**：E.19-B 期间 `app.persistence.mode` 是否允许切 `jdbc`（运行时环境变量） | 决定 §15/§16 能证明到什么程度 | 允许 / 不允许 |

> 未取得上述任一项 → 对应步骤状态一律记 **BLOCKED**，不得以"已 healthy"或"内存测试通过"替代。

---

## 1. 环境启动方案（§5.1）

### 1.1 启动前检查（全部只读，执行者逐条打勾）

| # | 检查 | 通过标准 |
|---|---|---|
| 1 | `docker info` | `ServerVersion` 可读，`OSType=linux` |
| 2 | `docker ps -a --filter name=jobpilot` | 明确当前状态；存在旧容器需先决定"重建"还是"复用" |
| 3 | 端口 3307 归属 | 若被非 `jobpilot-mysql` 占用 → **停止** |
| 4 | 端口 3306 归属 | 必须为本机 `MySQL80`，且**全程不得被本方案引用** |
| 5 | `.env` 键完整性 | 至少含 `MYSQL_*` 五项；`SERVER_PORT` 缺失时须**显式**传入，不得依赖环境残留 |
| 6 | `web/dist` 存在 | E.19-C 才需要；E.19-B 不阻塞 |
| 7 | 磁盘可用空间 | ≥ 2 GB（镜像 + 数据卷） |

### 1.2 启动顺序与健康判据

```
① mysql      → docker compose up -d mysql
               健康判据: docker inspect -f '{{.State.Health.Status}}' jobpilot-mysql == healthy
                         且 docker logs jobpilot-mysql 出现 "ready for connections"
② server     → 先 mvnw -B clean package（A-1）
               再 docker compose build server（A-2）
               最后 docker compose up -d server
               健康判据: /actuator/health == UP（经 8081 或容器内 8080）
                         且日志出现 "Database guard passed: MySQL version=8.4.13 ... time_zone=+00:00"
③ ai（可选）  → docker compose up -d ai
               健康判据: 8000 端口 socket 可连（compose 已定义）
④ nginx（可选）→ docker compose up -d nginx
               健康判据: GET /healthz == 200
```

**失败停止条件（任一触发即停，不"再试一次"）**：
- `jobpilot-mysql` 30 秒内未 healthy
- server 启动日志出现 `Flyway` 失败、`Database guard failed`、`Access denied`
- server 启动日志出现**未预期的迁移应用记录**（说明迁移在未授权情况下发生）
- 端口冲突导致容器未真正启动

### 1.3 必须人工输入的项

| 项 | 原因 |
|---|---|
| `SERVER_PORT` | `.env` 缺失该键；8080 已被 `nlp_verify` 占用，只能显式给 8081 |
| 是否允许 Flyway 自动迁移 | 见 §1.4，默认建议**禁止** |

### 1.4 如何确认连的是 JobPilot 专用库而不是本机 MySQL

| 手段 | 判据 |
|---|---|
| 连接串来源 | 容器内 `DB_HOST=mysql`（容器 DNS），绝不出现 `127.0.0.1`/`localhost` |
| 版本指纹 | `SELECT VERSION()` 必须是 **8.4.13**；本机 `MySQL80` 为 **8.0** → 版本即指纹 |
| 时区指纹 | `@@session.time_zone == +00:00`（本机 MySQL80 未按 ADR-003 配置，非 +00:00 概率高） |
| 端口指纹 | 宿主侧只允许 `3307`，`3306` 一律拒绝 |
| 数据库名指纹 | 只允许 `jobpilot` / `jobpilot_test` |

### 1.5 自动迁移的处置（**必须显式决定**）

当前代码在启动时会自动执行 `db/migration`（`pom.xml` 注释自证）。建议：

- E.19-B 首次启动 server 时设置 **`SPRING_FLYWAY_ENABLED=false`**（运行时环境变量，**不改任何文件**），先只验证连接与守卫；
- 待 §4 第 4 步需要验证迁移时，再单独授权对 **`jobpilot_test`** 开启迁移；
- **绝不允许**在未备份 `jobpilot` 的情况下让 Flyway 对业务库执行迁移。

---

## 2. 独立测试库隔离方案（§5.2）

### 2.1 现状（实测结论）

| 项 | 现状 |
|---|---|
| 测试库名 | `jobpilot_test`（`TestDatabases.SCHEMA`，编译期常量，不接受环境变量覆盖） |
| 连接地址 | `jdbc:mysql://${DB_HOST:127.0.0.1}:${DB_PORT:3307}/jobpilot_test` |
| 账号 | `${DB_USER:root}` / `${DB_PASSWORD:""}`（默认 root；可 env 覆盖） |
| 自检 | 类加载时断言：库名必须以 `_test` 结尾且 ≠ `jobpilot`，否则 `IllegalStateException` |
| 与业务库关系 | **同一 MySQL 实例、同一容器、同一卷** `jobpilot-mysql-data` |
| 隔离级别 | **schema 级**（表空间/连接/账号共用） |

### 2.2 两个可选方案（**需业务裁决 D-1**）

**方案 A：接受 schema 级隔离（推荐，零配置改动）**

| 项 | 设计 |
|---|---|
| 数据库 | 复用 `jobpilot-mysql` 实例，新建 `jobpilot_test` |
| 建库语句 | `CREATE DATABASE jobpilot_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci`（与 E.7-F-D §2.1 逐字一致） |
| 授权 | `GRANT ALL ON jobpilot_test.* TO 'jobpilot'@'%'`（最小范围：仅该 schema） |
| 迁移 | 对 `jobpilot_test` 应用 V1–V18（建议用 `DB_NAME=jobpilot_test` 启动一次 server 完成，沿用 E.7-F-D 既有做法） |
| 数据隔离 | 固定 user id（7/8、901、950、动态创建）；`DELETE ... WHERE user_id=?`；无 `DROP/TRUNCATE` |
| 业务库保护 | 迁移与测试**永不**指向 `jobpilot`；执行前对 `jobpilot` 做一次快照（§5.2 回滚报告） |
| 残留风险 | 误连业务库的唯一途径是人为改 `DB_NAME`/`DB_PORT`；靠"命令白名单 + 执行前 `SELECT DATABASE()` 复核"控制 |

**方案 B：实例级隔离（需改 compose，**本阶段禁止**）**

- 需新增 `mysql-test` 服务 + 独立卷 + 独立端口（如 3308），并修改 `docker-compose.yml`
- 属"修改 Docker Compose 配置"，**E.19-A 明确禁止**；如坚持要求，须由用户单独授权一个"配置变更阶段"

### 2.3 无法保证隔离时的处置

若 D-1 未裁决、或 `jobpilot_test` 无法创建（权限/磁盘）→ **§4 全部 JDBC 相关步骤记 BLOCKED**，不得用内存测试顶替，也不得改库名去连 `jobpilot`。

---

## 3. 测试分类与可执行性（§4.4 核验结果）

### 3.1 分类总表（实测，来自 108 个 Surefire XML）

| 类别 | 代表类 | 用例数 | 当前状态 | 需真实 MySQL |
|---|---|---|---|---|
| 普通单元/契约/静态检查 | 96 个类（含 `FrontendApiContractTest`、`E7CMigrationStaticCheckTest`、`DashboardSqlContractTest`） | 1111 | PASS | 否 |
| 内存 Repository / Service | 全部 `InMemory*` 消费方 | 计入上项 | PASS | 否 |
| Spring 上下文装配 | `PersistenceModeWiringTest`、`ApplicationTrackingEndpointTest` 等 | 计入上项 | PASS | 否 |
| **JDBC 集成** | 见 §3.2 | **77 SKIPPED** | SKIPPED | **是** |
| Testcontainers | — | 0 | 不适用 | **未使用**（未引入依赖，符合约束） |

### 3.2 77 例 SKIPPED 的精确分布（逐类核对）

| 测试类 | 跳过/总数 | 跳过原因（Surefire 原文摘要） | 前置条件 |
|---|---|---|---|
| `JobPilotApplicationTests` | 1/1 | `Environment variable [JOBPILOT_RUN_STARTUP_TEST] does not exist` → 需可连接 MySQL 8.4.13 | 环境变量 + 真实库 |
| `AuthEndpointTest#repositoryFailure_doesNotBecomeSuccess` | 1/23 | `NOT_RUN：数据库故障注入属 BLOCKED 集成测试范围` | 真实 JDBC 层故障注入 |
| `ApprovalJdbcConcurrencyIntegrationTest` | 18/18 | `jobpilot_test 不可达` | 测试库 + 迁移 + 夹具 |
| `JdbcClaimRepositoryTest` | 8/8 | 同上 | 测试库 + **种子夹具**（users 7/8、resumes 1/42） |
| `JdbcResumeRepositoryTest` | 10/10 | 同上 | 测试库 + 夹具 |
| `JdbcJobMatchRepositoryTest` | 7/7 | 同上 | 测试库 + 夹具 |
| `JdbcJobRepositoryTest` | 6/6 | 同上 | 测试库 |
| `JdbcSessionRepositoryTest` | 6/6 | 同上 | 测试库 |
| `JdbcUserProfileRepositoryTest` | 6/6 | 同上 | 测试库 |
| `JdbcUserRepositoryTest` | 5/5 | 同上 | 测试库 |
| `MaterialGenerationJdbcIntegrationTest` | 6/7 | 同上；**唯一未跳过**：`contextWiresRealJdbcRepositoriesAndTransactionalProxy`（装配断言，不落库） | 测试库 + 夹具 |
| `VersionLimitJdbcIntegrationTest` | 3/3 | 同上 | 测试库 + 夹具 |
| **合计** | **77** | — | — |

### 3.3 破坏性与顺序依赖核验

| 检查项 | 实测结论 |
|---|---|
| 是否自动创建库 | **否**（测试代码无 `CREATE DATABASE`） |
| 是否清空/删除数据库 | **否**（无 `DROP DATABASE` / `TRUNCATE`） |
| 是否删除数据 | **是，但全部带 `WHERE`** 且按测试专属 id（901 / 950 / 动态创建）；无无条件 `DELETE` |
| 是否修改共享数据 | 仅 `jobpilot_test` 内；固定 id 与其他类不重叠（`JdbcClaim*` 用夹具 7/8，`Approval*` 用 901，`VersionLimit` 用 950） |
| 执行顺序依赖 | **存在弱依赖**：`JdbcClaimRepositoryTest` / `JdbcJobMatchRepositoryTest` 依赖种子夹具（固定 id）；夹具由 `@BeforeAll` 幂等加载 |
| 并发测试影响他类 | Surefire **无 `parallel`/`forkCount` 配置**（默认单 fork 顺序执行）→ 无跨类并发干扰；类内并发由用例自控 |
| 可否在独立隔离库执行 | 可以（库名硬编码 + env 只覆盖 host/port） |

---

## 4. 数据库验证顺序（§5.3，16 步）

> 通用约定：每步执行前 `SELECT DATABASE()` 复核为 `jobpilot_test`（或第 3/4 步的 `information_schema` 只读查询）；每步执行后记录原始输出。**"是否改数据"一栏为"是"的步骤，必须先完成 §5 的快照。**

### 4.1 基础（步骤 1–5）

| # | 测试目标 | 前置条件 | 命令/调用 | 预期结果 | 清理 | 失败判定 | 改数据 | 需批准 |
|---|---|---|---|---|---|---|---|---|
| 1 | MySQL 容器健康 | Docker 运行 | `docker inspect -f '{{.State.Health.Status}}' jobpilot-mysql` | `healthy`，且 `StartedAt` 晚于本次启动 | 无 | 非 healthy 或反复重启 | 否 | A-2 |
| 2 | JDBC 连接 | 步骤 1 | 容器内 server 日志 `HikariDataSource ... Start completed`；或 `docker exec` 内一次 `SELECT 1`（**需 A-3**） | 连接成功，无 `Access denied` | 无 | 连接失败/超时 | 否 | A-3 |
| 3 | 版本/字符集/排序/时区 | 步骤 2 | `SELECT VERSION(); SELECT @@character_set_server, @@collation_server, @@session.time_zone;` | `8.4.13` / `utf8mb4` / `utf8mb4_0900_ai_ci` / `+00:00` | 无 | 任一不符（尤其 **8.0** = 连错实例） | 否 | A-3 |
| 4 | V1–V18 迁移状态 | 步骤 3；A-3 | `SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;`（`jobpilot_test`） | 18 行、`success=1`、最高 18、无 V19 | 无 | 缺版本/有失败行/出现 19 | 否 | A-3 |
| 5 | 核心表与索引 | 步骤 4 | `SHOW TABLES;` + `SHOW CREATE TABLE <t>;` 与冻结 DDL 比对 | **16 表**（15 业务 + `flyway_schema_history`）；唯一键与外键齐全；全 InnoDB/utf8mb4_0900_ai_ci | 无 | 表数不符/缺唯一键/引擎或排序不符 | 否 | A-3 |

### 4.2 仓储、隔离、事务（步骤 6–8）

| # | 目标 | 前置 | 命令 | 预期 | 清理 | 失败判定 | 改数据 | 批准 |
|---|---|---|---|---|---|---|---|---|
| 6 | Repository CRUD | 步骤 4/5 + 夹具 | `mvnw -Dtest='JdbcUserRepositoryTest,JdbcJobRepositoryTest,JdbcResumeRepositoryTest,JdbcSessionRepositoryTest,JdbcUserProfileRepositoryTest,JdbcClaimRepositoryTest,JdbcJobMatchRepositoryTest' test` | **48 例全 PASS**（5+6+10+6+6+8+7） | 各用例自带 `DELETE ... WHERE id=?` | 任一 FAIL/ERROR | **是** | A-3/A-4 |
| 7 | 用户隔离 | 步骤 6 | 同上（`crossUserIsolation`）+ `MaterialGenerationJdbcIntegrationTest#crossUserIsolation` | 跨用户读取为空/404 语义；无跨用户写入 | 同左 | 出现跨用户可见 | **是** | A-4 |
| 8 | 事务回滚 | 步骤 6 | `MaterialGenerationJdbcIntegrationTest#generatorFailureLeavesNothing`、`#refWriteFailureRollsBackEverything` | 失败后无半成品版本/引用 | 同左 | 存在残留行 | **是** | A-4 |

### 4.3 审批与并发（步骤 9–12）

| # | 目标 | 前置 | 命令 | 预期 | 清理 | 失败判定 | 改数据 | 批准 |
|---|---|---|---|---|---|---|---|---|
| 9 | N-7 父行锁与并发版本写入 | 步骤 5 | `mvnw -Dtest='ApprovalJdbcConcurrencyIntegrationTest,VersionLimitJdbcIntegrationTest' test` | 18+3 例全 PASS；并发批准恰 1 行、60 并发只落 50、行锁阻塞可观测 | 用例内 `DELETE` by user_id | 出现 1062 重复键、越过 50 上限、锁未阻塞 | **是** | A-4 |
| 10 | Approval `content_hash` 校验 | 步骤 9 | 同上（`42209 过期审批拒绝`、`N-1/N-2 时序`） | hash 不符 → 42209；水位变化 → 42210 | 同上 | 接受了过期审批 | **是** | A-4 |
| 11 | Approval 单次消费 | 步骤 9 | 同上（`真实并发消费：CAS 条件更新保证只有一次成功，另一个 40910`） | 恰好一次成功，另一侧 40910 | 同上 | 双成功/双 40910 | **是** | A-4 |
| 12 | 拒绝审批审计独立事务 | 步骤 9 | 同上（`外层事务回滚…REQUIRES_NEW`、`拒绝审计自身失败`、`E｜重批拒绝审计走独立事务`） | 外层回滚后审计仍在；审计失败时异常上抛且审批状态不被错改 | 同上 | 审计随外层回滚消失 / 异常被吞 | **是** | A-4 |

### 4.4 材料与申请（步骤 13–14）

| # | 目标 | 前置 | 命令 | 预期 | 清理 | 失败判定 | 改数据 | 批准 |
|---|---|---|---|---|---|---|---|---|
| 13 | 材料版本与 Claim 引用一致性 | 步骤 8 | `MaterialGenerationJdbcIntegrationTest#successWritesVersionAndRefs`、`#refsAndEvidenceRemainTraceable` | 版本与引用同事务一致；引用可回溯到 claim/evidence | 用例内 `DELETE` | 出现无引用版本或悬空引用 | **是** | A-4 |
| 14 | 申请进度写入与审计原子性 | 步骤 5 | **无现成 JDBC 用例**（`JdbcApplicationProgressAuditLog` / `JdbcApplicationRepository.markAppliedByUser` / `reportTerminalOutcomeByUser` 仅有内存与端点测试覆盖） | 需二选一：① 手工经 HTTP 调用（`POST /applications/{id}/report`）+ SQL 比对 `applications` 与 `action_logs`；② 新增 JDBC 用例（**需额外授权，本阶段禁止**） | 手工清理按 id | 审计与列值不一致 / 条件 UPDATE 未生效 | **是** | A-3 + 单列授权 |

> **步骤 14 是本次核验发现的覆盖缺口**：E.16 新增的两个 JDBC 方法**没有任何真实库测试**，其"条件更新 + 审计同事务"语义目前只有内存层证据。**不得**在 E.19-B 报告中把内存结论写成真实库结论。

### 4.5 持久化（步骤 15–16）

| # | 目标 | 前置 | 命令 | 预期 | 清理 | 失败判定 | 改数据 | 批准 |
|---|---|---|---|---|---|---|---|---|
| 15 | 服务重启后持久化 | 步骤 6/14；**D-2 允许 jdbc** | 写入 → `docker compose restart server` → 重新读取 | `mode=jdbc` 时数据保留；`mode=memory` 时**如实丢失**，前端提示"版本历史可能已丢失" | 无 | 声称保留却丢失；或把 memory 丢失写成 PASS | **是** | A-5 + D-2 |
| 16 | 容器重启后持久化 | 步骤 15 | `docker compose restart mysql`（**不是 `down -v`**）后复读 | 命名卷数据保留；`flyway_schema_history` 不变 | 无 | 数据丢失 / 迁移重放 | **是** | A-5 |

> 若 D-2 = "不允许切 jdbc"：步骤 15/16 只能证明"memory 模式如实丢失"，**必须**在报告中记为 **PASS（有限范围：仅证明丢失行为如实）**，不得表述为"持久化可用"。

---

## 5. 回滚与故障恢复（详见 `E.19-A-risk-and-recovery-plan.md`）

摘要：**严禁** `docker compose down -v`、删除卷、删除库作为默认恢复手段；所有破坏性操作单列（risk 报告 §4）并需二次授权。

已有可用恢复点（本阶段只读校验通过，6/6 SHA-256 MATCH）：

| 文件 | 用途 |
|---|---|
| `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` | V1–V18 迁移后**干净基线**（16 表 / 18 迁移 / 0 业务行） |
| `backups/db/jobpilot-pre-restore-dirty-20261129T100241Z.sql.gz` 等 5 份 | 历史回滚点 |

---

## 6. E.19-C 浏览器与端到端前置条件（§5.5，只分析不执行）

| 前置 | 实测/结论 | 状态 |
|---|---|---|
| 前端可构建 | `web/dist` 存在（2026-11-30 构建）；`npm run build` 在 E.18 通过 | PASS（历史证据） |
| Nginx 可服务前端 | 容器 Up，`/healthz` 健康检查已定义；`dist` 只读挂载 | PASS |
| 后端可运行 | **需重建镜像**（运行中为旧 jar） | BLOCKED（A-1/A-2） |
| 是否需真实 MySQL | 需要：注册/登录、申请与材料均落 JDBC 才可端到端；memory 模式重启即丢 | 是 |
| 登录/测试账号 | 需真实注册流程创建测试用户；**仓库内无预置测试账号**（种子夹具仅为 `jobpilot_test` 的哈希占位，非可登录凭据） | NOT_RUN（需 E.19-C 建号） |
| 浏览器环境 | 无已授权自动化框架；E.18 禁止新增依赖 | NOT_RUN |
| 安全测试数据 | 建议统一前缀 `e2e-`；仅存于测试库 | 待 E.19-C 设计 |
| 端到端可执行性 | 路径存在：职位→简历/事实→匹配→材料→审批→**用户本人在外部平台投递**→申请页报告投递→Timeline | 条件满足后可执行 |

**红线（E.19-C 不得突破）**：不自动登录招聘平台、不自动投递、不自动发消息；外部投递只能由用户本人完成；不得伪造 `platform_verified`；用户报告投递只能写 `completion_source=user_reported`。

---

## 7. 方案自身的可执行性判定

| 步骤 | 当前可执行性 |
|---|---|
| 1（容器健康） | **可执行**（只读） |
| 2–5 | **BLOCKED**（需 A-3 才能连库/查询） |
| 6–13 | **BLOCKED**（需 A-1～A-4 + 测试库就绪） |
| 14 | **BLOCKED + 覆盖缺口**（无现成 JDBC 用例） |
| 15–16 | **BLOCKED**（需 A-5 + D-2） |

**结论：方案完整但 15/16 步依赖授权；不存在"无需授权即可完成真实库验证"的捷径。**

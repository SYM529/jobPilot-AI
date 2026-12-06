# E.20-L：`persistence=jdbc` 应用启动冒烟测试

## 最终状态：**PASS**

Spring Boot 4.1.3 在显式 `--app.persistence.mode=jdbc` 下**成功启动**（4.701s，PID 12952，Tomcat 18081）；
DataSource / JdbcTemplate / 4 个 JDBC 仓储 / `ClaimReviewJdbcRepository` 全部装配成功，内存实现**一个都没有注册**（无静默回退）；
`/actuator/health` = **UP**；数据库连接**只**指向 `127.0.0.1:3308 / jobpilot_test`（0 条连到 3306/3307）；
Flyway **Bean 不存在、零日志、`flyway_schema_history` 的 `installed_on` 一个字节没动**；启动前后核心表行数完全一致，V19 仍为 19/19。

**零仓库文件变更**：`application.yml` 的 `mode: memory`（L38）未动，`docker-compose.yml` 哈希仍为 `4bcc9e58…`，Git 仍是 0 commit / 11 项未跟踪（与阶段开始逐项相同）。

---

## 一、第一阶段：只读检查启动路径

### 1.1 启动入口与配置

| 项 | 实测 |
|---|---|
| 主启动类 | `com.jobpilot.JobPilotApplication`，仅 `@SpringBootApplication`，无额外注解/`@EnableScheduling` |
| 配置文件 | 只有 `server/src/main/resources/application.yml`（**无** profile 变体、**无** `schema.sql`/`data.sql`） |
| 数据源 URL | `jdbc:mysql://${DB_HOST:mysql}:${DB_PORT:3306}/${DB_NAME:jobpilot}?connectionTimeZone=SERVER&allowPublicKeyRetrieval=true&…`（缺省值指向 docker 网络的内置 `mysql:3306/jobpilot`，**因此必须显式覆盖三个变量**） |
| 凭据 | `${DB_USER}` / `${DB_PASSWORD}`，**无默认值**（缺失即启动失败） |
| Hikari | `pool-name=jobpilot-pool`，`maximum-pool-size=10`，`minimum-idle=2`，`connection-timeout=10000` |
| 默认存储模式 | `app.persistence.mode: memory`（**L38**，本阶段未改） |
| 端口 | `server.port: 8080`（本机被无关容器占用，见 §6 Q-1） |
| 停机 | `server.shutdown: graceful` + `spring.lifecycle.timeout-per-shutdown-phase: 30s` |

### 1.2 `persistence` 绑定方式

`PersistenceProperties`（`@ConfigurationProperties(prefix="app.persistence")`）在 `setMode` 中白名单校验，
非 `memory|jdbc` **绑定期即失败**；`PersistenceConfiguration` 与 `ReviewConfiguration` 用
`@ConditionalOnProperty` 做**互斥装配**（memory 分支 `matchIfMissing=true`）：

| 端口 | memory（默认） | jdbc |
|---|---|---|
| `ApplicationMaterialRepository` | `ApplicationMaterialStore` | `JdbcApplicationMaterialRepository` |
| `ApprovalRepository` | `InMemoryApprovalRepository` | `JdbcApprovalRepository` |
| `ApprovalAuditRepository` | `ApprovalAuditLog` | `JdbcApprovalAuditRepository` |
| `ApplicationProgressAuditLog` | `InMemoryApplicationProgressAuditLog` | `JdbcApplicationProgressAuditLog` |
| `ClaimReviewRepository`（E.20-G） | `InMemoryClaimReviewRepository` | `ClaimReviewJdbcRepository` |

jdbc 分支的 Bean 方法签名**要求** `JdbcTemplate` 参数 → 缺 DataSource 时依赖不满足 → 启动失败（fail-closed），代码层面**没有**回退分支。

### 1.3 Flyway 禁用条件（静态证明，不依赖"版本已经是 V19"）

`pom.xml` 引入 `spring-boot-starter-flyway` + `flyway-mysql`（Boot 4 独立 starter），因此自动配置在类路径上。
对 `spring-boot-flyway-4.1.3.jar` 的 `FlywayAutoConfiguration` 做字节码核查，类级注解为：

```
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnClass(Flyway.class)
@Conditional(FlywayDataSourceCondition.class)
@ConditionalOnBooleanProperty(name = "spring.flyway.enabled", matchIfMissing = true)   ← 关键
@Import(DatabaseInitializationDependencyConfigurer.class)
```

结论：**默认开启会在启动时迁移**（这正是 E.19-A 发现的"启动即自动 Flyway"）；
必须显式 `spring.flyway.enabled=false` 才能让整个自动配置不生效——本阶段据此设置，并另行用运行时证据复核（§5.3）。

### 1.4 Actuator 与启动期钩子

| 项 | 实测 |
|---|---|
| 暴露端点 | `include: health,info`；`probes.enabled=true`；`show-details: never` |
| 实际路径 | 启动日志 `Exposing N endpoints beneath base path '/actuator'` → `/actuator/health`、`/actuator/health/readiness`、`/actuator/health/liveness` |
| `ApplicationRunner`/`CommandLineRunner` | **仅 1 个**：`com.jobpilot.config.DatabaseVersionGuard` |
| `@Scheduled` / `@EnableScheduling` / `@PostConstruct` / `ApplicationReadyEvent` / `ContextRefreshedEvent` | 全仓 `main` 下 **0 处** |
| 启动期写库？ | **无**。`DatabaseVersionGuard` 只执行 `SELECT VERSION()` 与 `SELECT @@session.time_zone`，失败即抛异常 |
| 启动期建表/初始化数据？ | **无**。无 `schema.sql`/`data.sql`、无 JPA、`spring.sql.init` 默认仅对嵌入式库生效（MySQL 不触发） |

**一项需要如实说明的事实**：`DatabaseVersionGuard` 与 13 个 `@Repository`（`JdbcUserRepository`、`JdbcJobRepository`、
`JdbcApplicationRepository`、`JdbcClaimRepository` 等）**与模式无关**，任何模式下启动都会创建连接池并连库。
因此"memory 模式不需要数据库"并不成立——本阶段未改变该既有行为。

**第一阶段判定：可继续**（无需修改代码即可满足全部安全要求）。

---

## 二、第二阶段：目标数据库只读核验（启动前）

| 检查项 | 实测值 | 判定 |
|---|---|---|
| 容器健康 | `jobpilot-mysql-test` → `healthy` | PASS |
| 端口映射 | `3306/tcp -> 3308`（`0.0.0.0:3308->3306`） | PASS |
| 镜像 / 重启策略 | `mysql:8.4.13` / `restart=no` | PASS |
| `DATABASE()` | `jobpilot_test` | PASS |
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（与 E.20-J / E.20-K-R1 一致） | PASS |
| `@@hostname` | `865b102e5916` | PASS |
| `VERSION()` | `8.4.13` | PASS |
| `@@global.time_zone` / `@@session.time_zone` | `+00:00` / `+00:00`（compose 的 `--default-time-zone=+00:00`） | PASS |
| Flyway 历史 | `COUNT(*)=19`，`success=1` ×19，最新 `rank 19 / version 19 / installed_on 2026-12-04 08:09:20` | PASS |
| V19 两表 | `claim_review_tasks`、`claim_review_records` 均存在 | PASS |
| 两表行数（前） | **0 / 0** | PASS |

**核心表基线（前）**：`users=198, jobs=44, applications=2, application_versions=52, claims=4,
claim_evidence=2, approvals=1, action_logs=3, resumes=53, resume_versions=45, user_sessions=45`

---

## 三、第三阶段：构建与启动准备

**构建命令**

```
JAVA_HOME=E:\jdk-17  ./mvnw clean package -DskipTests
```

| 项 | 值 |
|---|---|
| JDK | Temurin **17.0.21.1**（`E:\jdk-17`；PATH 上的 `java` 为 11，构建/运行**均显式用 17**） |
| Maven | 3.9.12（wrapper 3.3.4） |
| 退出码 | **0**（`BUILD SUCCESS`，28.8s） |
| 产物 | `server/target/jobpilot-server-0.0.1-SNAPSHOT.jar`，38,281,131 B，sha256 前缀 `d54eb8cd…` |

**启动命令（凭据脱敏，密码仅经环境变量传递，未进 argv / 日志 / 本报告）**

```
set -a; . "C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test"; set +a
export DB_HOST=127.0.0.1 DB_PORT=3308 DB_NAME=jobpilot_test DB_USER=root DB_PASSWORD=<TEST_MYSQL_ROOT_PASSWORD>
java -jar target/jobpilot-server-0.0.1-SNAPSHOT.jar \
     --app.persistence.mode=jdbc \
     --spring.flyway.enabled=false \
     --server.port=18081 \
     --management.endpoints.web.exposure.include=health,info,beans \
     --logging.level.org.springframework.jdbc=DEBUG
```

| 环境变量 | 非敏感值 |
|---|---|
| `DB_HOST` | `127.0.0.1` |
| `DB_PORT` | `3308` |
| `DB_NAME` | `jobpilot_test` |
| `DB_USER` | `root` |
| `DB_PASSWORD` | 取自 `%LOCALAPPDATA%\JobPilot\secrets\.env.test`（ACL：仅当前用户 / SYSTEM / Administrators），**不记录** |

变量仅在**该子 shell 进程内**生效；未使用 `setx`、未写注册表、未改 `.env.test`、未改仓库内任何配置。

---

## 四、第四阶段：启动冒烟结果

### 4.1 启动过程（`/tmp/e20l_app.log`，共 29 行）

```
16:27:20.355  Starting JobPilotApplication v0.0.1-SNAPSHOT using Java 17.0.21.1 with PID 12952
16:27:22.786  Tomcat initialized with port 18081 (http)          [Apache Tomcat/11.0.27]
16:27:22.857  Root WebApplicationContext: initialization completed in 2406 ms
16:27:24.144  Exposing 3 endpoints beneath base path '/actuator'
16:27:24.236  Tomcat started on port 18081 (http) with context path '/'
16:27:24.251  Started JobPilotApplication in 4.701 seconds (process running for 5.371)
16:27:24.309  jobpilot-pool - Starting...
16:27:24.586  jobpilot-pool - Added connection com.mysql.cj.jdbc.ConnectionImpl@41bd6a0f
16:27:24.591  jobpilot-pool - Start completed.
16:27:24.625  DatabaseVersionGuard : Database guard passed: MySQL version=8.4.13 (parsed 8.4.13), pool session time_zone=+00:00
```

- `ApplicationContext` 创建成功，**0 WARN / 0 ERROR**；
- Hikari 池按需建立**首个连接后** `DatabaseVersionGuard` 通过（版本 8.4.13、会话时区 `+00:00`）——双重印证连接确实落在 3308 实例。

### 4.2 健康检查

| 端点 | HTTP | 响应 |
|---|---|---|
| `GET /actuator/health` | **200** | `{"groups":["liveness","readiness"],"status":"UP"}` |
| `GET /actuator/health/readiness` | **200** | `{"status":"UP"}` |
| `GET /actuator/health/liveness` | **200** | `{"status":"UP"}` |

### 4.3 Bean 装配（`/actuator/beans`，context `jobpilot-server`，共 **389** 个 Bean）

| Bean | 状态 | 类型 / 依赖 |
|---|---|---|
| `jdbcClaimReviewRepository` | **PRESENT** | `ClaimReviewJdbcRepository$$SpringCGLIB$$0`，deps=`[reviewConfiguration, jdbcTemplate]` |
| `claimReviewService` | **PRESENT** | `ClaimReviewService`，deps=`[reviewConfiguration, **jdbcClaimReviewRepository**, jdbcApplicationRepository, jdbcApplicationMaterialRepository, claimService]` |
| `jdbcApplicationMaterialRepository` | **PRESENT** | `JdbcApplicationMaterialRepository$$SpringCGLIB$$0`，deps=`[persistenceConfiguration, jdbcTemplate]` |
| `jdbcApprovalRepository` | **PRESENT** | `JdbcApprovalRepository`，deps=`[persistenceConfiguration, jdbcTemplate]` |
| `jdbcApplicationProgressAuditLog` | **PRESENT** | `JdbcApplicationProgressAuditLog` |
| `memoryClaimReviewRepository` | **ABSENT** | — |
| `memoryApplicationMaterialRepository` | **ABSENT** | — |
| `memoryApprovalRepository` | **ABSENT** | — |
| `memoryApplicationProgressAuditLog` | **ABSENT** | — |
| `dataSource` | **PRESENT** | `com.zaxxer.hikari.HikariDataSource` |
| `jdbcTemplate` | **PRESENT** | `org.springframework.jdbc.core.JdbcTemplate`，deps 含 `dataSource` |
| `flyway` | **ABSENT** | 全 context 内**无任何** flyway 相关 Bean |

**"不静默回退 memory"的证据**：jdbc 模式下 4 个内存实现 Bean **全部不存在**，`ClaimReviewService` 注入的是
`jdbcClaimReviewRepository`；容器中同时不存在第二套存储（无 `NoUniqueBeanDefinitionException`、无半切换）。

### 4.4 连接目标（正向 + 反向）

| 证据 | 结果 |
|---|---|
| 应用 PID 12952 的 `ESTABLISHED` | `127.0.0.1:52086 → 127.0.0.1:3308`、`127.0.0.1:52087 → 127.0.0.1:3308`（Hikari 最小空闲 2） |
| 应用是否连 3306 / 3307 | **0 条**（`netstat` 过滤 PID 12952，无匹配） |
| 服务端视角 | `information_schema.PROCESSLIST`：`root@172.22.0.1` 两条，`DB=jobpilot_test`，其余无 |
| 实例指纹 | 该容器 `@@server_uuid=48ec1b92…`，且 3308 是**唯一**映射到它的宿主端口 → 反证未使用默认 URL（`mysql:3306/jobpilot`） |

### 4.5 Flyway 未执行的运行时证据

1. **Bean 层**：`/actuator/beans` 内 `flyway` = ABSENT（`@ConditionalOnBooleanProperty` 已整体禁用自动配置）；
2. **日志层**：`grep -i flyway` → **0 行**（Flyway 正常执行必打印 "Migrating schema …"）；
3. **数据层**：`flyway_schema_history` 的 `rank 19/version 19/installed_on=2026-12-04 08:09:20` 与启动前**逐字一致**，`COUNT(*)=19` 未增。

### 4.6 无 DDL / 无未授权 DML（performance_schema 时间窗取证）

查询 `events_statements_summary_by_digest` 中 `SCHEMA_NAME='jobpilot_test' AND LAST_SEEN >= 08:26:00Z`，
应用运行窗（`08:27:24.58 ~ 08:27:24.72Z`）内**仅**出现：

| 语句 | 次数 | 归属 |
|---|---|---|
| `SELECT @@SESSION.transaction_isolation` | 1 | 驱动建连探测 |
| `SELECT VERSION()` | 1 | `DatabaseVersionGuard` |
| `SELECT @@SESSION.time_zone` | 1 | `DatabaseVersionGuard` |
| `SET character_set_results = ?` / `SET autocommit = ?` | 各 +1 | 驱动会话初始化 |

**该窗口内无任何 `INSERT/UPDATE/DELETE/CREATE/ALTER/DROP` 摘要**；日志中亦无 `create table|alter table|insert into|update … set|delete from`。
健康检查的 DB indicator 走 `Connection.isValid()`（日志仅 2 行 `Fetching JDBC Connection`，无 SQL 摘要），未产生查询。

### 4.7 边界遵守

未调用任何业务 API（复核写入 / 审批 / 投递 / 材料生成等一律未触碰），只请求了 3 个 health 端点与 1 个 `/actuator/beans`（只读）。

---

## 五、第五阶段：停止与只读复核（后）

| 项目 | 结果 |
|---|---|
| 停止方式 | `taskkill /F /PID 12952`（本阶段唯一进程）；**退出码 1 属强制终止**（`TerminateProcess`），非启动失败——启动本身已 `Started … in 4.701s` |
| 端口 18081 | 已释放（无 LISTENING） |
| 残留 java 进程 | 无（`tasklist` 无匹配） |
| DB 连接 | `PROCESSLIST` 中 `jobpilot_test` 连接数 **0** |
| 环境变量 | 新 shell 中 `DB_PORT/DB_NAME/DB_PASSWORD` 均为空 → **未持久化** |
| Flyway | 19/19，`rank 19 installed_on=2026-12-04 08:09:20`（与启动前一致） |
| 两复核表 | `claim_review_tasks=0`、`claim_review_records=0` |
| 核心表（后） | `198 / 44 / 2 / 52 / 4 / 2 / 1 / 3 / 53 / 45 / 45` —— **与启动前逐项相等** |
| 意外业务写入 | **无** |
| 容器 | `StartedAt=2026-12-04T08:05:48Z`、`RestartCount=0` → **未重启、未启停** |
| 默认模式 | `application.yml L38 app.persistence.mode: memory` 原样保留；文件 mtime 仍为 `2026-11-29 17:06:38` |
| 冻结项 | `docker-compose.yml` sha256 前缀 `4bcc9e58…`（与冻结值一致） |
| Git | 0 commit，11 项未跟踪（`.env.example` / `.gitattributes` / `.gitignore` / `ai/` / `docker-compose.test.yml` / `docker-compose.yml` / `docs/` / `nginx/` / `scripts/` / `server/` / `web/`），与阶段开始**完全一致**；无 commit / push |
| 文件变更 | **仅新增本报告及 `.sha256`**（`docs/reports/`）；`server/target/*` 为构建副产物（已忽略），生产代码与配置**零改动** |

---

## 六、问题与偏差记录

- **Q-1（偏差，已规避）**：`server.port` 默认 8080 被**无关容器** `nlp_verify_4_7_20261021-client-1`（`0.0.0.0:8080->80`）占用，且不属本阶段可停止范围。改用命令行 `--server.port=18081`（临时运行参数，**未改配置文件**）。建议后续阶段为冒烟固定一个专用端口，避免每次临时覆盖。
- **Q-2（临时增强，已随进程消失）**：为取得 Bean 级证据，临时追加 `--management.endpoints.web.exposure.include=health,info,beans`。仅本进程、仅本机回环、只读，进程已终止，仓库内无残留。若验收要求"完全不加参数"，则"`flyway` Bean 不存在"这一条将退化为间接证据（日志 + 数据层）。
- **Q-3（如实记录）**：Windows 下用 `taskkill /F` 终止，退出码 1；由于无在途请求、无写入，DB 复核无任何变化。若要拿到干净的 0/143 退出码，需 SIGINT（`GenerateConsoleCtrlEvent`）或开启 shutdown 端点——两者都不值得为此改配置，故未做。
- **Q-4（既有事实）**：`DatabaseVersionGuard` + 13 个 `@Repository` 与持久化模式无关，**memory 模式启动同样会连库**。本次冒烟未改变该行为，也未借机"优化"。
- **Q-5（范围外）**：前端真库端到端**未执行**（不在本阶段授权内）；`ClaimReviewService` 的业务读写路径只验证了"装配正确"，未做功能级真库验证。

---

## 七、结论

| 验收项 | 结果 |
|---|---|
| 1. 应用正常启动 | **PASS**（4.701s，0 WARN/ERROR） |
| 2. JDBC 数据源配置正确 | **PASS**（HikariDataSource，URL 经 env 显式指向 127.0.0.1:3308/jobpilot_test） |
| 3. 连接指定 MySQL 测试库 | **PASS**（PID 侧 2 条 3308 连接；服务端 `DB=jobpilot_test`；0 条到 3306/3307） |
| 4. V19 相关 JDBC Bean 装配 | **PASS**（`jdbcClaimReviewRepository` + deps `jdbcTemplate`；memory 实现全 ABSENT） |
| 5. 健康检查可用 | **PASS**（health / readiness / liveness 全 200 UP） |
| 6. 不触发 Flyway 自动迁移 | **PASS**（Bean ABSENT + 0 日志 + `installed_on` 未变 + P_S 无 DDL） |
| 7. 不改变默认 `persistence=memory` | **PASS**（配置 L38 原样，mtime 未变，Git 无 diff） |

**状态：PASS。** 未发现任何 DDL、未授权 DML、意外业务写入或环境副作用。等待验收；**不自动进入前端真库端到端测试**。

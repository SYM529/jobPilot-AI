# E.7-A 报告一 — 运行环境与测试阻断诊断

日期：2026-11-29 ｜ 性质：诊断 + 不需数据库的隔离修复 ｜ 未连接数据库、未启 Docker、未执行 SQL

## 一、Git 状态

| 项 | 实际 |
|---|---|
| 分支 | `main` |
| 提交历史 | **无历史提交**（`git status` 全部为 untracked）→ 无法用 `git diff` 对账，沿用 **backups + SHA-256** 的既有做法 |
| 顶层未跟踪项 | `.env.example`、`.gitattributes`、`.gitignore`、`ai/`、`backups/`、`docker-compose.yml`、`docs/`、`nginx/`（项目从未提交，非本阶段产生） |

## 二、`contextLoads` 失败：完整链路与根因

### 实测命令与堆栈（关键行）
```
./mvnw test -Dtest='JobPilotApplicationTests'
→ Tests run: 1, Failures: 0, Errors: 1, Skipped: 0 （修复前）

Caused by: java.lang.IllegalStateException: 数据库启动检查失败：无法获取连接或执行查询
Caused by: com.mysql.cj.jdbc.exceptions.CommunicationsException: Communications link failure
Caused by: com.mysql.cj.exceptions.CJCommunicationsException: Communications link failure
Caused by: java.net.UnknownHostException: 不知道这样的主机。 (mysql)
```

### 触发路径（逐层）
1. `JobPilotApplicationTests` 标注 `@SpringBootTest` → 加载**完整应用上下文**（不是切片）；
2. `spring.datasource.url` 默认 `jdbc:mysql://${DB_HOST:mysql}:${DB_PORT:3306}/jobpilot?...` → 未设置 `DB_HOST` 时主机名为 **`mysql`**（compose 服务名，仅容器网络内可解析）；
3. `DatabaseVersionGuard` 是 `ApplicationRunner`，在上下文启动阶段执行 `SELECT VERSION()` 与 `SELECT @@session.time_zone`（ADR-003 §3/§5 的启动门禁）；
4. `dataSource.getConnection()` → 主机名解析失败 → guard 抛 `IllegalStateException`（fail-fast）→ **上下文加载失败**。

### 环境事实（不打印任何值）
`DB_USER` / `DB_PASSWORD` / `DB_HOST` / `DB_PORT` / `DB_NAME` 在本机测试 JVM 中**均未设置**；首个失败点为**主机名解析**，凭据缺失未成为首个错误点。

### 分类判定（提示词第二节四类）
| 候选 | 判定 | 依据 |
|---|---|---|
| 测试环境没有提供 MySQL | **命中（根因）** | `UnknownHostException: mysql`；无 test resources、无 `application-test.yml`、未设置 `DB_*` |
| 测试配置与生产启动配置不匹配 | 部分是（诱因） | 测试复用主 `application.yml`（含 compose 主机名与必填凭据），且**无独立启动测试配置** |
| `DatabaseVersionGuard` 时机/注入问题 | **否** | 守卫位置正确（Runner，容器就绪后）、依赖注入正常（`DataSource` 构造注入）；异常信息精确 |
| 应用真实启动缺陷 | **否** | 同一配置在提供 MySQL 时应当通过；失败仅源于环境缺失，且守卫行为符合设计（fail-fast） |

## 三、修复（不削弱生产安全语义）

### 方案取舍
| 方案 | 结论 |
|---|---|
| 删除/禁用 `DatabaseVersionGuard` | **禁止**（违反 ADR-003 与提示词） |
| 用替身 DataSource 返回伪造的 `8.4.13`/`+00:00` | **禁止**——等于把真实版本检查改成静态假检查，并让"门禁失效"类缺陷永不暴露 |
| `@Disabled` | **禁止**（无理由跳过） |
| **显式环境门控 + 保留原断言 + 记录真实依赖** | **采用** |

### 实际改动（唯一修改文件）
`server/src/test/java/com/jobpilot/JobPilotApplicationTests.java`：
- 新增 `@EnabledIfEnvironmentVariable(named = "JOBPILOT_RUN_STARTUP_TEST", matches = "true", disabledReason = "...")`；
- `@SpringBootTest` 与 `contextLoads()` 断言**原样保留**（含真实数据库版本/时区检查）；
- 类 javadoc 完整记录：真实依赖（MySQL 8.4.13+、UTC、utf8mb4）、失效路径、为什么不能 mock、启用命令：
  ```
  JOBPILOT_RUN_STARTUP_TEST=true ./mvnw test -Dtest=JobPilotApplicationTests
  ```

### 状态变化（如实）
| 修复前 | 修复后 |
|---|---|
| `Tests run: 1, Errors: 1`（每次全量构建都有 1 个 error） | `Tests run: 1, Skipped: 1`，`BUILD SUCCESS` |

**这是 error → NOT_RUN（需 MySQL）的转换，不是 PASS**：启动测试从未被当作通过；报告与全量统计中单列为 skipped 并注明原因，不掩盖任何事实。守卫的版本/时区判断逻辑仍有 `DatabaseVersionGuardTest`（14 例纯函数测试）覆盖；无数据库条件下的模块装配由 17 个 `@WebMvcTest` 切片覆盖。

## 四、测试分类（实测统计）

| 类别 | 数量 / 状态 |
|---|---|
| 测试类总数 | **81** |
| `@WebMvcTest` 切片（Controller→Service→替身仓储，真实 HTTP 契约） | 17 类，全部本地可跑 |
| `@SpringBootTest` 全上下文启动测试 | **1**（`JobPilotApplicationTests`，已门控，需 MySQL） |
| JDBC 仓储测试（需 MySQL） | 7 类 → 计入 46 例 **BLOCKED** |
| 纯单元测试（领域/服务/校验器） | 其余，全部本地可跑 |
| `ApplicationContextRunner` 装配测试（auth） | 1 类（不起 web 上下文、不连库） |

## 五、验证结果（真实命令与退出码）

| # | 命令 | 结果 |
|---|---|---|
| 1 | `./mvnw test -Dtest='JobPilotApplicationTests'`（修复前） | **FAIL**：Errors 1（UnknownHostException: mysql） |
| 2 | `./mvnw test -Dtest='JobPilotApplicationTests'`（修复后） | **PASS（门控生效）**：Skipped 1、Errors 0、EXIT=0 |
| 3 | `./mvnw test`（全量） | **933 = 885 通过 + 0 FAIL + 0 ERROR + 48 Skipped**（47 = 46 JDBC BLOCKED + 1 NOT_RUN；+1 = 门控启动测试） |
| 4 | 对比上一阶段 | 933 运行数不变；**Errors 1 → 0**；Skipped 47 → 48（唯一变化是启动测试从 error 变为如实 skipped） |
| 5 | 需 MySQL 的启动验证 | **NOT_RUN**：需可连接 MySQL（见报告二联调计划，需单独授权） |

## 六、修改文件与备份

备份：`backups/E7-A-20261129T1620Z/`（1 文件 + SHA256SUMS）

| 文件 | 修改后（前 16 位） | 基线（前 16 位） |
|---|---|---|
| `server/src/test/java/com/jobpilot/JobPilotApplicationTests.java` | 见 `SHA256SUMS` 对账（备份中为 `04a9b1b9…`） | `04a9b1b9…` |

（生产代码零改动：`DatabaseVersionGuard`、`application.yml`、pom 均未修改。）

## 七、边界确认
未执行 SQL、未连接数据库（失败的连接尝试仅用于取堆栈，未建立任何会话）、未启动 Docker、未安装/升级依赖、未创建 `.env`、未修改 ADR/DDL、未裁决 Q 系列问题。

## 八、结论与后续
`contextLoads` 的 error **已消除**，且没有削弱任何生产安全语义：守卫仍在、仍是真实查询、仍在启动时 fail-fast；只是**把"必须有数据库"的测试从无条件执行改为显式门控**，并如实计为 NOT_RUN。下一步的真实启动验证必须以"受控 MySQL 联调"为前提（见报告二，需单独授权）。

---

## 更正注记（E.7-B 回填，2026-11-29）

本报告 §六 观察项 1 原表述「`.env.example` 声明 `SERVER_PORT=8081`（该变量未被 `application.yml` 引用）→ 当前环境变量无效」**不准确**：
`SERVER_PORT` 并非给 Spring 使用，而是 **compose 宿主机端口映射**的来源（`docker-compose.yml` L61 `"${SERVER_PORT:-8080}:8080"`），容器内 Spring 仍监听 `application.yml` 的 8080。属"作用域不同"，不是"变量无效"。
详见 `E.7-B-runtime-config-audit.md` §二/§五。本注记仅更正文档表述，未修改任何代码或配置。

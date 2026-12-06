# E.19-B2 真实测试库迁移、夹具加载与 JDBC 验证报告

- 阶段：E.19-B2
- 执行时间：2026-12-03 18:52–19:00（CST）
- 目标：`127.0.0.1:3308` / `jobpilot_test` / 容器 `jobpilot-mysql-test` / 项目 `jobpilot-test`
- 报告：`docs/reports/E.19-B2-real-mysql-migration-fixture-jdbc-verification.md`

> **凭据零暴露**：全文不含任何明文口令、Token 或可逆编码凭据；`.env.test` 内容未出现。凭据仅通过 `MYSQL_PWD`/进程环境变量传递，未进入 argv、日志或报告。

---

## 1. 授权范围与实际执行

**授权**：在 `jobpilot_test` 执行 V1–V18、加载既定夹具、运行 77 例 JDBC 测试、迁移前备份、只读核验。

**实际执行**：迁移前备份 → Flyway V1–V18 → 结构核验 → 夹具加载 → 10 个 JDBC 测试类（76 例）→ 事后核验。

**未执行**：连接 3306/3307、操作默认 `jobpilot` 项目容器、改任何 compose / ADR / 迁移 / 业务或测试代码 / `application.yml`、Flyway clean 或 repair、删库删卷删容器、`down -v`、Git 提交、测试后清理、进入 E.19-B3。

**总体判定：FAIL**（迁移与夹具 PASS，JDBC 测试阶段 66/76 通过，10 例未通过）。

---

## 2. 执行前仓库基线

| 项 | 值 |
|---|---|
| Git 根 / 分支 / HEAD | `E:/WorkBuddy/JobPilot AI/jobpilot` / `main` / **HEAD 不存在（0 commits）** |
| `git status --porcelain`（折叠 / `-uall`） | 11 / **583** |
| `docker-compose.yml` | `4bcc9e581b5a8c2c…` |
| `docker-compose.test.yml` | `aa4a17bf1d72b5ff…` |
| ADR-001 / 002 / 003 | `a389d693…` / `4891502b…` / `8082a60b…` |
| V1–V18 | **18 个文件，无 V19** |
| `persistence.mode` | **memory**（application.yml:38） |
| 待处理未授权修改 | 无（583 项均为既有未跟踪交付物） |

---

## 3. Docker 容器身份

| 项 | 值 | 与 E.19-B1 比对 |
|---|---|---|
| 容器 ID | `865b102e591650af77fb6db9ee95a4007d08c3255f7eaa04cd7805f8daadbe02` | **一致** |
| Compose project / service | `jobpilot-test` / `mysql-test` | 一致 |
| 健康状态 | `healthy` | 一致 |
| RestartCount | **0** | 一致（全程未重启） |
| StartedAt | `2026-12-03T10:08:29.030005645Z` | 一致 |
| 数据卷 | `jobpilot-mysql-test-data` | 一致 |
| 网络 | `jobpilot-test-net` | 一致 |

---

## 4. MySQL 实例 UUID

```
版本 8.4.13 | DATABASE()=jobpilot_test（显式 -D 选库，非 NULL）
@@server_uuid = 48ec1b92-ef01-11f1-9a32-562d3f6e4e06  ← 与预期严格相等
@@hostname    = 865b102e5916 | @@port = 3306
global/session time_zone = +00:00 / +00:00
```

测试后复核：**UUID、hostname、port、版本全部未变**。

---

## 5. 凭据路径与 ACL

| 项 | 值 |
|---|---|
| 路径 | `C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test`（仓库外） |
| 大小 / SHA-256 | 472 B / `d3206822493205fc…`（与 R3 轮换后一致） |
| 目录 ACL | `secrets`：`protected=True`、3 ACE、`bad=0`（SYSTEM / Administrators / `SYM\22530`） |
| 备份目录 ACL | `...\secrets\backups\E.19-B2`：继承上述 3 ACE、`bad=0`（创建后即核验） |
| 仓库内 `.env.test` | **不存在**；`.gitignore` 第 8 行 `.env.*` 仍命中 |
| 迁移所用账户 | **`jobpilot_test`**（非 root），具备 `ALL ON jobpilot_test.*` |

---

## 6. 迁移前备份

| 项 | 值 |
|---|---|
| 工具 | `mysqldump Ver 8.0.43 for Win64` |
| 命令（脱敏） | `mysqldump --protocol=TCP -h 127.0.0.1 -P 3308 -u jobpilot_test --single-transaction --no-tablespaces --set-gtid-purged=OFF --routines --triggers --column-statistics=0 --databases jobpilot_test`，输出重定向至受保护目录 |
| 文件 | `...\secrets\backups\E.19-B2\pre-migration-jobpilot_test.sql` |
| 大小 / 行数 | **1581 B / 39 行** |
| SHA-256 | `7a238f28fad70434ba1f051f9337250bb90ea212f6551a00e179aad017874d46` |
| 退出码 / 耗时 | **0 / 1 s**，stderr 为空 |
| 完整性 | 末尾 `-- Dump completed on 2026-12-03 18:53:39`；含 1 条 `CREATE DATABASE` |
| 说明 | 文件较小属**预期**——备份时库为空库（0 表），内容为库定义与字符集语句，非"空文件" |

---

## 7. V1–V18 迁移执行明细

**机制**：使用项目自身依赖的 **flyway-core 12.x + flyway-mysql**（与 `pom.xml` 同版本，经 `dependency:build-classpath` 取得类路径），locations 为 `classpath:db/migration`（`server/target/classes` 内 18 个已编译资源），**未启动 Spring 应用**、未修改 `application.yml`、未新增迁移文件。执行器为仓库外临时 Java 类（`%TEMP%\e19b2\Migrate.java`）。

连接严格指向：`jdbc:mysql://127.0.0.1:3308/jobpilot_test`；账户 `jobpilot_test`；口令经环境变量注入。

| 结果 | 值 |
|---|---|
| Flyway 版本校验 | `Successfully validated 18 migrations` |
| 起始状态 | `<< Empty Schema >>` |
| 应用结果 | **`Successfully applied 18 migrations`，now at v18** |
| 退出码 | **0**（`RESULT=OK success=true executed=18 target=18`） |
| 总耗时 | 6.785 s（DB 内执行 4.734 s） |

**逐条记录**（来自 `flyway_schema_history`，执行后查询）：

| # | 版本 | 描述 | 类型 | 成功 | 耗时 |
|---|---|---|---|---|---|
| 1 | 1 | create users | SQL | 1 | 89 ms |
| 2 | 2 | create user sessions | SQL | 1 | 186 ms |
| 3 | 3 | create user profiles | SQL | 1 | 112 ms |
| 4 | 4 | create resumes | SQL | 1 | 137 ms |
| 5 | 5 | create resume versions | SQL | 1 | 160 ms |
| 6 | 6 | alter resumes add current version fk | SQL | 1 | 272 ms |
| 7 | 7 | create jobs | SQL | 1 | 162 ms |
| 8 | 8 | create job field provenance | SQL | 1 | 159 ms |
| 9 | 9 | create job matches | SQL | 1 | 158 ms |
| 10 | 10 | alter jobs add user id unique | SQL | 1 | 74 ms |
| 11 | 11 | alter job matches decisions | SQL | 1 | **1912 ms**（唯一较慢，改约束/重建） |
| 12 | 12 | create action logs | SQL | 1 | 141 ms |
| 13 | 13 | create claims | SQL | 1 | 232 ms |
| 14 | 14 | create claim evidence | SQL | 1 | 265 ms |
| 15 | 15 | create applications | SQL | 1 | 151 ms |
| 16 | 16 | create application versions | SQL | 1 | 168 ms |
| 17 | 17 | create generation claim refs | SQL | 1 | 196 ms |
| 18 | 18 | create approvals | SQL | 1 | 160 ms |

**告警（非失败）**：V8 执行时 MySQL 报 `Integer display width is deprecated (1681)` — 属 MySQL 8.4 弃用提示，不影响执行。

**过程瑕疵**：执行器首版编译失败（`MigrateResult.migrations` 在 Flyway 12 为 `MigrateOutput[]` 而非 `MigrationInfo[]`），已改为不遍历结果、以数据库记录为准；**编译失败未触碰数据库**。

---

## 8. Flyway 历史记录（最终态）

| 指标 | 值 |
|---|---|
| 总行数 | **18** |
| `success=1` | **18** |
| `success=0`（失败行） | **0** |
| 最高版本 | **18** |
| 是否存在 V19 | **否** |

---

## 9. 迁移后表结构核验

| 项 | 结果 |
|---|---|
| 表总数 | **16**（15 业务表 + `flyway_schema_history`） |
| 引擎 / 排序规则 | 全部 `InnoDB` / `utf8mb4_0900_ai_ci` |
| 主键 | 16 |
| 唯一约束 | 35 |
| 外键 | 31 |
| CHECK 约束 | 10 |
| 非主键索引 | 81 |
| 迁移后各业务表行数 | **全部 0**（空库建表成功） |

表清单：`action_logs`、`application_versions`、`applications`、`approvals`、`claim_evidence`、`claims`、`flyway_schema_history`、`generation_claim_refs`、`job_field_provenance`、`job_matches`、`jobs`、`resume_versions`、`resumes`、`user_profiles`、`user_sessions`、`users`。

---

## 10. 夹具加载明细

| 项 | 值 |
|---|---|
| 夹具文件 | `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql`（3734 B，mtime **2026-11-29 17:58**，未改动） |
| SHA-256 | `e59ada3ff53bf10b9ca3f386695184ff3d2b12777680fb505bba24ed69e180b5` |
| 语句构成 | 4 条 `INSERT INTO`：`users` / `resumes` / `resume_versions` / `jobs`（均 `ON DUPLICATE KEY UPDATE id=id`） |
| 破坏性语句 | **0**（无 DROP/TRUNCATE/DELETE/CREATE DATABASE） |
| 适用测试类 | `JdbcClaimRepositoryTest`、`JdbcJobMatchRepositoryTest`（`@BeforeAll` 内 `ScriptUtils` 加载） |
| 加载方式 | `mysql ... -D jobpilot_test < seed.sql`（复用同一文件，未自行设计夹具） |

**行数变化**：

| 表 | 加载前 | 加载后 | 增量 |
|---|---|---|---|
| users | 0 | **2** | +2 |
| resumes | 0 | **2** | +2 |
| resume_versions | 0 | **3** | +3 |
| jobs | 0 | **2** | +2 |
| claims / job_matches | 0 | 0 | 0（由测试自行插入） |

退出码 **0**，stderr 为空；**二次加载后行数不变**（幂等验证通过）。

> 过程说明：首次加载时用管道统计退出码，误取了 `grep` 的返回值（显示 1）；随后以重定向重跑并取得真实 `mysql_exit=0`，且行数未变，可证明首次亦成功。

---

## 11. "77 例"的准确识别（与历史口径的差异，必须说明）

历史 E.19-B0/E.19-A 中的 **77** 是 *SKIPPED 总数*，并非"77 个同质 JDBC 用例"。实际分解：

| 组成 | 数量 | 说明 |
|---|---|---|
| 10 个 JDBC 测试类内的用例 | **76** | 其中 **75** 例依赖真实库；1 例（`MaterialGenerationJdbcIntegrationTest#contextWiresRealJdbcRepositoriesAndTransactionalProxy`）仅装配断言 |
| `JobPilotApplicationTests#contextLoads` | 1 | 全上下文启动，需 `JOBPILOT_RUN_STARTUP_TEST=true` 才执行 |
| `AuthEndpointTest#repositoryFailure_doesNotBecomeSuccess` | 1 | 以 `Assumptions` 硬跳过，标注 `NOT_RUN` |
| 合计（历史 SKIPPED） | **77** | — |

本阶段**执行 76 例**（10 个完整测试类）。第 77 例（启动测试）**未执行**：§8.3 要求"`JOBPILOT_RUN_STARTUP_TEST` 保持关闭，若需要先停止并报告，不得自行打开"，故标记 **NOT_RUN**。`AuthEndpointTest` 未纳入本阶段（非 JDBC 仓储测试，且其用例为硬跳过）。

| 测试类 | 用例数 | 数据库访问路径 | 经 `verified(...)` | 存在绕过 |
|---|---|---|---|---|
| JdbcUserRepositoryTest | 5 | `openConnection()` / `dataSource()` | 是 | 否 |
| JdbcUserProfileRepositoryTest | 6 | 同上 | 是 | 否 |
| JdbcResumeRepositoryTest | 10 | 同上 | 是 | 否 |
| JdbcJobRepositoryTest | 6 | 同上 | 是 | 否 |
| JdbcJobMatchRepositoryTest | 7 | `verified(SimpleDriverDataSource)` | 是 | 否 |
| JdbcClaimRepositoryTest | 8 | `verified(SimpleDriverDataSource)` | 是 | 否 |
| JdbcSessionRepositoryTest | 6 | `openConnection()` / `dataSource()` | 是 | 否 |
| VersionLimitJdbcIntegrationTest | 3 | `dataSource()` | 是 | 否 |
| MaterialGenerationJdbcIntegrationTest | 7 | Spring 上下文 + `dataSource()` | 是 | 否 |
| ApprovalJdbcConcurrencyIntegrationTest | 18 | `dataSource()` + `openConnection()` | 是 | 否 |
| **合计** | **76** | — | — | — |

**fail-closed 生效证据**：全部 76 例均在 `DB_PORT=3308`、`TEST_DB_SERVER_UUID=48ec1b92…`、`DB_USER=jobpilot_test` 下连接；若指纹或端口不符，`VerifiedTestDataSource` 会在首个 `getConnection()` 抛错，不会执行到业务 SQL。测试期间无任何请求指向 3306/3307。

### 环境变量（仅列名称，值不记录）

`DB_HOST=127.0.0.1`、`DB_PORT=3308`、`TEST_DB_PORT=3308`、`DB_NAME=jobpilot_test`、`DB_USER=jobpilot_test`、`DB_PASSWORD=<取自 .env.test>`、`TEST_DB_SERVER_UUID=48ec1b92-…`、`TEST_DB_HOSTNAME=865b102e5916`；`JOBPILOT_RUN_STARTUP_TEST` **未设置**。

---

## 12. 测试结果统计

命令：`./mvnw -Dtest='JdbcUserRepositoryTest,JdbcUserProfileRepositoryTest,JdbcResumeRepositoryTest,JdbcJobRepositoryTest,JdbcJobMatchRepositoryTest,JdbcClaimRepositoryTest,JdbcSessionRepositoryTest,VersionLimitJdbcIntegrationTest,MaterialGenerationJdbcIntegrationTest,ApprovalJdbcConcurrencyIntegrationTest' -DfailIfNoTests=false test`

| 指标 | 值 |
|---|---|
| 实际执行总数 | **76** |
| PASS | **66** |
| FAIL（断言失败） | **1** |
| ERROR（异常） | **9** |
| SKIPPED | **0** |
| NOT_RUN（本阶段未执行） | **1**（启动测试） |
| 校验式 | 66 + 1 + 9 + 0 = **76** ✅ |
| Maven 退出码 | **1（BUILD FAILURE）** |
| 总耗时 | 41 s（含编译与 Maven 启动） |

### 分类型结果

| 测试类 | 用例 | PASS | FAIL | ERROR | 耗时 |
|---|---|---|---|---|---|
| JdbcUserRepositoryTest | 5 | 5 | 0 | 0 | 0.338 s |
| JdbcUserProfileRepositoryTest | 6 | 6 | 0 | 0 | 0.871 s |
| JdbcResumeRepositoryTest | 10 | 10 | 0 | 0 | 2.812 s |
| JdbcJobRepositoryTest | 6 | 6 | 0 | 0 | 2.142 s |
| JdbcJobMatchRepositoryTest | 7 | 7 | 0 | 0 | 0.680 s |
| JdbcClaimRepositoryTest | 8 | 8 | 0 | 0 | 1.394 s |
| JdbcSessionRepositoryTest | 6 | 6 | 0 | 0 | 0.781 s |
| VersionLimitJdbcIntegrationTest | 3 | 3 | 0 | 0 | 6.881 s |
| MaterialGenerationJdbcIntegrationTest | 7 | 0 | 0 | **7** | 2.577 s |
| ApprovalJdbcConcurrencyIntegrationTest | 18 | **15** | **1** | **2** | 9.713 s |
| **合计** | **76** | **66** | **1** | **9** | — |

**7 个仓储类 + 版本上限类全部通过**（共 45 例）。失败集中在两个"多步骤 / 并发"类。

---

## 13. 失败、错误与跳过项的原因分析

### 13.1 缺陷 A（确定性）：测试夹具违反 V14 的 CHECK 约束

- 首个触发用例：`MaterialGenerationJdbcIntegrationTest#generatorFailureLeavesNothing`
- 异常：`SQL state [HY000]; error code [3819]; Check constraint 'chk_evidence_statement_needs_confirmation' is violated.`
- 约束原文（V14）：`CHECK (evidence_type <> 'user_statement' OR confirmation_log_id IS NOT NULL)`
- 测试插入（`MaterialGenerationJdbcIntegrationTest` 约 L486）：`EvidenceType.USER_STATEMENT`，且 `confirmation_log_id` 传 **null**
- **根因**：测试种子数据本身不满足已冻结的业务约束。内存仓库不执行 CHECK，因此该缺陷在 memory 模式下被长期掩盖，真实库第一次暴露。
- **性质**：测试数据缺陷（非产品缺陷、非迁移缺陷）。按本阶段约束**未修改**。

### 13.2 缺陷 B（A 的级联，非独立缺陷）：种子未完成导致重复插入

- 6 个用例报 `Duplicate entry 'e10b-1b237ce02800-a@test.local' for key 'users.uk_users_email'`
- 机制：`@BeforeEach seedOnceWhenReachable()` 以 `if (!seeded && reachable()) { seed(); seeded = true; }` 控制；A 在 `claim_evidence` 处抛错后 `seeded` 未置真，后续每个用例重复执行 `seed()`，用户邮箱固定 → 唯一键冲突。
- **根因归属**：A 的级联。修好 A 即可消除，**不是**独立的第二个缺陷。

### 13.3 缺陷 C（需进一步定位）：审批并发类的状态污染与断言不成立

| 用例 | 现象 | 证据 |
|---|---|---|
| `concurrentApprove_sameVersion_singleRow` | `BusinessException: 已有更新的材料版本，旧审批不能授权当前材料`（42210） | 审批绑定的版本低于该 application 的水位 |
| `concurrentConsume_onlyOneWins` | `expected: 1 but was: 0`（成功计数为 0） | 但库内存在 `action_logs#36 approval_consume`（10:56:27），说明消费确实发生过 |
| `reapproveConsumedVersionRejected` | 清库阶段 `Cannot delete users`：`fk_action_logs_user` 被引用 | `action_logs` 残留 2 行（`approval_request` / `approval_consume`，user 901） |

**当前可确证的事实**：该类的 18 个用例在同一 schema 上顺序执行，`@BeforeEach` 依赖 `cleanup()` 回到基线；实际出现"上一个用例的审计行/版本行仍存在"的情况，导致后续用例水位与审计计数失真。

**最可能机制（待验证，不写成结论）**：并发用例在 `pool.shutdownNow()` 后仍有线程处于 `REQUIRES_NEW` 审计提交过程，提交晚于下一个用例的 `cleanup()`；`cleanup` 先删 `action_logs` 再删 `users`，晚到的插入使 `users` 删除被外键挡住。

**为什么本阶段不修**：修改测试断言/清理逻辑超出授权；且需要先用隔离手段（独立 schema / 串行重跑 / 关闭并发）复现才能定性。

### 13.4 SKIPPED / NOT_RUN

- SKIPPED：**0**
- NOT_RUN：`JobPilotApplicationTests#contextLoads` — 需 `JOBPILOT_RUN_STARTUP_TEST=true`，按 §8.3 未自行开启

---

## 14. 测试后数据库状态

| 表 | 行数 |
|---|---|
| users | 44 |
| applications | 2 |
| application_versions | 52（其中 50 为 `VersionLimitJdbcIntegrationTest` 的设计内上限验证） |
| approvals | 1 |
| action_logs | 2 |
| claims | 4 |
| claim_evidence | 2 |
| resumes | 13 |
| resume_versions | 13 |
| jobs | 12 |
| job_matches | 1 |

- 夹具基线（users 2 / resumes 2 / resume_versions 3 / jobs 2）仍在，未被覆盖
- 测试新增数据**保留现场**（按 §二.13、§九 未清理、未恢复备份）
- `flyway_schema_history`：18 行、全 success、无 V19
- 表数量：16（无新增表）

---

## 15. 容器、卷与网络状态

| 项 | 值 | 判定 |
|---|---|---|
| 容器 ID | `865b102e…`（未变） | PASS |
| RestartCount | **0** | PASS（未重启） |
| StartedAt | `2026-12-03T10:08:29Z`（未变） | PASS |
| 健康 | `healthy` | PASS |
| 数据卷 | `jobpilot-mysql-test-data`（未变） | PASS |
| 网络 | `jobpilot-test-net` | PASS |
| 默认 `jobpilot` 项目 | 4 容器均 `Up About an hour`，未受影响 | PASS |
| 授权 | `USAGE *.*` + `ALL ON jobpilot_test.*`，未变 | PASS |

---

## 16. 未执行事项

| 项 | 状态 |
|---|---|
| 连接 3306 / 3307 | 未执行 |
| 操作默认 `jobpilot` 项目容器 | 未执行 |
| 修改 compose / ADR / V1–V18 / 业务或测试代码 / `application.yml` | 未执行（哈希与 mtime 复核未变） |
| Flyway `clean` / `repair` | 未执行 |
| 建/删库、删卷、删容器、`down -v` | 未执行 |
| Git commit / push | 未执行（0 commits） |
| 测试后清理数据 / 恢复备份 | 未执行（按要求保留现场） |
| `JOBPILOT_RUN_STARTUP_TEST` | 未开启 |
| 进入 E.19-B3 | 未进入 |

---

## 17. 命令与退出码

| 命令 | 退出码 |
|---|---|
| `git rev-parse --show-toplevel` / `git status` | 0 |
| `docker inspect jobpilot-mysql-test` | 0 |
| `mysql ... -D jobpilot_test -e "SELECT ..."`（多次） | 0 |
| `mysqldump ... > pre-migration-jobpilot_test.sql` | **0** |
| `mvnw dependency:build-classpath` | 0 |
| `javac Migrate.java`（首版，API 类型不符） | **1**（未触库） |
| `javac Migrate.java`（修正版） | 0 |
| `java Migrate`（V1–V18） | **0**（`RESULT=OK executed=18`） |
| `mysql < jobpilot_test_seed.sql`（首次，管道掩盖） | 显示 1（实为 grep 返回） |
| `mysql < jobpilot_test_seed.sql`（重定向复跑） | **0** |
| `mvnw -Dtest='<10 classes>' test` | **1**（测试失败：1 FAIL + 9 ERROR） |

---

## 18. 文件 SHA-256

| 对象 | SHA-256 |
|---|---|
| 迁移前备份 `pre-migration-jobpilot_test.sql`（1581 B） | `7a238f28fad70434ba1f051f9337250bb90ea212f6551a00e179aad017874d46` |
| 夹具 `jobpilot_test_seed.sql`（未改） | `e59ada3ff53bf10b9ca3f386695184ff3d2b12777680fb505bba24ed69e180b5` |
| `docker-compose.yml` | `4bcc9e581b5a8c2c…` |
| `docker-compose.test.yml` | `aa4a17bf1d72b5ff…` |
| 密凭文件 `.env.test`（仓库外） | `d3206822493205fc…` |
| 本报告 | 见同名 `.sha256` 旁文件（自引用无法自证） |

---

## 19. 残余风险与后续建议

| ID | 事项 | 建议 |
|---|---|---|
| R-1 | **缺陷 A**：`MaterialGeneration` 种子违反 V14 CHECK | 需授权一次最小测试数据修正（把 `confirmation_log_id` 指到已存在的确认记录，或改用 `MANUAL_EDIT` 对应的合规组合）。**不得**放宽约束 |
| R-2 | **缺陷 C**：审批并发类的跨用例污染 | 建议 E.19-B3 先做隔离复现（单类独立 schema / `-DforkCount=1 -DreuseForks=false` 串行），再决定改测试清理顺序还是加等待 |
| R-3 | 启动测试仍未验证（NOT_RUN） | 若要验证，需授权开启 `JOBPILOT_RUN_STARTUP_TEST=true`，且须先明确其 `spring.datasource` 指向测试实例 |
| R-4 | 测试数据已留在库中（users 44 等） | 保留现场供定位；后续如需干净重跑，需授权"重建 jobpilot_test 或从备份恢复"（属破坏性操作） |
| R-5 | 迁移执行器为仓库外临时 Java 类 | 版本与项目一致（flyway-core 12.x），但非 `mvn` 生命周期的一部分；建议后续以 CI 任务固化（需授权改 pom 或加脚本） |
| R-6 | V8 的 MySQL 8.4 弃用告警 | 不影响执行；若未来升级 MySQL 9，需复核 `INT(M)` 写法 |

**结论建议**：迁移与结构、夹具加载、7 个仓储类 + 版本上限类（45 例）已获真实库证据；两个"多步骤/并发"类需要修复测试缺陷后重跑。**不建议**在未修复 A 的情况下继续扩大验证面。

---

## 20. 状态汇总

| 阶段 | 判定 |
|---|---|
| 阶段 0 基线 | **PASS** |
| 阶段 1 备份 | **PASS** |
| 阶段 2 V1–V18 迁移 | **PASS** |
| 阶段 3 结构核验 | **PASS** |
| 阶段 4 夹具加载 | **PASS** |
| 阶段 5 JDBC 测试 | **FAIL**（66/76，1 FAIL + 9 ERROR） |
| 阶段 6 事后核验 | **PASS** |
| 启动测试 | **NOT_RUN** |

**总体：FAIL**（不得因迁移与夹具成功而记整体通过）。

---

## 21. 停止确认

E.19-B2 已完成并**停止**。未清理或重建测试数据库、未操作开发实例、未 Git 提交、未进入 E.19-B3。等待人工决策（是否授权修复缺陷 A 的测试数据、是否授权隔离复现缺陷 C）。

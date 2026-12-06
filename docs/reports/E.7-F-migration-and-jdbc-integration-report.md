# E.7-F：V11 修复、库重建、V1–V18 迁移与 JDBC 联调报告

- 执行时间：2026-11-29 17:34–17:45（CST）
- 授权依据：用户对 E.7-F 后续执行的四项批准（仅改 V11 / 方案 A 重建 / 沿用顺序 / 失败即停）
- **最终状态：迁移 100% 成功（18/18）；JDBC 测试阶段出现 5 项失败，已按指令 §4 立即停止，未自行修复**

---

## 一、执行结果总览

| 步 | 动作 | 结果 |
|---|---|---|
| 0 | 复核 `pre-v11-recovery` 备份 | ✅ `sha256sum -c` OK、`gzip -t` OK |
| 1 | 修改 V11（仅此一个文件） | ✅ 两处补 `DROP INDEX` |
| 2 | `DROP DATABASE jobpilot` + 重建空库 | ✅ 0 表、`utf8mb4/utf8mb4_0900_ai_ci` |
| 3 | Flyway 从 V1 执行到 V18 | ✅ **18/18 success=1**，耗时 4.816s |
| 3a | 只读核验 | ✅ 16 表、18 行历史、`job_matches` 完全符合 V11 终态 |
| 4 | 迁移后立即 dump + 验证 | ✅ 5,367 B、SHA-256 记录在案、隔离实例还原 DDL 全等 |
| 5 | 全量测试（含真实数据库） | ❌ **985 运行 / 964 通过 / 1 失败 / 4 错误 / 16 跳过** → **停止** |

**停止点**：测试阶段。未进入"真实并发/回滚专项测试"，未做任何代码/SQL 修复。

---

## 二、V11 修改明细（唯一被修改的迁移文件）

| 项 | 修改前 | 修改后 |
|---|---|---|
| 文件 | `V11__alter_job_matches_decisions.sql` | 同 |
| 行数 | 71 | 89 |
| **SHA-256** | `50c8575e67f9495a6b6dda96b1c70c5626f3b0c22a4f5b3ad9d439241358ff55` | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` |
| Flyway checksum | `-256432182` | `25276201` |
| 语句数 | 11 | 13 |

### 2.1 新增的两条语句

```sql
-- 位置：紧跟 L58-59 的 DROP FOREIGN KEY fk_matches_resume_version 之后
ALTER TABLE job_matches
    DROP INDEX fk_matches_resume_version;

-- 位置：紧跟 L76-77 的 DROP FOREIGN KEY fk_matches_job 之后
ALTER TABLE job_matches
    DROP INDEX fk_matches_job;
```

### 2.2 同时补充的注释（不影响执行语义）

- 文件头新增「E.7-F-R1 修正」段落，记录 1061 的成因与修正方式，并说明"该文件此前从未在任何环境成功执行，故不构成对已发布迁移的篡改"；
- 两处新增语句上方各加一行注释说明必要性。

### 2.3 其他迁移文件

V1–V10、V12–V18 的 mtime **全部保持原值**（2026-11-27 / 11-28 / 11-29 16:23），未被触碰。
`MatchDecisionMigrationStaticCheckTest` 7/7 通过，其中 `v9IsUntouched` 仍断言 V9 未被改动。

---

## 三、库重建

| 项 | 值 |
|---|---|
| 前态 | 9 表（V1–V10 已应用 + V11 半执行），`flyway_schema_history` 11 行含 1 行 success=0 |
| 操作 | `DROP DATABASE jobpilot;` `CREATE DATABASE jobpilot CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;` |
| 后态 | 0 表，字符集/排序规则与销毁前**完全一致**（销毁前已实测为 `utf8mb4 / utf8mb4_0900_ai_ci`） |
| 授权保留 | `GRANT ALL PRIVILEGES ON jobpilot.* TO jobpilot@%` 为库级通配授权，重建后自动生效；已验证应用账号可连 |
| 销毁前保障 | `pre-v11-recovery` 备份已复核 (`sha256sum -c` OK)；未删除任何备份文件 |

---

## 四、迁移结果（18/18 成功）

```
Database: jdbc:mysql://127.0.0.1:3307/jobpilot (MySQL 8.4)
Current version of schema `jobpilot`: << Empty Schema >>
... V1 → V18 逐个 Migrating ...
Successfully applied 18 migrations to schema `jobpilot`, now at version v18 (execution time 00:04.816s)
Started JobPilotApplication in 10.093 seconds
```

`flyway_schema_history` 实测（18 行，**全部 success=1**）：

| rank | version | script | checksum | success | execution_time(ms) |
|---|---|---|---|---|---|
| 1 | 1 | V1__create_users.sql | 997168559 | 1 | 123 |
| 2 | 2 | V2__create_user_sessions.sql | -87120128 | 1 | 186 |
| 3 | 3 | V3__create_user_profiles.sql | 2119593984 | 1 | 117 |
| 4 | 4 | V4__create_resumes.sql | 414282286 | 1 | 166 |
| 5 | 5 | V5__create_resume_versions.sql | 579355191 | 1 | 171 |
| 6 | 6 | V6__alter_resumes_add_current_version_fk.sql | -1697783040 | 1 | 367 |
| 7 | 7 | V7__create_jobs.sql | -1965317301 | 1 | 188 |
| 8 | 8 | V8__create_job_field_provenance.sql | -140490215 | 1 | 166 |
| 9 | 9 | V9__create_job_matches.sql | -1001335163 | 1 | 162 |
| 10 | 10 | V10__alter_jobs_add_user_id_unique.sql | -837193184 | 1 | 61 |
| **11** | **11** | **V11__alter_job_matches_decisions.sql** | **25276201** | **1** | **1771** |
| 12 | 12 | V12__create_action_logs.sql | 1852461492 | 1 | 132 |
| 13 | 13 | V13__create_claims.sql | -1033515528 | 1 | 231 |
| 14 | 14 | V14__create_claim_evidence.sql | 1072483940 | 1 | 277 |
| 15 | 15 | V15__create_applications.sql | -1493305141 | 1 | 172 |
| 16 | 16 | V16__create_application_versions.sql | 579971189 | 1 | 157 |
| 17 | 17 | V17__create_generation_claim_refs.sql | -1685820963 | 1 | 213 |
| 18 | 18 | V18__create_approvals.sql | -354137856 | 1 | 156 |

V11 执行 1771ms（比失败的 1274ms 多出两条 `DROP INDEX` 的代价），**一次通过，无 1061**。

---

## 五、只读核验

| 核验项 | 结果 |
|---|---|
| 表数量 | **16**（15 张业务表 + `flyway_schema_history`），与 V1–V18 预期完全一致 |
| 缺失表 | 0（此前缺 `action_logs / claims / claim_evidence / applications / application_versions / generation_claim_refs / approvals` 7 张，现已全部创建） |
| 引擎 | 全部 InnoDB |
| 排序规则 | 全部 `utf8mb4_0900_ai_ci` |
| 失败迁移行 | 0 |

### 5.1 `job_matches` 终态（V11 目标达成）

```
KEY `idx_user_resume` (`user_id`,`resume_id`)
KEY `fk_matches_resume_version` (`user_id`,`resume_id`,`resume_version_id`)
CONSTRAINT `fk_matches_job`  FOREIGN KEY (`user_id`,`job_id`) REFERENCES `jobs`(`user_id`,`id`)
CONSTRAINT `fk_matches_resume` FOREIGN KEY (`user_id`,`resume_id`) REFERENCES `resumes`(`user_id`,`id`)
CONSTRAINT `fk_matches_resume_version`
    FOREIGN KEY (`user_id`,`resume_id`,`resume_version_id`)
    REFERENCES `resume_versions`(`user_id`,`resume_id`,`id`)
CONSTRAINT `ck_matches_score_total` CHECK ((score_total is null) or (score_total >= 0 and score_total <= 100))
COMMENT='E.4-B 裁决落实：score_total 可空(Q-15)，简历/职位复合外键(FK-1/FK-2)'
```

对照 V11 预期：`score_total` 可空 ✅、`resume_id` ✅、`idx_user_resume` ✅、FK-1 双层 ✅、FK-2 复合 ✅、`fk_matches_resume_version` 索引已升级为三列 ✅、孤儿索引 `fk_matches_job (job_id)` 已消失 ✅、表注释已更新 ✅、**无残留冲突索引** ✅。

---

## 六、迁移后备份（pristine v18 基线）

| 项 | 值 |
|---|---|
| 路径 | `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` |
| SHA-256 | `e76f3cb98fb7e5697276b9373de166c741e37704f2df2f7909d3a57f34ea31e4` |
| 体积 | 5,367 B（解压 31,622 B / 657 行） |
| `gzip -t` | OK |
| 采集时点 | 迁移成功后、应用进程已停止（无并发写入），**早于测试运行** |
| 内容 | 16 张表结构 + `flyway_schema_history` 18 行；业务表 0 行 |
| 还原验证 | 隔离实例（`--network none` + tmpfs，已销毁）还原 → 16 表 / 18 行 / 0 failed；DDL 与源库 md5 全等 `aff1a11d1d34c7422552a3ee3d585cd8` |

两份备份现均存在：

| 文件 | 用途 | 时效 |
|---|---|---|
| `...pre-v11-recovery-20261129T092836Z.sql.gz` | 事故现场（V1–V10 + 半 V11） | 历史证据 |
| `...post-v18-migrated-20261129T093629Z.sql.gz` | **干净的 v18 基线** | 后续联调起点 |

---

## 七、测试结果：985 / 964 通过 / 1 失败 / 4 错误 / 16 跳过

| 指标 | E.7-E 基线 | 本次（真实数据库） | 变化 |
|---|---|---|---|
| 运行总数 | 985 | 985 | — |
| 通过 | 937 | **964** | +27 |
| 失败 Failure | 0 | **1** | +1 |
| 错误 Error | 0 | **4** | +4 |
| 跳过 Skipped | 48 | **16** | −32 |

即：**32 个原先被跳过的用例真正跑了**，其中 27 通过、**5 个暴露出问题**。这 5 个用例此前从未在任何环境执行过（`Assumptions` 门控 → Skipped），因此属于**首次在真实 MySQL 上执行时暴露的潜伏缺陷**，与本次 V11 修改、Flyway 重建**无因果关系**（失败点分布在 `users` / `user_sessions` / `resumes`，这三张表的 DDL 由 V1/V2/V4 创建，与 V11 无关）。

### 7.1 失败明细

| # | 用例 | 类型 | 根因分类 |
|---|---|---|---|
| 1 | `JdbcSessionRepositoryTest.insertInitial_and_lock_roundtrip` | Error | **生产代码缺陷** |
| 2 | `JdbcSessionRepositoryTest.insertRotation_linksToPreviousRow` | Error | **生产代码缺陷**（同上） |
| 3 | `JdbcSessionRepositoryTest.revokeAllForUser_isolatesUsers` | Error | **生产代码缺陷**（同上） |
| 4 | `JdbcUserRepositoryTest.unknownStatusValue_throwsExplicitly` | Error | **测试前提失效** |
| 5 | `JdbcResumeRepositoryTest.parseStatusCheckConstraint` | Failure | **测试期望与框架行为不符** |

---

### 7.2 缺陷 1–3：`JdbcSessionRepository` 行映射读取了未被 SELECT 的列（生产代码，严重）

**现象**

```
org.springframework.jdbc.BadSqlGrammarException: PreparedStatementCallback; bad SQL grammar
[SELECT id, user_id, family_id, token_version, family_expires_at, issued_at, expires_at,
        last_used_at, rotated_from_id, device_label, user_agent_hash, ip_hash,
        revoked_at, revoke_reason, created_at, NOW(3) AS db_now
 FROM user_sessions WHERE refresh_token_hash = ? FOR UPDATE]
Caused by: java.sql.SQLSyntaxErrorException: Column 'refresh_token_hash' not found.
    at com.jobpilot.auth.session.JdbcSessionRepository.mapLocked(JdbcSessionRepository.java:174)
```

**精确位置**

- `JdbcSessionRepository.java` L33–36：`LOCK_COLUMNS` 常量**不包含** `refresh_token_hash`（设计上刻意不取哈希，只把它用作 WHERE 条件）；
- `JdbcSessionRepository.java` L174：`mapLocked` 却执行 `rs.getString("refresh_token_hash")` 作为 `UserSession` 构造参数。

**为什么现在才暴露**：`ResultSet.getString("不存在的列")` 只有在**真实结果集**上才抛异常；此前该测试类被 `assumeTrue(dbAvailable)` 跳过，其余单元测试用替身绕过了 `RowMapper`。

**影响面（重要）**：`JdbcSessionRepository` 标注 `@Repository` 且**无任何 `@Conditional`**，是 `SessionRepository` 的**唯一实现**，无内存替身；因此**只要存在 DataSource 就会被装配**，且与 `app.persistence.mode` 无关。

需要说明当前生效范围：
- 该 Bean 一定存在；但登录/刷新端点是否暴露取决于 `app.auth.jwt.primary-kid` 是否配置（`AuthConfiguration` / `AuthWebConfiguration` 均为 `@ConditionalOnProperty`）。当前 `application.yml` **未配置** `app.auth.jwt`，所以本地默认配置下这些端点不装配，缺陷处于**休眠**状态；
- 一旦按 E.2 设计配上 JWT（即启用登录/刷新），**刷新令牌轮换链路会在 `lockByTokenHash` 直接抛异常 → 500**，令牌轮换功能不可用。这不是"理论风险"，而是已被真实 MySQL 复现的确定性失败。

**可能的修法（未实施，需授权；涉及安全语义，不建议我自行决定）**

- 方案 a：在 `LOCK_COLUMNS` 中补 `refresh_token_hash`（最小改动，但把令牌哈希读进内存对象）；
- 方案 b：`mapLocked` 不再从结果集取哈希，改由调用方传入 `refreshTokenHash` 参数构造 `UserSession`（不改变"不 SELECT 哈希"的原设计意图，改动范围略大）。

### 7.3 缺陷 4：测试前提被 CHECK 约束否定（测试缺陷，非产品缺陷）

```
JdbcUserRepositoryTest.unknownStatusValue_throwsExplicitly  L145
UPDATE users SET status = 'weird' WHERE id = ?
→ SQL state [HY000]; error code [3819]; Check constraint 'chk_users_status' is violated.
```

该用例的意图是"绕过仓储直接写入非法 status，模拟历史脏数据，再验证 `findById` 明确报错"。
但 `V1__create_users.sql` 在库层就有 `chk_users_status` CHECK，**"写入非法值"这一步本身就会被数据库拒绝**，用例永远走不到被测的分支。
结论：**这是测试设计缺陷**（它假设库层允许脏数据）。数据库行为是正确的。
修法（未实施）：改为用临时表/去掉 CHECK 的副本库模拟，或直接删除该用例并说明"库层已阻止，无需应用层兜底"——需你裁决口径。

### 7.4 缺陷 5：CHECK 违反的异常类型翻译不一致（测试期望缺陷）

```
JdbcResumeRepositoryTest.parseStatusCheckConstraint  L171
expected: DataIntegrityViolationException  but was: UncategorizedSQLException
SQL state [HY000]; error code [3819]; Check constraint 'chk_resumes_parse_status' is violated.
```

约束**确实生效**（非法 `parse_status` 被拒绝，这正是用例想证明的）。问题只在于 Spring 的 `SQLExceptionSubclassTranslator` 把 Connector/J 抛出的通用 `SQLException`（error 3819）归到了 `UncategorizedSQLException`，而非 `DataIntegrityViolationException`。
结论：**约束正确，异常类型映射不符预期**。修法（未实施）：放宽断言到 `DataAccessException`，或注册自定义 `SQLExceptionTranslator` 让 3819 → `DataIntegrityViolationException`（后者是产品级改进，影响所有 CHECK 违反的异常语义）。

---

## 八、另有 14 个 JDBC 用例仍未执行（第二个阻塞点）

16 个 Skipped 的构成：

| 用例类 | 跳过数 | 原因 |
|---|---|---|
| `JdbcClaimRepositoryTest` | 7 | 目标库为 **`jobpilot_test`**（独立测试库），当前不存在 |
| `JdbcJobMatchRepositoryTest` | 7 | 同上 |
| `JobPilotApplicationTests` | 1 | 需 `JOBPILOT_RUN_STARTUP_TEST=true`（本轮未设，属 E.7-A 门控） |
| `AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess` | 1 | 代码内 `assumeTrue(false)`，设计上的 NOT_RUN 占位，与数据库无关 |

两个用例类的连接串：

```java
private static final String URL = System.getenv().getOrDefault("JOBPILOT_TEST_DB_URL",
        "jdbc:mysql://localhost:3306/jobpilot_test?useSSL=false&serverTimezone=UTC");
```

即它们**默认指向一个独立的 `jobpilot_test` 库**（端口 3306），与主库 `jobpilot`（3307）分离。
要执行这 14 个用例，必须先解决"测试库"问题——两种做法：

1. **新建 `jobpilot_test` 库并对它跑一遍 V1–V18**（隔离最干净，但要 `CREATE DATABASE` + 第二次迁移，未获授权）；
2. 设 `JOBPILOT_TEST_DB_URL` 指向 `jobpilot`（省事，但这些用例使用**固定 user_id = 7**等硬编码夹具，会污染主库并互相干扰，且主库已有测试残留，不推荐）。

同时在 985 的统计口径里，这 14 个仍是 "Skipped"，不能算 PASS。

---

## 九、当前数据库现状（测试写入了残留数据）

测试用例按其设计"写入不清理"（集成测试常规做法），因此库已不再是 pristine 状态：

| 表 | 行数 |
|---|---|
| users | 38 |
| resumes | 10 |
| resume_versions | 8 |
| jobs | 8 |
| user_profiles | 7 |
| user_sessions | 6 |
| job_field_provenance | 2 |
| job_matches / claims / claim_evidence / applications / application_versions / generation_claim_refs / approvals / action_logs | 0 |

- **pristine v18 基线未丢失**：`post-v18-migrated` 备份是在测试之前采集的，可随时还原到"0 业务数据"的干净基线。
- 未删除、未清理任何数据（未获授权）。

---

## 十、结论与待裁决

### 10.1 已完成且可信

1. V11 缺陷已修复，**干净库 18/18 迁移一次通过**，`job_matches` 终态与 E.4-B 裁决逐项吻合；
2. 备份双份齐备且**均通过隔离实例还原验证**（DDL 全等）；
3. 32 个此前从未执行过的 JDBC 用例真正跑起来了，28 个通过——这本身就是"迁移可用"的强证据。

### 10.2 未完成（被 5 项失败阻断）

- 47 个 JDBC 用例中 **只有 33 个真正执行**（28 通过 / 5 失败），另 **14 个因缺 `jobpilot_test` 库仍未执行**；
- **真实并发 / 事务回滚专项测试未进行**（`ApprovalConcurrencyReadinessTest`、`ClaimConcurrencySafetyTest` 等本轮跑的是进程内并发，非真实 DB 并发）；
- `app.persistence.mode` **仍为 `memory`**（未改，符合 §5 的禁止项）。

### 10.3 需要你裁决（以下我一项都没做）

| # | 事项 | 说明 |
|---|---|---|
| D-1 | 是否修复 `JdbcSessionRepository.mapLocked`（缺陷 1–3） | 涉及"是否把令牌哈希读入内存"的安全取舍，需你选方案 a 或 b |
| D-2 | 缺陷 4 的处理口径 | 删用例（说明库层已阻止）／改用临时库模拟？ |
| D-3 | 缺陷 5 的处理口径 | 放宽断言／加自定义 `SQLExceptionTranslator`（产品级语义变更）？ |
| D-4 | 是否新建 `jobpilot_test` 库并迁移 V1–V18 | 否则 14 个 JDBC 用例永远 Skipped，不能计入 PASS |
| D-5 | 是否设 `JOBPILOT_RUN_STARTUP_TEST=true` 跑启动门控用例 | E.7-A 遗留的唯一 NOT_RUN |
| D-6 | 上述修复后，是否还原 `post-v18-migrated` 再重跑，以获得"干净库 + 全绿"的结论 | 建议是（当前库有测试残留） |

**在你答复前，我不会修改任何 Java 代码、不会新建数据库、不会执行 repair，也不会清理现有数据。**

---

## 十一、本轮边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 只改 V11，其他迁移不动 | ✅ 仅 V11 修改（SHA-256 `7643f6de...`），其余 mtime 全为原值 |
| 不执行 repair/clean | ✅ 未执行；本次是"销毁重建 + 全量重跑"，未用 repair |
| 失败即停、不自行改 SQL | ✅ 测试失败后立即停止，未改任何代码/SQL |
| 不删除备份 | ✅ 两份备份均在，`pre-v11-recovery` 已复核未损 |
| 不改 persistence / reliable / 前端横幅 | ✅ `application.yml` 仍 `mode: memory`；未动前端 |
| 不 Git commit | ✅ 未提交 |
| 不回显凭据 | ✅ 全程以容器内环境变量展开，凭据仅做哈希比对 |

**唯一超出"只读"的写操作**：修改 V11（已授权）、`DROP DATABASE jobpilot` + 重建（已授权）、运行测试导致用例自行写入业务表（测试固有行为，非我主动写入）。

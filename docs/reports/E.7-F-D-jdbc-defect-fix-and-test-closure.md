# E.7-F-D：真实 JDBC 缺陷修复与测试闭环报告

- 执行时间：2026-11-29 17:48–18:15（CST）
- 授权依据：用户对 D-1（方案 A）、D-2、D-3、D-5 的确认，以及"可创建 jobpilot_test / 可用 post-v18 备份恢复 jobpilot"
- **总体结论：阶段一～四全部 PASS；阶段五四项 PASS、两项 FAIL（真实并发批准），已定位为产品级并发缺陷，未擅自修复**

---

## 〇、五阶段结果总览

| 阶段 | 内容 | 结果 |
|---|---|---|
| 一 | 代码修复 + 备份 + 专项测试 + 离线编译 | **PASS** |
| 二 | 建 `jobpilot_test` + V1–V18 + 14 个原跳过用例 | **PASS**（14/14，二次重跑仍 14/14） |
| 三 | 启动门控 `JOBPILOT_RUN_STARTUP_TEST=true` | **PASS**（1/1，真实执行，未跳过） |
| 四 | 用 post-v18 备份恢复干净主库 | **PASS**（16 表 / 18 迁移 / DDL md5 与基线一致） |
| 五 | 干净基线全量测试 + 真实并发/事务 | **4 PASS / 2 FAIL**（见 §5.2） |

全量测试最终计数：**992 运行 / 989 通过 / 1 Failure / 1 Error / 1 Skipped**。

---

## 一、阶段一：代码修复

改动前全部备份到 `backups/E7-F-D-20261129T095011Z/`，`SHA256SUMS`（BEFORE）与 `AFTER-SHA256SUMS.txt`（AFTER）成对留档。

### 1.1 `JdbcSessionRepository`：`LOCK_COLUMNS` 补齐 `refresh_token_hash`（D-1 方案 A）

| 项 | 内容 |
|---|---|
| 文件 | `server/src/main/java/com/jobpilot/auth/session/JdbcSessionRepository.java` |
| BEFORE | `8fb98951fbe8453a0a888bcac3bdd3e16f2a509643dd81e7fbd567c182db7920` |
| AFTER | `190b54d018d5f48e43c400bebff208dcb0aa906f0b52f61961e2ca4235c6329d` |
| 改法 | 在列清单中 `family_id` 之后插入 `refresh_token_hash`，并补注释说明"该列是 SHA-256 摘要、不是明文令牌" |

### 1.2 列清单与映射字段的完整性核验（程序化，非人眼）

用脚本解析源码比对，结果 **17 = 17，双向零差集**：

```
SELECT 提供 (17): created_at, db_now, device_label, expires_at, family_expires_at, family_id,
                  id, ip_hash, issued_at, last_used_at, refresh_token_hash, revoke_reason,
                  revoked_at, rotated_from_id, token_version, user_agent_hash, user_id
mapLocked 读取 (17): 同上
读取但未提供: 无      提供但未读取: 无      COMPLETE = True
```

### 1.3 补充哈希映射与轮换测试

`JdbcSessionRepositoryTest`（BEFORE `ca313fee…` → AFTER `e74fca92…`）：

- 在既有轮换用例中补断言 `row.refreshTokenHash() == secondHash`（原缺失，正是漏列未被发现的原因之一）；
- 新增 `refreshTokenHash_mapsPerRow`：同 family 两代分别锁读，断言**各自返回自己的哈希**、旧行已撤销 / 新行未撤销、version 0 → 1。

### 1.4 `unknownStatusValue` 改为独立映射测试（D-2）

`JdbcUserRepositoryTest`（BEFORE `45b49793…` → AFTER `67ca33ff…`）：

- 原写法 `UPDATE users SET status='weird'` 会被 V1 的 `chk_users_status` 以 3819 拒绝，根本走不到映射层；
- 改为**用真实 ResultSet 直接驱动 `JdbcUserRepository.mapUser`**：一条 `SELECT CAST(1 AS SIGNED) AS id, … 'weird' AS status, …` 字面量查询，列名与 `SELECT_COLUMNS` 一致，不写入任何数据、不绕过任何约束；
- 为此把 `mapUser` 由 `private` 放宽为**包级可见**（`d8a605ae…`），仅可见性变化，无运行时行为改变，已在 Javadoc 注明理由。

### 1.5 CHECK 约束异常测试改为断言底层 SQL 错误码（D-3）

不新增全局 `SQLExceptionTranslator`（遵 D-3），改为在测试侧断言稳定契约：

`JdbcResumeRepositoryTest`（BEFORE `c57b1fdc…` → AFTER `a06186a0…`）：

```java
DataAccessException ex = assertThrows(DataAccessException.class, () -> jdbc.update(...));
SQLException sql = findSqlException(ex);      // 沿 cause 链查找
assertNotNull(sql);
assertThat(sql.getErrorCode()).isEqualTo(3819);
assertThat(sql.getSQLState()).isEqualTo("HY000");
assertThat(sql.getMessage()).contains("chk_resumes_parse_status");
```

`JdbcClaimRepositoryTest` 中 `statementWithoutConfirmationIsRejected` 同步改造（断言 `chk_evidence_statement_needs_confirmation`）。

### 1.6 阶段一验证

| 项 | 结果 |
|---|---|
| 离线编译 `mvnw -o compile test-compile` | 成功（首次因 AssertJ `assertThat(SQLException)` 重载歧义失败，改 JUnit `assertNotNull` 后通过） |
| 专项测试 `JdbcSessionRepositoryTest + JdbcUserRepositoryTest + JdbcResumeRepositoryTest` | **21/21 PASS，0 失败 0 跳过** |
| 迁移静态核验（Match/E7C/Claim 三个 StaticCheck） | 19/19 PASS（V11 未被改动、V9 仍原始形态） |
| 迁移文件改动 | **零**（V1–V18 的 mtime 全为原值） |

---

## 二、阶段二：独立测试库 `jobpilot_test`

### 2.1 建库与迁移

| 项 | 值 |
|---|---|
| 建库前只读确认 | `jobpilot_test` 不存在（schema 仅 information_schema/jobpilot/mysql/performance_schema/sys） |
| 创建 | `CREATE DATABASE jobpilot_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci`（与主库逐字一致） |
| 授权 | `GRANT ALL ON jobpilot_test.* TO 'jobpilot'@'%'`，应用账号实测可见 |
| 迁移 | 应用以 `DB_NAME=jobpilot_test` 启动 → **Successfully applied 18 migrations，v18，5.083s** |
| 结构核验 | 16 表 / `flyway_schema_history` 18 行 / **failed=0** / 全 InnoDB / 全 `utf8mb4_0900_ai_ci` |
| 与主库 DDL 差异 | 仅 `AUTO_INCREMENT=` 计数器不同（主库有测试残留），**结构零差异** |

### 2.2 两个用例类显式指向 `jobpilot_test`

原写法：`System.getenv().getOrDefault("JOBPILOT_TEST_DB_URL", "jdbc:mysql://localhost:3306/jobpilot_test…")`
——既可能被环境变量指向主库，默认 host/port 也不对（3306 未对外开放）。

改为：

```java
private static final String URL = "jdbc:mysql://" + env("DB_HOST", "127.0.0.1") + ":"
        + env("DB_PORT", "3307")
        + "/jobpilot_test?connectionTimeZone=SERVER&useSSL=false&allowPublicKeyRetrieval=true";
```

**库名硬编码**，不再读取 `JOBPILOT_TEST_DB_URL`、也不读 `DB_NAME`——从代码上排除"连到主库"的可能。
实测：两个类运行后主库 `claims/claim_evidence/job_matches` 均为 **0 行**，确认零写入主库。

### 2.3 14 个用例的执行过程（三轮，如实记录）

| 轮次 | 结果 | 根因 | 处理 |
|---|---|---|---|
| 1 | 14 运行 / 13 Error | 夹具缺失：用例硬编码 user 7/8、job 5/6、resume 1/42、version 11/12，新库无这些父行 → `fk_claims_user` / `fk_matches_job` 外键失败 | 新增幂等夹具脚本 `src/test/resources/db/fixtures/jobpilot_test_seed.sql`（仅 jobpilot_test，`INSERT … ON DUPLICATE KEY UPDATE`），两个类 `@BeforeAll` 加载 |
| 2 | 14 运行 / 7 失败 | ① 多个用例共用同一五列唯一键组合，共享库无清理 → 互相踩 `DuplicateKey`；② `resumeIdIsPersisted` 用"简历 42 + 版本 11"，而 V11 的复合外键要求版本属于该简历（版本 11 属于简历 1）；③ 证据 locator 区间长度与文本长度不一致（`100→111` 对应 13 字符文本；`0→4`/`0→6` 对应 6/8 字符文本）；④ `statementWithoutConfirmation` 仍绑 Spring 包装类型；⑤ `dimScoresJson` 按字节比较，而 MySQL JSON 列会规范化加空格 | ① `@BeforeEach` 清理 user 7/8 的 `job_matches` / `claim_evidence` / `claims`（先断开 evidence 自引用）；② 夹具补 `resume_versions(7,42,13)`，用例改用版本 13；③ locator 改为 `100→113`、`0→6`、`0→8`；④ 改断言 3819；⑤ 改按去空白后比较 |
| 3 | **14/14 PASS，0 跳过** | — | 二次重跑仍 **14/14 PASS**（证明清理逻辑使用例可重复执行） |

> 说明：上述②③④⑤ 都是**用例自身的数据/期望与真实 MySQL 语义不一致**，属于"第一次真跑才暴露"的测试缺陷；数据库结构与约束、业务规则均未改动。

---

## 三、阶段三：启动门控测试

```bash
JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o test -Dtest=JobPilotApplicationTests
```

| 项 | 结果 |
|---|---|
| 执行 | `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`，8.643s |
| 是否真实执行 | **是**（此前该用例为 NOT_RUN/Skipped，本次真正加载 Spring 上下文并连真实库） |
| 变量清理 | 执行后 `unset`，实测 `VAR_AFTER_UNSET=[<empty>]` |
| 主库影响 | 无写入（`contextLoads` 只读 + Flyway 校验已是最新） |

---

## 四、阶段四：用 post-v18 备份恢复干净主库

| 步 | 动作 | 结果 |
|---|---|---|
| 0 | 恢复前先给"失败现场"留档 | 新增 `backups/db/jobpilot-pre-restore-dirty-20261129T100241Z.sql.gz`（10,658 B，SHA-256 `27f9fd5e…`），**未删除任何既有备份** |
| 1 | 复核 post-v18 SHA-256 | `e76f3cb98fb7e5697276b9373de166c741e37704f2df2f7909d3a57f34ea31e4`，`sha256sum -c` OK |
| 2 | `gzip -t` | OK |
| 3 | 恢复 | `DROP DATABASE jobpilot` → `CREATE … utf8mb4/utf8mb4_0900_ai_ci` → 导入 post-v18 dump |
| 4 | 核验 | **16 表**；`flyway_schema_history` **18 行、failed=0、max version 18**；charset/collation 与基线一致 |
| 5 | 行数核验 | 15 张业务表**全部 0 行**，仅 history 18 行 → 确认回到 pristine 基线 |
| 6 | DDL 核验 | 全库 DDL 的 md5 = **`aff1a11d1d34c7422552a3ee3d585cd8`**，与备份时记录的基线值**逐字节一致** |

现有备份（全部保留）：

| 文件 | 用途 |
|---|---|
| `jobpilot-pre-v11-recovery-20261129T092836Z.sql.gz` | V11 事故现场（V1–V10 + 半 V11） |
| `jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` | **干净 v18 基线**（本次恢复源） |
| `jobpilot-pre-restore-dirty-20261129T100241Z.sql.gz` | 恢复前的测试残留现场 |

---

## 五、阶段五：干净基线测试

### 5.1 全量结果

```
mvnw -o clean test    （DB 指向 jobpilot，JOBPILOT_RUN_STARTUP_TEST=true）
Tests run: 992, Failures: 1, Errors: 1, Skipped: 1
BUILD FAILURE
```

| 指标 | 数值 |
|---|---|
| 运行 | 992 |
| 通过 | **989** |
| Failure | 1 |
| Error | 1 |
| Skipped | 1 |

**唯一 Skipped**：`AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess` —— 代码内 `assumeTrue(false)` 的 NOT_RUN 占位（设计如此，与数据库无关），**不计入 PASS**。

与上一轮（E.7-F：985 / 937 通过 / 48 跳过）相比：**跳过从 48 → 1**，真实执行数从 937 → 989。

### 5.2 逐项状态（严格区分 PASS / FAIL / BLOCKED / NOT_RUN）

| # | 项目 | 状态 | 证据 |
|---|---|---|---|
| 1 | 后端全量 `clean test` | **FAIL** | 992/989/1F/1E/1S；失败项即第 3 项的两个用例 |
| 2 | 全部 JDBC 集成测试 | **PASS（除 #3）** | 9 个类共 59 例：57 PASS / 2 FAIL，明细见 §5.3 |
| 3 | 真实两连接并发批准 | **FAIL** | 2 个用例失败：同版本 → `DuplicateKeyException`；不同版本 → **2 条 APPROVED 并存** |
| 4 | 真实并发消费 | **PASS** | `concurrentConsume_onlyOneWins`：成功 1 次、40910 1 次，`consumed_at` 非空 |
| 5 | 过期审批拒绝 | **PASS** | 时钟推进后 `consume` → `APPROVAL_EXPIRED(42209)`，审批仍 APPROVED 且未消费 |
| 6 | 审计写入失败 → 审批回滚 | **PASS** | 注入审计异常后 `approvals` 表 0 行、`action_logs` 0 行；关闭注入后同调用成功写入 1 行 |
| 7 | 行锁等待验证 | **PASS** | 另一连接持有 `applications` 行锁 800ms 期间 `approve` 处于等待（`isDone()==false`），commit 后 20s 内完成且终态 1 条 APPROVED |
| 8 | 启动门控 | **PASS** | 见 §三（1/1，真实执行） |

### 5.3 JDBC 集成测试明细（全部真实数据库）

| 测试类 | 运行 | 结果 |
|---|---|---|
| `JdbcUserRepositoryTest` | 5 | PASS |
| `JdbcUserProfileRepositoryTest` | 6 | PASS |
| `JdbcSessionRepositoryTest` | 6 | PASS |
| `JdbcResumeRepositoryTest` | 10 | PASS |
| `JdbcJobRepositoryTest` | 6 | PASS |
| `JdbcClaimRepositoryTest` | 7 | PASS |
| `JdbcJobMatchRepositoryTest` | 7 | PASS |
| `JdbcAdapterSqlContractTest` | 6 | PASS |
| `ApprovalJdbcConcurrencyIntegrationTest` | 6 | **4 PASS / 2 FAIL** |
| **合计** | **59** | **57 PASS / 2 FAIL** |

---

## 六、两个 FAIL 的根因（产品级并发缺陷，未擅自修复）

### 6.1 现象

| 用例 | 预期 | 实际 |
|---|---|---|
| `concurrentApprove_sameVersion_singleRow`（两连接同时批准同一版本） | 两个请求都返回同一条记录，库中 1 行 | **Error：`DuplicateKeyException: Duplicate entry '901-cover-1' for key 'approvals.uk_approvals_app_type_no'`** |
| `concurrentApprove_differentVersions_atMostOneApproved`（两连接分别批准 v1/v2） | 至多 1 条 APPROVED，另一条 VOIDED | **`expected: 1 but was: 2`** —— 两条 APPROVED 并存 |

### 6.2 机制：行锁生效了，但"锁后的读"仍用旧快照

MySQL 默认隔离级别是 **REPEATABLE READ**。`ApprovalService.approve` 的执行顺序是：

```
① applications.findByIdAndUserId(...)      ← 一致性读：建立事务快照 S0
② approvals.lockApplicationForApproval(...) ← SELECT ... FOR UPDATE：阻塞，直到拿到行锁
③ approvals.findByUserId(userId)            ← 一致性读：仍读 S0！
④ approvals.findApprovedByApplicationAndKind(...) ← 一致性读：仍读 S0！
⑤ approvals.insert(...)
```

- ② 的 `FOR UPDATE` 确实阻塞（第 7 项用例已证明），也读到了最新已提交数据；
- **但 ① 已经把快照 S0 定住了**，③④ 是普通快照读，**不会**看到对方刚提交的审批行；
- 于是：
  - 同版本：③ 看不到对方的 APPROVED → 不触发幂等 → 直接 ⑤ 插入 → 撞唯一键（`DuplicateKeyException`，不是幂等的返回）；
  - 不同版本：④ 看不到对方的 APPROVED → 不执行作废 → 两条 APPROVED 并存。

`E.7-D1` 声称 `lockApplicationForApproval` 构成"跨实例临界区"——**该结论不成立**：它只串行化了执行时序，没有刷新读视图。

### 6.3 影响面（重要）

- 该缺陷**不限于多实例**。`@Transactional` 由代理开启/提交，而 `synchronized (approveLock)` 在方法体内，**JVM 锁在事务提交之前就释放了**，因此单实例下线程 B 仍可能在 A 提交前建立快照，只是窗口更窄、更难复现。
- 当前 `app.persistence.mode=memory`（未改），默认走内存实现，**线上默认路径不受影响**；一旦切换 JDBC 审批，该竞态即生效。
- 内存实现在并发下表现正常（`ApprovalConcurrencyReadinessTest` 6/6 PASS），说明这是**持久化语义缺口**，不是业务规则问题。

### 6.4 建议修法（三种，均未实施，需授权）

| 方案 | 做法 | 评价 |
|---|---|---|
| A | 把 ③④ 改为**锁定读**（`… FOR UPDATE` / `FOR SHARE`） | 改动最小、语义最直接；与既有行锁同源 |
| B | `approve` 事务内设 `SET TRANSACTION ISOLATION LEVEL READ COMMITTED` | 一行式的配置级修复，但改变整个事务的隔离语义，需评估其它读路径 |
| C | 不依赖读判，改用"唯一键 + 捕获 `DuplicateKeyException` 后重读并幂等返回" | 最鲁棒（把正确性压在数据库约束上），但 `approve` 需重构为可重试 |

**我不自行实施**：这属于并发语义的产品决策，且用户在 E.7-F-D 只授权了 D-1/D-2/D-3/D-5 四项具体修复。

---

## 七、附带发现（F-3）：拒绝审计被事务回滚，`approval_reject` 永不落库

`consume` 在"已消费 / 过期 / 内容不匹配 / 被取代"四条拒绝路径上都先 `auditLog.append(ACTION_APPROVAL_REJECT, …)` 再 `throw BusinessException`；而该方法标注 `@Transactional(rollbackFor = Exception.class)`，`BusinessException` 是 `RuntimeException` → **整事务回滚，那条拒绝审计一并被回滚**。

实测：过期用例执行后，`action_logs` 中 `action='approval_reject' AND after_json->>'$.reason'='expired'` 的记录数为 **0**。

影响：`ApprovalAuditRepository` 的注释宣称"审批操作被拒绝（附原因）"要留痕，但 JDBC 实现下**拒绝原因永远查不到**，与"完整留痕"的设计意图冲突（内存实现因为无事务，反而能看到）。

建议（需授权）：把拒绝审计挪到独立事务（`REQUIRES_NEW`），或在抛出前用独立连接写入；也可重新定义"拒绝不落痕"的口径并在文档中明确。

本轮**未修改**该行为，仅在测试中以注释记录、未断言缺陷。

---

## 八、改动清单（含前后哈希）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `JdbcSessionRepository.java` | `8fb98951…` | `190b54d0…` |
| `JdbcUserRepository.java` | `6373c53d…` | `d8a605ae…` |
| `JdbcSessionRepositoryTest.java` | `ca313fee…` | `e74fca92…` |
| `JdbcUserRepositoryTest.java` | `45b49793…` | `67ca33ff…` |
| `JdbcResumeRepositoryTest.java` | `c57b1fdc…` | `a06186a0…` |
| `JdbcClaimRepositoryTest.java` | `da4aae7b…` | `9f474495…` |
| `JdbcJobMatchRepositoryTest.java` | `33456972…` | `96bd451b…` |
| `jobpilot_test_seed.sql`（新增） | — | `e59ada3f…` |
| `ApprovalJdbcConcurrencyIntegrationTest.java`（新增） | — | `a6066ce9…` |

完整值见 `backups/E7-F-D-20261129T095011Z/AFTER-SHA256SUMS.txt`。

**迁移文件零改动**：V1–V18 的 mtime 全部为原值（V11 仍是 E.7-F 阶段修复后的版本，本次未动）。

---

## 九、当前环境状态

| 项 | 状态 |
|---|---|
| `jobpilot`（主库） | 干净基线 + 阶段五测试写入的残留：users 39 / user_sessions 9 / user_profiles 7 / resumes 10 / resume_versions 8 / jobs 9 / job_field_provenance 2 / applications 1 / application_versions 2 / approvals 1 / action_logs 2；`flyway_schema_history` 18 行 |
| `jobpilot_test`（测试库） | 16 表、18 迁移、夹具行 + 测试残留（正常的测试库状态） |
| `app.persistence.mode` | **仍为 `memory`**（未修改） |
| reliable / 前端横幅 | **未修改** |
| Git | **未提交**（`main` 仍无任何 commit） |
| 备份 | 3 份数据库备份 + 1 份代码备份目录，全部保留 |

> 若需要重新回到"零业务数据"的干净基线，用 `jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` 再恢复一次即可（已验证可还原）。

---

## 十、边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 不修改 V1–V18 | ✅ 零改动（mtime 全为原值） |
| 不执行 Flyway repair | ✅ 未执行 |
| 不改变业务规则 | ✅ 未改任何业务判定 / 状态机 / 错误码 |
| 不修改 `persistence=in_memory` | ✅ `application.yml` 仍 `mode: memory` |
| 不修改 `reliable=false` | ✅ 未动 `ApprovalReliabilityHeaderFilter` |
| 不改前端可靠性提示 | ✅ 未动前端 |
| 不提交 Git | ✅ 未提交 |
| 两组测试不连主库 | ✅ 库名硬编码 `jobpilot_test`；实测主库 claims/claim_evidence/job_matches 为 0 |
| 不删除备份 | ✅ 反而新增一份恢复前现场备份 |

---

## 十一、等待人工验收

1. **§6 的并发缺陷**：批准采用方案 A / B / C 中的哪一种？批准后我再实施并重跑。
2. **§7 的拒绝审计回滚（F-3）**：是修（`REQUIRES_NEW` 独立事务），还是明确"拒绝不留痕"？
3. 修复完成后，是否再用 `post-v18` 备份恢复一次，以取得"干净库 + 全绿"的最终结论？
4. 阶段五 6 个用例已固化在 `ApprovalJdbcConcurrencyIntegrationTest`，是否保留为常驻回归（建议保留；它正是本次发现缺陷的抓手）。

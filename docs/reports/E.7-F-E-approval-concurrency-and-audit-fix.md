# E.7-F-E：并发批准缺陷修复与审计事务修复报告

- 执行时间：2026-11-29 18:16–18:33（CST）
- 授权依据：用户批准「并发批准方案 A」「F-3 用 REQUIRES_NEW」「保留并发集成测试为常驻回归」
- **总体结论：两个缺陷均已修复，并在真实 MySQL 上验证通过；数据库已恢复为干净基线**

---

## 一、结论摘要（先回答最后要问的六件事）

| 问题 | 结论 | 证据 |
|---|---|---|
| 并发批准缺陷是否真正修复 | **是** | 方案 A 落地；真实两连接并发批准 9/9 PASS，连续 3 次重跑稳定（§5.2） |
| F-3（拒绝审计被回滚）是否真正修复 | **是** | REQUIRES_NEW 独立事务；"外层回滚但审计存活"用例 PASS（§5.4） |
| 是否通过真实 MySQL 验证 | **是** | 全部用例连 `jobpilot`（3307），无 Mockito 替代并发（§5.1） |
| 数据库是否恢复干净基线 | **是** | 16 表 / 18 迁移 / 0 failed / 15 张业务表 0 行 / DDL md5 `aff1a11d…`（§6） |
| `app.persistence.mode` 是否仍为 memory | **是** | `application.yml` 未改（§7） |
| `reliable` 是否仍为 false | **是** | `ApprovalReliabilityHeaderFilter` 未改（§7） |
| 前端是否保持未修改 | **是** | `ApprovalPanel.vue` / `ApplicationDetailView.vue` mtime 仍为 16:01（§7） |
| Git 是否未提交 | **是** | `main` 分支 0 commits（§7） |

---

## 二、阶段一：基线核验（只读）

| 项 | 结果 |
|---|---|
| Git | 分支 `main`，**0 commits**（HEAD 不存在），工作区全部未跟踪 |
| E.7-F-D 报告 | `docs/reports/E.7-F-D-jdbc-defect-fix-and-test-closure.md` 存在（19,422 B） |
| post-v18 备份 | `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz`，5,367 B，SHA-256 `e76f3cb98fb7e5697276b9373de166c741e37704f2df2f7909d3a57f34ea31e4` |
| 当前库状态（只读） | 16 表 / 18 迁移 / 0 failed；业务表有 E.7-F-D 测试残留（users 39、action_logs 2、approvals 1 …） |
| V1–V18 哈希 | 全部记录（V11 = `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654`，为 E.7-F 阶段修复版） |
| 备份目录 | `backups/E7-F-E-20261129T101802Z/`（新建，未覆盖 E.7-F-D 的 `backups/E7-F-D-20261129T095011Z/`） |

基线一致，未触发停止条件。

---

## 三、修改文件与理由

| # | 文件 | 修改理由 |
|---|---|---|
| 1 | `approval/service/ApprovalService.java` | ① `approve()` 把父记录加锁**提到最前**，并把两处决策读改为当前读；② 5 处拒绝审计改走 `rejectAudit`；③ 新增 6 参构造（注入代理） |
| 2 | `approval/service/ApprovalRejectAuditRecorder.java`（新增） | 承载 `@Transactional(REQUIRES_NEW)` 的独立组件，修复 F-3 |
| 3 | `approval/repository/ApprovalRepository.java` | 新增 2 个"当前读"端口方法（接口无法表达 FOR UPDATE，属最小必要扩展） |
| 4 | `approval/repository/JdbcApprovalRepository.java` | 实现上述 2 个方法（`FOR UPDATE`），新增 2 条 SQL 常量 |
| 5 | `approval/repository/InMemoryApprovalRepository.java` | 实现 2 个方法（无快照语义，等价普通查询，不冒充 DB 锁） |
| 6 | `approval/config/ApprovalConfiguration.java` | 把 `ApprovalRejectAuditRecorder` 注入 `ApprovalService`（拿到的是 Spring 代理） |
| 7 | `test/.../ApprovalJdbcConcurrencyIntegrationTest.java` | 扩展为 9 个用例：加确定性时序、REQUIRES_NEW 传播、拒绝审计失败三组 |

**未修改**：V1–V18、任何 ADR、任何业务规则、任何 yml、前端、`ApprovalReliabilityHeaderFilter`。

### 3.1 BEFORE / AFTER SHA-256

| 文件 | BEFORE | AFTER |
|---|---|---|
| `ApprovalService.java` | `f32511fc6473ece137f85a1efed9927e47f5c3f3a0582965c1cb2e6f3f5a4620` | `35f85b4222520cb1539afc8bf290d27f28306d297ea5b49b7f06434a2ce2f8dd` |
| `ApprovalRejectAuditRecorder.java` | —（新增） | `bcf494ed2017fdd9b0eae551cd6cdc9421a60b50f70ac7559a7b2f604a2c9ef9` |
| `ApprovalRepository.java` | `b5da445deb0710d9e2f0e2feea6531b7cb30db4d5c9d0568839a898035a57fb4` | `36994c1ca78d6e58ad237b25b89f25335f6eccec3809a2784ec42e256acdfe82` |
| `JdbcApprovalRepository.java` | `e691f122b81209815618c319e466f405b64c3f206423d376d47b77bffdf75280` | `6735549c964afa733e7ad64f079a0a657ef4a778c9106e8db939f714820c94b4` |
| `InMemoryApprovalRepository.java` | `c24dd87bc04f45a2fe97bbdba3e00cbf79bfc840789b13705e35f60fed9354e4` | `c48a66edbe1c1e57ed7ff2f9b1b2852fee494123cd454690f27bb8e45c79aa7f` |
| `ApprovalConfiguration.java` | `47a07aaacd0778068dd7ef349bc8fddcc532f6b88bb30492f1bdde1f53b7f5cd` | `68c2a7a5b4483ac73c29e4b5947c2f4ab919d86a8398eaf61b9bd5256278b890` |
| `ApprovalJdbcConcurrencyIntegrationTest.java` | `a6066ce99bf346216df49870247d3056af4c065b8e78bf361474ff6f4f536bd8` | `048307ed6d53161c58d53ebaa5da8c2d53d69453f45f394c161ecdaed5cd6451` |

BEFORE 清单原件：`backups/E7-F-E-20261129T101802Z/SHA256SUMS`。

---

## 四、事务调用链与读取方式（问题定位与修复依据）

### 4.1 改造前：锁后仍是旧快照

```
@Transactional(rollbackFor=Exception.class)  ← 代理开启事务（此时尚无读视图）
  synchronized (approveLock)                  ← 仅单 JVM 有效
    ① applications.findByIdAndUserId          【一致性读】→ 建立读视图 S0 ★
    ② versions.findVersion                    【一致性读】→ 仍用 S0
    ③ approvals.lockApplicationForApproval    【当前读 FOR UPDATE】→ 阻塞，直到对方提交
    ④ approvals.findByUserId                  【一致性读】→ 仍用 S0 ★ 看不到对方刚插入的行
    ⑤ findApprovedByApplicationAndKind        【一致性读】→ 仍用 S0 ★ 漏作废
    ⑥ approvals.insert                        【写】→ 撞 uk_approvals_app_type_no
    ⑦ auditLog.append
事务提交（代理退出时）← 注意：JVM 锁在 ⑥ 之后就释放了，早于提交
```

★ = 旧快照导致的误判。**这就是 E.7-F-D 阶段五两个用例失败的机制**：锁确实生效（阻塞可观测），但锁后的读没有刷新视图。

### 4.2 改造后：先锁、后当前读

```
@Transactional(rollbackFor=Exception.class)
  synchronized (approveLock)
    ① approvals.lockApplicationForApproval    【当前读 FOR UPDATE】→ 最先执行，不建立读视图
    ② applications.findByIdAndUserId          【一致性读】→ 此刻才建立读视图（已含对方提交）
    ③ versions.findVersion                    【一致性读】
    ④ approvals.findByIdentityForUpdate       【当前读 FOR UPDATE】→ 幂等判定，必看最新
    ⑤ findApprovedByApplicationAndKindForUpdate【当前读 FOR UPDATE】→ 作废判定，必看最新
    ⑥ insert / ⑦ audit（不变）
事务提交
```

### 4.3 锁前/锁后读取方式表（改造后）

| 顺序 | 语句 | 读类型 | 是否在取得父记录锁之前 | 是否可能读到旧 RR 快照 | 是否参与决策 |
|---|---|---|---|---|---|
| ① | `SELECT id FROM applications … FOR UPDATE` | 当前读 | 否（它就是锁本身） | 否 | 否（仅串行化） |
| ② | `applications.findByIdAndUserId` | 一致性读 | 否 | **否**（读视图在锁后才建立） | 是（40409） |
| ③ | `versions.findVersion` | 一致性读 | 否 | 否 | 是（40410 + 绑定值） |
| ④ | `approvals … WHERE user,app,version FOR UPDATE` | 当前读 | 否 | **否** | 是（幂等） |
| ⑤ | `approvals … status='approved' FOR UPDATE` | 当前读 | 否 | **否** | 是（作废旧批准） |
| ⑥ | `INSERT INTO approvals` | 写 | 否 | — | — |
| ⑦ | `INSERT INTO action_logs`（approval_request） | 写（同事务） | 否 | — | — |

**所有决策性读取都在同一事务内、且在父记录锁之后**，其中 ④⑤ 为当前读——即使读视图因任何原因变旧，决策数据也不会来自快照。

### 4.4 关键 diff（`ApprovalService.approve`）

```diff
         synchronized (approveLock) {
+            // ① 先取父记录排他锁（E.7-F-E 方案 A）。锁是当前读、不建立读视图；
+            //    把它放到最前面，后续第一次普通读才会在"锁已到手、对方已提交"之后建立新视图。
+            approvals.lockApplicationForApproval(userId, applicationId);
+
+            // ② 锁后的存在性与归属校验（40409 / 40410），行为与改造前一致
             Application application = applications.findByIdAndUserId(applicationId, userId)
                     .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
             ApplicationVersion version = versions.findVersion(userId, application.id(), command.versionId());
-            approvals.lockApplicationForApproval(userId, applicationId);
 
-            // 幂等：同版本已批准 → 返回既有
-            for (Approval existing : approvals.findByUserId(userId)) {
-                if (existing.applicationId() == applicationId
-                        && existing.applicationVersionId() == version.id()
-                        && existing.status() == ApprovalStatus.APPROVED) {
-                    return existing;
-                }
+            // ③ 幂等（当前读）
+            Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(
+                    userId, applicationId, version.id());
+            if (sameVersion.isPresent() && sameVersion.get().status() == ApprovalStatus.APPROVED) {
+                return sameVersion.get();
             }
 
-            for (Approval stale : approvals.findApprovedByApplicationAndKind(
+            // ④ 作废旧批准（当前读）
+            for (Approval stale : approvals.findApprovedByApplicationAndKindForUpdate(
                     userId, applicationId, version.kind().dbValue())) {
```

**未做的事**：没有删除/放宽 `uk_approvals_app_type_no`；没有捕获 `DuplicateKeyException` 后吞掉；没有改隔离级别；没有改任何业务规则（40409/40410/42209/42208/42210/40910 语义全部保持）。

### 4.5 仓储新增（最小必要）

```java
// ApprovalRepository
Optional<Approval> findByIdentityForUpdate(long userId, long applicationId, long versionId);
List<Approval> findApprovedByApplicationAndKindForUpdate(long userId, long applicationId, String kind);

// JdbcApprovalRepository
public static final String FIND_BY_IDENTITY_FOR_UPDATE_SQL =
        "SELECT " + SELECT_COLUMNS + " FROM approvals "
                + "WHERE user_id = ? AND application_id = ? AND application_version_id = ? FOR UPDATE";
public static final String FIND_APPROVED_BY_APP_KIND_FOR_UPDATE_SQL =
        FIND_APPROVED_BY_APP_KIND_SQL + " FOR UPDATE";
```

---

## 五、F-3 修复：拒绝审计的独立事务

### 5.1 传播方式

新增独立组件（**必须经 Spring 代理调用**，`ApprovalService` 通过构造注入拿到代理）：

```java
@Component
public class ApprovalRejectAuditRecorder {
    private final ApprovalAuditRepository auditLog;

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordReject(long userId, long approvalId, String contentHash, String reason) {
        auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_REJECT,
                approvalId, contentHash, reason);
    }
}
```

`ApprovalService.consume` 的 **5 条拒绝路径**全部改为调用它：

| 路径 | reason | 改造前 | 改造后 |
|---|---|---|---|
| 已消费/非 APPROVED | `not_consumable:<status>` | 随外层回滚 | 独立提交 |
| 已过期 | `expired` | 随外层回滚 | 独立提交 |
| 版本/哈希不匹配 | `content_mismatch` | 随外层回滚 | 独立提交 |
| 被更新版本取代 | `superseded_by_newer_version` | 随外层回滚 | 独立提交 |
| 并发消费落败 | `concurrent_consume_lost` | 随外层回滚 | 独立提交 |

**边界遵守**：该类只写 `action_logs`，不触碰 `approvals` / `applications`，因此独立提交不会"错误地提交审批消费或批准状态"。

### 5.2 传播与回滚证据（真实 MySQL）

| 用例 | 证据 |
|---|---|
| 正常拒绝留痕 | `expiredApproval_isRejected_andAudited`：抛 42209 后 `action_logs` 中 `reason='expired'` 的记录数 = **1**（改造前为 0） |
| **外层回滚但审计存活** | `rejectAudit_survivesOuterRollback`：用 `TransactionTemplate` 把"插入 `outer_tx_marker` + 触发拒绝 + `setRollbackOnly()`"包在一个外层事务里 → 结束后 `outer_tx_marker` = **0**（外层真回滚）、`reason='not_consumable:consumed'` = **1**（内层真独立提交） |
| 审计自身失败 | `rejectAuditFailure_propagatesAndKeepsState`：注入 `ACTION_APPROVAL_REJECT` 写入失败 → 抛出 `IllegalStateException("simulated audit write failure: approval_reject")`，**不是** 40910，也不是静默通过；审批仍为 CONSUMED、行数不增、无拒绝审计残留 |

---

## 六、真实并发测试证据（连接 / 事务 / 屏障 / 时序）

### 6.1 连接与事务配置

- 数据源：`jdbc:mysql://127.0.0.1:3307/jobpilot`（真实 MySQL 8.4.13，InnoDB，`REPEATABLE READ` 默认隔离级别）
- 事务：`DataSourceTransactionManager` + `@EnableTransactionManagement` 的最小 Spring 容器，`@Transactional` 真实生效
- **两个 `ApprovalService` 实例**（`serviceA` / `serviceB`）：各自独立的仓储对象与独立的 `approveLock`，**进程内 `synchronized` 不构成保护**，正确性只能来自数据库
- 夹具：`user_id=901`（每个用例前清理该用户的 approvals/versions/applications/jobs/action_logs）

### 6.2 各用例的时序设计

| 用例 | 连接 | 屏障/时序 | 断言 |
|---|---|---|---|
| `concurrentApprove_sameVersion_singleRow` | 2 条（two service instances） | `CountDownLatch(1)` 同时放行 | 两次返回同一个 id；`approved`=1；总行数=1；**无 `DuplicateKeyException`** |
| `concurrentApprove_differentVersions_atMostOneApproved` | 2 条 | `CountDownLatch(1)` 同时放行 | `approved`=1；`voided`=1；总行数=2 |
| `waitingApprove_readsCommittedStateAfterLock` | 2 条（1 条裸 JDBC 持锁 + 1 条 serviceA） | **确定性**：裸连接先 `SELECT … FOR UPDATE` 占锁 → 后到事务必然阻塞 → 占用者在自己事务里插入"先到的批准"并 `commit` → 后到者解除阻塞 | 后到者返回**先到者那条** id；`approved`=1；总行数=1（若锁后读仍是旧快照，这里会 `DuplicateKeyException`） |
| `concurrentConsume_onlyOneWins` | 2 条 | `CountDownLatch(1)` | 成功=1、40910=1；`consumed_at` 非空；`concurrent_consume_lost` 拒绝审计=1 |
| `approve_blocksOnApplicationRowLock` | 2 条（1 条裸 JDBC 持锁） | 持锁 800ms 期间观察 | `future.isDone()==false`；`waitedMs ≥ 700`；commit 后 20s 内完成 |

**不依赖线程启动先后**：`waitingApprove_readsCommittedStateAfterLock` 的顺序完全由行锁决定——占用者先拿锁、后到者必然等待，占用者提交后后到者才能继续。线程谁先 `start` 对结果没有影响。

### 6.3 稳定性

同一测试类连续执行 3 次：

```
run1 EXIT=0  Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
run2 EXIT=0  Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
run3 EXIT=0  Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
```

---

## 七、测试结果（全部真实数据库，Skipped 不计 PASS）

### 7.1 阶段四（修复后专项）

| 测试类 | 运行 | PASS | FAIL | ERROR | SKIPPED | BLOCKED | NOT_RUN |
|---|---|---|---|---|---|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest` | 9 | **9** | 0 | 0 | 0 | 0 | 0 |
| `ApprovalServiceTest` | 17 | 17 | 0 | 0 | 0 | 0 | 0 |
| `ApprovalConcurrencyReadinessTest` | 6 | 6 | 0 | 0 | 0 | 0 | 0 |
| `ApprovalEndpointTest` | 13 | 13 | 0 | 0 | 0 | 0 | 0 |
| `ApplicationApprovalWorkflowTest` | 2 | 2 | 0 | 0 | 0 | 0 | 0 |
| 离线 `clean test-compile` | — | **成功** | — | — | — | — | — |

（`ApprovalJdbcConcurrencyIntegrationTest` 连跑 3 轮均为 9/9。）

### 7.2 阶段六（干净基线上的全量）

```
mvnw -o clean test   （DB=jobpilot@3307，JOBPILOT_RUN_STARTUP_TEST=true）
Tests run: 995, Failures: 0, Errors: 0, Skipped: 1
BUILD SUCCESS
```

| 指标 | 数值 |
|---|---|
| 运行 | 995 |
| **PASS** | **994** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **1** |
| BLOCKED | 0 |
| NOT_RUN | 0（除下述设计占位） |

**唯一 Skipped** = `AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess`：代码内 `assumeTrue(false)` 的 NOT_RUN 占位，**不计入 PASS**。

### 7.3 JDBC 集成测试逐类（阶段六）

| 测试类 | 运行 | 结果 |
|---|---|---|
| `JdbcAdapterSqlContractTest` | 6 | PASS |
| `JdbcUserRepositoryTest` | 5 | PASS |
| `JdbcUserProfileRepositoryTest` | 6 | PASS |
| `JdbcSessionRepositoryTest` | 6 | PASS |
| `JdbcResumeRepositoryTest` | 10 | PASS |
| `JdbcJobRepositoryTest` | 6 | PASS |
| `JdbcClaimRepositoryTest` | 7 | PASS |
| `JdbcJobMatchRepositoryTest` | 7 | PASS |
| `ApprovalJdbcConcurrencyIntegrationTest` | 9 | PASS |
| `JobPilotApplicationTests`（启动门控） | 1 | PASS |
| **合计** | **63** | **63 PASS** |

### 7.4 与上一轮的对比

| 指标 | E.7-F-D 阶段五 | E.7-F-E 阶段六 |
|---|---|---|
| 运行 | 992 | 995 |
| 通过 | 989 | **994** |
| Failure / Error | 1 / 1 | **0 / 0** |
| Skipped | 1 | 1 |
| 构建 | FAILURE | **SUCCESS** |

---

## 八、数据库恢复（阶段五 + 阶段七，共两次）

### 8.1 第一次恢复（阶段五，测试前）

| 步 | 结果 |
|---|---|
| post-v18 SHA-256 复核 | `e76f3cb9…e31e4`，`sha256sum -c` OK |
| `gzip -t` | OK |
| 来源/目标确认 | 源 = post-v18 dump（jobpilot）；目标 = `jobpilot`（**非 `jobpilot_test`**） |
| 保护备份 | `backups/db/jobpilot-pre-e7fe-restore-20261129T102755Z.sql.gz`，11,819 B，SHA-256 `8adfe43b…` |
| 恢复后核验 | 16 表 / 18 迁移 / 0 failed / 业务表全 0 / DDL md5 `aff1a11d1d34c7422552a3ee3d585cd8`（= 基线） |

### 8.2 阶段六测试写入范围（未误报为干净）

| 表 | 行数 |
|---|---|
| users | 39 |
| user_sessions | 9 |
| user_profiles | 7 |
| resumes | 10 |
| resume_versions | 8 |
| jobs | 9 |
| job_field_provenance | 2 |
| action_logs | 2 |
| applications | 1 |
| application_versions | 2 |
| approvals | 1 |
| job_matches / claims / claim_evidence / generation_claim_refs | 0 |
| flyway_schema_history | 18 |

（这些是 JDBC 集成测试按"写入不清理"惯例留下的残留，**不是**干净基线。）

### 8.3 第二次恢复（阶段七，最终）

| 步 | 结果 |
|---|---|
| post-v18 SHA-256 + `gzip -t` | OK |
| 保护备份 | `backups/db/jobpilot-pre-final-restore-20261129T103032Z.sql.gz`，SHA-256 `51fe1c81…` |
| 恢复 | `DROP DATABASE jobpilot` → 重建（utf8mb4/utf8mb4_0900_ai_ci）→ 导入 post-v18 |
| 表数 | **16** |
| Flyway | **18 行 / failed=0 / max version=18** |
| 业务行数合计 | **0** |
| DDL md5 | **`aff1a11d1d34c7422552a3ee3d585cd8`** = 基线 |
| `jobpilot_test` | 未被触碰（仍在，独立存在） |

数据库备份清单（全部保留，未删除任何一份）：

| 文件 | 用途 | SHA-256（前 8 位） |
|---|---|---|
| `jobpilot-pre-v11-recovery-20261129T092836Z.sql.gz` | V11 事故现场 | `16629f5f` |
| `jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` | 干净 v18 基线（恢复源） | `e76f3cb9` |
| `jobpilot-pre-restore-dirty-20261129T100241Z.sql.gz` | E.7-F-D 测试残留 | `27f9fd5e` |
| `jobpilot-pre-e7fe-restore-20261129T102755Z.sql.gz` | 本轮阶段五前状态 | `8adfe43b` |
| `jobpilot-pre-final-restore-20261129T103032Z.sql.gz` | 本轮阶段六测试后状态 | `51fe1c81` |

---

## 九、Flyway V1–V18 零改动证据

| 检查 | 结果 |
|---|---|
| 迁移目录 mtime | V1–V10、V12–V18 全为历史时间；V11 为 `2026-11-29 17:34`（**E.7-F 阶段**修复 DROP INDEX 的产物，本阶段未触碰） |
| V1 哈希 | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502`（与阶段一记录一致） |
| V18 哈希 | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd`（与阶段一一致） |
| 本阶段是否新增迁移 | **否**（`db/migration` 目录无新增文件） |
| 是否执行 `flyway repair` | **否** |
| `flyway_schema_history` | 恢复后 18 行全部 success=1，checksum 未变 |

---

## 十、Git 与配置状态

| 项 | 状态 |
|---|---|
| 分支 / 提交 | `main`，**0 commits**（`git rev-list --count HEAD` = 0） |
| 是否提交 | **未提交**（本阶段未执行任何 `git add/commit`） |
| `app.persistence.mode` | **`memory`**（`application.yml` 未修改） |
| `reliable` | **`false`**（`ApprovalReliabilityHeaderFilter` 未修改：`PERSISTENCE_IN_MEMORY="in_memory"`、`RELIABLE_FALSE="false"`） |
| 前端 | **未修改**（`ApprovalPanel.vue`、`ApplicationDetailView.vue` mtime 仍为 `2026-11-29 16:01`） |

---

## 十一、未解决的问题与限制（如实声明）

1. **重新批准"曾被作废的版本"会撞唯一键（未验证，静态推断）**
   `uk_approvals_app_type_no (application_id, content_type, version_no)` 是唯一键，而幂等分支只对 `status=APPROVED` 生效。因此"v1 先被批准、后被 v2 取代为 VOIDED，用户再次批准 v1"会走到 `INSERT` 并撞唯一键。这是 E.7-F-D 之前就存在的语义缺口，**不在本轮授权范围**，未修改、未加用例验证（避免扩大改动面）。建议后续单独裁决：是允许"复活"旧版本（则需要状态机 + 唯一键调整），还是明确返回 40910 提示"该版本已被取代"。

2. **单 JVM `synchronized` 仍保留**
   它在多实例下无效、现在也非必需（数据库层已能自洽），但它把单实例的并发压成串行，属于性能而非正确性问题。删除它属行为变更，未做。

3. **`applications` 行锁的粒度与吞吐**
   同一 `(user, application)` 的批准被完全串行化；这是正确性所需，但高并发下同一申请会成为瓶颈。当前规模（单用户逐份申请）可接受。

4. **REQUIRES_NEW 的额外连接开销**
   每条拒绝审计会额外占用一条连接（外层被挂起）。拒绝是低频路径，可接受；若未来拒绝量级上升需评估连接池大小。

5. **`REQUIRES_NEW` 的适用范围**
   只覆盖"拒绝"审计。批准/作废/消费成功的审计仍与业务同事务——这是刻意的：那些审计与业务结果同生共死才是对的。

6. **本次未验证隔离级别依赖的极端场景**
   例如 `innodb_lock_wait_timeout` 到期的表现、主从延迟下的读一致性，均不在本轮范围。

---

## 十二、边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 修改 V1–V18 | ✅ 零改动 |
| 修改 Accepted ADR / 冻结 DDL / 业务规则 | ✅ 未改 |
| 修改 `app.persistence.mode=memory` | ✅ 未改 |
| 修改 `persistence=in_memory` / `reliable=false` | ✅ 未改 |
| 修改前端可靠性提示 | ✅ 未改 |
| 用户审批与实际投递分离 | ✅ 消费仍只翻转状态、不触发任何投递 |
| `flyway repair` / 新增迁移 | ✅ 均未执行 |
| 为绕过测试修改业务约束 | ✅ 未删除/放宽任何唯一键或 CHECK |
| Mockito 或单线程模拟冒充并发 | ✅ 并发用例全部为两条真实连接 + 真事务 |
| 把 Skipped 计入 PASS | ✅ 唯一 Skipped 明确排除 |
| 自动提交 Git | ✅ 未提交 |
| 删除现有备份 | ✅ 反而新增 2 份保护备份 |
| 擅自更改数据库连接目标 | ✅ 只对 `jobpilot`，`jobpilot_test` 未动 |
| 失败后扩大修复范围 | ✅ 未出现失败后扩范围的情况；第 11.1 条的缺口只是记录，未动手 |

---

## 十三、完成报告后停止

本轮已完成：并发批准缺陷修复（方案 A）、F-3 拒绝审计独立事务修复、真实 MySQL 全量验证（995/994 通过、0 失败）、数据库两次恢复（最终为干净基线）。

**未开始**任何后续阶段，**未改变**可靠性状态（`memory` / `reliable=false`），**未提交** Git。等待人工验收。

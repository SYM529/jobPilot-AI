# E.19-B2-S1-R-D：MySQL 3308 目标类及全量回归验证

- 阶段：E.19-B2-S1-R-D
- 性质：真实数据库集成回归验证（只运行既有测试，不修改代码）
- 上游：E.19-B2-S1-R（中断等待与 cleanup 保护修复，报告哈希 `73f75d2b…` 对应测试文件）
- 执行时间：2026-12-03 20:19–20:21（GMT+8）
- 结论：**PASS**（目标类 18/18、全量 76/76，0 FAIL / 0 ERROR / 0 SKIPPED；本阶段未修改任何代码）

---

## A. 运行环境

| 项 | 实测值 |
|---|---|
| 容器名 | `/jobpilot-mysql-test` |
| 容器 ID | `865b102e591650af77fb6db9ee95a4007d08c3255f7eaa04cd7805f8daadbe02` |
| Compose project / service | `jobpilot-test` / `mysql-test` |
| 镜像 | `mysql:8.4.13` |
| 宿主端口映射 | `3308 → 3306/tcp`（HostIp 0.0.0.0 与 :: 各一条） |
| 数据卷 / 网络 | `jobpilot-mysql-test-data` / `jobpilot-test-net` |
| 容器健康 | `healthy`，`RestartCount=0`，`StartedAt=2026-12-03T10:08:29Z`（测试前后未变） |
| MySQL 版本 | `8.4.13` |
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（与 E.19-B1 一致） |
| `@@hostname` | `865b102e5916`（= 容器 ID 前 12 位） |
| Flyway | 18 条记录，`success=1` 共 18，`max(version)=18` |
| 表数量 | 16 |
| 引擎 / 排序规则 | `InnoDB` / `utf8mb4_0900_ai_ci`（全库唯一组合） |

连接严格使用 `127.0.0.1:3308`，账号 `jobpilot_test`（非 root），凭据来自仓库外
`C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test`。本阶段全程未连接 3306/3307，
未启动/停止/重建任何容器，未操作默认 `jobpilot` Compose 项目（其 4 个容器在执行前后均为
`Up 3 hours (healthy)`，未受干扰）。

---

## B. 代码身份

| 项 | 值 |
|---|---|
| 测试文件 | `server/src/test/java/com/jobpilot/approval/service/ApprovalJdbcConcurrencyIntegrationTest.java` |
| SHA-256 | `73f75d2b8fd6b164470987649d0ba2798935ac3c1f820b22a749104c2f272577` |
| 行数 | 1240 |
| 哈希前缀校验 | `73f75d2b` —— **与任务书要求一致** |
| 测试后哈希 | `73f75d2b8fd6b164…`（未变，本阶段未修改代码） |

S-1-R 实现存在性（`grep -c`）：

| 符号 | 命中 |
|---|---|
| `awaitAllCore` | 3 |
| `awaitResults` | 2 |
| `closePool` | 10 |
| `UNSAFE_CLEANUP` | 3 |
| `unsafeCleanupReason` | 3 |
| `pool.terminationBudgetSeconds` | 1 |

生产代码未改动：`find server/src/main -newermt "2026-12-03 20:19"` 返回空；`server/src/main`
最近 mtime 仍为 `2026-11-30 22:07`。

Git：根 `E:/WorkBuddy/JobPilot AI/jobpilot`，分支 `main`，**0 commits**，未跟踪 593 项
（折叠口径 11 项）。**注意**：本仓库 0 commits，全部文件均为 `??` 未跟踪状态，因此
`git status` 无法用来判断"生产代码是否被改动"，本报告以 mtime 作为依据。

---

## C. 目标类结果（`ApprovalJdbcConcurrencyIntegrationTest`）

命令（在 `server/` 下执行，环境变量从仓库外凭据文件注入）：

```
DB_HOST=127.0.0.1 DB_PORT=3308 TEST_DB_PORT=3308 DB_NAME=jobpilot_test \
DB_USER=<jobpilot_test> DB_PASSWORD=<已脱敏> \
TEST_DB_SERVER_UUID=48ec1b92-ef01-11f1-9a32-562d3f6e4e06 TEST_DB_HOSTNAME=865b102e5916 \
JOBPILOT_RUN_STARTUP_TEST=<unset> \
./mvnw -Dtest='ApprovalJdbcConcurrencyIntegrationTest' -DfailIfNoTests=false test
```

| 项 | 值 |
|---|---|
| Maven 退出码 | **0** |
| BUILD | **SUCCESS** |
| Surefire 统计 | `tests=18 failures=0 errors=0 skipped=0` |
| 测试耗时（Surefire） | 12.148 s |
| Maven 总耗时 | 15.532 s（`Finished at 2026-12-03T20:20:20+08:00`） |
| 墙钟耗时 | 24 s |
| 控制台日志 | `/tmp/e19s1rd_class.log`（1985 B） |
| Surefire 报告 | `server/target/surefire-reports/TEST-com.jobpilot.approval.service.ApprovalJdbcConcurrencyIntegrationTest.xml`（32301 B） |

逐方法结果（18/18）：

| # | 方法 | 状态 | 耗时 |
|---|---|---|---|
| 1 | `reapproveSupersededVersionRejected` | PASS | 0.777 s |
| 2 | `auditFailure_rollsBackApproval` | PASS | 0.486 s |
| 3 | `concurrentApprove_sameVersion_singleRow` | PASS | 0.404 s |
| 4 | `reapproveConsumedVersionRejected` | PASS | 0.532 s |
| 5 | `approveStaleVersion_rejected` | PASS | 0.413 s |
| 6 | `approve_blocksOnApplicationRowLock` | PASS | 1.127 s |
| 7 | `concurrentReapproveVoided_bothRejected` | PASS | 0.523 s |
| 8 | `reapprovalRejectedAudit_survivesOuterRollback` | PASS | 0.543 s |
| 9 | `consumeWaitsForConcurrentVersionInsert_thenRejects` | PASS | 1.095 s |
| 10 | `reapproveApproved_isIdempotent` | PASS | 0.381 s |
| 11 | `waitingApprove_readsCommittedStateAfterLock` | PASS | 0.905 s |
| 12 | `concurrentApprove_differentVersions_atMostOneApproved` | PASS | 0.436 s |
| 13 | `approveWaitsForConcurrentVersionInsert_thenRejects` | PASS | 0.989 s |
| 14 | `concurrentConsume_onlyOneWins` | PASS | 0.475 s |
| 15 | `rejectAudit_survivesOuterRollback` | PASS | 0.519 s |
| 16 | `expiredApproval_isRejected_andAudited` | PASS | 0.435 s |
| 17 | `reapproveVoidedVersionRejected` | PASS | 0.476 s |
| 18 | `rejectAuditFailure_propagatesAndKeepsState` | PASS | 0.476 s |

日志关键词扫描（目标类）：

| 关键词 | 命中 |
|---|---|
| `fk_action_logs_user` | **0** |
| `Cannot delete or update a parent row` | **0** |
| `线程池在限定时间内未终止` | **0** |
| `UNSAFE` | **0** |
| `TestAbortedException` | **0** |
| `BLOCKED` | **0** |

判定：**18/18 PASS，0 FAIL，0 ERROR，0 SKIPPED**。满足阶段二全部继续条件。
判定不依赖 `BUILD SUCCESS`——上述逐方法状态直接取自 Surefire XML 的 `<testcase>` 节点
（无 `<failure>` / `<error>` / `<skipped>` 子节点）。

---

## D. 全量结果（76 例）

命令：

```
./mvnw -Dtest='JdbcUserRepositoryTest,JdbcUserProfileRepositoryTest,JdbcResumeRepositoryTest,\
JdbcJobRepositoryTest,JdbcJobMatchRepositoryTest,JdbcClaimRepositoryTest,JdbcSessionRepositoryTest,\
VersionLimitJdbcIntegrationTest,MaterialGenerationJdbcIntegrationTest,ApprovalJdbcConcurrencyIntegrationTest' \
-DfailIfNoTests=false test
```

| 项 | 值 |
|---|---|
| Maven 退出码 | **0** |
| BUILD | **SUCCESS** |
| Surefire 合计 | `tests=76 failures=0 errors=0 skipped=0` |
| Maven 总耗时 | 31.332 s（`Finished at 2026-12-03T20:21:15+08:00`） |
| 墙钟耗时 | 40 s |
| 控制台日志 | `/tmp/e19s1rd_full.log`（3942 B） |
| Surefire 报告 | `server/target/surefire-reports/TEST-com.jobpilot*.xml`，共 **10** 个文件 |

分类统计：

| 测试类 | tests | PASS | FAIL | ERROR | SKIPPED | 耗时 |
|---|---|---|---|---|---|---|
| `JdbcUserRepositoryTest` | 5 | 5 | 0 | 0 | 0 | 0.377 s |
| `JdbcUserProfileRepositoryTest` | 6 | 6 | 0 | 0 | 0 | 0.828 s |
| `JdbcResumeRepositoryTest` | 10 | 10 | 0 | 0 | 0 | 2.781 s |
| `JdbcJobRepositoryTest` | 6 | 6 | 0 | 0 | 0 | 2.029 s |
| `JdbcJobMatchRepositoryTest` | 7 | 7 | 0 | 0 | 0 | 0.695 s |
| `JdbcClaimRepositoryTest` | 8 | 8 | 0 | 0 | 0 | 1.303 s |
| `JdbcSessionRepositoryTest` | 6 | 6 | 0 | 0 | 0 | 0.816 s |
| `VersionLimitJdbcIntegrationTest` | 3 | 3 | 0 | 0 | 0 | 6.839 s |
| `MaterialGenerationJdbcIntegrationTest` | 7 | 7 | 0 | 0 | 0 | 2.276 s |
| `ApprovalJdbcConcurrencyIntegrationTest` | 18 | 18 | 0 | 0 | 0 | 9.843 s |
| **合计** | **76** | **76** | **0** | **0** | **0** | — |

日志关键词扫描（全量）：`fk_action_logs_user` = 0、`Cannot delete or update a parent row` = 0、
`线程池在限定时间内未终止` = 0、`UNSAFE` = 0、`TestAbortedException` = 0、`BUILD FAILURE` = 0。

恒等式校验：`PASS + FAIL + ERROR + SKIPPED = 76 + 0 + 0 + 0 = 76 = 实际执行总数`。

**范围说明**：本次 76 例仅为上述 10 个 JDBC 集成测试类。以下两项**不在**本次统计内，单列：

| 项 | 状态 |
|---|---|
| `JobPilotApplicationTests`（启动测试，需 `JOBPILOT_RUN_STARTUP_TEST=true`） | **NOT_RUN**（本阶段未开启该门控） |
| 原 MockMvc 硬跳过用例 | **NOT_RUN**（未在本阶段执行范围内） |

---

## E. 线程生命周期专项核验

| 核验项 | 结论 | 依据 |
|---|---|---|
| 所有已提交 Future 都有等待路径 | **PASS** | 静态核对：12 处 `pool.submit` 全部有对应等待（见下表） |
| 正常关闭路径确认终止 | **PASS** | `closePool` 仅在 `awaitTermination` 返回 true（或二次等待返回 true）时正常返回；18 次调用全部正常返回、无 `AssertionError`、JVM 退出码 0 |
| 超时强制关闭路径确认终止 | **NOT_RUN** | 本次集成运行未触发阶段一超时；该路径仅在 E.19-B2-S1-R 的反射验证器中验证过 |
| 中断路径 | **NOT_RUN** | 无任何用例中断测试线程；该路径仅在 S-1-R 反射验证器（含中断风暴场景）验证过 |
| 静态 unsafe 标记是否触发 | **NOT_RUN（未触发，符合预期）** | 日志 `UNSAFE` / `TestAbortedException` / `BLOCKED` 命中均为 0 |
| 后续 cleanup 保护是否有效 | **NOT_RUN（未触发）** | 因未进入不安全状态，两道闸均未被激活；其语义正确性由 S-1-R §验证 覆盖 |
| 是否出现遗留线程 | **PASS（无证据表明存在）** | 无"线程池在限定时间内未终止"断言；Maven 进程正常退出、BUILD SUCCESS |
| 是否出现 `fk_action_logs_user` | **PASS（未出现）** | 两轮日志命中均为 0 |

Future 等待路径逐一核对：

| submit 位置 | Future 变量 | 等待方式 |
|---|---|---|
| L369 / L373 | `a` / `b` | `awaitResults(...)`（双 Future 全量等待） |
| L405 / L421 | `a` / `b` | `awaitAll(...)` |
| L478 | `waiting` | `waiting.get(20, TimeUnit.SECONDS)`（L510） |
| L542 / L543 | 列表 | `awaitAll(...)` |
| L713 | `future` | `future.get(20, TimeUnit.SECONDS)`（L728） |
| L845 / L846 | 列表 | `awaitAll(...)` |
| L962 | `waiting` | `waiting.get(20, TimeUnit.SECONDS)`（L973，包在 `assertThatThrownBy` 内） |
| L1003 | `waiting` | `waiting.get(20, TimeUnit.SECONDS)`（L1015，同上） |

各方法的 `finally` 均调用 `closePool(pool)`（8 处）。即使单 Future 的 `get()` 抛错，
`finally` 仍会执行带 `awaitTermination` 的关闭——这正是 S-1 修复的核心保证。

> 说明：`Thread.sleep` 在本文件共 4 处（L483、L798、L845 附近及另一处），**均为 S-1 修改前
> 既有的同步手段**，S-1 与 S-1-R 均未新增；`closePool` 内部不含任何 `sleep`。

---

## F. 数据库前后对比

| 指标 | 测试前 | 测试后 | 判定 |
|---|---|---|---|
| `@@server_uuid` | `48ec1b92-…6e4e06` | `48ec1b92-…6e4e06` | 未变 |
| 容器 ID | `865b102e5916…` | `865b102e5916…` | 未变 |
| `RestartCount` / `StartedAt` | 0 / `10:08:29Z` | 0 / `10:08:29Z` | 未变 |
| MySQL 版本 | 8.4.13 | 8.4.13 | 未变 |
| Flyway | 18 / success 18 / max v18 | 18 / success 18 / max v18 | 未变 |
| 表数量 | 16 | 16 | 未变 |
| 引擎 / 排序规则 | InnoDB / utf8mb4_0900_ai_ci | InnoDB / utf8mb4_0900_ai_ci | 未变 |
| `users` | 160 | 198 | **+38**（见下释因） |
| `approvals` | 1 | 1 | 数量不变，行 ID 变化（见下） |
| `action_logs` | 3 | 3 | 未变（901 的 2 行 ID 402/403 → 406/407） |
| `applications` / `application_versions` | 2 / 52 | 2 / 52 | 未变 |
| `claims` / `claim_evidence` | 4 / 2 | 4 / 2 | 未变 |
| `e10b-*` 残留用户 | 951, 952, 998, 999 | 951, 952, 998, 999 | **完整保留** |
| `approval#35` | 不存在 | 不存在 | 保持不存在（未恢复、未补造） |

**approvals 行变化**：测试前为 `#149`（user 901 / version 902 / `consumed`），测试后为
`#185`（同 user、同 version、同状态）。原因是该类的 `@BeforeEach cleanup()` 固定执行
`DELETE FROM approvals WHERE user_id = 901` 后重建种子行——**属任务书 §二 明确允许的已知测试副作用**
（原文："测试自身既有 cleanup 可能替换 `approval#149`"）。除此之外无任何 approvals 变动。

**`users` +38 的解释**：`JdbcUserRepositoryTest`（5 例）与 `JdbcUserProfileRepositoryTest`（6 例）
使用 UUID 后缀邮箱（`c2b-it-…@example.com`、`d2-it-prof-…@example.com`）建用户，
**这两个类没有 `@AfterEach` / `@AfterAll` / 任何 `DELETE` 语句**（已 grep 确认），因此每轮
留下约 38 行用户记录。这与上一轮全量运行的现象一致（当时 46 → 84，同为 +38）。
属**既有测试清理习惯**，非本次改动引入，也非产品缺陷；本阶段未做任何手工清理。

**未发现无法解释的额外变化**：除上述两项（approvals 行 ID、users 残留累积）外，
所有表行数、结构、权限均未变动。本阶段未执行任何 DELETE / UPDATE / INSERT / 恢复备份。

---

## G. 结论

| 项 | 状态 |
|---|---|
| 阶段一 只读基线（代码身份、实例身份、结构、端口、UUID） | **PASS** |
| 阶段二 目标类 18 例 | **PASS**（18/18，0/0/0） |
| 阶段三 全量 76 例 | **PASS**（76/76，0/0/0） |
| 阶段四 数据库只读事后核验 | **PASS**（UUID/容器/迁移/表/字符集未变，残留现场保留） |
| 超时强制关闭路径（真实库触发） | **NOT_RUN** |
| 中断路径（真实库触发） | **NOT_RUN** |
| 静态 unsafe 标记触发 | **NOT_RUN**（未触发，符合预期） |
| cleanup 保护真实激活 | **NOT_RUN**（未触发） |
| 启动测试 `JobPilotApplicationTests` | **NOT_RUN** |
| MockMvc 原 SKIPPED 用例 | **NOT_RUN** |
| R-4 残留清理 | **NOT_RUN**（DEFERRED，按授权不执行） |
| E.19-B3 | **NOT_RUN**（未启动） |

`SKIPPED` / `BLOCKED` / `NOT_RUN` 均未计入 PASS。

**总体判定：PASS** —— S-1-R 修复在真实 MySQL 8.4.13 上未引入任何回归，
目标类与全量 JDBC 套件均为 100% 通过，且无 FK 清理错误、无线程池未终止迹象。

### 本阶段无法证明的事（必须保留的限定）

1. **"未触发"不等于"已验证"**：超时路径、中断路径、unsafe 封锁三者在本次真实库运行中
   一次都没被激活。它们的正确性证据仍只来自 S-1-R 的反射级验证器（15 条断言），
   未经 JUnit + 真实 MySQL 联合检验。
2. **无失败用例即无法验证 cleanup 保护的实际拦截效果**：保护的触发条件是"线程池未终止"，
   而这恰恰是失败场景。要真正看到它拦截，需要一个受控失败的用例——本阶段未构造（也不应构造）。
3. **`users` 累积增长未治理**：每轮全量 +38 行，长期会让测试库膨胀。这属于测试清理习惯问题，
   需要单独裁决是否治理。

---

## H. 审计信息

### H.1 执行命令与退出码

| # | 命令（凭据已脱敏） | 退出码 | 耗时 |
|---|---|---|---|
| 1 | `git rev-parse --show-toplevel` / `branch` / `rev-list --count --all` / `status --porcelain -uall` | 0 | <1 s |
| 2 | `sha256sum ApprovalJdbcConcurrencyIntegrationTest.java` | 0 | <1 s |
| 3 | `find server/src/main -newermt "2026-12-03 20:19" -type f` | 0 | <1 s（输出为空） |
| 4 | `docker inspect jobpilot-mysql-test --format …` | 0 | <1 s |
| 5 | `mysql -h 127.0.0.1 -P 3308 -u jobpilot_test -D jobpilot_test -e "SELECT …"`（只读） | 0 | 每次 <1 s |
| 6 | `./mvnw -Dtest='ApprovalJdbcConcurrencyIntegrationTest' -DfailIfNoTests=false test` | **0** | 24 s（Maven 15.532 s） |
| 7 | `./mvnw -Dtest='<10 个 JDBC 类>' -DfailIfNoTests=false test` | **0** | 40 s（Maven 31.332 s） |
| 8 | 测试后只读 SQL 与 `docker inspect` / `docker ps` | 0 | <1 s |

日志文件：`/tmp/e19s1rd_class.log`（1985 B）、`/tmp/e19s1rd_full.log`（3942 B）。

### H.2 关键日志

```
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 12.15 s
       -- in com.jobpilot.approval.service.ApprovalJdbcConcurrencyIntegrationTest
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  15.532 s
[INFO] Finished at: 2026-12-03T20:20:20+08:00
```

```
[INFO] Tests run: 76, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  31.332 s
[INFO] Finished at: 2026-12-03T20:21:15+08:00
```

### H.3 修改文件清单

| 文件 | 变更 |
|---|---|
| `docs/reports/E.19-B2-S1-R-D-jdbc-regression.md` | **新增**（本报告） |
| `docs/reports/E.19-B2-S1-R-D-jdbc-regression.md.sha256` | **新增**（校验值旁文件） |

除上述两份新增外，**未修改任何文件**：无生产代码、无测试代码、无迁移、无 compose、
无 `.env*`、无 ADR。本阶段未触碰 `ApprovalJdbcConcurrencyIntegrationTest`
（哈希前后同为 `73f75d2b8fd6b164…`）。

### H.4 文件 SHA-256

| 文件 | SHA-256 |
|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest.java` | `73f75d2b8fd6b164470987649d0ba2798935ac3c1f820b22a749104c2f272577` |
| 本报告 | 见同名 `.sha256` 旁文件（正文内嵌自身哈希会自相矛盾） |

### H.5 备份

本阶段未修改既有文件，因此未产生新的备份目录。S-1-R 的备份仍保留于
`backups/E19-B2-S1R-<timestamp>/`（含 BEFORE 哈希清单），本阶段未改动、未覆盖。

---

## I. 未执行事项

- R-4 残留清理（`e10b-*`、901 审批记录）——DEFERRED，按授权不执行
- 恢复或补造 `approval#35`——禁止，未执行
- 任何 DELETE / UPDATE / INSERT / 恢复备份——未执行
- Flyway migrate/repair/clean、建库、清库——未执行
- `JOBPILOT_RUN_STARTUP_TEST`——保持 unset，未开启
- 启动/停止/重建容器、操作默认 `jobpilot` 项目——未执行
- 连接 3306 / 3307——未执行
- E.19-B3——未启动
- Git commit / push——未执行（仍 0 commits）

## J. 残余风险

1. **未触发路径的证据强度不足**（见 §G 限定 1）：超时/中断/unsafe 三项只有反射级证据。
2. **`closePool` 预算为硬编码 10 s×2（默认 20 s）**：当前最慢用例 1.127 s，余量充足，
   但若未来用例显著变慢可能误触发失败。
3. **测试库用户表持续膨胀**（每轮 +38），需单独裁决。
4. **`USER=901` 静态共享 + 全局 cleanup** 的结构性风险仍在（S-1 只降低未根除）。

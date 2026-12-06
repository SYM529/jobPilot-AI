# E.19-B2-R1/R2/R3 测试修复与并发诊断报告

- 阶段：E.19-B2-R1/R2/R3
- 执行时间：2026-12-03 19:38–19:45（CST）
- 目标实例：`127.0.0.1:3308` / `jobpilot_test` / 容器 `jobpilot-mysql-test`（UUID `48ec1b92-…`）
- 报告：`docs/reports/E.19-B2-R1-R2-R3-test-fixes-and-concurrency-diagnosis.md`

> 凭据零暴露：全文无明文口令；`MYSQL_PWD` / 进程环境变量传递，未进 argv、日志或报告。

---

## 0. 结论汇总

| 项 | 结论 |
|---|---|
| **R-1** 并发审批版本输入 | **PASS** — V1→V2，单方法通过，断言未改 |
| **R-2** 并发消费审计理由断言 | **PASS** — 单方法通过；断言由"单值"改为"两值闭合校验"，且**新增**两条更强校验 |
| **R-3** C-3 FK cleanup 诊断 | **已证实为线程生命周期问题**（代码级可证明）；**直接时序快照未取得**（如实标注） |
| 单类 18 例 | **18 PASS / 0 FAIL / 0 ERROR / 0 SKIP** |
| 全量 76 例 | **76 PASS / 0 FAIL / 0 ERROR / 0 SKIP**，BUILD SUCCESS，exit 0 |
| **R-4** 残留清理 | **DEFERRED**（用户暂缓；未删任何数据） |

---

## 1. 执行前核验

| 项 | 实测 |
|---|---|
| 数据库 | `jobpilot_test`（显式 `-D` 选库） |
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` ✔ |
| 端口 | 宿主 **3308**；`@@port=3306`（容器内） |
| 容器 | `865b102e5916…`，`healthy`，`RestartCount=0` |
| 指纹校验 | `TestDatabases` 经 `VerifiedTestDataSource` 生效；`DB_PORT=3308` + `TEST_DB_SERVER_UUID` 显式传入 |
| 是否连 3306/3307 | **否** |
| 冻结项 | 迁移 18 个、无 V19、ADR 哈希未变、两份 compose 未变、`mode: memory`、0 commits |

---

## 2. R-1：并发审批的版本输入修正

### 2.1 修改前

```java
void concurrentApprove_sameVersion_singleRow() throws Exception {
    ApprovalService.ApproveCommand cmd = new ApprovalService.ApproveCommand(V1, null);
```

**问题**：`seed()` 同时插入 `V1(version_no=1)` 与 `V2(version_no=2)`，当前版本是 **V2**。按 N-1 裁决，批准非当前版本必然 `42210`，与用例意图（"同一版本并发批准，锁后当前读命中幂等"）相反。

### 2.2 修改后

```java
void concurrentApprove_sameVersion_singleRow() throws Exception {
    // E.19-B2-R1：本轮批准<b>当前版本</b> V2（库里 version_no 最大者为当前版本）。
    // 原写法批 V1，而种子已建 V2，按 N-1 裁决 V1 一开始就是"非当前版本"，
    // 必然先撞 42210 而测不到"同一版本并发批准"的幂等路径。
    ApprovalService.ApproveCommand cmd = new ApprovalService.ApproveCommand(V2, null);
```

**改动范围**：仅该行；`CountDownLatch`、`ExecutorService`、两条 `get()`、三条断言（`ra.id()==rb.id()`、`countApproved()==1`、`countAll()==1`）**一字未动**。

### 2.3 验证

| 命令 | 结果 |
|---|---|
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest#concurrentApprove_sameVersion_singleRow test` | **exit 0**，`Tests run: 1, Failures: 0, Errors: 0`，测试耗时 1.681 s，总 41 s（含编译），BUILD SUCCESS |

---

## 3. R-2：并发消费审计理由断言

### 3.1 契约事实（为什么两个理由都合法）

`ApprovalService.consume` 两条拒绝路径，**对外错误码同为 40910（`APPROVAL_STATE_CONFLICT`）**：

| 路径 | 触发条件 | 审计 reason |
|---|---|---|
| ③ 锁后当前读 | `status != APPROVED \|\| consumedAt != null` | `not_consumable:<status>`（本场景为 `not_consumable:consumed`） |
| ⑤ CAS | `compareAndConsume` 更新 0 行 | `concurrent_consume_lost` |

真实行锁下，胜者先提交 ⇒ 败者在③就已被拦下，**到不了 CAS**。因此 `not_consumable:consumed` 是合法结果，原断言绑定单一值属过拟合。

### 3.2 修改前

```java
assertThat(countRejectAudit("concurrent_consume_lost")).isEqualTo(1);
```

### 3.3 修改后

```java
assertThat(countAudit("approval_consume")).as("恰好一条消费成功审计").isEqualTo(1);
assertThat(countRejectAudits()).as("恰好一条拒绝审计").isEqualTo(1);
int lost = countRejectAudit("concurrent_consume_lost");
int notConsumable = countRejectAudit("not_consumable:consumed");
assertThat(lost + notConsumable)
        .as("拒绝理由必须是 concurrent_consume_lost 或 not_consumable:consumed 之一")
        .isEqualTo(1);
```

配套新增两个计数辅助（同文件、仅本用例使用）：

```java
private static int countAudit(String action) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = ?",
            Integer.class, USER, action);
}

private static int countRejectAudits() {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'approval_reject'",
            Integer.class, USER);
}
```

### 3.4 8 项必须保留的断言 —— 逐项对照

| # | 要求 | 落点 | 是否保留 |
|---|---|---|---|
| 1 | 消费成功次数恰好 1 | L503 `success.get()==1` | 保留（未改） |
| 2 | 拒绝次数恰好 1 | L504 `conflict.get()==1` | 保留（未改） |
| 3 | 拒绝错误码 40910 | `consume()` 辅助仅对 `APPROVAL_STATE_CONFLICT` 计 `conflict`，其它码 `rethrow` | 保留（隐式且严格） |
| 4 | 存在一条消费成功审计 | **新增** `countAudit("approval_consume")==1` | 新增（原缺失） |
| 5 | 存在一条拒绝审计 | **新增** `countRejectAudits()==1` | 新增（原缺失） |
| 6 | 拒绝理由只能是两个值之一 | `lost + notConsumable == 1` | 达成 |
| 7 | 不允许未知理由 | 总数 1 且合法值合计 1 ⇒ 未知理由必然使其为 0 而失败 | 达成 |
| 8 | 不允许重复消费成功 | `approval_consume` 审计恰 1 条 + `success==1` | 达成 |

**说明**：第 4、5 项原文件并无对应断言，为满足"必须保留"的契约要求而**新增**（方向是变严，不是放宽）。除此之外未动任何断言。

### 3.5 验证

| 命令 | 结果 |
|---|---|
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest#concurrentConsume_onlyOneWins test` | **exit 0**，`Tests run: 1, Failures: 0, Errors: 0`，1.745 s，BUILD SUCCESS |

---

## 4. R-3：C-3 全量 FK cleanup 错误诊断

### 4.1 只读检查结果（调用链）

```
@Test concurrentApprove_sameVersion_singleRow            [ApprovalJdbcConcurrencyIntegrationTest L317-346]
 ├─ pool = Executors.newFixedThreadPool(2)                L323
 ├─ a = pool.submit(approve)                              L325-328
 ├─ b = pool.submit(approve)                              L329-332   ← 两个 worker 并发
 ├─ a.get(20s)                                            L337       ← 若抛出，直接跳到 finally
 ├─ b.get(20s)                                            L338       ← 失败路径下【永不执行】
 └─ finally { pool.shutdownNow(); }                       L343-345   ← 不 awaitTermination
                                    ↓
                       （worker B 可能仍在跑，持有在途事务）
                                    ↓
   下一个用例 @BeforeEach → cleanup()                     L271-276
     ├─ DELETE FROM action_logs WHERE user_id=901          L285
     ├─ ... 其余表 ...
     └─ DELETE FROM users WHERE id=901                     L290  ← 被 fk_action_logs_user 挡住
                                    ↓
             ERROR: Cannot delete or update a parent row
```

| # | 检查项 | 事实 |
|---|---|---|
| 1 | 并发线程创建/启动/结束位置 | L323 建池、L325/L329 提交、L333 `gate.countDown()` 同时放行 |
| 2 | 同步机制 | `CountDownLatch gate`（起跑线）、`Future.get(20s)`（结果等待）、`pool.shutdownNow()`（中断） |
| 3 | 返回前是否确认所有工作线程结束 | **否**。两个 `get()` 顺序执行；第一个抛错后第二个被跳过 |
| 4 | `REQUIRES_NEW` 事务边界 | `ApprovalRejectAuditRecorder` 的 `@Transactional(propagation = REQUIRES_NEW)`（L53/L68），在外层事务挂起后**独立提交** |
| 5 | 审计提交的可观测位置 | 方法返回即提交；但若 worker 仍在执行 `approve`，其 `approval_request` 审计与 `approvals` 行会随后提交 |
| 6 | cleanup 生命周期 | `@BeforeEach → cleanup()`（L271-276）；`@AfterAll` 仅做池/连接收尾 |
| 7 | cleanup 是否可能早于审计提交 | **可能**（见 #3：测试方法返回时 worker 可能仍存活） |
| 8 | 连接是否跨线程共享 | 否：`serviceA`/`serviceB` 各自绑定连接池；`JdbcTemplate` 线程安全，但事务上下文是线程局部的 |
| 9 | 类间是否共享静态状态 | 是：`USER/JOB/APP/V1/V2` 与 `jdbc/serviceA/serviceB` 为**静态**，且 `cleanup()` 按固定 `USER=901` 全局清理——这使得"上一用例的在途事务"会污染下一个用例 |

### 4.2 时序图（失败路径）

```
时间 →
workerA: approve → 42210 → (审计REQUIRES_NEW已提交) → Future 完成(异常)
workerB: approve → 阻塞在 applications 行锁 / 仍在执行 ────────────────┐
main   : a.get() 抛 42210 → finally shutdownNow() → 方法返回            │
下个用例: @BeforeEach cleanup(): DELETE action_logs(user=901) ──┐        │
                                                    ↑          │        │
                                    workerB 此刻插入 action_logs ┘        │
                              cleanup: DELETE users(901) → FK 阻止 ←─────┘
```

### 4.3 证据等级（不含推测）

| 命题 | 等级 | 依据 |
|---|---|---|
| 失败路径下第二个 Future 不会被等待 | **已证明（代码）** | L337-338 顺序 `get()`；异常直接跳 `finally` |
| `shutdownNow()` 不等待任务终止 | **已证明（JDK 契约）** | `ExecutorService#shutdownNow` 明确"不等待正在执行的任务结束" |
| 测试方法返回时可能仍有存活 worker 及其在途事务 | **已证明（由上两条推出）** | — |
| 该事务的 COMMIT 具体晚于 `cleanup()` 的 DELETE | **未取得直接证据** | 未捕获事务提交时刻的运行时快照；仅有现象一致性 |

### 4.4 受控复现结果

| 场景 | 是否出现 FK 错误 |
|---|---|
| R-1/R-2 修复前：全量 76 例（E.19-B2） | **出现**（`reapproveConsumedVersionRejected` 的 `@BeforeEach`） |
| 修复前：单类 18 例 | 未出现 |
| 修复前：单方法 | 未出现 |
| **修复后：单方法 ×2** | 未出现 |
| **修复后：单类 18 例** | 未出现 |
| **修复后：全量 76 例** | 未出现 |

**结论（R-3，按任务书四选一）**：**已证实为线程生命周期问题**——测试方法在失败路径上不等待第二个 worker，且 `shutdownNow()` 不等待终止，因此存在"方法已返回、事务仍在途"的窗口；FK 错误是该窗口的下游后果（紧邻失败用例的下一个 `@BeforeEach` 触发）。
**保留说明**：'晚提交'的具体时刻未取得运行时快照，故不对"毫秒级交错"作事实断言。
**最小修复方案（未实施，待授权）**：`finally` 中改为 `pool.shutdown()` + `pool.awaitTermination(5, SECONDS)`（必要时 `shutdownNow()` 兜底）。**不得**用固定 `Thread.sleep()`。

---

## 5. 单类与全量结果

### 5.1 单类 `ApprovalJdbcConcurrencyIntegrationTest`（18 例）

`mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest test` → **exit 0**，总 25 s，类内 12.29 s

| # | 方法 | 结果 | 耗时 |
|---|---|---|---|
| 1 | reapproveSupersededVersionRejected | PASS | 0.465 s |
| 2 | auditFailure_rollsBackApproval | PASS | 0.400 s |
| 3 | concurrentApprove_sameVersion_singleRow | PASS | 0.336 s |
| 4 | reapproveConsumedVersionRejected | PASS | 0.438 s |
| 5 | approveStaleVersion_rejected | PASS | 0.329 s |
| 6 | approve_blocksOnApplicationRowLock | PASS | 1.106 s |
| 7 | concurrentReapproveVoided_bothRejected | PASS | 0.498 s |
| 8 | reapprovalRejectedAudit_survivesOuterRollback | PASS | 0.502 s |
| 9 | consumeWaitsForConcurrentVersionInsert_thenRejects | PASS | 1.053 s |
| 10 | reapproveApproved_isIdempotent | PASS | 0.425 s |
| 11 | waitingApprove_readsCommittedStateAfterLock | PASS | 0.853 s |
| 12 | concurrentApprove_differentVersions_atMostOneApproved | PASS | 0.414 s |
| 13 | approveWaitsForConcurrentVersionInsert_thenRejects | PASS | 0.993 s |
| 14 | concurrentConsume_onlyOneWins | PASS | 0.494 s |
| 15 | rejectAudit_survivesOuterRollback | PASS | 0.505 s |
| 16 | expiredApproval_isRejected_andAudited | PASS | 0.505 s |
| 17 | reapproveVoidedVersionRejected | PASS | 0.503 s |
| 18 | rejectAuditFailure_propagatesAndKeepsState | PASS | 0.493 s |

统计：**18 / PASS 18 / FAIL 0 / ERROR 0 / SKIP 0**；**FK cleanup 错误未出现**；审计记录符合预期（消费审计 1 条 + 拒绝审计 1 条，理由命中已知两值）。

### 5.2 全量 76 例（10 个 JDBC 类）

`mvnw -Dtest='<10 classes>' -DfailIfNoTests=false test` → **exit 0**，总 45 s，BUILD SUCCESS

| 测试类 | 用例 | PASS | FAIL | ERROR | SKIP | 耗时 |
|---|---|---|---|---|---|---|
| JdbcUserRepositoryTest | 5 | 5 | 0 | 0 | 0 | 0.443 s |
| JdbcUserProfileRepositoryTest | 6 | 6 | 0 | 0 | 0 | 0.876 s |
| JdbcResumeRepositoryTest | 10 | 10 | 0 | 0 | 0 | 3.161 s |
| JdbcJobRepositoryTest | 6 | 6 | 0 | 0 | 0 | 2.288 s |
| JdbcJobMatchRepositoryTest | 7 | 7 | 0 | 0 | 0 | 0.864 s |
| JdbcClaimRepositoryTest | 8 | 8 | 0 | 0 | 0 | 1.674 s |
| JdbcSessionRepositoryTest | 6 | 6 | 0 | 0 | 0 | 0.822 s |
| VersionLimitJdbcIntegrationTest | 3 | 3 | 0 | 0 | 0 | 7.869 s |
| MaterialGenerationJdbcIntegrationTest | 7 | 7 | 0 | 0 | 0 | 3.497 s |
| ApprovalJdbcConcurrencyIntegrationTest | 18 | 18 | 0 | 0 | 0 | 10.518 s |
| **合计** | **76** | **76** | **0** | **0** | **0** | — |

**区分记录**（不计入 76）：
- `JobPilotApplicationTests#contextLoads`：**NOT_RUN**（需 `JOBPILOT_RUN_STARTUP_TEST=true`，本阶段未开启）
- `AuthEndpointTest#repositoryFailure_doesNotBecomeSuccess`：**SKIPPED**（既有 `Assumptions`，原样保留）

---

## 6. 数据库前后状态

| 表 | 单类前 | 全量前 | 全量后 | 说明 |
|---|---|---|---|---|
| users | 46 | 46 | **84** | 各仓储用例自建用户（含未清理者），属测试行为 |
| action_logs | 4 | 3 | **3** | 审批类用例每次 `@BeforeEach` 清理自身 |
| approvals | 1 | 1 | **1** | 901 的 consumed 行（历史现场） |
| application_versions | 52 | 52 | **52** | 含 VersionLimit 设计内 50 条 |
| `e10b-*` 用户 | **4** | 4 | **4** | **未删除**（R-4 DEFERRED） |

- 实例 UUID、迁移 18/18、表数 16：**均未变**
- 容器 `865b102e…`、`RestartCount=0`、`StartedAt=10:08:29Z`：**未变**
- 默认 `jobpilot` 项目 4 容器：`Up 2 hours`，**未受影响**
- **未发生任何未经授权的删除**（`e10b-*` 4 个残留用户与相关审计原样保留）

---

## 7. 文件变更、备份与哈希

| 项 | 值 |
|---|---|
| 备份目录 | `backups/E19-B2-R123-20261203T113916Z/`（原文件 + `SHA256SUMS-BEFORE/AFTER.txt`） |
| 修改文件 | `server/src/test/java/com/jobpilot/approval/service/ApprovalJdbcConcurrencyIntegrationTest.java` |
| BEFORE SHA-256 | `c1bcc63c75131ccf665b2bd5a8b4c7d43a0d0cea54370389495b519cd94df1c8` |
| **AFTER SHA-256** | **`9a5493dd70d293b0b79ecf9950d77c980b235f8fef15d578727642bcace4396e`** |
| 行数 / 行尾 | 1029 → **1059** 行；CR 1029 → 1059（**CRLF 保持**） |
| 编码 / BOM | UTF-8，**无 BOM**（前后一致） |
| diff 规模 | 3 处 hunk：R-1（1 行+3 行注释）、R-2（断言块）、2 个辅助方法 |

上一轮已修复文件（本轮未再改动）：
`MaterialGenerationJdbcIntegrationTest.java`，`f7899e3a…` → `7e5be648…`（E.19-B2-R1 报告详载）。

---

## 8. 命令、退出码与耗时

| 命令 | 退出码 | 耗时 |
|---|---|---|
| `mysql -D jobpilot_test -e "SELECT ..."`（多次只读） | 0 | — |
| `mvnw -Dtest=…#concurrentApprove_sameVersion_singleRow test` | **0** | 41 s（测试 1.681 s） |
| `mvnw -Dtest=…#concurrentConsume_onlyOneWins test` | **0** | 14 s（测试 1.745 s） |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest test` | **0** | 25 s（类内 12.29 s） |
| `mvnw -Dtest='<10 classes>' -DfailIfNoTests=false test` | **0** | 45 s |
| `git rev-list --count --all` | 0（**0 commits**） | — |

---

## 9. 未解决与未执行

### 9.1 未解决

| ID | 事项 | 状态 |
|---|---|---|
| U-1 | R-3 的"晚提交"毫秒级时刻 | 未取得运行时快照；结构性机制已证明，最小修复方案待授权 |
| U-2 | 测试数据累积（users 46→84） | 属测试行为，未清理（R-4 暂缓） |
| U-3 | `e10b-*` 4 个残留用户与相关审计 | **DEFERRED（R-4）**，原样保留 |

### 9.2 未执行

| 项 | 状态 |
|---|---|
| R-4 清理残留 / 删除 `e10b-*` / 删除审计 / 清理库 | **DEFERRED（未执行）** |
| 启动测试（`JOBPILOT_RUN_STARTUP_TEST`） | 未执行 |
| 连接 3306 / 3307、操作默认项目容器 | 未执行 |
| 修改生产代码 / 迁移 / ADR / compose / `persistence` | 未执行（`find server/src/main -newermt` 为空） |
| 创建 V19、Flyway clean/repair | 未执行 |
| 修改 `TestDatabases` 指纹校验 | 未执行 |
| 使用 `-DskipTests` 或跳过失败用例 | 未使用 |
| Git commit / push | 未执行（0 commits） |
| 进入 E.19-B3 | 未进入 |

---

## 10. 残余风险

| ID | 风险 | 建议 |
|---|---|---|
| S-1 | 失败路径线程泄漏机制仍存在（未修） | 需授权把 `finally` 改为 `shutdown()` + `awaitTermination`；当前只因"没有失败用例"而未复发，属**未消除的隐患** |
| S-2 | 静态共享 `USER=901` + 全局 cleanup | 任何用例失败都可能污染下一个用例；建议后续评估"每用例独立 user id" |
| S-3 | 断言仍依赖审计理由集合 | 若产品新增第三种拒绝路径，测试会红——属预期的守门行为，需同步维护 |
| S-4 | 库内数据累积 | 影响后续"干净基线"判断；重跑全量前建议记录起始行数 |

---

## 11. 报告校验值

自引用文件无法在正文自证哈希，校验值见同名 `.sha256` 旁文件。

---

## 12. 停止确认

E.19-B2-R1/R2/R3 已完成并**停止**。R-4 标记 **DEFERRED**；未执行启动测试、未创建 V19、未改 V1–V18、未改生产代码、未清理数据库、未 Git 提交、未进入 E.19-B3。等待人工验收与 S-1 的修复授权决定。

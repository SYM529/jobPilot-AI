# E.19-B2-S1-R closePool 中断等待与 cleanup 保护

- 阶段：E.19-B2-S1-R
- 执行时间：2026-12-03 20:08–20:20（CST）
- 目标实例（仅只读核验）：`127.0.0.1:3308` / `jobpilot_test` / UUID `48ec1b92-…`
- 报告：`docs/reports/E.19-B2-S1-R-interrupt-cleanup-protection.md`

---

## 0. 结论

| 项 | 结果 |
|---|---|
| `closePool` 中断路径修复 | **PASS**（中断不再导致跳过终止等待） |
| 总等待预算不因重复中断延长 | **PASS**（绝对截止时间，实测中断风暴 500 ms ≤ 预算 1000 ms） |
| cleanup 保护（跨测试方法有效） | **PASS**（静态标记 + 双闸） |
| 辅助方法语义验证（9 场景 / 15 断言） | **PASS 15 / FAIL 0** |
| 真实数据库回归（单类 18 例 / 全量 76 例） | **NOT_RUN**（本阶段未获数据库写操作授权，见 §11） |

---

## 1. 修改前后与备份

| 项 | 值 |
|---|---|
| 文件 | `server/src/test/java/com/jobpilot/approval/service/ApprovalJdbcConcurrencyIntegrationTest.java` |
| BEFORE SHA-256 | `84000ff75823e86cd850a046a12fee4e569899cb45bb34503dc958646a405add`（= S-1 最终版，前缀 `84000ff7` ✔） |
| **AFTER SHA-256** | **`73f75d2b8fd6b164470987649d0ba2798935ac3c1f820b22a749104c2f272577`** |
| 行数 | 1141 → **1240**（+99） |
| 字节 / 行尾 / BOM | 58 119 B / **LF**（前 1141 行同为 LF）/ **无 BOM** |
| 备份目录 | `backups/E19-B2-S1R-20261203T120904Z/`（按原相对路径存放，未覆盖历史备份） |
| 备份元数据 | 52 723 B、1141 行、`CRLF=0`、无 BOM、SHA-256 `84000ff7…`；**可正常读取**（UTF-8 全文读取校验通过） |

---

## 2. JUnit 生命周期检查结论（为什么必须用静态状态）

| 检查项 | 结论 |
|---|---|
| `@TestInstance` 声明 | **无** → JUnit 5 默认 **PER_METHOD**（每个测试方法一个新实例） |
| 因此实例字段能否跨方法保留 | **不能**；若把"不安全"标记放实例字段，下一个用例的 `@BeforeEach` 看不到它 |
| `@BeforeAll` / `@AfterAll` | 存在（`bootContext` / `closeContext`），静态方法 |
| `@BeforeEach` | 存在（`setUp`）：`assumeTrue(dbAvailable)` → `CLOCK.reset()` → `cleanup()` → `seed()` |
| `@AfterEach` | **不存在** |
| `cleanup()` 调用点 | **仅 1 处**：`@BeforeEach` 内（L279 区域） |
| `cleanup()` 中的破坏性语句 | 6 条 `DELETE`：`action_logs` / `approvals` / `application_versions` / `applications` / `jobs` / `users` |
| 既有静态共享状态 | 有：`jdbc`、`serviceA/B/FailingAudit`、`CLOCK`、`FailingAudit.failOnAction`、`dbAvailable` |
| 既有失败保护 / cleanup 跳过机制 | **无**（本次新增） |

**结论**：保护状态必须落在**静态**字段；且因为没有 `@AfterEach`，唯一需要拦截的破坏性 cleanup 就是 `@BeforeEach → cleanup()`，外加 `cleanup()` 自身的第二道闸。

---

## 3. `closePool` 每条路径的行为

```java
private static void closePool(ExecutorService pool) {
    pool.shutdown();
    long deadline = System.nanoTime() + TERMINATION_BUDGET_NANOS;
    boolean[] interrupted = {false};
    try {
        long phaseOneDeadline = Math.min(System.nanoTime() + TERMINATION_BUDGET_NANOS / 2, deadline);
        if (awaitTerminationUntil(pool, phaseOneDeadline, interrupted)) {
            return;                                  // 路径①：正常终止
        }
        pool.shutdownNow();                          // 路径②：阶段一超时 → 强制关闭
        if (awaitTerminationUntil(pool, deadline, interrupted)) {
            return;                                  // 用剩余预算继续等，确认终止才返回
        }
    } finally {
        if (interrupted[0]) {
            Thread.currentThread().interrupt();      // 任何路径退出前恢复中断标志
        }
    }
    failUnsafeTermination(pool);                     // 路径③：预算耗尽 → 先置位再失败
}
```

| 路径 | 触发条件 | 行为 | 是否保证"已终止才返回" |
|---|---|---|---|
| ① 正常 | 阶段一预算内终止 | 直接返回 | **是** |
| ② 阶段一超时 | 预算前一半用尽仍未终止 | `shutdownNow()` → 用剩余预算继续等 | **是**（终止才返回） |
| ③ 中断（一次或多次） | 任一 `awaitTermination` 抛 `InterruptedException` | 记录中断、`shutdownNow()`、**同一 deadline** 继续等；再次中断同样只记录 | **是**（终止才返回） |
| ④ 预算耗尽 | 上述都未终止 | **先**写静态保护标记 → **再**抛 `AssertionError`（含诊断） | 不返回，显式失败 |

**关键点**：`shutdownNow()` 从不被当作"已终止"的证据；唯一判据是 `awaitTermination` 返回 true 或 `isTerminated()` 为真。

---

## 4. 总等待期限的计算方式（为何重复中断不会无限延长）

```java
private static final long TERMINATION_BUDGET_NANOS =
        TimeUnit.SECONDS.toNanos(Long.getLong("jobpilot.test.pool.terminationBudgetSeconds", 20L));
```

- 进入方法即固定 **绝对截止时间** `deadline = now + budget`（默认 20 s，可由系统属性覆盖，仅供验证使用）。
- 阶段一的截止 = `min(now + budget/2, deadline)`；阶段二直接复用同一个 `deadline`。
- 每次等待只取**剩余时间** `deadline - now`；`InterruptedException` 只让**本轮**等待提前结束，**不重置 deadline**。
- 因此：中断 1 次与中断 1000 次的总耗时上界都是 **一个 budget**，不会叠加。

实测（budget=1 s，中断风暴）：`elapsed=500 ms`（阶段一用尽即退出），无任何延长。

---

## 5. 中断恢复策略

| 位置 | 处理 |
|---|---|
| `awaitTerminationUntil` 捕获 `InterruptedException` | 不抛、不吞：标记 `interrupted[0]=true` 后继续循环（异常抛出时 JVM 已清除中断标志，故后续等待能真正生效） |
| `closePool` 的 `finally` | 若曾发生中断 → `Thread.currentThread().interrupt()` 恢复标志，**在方法退出前**执行，且位于可能抛出 `AssertionError` 的调用之前 |
| `awaitAllCore`（S-1 既有） | 仍保持"恢复标志 + 上抛 `InterruptedException`"，让测试方法尽快展开到 `finally` |

---

## 6. cleanup 保护机制与跨方法有效性证据

### 6.1 机制

```java
private static final AtomicReference<String> UNSAFE_CLEANUP = new AtomicReference<>();

@BeforeEach
void setUp() {
    String unsafe = unsafeCleanupReason();
    assumeTrue(unsafe == null,
            "BLOCKED：上一用例的线程池未确认终止，本用例禁止执行任何数据库 cleanup —— " + unsafe);
    assumeTrue(dbAvailable, "BLOCKED：MySQL 不可达……");
    ...
}

private void cleanup() {
    String unsafe = unsafeCleanupReason();
    if (unsafe != null) {
        throw new IllegalStateException("BLOCKED：线程池未确认终止，拒绝执行数据库 cleanup —— " + unsafe);
    }
    ...6 条 DELETE...
}
```

| 任务书要求 | 实现 |
|---|---|
| 1 抛出最终失败前先记录危险状态 | `failUnsafeTermination` 先 `compareAndSet` 再 `throw` |
| 2 `@AfterEach` 不得执行并发 cleanup | 本类**无 `@AfterEach`**；`cleanup()` 内第二道闸覆盖"任何调用方" |
| 3 后续 `@BeforeEach` 也不得执行 | `setUp` 首行 `assumeTrue` 拦截，且排在 `dbAvailable` 判断**之前**（危险状态优先） |
| 4 覆盖真实生命周期、不依赖实例字段 | 静态 `AtomicReference`；PER_METHOD 下仍可见 |
| 5 不得自动清除 | 代码中**没有**任何 `UNSAFE_CLEANUP.set(null)`；只能重启 JVM 或人工清理 |
| 6 被保护 cleanup 必须记为 SKIPPED/BLOCKED | `Assumptions.abort` → JUnit 记 `skipped`（aborted），不会变 PASS |
| 7 不得捕获异常后继续 cleanup | 拦截即中止，无 try/catch 包住 |
| 8 未确认终止不得恢复 cleanup | 无自动恢复路径 |

### 6.2 跨测试方法有效性的证据（S6/S7 实测）

- **S6**：置位后反射调用 `cleanup()` → 抛 `IllegalStateException: BLOCKED…`；此时 `jdbc` 为 `null`，若闸门失效会先 `NullPointerException`，实测并非 NPE ⇒ **确证在任何 SQL 之前就被拦下**。
- **S7**：置位后反射调用 `setUp()` → 抛 `TestAbortedException: Assumption failed: BLOCKED：上一用例的线程池未确认终止…` ⇒ 后续用例被记为 **skipped**，不会执行 `cleanup()`/`seed()`。

---

## 7. 验证用例与结果（不连数据库）

**方式**：仓库外临时反射验证器 `%TEMP%\e19s1r\Harness.java`（不入仓库），直接调用编译后的私有静态方法 `closePool` 与私有实例方法 `cleanup`/`setUp`，用 `CountDownLatch` 与不可中断任务构造确定性场景；**无固定 sleep**（首版曾用两次 `Thread.sleep(100)`，已改为 latch 就绪后再执行，最终版本 `sleep` 计数为 0）。

以 `-Djobpilot.test.pool.terminationBudgetSeconds=1` 缩短预算，其余逻辑与生产一致。

| # | 场景 | 结果 | 证据 |
|---|---|---|---|
| 1 | 正常关闭并终止 | **PASS** | `elapsed=0ms`，`isTerminated=true`，标记为空 |
| 2 | 阶段一超时 → 强制关闭后终止 | **PASS** | `elapsed=507ms`（预算 1000ms、阶段一 500ms），任务被中断退出 |
| 3 | 首次等待被中断 → 强制关闭后终止 | **PASS** | 预置中断使首次 `awaitTermination` 立即抛出；最终 `terminated=true`、无异常、标记为空 |
| 4 | 强制关闭后的等待再次被中断（中断风暴） | **PASS** | 持续 `interrupt()`（`onSpinWait`，无 sleep）→ `elapsed=500ms ≤ 1500ms`，正常终止 |
| 5 | 预算耗尽且线程池未终止 → 明确失败 | **PASS** | `AssertionError`，含 `activeCount/poolSize/queueSize`；`elapsed=1015ms ≤ 2000ms` |
| 6 | 未终止状态下 cleanup 被阻止 | **PASS** | `IllegalStateException: BLOCKED…`，且未触达 JDBC |
| 7 | 未终止状态下后续 `@BeforeEach` 被阻止 | **PASS** | `TestAbortedException`（JUnit skipped） |
| 8 | 中断标志最终恢复 | **PASS** | S3 `isInterrupted=true`；S4 中断风暴后 `isInterrupted=true` |
| 9 | 多次中断不延长总等待 | **PASS** | S4 `500ms` vs 预算 `1000ms`；S5 预算耗尽 `1015ms` 未超 |

**统计：15 条断言 PASS 15 / FAIL 0 / ERROR 0 / SKIPPED 0 / BLOCKED 0 / NOT_RUN 0。**

> 验证器自身经历两次修正（`static final` 字段不能用反射置 null → 改为对 `AtomicReference` 实例 `set(null)`；内部类构造器需 `setAccessible`）。两次失败均在验证器侧，与产品代码无关，如实记录。
> 另：`org.junit.jupiter.api.Assumptions` 首次缺失系 classpath 只取了 runtime scope，改用 `-DincludeScope=test` 后正常。

---

## 8. 静态检查结果

| # | 检查 | 结果 |
|---|---|---|
| 1 | diff 仅涉及授权文件 | **PASS**（4 处 hunk，全在该文件） |
| 2 | 无生产代码修改 | **PASS**（`find server/src/main -newermt "2026-12-03 20:08"` 为空） |
| 3 | 无业务断言变化 | **PASS**（未触碰任何 `assertThat*`；R-1 的 `V2`、R-2 的两种理由与审计计数断言原样保留） |
| 4 | 无固定 sleep | **PASS**（文件内 `Thread.sleep` 仍为既有 4 处；新增代码 0 处） |
| 5 | 每条关闭路径均有终止等待 | **PASS**（路径①②③均经 `awaitTerminationUntil`） |
| 6 | 中断标志最终恢复 | **PASS**（`finally` 内统一恢复） |
| 7 | 未终止先置位再抛 | **PASS**（`failUnsafeTermination`） |
| 8 | `@BeforeEach` 与破坏性 cleanup 均受保护 | **PASS**（双闸，见 §6） |

`closePool(pool)` 调用点 **8 处**；`awaitTermination` 出现 6 次；`Thread.currentThread().interrupt()` 5 处。

---

## 9. 命令、退出码、耗时

| 命令 | 退出码 | 说明 |
|---|---|---|
| `mvnw -q test-compile` | 0 | 两次（改造后、import 排序后各一次） |
| `javac Harness.java` | 0 | 验证器编译 |
| `java Harness`（budget=1s） | **0** | 15 断言全过，约 3 s |
| `mysql -D jobpilot_test -e "SELECT …"` | 0 | **只读**身份核验 |
| `find server/src/main -newermt …` | 0 | 结果为空（未改生产代码） |
| `git rev-list --count --all` | 0 | **0 commits** |

---

## 10. 数据库与容器状态（本阶段未写入）

| 项 | 值 |
|---|---|
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（未变） |
| 迁移记录 / 表数 | 18 / 16（未变） |
| `e10b-*` 残留用户 | **4**（未删，R-4 DEFERRED） |
| approvals | 1（未变；本阶段未运行任何测试类） |
| 容器 | `865b102e…`、`RestartCount=0`、`healthy`（未变） |
| 默认 `jobpilot` 项目 | 未操作 |

---

## 11. 未执行的数据库测试及原因

| 项 | 状态 | 原因 |
|---|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest`（18 例） | **NOT_RUN** | 该类每次 `@BeforeEach` 都会对 `jobpilot_test` 执行 6 条 `DELETE` 并 `INSERT` 夹具，属"数据库写入/cleanup"。任务书 §六 要求：先报告所需数据库操作、目标实例与副作用，**暂停并等待单独确认**。 |
| 全量 76 例 | **NOT_RUN** | 同上 |
| S-1 已验收结论是否受本次改动影响 | **未验证（待回归）** | 需在获得授权后重跑单类 18 例 + 全量 76 例方可确认 |

**若需执行，所需数据库操作清单（供授权判断）**：
- 目标：`127.0.0.1:3308` / `jobpilot_test` / 容器 `jobpilot-mysql-test`（UUID `48ec1b92-…`）
- 写入：每用例 6 条 `DELETE`（按固定 `user_id=901`）+ 若干 `INSERT`（user/job/application/application_version）+ 测试自身产生的审批/审计行
- 副作用：`approvals` 行按用例重建（当前 `approval#?` 会被替换，**历史上 `approval#35` 已因此消失**）
- 不涉及：建库、迁移、删库、删卷、连接 3306/3307、默认项目

---

## 12. 未解决风险

| ID | 风险 | 说明 / 建议 |
|---|---|---|
| SR-1 | **真实库回归未做** | 本次改动了 `@BeforeEach`（新增首行 assumption）与 `cleanup()`（新增闸门），虽不影响安全路径，但**必须**在有授权时跑一次 18 例 + 76 例确认无回归 |
| SR-2 | 保护标记为**粘性**（本 JVM 内永不清除） | 一旦触发，该 JVM 后续所有用例都会 skipped；这是刻意的安全取舍。若在 CI 中出现，需要重启进程而非"自动恢复" |
| SR-3 | 预算由系统属性覆盖 | `jobpilot.test.pool.terminationBudgetSeconds` 仅用于验证提速；若被误设过小，可能误判失败。建议 CI 显式不设置该属性 |
| SR-4 | 验证器用反射、在仓库外 | 验证的是**已编译的真实字节码**，但不经过 JUnit 生命周期；`@BeforeEach` 的实际跳过语义靠 S7 的 `TestAbortedException` 间接证明 |
| SR-5 | `@AfterAll` 未加保护 | 该钩子只关闭 Spring 上下文，不删数据；若将来新增破坏性 `@AfterAll`，需要补同样闸门 |
| SR-6 | 文件内既有 4 处 `Thread.sleep` 仍在 | 属修改前代码，本轮未动 |

---

## 13. 报告校验值

自引用文件无法在正文自证哈希，校验值见同名 `.sha256` 旁文件。

---

## 14. 停止确认

E.19-B2-S1-R 已完成并**停止**。未执行 R-4、未启动 E.19-B3、未删除或恢复 `approval#35`、未删除 `e10b-*`、未修改生产代码/迁移/业务断言、未执行未授权的数据库写操作、未 Git 提交（0 commits）。等待人工验收与"数据库回归"的单独授权。

# E.19-B2-S1 Approval JDBC 并发测试线程生命周期修复

- 阶段：E.19-B2-S1
- 执行时间：2026-12-03 19:50–20:01（CST）
- 目标实例：`127.0.0.1:3308` / `jobpilot_test` / 容器 `jobpilot-mysql-test`（UUID `48ec1b92-…`）
- 报告：`docs/reports/E.19-B2-S1-thread-lifecycle-fix.md`

> 凭据零暴露：全文无明文口令；`MYSQL_PWD` / 进程环境变量传递。

---

## 0. 结论

| 项 | 结果 |
|---|---|
| S-1 线程生命周期修复 | **PASS** |
| 第一轮（4 个并发方法） | **4/4 PASS** |
| 第二轮（目标类 18 例） | **18/18 PASS**，12.75 s，无 `fk_action_logs_user` |
| 第三轮（全量 76 例） | **76/76 PASS / 0 FAIL / 0 ERROR / 0 SKIP**，BUILD SUCCESS，exit 0，42 s |
| 生产代码 / 迁移 / 断言 | **未修改**（R-1、R-2 断言原样保留） |
| R-4 残留清理 | **DEFERRED** |
| E.19-B3 | **NOT_STARTED** |

**另需更正一处既往表述**（见 §9）：该测试文件一直是 **LF** 行尾，此前报告中的"CRLF 保持"属测量方法失效导致的错误表述，本报告予以更正。

---

## 1. 修复前的线程生命周期问题

```java
Approval ra = a.get(20, TimeUnit.SECONDS);   // ← 若这里抛错
Approval rb = b.get(20, TimeUnit.SECONDS);   // ← b 的等待被永久跳过
...
finally {
    pool.shutdownNow();                      // ← 不等待任务终止（JDK 明确）
}
```

三个叠加缺陷：

| # | 缺陷 | 后果 |
|---|---|---|
| 1 | 顺序 `get()`，首个失败即跳 finally | 第二个 worker 从未被等待 |
| 2 | `shutdownNow()` 只发中断，不等待终止 | 方法返回时 worker 可能仍在执行 |
| 3 | worker 的在途事务晚提交 | 写下的 `action_logs` 让下一用例 `DELETE FROM users` 撞 `fk_action_logs_user` |

同类问题在 4 个多处并发用例中存在（两个双 Future 用例、两个 Future 列表循环用例），另 4 个单 Future 用例只存在缺陷 2、3。

---

## 2. 修复方案与理由

### 2.1 新增加固原语（测试内私有）

```java
private static void awaitAll(List<? extends Future<?>> futures) throws Exception
private static <T> List<T> awaitResults(List<Future<T>> futures) throws Exception
private static List<Object> awaitAllCore(List<? extends Future<?>> futures) throws Exception
private static void closePool(ExecutorService pool)
```

| 要求（任务书 §5.2） | 实现 |
|---|---|
| 1 所有已提交 Future 都有机会被等待 | `awaitAllCore` 遍历全部 futures，逐个 `get(20s)` |
| 2 一个失败不跳过其他 | 捕获 `ExecutionException`/`TimeoutException` 记首个失败，**继续等待**，循环结束后再抛 |
| 3 主逻辑抛错也要关闭并等待 | 全部 8 处 `finally` 统一改为 `closePool(pool)` |
| 4 正常路径优先 `shutdown()` | `closePool` 首步 `pool.shutdown()` |
| 5 有界 `awaitTermination` | `awaitTermination(10, SECONDS)` |
| 6 首次超时才 `shutdownNow()` | 超时分支内调用 |
| 7 `shutdownNow()` 后再次有界等待 | 第二次 `awaitTermination(10, SECONDS)` |
| 8 中断处理 | 不吞：`shutdownNow()` → 恢复 `interrupt` 标志 → 抛 `AssertionError`；`awaitAllCore` 中 `InterruptedException` 恢复标志后上抛 |
| 9 不用固定 sleep | 新增代码零 `Thread.sleep`（文件内 4 处 sleep 均为**既有**，见 §4.3） |
| 10 未终止不得静默进入 cleanup | 二次等待仍失败 → `throw new AssertionError("线程池在限定时间内未终止…")`，测试必然 FAIL |
| 11 不改业务操作/同步/断言语义 | 未动 `CountDownLatch`、`gate.countDown()`、`ApproveCommand`、任何 `assertThat` |

### 2.2 为什么不是"只把 shutdownNow 换成 shutdown"

只换关闭方式不能解决缺陷 1：首个 `get()` 抛错时第二个 Future 依旧没人等。故必须同时引入 `awaitAll`/`awaitResults` 的"全量等待"语义。

---

## 3. 完整 diff

```diff
@@ imports
+import java.util.ArrayList;
+import java.util.concurrent.ExecutionException;
+import java.util.concurrent.TimeoutException;

@@ concurrentApprove_sameVersion_singleRow（R-1 已验收内容，本轮未改）
-            Approval ra = a.get(20, TimeUnit.SECONDS);
-            Approval rb = b.get(20, TimeUnit.SECONDS);
+            //
+            // S-1：两个 Future 都必须被等待。旧写法 `a.get(); b.get();` 在 a 抛错时
+            // 会直接跳到 finally，导致 b 的工作线程仍可能在跑、事务仍在途，
+            // 污染下一个用例的 @BeforeEach cleanup（fk_action_logs_user）。
+            List<Approval> both = awaitResults(List.of(a, b));
+            Approval ra = both.get(0);
+            Approval rb = both.get(1);

@@ concurrentApprove_differentVersions_atMostOneApproved
-            a.get(20, TimeUnit.SECONDS);
-            b.get(20, TimeUnit.SECONDS);
+            // S-1：任一 Future 抛错不得跳过另一个的等待（见 awaitAll 注释）。
+            awaitAll(List.of(a, b));

@@ concurrentConsume_onlyOneWins / concurrentReapproveVoided_bothRejected（两处同形）
-            for (Future<?> f : futures) {
-                f.get(20, TimeUnit.SECONDS);
-            }
+            // S-1：逐个等待（某个失败也继续等其余），避免遗留线程污染下一个用例。
+            awaitAll(futures);

@@ 8 处 finally
-            pool.shutdownNow();
+            closePool(pool);

@@ 新增（节选）
+    private static List<Object> awaitAllCore(List<? extends Future<?>> futures) throws Exception {
+        List<Object> results = new ArrayList<>(futures.size());
+        Exception firstFailure = null;
+        for (Future<?> future : futures) {
+            try {
+                results.add(future.get(20, TimeUnit.SECONDS));
+            } catch (ExecutionException ex) {
+                results.add(null);
+                if (firstFailure == null) { firstFailure = ex; }
+            } catch (TimeoutException ex) {
+                results.add(null);
+                if (firstFailure == null) { firstFailure = ex; }
+            } catch (InterruptedException ex) {
+                Thread.currentThread().interrupt();
+                throw ex;
+            }
+        }
+        if (firstFailure != null) { throw firstFailure; }
+        return results;
+    }
+
+    private static void closePool(ExecutorService pool) {
+        pool.shutdown();
+        try {
+            if (pool.awaitTermination(10, TimeUnit.SECONDS)) { return; }
+            pool.shutdownNow();
+            if (pool.awaitTermination(10, TimeUnit.SECONDS)) { return; }
+            throw new AssertionError("线程池在限定时间内未终止，仍可能有任务在写入数据库：" + pool);
+        } catch (InterruptedException ex) {
+            pool.shutdownNow();
+            Thread.currentThread().interrupt();
+            throw new AssertionError("等待线程池终止时被中断", ex);
+        }
+    }
```

> 完整原文 diff 见 `backups/E19-B2-R123-20261203T113916Z/SHA256SUMS-AFTER.txt` 对应的仓库版本，可用 `diff -u` 复现。

---

## 4. 静态检查结果（任务书 §六 十项）

| # | 检查 | 结果 |
|---|---|---|
| 1 | 所有 Future 都有等待路径 | **PASS** — 4 类并发用例全部经 `awaitAll`/`awaitResults`；4 个单 Future 用例仍在 `try` 内 `get()` |
| 2 | 任一 Future 抛错不跳过其他 | **PASS** — `awaitAllCore` 循环内捕获后继续 |
| 3 | finally 确实等待终止 | **PASS** — 8/8 处均 `closePool(pool)` |
| 4 | 超时后强制关闭 + 二次等待 | **PASS** |
| 5 | 中断标志正确恢复 | **PASS** — 两处 `Thread.currentThread().interrupt()` |
| 6 | 无固定 sleep | **PASS（新增零处）**；文件内 4 处 `Thread.sleep` 为**修改前既有**（备份计数同为 4） |
| 7 | R-1 的 V2 输入仍在 | **PASS** — `ApproveCommand(V2, null)` 保留 |
| 8 | R-2 两种合法拒绝理由仍被接受 | **PASS** — `lost + notConsumable == 1` |
| 9 | R-2 审计计数断言完整 | **PASS** — `countAudit("approval_consume")==1`、`countRejectAudits()==1` 均在 |
| 10 | 无生产代码改动 | **PASS** — `find server/src/main -newermt "2026-12-03 19:50"` 为空 |

---

## 5. 测试验证

### 5.1 第一轮：4 个并发方法

`-Dtest='…#concurrentApprove_sameVersion_singleRow+…#concurrentApprove_differentVersions_atMostOneApproved+…#concurrentConsume_onlyOneWins+…#concurrentReapproveVoided_bothRejected'`

→ **exit 0，`Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`，3.102 s**

### 5.2 第二轮：目标类 18 例

→ **exit 0，`Tests run: 18, Failures: 0, Errors: 0, Skipped: 0`，12.75 s（最终版本复跑）**
- 无 `fk_action_logs_user` 错误
- 类 `@BeforeEach cleanup()` 全部正常完成
- R-1、R-2 行为无回归

### 5.3 第三轮：全量 76 例（最终版本）

→ **exit 0，`Tests run: 76, Failures: 0, Errors: 0, Skipped: 0`，BUILD SUCCESS，42 s**

| 测试类 | 用例 | PASS | FAIL | ERROR | SKIP | 耗时 |
|---|---|---|---|---|---|---|
| JdbcUserRepositoryTest | 5 | 5 | 0 | 0 | 0 | 0.402 s |
| JdbcUserProfileRepositoryTest | 6 | 6 | 0 | 0 | 0 | 0.970 s |
| JdbcResumeRepositoryTest | 10 | 10 | 0 | 0 | 0 | 3.050 s |
| JdbcJobRepositoryTest | 6 | 6 | 0 | 0 | 0 | 2.196 s |
| JdbcJobMatchRepositoryTest | 7 | 7 | 0 | 0 | 0 | 0.878 s |
| JdbcClaimRepositoryTest | 8 | 8 | 0 | 0 | 0 | 1.608 s |
| JdbcSessionRepositoryTest | 6 | 6 | 0 | 0 | 0 | 0.961 s |
| VersionLimitJdbcIntegrationTest | 3 | 3 | 0 | 0 | 0 | 7.448 s |
| MaterialGenerationJdbcIntegrationTest | 7 | 7 | 0 | 0 | 0 | 2.432 s |
| ApprovalJdbcConcurrencyIntegrationTest | 18 | 18 | 0 | 0 | 0 | 10.910 s |
| **合计** | **76** | **76** | **0** | **0** | **0** | — |

**区分记录（不计入 76）**：`JobPilotApplicationTests#contextLoads` = **NOT_RUN**（未开 `JOBPILOT_RUN_STARTUP_TEST`）；`AuthEndpointTest#repositoryFailure_doesNotBecomeSuccess` = **SKIPPED**（既有 Assumptions）。

---

## 6. 文件变更与哈希

| 项 | 值 |
|---|---|
| 备份目录 | `backups/E19-B2-R123-20261203T113916Z/`（上一轮建立，**未覆盖**；`SHA256SUMS-BEFORE.txt` 即本轮修改前状态） |
| 修改文件 | `server/src/test/java/com/jobpilot/approval/service/ApprovalJdbcConcurrencyIntegrationTest.java` |
| BEFORE SHA-256 | `c1bcc63c75131ccf665b2bd5a8b4c7d43a0d0cea54370389495b519cd94df1c8` |
| **AFTER SHA-256** | **`84000ff75823e86cd850a046a12fee4e569899cb45bb34503dc958646a405add`** |
| 行数 | 1029 → **1141**（+112，其中约 76 行为新增辅助方法与其 javadoc） |
| 行尾 / BOM | **LF / LF**（未变，见 §9）；**无 BOM**（前后一致） |

---

## 7. 测试后数据库状态

| 项 | 值 | 判定 |
|---|---|---|
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` | 未变 ✔ |
| 迁移记录 | 18 行，`success=1` 全部 | 未变 ✔ |
| 表数量 | 16 | 未变 ✔ |
| `e10b-*` 残留用户 | **4 个，原样**（951/952/998/999） | 未删 ✔（R-4 DEFERRED） |
| 容器 ID | `865b102e5916…` | 未变 ✔ |
| RestartCount / StartedAt | `0` / `2026-12-03T10:08:29.030005645Z` | 未变 ✔ |
| 默认 `jobpilot` 项目 | 4 容器 `Up 2 hours` | 未受影响 ✔ |
| users / action_logs / approvals | 160 / 3 / 1 | 见下 |

### 7.1 一处必须说明的偏差：`approval#35` 已不存在

任务书 §八.7 要求"`approval#35` 仍然存在"，实际**已不存在**。原因：该类的 `@BeforeEach → cleanup()` 固定执行 `DELETE FROM approvals WHERE user_id = ?`（`USER=901`），每运行一次类就会重建该行。当前存在的是最近一次运行生成的 **`approval#149`**（`status=consumed`）。

- 该删除是**运行本测试类的固有行为**（E.19-B2 阶段已存在的清理逻辑），不是我额外执行的数据删除；
- 我没有执行任何手工 DELETE；
- 若必须保留 `#35`，则只能不运行该类——与本阶段目标冲突，故如实记录为偏差。

---

## 8. 残余风险

| ID | 风险 | 说明 / 建议 |
|---|---|---|
| S1-1 | 线程池等待采用固定 10 s 上限 | 若某用例在慢机器上确实需要 >10 s，会误报失败。当前 8 GB/12 CPU 下最大用例 1.1 s，余量充足；如需可后续参数化 |
| S1-2 | `closePool` 抛出的 `AssertionError` 可能覆盖原始断言异常 | 仅在"线程池未终止"这一更严重的情况下发生，语义上可接受；如需保留原始异常可加 `addSuppressed` |
| S1-3 | 文件内 4 处既有 `Thread.sleep`（L445/683/929/971） | 属**修改前既有**，本轮未新增。建议后续单独评估是否替换为条件等待 |
| S1-4 | `USER=901` 静态共享 + 全局 cleanup | 仍未拆分（超出本轮授权）。跨用例污染的结构性风险降低但未根除 |
| S1-5 | 测试数据持续累积（users 84→160） | 属测试行为；R-4 DEFERRED，未清理 |
| S1-6 | `approval#35` 丢失 | 见 §7.1，运行测试的固有副作用 |

---

## 9. 对既往报告的一处更正（自我审计）

此前 E.19-B2-R1/R2/R3 报告写着"行尾 CRLF 保持"，该结论**有误**。原因：当时用 `grep -c $'\r'` 统计，在 Git Bash 下该写法失效（返回的是行数而非含 CR 的行数）。

本轮改用字节统计复核：

| 文件 | 修改前 | 修改后 |
|---|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest.java` | CRLF=0，LF=1029 | CRLF=0，LF=1141 |
| `MaterialGenerationJdbcIntegrationTest.java` | CRLF=733，LF=0 | CRLF=746，LF=0 |

结论：**两个文件的行尾在各自修改前后均未变化**（前者一直 LF、后者一直 CRLF），"未引入行尾变更"的判断成立，但"CRLF"的具体描述错误，特此更正。

---

## 10. 命令与退出码

| 命令 | 退出码 | 耗时 |
|---|---|---|
| `mvnw -q test-compile`（含一次泛型编译失败后修正） | 0（最终） | ~20 s |
| `mvnw -Dtest='…#4 methods' test` | **0** | 15 s（类内 3.102 s） |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest test`（首次） | **0** | 27 s（12.29 s） |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest test`（最终版本） | **0** | 25 s（12.75 s） |
| `mvnw -Dtest='<10 classes>' test`（首次） | **0** | 43 s |
| `mvnw -Dtest='<10 classes>' test`（最终版本） | **0** | 42 s |
| `mysql -D jobpilot_test -e "SELECT ..."`（多次只读） | 0 | — |

**一次编译失败**：首版 `awaitAll(List<Future<T>>)` 与 `List<Future<?>>` 实参泛型不兼容（`T` 无法推断），改为 `awaitAll(List<? extends Future<?>>)` + `awaitResults(List<Future<T>>)` 重载后通过。失败发生在编译期，未产生任何运行副作用。

---

## 11. 未执行事项

| 项 | 状态 |
|---|---|
| R-4：删除 `e10b-*` / 清理审计 / 重建库 | **DEFERRED（未执行）** |
| 启动测试 / `JOBPILOT_RUN_STARTUP_TEST` | 未执行 |
| 修改生产代码、事务传播、审计实现 | 未执行 |
| 修改 V1–V18 / 创建 V19 / Flyway clean·repair | 未执行 |
| 修改 R-1、R-2 已验收断言 | 未执行 |
| 修改其他测试类 | 未执行 |
| 连接 3306/3307、操作默认项目 | 未执行 |
| 修改 `TestDatabases` 指纹 | 未执行 |
| 修改 `persistence=memory` | 未执行 |
| Git commit / push | 未执行（**0 commits**，未跟踪 589） |
| E.19-B3 | **NOT_STARTED** |

---

## 12. 报告校验值

自引用文件无法在正文自证哈希，校验值见同名 `.sha256` 旁文件。

---

## 13. 停止确认

E.19-B2-S1 已完成并**停止**。未清理 R-4 残留、未启动 E.19-B3、未改生产代码与库结构、未 Git 提交。等待人工验收。

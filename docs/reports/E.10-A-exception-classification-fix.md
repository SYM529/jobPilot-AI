# E.10-A-EXCEPTION-CLASSIFICATION-FIX — 异常分类收窄修复

- 阶段性质：最小范围生产代码修复（用户已批准方案 A）+ 定向测试
- 结论：**已实施**。只把 Spring `DataAccessException`（数据库/基础设施故障）映射为 `facts_query_failed` → 50301；程序缺陷与业务异常原样传播
- ⚠️ 环境注意：验收时 **Docker Desktop 未运行**（daemon 不可达），63 个真实 MySQL 集成测试按设计 Skipped、启动门控测试 1 ERROR——均为环境所致，**0 FAIL**；本轮修复相关的 17 例（纯内存替身）全部真实执行并 PASS

---

## 1. 修改文件列表（2 生产 + 1 测试）

| # | 文件 | 改动 |
|---|---|---|
| 1 | `match/fact/ClaimBackedEvidenceSource.java` | `catch (RuntimeException)` → `catch (DataAccessException)`；import `org.springframework.dao.DataAccessException` |
| 2 | `match/service/MatchService.java` | `facts_query_failed` 分支日志升级：`log.info(reason)` → `log.warn(reason, ex)`（带完整堆栈，块形式 yield） |
| 3 | `match/service/MatchClaimFactsIntegrationTest.java` | 原用例 10 改抛 `DataAccessResourceFailureException`；新增 10a/10b/10c/10d 四个分类用例 + `@ExtendWith(OutputCaptureExtension.class)` |

## 2. BEFORE / AFTER SHA-256

备份目录：`backups/E10-A-EXC-20261130T090152Z/`（`SHA256SUMS` = BEFORE，`AFTER-SHA256SUMS.txt` = AFTER）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `ClaimBackedEvidenceSource.java` | `2c46c973ac1c0a1a4e7af5b3970f888b038efdbbc978efe355f4a15e453c8f35` | `f0a819180012e3cd7b86a03d9041f6acb1b8a7fec45c3e5a983bdcc8aae53431` |
| `MatchService.java` | `bd80ae76d96e72626d4d52a784b3506f1211415a6dfba2145e0890ffe6ea305b` | `3b54f6055895fff7b0c44eb33aa22f51990ae3eac9f4c8caab2d9abb7491e3d0` |
| `MatchClaimFactsIntegrationTest.java` | `2b88a724d7d500497b1736ffef3c3b9e4fe55bd92fb05f07811a2d0d63df502b` | `20c4cd8cf0a849c336502261c918014cf006256b69b1c4c05fa85af064fde56a` |

逻辑改动量：生产 2 文件合计 **25 行**（含注释）。

## 3. 生产代码 diff（核心）

```diff
         try {
             facts = claimService.factsForResumeVersion(userId, resumeVersionId);
         } catch (EvidenceSourceException ex) {
             throw ex;
-        } catch (RuntimeException ex) {
-            // E.10-A：内部事实查询失败必须与"确实没有可用事实"区分开——
-            // 前者是依赖故障（503，可重试），后者是业务结论（证据不足），
-            // 绝不能让一次数据库抖动伪装成"这个人没有已确认事实"。
+        } catch (DataAccessException ex) {
+            // E.10-A-EXCEPTION-CLASSIFICATION-FIX：只把 **Spring 翻译过的数据库故障**判为
+            // "依赖不可用"（503，可重试）……
+            // 其余 RuntimeException（IAE / NPE 等程序缺陷，以及 BusinessException 等业务异常）
+            // 不在此捕获、原样传播：程序缺陷走 GlobalExceptionHandler 兜底 → 500 + 完整堆栈；
+            // 业务异常保留自身错误码。
             throw new EvidenceSourceException(
                     "facts_query_failed", "读取事实库失败，暂时无法判断可用事实", ex);
         }
```

```diff
         } catch (EvidenceSourceException ex) {
-            log.info("resume evidence unavailable: reason={}", ex.reasonCode());
+            // 404/422 的业务原因：一条 info 足够，不打堆栈
+            log.info("resume evidence unavailable: reason={}", ex.reasonCode());
             throw switch (ex.reasonCode()) {
                 ...
                 case "facts_query_failed" -> {
+                    log.warn("resume evidence unavailable: reason=facts_query_failed", ex);
-                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, ex);
+                    yield new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, ex);
                 }
```

未修改：`ClaimService` 公共签名、错误码表、`GlobalExceptionHandler`、V1–V18、前端、ADR、准入规则。

## 4. 定向测试结果（全部走真实 `MatchService.create` 入口）

| # | 用例 | 输入 | 期望 | 结果 |
|---|---|---|---|---|
| 10 | `DataAccessResourceFailureException`（DB 故障） | mock ClaimService 抛出 | 50301 且不落库 | **PASS** |
| 10a | `IllegalArgumentException` | 同上 | **原样传播**（IAE 本身，非 BusinessException/50301），不落库 | **PASS** |
| 10b | `NullPointerException` | 同上 | 原样传播，不落库 | **PASS** |
| 10c | `BusinessException(INVALID_ARGUMENT)` | 同上 | 原样传播、错误码保持 `INVALID_ARGUMENT`（不被吞成 50301），不落库 | **PASS** |
| 10d | 依赖故障日志 | 同 10 | 日志含 `facts_query_failed`、异常类名、堆栈帧 `at com.jobpilot`；**不含**简历正文/事实文本/`Bearer` | **PASS** |
| 6（原有） | 无可用可信事实 | NEEDS_REVIEW 事实 | `scoreTotal=null` + `insufficient_evidence` | **PASS** |
| 1-9,12,13（原有） | 成功路径/隔离/来源标签 | — | 13 例原有语义不变 | **PASS** |

测试类合计 **17/17 PASS**（原 13 + 新 4）。

**测试有效性说明**：若旧的 `catch (RuntimeException)` 仍在，10a/10b/10c 的异常会被包装成 `EvidenceSourceException` → `MatchService` 转成 `BusinessException(50301)`，与三条用例的断言直接矛盾——即这些用例真实区分了修复前后行为。10d 通过 `OutputCaptureExtension` 捕获真实控制台日志断言（非旁路 helper）。

## 5. 日志堆栈验证证据

10d 用例的实际断言（全部通过）：

```java
assertThat(log).contains("facts_query_failed");            // 原因码
assertThat(log).contains("DataAccessResourceFailureException"); // 底层异常类型
assertThat(log).contains("at com.jobpilot");               // 完整堆栈中的项目帧
assertThat(log).doesNotContain("6 年 Java 后端开发经验");     // 简历正文
assertThat(log).doesNotContain("熟悉 Spring Boot");          // 事实文本
assertThat(log).doesNotContain("Bearer");                   // 认证凭据
```

日志实现路径：`MatchService` 的 `log.warn("…", ex)` 输出 `EvidenceSourceException` 及其 cause（底层 `DataAccessException`）完整堆栈——数据库故障从此可排查。

## 6. 命令与退出码

| 命令 | 结果 |
|---|---|
| `./mvnw -o -q compile` / `test-compile` | EXIT=0 |
| `./mvnw -o test -Dtest='MatchClaimFactsIntegrationTest'` | 17/17，EXIT=0 |
| `./mvnw -o test -Dtest='com.jobpilot.match.**.*Test'` | 133 运行 / 126 通过 / 0 失败 / 0 错误 / 7 跳过，EXIT=0 |
| `JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o clean test` | **1075 运行 / 1010 通过 / 0 失败 / 1 错误 / 64 跳过**，FULL_EXIT=1（见 §7） |

## 7. ⚠️ 全量测试环境异常（如实报告，非代码问题）

验收窗口内 **Docker Desktop 未运行**（`docker ps` → daemon 管道不可达、无 Docker 进程）。影响：

| 项 | 数量 | 原因 |
|---|---|---|
| Skipped | **63** | 8 个 JDBC 集成测试类（ApprovalJdbcConcurrency/JdbcSession/JdbcClaim/JdbcJob/JdbcJobMatch/JdbcResume/JdbcUserProfile/JdbcUser）的 `probe()` 连不上 MySQL → `assumeTrue` 记为 Skipped——**这正是测试设计的防误报行为** |
| Skipped | 1 | `AuthEndpointTest` 设计占位 |
| ERROR | **1** | `JobPilotApplicationTests.contextLoads`：门控变量已设 `true`，真实尝试加载上下文 → MySQL 不可达 → context 加载失败。**环境故障，非本次修复引入**（该用例上一轮在 Docker 正常时真实执行并 PASS） |
| FAIL | **0** | — |

本轮修复的全部验证（17 例）不依赖数据库（内存替身 + mock），真实执行且全 PASS。**如需"全绿"结论，请在 Docker Desktop 启动后重跑一次全量**（预计恢复到 1075/1074 通过 / 0 失败 / 0 错误 / 1 跳过的基线形态）。按此前阶段"不启动容器"的边界一致性，我未擅自启动 Docker Desktop——**是否启动由你决定**。

## 8. 数据库写入与 Git 状态

- `jobpilot`：本轮**未连接**（Docker 不可用），零写入风险；此前基线为 15 张业务表 0 行、history=18，未受影响。
- `jobpilot_test`：本轮未连接、未清理、未写入。
- Git：`branch=main`、`commits=0`，未提交。

## 9. `persistence.mode` / `reliable` / 边界

`app.persistence.mode` 仍 `memory`；`ApprovalReliabilityHeaderFilter` 未改（`in_memory` / `false`）；前端、ADR、V1–V18、`ClaimService` 公共签名、错误码表、准入规则全部零改动；未新增异常类型；未实现 Claim 删除 API、未加 CONFLICTING 状态、未实现 G-1。

## 10. 审计偏差（如实记录）

1. **原用例 10 的异常类型从 `IllegalStateException` 改为 `DataAccessResourceFailureException`**：这是修复的必然结果——`IllegalStateException` 属程序缺陷，收窄后本就不该映射 50301；它现在没有专属用例，但与 10a/10b 同属"非 DataAccessException 分支"，传播行为由同一代码路径保证。
2. **测试文件曾在 E.10-A 被统一为 CRLF**，本轮补丁按 CRLF 写回（Python `replace("\n","\r\n")`），换行符与上一版一致，无额外 churn。
3. 全量 BUILD FAILURE（1 ERROR）由 Docker 不可用导致，已用 surefire 明细逐条核对：除 `contextLoads` 外无其他 ERROR/FAIL。

## 11. 结论

| 问题 | 结论 |
|---|---|
| 数据库故障 → 50301 | **是**（仅 `DataAccessException`） |
| 程序缺陷（IAE/NPE）是否仍被误报 50301 | **否**，原样传播 → 兜底 500 + 堆栈 |
| `BusinessException` 是否被吞 | **否**，错误码原样保留 |
| 依赖故障日志可排查性 | **是**（warn + 完整堆栈，无敏感数据） |
| 无事实/成功路径语义 | 不变（既有用例全 PASS） |
| 定向测试 | 17/17 PASS |
| 全量 | 0 FAIL；63+1 Skipped、1 ERROR 均由 Docker 未运行导致，待环境恢复后复跑 |

**已停止，等待人工验收。（如需全绿基线复跑：请先启动 Docker Desktop）**

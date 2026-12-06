# E.10-B 第二阶段 — 生成链路 JDBC 集成测试与 Javadoc 修正

- 阶段性质：最小范围实施（1 处 javadoc + 1 个新增 JDBC 集成测试）
- 结论：两项均已完成并编译通过。**真实 JDBC 用例因 Docker Desktop 未运行而 BLOCKED/Skipped（6 例）**；装配用例真实 PASS（1 例）；全量 **1082 运行 / 1011 通过 / 0 失败 / 0 错误 / 71 跳过**，BUILD SUCCESS
- 边界：未改 V1–V18、未建 V19、未执行任何 SQL/迁移、未启动容器、`mode=memory`、`reliable=false`、前端与 ADR 零改动、Git 未提交

---

## 1. 基线与 Git 状态

| 项 | 现场实测 |
|---|---|
| 分支 / 提交 | `main` / **0 commits** |
| `git status --short` | 10 行，全部为 untracked（仓库从未提交） |
| E.10-B 第一阶段报告 | 存在（16,663 B），调用链与结论已复核，与当前代码一致 |
| `MaterialGenerationService` 当前 javadoc | L66-68 仍为"版本/引用在内存 Store"（E.6-A1 遗留，已过时）→ 需修正 |
| Docker daemon | **不可用**（`dockerDesktopLinuxEngine` 管道不可达）；按指令不启动 |
| `jobpilot_test` 可达性 | 不可达（Docker 未运行）→ 真实 DB 用例标记 **BLOCKED** |

## 2. 修改文件与 SHA-256

备份目录：`backups/E10-B-2-20261130T094516Z/`（`SHA256SUMS` = BEFORE，`AFTER-SHA256SUMS.txt` = AFTER）

| 文件 | 类型 | BEFORE | AFTER |
|---|---|---|---|
| `server/src/main/java/com/jobpilot/application/service/MaterialGenerationService.java` | 修改（仅 javadoc） | `9aa97b1b3c42487043fc19ef5a57b5becf21836645d9ddc7efd286e21c2110b0` | `2457f4570075dc7310edba4bbc6ec3d8243f46a7a4b1306c23ed59d527cccaa6` |
| `server/src/test/java/com/jobpilot/application/service/MaterialGenerationJdbcIntegrationTest.java` | **新增** | —（新文件，不伪造 BEFORE） | `f7899e3ade0fc906dec1b3422c76d72d8b7e180359614b4bb80e9f8e8e763e6f` |

未改动的既有文件：V1–V18、任何测试、`application.yml`、`ApprovalReliabilityHeaderFilter`、前端、ADR。

## 3. 实施 A：Javadoc 修正 diff

```diff
- * <p><b>跨 Store 边界（如实声明，E.6-A1 遗留）</b>：申请记录在 DB、版本/引用在
- * 内存 Store——commit 时点失败窗口依旧存在（隔离不可读策略延续），
- * 本服务不宣称数据库与内存 Store 原子事务。
+ * <p><b>持久化与事务边界（按 {@code app.persistence.mode} 分模式；E.7-E 起）</b>：
+ * 版本与引用统一经 {@link ApplicationMaterialRepository} 端口写入，实现由模式互斥装配
+ * （{@code memory} = {@code ApplicationMaterialStore}；{@code jdbc} =
+ * {@code JdbcApplicationMaterialRepository}），本服务不含任何模式分支：
+ * <ul>
+ *   <li><b>memory</b>：申请记录在数据库，版本/引用在进程内 Store（synchronized + 内存表）。
+ *       两套存储<b>不在同一事务</b>——版本创建后写引用失败时，靠
+ *       {@code removeVersion} 精确补偿（只删本次版本）；补偿本身失败则以 suppressed
+ *       附加、原始异常为主。commit 时点失败窗口客观存在，本服务不宣称跨 Store 原子性。</li>
+ *   <li><b>jdbc</b>：申请、版本、引用同库。{@code generate} 的
+ *       {@code @Transactional(rollbackFor = Exception.class)} 开启外层事务，
+ *       {@code appendVersion} / {@code save} / {@code removeVersion} 均为
+ *       {@code REQUIRED}（…）——任一步失败整体回滚，不留下版本或引用。
+ *       该模式下 {@code removeVersion} 补偿仍会执行，但事务最终整体回滚：
+ *       原子性来自事务，补偿只是与 memory 模式共用的失败路径。</li>
+ * </ul>
```

**只改注释**：无方法签名、业务逻辑、异常行为、事务注解变化（diff 中非注释行 0 处）。

## 4. 新增测试与真实服务调用链

文件：`server/src/test/java/com/jobpilot/application/service/MaterialGenerationJdbcIntegrationTest.java`（7 个用例）

| 环节 | 实现 |
|---|---|
| Spring 上下文 | `AnnotationConfigApplicationContext` + `@Configuration @EnableTransactionManagement`（**不启动 Spring Boot 应用**，避免 DatabaseVersionGuard/Flyway 干扰） |
| 事务管理器 | **真实** `DataSourceTransactionManager`（`TestDatabases.dataSource()`） |
| 材料仓储 | **真实** `JdbcApplicationMaterialRepository`（`appendVersion`/`save`/`removeVersion` 均带 `@Transactional`，外层事务下 REQUIRED） |
| Claim 准入 | **真实** `ClaimService` + `JdbcClaimRepository` / `JdbcClaimEvidenceRepository`（与生产的 `factsForGeneration → admitFacts` 同一路径） |
| 申请/版本/职位 | **真实** `JdbcApplicationRepository` / `JdbcApplicationVersionRepository`（经材料仓储委托）/ `JdbcJobRepository` / `JdbcResumeVersionRepository` |
| 服务 | **真实** `MaterialGenerationService`，由 Spring 代理（`@Transactional` 生效） |
| 生成器 | **替身** `ScriptedGenerator implements MaterialGenerator`（只返回 Claim ID，符合生产契约；可注入确定性失败） |
| Claim 审计日志 | **替身** `InMemoryClaimAuditLog`（本测试不验证审计表） |

调用链：`service.generate(userId, applicationId, GenerateCommand)` → 内部真实 `factsForGeneration` → 真实 `appendVersion` → 真实 `save` → 真实 `findRefs`。

## 5. 场景、断言与结果

| 场景 | 断言 | 结果 |
|---|---|---|
| **A 成功生成** | 版本行真实存在且 `version_no` 递增、`kind=cover`、`generator=generation:e10b-test-generator`；引用 2 条、`claim_id` ∈ {经验, 技能}、`bullet_index` 0/1、`role` primary/supporting、`user_id`/`application_version_id` 归属正确；`evidence_id` 与 `claim_id` 在证据表中确属同一条；content 同时含两条事实文本 | **BLOCKED**（Docker 不可达，未执行） |
| **B 无可用 verified Claim** | `BusinessException(42207)`；该申请版本数与引用数不变且为 0；不回退简历原文 | **BLOCKED** |
| **C 引用写入失败** | 真实 FK 冲突（引用不存在的 claim_id → `fk_genrefs_user_claim`）→ `DataIntegrityViolationException`（非 BusinessException/42207）；版本数与引用数回到基线（事务整体回滚） | **BLOCKED** |
| **D 生成器异常** | `IllegalStateException`（注入消息）；零新版本、零新引用 | **BLOCKED** |
| **E 追溯与 locator** | 每条引用可回查 `claim_evidence.resume_version_id == 原版本`、`claim_id` 与引用一致；`JSON_CONTAINS_PATH(locator,'all',四键)=1`；第二条证据 `paragraph` 为 JSON `NULL`、第一条 `page` 为 `INTEGER` | **BLOCKED** |
| **F 用户隔离** | B 生成 A 的申请 → `40409`；A 的引用 `user_id=A`、不含 B 的 claim；B 读 A 的引用快照为空 | **BLOCKED** |
| **装配（非 DB）** | `store` 被 Spring 事务代理（`AopUtils.isAopProxy`），目标对象为 `JdbcApplicationMaterialRepository`；故障注入 store 目标为 `RefWriteFailingStore`；两个 service 均为 AOP 代理 | **PASS（真实执行）** |

**关于 C 的故障注入**：不是 mock。`RefWriteFailingStore extends JdbcApplicationMaterialRepository`，在 `save` 开头执行一条**真实 INSERT**，引用不存在的 `claim_id`，由数据库复合外键拒绝（Spring 翻译为 `DataIntegrityViolationException`），随后 `super.save` 不会执行。事务管理器与仓储均为真实对象。

## 6. 数据库连接目标与 `jobpilot_test` 身份核验

- 唯一连接来源：`TestDatabases.dataSource()`；`SCHEMA` 为编译期常量 `"jobpilot_test"`，**不接受 `DB_NAME` 覆盖**；类加载时自卫检查（必须以 `_test` 结尾、不得为 `jobpilot`）。
- 本测试未读取/写入任何 `DB_NAME`；生产 `application.yml` 不引用 `TestDatabases`。
- **本轮 `jobpilot_test` 身份核验未能执行**（Docker 不可达）：未连接、未查询 schema、未核对 V1–V18 迁移记录 → **NOT_RUN**。

## 7. 数据库执行结果与清理结果

| 项 | 结果 |
|---|---|
| 真实 JDBC 用例执行 | **0 例执行**（6 例 Skipped / BLOCKED） |
| 测试数据创建 | **0 行**（种子只在 `TestDatabases.reachable()==true` 时执行） |
| 清理 | **未触发**（`seeded=false`，`@AfterAll` 跳过 cleanup） |
| 残留数据 | 无 |

## 8. 测试统计

| 范围 | 运行 | PASS | FAIL | ERROR | SKIPPED | BLOCKED / NOT_RUN |
|---|---|---|---|---|---|---|
| 新增 `MaterialGenerationJdbcIntegrationTest` | 7 | **1**（装配用例） | 0 | 0 | **6** | 6 例真实 DB 断言 = **BLOCKED**（Docker 未运行） |
| **全量** `./mvnw -o clean test` | **1082** | **1011** | 0 | 0 | **71** | 见下 |

71 Skipped 构成：63 个既有 JDBC 集成测试（probe 失败）+ 6 个本类 DB 用例 + 1 个 `AuthEndpointTest` 设计占位 + 1 个 `JobPilotApplicationTests` 启动门控（本轮未设 `JOBPILOT_RUN_STARTUP_TEST`，故为 Skipped 而非 ERROR）。

对比：上一轮（E.10-A-EXC，设了门控变量）1075 运行 / 1 ERROR；本轮 1082（+7 新用例）/ 0 ERROR / 71 Skipped。**未把 Skipped 计入 PASS**。

## 9. `jobpilot` 零写入证据

- Docker daemon 不可达（`docker ps` 报 `npipe:////./pipe/dockerDesktopLinuxEngine` 不存在），本机没有任何 MySQL 可达路径；
- 新增测试仅在 `TestDatabases.reachable()` 为真时连接（库名硬编码 `jobpilot_test`），本轮全部 DB 用例 Skipped；
- 未执行任何 SQL（DDL/DML/查询），未连接任何数据库。

## 10. V1–V18 / V19 / 配置 / 可靠性核验

| 项 | 状态 |
|---|---|
| V1–V18 | **零改动**（18 个文件，V11=`7643f6de…`、V17=`c2dd81bc…`、V18=`47b1a6eb…` 与第一阶段一致） |
| V19 | **未创建** |
| `app.persistence.mode` | `memory`（未改） |
| `reliable` | `false`（`ApprovalReliabilityHeaderFilter` 未改） |
| 前端 / ADR / 冻结 DDL | 未改 |
| Flyway | 未执行 `migrate`/`repair`/`clean` |

## 11. Git 状态与审计偏差

**Git**：`main`、0 commits，未提交。

**审计偏差**：
1. **新增测试文件为 CRLF 写回**（项目测试文件 CRLF/LF 混用，本文件按 CRLF 生成，与 `MatchServiceTest` 等一致）。
2. **`Dockerfile`/`.env` 等未触碰**；`docker-compose.yml` 未修改（不存在"启动容器"操作）。
3. **装配用例的一次断言调整**：初版断言 `store instanceof JdbcApplicationMaterialRepository` 失败——因为 Spring 对 `@Transactional` 仓储使用了 **JDK 动态代理**。这不是缺陷，而是"事务代理确实生效"的证据；已改为 `AopUtils.isAopProxy(store)` + `AopTestUtils.getTargetObject(store)` 断言目标类型，并保留该发现于测试注释中。
4. **`JobPilotApplicationTests` 本轮未真实执行**（未设门控变量）：如实记为 Skipped，不写成 PASS。

## 12. 未解决问题与下一步建议

| 编号 | 项 | 建议 |
|---|---|---|
| N-1 | **6 例真实 JDBC 断言未执行**（Docker 未运行） | 启动 Docker Desktop 后重跑 `./mvnw -o test -Dtest=MaterialGenerationJdbcIntegrationTest`；预期 7/7 PASS。需你授权启动环境（本轮按指令未启动） |
| N-2 | 若 `jobpilot_test` 结构或迁移状态与 V1–V18 不符 | 不自行修复；按指令标记 BLOCKED 并报告 |
| N-3 | 首次真实运行时可能暴露种子/清理的 FK 顺序问题（无 DB 无法预演） | 失败时保留现场，按 `TAG`（`userA/userB`）定位残留，不擅自清理非本测试数据 |
| N-4 | 生成链路的 `manual-*` 路径（E.10-B 第一阶段 F-2）仍未覆盖 JDBC 测试 | 属设计内路径，若需覆盖建议独立阶段 |

## 结论

- **A（javadoc）**：已完成，纯注释修改，准确描述 memory/jdbc 两种模式与真实事务边界。
- **B（JDBC 集成测试）**：代码完成、编译通过、装配用例真实 PASS；6 例真实 DB 断言因 Docker 未运行 **BLOCKED**，未以内存替身冒充。
- 全量 **1082 / 1011 PASS / 0 FAIL / 0 ERROR / 71 SKIPPED**，BUILD SUCCESS。
- 未进入 E.10-C，未改变可靠性状态。**等待验收**；如需完成真实 JDBC 验证，请先启动 Docker Desktop 并复跑上述单测类。

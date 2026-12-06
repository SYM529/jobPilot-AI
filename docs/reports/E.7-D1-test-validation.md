# E.7-D1 报告三 — 测试与验证

- 阶段：E.7-D1
- 时间：2026-11-29
- 环境：Windows + JDK 17 + Maven Wrapper；**未连 MySQL、未启 Docker/Spring Boot、未执行 SQL/Flyway**

---

## 一、真实结果

### 1.1 后端全量

```
cd server && ./mvnw clean test
[INFO] Tests run: 979, Failures: 0, Errors: 0, Skipped: 48
```

| 指标 | 数值 | 说明 |
|---|---|---|
| 运行总数 | **979** | E.7-D 基线 964 |
| 通过 | **931** | +15，全部来自本阶段新增/扩充用例（§2） |
| 失败 | **0** | — |
| 错误 | **0** | 既有 `contextLoads` 已门控为 Skipped，**不是 error** |
| 跳过 | **48** | **47 = JDBC 集成（BLOCKED）** + **1 = 启动测试（NOT_RUN）** |
| 构建 | SUCCESS | — |

> **为什么用 `clean test`**：本阶段修改了 `MaterialGenerationService` / `ApplicationService` /
> `ApprovalService` 的构造参数类型，Maven 增量编译未重编未改动的测试类，导致第一次运行出现
> `NoSuchMethodError`（**构建产物陈旧**，非代码缺陷）。`clean test` 全量重建后 0 error、0 failure。
> 该现象如实记录，避免被误读为"测试通过是靠跳过"。

### 1.2 离线编译

```
./mvnw -o -q compile     → 退出码 0（无 ERROR 输出）
```

### 1.3 专项（12 类，128 例）

```
Tests run: 128, Failures: 0, Errors: 0, Skipped: 0
```

| 测试类 | 例数 |
|---|---|
| `GenerationClaimRefSaveTest`（新） | 5 |
| `ApprovalConcurrencyReadinessTest`（新） | 6 |
| `JdbcAdapterSqlContractTest` | 6 |
| `RepositoryTenantIsolationTest` | 5 |
| `ApplicationVersionCauseTest` | 8 |
| `MaterialGenerationServiceTest` | 28 |
| `ApplicationServiceTest` | 18 |
| `ApplicationConsistencyTest` | 14 |
| `ApplicationApprovalWorkflowTest` | 2 |
| `ApprovalApprovedByTest` | 6 |
| `ApprovalServiceTest` | 17 |
| `ApprovalEndpointTest` | 13 |

### 1.4 前端 / AI

| 项 | 状态 | 原因 |
|---|---|---|
| 前端 typecheck / build | **NOT_RUN** | 未修改任何前端文件（任务书禁止） |
| AI 服务测试 | **NOT_RUN** | 未修改 `ai/` |

---

## 二、新增与调整的用例

### 2.1 新增 `GenerationClaimRefSaveTest`（5 例，实施 B）

| 用例 | 断言 |
|---|---|
| `newRefHasNoIdComponent` | `NewRef` 记录组件 = `bulletIndex/claimId/evidenceId/role`，**无 id** |
| `memorySaveReturnsRealIds` | 返回 id > 0 且互异；`findRefs` 回读 id **逐一相等** |
| `secondSaveRejectedAndSnapshotUnchanged` | 二次保存 40909；原快照 id 不变 |
| `jdbcInsertReliesOnGeneratedKey` | INSERT 无 `id` 列、无 `MAX(id)`、7 占位符 |
| `newRefValidatesBusinessFields` | 负序号/空 claimId/空 role 被拒 |

### 2.2 新增 `ApprovalConcurrencyReadinessTest`（6 例，实施 C）

| 用例 | 断言 |
|---|---|
| `approveLocksBeforeInserting` | 调用序列**恰为** `[lock:<uid>:<appId>, insert]`（先锁后写） |
| `lockFailureIsFailClosed` | 锁抛异常 → 零审批 + 原异常上抛（不吞、不继续写） |
| `idempotentPathAlsoLocks` | 幂等命中**也**先取锁，不会绕过临界区 |
| `approveIsTransactional` | 反射断言 `@Transactional(rollbackFor=Exception)` |
| `jdbcAdaptersShareJdbcTemplate` | 审批/审计适配器首参均为 `JdbcTemplate`（同源前提） |
| `lockSqlIsScopedToTenantRow` | `FOR UPDATE` + `FROM applications` + `user_id = ?` + 2 个占位符（非全表锁） |

### 2.3 `ApplicationVersionCauseTest`（6 → 8 例，实施 A）

| 变化 | 说明 |
|---|---|
| 删除 `generatorCannotImpersonateCause` | 该规则本身已删除 |
| 新增 `generatorLiteralEqualToCauseIsAllowed` | `generator="create"` 合法 |
| 新增 `generatorLengthEnforced` | 65 字符被拒（保留 VARCHAR(64) 边界） |
| 新增 `allFourCausesAreValidAndNullRejected` | 四值均合法、`null` 仍拒 |
| 保留 `unknownCauseRejected` / `causeHasExactlyFourApprovedValues` 等 | 不合法 cause 仍拒绝 |

### 2.4 其他调整

| 文件 | 调整 | 断言是否变化 |
|---|---|---|
| `JdbcAdapterSqlContractTest`（4 → 6 例） | 新增"引用插入不含 id / 无 MAX(id)"、"锁 SQL 为 FOR UPDATE 且 2 占位符" | 原有 4 例保持不变 |
| `RepositoryTenantIsolationTest` | `recordRefs(...GenerationClaimRef)` → `save(...NewRef)` | 断言不变（40909、跨用户空） |
| `MaterialGenerationServiceTest` | 2 处 `@Override` 签名 `recordRefs→save` | **断言零变化**（28 例全过） |
| `ApplicationVersion`/`ApplicationService` 等 | 仅构造器/字段类型调整 | 无测试改动 |

---

## 三、任务书测试要求 → 覆盖对照

| 要求 | 覆盖 |
|---|---|
| cause / generator 语义 | `ApplicationVersionCauseTest` 8 例（四值、长度、null、互斥取消后仍拒非法 cause） |
| GenerationClaimRef 主键返回语义 | `GenerationClaimRefSaveTest` 5 例 |
| userId 租户隔离 | `RepositoryTenantIsolationTest` 5 例（版本/引用/审批三处） |
| approvedBy 服务端赋值 | `ApprovalApprovedByTest` 6 例 |
| 审批版本绑定 | 既有 `consume` 版本/哈希不匹配（42208）+ `ApprovalServiceTest` |
| contentHash 一致性 | 同上 + `auditIsAppendOnly` 断言审计哈希 = 版本哈希 |
| 单次消费 | 既有 40910 + `approvalRepositoryIsTenantScoped` 第二次 CAS=0 |
| 同 JVM 并发批准 | 既有 `concurrentApproveDifferentVersionsLeavesSingleApproved`（保持通过） |
| JDBC 并发控制 SQL 静态契约 | `ApprovalConcurrencyReadinessTest` 2 例 + `JdbcAdapterSqlContractTest` 1 例 |
| 审计追加式语义 | 既有 `auditIsAppendOnly` + 静态断言审计 SQL 无 UPDATE/DELETE |

**没有删除测试、没有放宽断言、没有用跳过换通过**；唯一的"删除"是删掉了一条**断言自创规则**的用例（`generatorCannotImpersonateCause`），并同时新增了反向用例，属规则撤销的必然配套。

---

## 四、BLOCKED / NOT_RUN（完整清单）

| 项 | 状态 | 原因 |
|---|---|---|
| 47 个 JDBC 集成测试 | **BLOCKED** | 无 MySQL；禁止连接 |
| 1 个启动测试 | **NOT_RUN** | 需完整启动 + DB |
| 行锁真实阻塞行为 | **BLOCKED** | 需两连接实测 |
| 跨实例"仅一条 APPROVED" | **BLOCKED** | 需两进程/两连接；**不得**用单 JVM 测试替代 |
| 审计与审批同事务回滚 | **BLOCKED** | 需真实事务观测 |
| generated key 真实取值 | **BLOCKED** | 需真实插入 |
| ENUM/JSON/DATETIME 往返 | **BLOCKED** | 同上 |
| 迁移执行 | **NOT_RUN** | 禁止 |
| 前端 typecheck/build | **NOT_RUN** | 未改前端 |
| AI 服务测试 | **NOT_RUN** | 未改 AI |

---

## 五、Git 与备份

```
分支：main        提交：无（no commits yet）        已跟踪文件：0
git status --short：全部未跟踪（?? ai/ docs/ server/ web/ …）
backups/：被 .gitignore 忽略（E.7-C 修复），未入库
```

**备份**：`backups/E7-D1-20261129T1650Z/`（15 个 `.java` + `SHA256SUMS`，共 16 个文件）
**备份遗漏（如实）**：`MaterialGenerationServiceTest.java` 本轮修改前未备份（改动仅 2 处签名；
E.7-D 的备份 `aaab0164` 早于本轮基线 `be350b83`，不能冒充）；`ApprovalEndpointTest` 本轮未改，
已按当前版本备份（`d7036474`），不声称补回 E.7-D 修改前状态。

---

## 六、结论

- 实施 A（删除无依据的互斥）：**完成**，测试反证 + 边界保留；
- 实施 B（引用主键）：**完成**，`nextRefId()` 缺口消除，JDBC 用 generated key；
- 实施 C（跨实例并发）：**代码就位 + 静态契约锁定**，真实跨实例 **BLOCKED**；
- 实施 D（适配器复核）：**通过**，修复 1 处时钟不一致；
- 额外：服务层依赖收敛到端口 + JDBC 组合实现，为装配扫清类型障碍；
- 全量：**979 = 931 通过 + 0 失败 + 0 error + 48 Skipped**；离线编译 EXIT=0。

**未装配 JDBC、未改 `persistence=in_memory` / `reliable=false`、未连库、未迁移、未提交 Git。**

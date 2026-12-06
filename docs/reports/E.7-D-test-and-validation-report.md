# E.7-D 报告三 — 测试与验证

- 阶段：E.7-D
- 时间：2026-11-29
- 环境：Windows + JDK 17 + Maven Wrapper；**未连接 MySQL、未启动 Docker/Spring Boot、未执行 SQL/Flyway**

---

## 一、真实测试结果

### 1.1 后端全量（`cd server && ./mvnw test`）

```
[INFO] Tests run: 964, Failures: 0, Errors: 0, Skipped: 48
```

| 指标 | 数值 | 说明 |
|---|---|---|
| 运行总数 | **964** | 上一基线 941（E.7-C） |
| 通过 | **916** | 941→964 的 +23 全部来自本阶段新增用例（见 §2） |
| 失败 | **0** | — |
| 错误 | **0** | **既有 `contextLoads` error 仍为 0**（E.7-A 已门控为 Skipped，非 error） |
| 跳过 | **48** | **47 = JDBC 集成测试（BLOCKED，无 MySQL）** + **1 = 启动测试（NOT_RUN，`JOBPILOT_RUN_STARTUP_TEST` 未设）** |
| 构建 | SUCCESS | 退出码 0 |

**跳过项拆分（如实）**：47 个 JDBC 测试是"需要真实数据库才能验证"的用例（BLOCKED）；
1 个 `JobPilotApplicationTests` 是"需要完整启动 + MySQL"的用例（NOT_RUN）。
二者**都不计入 PASS**，也不代表功能已验证。

### 1.2 编译

```
./mvnw -q compile        → 无 ERROR 输出（主代码 4 个新适配器 + 5 处改造）
./mvnw -q test-compile   → 无 ERROR 输出
```

### 1.3 前端 / AI 服务

| 项 | 状态 | 原因 |
|---|---|---|
| 前端 typecheck / build | **NOT_RUN** | 本阶段**未修改任何前端文件**（审批交互零变更，任务书明令不修改） |
| AI 服务测试 | **NOT_RUN** | 未修改 `ai/` 任何文件 |

---

## 二、新增测试（23 例，全部 PASS）

### 2.1 `ApplicationVersionCauseTest`（6 例，`application/service`）

| 用例 | 断言要点 |
|---|---|
| `causeHasExactlyFourApprovedValues` | `values()` 的 dbValue **恰好** `create/user_edit/refine/regenerate`（追加取值即失败） |
| `unknownCauseRejected` | `"ai_magic"` / `null` → `IllegalArgumentException`，无兜底 |
| `generatorCannotImpersonateCause` | `generator="create"` 构造 `ApplicationVersion` → 抛异常（**结构级**防混用） |
| `createAppendUsesCreateCause` | 创建路径 `cause=CREATE`、`generator=manual-create`，二者不相等 |
| `editAppendUsesUserEditAndKeepsHistoryImmutable` | 编辑 `cause=USER_EDIT`、versionNo=2；**重读 v1 正文/哈希/cause 全部原样** |
| `versionNoIsIndependentPerKind` | RESUME 1/2 与 COVER 1 互不干扰；`findCurrent` 取最大 |

### 2.2 `ApprovalApprovedByTest`（6 例，`approval/service`）

| 用例 | 断言要点 |
|---|---|
| `approveWritesServerSideApprover` | 服务返回与仓储回读的 `approvedBy` **都等于认证 userId**，非 null |
| `approveCommandHasNoApproverField` | 反射断言 `ApproveCommand` 组件恰为 `[versionId, expiresAt]` |
| `consumeKeepsApprover` | 消费后 `approvedBy` 保留，`consumedAt` 落值 |
| `voidKeepsApprover` | 作废后 `approvedBy` 保留 |
| `auditIsAppendOnly` | 批准+消费后恰 2 条；**首条逐字段等于批准时的快照**（未被后续动作改写）；审计无正文 |
| `approverIsAlwaysTheAuthenticatedOwner` | 他人栈批准 → `approvedBy=他人`，绝不写成当前调用者 |

### 2.3 `RepositoryTenantIsolationTest`（5 例，`application/repository`）

| 用例 | 断言要点 |
|---|---|
| `versionReadIsTenantScoped` | 本人可读；他人 → **40410**（与"不存在"同码） |
| `versionListsAreTenantScoped` | `findVersions` / `findCurrent` 他人 = 空 |
| `refsReadIsTenantScoped` | 引用快照他人读取 = 空（不抛异常、不泄露） |
| `refsAreRecordedOnce` | 重放 → **40909**，且原快照未被覆盖（仍只有 `c_skill_v1`） |
| `approvalRepositoryIsTenantScoped` | 跨用户 `findByIdAndUserId` 空；`compareAndConsume`/`compareAndVoid` 越权均返回 **0**；本人消费成功一次、第二次 0 |

### 2.4 `JdbcAdapterSqlContractTest`（4 例，`application/repository`）

见报告二 §5：租户条件、占位符计数（9/7/12/6）、无引号字面量、
CAS 三重条件（status/consumed_at/expires_at）、审计只 INSERT/SELECT。
**明确标注为静态形状测试，不代表 SQL 可执行。**

### 2.5 既有测试的增量（2 例）

| 文件 | 新增用例 | 断言要点 |
|---|---|---|
| `MaterialGenerationServiceTest` | `generationCauseReflectsFirstOrRegenerate` | 首次生成 COVER → `cause=CREATE`；再次 → `REGENERATE`；generator 恒 `generation:local-template-v1`；versionNo+1 |
| `ApprovalEndpointTest` | `clientCannotForgeApprover` | 请求体带 `approvedBy:999` → **400**（全局严格反序列化），且 `approvals.size(OWNER)==0` |

---

## 三、任务书 10 项测试要求 → 覆盖对照

| # | 要求 | 对应测试 | 结果 |
|---|---|---|---|
| 1 | ApplicationVersion cause 四值校验 | `ApplicationVersionCauseTest`（2 例） | PASS |
| 2 | generator 与 cause 独立 | `generatorCannotImpersonateCause` + `createAppendUsesCreateCause` + `generationCauseReflectsFirstOrRegenerate` | PASS |
| 3 | Approval approvedBy 服务端赋值 | `approveWritesServerSideApprover` / `approverIsAlwaysTheAuthenticatedOwner` | PASS |
| 4 | 客户端不能伪造 approvedBy | `approveCommandHasNoApproverField`（结构）+ `clientCannotForgeApprover`（HTTP 400） | PASS |
| 5 | Repository userId 租户隔离 | `RepositoryTenantIsolationTest` 5 例 | PASS |
| 6 | 版本不可变 | `editAppendUsesUserEditAndKeepsHistoryImmutable`（重读 v1 逐字不变） | PASS |
| 7 | 审批绑定 contentHash | 既有 `hashMismatchRejected`（42208）+ `ApprovalApprovedByTest` 中审计哈希一致性 | PASS |
| 8 | 审批单次消费 | 既有 `duplicateConsumeRejected`（40910）+ `approvalRepositoryIsTenantScoped` 第二次 CAS=0 | PASS |
| 9 | 并发批准与并发消费语义 | 既有 `concurrentApproveDifferentVersionsLeavesSingleApproved`、双线程消费（E.6-C1）**保持通过**；JDBC 跨实例版 **BLOCKED** | PASS（内存）/ BLOCKED（DB） |
| 10 | 审计追加式语义 | `auditIsAppendOnly` + 静态断言"审计 SQL 无 UPDATE/DELETE" | PASS |

---

## 四、回归确认（既有行为未被破坏）

| 测试类 | 例数 | 结果 |
|---|---|---|
| `ApprovalServiceTest` | 17 | PASS（并发批准、版本水位 42210、哈希 42208、过期 42209 全保持） |
| `ApprovalEndpointTest` | 13 | PASS（含新增伪造用例；可靠性响应头断言保持） |
| `ApplicationApprovalWorkflowTest` | 2 | PASS（**该文件零改动**，备份比对哈希一致） |
| `ApplicationServiceTest` | 18 | PASS |
| `ApplicationConsistencyTest` | 14 | PASS（仅签名适配 6 参数，含 2 处 Store 覆盖） |
| `MaterialGenerationServiceTest` | 28 | PASS（27 → +1 生成 cause） |
| `AiServiceMaterialSelectorTest` | 12 | PASS（仅签名/refs 适配） |
| `ApplicationEndpointTest` | 10 | PASS |

**没有删除任何测试、没有放宽任何断言、没有跳过任何用例来制造通过。**
唯一"改断言方向"的历史变更发生在 E.7-C（V16 存在性），本阶段未触碰。

---

## 五、备份与哈希对账

**备份目录**：`backups/E7-D-20261129T1645Z/`（15 文件 + `SHA256SUMS`，未覆盖任何历史备份）

**备份 vs 现状比对（14 DIFF / 1 SAME）**：

| 文件 | 备份 | 现状 | 结论 |
|---|---|---|---|
| `ApplicationVersion.java` | `a79503c4` | `114312ef` | DIFF |
| `ApplicationMaterialStore.java` | `018c14f8` | `324396dd` | DIFF |
| `ApplicationService.java` | `eed14568` | `7291b83f` | DIFF |
| `MaterialGenerationService.java` | `bcfa2d59` | `836a24a7` | DIFF |
| `Approval.java` | `8e1bbbee` | `8ce61fba` | DIFF |
| `ApprovalRepository.java` | `b658532f` | `aa4ad368` | DIFF |
| `InMemoryApprovalRepository.java` | `feeec05f` | `3bbb9e92` | DIFF |
| `ApprovalAuditLog.java` | `631fc7fb` | `8497674b` | DIFF |
| `ApprovalService.java` | `fdfb1a8b` | `42fdd534` | DIFF |
| `ApprovalController.java` | `9190e410` | `db5ea4fc` | DIFF |
| `ApplicationConsistencyTest.java` | `52200239` | `7463c934` | DIFF |
| `MaterialGenerationServiceTest.java` | `aaab0164` | `be350b83` | DIFF |
| `AiServiceMaterialSelectorTest.java` | `bf1ee285` | `12abc0b0` | DIFF |
| `ApprovalServiceTest.java` | `07484b94` | `37f2a3eb` | DIFF |
| `ApprovalEndpointTest.java` | *(未在备份内)* | `d7036474` | — |
| `ApplicationApprovalWorkflowTest.java` | `1f794b21` | `1f794b21` | **SAME（零改动）** |

**新增 8 文件（无备份基线，全部为本阶段创建）**：

| 文件 | SHA-256（前 16） |
|---|---|
| `ApplicationVersionCause.java` | `1499b97520ee46b6` |
| `ContentHash.java` | `3ae3c56768b1fbbb` |
| `ApplicationVersionRepository.java` | `481c22c89a92429c` |
| `GenerationClaimRefRepository.java` | `3b04d406101a0fa0` |
| `JdbcApplicationVersionRepository.java` | `7965dc21e88c74ba` |
| `JdbcGenerationClaimRefRepository.java` | `d49e68774e397ede` |
| `ApprovalAuditRepository.java` | `e8e086a9c697121d` |
| `JdbcApprovalRepository.java` | `3884ad0ef7413a9c` |
| `JdbcApprovalAuditRepository.java` | `5715088b5cff8b3a` |

**新增测试 4 文件**：`ApplicationVersionCauseTest`(`ff52bcfc`)、`ApprovalApprovedByTest`(`25a0a09e`)、
`RepositoryTenantIsolationTest`(`bed978df`)、`JdbcAdapterSqlContractTest`(`fe682ff4`)。

> `ApprovalEndpointTest` 未在备份清单内（备份时遗漏），其改动仅两处：
> `@Import` 未变（曾尝试加 `JacksonStrictnessConfig` 但因 Fixture 已定义同名 Bean 造成
> `BeanDefinitionOverrideException`，**已回滚**）+ 新增 1 个用例 + 1 行 AssertJ import。
> 当前文件可编译、13 例全过。如实登记该备份遗漏。

---

## 六、BLOCKED / NOT_RUN（完整）

| 项 | 状态 | 原因 |
|---|---|---|
| 47 个 JDBC 集成测试 | **BLOCKED** | 无 MySQL；本阶段禁止连接 |
| 1 个启动测试（`JobPilotApplicationTests`） | **NOT_RUN** | 需完整启动 + DB；由环境变量门控 |
| 四个 JDBC 适配器真实执行 | **BLOCKED** | 迁移未执行、无库 |
| 跨实例审批"仅一条 APPROVED" | **BLOCKED** | 需 `FOR UPDATE`/串行化（未实现） |
| 前端 typecheck/build | **NOT_RUN** | 未改前端 |
| AI 服务测试 | **NOT_RUN** | 未改 AI |
| Git commit / push | **未执行** | 明令禁止 |

---

## 七、Git 工作区状态（交付时）

```
分支：main
提交：无（fatal: your current branch 'main' does not have any commits yet）
已跟踪文件：0
git status --short：全部为未跟踪（?? .gitignore / ai/ / docs/ / server/ / web/ …）
backups/：已被 .gitignore 忽略（E.7-C 修复），未进入版本库
```

含义：**本阶段所有改动都只存在于工作区磁盘**，无提交、无远端。人工验收后可自行决定提交策略。

---

## 八、结论

- 领域模型与持久化映射：**完成**（cause 四值 + generator 独立 + approvedBy 服务端赋值 + 引用映射）；
- Repository 端口化：**完成 5 个端口**（其中 `ClaimAuditRepository` 复用既有 `ClaimAuditLog`，理由已登记）；
- JDBC 适配器：**代码完成、编译通过、静态契约测试通过、未装配、真实执行 BLOCKED**；
- 内存实现：**保留且为当前唯一装配**，`persistence=in_memory` / `reliable=false` **一字未改**；
- 测试：**964 运行 / 916 通过 / 0 失败 / 0 错误 / 48 跳过**（47 BLOCKED + 1 NOT_RUN）。

**不得**据本报告声称"审批已持久化"或"JDBC 已验证"——两者都尚未成立。

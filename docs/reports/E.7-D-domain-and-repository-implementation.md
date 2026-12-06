# E.7-D 报告一 — 领域模型与 Repository 抽象实施

- 阶段：E.7-D（实际代码实施）
- 时间：2026-11-29
- 范围：`ApplicationVersion.cause`、`Approval.approvedBy`、`GenerationClaimRef` 持久化映射；Repository 端口化；内存适配兼容
- 关联报告：`E.7-D-jdbc-adapter-implementation.md`、`E.7-D-test-and-validation-report.md`

---

## 一、基线（修改前核验）

| 项 | 事实 |
|---|---|
| Git | 分支 `main`，**零提交**（`git log` → "does not have any commits yet"），全部文件未跟踪 → `git diff` 不可用，对账走 SHA-256 |
| 版本模型 | `ApplicationVersion` **无 cause**（record 9 组件），内存 Store 直接写 `versionSequence` |
| 审批模型 | `Approval` **无 approvedBy**（record 12 组件）；`ApprovalStatus` 仅实现 3/5 值（既有状态，未改） |
| 引用模型 | `GenerationClaimRef` 已有 userId/versionId/claimId/evidenceId/role，但无仓储端口 |
| 仓储形态 | `ApplicationMaterialStore` 是**具体类**（非接口）；`ApprovalRepository` 已有接口 + 内存实现；`ApprovalAuditLog` 是具体类；`ClaimAuditLog` 已是接口 + JDBC/内存双实现 |
| 启动门控 | `JobPilotApplicationTests` 由 `JOBPILOT_RUN_STARTUP_TEST=true` 门控（E.7-A），全量测试不启动 Spring Boot、不触发 Flyway |

**无阻断性结构冲突**：V16/V17/V18 列定义与领域字段可一一对应（唯一差异见 §2.3）。

---

## 二、领域模型映射

### 2.1 `ApplicationVersion.cause`（新增）

**新枚举** `com.jobpilot.application.domain.ApplicationVersionCause`：

```java
CREATE("create"), USER_EDIT("user_edit"), REFINE("refine"), REGENERATE("regenerate")
```

- 与 Q-17 裁决**逐字一致**（测试 `causeHasExactlyFourApprovedValues` 锁定，追加取值会失败）；
- `fromDbValue` 严格解析，未知值抛异常（不做兜底默认）；
- 字段位置按 V16 列序插入在 `contentHash` 与 `generator` 之间：
  `id → userId → applicationId → versionNo → kind → content → contentHash → **cause** → generator → createdAt`。

**cause 与 generator 独立（强约束，非注释级）**：`ApplicationVersion` 紧凑构造器拒绝
`generator` 直接等于任一 cause 取值（如 `generator="create"`）——用生成器字符串冒充业务动作会**构造失败**，
对应测试 `generatorCannotImpersonateCause`。

**调用点映射（实际代码）**：

| 调用点 | cause | generator |
|---|---|---|
| `ApplicationService.create`（首个空草稿） | `CREATE` | `manual-create` |
| `ApplicationService.editContent`（用户编辑） | `USER_EDIT` | `manual-edit`（原为 `"user_edit"`，与新约束冲突故更名，见 §5） |
| `MaterialGenerationService`（生成端点） | 该 kind **无版本** → `CREATE`；**已有版本** → `REGENERATE` | `generation:<generatorId>`（如 `generation:local-template-v1`） |
| `REFINE` | **当前无调用点**（AI 精修未实现），不虚构使用 | — |

> 生成路径的"首次 = CREATE / 再次 = REGENERATE"是**本阶段实现口径**：`cause` 描述业务动作，
> 首次生成确实是"创建该类型材料"，再次才是"重新生成"；两种取值都在 Q-17 批准范围内，未新增语义。

### 2.2 `Approval.approvedBy`（新增）

- 类型 `Long`（对应 V18 `BIGINT NULL`），位置在 `approvedAt` 之后、`consumedAt` 之前（与 DDL 列序一致）；
- 写入点唯一：`ApprovalService.approve` 传入**服务端可信 `userId`**（第 6 个构造参数），
  代码内不存在任何从请求体/请求头读取批准人的路径；
- `consumed()` / `voided()` 两个状态流转方法**原样携带** `approvedBy`（测试 `consumeKeepsApprover` / `voidKeepsApprover`）；
- `ApprovalService.ApproveCommand` 仍只有 `(versionId, expiresAt)` 两个组件——**结构上不可能传入批准人**
  （测试 `approveCommandHasNoApproverField` 用反射断言）；
- HTTP 层：请求体带 `approvedBy` → 全局严格反序列化拒绝（400），且零审批落库
  （测试 `clientCannotForgeApprover`，见报告三）。

### 2.3 `GenerationClaimRef` 的持久化映射（含一处**有据偏离**）

V17 实际列：`id, user_id, application_version_id, bullet_index, claim_id, evidence_id, claim_role, created_at`。

| 任务书要求 | 实际处理 | 依据 |
|---|---|---|
| userId | 已有（列 `user_id`） | V17 |
| applicationVersionId | 已有（列 `application_version_id`） | V17 |
| claimId / evidenceId | 已有（`VARCHAR(64) ascii_bin`，evidence 可空） | V17 |
| **applicationId** | **不加字段**：V17 **没有该列**；申请归属通过 `application_version_id → application_versions(user_id, application_id, id)` 复合外键**传递确定** | V17 FK3 + V16 `uk_appver_user_row`；加列会偏离已批准 DDL 并制造冗余真相源 |

该偏离已在 JDBC 适配器中体现：引用查询按 `(user_id, application_version_id)` 进行，
需要 applicationId 时由版本行反查（服务层已有 `findVersion(userId, applicationId, ...)` 校验）。

---

## 三、Repository 端口（接口与实现分离）

| 端口（新/既有） | 位置 | 实现 | 装配状态 |
|---|---|---|---|
| `ApplicationVersionRepository`（新） | `application/repository` | `ApplicationMaterialStore`（内存）<br>`JdbcApplicationVersionRepository`（JDBC） | 内存**已装配**；JDBC **未装配** |
| `GenerationClaimRefRepository`（新） | `application/repository` | 同上两类 | 同上 |
| `ApprovalRepository`（既有接口，已收紧） | `approval/repository` | `InMemoryApprovalRepository`<br>`JdbcApprovalRepository` | 内存**已装配**；JDBC **未装配** |
| `ApprovalAuditRepository`（新） | `approval/repository` | `ApprovalAuditLog`（内存，类名保留）<br>`JdbcApprovalAuditRepository` | 内存**已装配**；JDBC **未装配** |
| `ClaimAuditRepository` | **复用既有 `ClaimAuditLog`** | `JdbcClaimAuditLog` / `InMemoryClaimAuditLog` | 已装配 |

**关于 `ClaimAuditRepository` 的命名决定（如实说明）**：`ClaimAuditLog` **本身就是一个端口接口**
（方法只有 `long record(...)`），已有 JDBC 与内存两个实现，职责与任务书要求的
`ClaimAuditRepository` 完全重合。再建一个同名不同姓的接口属**同义双接口**，违反
"不为了抽象而大规模重构无关模块"——故**不新建**，在报告中登记该映射关系。

### 3.1 接口契约（关键签名）

```java
// ApplicationVersionRepository
ApplicationVersion appendVersion(long userId, long applicationId, ApplicationVersionKind kind,
        String content, ApplicationVersionCause cause, String generator);
List<ApplicationVersion> findVersions(long userId, long applicationId);
ApplicationVersion findVersion(long userId, long applicationId, long versionId);
Optional<ApplicationVersion> findCurrent(long userId, long applicationId, ApplicationVersionKind kind);
void removeVersion(long userId, long applicationId, long versionId);

// GenerationClaimRefRepository
List<GenerationClaimRef> recordRefs(long userId, long applicationVersionId, List<GenerationClaimRef> refs);
List<GenerationClaimRef> findRefs(long userId, long applicationVersionId);
long nextRefId();   // 内存实现专有；JDBC 实现恒抛（见报告二 §4）

// ApprovalAuditRepository（新增；Entry + ACTION_* 常量一并迁入端口）
Entry append(long userId, String action, long approvalId, String contentHash, String reason);
List<Entry> forUser(long userId);
List<Entry> forApproval(long userId, long approvalId);
```

### 3.2 userId 作为强制条件（逐项）

| 方法 | 租户条件 | 违反时行为 |
|---|---|---|
| `findVersions` | `WHERE user_id = ? AND application_id = ?` | 返回空列表 |
| `findVersion` | 同上 + `id = ?` | 抛 40410（与"不存在"同码，不泄露存在性） |
| `findCurrent` | 同上 + `kind = ?` | `Optional.empty()` |
| `findRefs` | 先校验版本归属，再返回快照 | 返回空列表（**不**抛异常，避免探测） |
| `recordRefs` | 依赖上层已校验；写入行带 userId | — |
| `removeVersion` | `WHERE id=? AND user_id=? AND application_id=?` | 静默 0 行 |
| `ApprovalRepository` 全部方法 | 每条 SQL 必带 `user_id` | 空 / CAS 0 |
| `ApprovalAuditRepository` | `WHERE user_id = ? AND entity_type = ?` | 空 |

**接口层面没有任何"只按 applicationId / approvalId / versionId"的方法签名**——跨租户访问在类型系统里不可表达。

---

## 四、内存适配的兼容与"非持久化"标注

- `ApplicationMaterialStore` 现 `implements ApplicationVersionRepository, GenerationClaimRefRepository`，
  **类名与既有调用方全部保留**（`ApplicationService` / `MaterialGenerationService` / 测试均注入具体类型）；
- Store 类 javadoc 明确："重启即丢失；JDBC 适配器已实现但**未装配**；在切换并验证之前，
  前端与服务**不得**把材料历史描述为持久化"；
- 内存仓储的 `synchronized` 语义**未改**（单实例保证，javadoc 已声明不冒充跨实例）；
- `InMemoryApprovalRepository` 的 `nextId()` 已移除（接口同步收紧）——它是泄漏的实现细节，
  且全仓库零调用点（`grep nextId()` 仅命中定义本身）；
- `ApprovalAuditLog.clear()` 保留在**类**上而不进端口（JDBC 审计是 append-only，不应有清空能力）。

**对外状态零变化**：审批 API 仍返回 `persistence=in_memory` / `reliable=false` + 可靠性响应头，
本次改动<b>没有</b>、也不能把审批变成持久化（迁移未执行、JDBC 未装配）。

---

## 五、唯一一处"值变更"及其理由

`ApplicationService.editContent` 的 `generator` 由 `"user_edit"` 改为 `"manual-edit"`。

原因：新增强约束"generator 不得等于 cause 取值"，而 `user_edit` 恰是 `cause=USER_EDIT` 的 dbValue。
若保留旧值，编辑路径会在**构造 `ApplicationVersion` 时抛异常**（自伤）。
命名对齐 `manual-create`（创建）→ `manual-edit`（编辑），语义更准确。
影响面：仅内存 Store 的 `generator` 字段值；**无数据库数据**（表未建/未执行），无历史迁移成本；
前端不展示 generator 的原值判断（仅展示 `generation:` 前缀判定"AI 生成"），不受影响。

---

## 六、修改文件清单（本报告范围）

**新增（7）**
| 文件 | SHA-256（前 16） |
|---|---|
| `application/domain/ApplicationVersionCause.java` | `1499b97520ee46b6` |
| `application/domain/ContentHash.java` | `3ae3c56768b1fbbb` |
| `application/repository/ApplicationVersionRepository.java` | `481c22c89a92429c` |
| `application/repository/GenerationClaimRefRepository.java` | `3b04d406101a0fa0` |
| `approval/repository/ApprovalAuditRepository.java` | `e8e086a9c697121d` |
| `JdbcApplicationVersionRepository.java`（报告二） | `7965dc21e88c74ba` |
| `JdbcGenerationClaimRefRepository.java`（报告二） | `d49e68774e397ede` |

**修改（10）**
| 文件 | 改前（备份）→ 改后 |
|---|---|
| `application/domain/ApplicationVersion.java` | `a79503c4…` → `114312ef…` |
| `application/service/ApplicationMaterialStore.java` | `018c14f8…` → `324396dd…` |
| `application/service/ApplicationService.java` | `eed14568…` → `7291b83f…` |
| `application/service/MaterialGenerationService.java` | `bcfa2d59…` → `836a24a7…` |
| `approval/domain/Approval.java` | `8e1bbbee…` → `8ce61fba…` |
| `approval/repository/ApprovalRepository.java` | `b658532f…` → `aa4ad368…` |
| `approval/repository/InMemoryApprovalRepository.java` | `feeec05f…` → `3bbb9e92…` |
| `approval/service/ApprovalAuditLog.java` | `631fc7fb…` → `8497674b…` |
| `approval/service/ApprovalService.java` | `fdfb1a8b…` → `42fdd534…` |
| `approval/web/ApprovalController.java` | `9190e410…` → `db5ea4fc…` |

---

## 七、未做 / 留给后续

1. **JDBC 装配未切换**（有意）：需"迁移已执行 + 联调通过 + 引用 id 分配改造"三件事，详见报告二 §4；
2. `ApplicationVersionCause.REFINE` 无调用点（不留假实现）；
3. `ApprovalStatus` 仍只实现 3/5 值（`drafted`/`reviewed` 属前置流程，E.6-C 既有决定，未扩大范围）；
4. 前端未改动（审批交互零变更，`persistence=in_memory` 提示保持）。

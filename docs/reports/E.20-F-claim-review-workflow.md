# E.20-F：持久化人工复核工作流（代码实现 + V19 迁移提案）

## A. 阶段结论

**BLOCKED（持久化部分）/ PARTIAL（代码部分）**

- 后端代码（领域模型、端口、内存实现、服务、控制器、5 个端点）**已完整实现并通过 18 例服务测试**。
- 前端**未实现**——因为后端持久化尚未落地，按任务书 §七"如果后端持久化尚未完成，不得实现虚假的成功状态或伪造复核历史"。
- **阻塞点：数据库没有可承载"复核任务 + 追加式历史"的表，需要 V19 迁移，未获授权，不得自行实施。**

## B. 核心判断：为什么必须停在迁移提案

只读核验 16 张表（`grep CREATE TABLE` 逐表列出），结论：**没有任何一张表能承载复核工作流**。

| 候选 | 为何不行 |
|---|---|
| `action_logs` | 可追加，但 `entity_id` 是 BIGINT、语义是**审计**；拿它当业务主存会混淆"审计"与"业务状态"，且无法表达"待复核唯一"约束和 `needs_update` 这类状态 |
| `applications` / `application_versions` | 属于申请域，不能塞复核状态 |
| 其余 14 张表 | 各归各域，无对应 |

任务书 §六.4 明确指示此路径：**先完成不依赖新表的领域/DTO/服务/测试，再提交最小迁移提案并停止**。本阶段严格照此执行。

## C. 已实现的代码（全部可编译、可独立验证）

### C.1 文件清单

| 文件 | 类型 | 说明 |
|---|---|---|
| `review/domain/ClaimReviewStatus.java` | 新增 | `pending` / `reviewed` / `needs_update` 三态 + `isOpen()` |
| `review/domain/ClaimReviewTask.java` | 新增 | 复核任务；四 id 语义隔离 + 领域不变量校验 + `withSubmission` |
| `review/domain/ClaimReviewRecord.java` | 新增 | 追加式历史记录 |
| `review/repository/ClaimReviewRepository.java` | 新增 | 端口接口（含乐观锁 `updateIfRevision` / `submit`） |
| `review/repository/InMemoryClaimReviewRepository.java` | 新增 | 内存实现，`synchronized` + revision 乐观锁 |
| `review/service/ClaimReviewService.java` | 新增 | 创建/列表/详情/记录/提交 + 全量校验 |
| `review/web/ClaimReviewController.java` | 新增 | 5 个 REST 端点 |
| `review/config/ReviewConfiguration.java` | 新增 | memory 模式装配；jdbc 模式**不装配**（fail-closed） |
| `common/api/ApiErrorCode.java` | 修改 | 新增 2 个错误码（见 C.4） |
| `review/service/ClaimReviewServiceTest.java` | 新增（测试） | 18 例服务测试 |

### C.2 四个 id 的语义（不混淆）

| 字段 | 含义 |
|---|---|
| `claimFamilyId` | **事实身份**（一族共享） |
| `claimId` | **事实版本**（引用当时定格的那版，不是族当前版本） |
| `applicationId` | 被影响的申请 |
| `applicationVersionId` | 被影响的**材料版本**（不是申请当前版本，任务只绑定受理时那一版） |

### C.3 服务层校验（不信任前端 id）

`create` 依次校验：fact 族属于当前用户 → claimId 确实属于该族 → claim 存在 → application 属于当前用户 → applicationVersion 属于该 application → **该材料版本确实引用了这条事实版本**（影响关系必须真实）。任一不符抛对应 404/400 错误码，跨用户不泄露存在性。

### C.4 新增错误码

- `CLAIM_REVIEW_NOT_FOUND(40412)` — 复核任务不存在（跨用户同样返回，不泄露存在性）
- `CLAIM_REVIEW_ALREADY_OPEN(40912)` — 同一材料版本 + 同一事实族已有待复核任务

### C.5 端点

| 方法 | 路径 | 作用 |
|---|---|---|
| POST | `/api/v1/claim-reviews` | 创建复核任务 |
| GET | `/api/v1/claim-reviews` | 列表（状态过滤 + 分页） |
| GET | `/api/v1/claim-reviews/{taskId}` | 详情（含历史） |
| GET | `/api/v1/claim-reviews/{taskId}/records` | 历史记录 |
| POST | `/api/v1/claim-reviews/{taskId}/records` | 提交结论（追加历史） |

### C.6 关键业务语义

- `reviewed` = 人工复核完成；`needs_update` = 人工判断材料需要更新。**两者都只代表判断，不代表系统已更新材料。**
- 重复提交 = **追加历史**（revision 递增），不覆盖旧记录。
- 提交用 revision 乐观锁 + `synchronized`，并发提交下记录数恒等于 revision（测试验证）。
- 硬边界：提交复核**不碰**材料正文、`content_hash`、版本数、审批状态（测试 `reviewDoesNotTouchMaterial` 验证）。

## D. 装配策略（关键诚实点）

`ReviewConfiguration` 用 `@ConditionalOnProperty`：

- `persistence=memory`（默认）→ 装配内存实现，**重启即丢失**；
- `persistence=jdbc` → **不装配任何实现**，相关 Bean/端点不存在，请求 404。

即：**绝不用内存 Map 在 jdbc 模式下冒充持久化。** 这直接决定了下文"前端未做"的正当性。

## E. 测试结果

| 项 | 命令 | 退出码 | 结果 |
|---|---|---|---|
| 复核服务单测 | `mvnw -Dtest=ClaimReviewServiceTest test` | 0 | **18/18 PASS** |
| 模块回归 | 复核 + claim + application + materials 等 | 0 | **271/271 PASS**（含既有 JDBC、契约测试） |
| 全量 test-compile | `mvnw test-compile` | 0 | 通过 |

18 例覆盖：创建绑定精确版本、判重 40912、新一轮、跨用户（申请 40409 / 任务 40412）、claimId 族不匹配 40001、事实不存在 40407、材料版本不属于该申请 40410、版本未引用该事实 40001、提交 reviewed/needs_update、重复提交追加、提交 pending 拒绝、说明超长拒绝、并发提交一致性、复核不碰材料、列表过滤分页、历史记录作用域与顺序。

**NOT_RUN**：JDBC 真实库路径（无 V19 表）；前端交互（无前端实现）；`needs_update` 后续如何触发材料重生成（业务未裁决）。

## F. 安全与业务约束核验

| 项 | 状态 |
|---|---|
| userId 租户隔离 | ✅ 全部查询/提交按 `userId` 作用域，跨用户返回 404 不泄露 |
| 历史材料未改 | ✅ `reviewDoesNotTouchMaterial` 验证 |
| content_hash 未改 | ✅ 同上 |
| 审批状态未改 | ✅ 复核与审批完全独立 |
| 未自动重生成/投递 | ✅ 仅记录判断，无任何写材料/投递动作 |
| V1–V18 | ✅ 未动，18 个迁移完整 |
| V19 | ✅ 未创建、未执行 |
| ADR | ✅ 未动 |
| MySQL / Docker | ✅ 未连接、未操作 |
| Git | ✅ 0 commits，未 push |

## G. V19 迁移提案（待批准，不实施）

### 表 1：`claim_review_tasks`

| 字段 | 类型 | 约束 |
|---|---|---|
| `id` | BIGINT | PK，AUTO_INCREMENT |
| `user_id` | BIGINT | NOT NULL，索引（租户隔离） |
| `claim_family_id` | VARCHAR(64) | NOT NULL |
| `claim_id` | VARCHAR(64) | NOT NULL |
| `claim_version_no` | INT | NOT NULL |
| `application_id` | BIGINT | NOT NULL |
| `application_version_id` | BIGINT | NOT NULL |
| `material_version_no` | INT | NOT NULL |
| `status` | VARCHAR(20) | NOT NULL（pending/reviewed/needs_update） |
| `note` | VARCHAR(1000) | NULL |
| `reviewed_by` | BIGINT | NULL |
| `reviewed_at` | DATETIME(6) | NULL |
| `revision` | INT | NOT NULL DEFAULT 0 |
| `created_at` | DATETIME(6) | NOT NULL |
| `updated_at` | DATETIME(6) | NOT NULL |

**唯一约束**：`(user_id, claim_family_id, application_version_id)` 仅对 `status='pending'` 有效 → 用函数索引或部分唯一索引实现"待复核唯一"（MySQL 8.0 不支持部分唯一索引，改用生成列 `active_family` = `IF(status='pending', claim_family_id, NULL)` + 唯一索引 `(user_id, active_family, application_version_id)`）。

### 表 2：`claim_review_records`

| 字段 | 类型 | 约束 |
|---|---|---|
| `id` | BIGINT | PK，AUTO_INCREMENT |
| `task_id` | BIGINT | NOT NULL，FK → claim_review_tasks(id) |
| `user_id` | BIGINT | NOT NULL（冗余，便于租户查询） |
| `status` | VARCHAR(20) | NOT NULL |
| `note` | VARCHAR(1000) | NULL |
| `reviewed_by` | BIGINT | NOT NULL |
| `created_at` | DATETIME(6) | NOT NULL |

索引：`(task_id, id)` 支持追加式历史按序查询。

### 关键点

1. **userId 租户隔离**：两表均带 `user_id`，所有查询强制 `WHERE user_id = ?`。
2. **历史追加不覆盖**：records 只 INSERT，无 UPDATE/DELETE。
3. **并发**：`revision` 乐观锁（`UPDATE ... WHERE id=? AND revision=?`）或行锁。
4. **memory/JDBC 一致性**：`InMemoryClaimReviewRepository` 已用 `synchronized` + revision 模拟相同语义，JDBC 实现逐条对齐。
5. **回滚**：V19 只加表，无破坏性操作；如需回滚仅 DROP 新表。
6. **测试**：JDBC 集成测试沿用 `TestDatabases.verified(...)` 指纹校验，禁止连 3307。

## H. Git 状态

- 分支 `main`，**0 commits**（未跟踪 610 → 618，新增 8 个主代码文件 + 1 个测试文件 + 本报告）
- 仅 `ApiErrorCode.java` 被修改（新增 2 错误码），其余 8 个文件全为新增
- 冻结项全部未变

## I. 变更哈希

**修改文件**（BEFORE → AFTER）：

| 文件 | BEFORE | AFTER |
|---|---|---|
| `common/api/ApiErrorCode.java` | `备份 SHA256SUMS-BEFORE.txt` | `4dcb3a7f…7989` |

**新增文件**：见 §C.1，SHA-256 已在交付时记录（`ReviewConfiguration` `44f9edcd…`、`ClaimReviewService` `6158ebb6…`、`ClaimReviewController` `6e69b473…`、`ClaimReviewServiceTest` `0daba42c…` 等）。

备份目录：`backups/E20-F-20261203T133441Z/`（ApiErrorCode + ApplicationConfiguration 预防性备份，后者未改）。

## J. 未解决事项

1. **V19 迁移授权**（本阶段唯一硬阻塞）
2. `needs_update` 之后"如何触发材料重生成"的业务语义未裁决（本阶段只记录判断，不联动）
3. 前端交互（复核入口、详情、提交结论）待 V19 落地后实现

## K. 下一步

等待人工验收。若批准 V19：执行迁移 → 提供 JDBC 实现 → 按 `persistence` 模式装配 → 前端接入 → 真实库测试。本阶段**未**擅自进入 E.20-G。

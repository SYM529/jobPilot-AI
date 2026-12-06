# E.7-B 报告二 — Q-17 / Q-18 / Q-19 / Q-20 正式裁决材料

日期：2026-11-29 ｜ 性质：**只读材料整理**（不裁决、不写迁移、不改代码）

> 本文件只提供裁决依据与推荐；`V12` 的 `entity_id BIGINT` 等**候选值一律不视为已批准**。

## 裁决影响总览（先看这张）

| 裁决 | 阻塞对象 | 若不裁决的后果 |
|---|---|---|
| Q-17（`application_versions.cause`） | **V16**（application_versions） | 材料版本无法落库 → 版本/引用快照永久内存、重启丢失 |
| Q-18（application_versions → applications FK 形式） | **V16** | 同上 |
| Q-19（`approvals.approved_by`） | **V18**（approvals，依赖 V16） | 审批永久内存（`persistence=in_memory`）、不能作为可靠授权 |
| Q-20（`action_logs.entity_id` 类型） | V12 执行 + 审批审计落库 | 审计表类型可能返工；`ClaimAuditLog` 端口签名可能变更 |

**建议裁决顺序：Q-20 → Q-17 → Q-18 → Q-19**（Q-20 只涉及既有表，成本最低；Q-17/Q-18 是 V16 的两个字段级决定，可一次裁决；Q-19 依赖 V16 已定）。

---

## Q-17：`application_versions.cause` 的类型与允许值

### 冻结设计原文
`docs/phase-d/phase-d-ddl-spec.md` L528：
```
| `cause` | 【待决】 | NOT NULL | — | — | 原文只写 cause(ENUM)，无取值；
        L464 只提到操作名为 refine/regenerate/用户编辑 | 【待决】Q-17 |
```
L871 汇总同样标注 `【待决】Q-17`，已知操作名仅 `refine / regenerate / 用户编辑`。

### 迁移现状
`application_versions` **无迁移文件**（V16 待编写）。

### 当前 Java 实际使用
| 位置 | 事实 |
|---|---|
| `ApplicationVersion.java`（record） | 字段：`id, userId, applicationId, versionNo, kind(ApplicationVersionKind), content, contentHash, generator, createdAt` —— **无 cause** |
| `ApplicationVersionKind` | `resume / cover / greeting / reply`（这是"材料类型"，**不是** cause） |
| `ApplicationMaterialStore.appendVersion(..., String generator)` | 调用方传入 `"manual-create"`（首版本）、`"manual-edit"`（编辑）、`"generation:local-template-v1"`（生成）——**来源语义目前靠 generator 字符串承载** |
| `MaterialGenerationService` | 生成时写 `generation:<generatorId>`；`ApplicationService.editContent` 写 `manual-edit` |

### 方案

| 方案 | 定义 | 数据完整性 | 历史追溯 | 对 JDBC 实现的影响 |
|---|---|---|---|---|
| **A（推荐）** | `ENUM('create','user_edit','refine','regenerate')` NOT NULL | DB 层强约束，非法值写不进 | cause 表达"动作类别"，generator 保留"执行者/实现标识"（两列分工清晰） | Java 增 `ApplicationVersionCause` 枚举 + `fromDbValue`；`appendVersion` 增 cause 参数（3 个调用点） |
| B | `ENUM('initial','generated','manual_edit','refined','regenerated')` | 同上（5 值） | 把"生成"从 create 中拆出，语义更细但与原文档 3 个操作名不完全对齐 | 同上，多一个枚举值 |
| C | `VARCHAR(32)` + 应用层校验 | 无 DB 约束，错值可入库 | 可扩展，但"合法值"只存在于代码 | 无需枚举，但查询/统计无法用 ENUM 语义 |

### 推荐：**A**
理由：① 与文档已知操作名（refine / regenerate / 用户编辑）一一对应，`create` 覆盖首版本；② 与现有 `generator` 分工明确（cause=动作，generator=实现），不需要改 E.6 的生成契约；③ ENUM 在 DB 层阻止脏值，符合项目既有风格（`kind`、`status` 均 ENUM）。

### 对其他对象的影响
- V16 建表时 `cause ENUM(...) NOT NULL`；**不新增索引**（原规格未要求）；
- `UNIQUE(application_id, kind, version_no)` 与 cause 无关，不受影响；
- 审批表（V18）不引用 cause；
- 若拒绝方案 A 而选 C，需在 V16 增加 `CHECK` 约束或接受无约束。

---

## Q-18：`application_versions` → `applications` 的外键形式

### 冻结设计原文
`ddl-spec` L537：
```
- FK (user_id, application_id) → applications(user_id, id) —— 原文 L391 写"FK user_id, application_id"，
  但未显式写出复合形式；L410 只说 applications 需有 UNIQUE(user_id,id) 以供 approvals 引用。
  本表自身是否用复合 FK 指向 applications 需确认 → Q-18
```
L975（M-17）：建议 `(user_id, application_id) → applications(user_id, id)`，父键已存在，状态「待明确」。

### 迁移现状
`applications`（V15）**已有** `UNIQUE KEY uk_applications_user_row (user_id, id)`（V15 L28）→ 复合 FK 的父键**已具备**，无需补索引。

### 当前 Java 实际使用
- `ApplicationMaterialStore.appendVersion(userId, applicationId, ...)` 所有读取均带 `userId + applicationId` 双条件；
- `ApplicationService` 在创建/编辑/生成前均先校验 `applications.findByIdAndUserId`；
- `ApplicationVersion.applicationId` 为 `long`，无独立 "applicationOwner" 字段——**跨用户保护目前完全依赖应用层双条件**。

### 方案

| 方案 | 定义 | 数据完整性 | 历史追溯 | 对 JDBC 影响 |
|---|---|---|---|---|
| **A（推荐）** | 复合 FK `(user_id, application_id) → applications(user_id, id)` | DB 层阻止"用户 A 的版本挂到用户 B 的申请" | 无影响 | 插入无需变更；错误信息更明确 |
| B | 两条单列 FK（`user_id → users`、`application_id → applications`）+ 应用层校验 | 只能保证"都存在"，跨用户挂接需代码保证 | 无影响 | 无变更，但保护弱 |
| C | 仅 `application_id → applications(id)`，user_id 不加 FK | 最弱 | 无影响 | 无变更 |

### 推荐：**A**
理由：① 父键已在 V15 建好（零额外索引成本）；② 与 `approvals` 的 FK-C11、`resume_versions` 的 `uk_versions_user_resume_id` 同构，项目一贯做法是"复合键表达归属"；③ 内存实现的"双条件读取"可在落库后由 DB 兜底，减少一类越权缺陷。

### 对其他对象的影响
- V16 需同时建：`UNIQUE(user_id, application_id, id)`（供 approvals 三元组 FK）、`UNIQUE(user_id, id)`、`UNIQUE(application_id, kind, version_no)`、`KEY idx_app(application_id)`（原规格 L392/L394）；
- V18 的 approvals 三元组 FK 依赖 V16 的 `UNIQUE(user_id, application_id, id)` —— **顺序必须 V15 → V16 → V17(refs) → V18(approvals)**；
- 不改变 V15 的 `UNIQUE(user_id, job_id)`（申请唯一性）。

---

## Q-19：`approvals.approved_by` 的定义及用户归属约束

### 冻结设计原文
`ddl-spec` L556：
```
| approved_by | 【待决】 | NULL | NULL | — | 原文只写字段名；BIGINT(user_id) 或 VARCHAR(actor 标识) 无依据 | 【待决】Q-19 |
```
L1387 汇总：`approvals`「接近」（Q-19 是最后一项）。

### 迁移现状
`approvals` **无迁移文件**（V18 待编写）。

### 当前 Java 实际使用
| 位置 | 事实 |
|---|---|
| `Approval.java`（record） | 字段含 `approvedAt`，**无 approvedBy**；`userId` 即申请人 |
| `ApprovalService.approve(...)` | 批准人 = 认证上下文里的 `userId`（唯一入口），**服务端已在语义上保证"批准人 = 申请人本人"** |
| `ApprovalController` | 无任何"代他人批准"参数 |

### 方案

| 方案 | 定义 | 数据完整性 | 历史追溯 | 对实现影响 |
|---|---|---|---|---|
| **A（推荐）** | `approved_by BIGINT NULL` + `FK → users(id)`；写入时等于 `user_id`（服务层断言一致） | 可审计"谁批准"；FK 保证用户存在 | 未来多角色（代审批）时可直接扩展 | `Approval` 增 `approvedBy` 字段；Service 写入 `userId`；DTO 可回显 |
| B | `approved_by VARCHAR(64) NULL`（actor 标识：`user:7` / `system:xxx`） | 可表达系统动作，但无 FK 约束 | 灵活但易漂移（大小写/格式） | 需格式化写入，查询需解析 |
| C | **不建该列**，以 `user_id` 为批准人 | 最简，当前语义等价 | 若未来出现"代审批/AI 建议"，无字段可区分 | 零改动；但需修改冻结规格（去掉字段） |

### 推荐：**A**
理由：① 冻结规格已列该字段，删列（方案 C）属于改冻结设计，成本与争议更大；② `BIGINT + FK users(id)` 与全库用户引用方式一致，且"批准人=申请人"由服务层显式断言（当前已如此）；③ 为未来"组织内代审批"留出扩展点，不需要再改表。

### 对其他对象的影响
- V18 建 approvals 时 `approved_by BIGINT NULL`，`FK (approved_by) → users(id)`（可空 FK 合法）；
- 需与 Q-18 的复合 FK 组合：`(user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)` + `(user_id, application_id) → applications(user_id, id)`；
- 不新增索引（原规格仅 `idx_user_status`）。

---

## Q-20：`action_logs.entity_id` 的类型及兼容性

### 冻结设计原文
`ddl-spec` L581：
```
| entity_id | 【待决】 | NOT NULL | — | idx 组成列 |
     L305 用 <claim.id>（BIGINT），但若审计其他业务 ID 需 VARCHAR → 类型待决 | 【待决】Q-20 |
```
L1388 汇总：`action_logs`「否（Q-20）」。

### 迁移现状（**候选已落盘，但未执行**）
`V12__create_action_logs.sql`：
- L18 注释：`entity_id BIGINT NOT NULL 【待决】Q-20 —— 候选 BIGINT：… 若裁决为 VARCHAR（需审计其他业务 ID），改列型即可，代码在…`
- L44：`entity_id BIGINT NOT NULL`
- L51：`KEY idx_entity (entity_type, entity_id)`

### 当前 Java 实际使用（关键证据）
| 位置 | 事实 |
|---|---|
| `claim/audit/ClaimAuditLog.java` L24–31 | `long record(long userId, ClaimAuditAction action, **long claimRowId**, String beforeJson, String afterJson)` —— **参数是 `long`（BIGINT 语义）**，注释明确"目标 Claim 的**主键**（`claims.id`，不是业务 ID）" |
| `claim/audit/JdbcClaimAuditLog.java` L37 | `INSERT INTO action_logs (user_id, action, entity_type, entity_id, before_json, after_json, ...)`，`entity_id` 绑定 `long` |
| `approval/service/ApprovalAuditLog.java` L41–49 | `record Entry(..., **long entityId**, String contentHash, ...)` —— 也是 `long` |
| 查询方式 | 审批审计按 `(userId, entityId)` 过滤；Claim 审计 `confirmation_log_id` 引用 `action_logs.id`（非 entity_id） |

### 方案

| 方案 | 定义 | 数据完整性 | 历史追溯 | 对实现影响 |
|---|---|---|---|---|
| **A（推荐）** | `entity_id BIGINT NOT NULL` + `KEY(entity_type, entity_id)` | 与 `claims.id`、`approvals.id` 等主键类型一致；跨实体由 `entity_type` 区分 | 足够：审计对象都是表主键；业务字符串 ID 可放 `before_json/after_json` | **零改动**（V12 已按此成文；两处 Java 已是 `long`） |
| B | `entity_id VARCHAR(64)` | 可放业务 ID（如 `c_fam_v1`），但与主键 join 需要转换；索引膨胀 | 灵活但一致性差 | 需改 `ClaimAuditLog.record` 签名（破坏端口契约）+ `JdbcClaimAuditLog` + `ApprovalAuditLog.Entry` + 所有调用点（ClaimService 传 `claim.id()` 的 long） |
| C | 双列：`entity_id BIGINT` + `entity_key VARCHAR(64) NULL` | 兼顾主键与业务 ID | 冗余但清晰 | 需新增列（改 V12 规格）、双写逻辑 |

### 推荐：**A（BIGINT）**
理由：① **Java 侧两处审计端口/模型已经是 `long`**，改成 VARCHAR 要破坏 `ClaimAuditLog` 端口签名并改所有调用点（ClaimService 的顺序审计→证据→状态链路），风险明显更高；② 审计对象的自然键就是各表主键，`claims.claim_id`（业务 ID）已在 `before_json/after_json` 中可追溯；③ V12 的候选值与当前实现一致，**执行前确认即可，无需改文件**。

### 对其他对象的影响
- `idx_entity (entity_type, entity_id)` 不变；
- `claim_evidence.confirmation_log_id` 指向 `action_logs.id`（不受 entity_id 类型影响）；
- 审批审计落库时直接复用 `action_logs`（V12 已建）→ 无需新增迁移。

---

## 裁决后的迁移路线（建议，不实施）

| 版本 | 内容 | 前置 |
|---|---|---|
| V1–V15 | 既有（V12 需 Q-20 确认后执行） | Flyway 依赖（报告一） |
| **V16** | `application_versions`（cause Q-17、复合 FK Q-18、三个唯一键、`content_json JSON`、`content_hash CHAR(64)`） | Q-17 + Q-18 |
| **V17** | `generation_claim_refs`（→ application_versions 三元组） | V16 |
| **V18** | `approvals`（含 `approved_by BIGINT FK users`、三元组 FK、`UNIQUE(application_id, content_type, version_no)`） | Q-19 + V16 |
| 备份 | 每次迁移前 dump（报告四） | — |

**风险提示**：V16 会让 `content` 从内存字符串变为 `content_json`，落库时需决定 JSON 结构（纯文本时可为 `{"text": "..."}`）——属实现细节，不阻塞裁决，但需在 V16 实施阶段明确。

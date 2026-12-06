# E.13 阶段零：事实库与人工核验工作台 — 基线核验报告

- 核验时间：2026-11-30 20:10–20:20（GMT+8）
- 性质：**只读**核验（本轮不修改任何文件）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交，10 项未跟踪）

---

## 1. 结论摘要

| 核验项 | 现状 |
|---|---|
| Claim 域模型（三态状态机） | 已实现：`verified / needs_review / rejected`，仅用户动作驱动 |
| ClaimFamily | **没有独立实体/表**；以 `claim_family_id` 列 + `findByFamily` 表达逻辑族 |
| ClaimEvidence | 已实现，含 `resume_version_id` + 定位四要素 + 替代链 |
| 单条人工核验（确认/拒绝） | 已实现：`POST /claims/{id}/confirmation`、`/rejection` |
| 批量核验 | 已实现：`POST /claims/batch-review`（逐条走单条语义，部分成功如实反馈） |
| 事实修改（新版本） | 已实现：`PUT /claims/{id}/content` |
| 证据原文定位（含上下文高亮偏移） | **后端已实现**：`GET /claims/evidence/{evidenceId}/location`；**前端从未调用** |
| `pending_identity` | 由配置 `app.claims.pending-identity-families` + `ClaimFamilyIdentityRegistry` 承载；**详情有标记，列表无标记** |
| 身份待定专用工作区 | **缺失**（无接口可列举"该用户有哪些身份待定族"） |
| "FactVerification" 实体 | **不存在**；该概念由 `ClaimService.confirm/reject` + `ClaimBatchReviewService` + `ClaimAuditLog` 实现 |
| 事实列表租户隔离 | 已实现（所有仓储方法带 `user_id`） |

**无阻断性问题**：核验动作、证据追溯、审计都已有正式实现，本轮只做"暴露 + 整合"，不新增状态、不改状态机。

---

## 2. Claim / ClaimFamily 实际模型

`Claim`（`claims` 表，V13）：

```
id, user_id, claim_family_id, claim_id, version_no, claim_type, claim_text,
claim_text_hash, source_type, verification_status, confidence,
supersedes_id, created_at, updated_at, deleted_at
```

- **修改 = 新行**：`modify()` 追加 `version_no+1` 并置 `supersedes_id`，旧行原样保留（无 UPDATE 文本通道）。
- **软删除**：`deleted_at` 存在，`softDelete` 为仓储能力；**没有对外删除 API**（E.13 也不开放）。
- **ClaimFamily**：无独立表/实体。族 = 相同 `claim_family_id` 的版本序列，读通道 `ClaimRepository.findByFamily(userId, familyId)`。

`ClaimVerificationStatus`（三值，状态机只允许）：

```
needs_review --用户确认--> verified
needs_review --用户拒绝--> rejected
verified     --用户修改--> 新版本 needs_review（旧版本不变）
```

禁止：`rejected → verified`、`verified → verified`（重复确认返回冲突 40906）、任何模型自动置 verified。

`ClaimIdentityStatus`：`confirmed / pending_identity`（来源为配置，非数据库列）。

---

## 3. FactVerification 实际能力（按代码实际，不按命名推断）

**没有名为 FactVerification 的类。** 事实"核验"由以下四件真实实现构成：

| 组件 | 位置 | 能力 |
|---|---|---|
| `ClaimService.confirm(userId, claimId)` | `claim/service/ClaimService.java:335` | 状态机流转 + CAS + 证据前置校验（无证据 42203）+ 身份待定拒绝（42204）+ 审计 |
| `ClaimService.reject(userId, claimId)` | 同上 :380 | 拒绝为终态，不创建证据 |
| `ClaimBatchReviewService.review(...)` | `claim/service/ClaimBatchReviewService.java` | 逐条调用上两者；上限 50；部分成功如实反馈 |
| `ClaimAuditLog`（`Jdbc`/`InMemory`） | `claim/audit/` | 追加式审计（确认/拒绝/修改） |
| `ClaimAdmissionPolicy` | `claim/domain/ClaimAdmissionPolicy.java` | 准入裁决：verified + 非 pending_identity + 最新版本 + 有当前证据 |

**用户可执行的动作（已正式支持）**：提交自述、修改内容（新版本）、确认、拒绝、批量确认/拒绝、证据定位查询。
**用户不可执行（也无 API）**：删除事实、把 rejected 改回 verified、身份确认/解除、合并 ClaimFamily、TTL 关闭。

---

## 4. 已有 API 与页面

### 4.1 端点（`ClaimController` + `ClaimEvidenceController`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/v1/claims` | 分页；`status`、`resumeVersionId` 过滤；页大小上限 100 |
| GET | `/api/v1/claims/{claimId}` | 详情：当前版本 + 全部版本 + 全部证据（含已替代） + `identityStatus/pendingIdentity` |
| POST | `/api/v1/claims` | 提交自述（needs_review，无证据） |
| PUT | `/api/v1/claims/{claimId}/content` | 修改 = 新版本 |
| POST | `/api/v1/claims/{claimId}/confirmation` | 确认 |
| POST | `/api/v1/claims/{claimId}/rejection` | 拒绝 |
| POST | `/api/v1/claims/batch-review` | 批量确认/拒绝 |
| GET | `/api/v1/claims/evidence/{evidenceId}/location` | 证据定位：简历名/版本/页码/段落/char + **上下文文本 + 高亮偏移**；不可定位时给 `failureReason` |

### 4.2 前端

| 项 | 现状 |
|---|---|
| 路由 | `/claims`（`ClaimsView.vue`，693 行）；支持 `?resumeVersionId=` 过滤 |
| 列表 | 内容/类型/状态/版本/来源/创建时间；状态筛选（三态）；多选批量确认/拒绝 |
| 详情抽屉 | 状态提示、内容、类型、来源、状态、身份（原始英文值）、置信度、更新时间、版本链、证据列表（摘录 + 定位文本） |
| 缺失 | ①列表看不到"身份待定"；②证据上下文高亮从未调用（API 已有）；③详情不显示 `claimId/claimFamilyId/创建时间`；④无身份待定工作区；⑤`evidence.locator.paragraph` 为 null 时模板会渲染空串（不报"数据损坏"，但也没有明确文案） |

---

## 5. Evidence 定位能力

- 数据：`claim_evidence.locator` JSON（`page / paragraph / char_start / char_end`）+ `resume_version_id`。
- 规则：`paragraph` **1-based**、可 `null`（E.9-R1/R2）；键必须齐备；`charEnd > charStart`；`evidence_text` 必须与原文区间逐字一致。
- 定位服务：`EvidenceLocationService` 三段校验（版本存在 → 偏移在界 → 逐字一致），成功返回 `contextText`（前后各 160 字符）与 `excerptStartInContext/excerptEndInContext`，**前端可据此高亮，无需拉整份简历**；用户陈述证据如实返回 `locatable=false, failureReason=user_statement`，不伪造简历锚点。

---

## 6. 当前可执行的用户操作（真实）

1. 提交自述事实（needs_review）。
2. 修改事实内容 → 新版本。
3. 单条确认 / 单条拒绝。
4. 批量确认 / 批量拒绝（≤50，逐条独立）。
5. 查看版本链、证据、证据定位上下文。
6. 按状态/按简历版本筛选列表。

---

## 7. 仍然缺少的功能（本轮范围）

| 缺口 | 类型 | 计划 |
|---|---|---|
| 列表项不含身份状态 → 身份待定事实混在"待确认/已确认"里 | 展示缺陷（规则违背风险） | 列表项加 `identityStatus` + `pendingIdentity`（视图层，不改表） |
| 无"身份待定"工作区 | 能力缺失 | 新增只读端点 `GET /claims/pending-identity`（配置驱动，仅返回本人事实） |
| 证据上下文高亮未使用 | 前端未接线 | 详情抽屉接入既有 location API，`<mark>` 高亮 |
| 详情缺 `claimId/claimFamilyId/创建时间` | 展示缺失 | 补字段（全部来自既有 DTO） |
| 段落为 null 的显式文案 | 展示 | 显示"未提供段落定位（E.9-R2 允许）" |
| 身份待定的"确认"按钮 | 已正确禁用 | 保持（后端 42204 兜底） |

**不做**：身份确认/解除 API、ClaimFamily 合并、删除 API、TTL、Claim 增加 CONFLICTING 枚举（conflicting 是 MatchVerdict）。

---

## 8. 测试基线（上一轮结果，未重跑）

- 后端全量：**1141 运行 / 1064 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED**（102 类）。
- 事实层测试类：`ClaimServiceTest`(25)、`ClaimBatchReviewServiceTest`、`ClaimEndpointTest`、`ClaimEvidenceEndpointTest`、`EvidenceLocationServiceTest`、`ClaimConcurrencySafetyTest`、`ClaimServiceExtractionTest`、`MatchAdmissionRegressionTest`、`ClaimAdmissionPolicyTest`、`ClaimDomainTest`、`ClaimEvidenceTest`、`LocatorJsonTest`、`ClaimMigrationStaticCheckTest`、`JdbcClaimRepositoryTest`(BLOCKED)。

---

## 9. 冻结边界

| 项 | 结果 |
|---|---|
| V1–V18 | 18 个文件，SHA-256 与基线一致 |
| V19 | 不存在 |
| ADR-001/002/003 | 未修改（mtime 2026-11-23） |
| `app.persistence.mode` | `memory` |
| `reliable=false` | 未改 |
| Docker | 不可达；未启动、未连接数据库 |

---

## 10. 本轮实施计划

1. 后端：列表项补身份状态；新增身份待定只读端点（配置驱动）；补 `ClaimService.identityOf`。
2. 前端：列表身份标签 + 身份待定卡片；详情补 `claimId/claimFamilyId/创建时间`；证据面板接入 location API（上下文高亮 + 定位完整性文案）；段落 null 明确文案。
3. 测试：服务层（identityOf / pendingIdentityClaims / 隔离）、端点层（列表身份字段、新端点、跨用户）、前端类型检查与构建。
4. 不修改：V1–V18、ADR、表结构、状态机、准入规则、D-1/D-2、审批、持久化配置。

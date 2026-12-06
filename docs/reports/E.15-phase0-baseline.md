# E.15 阶段零：求职材料工作区 — 基线核验报告

- 核验时间：2026-11-30 20:39–20:50（GMT+8）
- 性质：**只读**核验（本轮不修改任何文件）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交，10 项未跟踪）

---

## 1. 结论摘要

| 能力 | 现状 |
|---|---|
| Application CRUD + by-job 幂等 | 已实现（`POST /applications`、`/by-job/{jobId}`、列表、详情） |
| ApplicationVersion（追加/历史/上限/锁） | 已实现（E.7/E.10-C：不可变、50 上限 42211、父行锁、`cause`） |
| 生成材料（`local-template-v1`） | 已实现，准入走 `factsForGeneration`，无事实 422 |
| Claim 引用快照 | 已实现（`generation_claim_refs`，版本级 claimId + evidenceId + role） |
| 审批（创建/批准/作废/消费/审计） | 已实现（E.6-D/E.10-C：content_hash 绑定、单次消费、42210/40911） |
| 前端：列表 / 详情 / 版本抽屉 / 审批面板 | 已实现（`/applications`、`/applications/:id`） |
| **列表缺材料维度** | 只显示申请状态，没有"材料类型 / 当前版本号 / 审批状态" |
| **引用追溯不够深** | 只显示 `claimId / evidenceId / role`，没有事实原文、验证状态、证据定位 |
| **无材料工作区路由** | 只有 `/applications`，没有 `/materials` 别名入口 |

**结论**：材料引擎与审批全部已存在且已验收，本轮**只补展示维度与追溯深度**，不改任何业务规则。

---

## 2. Application

| 端点 | 说明 |
|---|---|
| `POST /api/v1/applications` | 创建（jobId + 可选 resumeVersionId/jobMatchId/kind/content），重复 40908 |
| `POST /api/v1/applications/by-job/{jobId}` | 幂等 create-or-get（E.11；40908 时回读） |
| `GET /api/v1/applications` | 列表（`ApplicationSummary`：id/jobId/resumeVersionId/status/source/createdAt/updatedAt） |
| `GET /api/v1/applications/{id}` | 详情（含 versions、versionCount、versionHistoryLostLikely） |

- `applications` 表**有 `updated_at`**（V15），所以"最近更新时间"是真实字段，可以展示。
- 名称：表里只有 `job_id`，前端通过 `listJobs({pageSize:100})` 映射 `${company} · ${title}`，取不到回退 `职位 #id`。

---

## 3. ApplicationVersion

| 能力 | 实现位置 |
|---|---|
| 追加版本（不可变） | `ApplicationService.editContent` → `store.appendVersion` |
| 版本列表 / 单版本 | `GET /{id}/versions`、`/{id}/versions/{versionId}` |
| 上限 50 / 42211 | `ApplicationMaterialStore` + `JdbcApplicationVersionRepository`（E.10-C / N-8 / N-9） |
| 父行锁协议 | `ApplicationRepository.lockByIdAndUserId`（N-7），三条写路径均已接入 |
| `cause` | V16 既有列，`VersionView` 已下发（`create/user_edit/refine/regenerate`） |

**当前版本判定**：服务端没有"application 级当前指针"，语义是"同一 kind 内 `version_no` 最大者"；`ApprovalService.approve` 用同一口径判定非当前版本（42210）。前端 `latestVersionNo(kind)` 与该口径一致（不是任意推断）。

---

## 4. Claim 引用

- 表 `generation_claim_refs`（V17）：`application_version_id / bullet_index / claim_id / evidence_id / claim_role`。
- 读接口：`GET /applications/{id}/generation-refs?versionId=`（按版本，校验 application 归属）。
- 引用**在版本保存时定格**：`claimId` 是版本级 ID，不会随 Claim 修改而漂移。
- 生成侧：`MaterialGenerationService` → `claimService.factsForGeneration`（D-1 最新版本 + D-2 陈述 + pending_identity 排除），无可用事实 422 且不建版本。
- **缺口**：读接口只给 ID，没有事实原文 / `verificationStatus` / `claimSourceType` / 证据定位。

---

## 5. Approval

| 端点 | 说明 |
|---|---|
| `POST /api/v1/applications/{id}/approvals` | 对指定版本发起批准（非当前版本 42210） |
| `GET /api/v1/applications/{id}/approvals` | 该申请的审批列表 |
| `GET /api/v1/approvals/{id}` | 详情 |
| `GET /api/v1/approvals/{id}/audit` | 审计链 |
| `POST /api/v1/approvals/{id}/void` | 作废 |
| `POST /api/v1/approvals/{id}/consume` | 单次消费（CAS，绑定 content_hash） |

- 状态枚举：`approved / voided / consumed`（+ 过期判定 `expires_at`）。
- 已有语义保持不变：重复批准幂等返回、历史终态重批 40911、拒绝审计 REQUIRES_NEW。
- 前端 `ApprovalPanel` 已实现"仅当前版本可审批 + 状态刷新 + 明示批准≠投递"。

---

## 6. 前端现状

| 页面 | 已有 | 缺 |
|---|---|---|
| `/applications` | 公司·职位、简历版本、申请状态、最近更新、详情 | 材料类型、当前版本号、审批状态 |
| `/applications/:id` | 材料正文编辑/生成、版本历史（cause/generator/审批状态）、版本抽屉（正文 + 引用）、审批面板 | 引用只有 ID；无 `/materials` 入口 |
| 版本抽屉 | 完整正文 + 该版本引用快照 + 审批状态 | 事实原文、验证状态、证据定位 |

---

## 7. 测试基线（上一轮，未重跑）

后端全量 **1156 运行 / 1079 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED**（103 类）。
材料/审批相关：`ApplicationServiceTest`、`ApplicationEndpointTest`、`ApplicationApprovalWorkflowTest`、`ApplicationConsistencyTest`、`ApplicationVersionLockProtocolTest`、`ApprovalServiceTest`、`ApprovalEndpointTest`、`MaterialGenerationServiceTest`、`JdbcApplicationVersionRepository` 系列（BLOCKED）。

---

## 8. 冻结边界

| 项 | 结果 |
|---|---|
| V1–V18 | 18 个，SHA-256 与基线一致 |
| V19 | 不存在 |
| ADR-001/002/003 | 未修改（mtime 2026-11-23） |
| `persistence=memory` / `reliable=false` | 未改 |
| Docker | 不可达，未启动 |

---

## 9. 本轮实施计划

1. **E15-2 列表维度**：新增只读 `MaterialsOverviewService`，为列表补 `jobTitle / company / 各 kind 当前版本号 / 该版本审批状态 / 最近版本时间`（审批一次性读、版本按 application 读并去重，不引入新表）。
2. **E15-6 追溯深度**：新增 `GET /applications/{id}/versions/{vid}/trace`，把"版本自己的引用"与事实/证据合并返回（事实原文、`verificationStatus`、`claimSourceType`、`claimFamilyId`、`claimVersionNo`、证据 `page/paragraph/charStart/charEnd`、`resumeVersionId`）；前端再按需调用 E.13 定位接口看上下文高亮。
3. **E15-1 入口**：新增 `/materials` 别名路由（指向申请列表），并保证职位详情、匹配结果、申请列表三处入口都落到既有 by-job 幂等链路。
4. 不改：版本规则、50 上限、父行锁、审批语义、生成准入、数据库。

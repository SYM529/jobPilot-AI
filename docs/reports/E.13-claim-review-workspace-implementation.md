# E.13 事实库与人工核验工作台 — 实施报告

- 实施时间：2026-11-30 20:10–20:30（GMT+8）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，**0 提交**，10 项未跟踪）
- 环境：JDK 17 / Maven（离线）/ Node + Vite；**Docker 未启动、未连接数据库、未执行 SQL 或 Flyway**
- 备份目录：`backups/E13-20261130T121137Z/`（9 个文件）

---

## 1. 基线核验（详见 `docs/reports/E.13-phase0-baseline.md`）

| 项 | 结论 |
|---|---|
| `FactVerification` 实体 | **不存在**。该概念由 `ClaimService.confirm/reject` + `ClaimBatchReviewService` + `ClaimAuditLog` 实现 |
| Claim 状态机 | 三值 `verified / needs_review / rejected`，仅用户动作驱动；无 `CONFLICTING` |
| ClaimFamily | 无独立表，`claim_family_id` + `findByFamily` 表达 |
| 单条/批量核验 | 已实现（含 CAS + 最新版本守卫 + 审计 + 部分成功反馈） |
| 证据原文定位 | **后端已实现**（上下文 + 高亮偏移）；**前端从未调用** |
| `pending_identity` | 配置驱动（`app.claims.pending-identity-families`）；详情有标记，**列表无标记** |
| 身份待定工作区 | **缺失**（无"列举本人待定族"的接口） |

结论：核验动作与证据追溯均已有正式实现，本轮**只做暴露与整合**，不新增状态、不改状态机、不改准入。

---

## 2. 实际新增功能

### E13-1 事实库工作台（增强既有 `/claims`）
- 列表新增**「身份」列**：`pending_identity` 的事实行显示"身份待定"标签，其余显示"—"。
- 列表项 DTO 新增 `identityStatus` + `pendingIdentity`（**视图层字段，不是数据库列**），逐条来自 `ClaimFamilyIdentityRegistry`。
- 状态筛选（三态）、版本筛选、分页、批量确认/拒绝：均为既有能力，未改语义。

**为什么必须加这两个字段**：在此之前，身份待定的事实会以"待确认"或"已确认"的样子出现在列表里——这正是 E.5 裁决禁止的展示（把待定显示成普通事实/已验证事实）。现在列表与详情口径一致。

### E13-2 事实详情（补字段）
- 新增展示：`claimId`、`claimFamilyId`、`versionNo`、**创建时间**（`createdAt`，真实字段）；保留更新时间（`updatedAt`，真实字段）。
- `identityStatus` 从原始英文值改为中文（"身份已确认 / 身份待定"）。
- 事实原文始终来自服务端 `claimText`，前端不拼接、不改写。

### E13-3 Evidence 原文追溯面板（**接通既有 API**）
- 每条证据新增"查看原文定位"：调用 `GET /api/v1/claims/evidence/{evidenceId}/location`。
- 可定位时展示：简历名称、版本号、页码、段落、字符区间、原文总长度，以及**服务端返回的上下文文本 + 由服务端偏移决定的 `<mark>` 高亮**。
- 不可定位时展示 `locationFailureText(failureReason)`（`user_statement` / `version_not_found` / `offset_out_of_range` / `content_changed`），并保留"已保存的定位元数据"——不猜测、不伪造。
- `paragraph = null` 显示 **"未提供段落定位（允许）"**，不显示"数据损坏"、不折算为 0/1。
- 前端不自行查找高亮位置：切分完全依据 `excerptStartInContext / excerptEndInContext`。

### E13-4 人工核验操作（不新增动作）
- 复用的既有动作：确认、拒绝、批量确认/拒绝、修改（新版本）、提交自述。
- 后端已阻止的动作，前端不伪装：身份待定事实的"确认/拒绝"按钮不渲染，且**后端 `requireIdentityConfirmed` 先于状态检查抛 42204**（本轮新增用例 `pendingIdentityClaimCannotBeConfirmed` 实测）。
- 未新增：身份确认/解除、删除、ClaimFamily 合并、TTL —— 均无正式裁决与数据承载。

### E13-5 身份待定工作区（新增只读端点）
- 新端点 `GET /api/v1/claims/pending-identity`：返回当前账号下**处于 pending_identity 的族各自的最新未删除版本**。
- 页面顶部独立卡片：待定数量、明确警示"不参与正常事实验证、职位匹配和材料生成"、"系统不会自动关闭或确认，也没有设定过期时间"。
- 每条待定事实展示：内容、类型、`claimFamilyId`、版本、进入详情入口。
- **没有任何操作按钮**：不存在"解除待定"，前端不伪造。

### E13-6 与简历版本页面联动
- 既有能力保持：`/resumes/:resumeId` 版本行"关联事实"→ `/claims?resumeVersionId=`（E.12 已建立，本轮未改）。
- 证据定位面板返回 `resumeId/resumeTitle/versionNo`，可作为回溯线索（不自动跳转、不改当前简历版本）。

### E13-7 与匹配/材料生成联动
- **零改动**：未触碰 `ClaimAdmissionPolicy`、`MatchService`、`MaterialGenerationService`、审批链路。
- D-1（同族只取最新版本）与 D-2（`user_statement` 通用事实）由既有 `admitFacts` 统一裁决，本轮未新增任何前端或后端准入判断。
- 材料生成 422 行为未变。

---

## 3. 修改 / 新增文件清单

### 3.1 修改（9 个，全部有备份）

| # | 文件 | 改动摘要 | 行变更 |
|---|---|---|---|
| 1 | `server/.../claim/service/ClaimFamilyIdentityRegistry.java` | 新增 `pendingFamiliesForUser`（default，含"静默为空"风险说明） | 22 |
| 2 | `server/.../claim/service/ConfiguredClaimFamilyIdentityRegistry.java` | 实现待定族列举（全局 / `userId:` 作用域；脏配置跳过） | 51 |
| 3 | `server/.../claim/service/ClaimService.java` | 新增 `identityOf`、`pendingIdentityClaims`（每族最新未删除版本；只读） | 43 |
| 4 | `server/.../claim/web/ClaimDtos.java` | `Item` 加 `identityStatus`/`pendingIdentity` | 16 |
| 5 | `server/.../claim/web/ClaimController.java` | 列表逐条标注身份；新增 `/pending-identity` | 27 |
| 6 | `server/test/.../claim/web/ClaimEndpointTest.java` | Fixture 配置待定族；新增 4 例 + 种入辅助 | 117 |
| 7 | `server/test/.../claim/service/ClaimServiceTest.java` | 新增 5 例（identityOf / 工作区 / 作用域 / 隔离 / 软删除） | 85 |
| 8 | `web/src/api/claims.ts` | `ClaimItem` 加身份字段；`listPendingIdentityClaims`；`paragraph` 改为可空 | 21 |
| 9 | `web/src/views/ClaimsView.vue` | 身份待定卡片、身份列、详情补字段、证据定位面板与高亮 | 229 |

### 3.2 新增文件

本阶段**未新增任何文件**（无新表、无新实体、无新控制器）。新端点落在既有 `ClaimController` 内。

---

## 4. 备份与 SHA-256

目录：`backups/E13-20261130T121137Z/`（9 文件，未覆盖历史备份）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `ClaimFamilyIdentityRegistry.java` | `a0d91fa42af3e103155addb1e5c5e9f14717383b3ea296e276691bfac2b9da9e` | `a6edf7de01bd4c66c1fe9c00078d71b9c06bb8a51c87d120925e8a1f753e058b` |
| `ConfiguredClaimFamilyIdentityRegistry.java` | `4ff06059dad0bd6ee750f673bfa5ae191415d17ea00cb328f0bd49da1af493f5` | `d3e74c9f2988b61ad1ba63189ae4c4129dfcc3c88d01fa31e08b39c871821692` |
| `ClaimService.java` | `4c3c260f79c43490ec476c594fa1e07f76a2ef824bc581812113d6fcd30b03d2` | `812024ffbba6a1364c24b7c5aaf6bf7dc881b988fad08719c23eaccfd01fdea2` |
| `ClaimDtos.java` | `84fe5465e3f29a9afc1f55e70987d4fe30329f6538553e3044d7fbd17a66f282` | `e62f24b8feeaecd0da8c440cf845b80911664e4ea1b301bb3ed2f38ab143c9e9` |
| `ClaimController.java` | `65e075ef56ae0da0d409ebd10e970a43fad833eac13d410a5883a8578ebe7064` | `6d3cde7fe94f667531af25cf4338a6824d9e14307a7154417d74cec2ef5a0792` |
| `ClaimEndpointTest.java` | `ea8737e3dc06fbb9e6417cc3404582fcbe628d6445edd1ce1c7afbf45ec46725` | `186cf9d765cd1fd78b9f7b59578eccf337f65bb754cd6ccacaa6414db009996d` |
| `ClaimServiceTest.java` | `78acc200b00f8469fa952c85a5bafa748d5d5cd4515429e5d1ea7cb401b9ccd7` | `827280194dcc0d7a2b223386b45572268a5b4097ea443a95c28eca501ffa023b` |
| `claims.ts` | `15e2d231bacf9b9c108181ff7cea865fab250398c90eae5d002e531c7c8543c1` | `8156c500ac8473196e93a345a3a1cb48ac48a83da1bb2c5aeb9d584603b713c4` |
| `ClaimsView.vue` | `2ba22b05fce22e929a89466fd075d3f6d17e3e37b37c58221aa775984cea88c1` | `82d978b386a577713f4f3b1b3920b6ac5aee2be73339a3ed890498ab012fd7a7` |

---

## 5. 新增 API

### 5.1 列表项字段扩展（加性）`GET /api/v1/claims`

```json
{
  "code": 0,
  "data": {
    "items": [
      {
        "claimId": "cl_ab12_1",
        "claimFamilyId": "cf_ab12",
        "versionNo": 1,
        "claimType": "skill",
        "claimText": "熟悉 Java 与 Spring Boot",
        "sourceType": "ai_extracted",
        "verificationStatus": "needs_review",
        "identityStatus": "pending_identity",
        "pendingIdentity": true,
        "createdAt": "2026-11-30T12:10:00Z"
      }
    ],
    "page": 1, "pageSize": 20, "total": 1, "totalPages": 1
  }
}
```

未配置待定族的用户看到的 `identityStatus` 恒为 `confirmed`、`pendingIdentity` 恒为 `false`（与既有默认语义一致）。

### 5.2 `GET /api/v1/claims/pending-identity`（**本轮新增，只读**）

```http
GET /api/v1/claims/pending-identity
Authorization: Bearer <token>
```

```json
{
  "code": 0,
  "message": "ok",
  "requestId": "…",
  "data": [
    {
      "claimId": "cf_pending_a_v2_7",
      "claimFamilyId": "cf_pending_a",
      "versionNo": 2,
      "claimType": "skill",
      "claimText": "新版待核实内容",
      "sourceType": "resume_parsed",
      "verificationStatus": "needs_review",
      "identityStatus": "pending_identity",
      "pendingIdentity": true,
      "createdAt": "2026-11-27T12:00:00Z"
    }
  ]
}
```

- 语义：**每族只返回最新未删除版本**；软删除不出现；严格按 userId 隔离；无待定族时返回 `[]`。
- 错误：未认证 401 `40101`。
- 路径为字面量，优先于 `/claims/{claimId}`（有用例守住）。
- **不提供**：解除待定、确认身份、TTL 关闭。

### 5.3 证据定位（既有，本轮首次被前端使用）

`GET /api/v1/claims/evidence/{evidenceId}/location` → `locatable/contextText/excerptStartInContext/excerptEndInContext/failureReason/resumeTitle/versionNo/locator`。契约未变。

---

## 6. 页面与路由

| 路由 | 页面 | 本轮变化 |
|---|---|---|
| `/claims` | `ClaimsView.vue` | 新增身份待定卡片、身份列、详情字段、证据定位面板 |
| `/claims?resumeVersionId=N` | 同上 | 既有过滤（E.12 联动入口），行为未变 |
| `/resumes/:resumeId` | `ResumesView.vue` | **未改**（E.12 的"关联事实"入口继续可用） |

---

## 7. Claim 状态映射（严格按真实模型，不新增状态）

| 模型事实 | 界面展示 | 可执行动作 |
|---|---|---|
| `verificationStatus=verified` 且 `identityStatus=confirmed` | 已确认（绿） | 可消费（匹配/生成）；可修改为新版本 |
| `verificationStatus=needs_review` 且 `identityStatus=confirmed` | 待确认（橙） | 确认 / 拒绝 / 修改 |
| `verificationStatus=rejected` | 已拒绝（灰） | 终态；只能新建版本 |
| `identityStatus=pending_identity`（任意状态） | **身份待定（黄）** + 顶部独立卡片 | **只读**：不能确认/拒绝（后端 42204），修改按钮禁用 |
| 历史版本（非族内最新） | 版本链中展示，标"当前"的为最新 | 不能审核覆盖（后端 40906 / `superseded_by_new_version`） |
| `MatchVerdict=conflicting` | 只出现在匹配报告 | **不是** Claim 状态，未在事实库伪造 |

---

## 8. Evidence 追溯规则

1. 证据文本、定位四要素、`resume_version_id` 全部取自证据行（历史快照），不使用当前 Claim 内容替换。
2. `paragraph` 1-based；`null` → "未提供段落定位（允许）"；**绝不显示为 0 或"数据损坏"**。
3. `page=null` → "页码未标注"（Q-25 未裁决，不推测页码）。
4. 高亮区间只由 `excerptStartInContext/excerptEndInContext` 决定；不可定位时不渲染高亮。
5. 已被替代的证据显示"已被替代，仅用于追溯"，仍可定位（历史快照不可变）。
6. 用户陈述证据 `locatable=false, failureReason=user_statement`，不伪造简历锚点。
7. 前端类型 `paragraph` 已由 `number` 改为 `number | null`（此前类型与真实契约不符，会误导"一定有段落"）。

---

## 9. FactVerification 调用链（实际代码）

```
POST /api/v1/claims/{id}/confirmation
  └─ ClaimController.confirm → ClaimService.confirm
       ├─ requireClaim(userId, claimId)                 404 40407（跨用户不泄露）
       ├─ requireIdentityConfirmed(family)              42204（pending_identity 整族排除）
       ├─ 状态必须 needs_review                          40906
       ├─ auditLog.record(CLAIM_CONFIRM, snapshot, ...)  审计（事务内）
       ├─ user_statement → 生成 user_statement 证据
       │  其他来源 → hasCurrentEvidence 否则 42203
       └─ compareAndSetStatusIfLatestVersion(needs_review→verified)
            0 行 → 40906（并发/已有新版本，事务回滚）

POST /api/v1/claims/batch-review
  └─ ClaimEvidenceController.batchReview → ClaimBatchReviewService
       逐条调用上一个方法（独立事务），部分成功如实反馈

GET /api/v1/claims/evidence/{evidenceId}/location
  └─ ClaimEvidenceController.locate → EvidenceLocationService（只读，三段校验）
```

本轮**未修改**上述任何状态机、事务、审计代码；仅新增只读查询与视图字段。

---

## 10. `pending_identity` 处理方式

| 维度 | 处理 |
|---|---|
| 唯一来源 | `ClaimFamilyIdentityRegistry`（配置 `app.claims.pending-identity-families`），**不从文本/置信度推断** |
| 列表 | 逐条标注 `identityStatus` + `pendingIdentity`，不再混同"待确认/已确认" |
| 工作区 | 新端点只列举本人待定族的最新版本；**只读** |
| 确认 | 后端 42204 先于状态检查，前端按钮不渲染（双保险） |
| 关闭 / TTL | **不实现**：不自动关闭、不设过期时间 |
| 身份确认 API | **不实现**：无裁决、无数据承载 |
| ClaimFamily 合并 | **不实现** |
| 匹配 / 生成 | 既有 `ClaimAdmissionPolicy` 整族排除，未改 |

**已知风险（诚实标注）**：`ClaimFamilyIdentityRegistry.pendingFamiliesForUser` 是 default 方法（返回空）。生产实现已覆盖；若未来换成不覆盖该方法的实现，工作区会恒为空——属"可见的空"，不会显示错误事实，但会被用户理解为"没有待定事实"。已在接口 javadoc 与报告中标注。

---

## 11. D-1 / D-2 遵循情况

| 裁决 | 遵循证据 |
|---|---|
| **D-1**（同族只取最新版本） | 未修改 `admitFacts` / `compareAndSetStatusIfLatestVersion`；工作区按 `version_no` 取最大值只用于**展示**，不参与消费决策；`MatchAdmissionRegressionTest` 16 例、`ClaimServiceTest` 30 例全 PASS |
| **D-2**（`user_statement` 为通用事实） | 未修改 `factsForResumeVersion` / `factsForGeneration`；新增路径不涉及证据收集 |
| `pending_identity` 排除 | `ClaimAdmissionPolicy` 与 `ApplicationConsistencyTest` 既有用例未动且通过 |
| 材料生成 422 | `MaterialGenerationService` 未改；前端无任何"补事实绕过"的入口 |

`ClaimAdmissionPolicy.java`、`ClaimBatchReviewService.java`、`EvidenceLocationService.java`、`JdbcClaimAuditLog.java` 的 mtime 均早于本轮窗口（11-27 / 11-28 / 11-29），未被修改。

---

## 12. 租户隔离证据

| 层 | 证据 |
|---|---|
| 认证 | `CurrentUserProvider.requireCurrentUserId()`；`pendingIdentityWorkspaceRequiresAuthAndKeepsLiteralPath` 断言匿名 401 |
| 列表 | `ClaimRepository.findByUserId(userId, query)` 带 `user_id`；身份标注只读端口，不参与筛选 |
| 详情 | `requireClaim(userId, claimId)` → 跨用户 404 40407（既有用例） |
| 工作区 | `findByFamily(userId, family)`；用例 `pendingIdentityWorkspaceListsOnlyOwnPendingFamilies` 断言 OWNER 看不到 OTHER 的待定事实，反之亦然 |
| 证据定位 | `findByEvidenceIdAndUserId` + 版本 `findByIdAndUser` 双租户校验 |
| 批量 | 逐条经 `ClaimService`，跨用户条目返回 40407 失败项 |

---

## 13. 测试统计

命令：`cd jobpilot/server && ./mvnw -o test`（2026-11-30 20:27 前后）

| 指标 | 数值 |
|---|---|
| 测试类 | 102 |
| 运行 | **1150** |
| **PASS** | **1073** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | 77 |
| BLOCKED（真实库） | **77** |
| NOT_RUN | 见 §15 |

与上一轮（1141 / 1064 / 0 / 0 / 77）相比：**+9 运行、+9 通过**，跳过数不变。

新增用例明细：

| 测试类 | 用例数 | 结果 | 覆盖点 |
|---|---|---|---|
| `ClaimEndpointTest` | 15（**+4**） | 15 PASS | 列表身份标注（`confirmed` vs `pending_identity`）、工作区只返回本人最新版本、字面量路径未被 `/{claimId}` 抢走 + 匿名 401、待定事实确认 42204 |
| `ClaimServiceTest` | 30（**+5**） | 30 PASS | `identityOf` 只按配置判定、`userId:` 作用域、工作区每族取最新且不受他人影响、未配置时为空、软删除排除 |

关键断言摘录：

- `listCarriesIdentityStatus`：`byId[normal].identityStatus == "confirmed"`、`pendingIdentity == false`；`byId[pending].identityStatus == "pending_identity"`、`pendingIdentity == true`。
- `pendingIdentityWorkspaceListsOnlyOwnPendingFamilies`：OWNER 列表只有 1 条且为 v2（旧版不出现）、响应体不含他人文本；OTHER 只看到自己的 1 条。
- `pendingIdentityClaimCannotBeConfirmed`：HTTP 422 + `code=42204`。
- `pendingIdentityClaimsReturnsLatestPerFamilyAndIsTenantScoped`：`extracting(claimId)` 精确等于 `{v2, cl_pb_v1}`，且 `doesNotContain(v1)`。
- `pendingIdentityClaimsSkipsDeleted`：`deletedAt != null` 的族不出现在工作区。

### 前端验证

| 项 | 结果 |
|---|---|
| `npx vue-tsc --noEmit` | **PASS** |
| `npm run build` | **PASS**（`✓ built in 1.83s`） |
| 前端自动化测试 | **NOT_RUN**（无框架，禁止新增依赖） |
| 浏览器交互 | **NOT_RUN**（需后端 + MySQL） |

---

## 14. BLOCKED

| 项 | 原因 |
|---|---|
| 77 例真实 JDBC 用例（含 `JdbcClaimRepositoryTest`） | Docker 不可达；**未把 SKIPPED 计为 PASS** |
| `pending-identity` 端点在大数据量下的查询代价 | 每族一次 `findByFamily`；族数量级由配置决定（通常个位数），但未在真实库测量 |
| `claim_evidence` 按 `resume_version_id` 的索引命中 | 需 `EXPLAIN` |

---

## 15. NOT_RUN

| 项 | 说明 |
|---|---|
| 浏览器端页面行为（身份卡片、定位高亮渲染） | 需后端 + MySQL |
| 证据定位的前端高亮在真实长文本下的排版 | 同上（未做视觉验证） |
| 前端组件/API 自动化测试 | 无框架 |

---

## 16. V1–V18 哈希核验

**18/18 与基线一致**（前 12 位，排序后）：

```
2a86579f53a2 47b1a6eb12b0 604febdb27ef 60cfdfd9df6d 7643f6def0b8 7cd1fe64dcc3
8f8200e3a7dc 9a78bb865296 9c1fbb91c2d4 b6b98e2d3db6 b90002ece85a c2dd81bc1e09
cf3c32564868 d8b6c228da4a d8d90da19cc3 e8b0f9c94ded f53cc1c49b01 f71eada25247
```

## 17. V19 检查

迁移目录仍 **18 个文件**，无 `V19*`。

## 18. ADR 冻结核验

| ADR | SHA-256（前 12 位） | mtime |
|---|---|---|
| ADR-001 | `a389d693ae07` | 2026-11-23 |
| ADR-002 | `4891502b55cf` | 2026-11-23 |
| ADR-003 | `8082a60bc71e` | 2026-11-23 |

未修改。

## 19. Git 与配置状态

- 分支 `main`，`HEAD` 不存在（**0 提交**），10 项未跟踪；本轮**未提交、未推送**。
- `app.persistence.mode: memory`（`application.yml:38`）未改；`reliable=false`（`ApprovalController` 的 `in_memory` 标注）未改。
- `pom.xml`、`package.json` 未修改（无新依赖）。
- Docker：`docker info` 返回 `failed to connect ... dockerDesktopLinuxEngine`，**未启动**；本轮未连接任何数据库、未执行 SQL/Flyway。

---

## 20. 尚未解决的问题

| 编号 | 问题 | 影响 | 建议 |
|---|---|---|---|
| R-1 | 77 例真实库用例仍 BLOCKED | 事实层 SQL 行为未经真实库验证 | 授权 Docker 后先跑 `JdbcClaimRepositoryTest` + `EXPLAIN` |
| R-2 | 身份待定工作区依赖配置列举；`pendingFamiliesForUser` 为 default | 换实现若不覆盖会恒为空 | 未来 family 表落地时一并替换，并加契约测试 |
| R-3 | 无"解除待定 / 确认身份"能力 | 用户只能等运维改配置 | 需正式裁决（含数据承载），本阶段仅只读 |
| R-4 | 无 Claim 删除 / ClaimFamily 合并 | 与 E.5 现状一致 | 属产品规则缺口，不擅自开放 |
| R-5 | 证据高亮未做真实长文本视觉验证 | 排版风险未知 | 浏览器联调时验证 |
| R-6 | `pending-identity` 端点无分页 | 若待定族极多，响应会变大 | 族数量由配置控制；若未来放开需加分页 |

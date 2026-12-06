# E.14 职位匹配工作台 — 实施报告

- 实施时间：2026-11-30 20:23–20:45（GMT+8）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，**0 提交**，10 项未跟踪）
- 环境：JDK 17 / Maven（离线）/ Node + Vite；**Docker 未启动、未连接数据库、未执行 SQL 或 Flyway**
- 备份目录：`backups/E14-20261130T122515Z/`（8 个文件）

---

## 1. 基线核验（详见 `docs/reports/E.14-phase0-baseline.md`）

| 项 | 结论 |
|---|---|
| 匹配引擎 / 评分 | 已实现，确定性规则；`MatchReport` 在领域边界把分数规范到 1 位小数（HALF_UP） |
| 匹配 API | 已实现：创建 / 分页历史 / 详情 |
| 五类 verdict | 已实现，**逐条要求**都有 verdict（不是只有整体） |
| 证据与 Claim 追溯字段 | 后端已下发 `claimId/claimFamilyId/evidenceId/verificationStatus/claimVersionNo/claimSourceType`，**前端只展示了 claimId（且仅陈述类）** |
| 证据原文定位 | 已实现（复用 E.13 location API + 上下文高亮） |
| 材料生成入口 | 已实现（`/applications?createJobId=` → `POST /applications/by-job/{jobId}` 幂等） |
| **简历版本自动选择** | **违背 E14-1**：选中简历后自动取 `versionNo` 最大者 |
| **历史/详情缺名称** | `Summary`/`Detail` 只有 id，历史表只能显示 `#7`、`版本 #11` |

结论：匹配内核齐备，本轮是**一处违规修正 + 两处真实补齐**，`MatchingEngine`、`MatchWeights`、`OverallVerdictAggregator`、`ClaimAdmissionPolicy` **一行未改**。

---

## 2. 新增功能

### E14-1 匹配工作台（沿用 `/matches`）
- 简历 → 版本：**不再自动选中任何版本**。选中简历后只加载版本列表，并提示"该简历的当前版本是 vN，请自行确认要使用哪个版本——系统不会替你选"。
- 未选职位/简历/版本时"开始匹配"按钮禁用（`readyToMatch`），与后端 4 项校验形成双保险。

### E14-3 / E14-6 结果与历史带名称
- 新端点字段（加性）：
  - `GET /matches` → `jobTitle / resumeId / resumeVersionNo / resumeTitle`
  - `GET /matches/{id}`、`POST /matches` → `jobTitle / resumeTitle`
- 页面：报告头新增"职位 × 简历（vN）× 生成时间"一行；历史表由"职位 ID / 简历版本 ID"改为"职位名 / 简历名 · vN"，取不到时回退 `职位 #id` / `简历版本 #id`（**不用 id 冒充标题**）。

### E14-5 Claim / Evidence 追溯增强
- 证据行在原文片段与字符区间之外，新增：`claimId`、`claimFamilyId`、`claimVersionNo`、`verificationStatus`、`claimSourceType`（简历解析/AI 抽取/本人陈述）、`evidenceId`。
- 证据定位对话框中段落号改为 `paragraphText()`：`null` 显示"未提供段落定位（允许）"，不再出现"第 null 段"。

### 保持不变（有意不改）
- 分数与 verdict 全部来自服务端；前端不计算、不重排、不补证据。
- `insufficient_evidence` 与 `not_matched` 分别显示与计数，未合并。
- 材料生成入口仍走 `ensureApplicationForJob`（by-job 幂等），无自动生成/批准/投递。

---

## 3. 修改文件清单（8 个）

| # | 文件 | 改动摘要 | 真实 churn |
|---|---|---|---|
| 1 | `server/.../match/api/MatchViews.java` | `Summary` 加 4 个展示字段 + `withNames`；`Detail` 加 `jobTitle/resumeTitle` + `withNames` | 45 |
| 2 | `server/.../match/web/MatchController.java` | 注入 `MatchNamingService`，三个端点返回前装配名称 | 16 |
| 3 | `server/.../match/config/MatchConfiguration.java` | 新增 `matchNamingService` Bean | 15 |
| 4 | `server/.../match/service/MatchService.java` | 仅 `toDetail` 的 `Detail` 构造补两个 `null`（名称由上层装配），**评分链路零改动** | 6 |
| 5 | `server/test/.../match/web/MatchEndpointTest.java` | Fixture 补简历替身与命名 Bean；新增 2 例（名称装配 / 取不到时留空） | 83 |
| 6 | `server/test/.../auth/web/AuthUnconfiguredHttpTest.java` | Fixture 补 `MatchNamingService`（该切片引入 `MatchController`） | 10 |
| 7 | `web/src/api/matches.ts` | `MatchSummary/MatchDetail` 加名称字段；`MatchEvidence` 加 `claimVersionNo/claimSourceType`；`scoreTotal` 改为可空 | 21 |
| 8 | `web/src/views/MatchesView.vue` | 取消自动选版本、报告/历史显示名称、证据追溯字段、段落 null 文案 | 100 |

## 4. 新增文件清单（2 个）

| 文件 | 行数 | 作用 |
|---|---|---|
| `server/.../match/service/MatchNamingService.java` | 123 | 只读名称装配（租户内查询 + 请求内去重） |
| `server/test/.../match/service/MatchNamingServiceTest.java` | 205 | 名称解析、去重（计数装饰器）、租户隔离、空页短路 |

---

## 5. 备份与 SHA-256

目录：`backups/E14-20261130T122515Z/`（8 文件，未覆盖历史备份）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `MatchViews.java` | `0aea2446af930449bf13bf50b42a8b3d95c9ed2973d68349049d1e1f56a677e7` | `018dbf58b3d78b72f2ad89ce0e792f48ee643f1cee0470a2ce9ed9b8433746a7` |
| `MatchController.java` | `8241e1f987216e03c58e3b59a1036ab1cac71a7982c5c0b02da2c50c13a4e7bf` | `2e227f20793f8eb79af4e34ddbb23ad40677a695e2adff6f2496d4de13456c49` |
| `MatchConfiguration.java` | `0940007258ccda9eb23fa7a4befd03c0bf1e69b105d02feba5076e6c90f76f20` | `17ec18829fa8d3ae6f2d37c6c051aa6c951f97167341d5c1461ce8e5b1f9501c` |
| `MatchService.java` | `3b54f6055895fff7b0c44eb33aa22f51990ae3eac9f4c8caab2d9abb7491e3d0` | `d390db6a1aa41fe207e52c2b9bba9783216dccfd10136fa6135d7822253de49d` |
| `MatchEndpointTest.java` | `80173f47b54863a3c6c824381c30a3b4a75690bef5761be19d9625814a6b9812` | `55fcb075e58b894cd686b40301f09a7f952409ae0b9be521a52b23fe03f44f15` |
| `AuthUnconfiguredHttpTest.java` | `07903e2a359bbfec7421e5a97bd2da435274d61151b6bcc890092b4517511dd4` | `5323994d304c44241b221108194cd0fb86807fd574ba083ab5b434aed9dd3260` |
| `matches.ts` | `33b40ca7bef33916d4e874d9cb6c1ab2e01d8f400aabfd31273391de414c8715` | `4aef97889df5271a12afb54f32d8419a71646752e6aa9986d55af18ce769a6a7` |
| `MatchesView.vue` | `1adc46dc2593d76e8fc1826274b38094db0b3e29cef8d7912fe6e934e4c419fc` | `873b17c38dee4d3217a726ce6ac33743fc4da8d4600d2e108a084de5d772b208` |

新增文件（无 BEFORE）：

| 文件 | SHA-256 |
|---|---|
| `MatchNamingService.java` | `49dd3677906d6185e7fcca48c14e64a5216137cb3c4f5295f954d6b98fd0ff2d` |
| `MatchNamingServiceTest.java` | `11dc830daf4efded29bca6c63f183e03708f55223b4021a0619ff15a2c899531` |

> **行尾说明（如实记录）**：仓库内文件行尾本就不统一（`MatchService/MatchEndpointTest/AuthUnconfiguredHttpTest/matches.ts` 为 CRLF，`MatchController/MatchConfiguration/MatchesView.vue` 为 LF）。实施过程中这 4 个 CRLF 文件一度被改写成 LF，造成整文件 diff；已**全部还原为 CRLF**，上表 AFTER 哈希与 churn 均为还原后的真实值（用 `diff --strip-trailing-cr` 统计）。

---

## 6. 新增 API / 字段（全部加性，无新端点）

### 6.1 `GET /api/v1/matches`（字段扩展）

```json
{
  "code": 0,
  "data": {
    "items": [
      {
        "id": 12,
        "jobId": 3,
        "jobTitle": "后端工程师",
        "resumeId": 1,
        "resumeVersionId": 11,
        "resumeVersionNo": 1,
        "resumeTitle": "张三-后端-2026",
        "scoreTotal": 72.5,
        "verdict": "matched",
        "modelVersion": "match-v1",
        "weightConfigVersion": "w1",
        "createdAt": "2026-11-30T12:20:00Z"
      }
    ],
    "page": 1, "pageSize": 20, "total": 1, "totalPages": 1
  }
}
```

- `jobTitle / resumeTitle` 取不到（资源已删除或不属于当前用户）时为 `null`；`resumeId / resumeVersionNo` 同理。
- **不会**用 id 字符串冒充标题，也**不会**返回他人资源标题（查询全部带 `user_id`）。

### 6.2 `GET /api/v1/matches/{matchId}`、`POST /api/v1/matches`（字段扩展）

`data.jobTitle`、`data.resumeTitle` 新增；`data.report.*` 原样不变（分数、verdict、逐条明细、证据）。

### 6.3 错误码（沿用既有，未新增）

| 场景 | HTTP | code |
|---|---|---|
| 未认证 | 401 | 40101 |
| 简历/版本/职位不存在或跨用户 | 404 | `40403` / `40404` / `40405` |
| 匹配记录不存在或跨用户 | 404 | `40406` |
| CA 未配置、AI 不可用 | 503 | `50301` |
| JD 为空 / 未提取到可匹配要求 | 422 | `42201`（BUSINESS_ERROR） |
| 参数非法（page/pageSize/请求体） | 400 | `40001` |

---

## 7. 前端路由与页面

| 路由 | 页面 | 本轮变化 |
|---|---|---|
| `/matches` | `MatchesView.vue` | 版本必须显式选择；报告头显示职位/简历/版本/时间；历史表显示名称；证据行显示 Claim 追溯；段落 null 文案 |
| `/applications?createJobId=…` | `ApplicationsView.vue` | **未改**（材料入口既有链路） |

---

## 8. 匹配调用链（未改动）

```
POST /api/v1/matches {resumeId, resumeVersionId, jobId}
 └─ MatchController.create → namingService.enrich( matchService.create(...) )
      └─ MatchService.create
           ├─ jobs.findByIdAndUserId(jobId, userId)              404（租户）
           ├─ evidenceSource.load(userId, resumeId, versionId)   404（简历/版本三元组校验）
           │    └─ claimService.factsForResumeVersion(...)       准入（D-1/D-2/pending_identity）
           ├─ RequirementExtractor.extract(jd)                   503 不伪成功
           ├─ MatchingEngine.evaluate(...)                       ← 评分与 verdict 唯一来源
           └─ JobMatchRepository.insert + MatchReportCodec
```

本轮只在**最外层**加了一层只读名称装配（`namingService.enrich`），它不参与上述任何一步。

---

## 9. 评分来源（未改动）

- 唯一来源：`MatchingEngine` + `MatchWeights` + `MatchReport.SCALE` 规范化（1 位小数，HALF_UP）。
- 前端 `scoreTotal.toFixed(1)` 只是把**已经规范到 1 位小数**的值按原精度显示，不产生新的舍入。
- `scoreTotal === null` 时显示"无法计算"并解释"没有任何要求得到可评估证据"，**不显示 0 分**。

---

## 10. 五类 verdict 展示映射（语义未改）

| verdict | 界面分组标题 | 说明文案 |
|---|---|---|
| `matched` | 已满足 | 证据支持匹配 |
| `partially_matched` | 部分满足 | 部分要求有证据支持 |
| `not_matched` | 不满足（有明确相反证据） | 明确相反证据，不是"没看到" |
| `insufficient_evidence` | 证据不足（不代表不具备） | 单独计数，**不计入不满足** |
| `conflicting_evidence` | 证据冲突（需人工确认） | 系统不替你判断哪条为真 |

`MatchReportSummary` 的五类计数分别展示，未做任何合并。

---

## 11. Claim / Evidence 追溯

| 展示项 | 来源 |
|---|---|
| 原文片段 + 字符区间 | `MatchViews.Evidence.text/startOffset/endOffset`（历史快照） |
| claimId / claimFamilyId / claimVersionNo / verificationStatus / claimSourceType | 同上（本轮首次在界面展示） |
| evidenceId | 同上 |
| 页码 / 段落 / 字符区间 / 上下文高亮 | E.13 `GET /claims/evidence/{id}/location`（只读，服务端偏移驱动） |
| 用户陈述 | `locatable=false, failureReason=user_statement`，显示 Claim 追溯，不伪造简历锚点 |

前端**不做**任何 Claim 准入判断，也不把 `pending_identity` 伪装成已验证（准入在服务端整族排除，证据根本不会出现）。

---

## 12. 简历版本选择与校验

| 层 | 行为 |
|---|---|
| 前端 | 选简历只加载版本；**不自动选中**；提示"当前版本 vN，请自行确认"；未选版本按钮禁用 |
| 后端 | `resumes.findByIdAndUserId(resumeId, userId)` → 404；`versions.findByIdAndResumeAndUser(versionId, resumeId, userId)` → 404（版本必须属于该简历且属于该用户）；请求体无 userId 通道 |

---

## 13. 材料生成衔接

- 报告内按钮：`/applications?createJobId={jobId}&resumeVersionId=…&matchId=…`
- `ApplicationsView` 消费 `createJobId` → `ensureApplicationForJob` → `POST /applications/by-job/{jobId}`（E.11 幂等）
- 之后沿用既有 Claim 准入 → `local-template-v1` 规则模板生成 → 版本 → 人工审批。
- **无**自动生成、自动批准、自动投递；匹配 `matched` 不被解释为"所有 Claim 已验证"。

---

## 14. 租户隔离证据

| 层 | 证据 |
|---|---|
| 认证 | `CurrentUserProvider.requireCurrentUserId()`；匿名 401（既有用例） |
| 匹配创建 | job 与 resume/version 三处查询全部带 userId（见 §8） |
| 历史/详情 | `findByIdAndUserId` / `findByUserId`；跨用户 404 `40406` |
| 名称装配 | 三次查询均带 userId；取不到 → `null`（用例 `resultsOmitUnknownNames` + `enrichPageDoesNotLeakForeignNames` 断言不泄露、不冒充） |
| 证据定位 | E.13 既有双租户校验（未改） |

---

## 15. 测试统计

命令：`cd jobpilot/server && ./mvnw -o test`（2026-11-30 20:41 前后）

| 指标 | 数值 |
|---|---|
| 测试类 | 103 |
| 运行 | **1156** |
| **PASS** | **1079** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | 77 |
| BLOCKED（真实库） | **77** |
| NOT_RUN | 见 §17 |

与上一轮（1150 / 1073 / 0 / 0 / 77）相比：**+6 运行、+6 通过**。

新增用例：

| 测试类 | 用例数 | 结果 | 覆盖点 |
|---|---|---|---|
| `MatchNamingServiceTest` | 4（新增） | 4 PASS | 名称填充且分数/判定原样；**同页去重**（`findByIdCalls == 1`）；他人资源 → 全 null；空页短路不发查询 |
| `MatchEndpointTest` | 14（**+2**） | 14 PASS | POST/GET 均带 `jobTitle/resumeTitle/resumeVersionNo`；资源缺失时字段为 null |

关键断言摘录：

- `enrichPageFillsNamesAndKeepsScores`：`jobTitle == "后端工程师"`、`resumeVersionNo == 1`、`scoreTotal` 仍为 72.5、`verdict` 仍为 `matched`。
- `enrichPageQueriesEachEntityOnce`：三条记录同一职位 → `jobs.findByIdCalls == 1`。
- `enrichPageDoesNotLeakForeignNames`：他人 job/resume → `jobTitle/resumeTitle/resumeVersionNo` 全 `null`，分数与判定不受影响。
- `resultsCarryNames`（HTTP）：`$.data.jobTitle == "后端工程师"`、`$.data.resumeTitle == "张三-后端-2026"`；历史首项同样带名称与 `resumeVersionNo=1`。
- `resultsOmitUnknownNames`（HTTP）：`$.data.resumeTitle` 与 `$.data.items[0].resumeVersionNo` 均为 `null`。

### 前端验证

| 项 | 结果 |
|---|---|
| `npx vue-tsc --noEmit` | **PASS** |
| `npm run build` | **PASS**（`✓ built in 1.85s`） |
| 前端自动化测试 | **NOT_RUN**（无框架，禁止新增依赖） |
| 浏览器交互 | **NOT_RUN**（需后端 + MySQL） |

---

## 16. BLOCKED

| 项 | 原因 |
|---|---|
| 77 例真实 JDBC 用例（含 `JdbcJobMatchRepositoryTest`） | Docker 不可达；**未把 SKIPPED 计为 PASS** |
| 名称装配在真实库上的查询代价（含索引命中） | 需 MySQL；当前实现为去重后主键查询，最坏 O(页大小) |

## 17. NOT_RUN

| 项 | 说明 |
|---|---|
| 浏览器端页面行为（版本必须手选、历史名称、证据追溯行） | 需后端 + MySQL |
| 真实 AI 服务下的匹配（503 分支之外的成功路径） | 未启动 AI 服务 |
| 前端组件/API 自动化测试 | 无框架 |

---

## 18. V1–V18 哈希核验

**18/18 未变**（前 12 位，排序后）：

```
2a86579f53a2 47b1a6eb12b0 604febdb27ef 60cfdfd9df6d 7643f6def0b8 7cd1fe64dcc3
8f8200e3a7dc 9a78bb865296 9c1fbb91c2d4 b6b98e2d3db6 b90002ece85a c2dd81bc1e09
cf3c32564868 d8b6c228da4a d8d90da19cc3 e8b0f9c94ded f53cc1c49b01 f71eada25247
```

## 19. V19 检查

迁移目录仍 **18 个文件**，无 `V19*`。

## 20. ADR 检查

`ADR-001 a389d693ae07`、`ADR-002 4891502b55cf`、`ADR-003 8082a60bc71e`，mtime 均为 2026-11-23，未修改。

## 21. Git 状态

分支 `main`，`HEAD` 不存在（**0 提交**），10 项未跟踪；本轮未提交、未推送。`pom.xml` / `package.json` 未修改（无新依赖）。`persistence=memory`、`reliable=false` 未改。Docker 未启动，未连接数据库，未执行 SQL/Flyway。

---

## 22. 未解决问题

| 编号 | 问题 | 影响 | 建议 |
|---|---|---|---|
| R-1 | 名称装配为"去重后主键查询"，非批量 IN | 单页最坏 O(页大小) 次查询 | 若页大小或使用量上升，应加 `findByIds` 批量端口 |
| R-2 | 匹配历史无"按简历/版本筛选" | 只能按 jobId 过滤 | 需新增查询参数（本阶段未授权需求，未做） |
| R-3 | 名称随改名变化（历史记录不存标题快照） | 历史里看到的是"当前名称" | 这是有意为之（结论不应因改名而变）；若需快照需改落库结构，属设计裁决 |
| R-4 | 77 例真实库用例 BLOCKED | 匹配落库/查询未经真实库验证 | 授权 Docker 后跑 `JdbcJobMatchRepositoryTest` + `EXPLAIN` |
| R-5 | 简历版本无"当前版本自动提示"以外的一致性约束 | 用户可能选到与申请不同的版本 | 既有行为，未改（E14-1 明确要求不替用户选） |

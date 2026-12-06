# E.14 阶段零：职位匹配工作台 — 基线核验报告

- 核验时间：2026-11-30 20:23–20:32（GMT+8）
- 性质：**只读**核验（本轮不修改任何文件）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交，10 项未跟踪）

---

## 1. 结论摘要

| 核验项 | 现状 |
|---|---|
| 匹配引擎与评分 | 已实现（`MatchingEngine` + `MatchWeights` + `OverallVerdictAggregator`），确定性规则 |
| 匹配 API | 已实现：创建 / 分页历史 / 详情 |
| 五类 verdict | 已实现，且**逐条要求都有 verdict**（非仅整体） |
| 逐条证据与 Claim 追溯 | 已实现（`claimId/claimFamilyId/evidenceId/verificationStatus/claimVersionNo/claimSourceType`） |
| 证据定位联动 | 已实现（复用 E.13 的 location API，含上下文高亮） |
| 材料生成入口 | 已实现（跳 `/applications?createJobId=`，后端 `POST /applications/by-job/{jobId}`） |
| **简历版本自动选择** | **违背 E14-1**：`onResumeChange` 自动选中 `versionNo` 最大的版本 |
| **历史缺名称** | `MatchViews.Summary` 只有 `jobId/resumeVersionId`，历史表只能显示 ID |
| 详情缺名称 | `MatchViews.Detail` 无 jobTitle / resumeTitle |

**结论**：匹配能力几乎齐备，本轮是**两处真实补齐 + 一处违规修正**，不重写引擎。

---

## 2. 匹配 API 与调用链

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/matches` | 201 返回报告详情；503 = AI 未配置/不可达 |
| GET | `/api/v1/matches?page&pageSize&jobId` | 分页历史（pageSize ≤ 100） |
| GET | `/api/v1/matches/{matchId}` | 报告详情；跨用户 404 `40406` |

```
POST /matches
 └─ MatchController.create → MatchService.create(userId, {resumeId, resumeVersionId, jobId})
      ├─ jobs.findByIdAndUserId(jobId, userId)                  404 JOB_NOT_FOUND（租户）
      ├─ jdText 非空                                           422 BUSINESS_ERROR
      ├─ evidenceSource.load(userId, resumeId, resumeVersionId)
      │    ├─ resumes.findByIdAndUserId(resumeId, userId)       404（租户）
      │    ├─ versions.findByIdAndResumeAndUser(vid, resumeId, uid) 404（三元组）
      │    └─ claimService.factsForResumeVersion(uid, vid)      准入（D-1/D-2/pending_identity）
      ├─ RequirementExtractor.extract(jd)                       503（AI 不可用）不伪成功
      ├─ MatchingEngine.evaluate(...)                           评分 + 逐条 verdict
      └─ JobMatchRepository.insert + MatchReportCodec           落库（job_matches JSON 报告）
```

关键：**评分与判定完全在服务端**，请求体只有 `{resumeId, resumeVersionId, jobId}`（无 userId 通道）。

---

## 3. 评分与五类 verdict

- 分数位置：`MatchingEngine`（维度分 + 权重 `MatchWeights`），`OverallVerdictAggregator` 汇总整体 verdict。
- `scoreTotal` 可为 `null`（"没有可评估要求"），**不是 0 分**。
- 五类（`MatchVerdict`，代码字面）：

```
matched / partially_matched / not_matched / insufficient_evidence / conflicting_evidence
```

- 逐条要求 `RequirementMatch` 携带 verdict、explanation、reasonCode、matched/missing keywords、evidence 列表。
- `ReportSummary` 分别给出五类计数 —— **insufficient 与 notMatched 是独立字段**，不存在"证据不足计入不匹配"的口径。

---

## 4. Claim 准入（服务端唯一裁决）

`ClaimService.factsForResumeVersion` → `admitFacts`：

1. 证据未被替代；
2. `ClaimAdmissionPolicy`：未删除 + `verified` + family 非 `pending_identity`；
3. 同 family **只取最新版本**（D-1），旧版本不得回退消费；
4. 至少一条当前证据。

`user_statement` 证据通过 `findCurrentByType` 进入同一通道（D-2），与简历摘录同等对待。
→ 前端不做任何准入筛选；本轮不得新增。

---

## 5. 简历 / 版本选择现状

- 简历下拉：`listResumes()`（含 `parseStatus`）。
- 版本下拉：选中简历后 `listVersions(resumeId)`。
- **问题**：`onResumeChange` 会自动 `selectedVersionId = 最大 versionNo 的版本` ——
  这正是 E14-1 明令禁止的"仅凭最大 versionNo 自动选择"。

---

## 6. 结果详情与证据追溯现状

| 能力 | 现状 |
|---|---|
| 总分 / 整体 verdict / 明细 | 已有，页面做了五类分组与计数 |
| 逐条解释 | 已有（`explanation`） |
| 证据（片段 + 偏移） | 已有 |
| Claim 追溯字段 | 后端已下发 `claimId/claimFamilyId/claimVersionNo/claimSourceType/verificationStatus`；**前端只展示了 `claimId`（仅陈述类）** |
| 原文定位 | 已有：证据"定位"按钮 → E.13 location API → 上下文高亮 |
| 职位名 / 简历名 | **详情只有 `jobId/resumeVersionId` + `resumeVersionNo`** |

---

## 7. 材料生成衔接现状

- 报告页按钮 → `/applications?createJobId=…&resumeVersionId=…&matchId=…`
- `ApplicationsView` 消费 `createJobId` → `ensureApplicationForJob(jobId)` → `POST /applications/by-job/{jobId}`（幂等）
- 后续沿用既有 Claim 准入 → 生成（`local-template-v1` 规则模板）→ 版本 → 审批；**无自动批准、无自动投递**。

---

## 8. 前端现状

| 项 | 现状 |
|---|---|
| 路由 | `/matches`（`MatchesView.vue`，880 行） |
| 选择区 | 简历 / 版本 / 职位三下拉 + 开始匹配 |
| 报告区 | 分数、整体判定、五类计数、维度表、逐条分组、缺口、建议 |
| 历史区 | 表格：`#`、职位 ID、简历版本 ID、总分、结论、时间、查看 |
| 错误态 | 503 / 409 / 404 / 其他分别文案 |

---

## 9. 测试基线（上一轮结果，未重跑）

- 后端全量：**1150 运行 / 1073 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED**（102 类）
- 匹配相关：`MatchServiceTest`、`MatchEndpointTest`、`MatchingEngineTest`、`OverallVerdictAggregatorTest`、`MatchReportCodecTest`、`ClaimBackedEvidenceSourceTest`、`MatchClaimFactsIntegrationTest`、`JobMatchScoreTest`、`MatchEvidenceSourceWiringTest`、`HmacVectorTest`、`JdbcJobMatchRepositoryTest`(BLOCKED)

---

## 10. 冻结边界

| 项 | 结果 |
|---|---|
| V1–V18 | 18 个，SHA-256 与基线一致（前 12 位：`2a86579f53a2 47b1a6eb12b0 … f71eada25247`） |
| V19 | 不存在 |
| ADR-001/002/003 | 未修改（`a389d693ae07` / `4891502b55cf` / `8082a60bc71e`，mtime 2026-11-23） |
| Docker | 不可达（`failed to connect … dockerDesktopLinuxEngine`），未启动 |
| `persistence` / `reliable` | `memory` / `false`（未改） |

---

## 11. 本轮实施计划

1. **修 E14-1 违规**：移除"自动选中最新版本"，改为必须用户显式选择；同时把"当前版本"作为提示展示，不代选。
2. **补历史与详情的名称**：`MatchViews.Summary` 加 `jobTitle/resumeId/resumeTitle/resumeVersionNo`，`Detail` 加 `jobTitle/resumeTitle`；由只读的 `MatchNamingService` 装配（不动 `MatchService` 的评分链路与构造器）。
3. **补 Claim 追溯展示**：证据行展示 claimId / claimFamilyId / claimVersionNo / verificationStatus / evidenceId（全部为已下发字段）。
4. 不改：评分、verdict、准入、材料生成、审批、数据库。

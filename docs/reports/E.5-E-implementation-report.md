# E.5-E — 证据定位与事实审核体验完善实施报告

日期：2026-11-28 ｜ 状态：代码实施完成，等待人工验收 ｜ 承接：E.5-D（不重做基础设施）

## 一、最小基线核验

E.5-D 交付在位（rules-resume-2、16 例 D-1/D-2 回归、任务可靠性提示）；Git 状态与此前一致（main 无历史提交）；匹配报告证据为 `EvidenceExcerpt`（摘录带偏移、陈述偏移为 null、携带 evidenceId/claimId），快照持久化于 `job_matches`；`claim_evidence` 只有 `resume_version_id` 没有 resume_id（定位需按版本反查）。

## 二、实际完成的代码功能

### 第一项：匹配报告 Evidence 定位（新端点 + 前端对话框）
- **仓储扩展**：`ResumeVersionRepository.findByIdAndUser`、`ClaimEvidenceRepository.findByEvidenceIdAndUserId`（接口 + JDBC 实现 + 内存替身；均带 userId 隔离，跨用户 empty → 404）。
- **`EvidenceLocationService`**（新）：只用证据行真实保存的 `resume_version_id + charStart/charEnd`，**不做相似文本搜索猜测定位**；`evidenceText` 取自历史证据行（**修改后的当前 Claim 内容不会替换历史快照**）；定位三段校验（版本存在 → 偏移在界 → 逐字一致），失效如实返回 `version_not_found / offset_out_of_range / content_changed`；成功返回 ±160 字符上下文与摘录相对偏移（前端高亮用），不拉整份简历。
- **user_statement**：`resumeAnchor=null`、原因 `user_statement`——不伪造简历锚点；返回 Claim 追溯（claimId、版本状态、statementSource、陈述原文）。
- **`GET /api/v1/claims/evidence/{evidenceId}/location`**（新 `ClaimEvidenceController`）。
- **前端 MatchesView**：证据行新增「定位」按钮 → 对话框：摘录显示"简历/版本/段落/字符区间（页码仅真实数据时有）"+ 上下文原文高亮；用户陈述显示来源与 Claim 追溯；失败显示如实原因。历史快照原样展示。

### 第二项：Claim 候选批量审核（`ClaimBatchReviewService` 新 + `POST /api/v1/claims/batch-review`）
- **不重写状态机**：独立 Bean 经代理逐条调用 `ClaimService.confirm/reject`——审计、证据、CAS 语义与单条完全一致，每条各自事务。
- 逐条校验：存在性（40407）、身份待定（42204）、状态冲突（40906）、**过期版本防护**（目标非族内最新版本 → `superseded_by_new_version`——旧批量请求不能覆盖用户新建版本）；请求内重复 id 去重；上限 50。
- 结果逐条反馈（requested/succeeded/failed + 每条 errorCode/message/status）；失败条目保留原状态可重试；HTTP 200 + 明细（部分成功不谎报整体成功）。
- **前端 ClaimsView**：待确认行多选、批量确认/拒绝按钮、部分成功逐条失败原因展示（含中文映射）、完成后以服务器状态刷新列表。

### 第三项：Claim 与抽取任务来源追溯
- `ClaimDtos.Evidence` 增补 `resumeVersionId`（真实保存字段）；ClaimsView 详情抽屉为 AI 抽取事实新增「来源追溯」区：来源简历版本（证据锚定）、候选原文摘录与定位、当前版本/审核状态。
- **抽取任务 ID / 抽取器版本：如实显示"来源信息不可用"**——任务历史在内存中未随事实落库（V13/V14 无该字段，不改冻结 SQL），系统不用当前抽取器版本推断历史来源。用户手动 Claim 与 AI 摘录继续按 sourceType 区分。D-1/D-2 零改动。
- **缺口上报**：若需任务级追溯，需 V15 给 claims 或任务表补来源列（单独裁决，本阶段未执行）。

### 第四项：抽取质量统计与版本对比基础
- `FactExtractionTask.Summary` 增补 `inputTextLength`（输入文本长度）与 `validCount`（通过证据校验数）——与既有 candidateCount/rejected/duplicates/created 合计构成完整漏斗：**候选 = 通过校验 + 拒绝；通过校验 = 创建 + 库内去重跳过**；拒绝≠成功、跳过≠新建、任务成功≠全部入库（入库失败任务整体 FAILED）。
- **`GET /api/v1/fact-extraction-tasks/stats`**：按抽取器版本分组透明计数（任务数/原始候选/通过校验/拒绝/实际创建 + 任务成功/失败/重试失败累计）；口径如实声明"只覆盖当前内存历史"；**不加权、不声称准确率**（无人工标注样本）。该结构即版本对比基础：rules-resume-1/2 与未来真实模型按同口径追加分组。
- 日志仅记异常类型，不含简历正文（既有行为保持）。

## 三、测试（新增 28 例，全过）

| 测试类 | 例数 | 覆盖 |
|---|---|---|
| `EvidenceLocationServiceTest` | 8 | 摘录定位正确、历史版本定位、字符逐字一致、越界拒绝定位、快照不被当前 Claim 覆盖、user_statement 独立来源、无锚点原因如实、跨用户 404/不存在 404 |
| `ClaimBatchReviewServiceTest` | 9 | 全部确认、全部拒绝、部分成功、重复 id 去重、已拒绝不复活、过期版本防护、跨用户不可操作、pending_identity 42204、空/超限 40001 |
| `ClaimEvidenceEndpointTest` | 6 | 匿名 401、跨用户 404、定位成功形态、陈述无锚点形态（resumeVersionId=null）、批量部分成功逐条反馈、非法请求体 400 |
| `ResumeFactExtractionServiceTest`（扩充） | +1 | 质量统计聚合（3 任务：2 成功 1 失败；created=1 而候选=2——去重跳过不算新建） |
| `FactExtractionEndpointTest`（扩充） | +2 | summary 新字段（inputTextLength/validCount）、stats 端点 + 跨用户隔离 |

提示词 24 项测试要求全覆盖（1–8 定位、9–16 批量、17–24 追溯与统计）。

## 四、修改文件清单与 SHA-256 对账

备份：`backups/E5-E-20261128T1622Z/`（18 文件 + SHA256SUMS，未覆盖既有备份）。

**修改（19）**（修改后 SHA-256 前 16 位）：
| 文件 | SHA-256 前 16 位 |
|---|---|
| resume/repository/ResumeVersionRepository.java | 1f729a95b5a731e9 |
| resume/repository/JdbcResumeVersionRepository.java | 0533c94c03a47823 |
| claim/repository/ClaimEvidenceRepository.java | 758741ec63b026dd |
| claim/repository/JdbcClaimEvidenceRepository.java | 21e6bf96b3da6a92 |
| claim/web/ClaimDtos.java | 7f13ffd68ecf94fd |
| claim/config/ClaimConfiguration.java | d4fd3a6227496dd2 |
| resume/extract/FactExtractionTask.java | 5c98a78e11f0537d |
| resume/extract/ExtractionTaskRegistry.java | df486aade356b1a7 |
| resume/extract/ResumeFactExtractionService.java | 610eead40084391d |
| resume/extract/FactExtractionController.java | a7bd44396e89d383 |
| web/src/api/claims.ts | 15e2d231bacf9b9c |
| web/src/api/factExtraction.ts | 6173ed946c07d955 |
| web/src/views/MatchesView.vue | 3383cd8c71d8ce25 |
| web/src/views/ClaimsView.vue | 2ba22b05fce22e92 |
| test: InMemoryResumeVersionRepository.java | 5a4634ae16aafdfd |
| test: InMemoryClaimEvidenceRepository.java | 54938be23210cea7 |
| test: ResumeFactExtractionServiceTest.java | 45c885fe587874ed |
| test: FactExtractionEndpointTest.java | ff189487b2f1a593 |
| claim/service/ClaimService.java | 21435c3a9195998f（与 E.5-C 后一致，本阶段零改动） |

**新增（6）**：`claim/service/EvidenceLocationService.java`、`claim/service/ClaimBatchReviewService.java`、`claim/web/ClaimEvidenceController.java`、`test: EvidenceLocationServiceTest.java`、`test: ClaimBatchReviewServiceTest.java`、`test: ClaimEvidenceEndpointTest.java`

## 五、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 后端 `mvnw test` | **786 = 738 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因） |
| 本阶段相关（5 类） | **45 = 45 通过 + 0 FAIL** |
| 前端 | vue-tsc EXIT=0；build EXIT=0 |
| 未改 AI 服务 | E.5-D 后 136 OK 仍有效（本阶段未动 ai/） |

业务约束保持：五值判定/聚合器/BigDecimal/权重/快照结构零改动；D-1/D-2 回归（E.5-D 16 例）全部通过；用户确认仍是唯一 verified 入口；批量不绕过状态机；V1–V14、Accepted ADR 零改动。

## 六、未完成项与真实缺口
1. **抽取任务来源字段未落库**：Claim↔任务 ID/抽取器版本的关联需要 V15（来源列或任务表），本阶段如实显示"来源信息不可用"。
2. **统计为内存口径**：重启丢失历史（与任务一致，V15 后转持久统计）。
3. **JDBC 新方法（findByIdAndUser / findByEvidenceIdAndUserId）测试 BLOCKED**：实现已写（SQL 沿用既有列与隔离模式），47 个 JDBC Skipped 中包含对应验证。
4. **既有 error**：`JobPilotApplicationTests.contextLoads`（单列，非本阶段引入）。

## 七、下一阶段最值得实现的功能
1. **V15：抽取任务表 + claims 来源列**（待数据库授权）：任务持久化、来源追溯落库、持久化质量统计。
2. **匹配报告直接跳转简历页并高亮**（把定位上下文接到 /resumes 版本视图）。
3. **真实模型授权接入**（同口径统计自动进入版本对比）。
4. **证据失效巡检**：后台校验历史证据偏移与版本内容的一致性并报告。

**实施到此停止，提交完整实施报告，等待人工验收，不自动进入下一阶段。**

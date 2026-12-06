# E.5-C — AI 简历事实抽取直接代码实施报告

日期：2026-11-28 ｜ 状态：代码实施完成，等待人工验收 ｜ 数据库/模型边界：见"未完成事项"

## 一、最小核验结果（实施前）

1. **Git**：仓库在 `jobpilot/`，分支 `main`，**无历史提交**（全文件未跟踪），diff 不可用——备份走 `backups/` 目录。
2. **简历解析**：`ResumeService` → `ResumeTextExtractor`（FastAPI `/documents/extract`），版本存 `ResumeVersion.content` 纯文本。
3. **Claim/Evidence 接口**：`ClaimService`（submit/modify/confirm/reject + factsForResumeVersion D-1 方案 A）、`ClaimRepository.NewClaim`（含 confidence）、`ClaimEvidenceRepository.NewEvidence`（resume_excerpt 必须带 resumeVersionId+locator）。
4. **HMAC**：Spring `InternalCallSigner` 与 FastAPI `internal_auth.verify_and_consume` 双端固定向量一致。
5. **AI 服务**：确定性规则抽取器模式已有（requirement_extractor），capabilities 显式声明机制已有。
6. **AI Task 体系**：**V1–V14 无任务表**（冻结 SQL 不可改）→ 见缺口报告 §六。

## 二、交付内容

### 1. AI 服务（FastAPI）
- `app/services/resume_fact_extractor.py`：**确定性规则抽取器**（版本 `rules-resume-1`）。章节识别（技能/经历/项目/教育/成果/证书）+ 年限经验句式（整句逐字，不推断数字）+ 全文技能词表扫描（规范形式，不推断熟练度）。所有候选证据按构造即原文逐字子串；`page` 恒为 null（不编造页码）；段落=行号。批次内去重、上限 100 条。
- `app/schemas/resume_facts.py`：请求/响应模型，`extra="forbid"`；响应携带 `modelStatus="NOT_CONFIGURED"`、`realModel=false`、`unlocatable` 预留通道。
- `app/api/routes/resume_facts.py`：`POST /api/v1/resumes/facts/extract`，HMAC 验签→时间窗→nonce（fail-closed）；422 只回字段路径不回显正文。
- `meta.py`：能力清单新增 `resume_fact_extraction`（implemented=true，规则基线）与 `resume_fact_llm_extraction`（implemented=false，NOT_CONFIGURED）。

### 2. Spring 侧（新包 `com.jobpilot.resume.extract`）
- `ResumeFactExtractor`：接口 + `disabled()`（未配置如实失败 `not_configured`，不返回空候选冒充成功）。
- `AiServiceResumeFactExtractor`：HMAC 调用 AI 服务；显式 `FAIL_ON_UNKNOWN_PROPERTIES` 的 JsonMapper 严格解析（契约漂移立即失败）；失败封闭（503→unauthenticated / 422→invalid_resume_text / 网络→ai_unavailable / 结构异常→ai_invalid_response）。
- `FactCandidateValidator`（**独立校验层**）：类别合法性、文本非空、偏移越界、长度一致、**原文逐字一致**（拦截模型改写）、段落一致、页码≥1 或 null、置信度 [0,1]、批次去重。被拒候选只进 `rejected` 明细，**无任何入库通道**。
- `ClaimService.submitExtractedCandidates`（新增）：AI_EXTRACTED + **写死 NEEDS_REVIEW** + 摘录证据（resumeVersionId+locator+逐字 evidenceText）同事务写入；整批一个事务回滚；写前完整性前置校验（内存替身下也不留半行）；同文本去重跳过；并发唯一键兜底按跳过处理。**没有"AI 直接 verified"的通道**。
- `FactExtractionTask` + `ExtractionTaskRegistry`：任务状态机 RUNNING/SUCCEEDED/FAILED；`createIfAbsent` 同锁"查活跃+建任务"实现**防并发重复提交**；retryCount 只统计失败重试，上限 3（本阶段显式定义，待验收确认）；每用户保留最近 50 条任务历史。
- `ResumeFactExtractionService`：编排（版本归属校验→防重→抽取→校验→整批事务入库→任务落态）；入库阶段异常→任务 FAILED（`internal_error`）且零落库。
- `FactExtractionController`：`POST /resumes/{rid}/versions/{vid}/fact-extraction`、`GET .../latest`、`GET .../tasks`、`GET /fact-extraction-tasks/{taskId}`、`POST .../retry`。错误码新增 **40408 / 40907 / 42205**。
- 装配：`AiServiceProperties` + `internalSecret`（环境变量注入，不写默认值）；密钥为空 → disabled 抽取器（fail-closed，文档解析不受影响）。

### 3. 前端
- `web/src/api/factExtraction.ts`：任务/摘要/候选/被拒候选类型 + 启动/查询/重试。
- `ResumesView.vue`：版本历史行新增「抽取事实」；对话框展示任务状态、失败原因（含 human-readable 映射）与重试（上限明示 `n/3`）、**摘要明示"规则基线抽取（非大模型）· 真实 AI 模型：NOT_CONFIGURED"**；候选逐条展示类别/内容/原文摘录/定位（段落+字符区间），内联确认/拒绝（确认走既有 claim 确认端点）；被拒候选单独列出为"无可靠原文证据（未入库、不参与匹配）"；409 时自动拉取进行中任务状态；运行中禁用重新抽取。**无虚假进度、无静态候选、无假成功**。
- `HomeView.vue`：工作台说明更新（规则基线已接入、真实模型 NOT_CONFIGURED、候选须人工确认才参与匹配）。

## 三、测试统计（真实结果）

| 范围 | 结果 |
|---|---|
| 后端全量 `mvnw test` | **Tests run: 745，Failures: 0，Errors: 1，Skipped: 47** |
| 其中通过 | **697**（745 − 47 Skipped − 1 既有 error） |
| Skipped 明细 | 46 JDBC 类（**数据库未部署，标 BLOCKED**，不伪报）+ 1 NOT_RUN |
| Errors 明细 | `JobPilotApplicationTests.contextLoads`——**既有 error，E.5 之前已单列，不归因本阶段** |
| 本阶段新增（全过） | `FactCandidateValidatorTest` 12、`ResumeFactExtractionServiceTest` 13、`FactExtractionEndpointTest` 7、`ClaimServiceExtractionTest` 10 = **42** |
| AI 服务全量 | **Ran 118 tests, OK**（新增 `test_resume_fact_extractor` 11、`test_resume_facts_api` 7；`test_api_structure`/`test_http_health` 随能力清单同步更新） |
| 前端 | `vue-tsc --noEmit` EXIT=0；`npm run build` EXIT=0 |

测试提示词 18 项要求覆盖对照：1/2/3（正常、多候选、逐字一致）→ 校验层与服务测试；4/5/6（偏移错误/证据不存在/越界）→ `offset_length_mismatch`/`evidence_not_verbatim`/`offset_out_of_range`；7（页码段落）→ `invalid_page`/`paragraph_mismatch`；8（无证据候选不进匹配）→ `noValidCandidateMeansNothingToInsert` + `rejectedCandidatesNeverBecomeClaims`；9（AI 不能 verified）→ `unconfirmedCandidateNeverAdmitted`；10（重复抽取去重）→ `reExtractionSkipsExistingFacts`/`duplicateExtractionSkipped`；11/12（版本/用户隔离）→ `versionsAreIndependent`/`usersAreIsolated`/`crossUserStartIsNotFound`；13（pending_identity 排除）→ `pendingIdentityFamilyExcluded`；14（D-1 不变）→ `latestVersionRuleUnchanged`；15（重试计数）→ `retrySuccessDoesNotCount`/`retryFailureCountingAndLimit`；16（并发防重复）→ `activeTaskBlocksDuplicateSubmission`；17（失败无半成品）→ `failureLeavesNoPartialClaims`；18（前端状态）→ 端点测试 + 前端仅以真实响应更新状态。

## 四、修改文件清单

**修改（10）**：`server/.../resume/config/AiServiceProperties.java`、`ResumeConfiguration.java`、`common/api/ApiErrorCode.java`、`claim/service/ClaimService.java`、`ai/app/api/router.py`、`ai/app/api/routes/meta.py`、`ai/tests/test_api_structure.py`、`ai/tests/test_http_health.py`、`web/src/views/ResumesView.vue`、`web/src/views/HomeView.vue`

**新增（15）**：
- Spring 主代码：`resume/extract/{ResumeFactExtractor, AiServiceResumeFactExtractor, FactCandidateValidator, FactExtractionTask, ExtractionTaskRegistry, ResumeFactExtractionService, FactExtractionController}.java`
- Spring 测试：`resume/extract/{FactCandidateValidatorTest, ResumeFactExtractionServiceTest, FactExtractionEndpointTest}.java`、`claim/service/ClaimServiceExtractionTest.java`
- AI 服务：`app/services/resume_fact_extractor.py`、`app/schemas/resume_facts.py`、`app/api/routes/resume_facts.py`、`ai/tests/{test_resume_fact_extractor, test_resume_facts_api}.py`
- 前端：`web/src/api/factExtraction.ts`

## 五、备份与 SHA-256 对账

备份目录：`backups/E5-C-20261128T1530Z/`（9 文件，修改前原样 + `SHA256SUMS`，未覆盖既有备份）。
修改后文件哈希（当前值）：

| 文件 | 修改后 SHA-256（前 16 位） |
|---|---|
| AiServiceProperties.java | 144d6b74f040412b |
| ResumeConfiguration.java | 175a8be6c190a54c |
| ApiErrorCode.java | fef035a0427b5ae3 |
| ClaimService.java | 21435c3a9195998f |
| router.py | 08057439598e0c6f |
| meta.py | d87552e8e7c45b8e |
| test_api_structure.py | be899ec83fed69a2 |
| test_http_health.py | a27a41cbd654a1d6 |
| ResumesView.vue | ffc975e4cf0014f1 |
| HomeView.vue | 7c53d2715cba8560 |

V1–V14 迁移文件、Accepted ADR、既有测试断言**零改动**（既有测试仅按能力清单事实同步 2 处，未删除/跳过/放宽任何既有用例）。

## 六、明确结论与未完成事项

1. **真实模型是否已接入：未接入（NOT_CONFIGURED）**。未选择任何外部模型供应商、未新增任何 API 密钥、未发送任何简历正文到外部服务。当前抽取为**确定性规则基线**（AI 服务侧与前端均如实标注，不冒充大模型能力）。授权落地后按同一输出契约替换实现即可，Spring 侧校验层无需变更。
2. **数据库缺口（需要单独授权，本阶段未执行）**：
   - V1–V14 无 AI 任务表 → 任务状态为**进程内存承载**（重启丢失历史；行为正确性不受影响）。建议 V15 建 `fact_extraction_tasks` 表（字段与 `FactExtractionTask` 一一对应：task_id/user_id/resume_id/resume_version_id/status/failure_reason/retry_count/created_at/finished_at + 摘要 JSON）。
   - 相关测试全部如实标 BLOCKED，未伪报。
3. **新增规则待裁决**：失败重试上限 3 次（现有任务结构无既有规则，本阶段显式定义并上报）；任务历史内存保留 50 条/用户（内存实现容量上限）。
4. **未做事项**：未连 MySQL、未启 Docker、未执行 SQL、未创建 `.env`、未注入密钥、零新增依赖（FastAPI/Spring 均复用现有栈）、未访问招聘平台。

**实施到此停止，等待人工验收。**

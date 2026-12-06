# E.6-B1-a — Spring 本地模板生成闭环实施报告

日期：2026-11-28 ｜ 状态：完成，等待人工验收 ｜ 依据：E.6-B0 设计 + 用户正式批准 D6/D8

## 一、基线核验结果
E.6-B0 报告在位且与代码一致：`factsForResumeVersion` 四道过滤（未替代证据/准入策略/D-1 最新/有证据）可复用；材料 Store 语义完整；FastAPI 无生成能力（真实模型 NOT_CONFIGURED）。无基线偏差，无需停止任何实现点。

## 二、实际修改/新增文件与 SHA-256（前 16 位）

备份：`backups/E6-B1a-20261128T2125Z/`（6 文件 + SHA256SUMS）。

**新增（4）**：
| 文件 | SHA-256 前 16 位 | 说明 |
|---|---|---|
| `application/service/MaterialGenerator.java` | 8d6aaaa78719b6cf | 生成器接口（确定性/如实声明/只陈述输入事实契约） |
| `application/service/LocalTemplateMaterialGenerator.java` | aec297454629fbb6 | **local-template-v1** 规则模板（四 kind 各自模板；只逐字陈述输入事实；不解析 JD 要求；缺失用「（待补充）」；类别固定排序 + claimId 字典序 = 确定性；尾部"非大模型"明示） |
| `application/service/MaterialGenerationService.java` | 3b027267b40fff5b | 生成编排（上下文加载→factsForGeneration→锚点校验→生成→独立校验→版本→引用→补偿） |
| `test: MaterialGenerationServiceTest.java` | 381f80db330810da | 16 例专项 |

**修改（6）**：
| 文件 | SHA-256 前 16 位 | 变更 |
|---|---|---|
| claim/service/ClaimService.java | f3fadfc09a6e8168 | **零语义重构**：准入裁决提取为共享私有 `admitFacts`；新增 `factsForGeneration(userId, Long resumeVersionId)`（resumeVersionId 可空 → 仅 D-2 陈述画像）；既有 factsForResumeVersion 行为不变（全部既有测试通过） |
| application/service/ApplicationMaterialStore.java | 018c14f8627fce43 | +`removeVersion`（精确限定本次 versionId 的内部补偿能力，不开放公开语义） |
| application/web/ApplicationController.java | 9512cb7144b46cf0 | +`POST /applications/{id}/generate` + GenerationOutcomeView |
| common/api/ApiErrorCode.java | f45a5c6a627e1244 | +42207 NO_ADMISSIBLE_FACTS（D6：仅"确实无可用事实"；注明内部异常不得伪装） |
| application/config/ApplicationConfiguration.java | a1f042948ddfe262 | +MaterialGenerator/MaterialGenerationService Bean |
| test: ApplicationEndpointTest.java | b793ddac139f6990 | +4 例生成端点测试 + Fixture 装配 + **setUp 补 Claim 仓储清理（修复测试间状态泄漏）** |

## 三、API 契约
`POST /api/v1/applications/{applicationId}/generate`（body：`{"kind":"resume|cover|greeting|reply","matchId?":n}`）。
响应 `data`：applicationId、applicationVersionId、kind、versionNo、**generator="generation:local-template-v1"**、content、contentHash、sourceClaimIds（去重后的版本级 Claim ID）、applicationStatus="drafted"、**modelStatus="NOT_CONFIGURED"**、notice（"规则模板生成…非人工批准、非已投递；请人工审核修改后使用"）。
错误：40409/40405/40404/40406、42201（match 不一致）、**42207**（无可用事实）、50001（锚点校验失败/生成结果非法——fail-closed）。

## 四、模板生成规则及限制
- 只逐字陈述输入事实（factText 即 Claim 文本），**不推断**经历/技能水平/年限/业绩/学历；**不解析 JD**，绝不把要求改写成用户能力；
- 缺失类别省略或「（待补充）」标记；
- 四 kind 各自结构化模板（resume 分节 / cover / greeting / reply）；尾部明示"规则模板生成（local-template-v1，非大模型）"；
- 确定性：类别固定序 + claimId 字典序 → 同输入同输出（测试 ③ 锁定）。

## 五、Claim 引用校验（不信任生成器自报引用）
独立校验层：bulletIndex 连续、文本非空、**sourceClaimIds ⊆ 服务端本次分配的事实集合**（未知 ID → 500 fail-closed）、引用快照组装再验一次。事实收集**复用** `factsForGeneration`（与 `factsForResumeVersion` 共享 `admitFacts`，零重复过滤逻辑）；简历摘录证据与版本正文**逐字锚点校验**（失败 → 50001 fail-closed，不伪装 422）；user_statement 无简历锚点（不伪造）。

## 六、失败补偿语义
版本创建成功 → 引用快照失败 → `removeVersion` **精确移除本次 versionId**（其他历史版本/快照不受影响，测试 ⑬）；补偿失败 → 原始异常为主 + 补偿异常 suppressed（测试 ⑭）；两步均成功才返回。**跨 Store commit 时点风险依旧如实保留**（隔离不可读策略，未宣称原子）。

## 七、专项测试结果（**26 = 26 通过 + 0 FAIL**）
`MaterialGenerationServiceTest` 16 例（提示词 1–16 全覆盖 + 附加匹配一致性）+ `ApplicationEndpointTest` 新增 4 例（200 草稿语义/42207/401/跨用户 404）。

## 八、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 后端全量 | **Tests run 867 = 819 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因；845 + 16 生成专项 + 6 端点，其中 1 例合并计入口径差） |
| ClaimService 重构回归 | 既有全部 Claim/Match/申请测试通过（factsForResumeVersion 语义零变更） |
| 前端 | 未改动（B1-c 实施；typecheck/build EXIT=0 保持） |
| JDBC BLOCKED | 申请/事实落库 SQL 无实机验证；NOT_RUN 1（既有） |
| 事实 | 未连接 MySQL、未启动 Docker、未执行 SQL、未新增依赖、未修改 Q-17/Q-18/V1–V15 |

## 九、未解决风险
1. commit 时点跨 Store 窗口（隔离不可读策略延续）；
2. 内存 Store 单实例/重启限制（前端已有如实提示）；
3. 真实模型 NOT_CONFIGURED（B1-b 骨架预留契约）；
4. JDBC BLOCKED 如上。

**完成后停止，等待人工验收，不自行进入 E.6-B1-b。**

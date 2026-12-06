# E.6-B0 — 申请材料生成闭环：最小基线核验与实施设计

日期：2026-11-28 ｜ 性质：只读核验 + 实施设计（本阶段**未修改任何业务代码、SQL、ADR、依赖**）
前置：E.6-A / E.6-A1 / E.6-A1a 已完成代码层验收，不重开。

## 一、实际核验的文件清单（全部只读读取）

| 层 | 文件 | 核验点 |
|---|---|---|
| 申请 | `application/service/ApplicationService.java` | create/editContent/detail/recordRefs/refs 全链路 |
| 申请 | `application/service/ApplicationMaterialStore.java` | 版本/引用 Store、synchronized 边界、40909 |
| 申请 | `application/domain/{ApplicationVersion, ApplicationVersionKind, GenerationClaimRef, GenerationClaimRefRole}.java` | 版本与引用领域模型 |
| 申请 | `application/web/ApplicationController.java` | 8 端点与 DTO |
| Claim | `claim/service/ClaimService.java` | factsForResumeVersion / detail / find |
| Claim | `claim/domain/{Claim, ClaimEvidence, ClaimLocator, EvidenceType, ClaimSourceType, ClaimIdentityStatus}.java` | 版本级 ID / 证据字段 / 身份状态 |
| Claim | `claim/domain/ClaimAdmissionPolicy.java` + `service/ConfiguredClaimFamilyIdentityRegistry.java` | D-1/pending 准入 |
| Claim | `match/fact/ClaimBackedEvidenceSource.java` + `match/domain/EvidenceExcerpt.java` | 证据→摘录（含逐字校验与锚点语义） |
| 职位/简历/匹配 | `job/repository/JobRepository.java` + `job/domain/Job.java` | findByIdAndUserId、jdText/title/company |
| 职位/简历/匹配 | `resume/repository/ResumeVersionRepository.java`（含 E.5-E 的 findByIdAndUser） | 版本正文 |
| 职位/简历/匹配 | `match/service/MatchService.java#detail` + `match/web/MatchController.java`（GET /matches/{matchId}）+ `match/repository/JobMatchRepository.java` | 报告读取与归属校验 |
| AI 服务 | `ai/app/api/routes/{documents,matches,resume_facts}.py`、`ai/app/services/{requirement_extractor,resume_fact_extractor}.py`、`ai/app/core/internal_auth.py` | 现有能力与 HMAC |
| 前端 | `web/src/views/ApplicationDetailView.vue`、`web/src/api/applications.ts` | 展示与调用链 |
| 测试 | `ApplicationServiceTest / ApplicationConsistencyTest / MatchAdmissionRegressionTest / ClaimServiceExtractionTest / ClaimConcurrencySafetyTest` | D-1/D-2/竞态既有保障 |

## 二、A 组问题的代码事实回答（申请材料现状）

1. **生成与人工编辑的区分**：`generator` 字段已存在并记录来源（`"manual-create"` / `"user_edit"`），但**"生成材料"路径完全不存在**——当前只有人工创建/编辑。区分能力已预留，生成入口缺失。
2. **kind 合法值**：`resume/cover/greeting/reply` 四值（`ApplicationVersionKind`，冻结 ENUM，不得增删）。
3. **versionNo 按 (applicationId, kind) 独立递增**：是（`appendVersion` 按 kind 过滤取 MAX+1；`ApplicationConsistencyTest` ⑥ 锁定跨申请独立、④ 锁定并发唯一）。
4. **content_hash 创建时计算保存**：是（`appendVersion` 内 `sha256Hex(content)`，`ApplicationVersion` 构造器强制 64 位小写十六进制）。
5. **编辑产生不可变新版本**：是（追加式，旧版本正文/哈希原样保留；`ApplicationServiceTest` ⑨⑩ 锁定）。
6. **refs 绑定具体 applicationVersionId**：是（`refsByVersion` 以 versionId 为键；`recordRefs` 先 `findVersion` 校验归属；40909 一次性定格）。
7. **空引用快照语义混淆**：无混淆——空 refs 统一表达"尚未追溯内容"（前端明示），且当前不存在生成路径，"生成后确认无引用"这一状态尚未出现（B1 需定义：生成产物若无可引用事实应拒绝而非空快照，见 §八）。
8. **重启后展示**：`detail.versionHistoryLostLikely=true` → 前端 warning 横幅"版本历史可能已丢失"，版本列表如实为空、不虚构；引用卡片提示"引用快照同样在内存中，重启不可用"。
9. **版本创建与 refs 快照的部分成功**：单次 `recordRefs` 无部分成功（校验循环先于落库，`ConsistencyTest` ⑧ 锁定）；但"建版本→记 refs"是**两个调用**，生成流程若 refs 记录失败会留下"有版本无引用"状态 → B1 需要补偿（见 §八/§九）。

## 三、B 组问题的代码事实回答（Claim 消费能力）

1. **可复用的"用户可用于生成的全部有效事实"能力**：**有**——`ClaimService.factsForResumeVersion(userId, resumeVersionId)`：版本锚定证据 + user_statement（D-2 画像）合并，四道过滤（未替代证据、`ClaimAdmissionPolicy.admissible`、D-1 同族最新、有当前证据）。申请未绑定 resumeVersionId 时仅有 user_statement 可用（该方法的 D-2 分支）。
2. **同时获得最新版本、verified、证据类型与来源定位**：是——`AdmittedFact(claim, evidence)`；claim 含 claimId（版本级）/familyId/versionNo/status/type/text；evidence 含 evidenceType/evidenceText/locator/resumeVersionId。
3. **区分 resume_excerpt 与 user_statement**：是——`EvidenceType` 枚举 + `ClaimBackedEvidenceSource.toExcerpt`（陈述锚点 null，摘录强制逐字校验）。
4. **阻止 pending_identity**：是——`ClaimAdmissionPolicy.admissible(claim, identity)`，identity 由 ConfiguredClaimFamilyIdentityRegistry 提供。
5. **同族最新非 verified 不回退**：是——`latestVersionByFamily` 判定，`MatchAdmissionRegressionTest` ①②③ 锁定。
6. **证据快照信息足够追溯**：是——refs 存**版本级 claimId + evidenceId**（不可变标识）；`claimId = c_<family>_v<n>` 可推导 family 与 versionNo；版本行不可变，`claimService.find(userId, claimId)` 可在任意时点重建该版本原文。
7. **不依赖当前 Claim 状态重建历史引用视图**：是——引用快照记录的是引用时点版本 ID，读取按 ID 回查不可变版本行（不读"当前最新"）。
8. **禁止重实现**：生成模块必须经 `factsForResumeVersion`（或其组合）取事实，**不得**另写身份/状态判断。

## 四、C 组问题的代码事实回答（上下文）

1. **职位 JD**：`JobRepository.findByIdAndUserId` → `Job.jdText`（可空，≤200000）；title/company/location 可用于生成上下文。
2. **简历正文**：`ResumeVersionRepository.findByIdAndUser`（E.5-E 新增）→ `content`。
3. **归属校验**：全部经 `*IdAndUser(Id)` 系列方法 + `requireApplication`；**不从请求信任任何归属信息**——生成请求只带 applicationId（+可选 matchId），其余由服务端加载。
4. **匹配报告**：`JobMatchRepository.findByIdAndUserId`（40406）+ `MatchService.detail(userId, matchId)` 解码完整报告（含 requirements 明细）。
5. **匹配缺失/版本不一致**：匹配对生成是**可选增强**（提供要求明细上下文）；缺失 → 降级为"无要求上下文"生成；提供 matchId 时必须复用创建申请的一致性校验语义（match.jobId==application.jobId 且 match.resumeVersionId==绑定版本），不一致 422。
6. **上下文固定标识**：需要且必须固定——生成结果版本记录 generator + applicationId + kind；上下文（jobId/resumeVersionId）已在申请上固化，不随生成变化。

## 五、E.6-B 最小业务流程（设计）

1. 用户在申请详情选择材料类型（kind ∈ 四值）→ 点击「生成材料」；
2. `POST /api/v1/applications/{applicationId}/materials:generate`（body 仅 `kind` + 可选 `matchId`）；
3. 服务端加载申请（40409）→ 职位（40405）→ 绑定 resumeVersionId 的版本（40404，未绑定时该上下文为空）→ 可选匹配（40406/42201，一致性校验复用创建语义）；
4. `factsForResumeVersion` 取得可用事实（D-1/D-2/pending 全部由既有代码裁决）；
5. **无可用事实 → 422 拒绝生成**（材料必须基于已验证事实；不做空洞材料——推荐方案，见 §八）；
6. 生成器产出结构化草稿（本地确定性模板生成器为基线，明确标注**非大模型**；真实模型 NOT_CONFIGURED）；
7. 服务端校验：每个条目标注的 claimId ∈ 本次提供的事实集合（**服务端分配、AI 只回显**——不信任模型自报来源）；条目非空、数量/长度上限；
8. `store.appendVersion`（generator=`"generation:<generatorVersion>"`）；
9. `store.recordRefs`（bulletIndex/claimId/role 快照，一次性定格）；**失败补偿：移除刚建版本**（B1 需为 Store 增加 `removeVersion` 内部能力——仅补偿路径可用，不开放公开 API）；
10. 返回草稿版本 + refs（来源追溯）；
11. 用户查看/人工编辑（既有 PUT content）；
12. 编辑 = 新版本，generator=`"user_edit"`，**不继承**生成版本的引用快照（既有语义：refs 按版本隔离，`ConsistencyTest` ⑨⑩ 锁定）；"生成来源"由 generator 字段区分；
13. 人工确认状态属 E.6-B 审批闭环（本阶段零状态推进端点；**生成成功 ≠ 人工批准 ≠ 已投递**）。

## 六、生成器设计

**FastAPI 现状（核验事实）**：三个确定性端点（documents/extract、matches/requirements、resumes/facts/extract），全部为规则实现并如实标注；**无任何生成能力**；真实 LLM NOT_CONFIGURED；HMAC（`internal_auth.verify_and_consume`）与 Spring `InternalCallSigner` 固定向量一致。

**接口设计（B1-b 实施）**：
1. **调用方向**：Spring Boot → FastAPI `POST /api/v1/generation/materials`（内部调用，Spring 编排与写库归属不变——与 E.4-A/E.5-C 同构）。
2. **HMAC/信任边界**：复用 `InternalCallSigner`（METHOD\nPATH\nTS\nNONCE\nSHA256(body)\nUSER_ID）+ `verify_and_consume`；userId 只来自签名范围；未配密钥 fail-closed。
3. **数据最小化**：发送 `jobTitle/company/jdText/resumeText`（已在本服务边界内的文本）+ `claims[]`（claimId、category、factText、evidenceType；**不发送** locator/哈希/用户标识）+ `kind`。**不发送**任何超出上述范围的内容，不发送其他用户数据。
4. **AI 是否需要收到简历正文/JD/Claim 事实**：需要（生成必须基于三者）；三者均已在本项目内部边界内流转，不出项目边界、不发送到外部第三方。
5. **返回严格结构**：`{generatorVersion, materials:[{kind, bullets:[{bulletIndex, text, sourceClaimIds:[…]}]}], modelStatus}`，`extra=forbid`（pydantic）/Jackson 严格解析（与 E.5-C 同模式）。
6. **Spring 校验**：sourceClaimIds ⊆ 本次提供集合；bulletIndex 严格 0..n-1 连续；text 非空且 ≤ 上限；条目数 ≤ 上限；kind 匹配请求。
7. **失败处理**：503→`generator_unauthenticated`、422→`invalid_generation_request`、超时/5xx→`ai_unavailable`、空输出/格式错→`ai_invalid_response`；任何失败 → 无版本落库（与 create 补偿策略一致）。
8. **真实模型未配置**：FastAPI 生成端点在 B1-b 即实现骨架并如实返回 `modelStatus=NOT_CONFIGURED`（不调用外部模型、不装依赖、不配密钥）；Spring 侧默认使用**本地确定性模板生成器**（`local-template-v1`，页面/响应明示"规则模板生成，非大模型"）——与 E.5-C 规则基线同模式，不冒充模型能力。

## 七、材料引用快照设计

四类信息严格区分：材料内容（version.content/contentHash）、引用的 Claim 版本（refs.claimId = 版本级）、Claim 原始证据（evidenceId + evidenceText + 类型 + locator）、人工修改后的新版本（generator=user_edit，新 refs 空）。

| 快照字段 | 现结构承载 | 说明 |
|---|---|---|
| applicationId / applicationVersionId | ✓（Store 版本归属 + refs 键） | 冻结设计字段 |
| claimId（版本级） | ✓ | 含 family 与 versionNo（`c_<family>_v<n>` 可推导），**无需新增 claimFamilyId/claimVersionNo 列** |
| Claim 内容快照 | 不落列（冻结设计无此列）——按 claimId 回查不可变版本行 | 语义等价于内容快照 |
| evidence 类型/原文 | ✓（evidenceId 可空=陈述类无锚点） | 冻结设计字段 |
| resumeVersionId | ✓（仅在简历摘录证据行上，陈述类为 null） | 不伪造锚点 |

- 不得用当前最新内容覆盖历史引用 ✓（快照 + 版本不可变，既有测试锁定）；
- 后续 Claim 修改不自动继承到旧/新材料 ✓（快照定格 + 新版本 refs 空）；
- 人工编辑材料**不保留**生成版本的引用（新版本 refs 空 = 尚未追溯），"生成来源"由 generator 区分；人工编辑内容不被自动当作"基于全部已验证事实"——如需追溯须未来显式声明（超出本阶段）。

## 八、需要用户裁决的事项

| # | 问题 | 事实 | 可选方案 | 推荐 | 阻断 B1？ | 需正式裁决？ |
|---|---|---|---|---|---|---|
| D1 | Q-17/Q-18 是否阻断生成 | 内存 Store 已承载全部版本/引用语义 | a) 等裁决后落库再生成 b) 先在内存 Store 上实现生成 | **b**——生成不依赖落库；Q-17/Q-18 维持待决不视为已批准 | 否 | 否（维持待决即可） |
| D2 | kind 四值是否足够 | 四值已覆盖简历/求职信/招呼/回复 | 无需扩展 | 维持四值 | 否 | 否 |
| D3 | generation_claim_refs 结构是否足够 | claimId 版本级可推导 family/versionNo；冻结列已够 | 增列 vs 维持 | 维持（不增列） | 否 | 否 |
| D4 | 引用快照创建时点 | recordRefs 一次性定格（40909） | a) 版本后异步补记 b) 生成流程内同步定格+失败补偿 | **b**（同步定格；失败则移除版本） | 否 | 否（沿用既有 40909 语义） |
| D5 | 生成失败是否留版本 | create 补偿策略先例 | a) 留半成品 b) 不留 | **b** 不留（零半成品） | 否 | 否 |
| D6 | 无可用事实时生成行为 | factsForResumeVersion 可空 | a) 生成空材料（refs 空）b) 422 拒绝 | **b 拒绝**（材料必须基于已验证事实） | 是（B1 需按此实现错误语义） | **是**（业务语义裁决） |
| D7 | 语言/语气参数化 | 冻结设计无此字段 | a) 增参数 b) MVP 中文默认 | **b**（不加字段，不进 content_json 语义） | 否 | 否（可后续裁决） |
| D8 | 本地模板生成器定位 | 无真实模型 | a) 等 LLM b) 本地规则模板先行（明示非大模型） | **b**（与 E.5-C 规则基线同模式） | 否 | **是**（确认"规则模板生成"可作为对外如实标注的能力） |

## 九、E.6-B1 实施拆分（3 个子阶段）

### B1-a：Spring 生成闭环（本地模板生成器）
- 后端新增/修改：`application/service/MaterialGenerationService.java`（新）、`ApplicationMaterialStore.java`（+removeVersion 内部补偿能力）、`ApplicationService`（暴露事实收集/上下文加载复用方法）、`ApplicationController.java`（POST materials:generate）、`ApiErrorCode`（42207 NO_ADMISSIBLE_FACTS 等）；
- 前端：无（可后置到 B1-c）；
- AI 服务：无；
- 行为：§五 1–10 全流程（本地模板 generatorVersion=`local-template-v1`）；
- 安全不变量：事实只经 `factsForResumeVersion`；D-1/D-2/pending 不可绕过；引用服务端分配；失败零半成品；userId 只来自认证上下文；
- 测试（本地可验证）：事实过滤 5 类（verified/needs_review/不回退/pending/跨用户）、无事实 422、引用定格与失败补偿、并发安全、跨用户 404；
- 阻断：无。

### B1-b：FastAPI 生成端点骨架 + Spring AI 客户端
- AI 服务：`app/services/material_generator.py`（骨架 + 严格 schema + NOT_CONFIGURED 如实返回）、`app/schemas/generation.py`、`app/api/routes/generation.py`（HMAC）、router/meta 注册、测试（本地可验证）；
- Spring：`application/generation/AiServiceMaterialGenerator.java` + 配置选择（未配置 → 本地模板，如实标注）；
- 测试区分：本地可验证（schema/HMAC/失败封闭）；**需要 MySQL**：无新增（申请落库沿用既有 BLOCKED）；**需要真实模型**：明确列为 NOT_CONFIGURED 不测；
- 阻断：无（不联网、不装依赖、不配密钥）。

### B1-c：前端生成入口与追溯展示
- 前端：`ApplicationDetailView.vue`（生成按钮 + kind 选择 + 结果/失败如实展示 + generator 来源标签"规则模板生成，非大模型"）、`api/applications.ts`（generateMaterial）；
- 行为：生成成功 → 展示新版本与引用快照；失败 → 如实原因（含 not_configured/无可用事实）；
- 测试：typecheck/build + 页面真实 API 逻辑；
- 阻断：依赖 B1-a 端点。

## 十、风险、阻断项与测试矩阵

| 风险/阻断 | 等级 | 缓解 |
|---|---|---|
| Q-17/Q-18 未裁决 → 版本/引用不可持久化 | 既有（非新增） | 内存 Store + 如实提示；不新增迁移绕过 |
| 真实 LLM NOT_CONFIGURED | 既有 | 本地模板先行（明示非大模型）；接口契约与模型一致 |
| commit 时点跨 Store 窗口（E.6-A1 遗留） | 低 | 隔离不可读策略延续；生成补偿同样采用 |
| 内存 Store 单实例限制 | 既有 | synchronized + javadoc 声明 |
| JDBC BLOCKED | 既有 | 申请落库 SQL 无实机验证 |
| 测试矩阵 | — | 本地可验证：全部 Spring/AI/前端测试；需 MySQL：申请/引用落库（既有 BLOCKED 口径）；需真实模型：NOT_CONFIGURED 不测、不伪报 |

## 十一、自检与启动建议

- 本阶段**零代码/SQL/ADR/依赖改动**（仅新增本报告）；
- E.6-B1 推荐启动范围：**B1-a（Spring 本地模板生成闭环）**——最小闭环最早跑通，B1-b/B1-c 顺序跟进；
- **必须由用户决定**：D6（无可用事实时拒绝生成的业务语义）、D8（规则模板生成作为对外如实标注能力的确认）；其余 D1–D5/D7 按推荐执行即可，不阻断。
- 停止：等待人工确认，不自行进入 E.6-B1。

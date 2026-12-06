# E.6-B1-c 报告 — FastAPI 结构化生成服务衔接

日期：2026-11-29 ｜ 前置：E.6-B1-b 已验收 ｜ 性质：实际代码改造（FastAPI 端点 + Spring 客户端 + 装配切换）

## 一、最小基线核验（只读，实际代码）

| 项 | 实际状态 |
|---|---|
| HMAC 协议 | `ai/app/core/internal_auth.py`：`METHOD\nPATH\nTS\nNONCE\nSHA256(body)\nUSER_ID`，验签→时间窗→nonce 顺序；Spring `InternalCallSigner` 同构（跨语言固定向量测试既有） |
| AI 路由模式 | `matches.py`：先 `verify_and_consume` 再 `model_validate_json`，`extra="forbid"`，422 带字段明细 |
| 错误形状 | `app/core/errors.py`：`{code,message,details}`；既有业务码 1001/1005/5000/9001/9002 |
| Spring AI 客户端模式 | `AiServiceResumeFactExtractor`：`RestClient` + `Signer` + 严格 `JsonMapper`（FAIL_ON_UNKNOWN_PROPERTIES） |
| 装配模式 | `MatchConfiguration`：`@ConditionalOnProperty` 互斥装配 + 属性绑定期非法值即失败 |
| B1-b 契约 | `MaterialGenerator.selectFacts(kind, slots) → Selection(orderedClaimIds)`（无文本通道） |
| 测试先例 | **无既有 AI 客户端测试** → 本阶段用 JDK 内置 `com.sun.net.httpserver.HttpServer` 作桩（零新依赖） |

无阻断，直接实施。

## 二、FastAPI 实施

### 2.1 新增文件
- `ai/app/schemas/generation.py`：`SelectMaterialsRequest(kind, slots[{claimId, category}])`、`SelectMaterialsResponse(generatorId, modelStatus, orderedClaimIds)`；`extra="forbid"`；**响应模型无 content/bullet/text 任何字段**。
- `ai/app/services/material_selector.py`：`GENERATOR_ID="ai-service-structured-v1"`；`ModelNotConfigured` / `InvalidSelection`；默认 provider=None（生产唯一状态）→ 抛 `ModelNotConfigured`；provider 输出**独立校验**（非空、无重复、⊆ 入参集合、元素为非空字符串、条数不超入参）。
- `ai/app/api/routes/generation.py`：`POST /api/v1/generation/materials`；HMAC → 严格解析 → 选择 → 响应；日志只记 kind + 槽位数（不记请求体/Claim 原文/密钥）。

### 2.2 状态与错误码
| 场景 | HTTP | 业务码 |
|---|---|---|
| 未配置模型（生产唯一状态） | 503 | **9003**（message 含 NOT_CONFIGURED，无 orderedClaimIds） |
| provider 输出违约（未知/重复/空/非字符串/返回正文） | 502 | **9004** |
| 内部鉴权失败（缺签名/错签名/过期/nonce 重放） | 503 | 9002（既有） |
| 字段/类型/额外字段（含夹带 content、text） | 422 | 1001（既有） |

**数据最小化**：请求不含简历正文、Claim 原文或任何个人事实文本——AI 服务不参与事实判定，无需看到事实内容。

### 2.3 注册与声明
`router.py` 挂载；`meta.py` 新增能力 `structured_material_generation`（**implemented=False**，注明端点就绪但模型 NOT_CONFIGURED）；`test_api_structure.py` 白名单与文档化断言同步（含"禁止 generate 字样端点"检查通过——`generation` 不含 `generate`）。

## 三、Spring 调用衔接

### 3.1 新增/修改
- **新增 `GenerationProperties`**（`app.generation.generator`）：只允许 `local-template-v1`（默认）/`ai-service`；非法值**绑定期抛异常（启动失败）**——与 `app.match.evidence-source` 同口径，禁止静默回退。
- **新增 `AiServiceMaterialSelector implements MaterialGenerator`**：复用 `InternalCallSigner`（协议零改动）、`RestClient`（既有 Bean，超时由 `app.ai.*` 控制）、严格 `JsonMapper`。
- **`ApplicationConfiguration`**：两个 `@ConditionalOnProperty` 互斥装配；`ai-service` 缺 `base-url`/`internal-secret` 时**启动即抛 IllegalStateException**（不静默降级为本地模板）。
- **`MaterialGenerator.selectFacts` 增加首个 `userId` 参数**（B1-b 契约唯一变更）：可信 userId 由服务层从认证上下文显式传入，仅用于 HMAC 签名；生成器仍**零文本输出**、仍只能返回 Claim ID——契约本质（无 content 通道）不变。理由：隐式从 SecurityContext 取身份会把服务层 Bean 耦合到请求作用域、且不可单测；显式参数使"Spring 正确传递可信 userId"可被测试直接断言。

### 3.2 调用与失败映射
`POST {app.ai.base-url}/api/v1/generation/materials`，body `{"kind": "...", "slots":[{"claimId","category"}]}`，HMAC 四头部。

| AI 侧结果 | Spring 行为 |
|---|---|
| 200 `{orderedClaimIds}` | 解析后交由 `validateSelection`（⊆ 准入集合、无重复、非空）；正文由 `MaterialContentAssembler` 组装 |
| 503 + 9003 | `BusinessException(GENERATION_MODEL_NOT_CONFIGURED=50302)`——**如实告知，不映射空选择、不回退模板** |
| 503 + 9002 | `DEPENDENCY_UNAVAILABLE(50301)`（部署密钥问题） |
| 连接失败/超时/其它 5xx | `DEPENDENCY_UNAVAILABLE(50301)` |
| 422 / 502 / 非法 JSON / 多余字段 / 空选择 | `INTERNAL_ERROR(50001)`（契约漂移 fail-closed） |
| 200 但 `modelStatus=NOT_CONFIGURED` | `GENERATION_MODEL_NOT_CONFIGURED`（双保险） |

所有失败发生在 `appendVersion` **之前**——不创建 application_version，也不创建 generation_claim_refs。

### 3.3 默认路径不变
`app.generation.generator` 缺省 = `local-template-v1`，本地模板 Bean 与 E.6-B1-b 完全一致（27 例回归全过）。

## 四、测试（真实）

### AI 服务（新增 15 例，`ai/tests/test_generation_api.py`）
未签名 503/9002；错签名 503/9002；过期时间戳 503/9002；nonce 重放 503/9002；**NOT_CONFIGURED → 503/9003 且无 orderedClaimIds**；夹带 content → 422（字段路径含 content）；slot 夹带 text → 422；空 slots → 422；非法 kind → 422；slot 缺 claimId → 422；注入 provider 正常 → 200 且**响应键恰为三个**、顺序保留；provider 未知/重复/返回正文 → 502/9004；响应不回显密钥。

### Spring（新增 12 例，`AiServiceMaterialSelectorTest`，JDK HttpServer 桩）
正常契约（响应只解析 Claim ID；**请求体无 text/无事实文本**；**HMAC 按既有协议重算签名一致**、userId 头部=入参）；503/9003 → 50302；503/9002 → 50301；连接失败 → 50301；非法 JSON → 50001；**多余 content 字段 → 50001**（严格反序列化）；空选择 → 50001；200+NOT_CONFIGURED → 50302；**端到端：AI 返回未知 Claim → 50001 零新版本零引用**；**端到端：重复 Claim → 50001**；**端到端：合法选择 → 服务端组装 content/refs，generator=generation:ai-service-structured-v1**；**端到端：NOT_CONFIGURED → 不创建版本**。

### 统计
| 范围 | 结果 |
|---|---|
| AI 服务全量 | **151 = 151 OK + 0 FAIL**（136 + 15 新增） |
| Spring 相关专项（8 类） | **195 = 195 通过 + 0 FAIL**（含 local-template 回归 27、D-1/D-2 回归 16、ApiErrorCodeContractTest 88——新错误码自动参数化扩展） |
| 后端全量 `mvnw test` | **892 = 844 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，MySQL 未连接，单列不归因） |
| 前端 | 未修改（不重复构建；上阶段 typecheck/build EXIT=0 保持） |

## 五、工程边界确认
未修改 ADR / V1–V15 / Q-17/Q-18；未执行 SQL、未连库、未启 Docker；零新增依赖（Spring 桩用 JDK `HttpServer`，AI 测试仅用既有 uvicorn）；未接入真实模型、未发送任何简历/职位/事实文本（请求只含 Claim 元数据）；未自动批准/投递/发送；`pending_identity`/D-1/D-2 与准入逻辑零改动（复用 `factsForGeneration` + `validateSelection`）。

## 六、备份与 SHA-256 对账

备份：`backups/E6-B1c-20261129T1540Z/`（5 文件 + SHA256SUMS，未覆盖历史备份）

| 文件 | 修改后（前 16 位） | 状态 |
|---|---|---|
| `ai/app/api/router.py` | `ae0a4a45…` | 修改 |
| `ai/app/api/routes/meta.py` | `5518bd3f…` | 修改 |
| `ai/tests/test_api_structure.py` | `24406101…` | 修改 |
| `ai/app/schemas/generation.py` | `23bda841…` | 新增 |
| `ai/app/services/material_selector.py` | `888b2e08…` | 新增 |
| `ai/app/api/routes/generation.py` | `15b72516…` | 新增 |
| `ai/tests/test_generation_api.py` | `067b17e9…` | 新增 |
| `server/.../common/api/ApiErrorCode.java` | `b3b32feb…` | 修改（+50302） |
| `server/.../application/config/ApplicationConfiguration.java` | `bb4635e8…` | 修改（条件装配） |
| `server/.../application/config/GenerationProperties.java` | `e0780c1e…` | 新增 |
| `server/.../application/service/AiServiceMaterialSelector.java` | `f0c14ef1…` | 新增 |
| `server/.../application/service/MaterialGenerator.java` | `e0dce69b…` | 修改（+userId 参数） |
| `server/.../application/service/LocalTemplateMaterialGenerator.java` | `d7254e14…` | 修改（签名同步） |
| `server/.../application/service/MaterialGenerationService.java` | `bcfa2d59…` | 修改（传 userId） |
| `server/src/test/.../MaterialGenerationServiceTest.java` | `aaab0164…` | 修改（Stub 签名） |
| `server/src/test/.../AiServiceMaterialSelectorTest.java` | `bf1ee285…` | 新增 |

基线哈希见 `backups/E6-B1c-20261129T1540Z/SHA256SUMS`。

## 七、未解决风险（如实声明）

1. **真实模型仍未接入**：FastAPI 生产路径恒为 NOT_CONFIGURED（503/9003）；provider 注入仅测试用，不是生产能力；
2. 切到 `ai-service` 时所有生成请求都会 503/50302（真实模型未配置的必然结果）——这是如实行为，不是缺陷；如需可用材料生成，用默认 `local-template-v1`；
3. 跨 Store commit 时点窗口、JDBC BLOCKED（46）、既有 contextLoads error 延续既往声明；
4. AI 侧未做"请求中 claimId 是否被服务端准入"的判断——准入由 Spring 唯一裁决（AI 无数据库、无事实源，也不可能判断），符合职责切分；
5. 未来真实模型若需事实文本做选择，会触及"发送个人数据到外部服务"的授权边界——需单独裁决，本阶段未开启。

## 八、结论

**建议代码阶段通过**：FastAPI 端点与 Spring 客户端契约一致（只有 Claim ID 流动，正文与准入全留 Spring）；HMAC 协议零改动且被双向重算验证；NOT_CONFIGURED 准确映射为 50302 且不创建任何版本/引用；默认本地模板路径零回归；AI 151 OK、后端全量 892（0 FAIL，47 BLOCKED/NOT_RUN 如实标注）。

**完成后停止，等待人工验收，不进入下一阶段。**

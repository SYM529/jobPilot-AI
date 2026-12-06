# 阶段 D：JobPilot AI 最终技术栈决策

调研日期：2026-11-23
证据来源：phase-d-comparison.md + project-01~07 报告

---

## 1. 技术栈确认（用户给定清单逐项评估）

### 1.1 前端：Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios

**结论：✅ 全部保留。**

| 组件 | 决策 | 理由 |
|---|---|---|
| Vue 3 + TypeScript | 保留 | 用户熟悉栈；组合式 API 适合审核工作流等复杂交互。 |
| Vite | 保留 | 构建快，与 Vue 生态契合。 |
| Element Plus | 保留 | 表格/表单/审批卡片组件齐全，适合投递管理、审核界面。 |
| Pinia | 保留 | 管理会话、当前岗位、审核草稿状态。 |
| Vue Router | 保留 | 标准路由。 |
| Axios | 保留 | 统一封装 API 客户端、401 刷新、错误映射。 |

**调研依据**：七个项目中前端最完整的是 JobSync（Next.js 16 全栈）和 Dossier（Next.js + Tiptap/Nivo）。它们证明"审核工作台 + 数据表格 + AI 对话"这一交互范式可行；但用户既定 Vue 前后端分离更利于团队分工与后端多租户隔离，且避免 Next.js 全栈的"前端直连 DB"耦合（JobSync 的 actions 层虽做了守卫，但结构守卫本身说明风险存在，见 07 报告 L106）。

### 1.2 后端：Spring Boot 3 + Java 17 + Spring Security + MySQL >= 8.0.16 + Flyway

**结论：✅ 全部保留。**（环境提示：当前机器 JDK 11，开发前需升级 JDK 17+——阶段 A 发现项）

| 组件 | 决策 | 理由 |
|---|---|---|
| Spring Boot 3 + Java 17 | 保留 | 多租户、状态机、事务、审计等企业能力成熟；与 AI 服务解耦。 |
| Spring Security | 保留 | 实现 JobSync 式的纵深鉴权（User 上下文 + 资源归属校验）。 |
| **MySQL >= 8.0.16**（最低版本硬约束） | 保留 | JSON 列可存 raw payload / AI 输出；事务与唯一索引支撑幂等；**8.0.16 是 CHECK 约束被真正强制执行的最低版本**（本设计多处依赖 CHECK：evidence_type 与 confirmation_log_id / resume_version_id 的联动、禁止 Evidence 自指），低于该版本 CHECK 被静默忽略，约束失效。 |
| Flyway | 保留 | 版本化迁移，避免 JobSync "仅 1 个 init migration"的演进问题。 |

**MySQL 最低版本声明（D.2.4 问题5）**：
- **统一要求 `MySQL >= 8.0.16`**，不得只写"MySQL 8"（8.0.0–8.0.15 的 CHECK 约束不生效）。
- **开发环境**：本地实例与 CI 服务容器均固定 `8.0.16+`；Docker 镜像建议 `mysql:8.0.36` 或更新补丁版（**仍属 MySQL 8.x，不升级到 MySQL 9**）。
- **版本一致性校验**：应用启动时执行 `SELECT VERSION()` 并断言 `>= 8.0.16`，不满足则**快速失败**（与"配置集中校验、启动即失败"原则一致）。
- **与 CHECK 设计对齐**：本设计的 CHECK 约束（`evidence_type` 与 `confirmation_log_id`/`resume_version_id`/`doc_key` 联动、`superseded_by_evidence_id <> evidence_id`）**在 8.0.16 以下会被静默忽略**，因此该版本是**功能前置条件**而非建议值。
- **不擅自升级**：技术选型仍为 MySQL 8；MySQL 9 不在本轮评估范围。

**调研依据**：JobSync（07）是唯一真多租户范本，其 `{id,userId}` 复合查询、requireUser 结构守卫、零 raw SQL 的思想直接用 Spring Security + MyBatis/JPA 实现更自然；career-ops（04）的目录锁/原子报告编号在 Java 中应改为数据库唯一约束 + 行锁，能力更强。

### 1.3 AI 服务：Python + FastAPI + Pydantic

**结论：✅ 保留独立服务。**

**理由（回答用户问题 2）**：
- jobagent（03）与 Dossier（06）证明"AI 任务独立于业务后端"是可行且清晰的边界：jobagent 的 llm.structured + Pydantic、Dossier 的 BaseProvider 抽象（timeout/cancel/JSON 一次重试）+ AiUsage 记账。
- AI 生态（Anthropic/OpenAI SDK、pydantic 校验、未来可能的 LangGraph）在 Python 侧最成熟；Java 侧只保留业务编排。
- 独立服务让"事实核验（Verifier）"可作为独立模块，与生成服务解耦（用户第五步要求）。

**AI 服务职责**：简历解析、Claims 提取、岗位匹配维度打分、简历定制生成、招呼语/回复生成、Verifier 语义审查、AI Provider 抽象。**不负责**：用户鉴权、数据库事务、投递状态、审批状态机（这些在 Java 后端）。

### 1.4 基础设施

| 组件 | 决策 | 理由 |
|---|---|---|
| Docker Compose | 保留 | 本地开发与部署统一；参考 career-ops（多 compose 但 JobPilot 只需一个基础 + 可选 OTel 延后）。 |
| Nginx | 保留 | 前端静态 + API 反向代理 + TLS 终止。 |
| **Redis** | **MVP 不引入，第二阶段按需** | 理由见下。 |

---

## 2. 六个关键架构问题的明确回答

### Q1：是否保留前后端分离架构？——**是**
Vue 前端只通过 REST 与 Spring Boot 通信；Spring Boot 负责鉴权、业务、DB；FastAPI 只被 Spring Boot 内部调用（不直接暴露给浏览器）。避免 JobSync/Dossier 那种"前端框架全栈化"带来的前端直连数据风险。

### Q2：是否需要独立 Python AI 服务？——**是**
理由见 1.3。这是三个进程（Vue / Spring Boot / FastAPI）的清晰分层，不是过度设计——AI 推理的失败隔离、模型切换都需要独立边界。（**成本记账澄清 D.2**：MVP 只在 ai_tasks.result_json 记 token 用量，不做费用换算/报表；完整成本系统推迟第二阶段，见 system-architecture §7.6。）

### Q3：是否需要 Redis？——**MVP 不需要，第二阶段按需**
- 用户给定栈中 Redis 用于"缓存和异步任务"。但 MVP 异步任务量小，Spring `@Async` + ai_tasks 表即可：**worker 用原子条件 UPDATE 领取（affected==1）+ locked_by/lease_until 租约 + lease_generation fencing token + 业务事务内五条件守卫（id/status/locked_by/lease_generation/lease_until）+ 失败重试带所有权条件 + next_retry_at 退避 + 过期回收**（D.2.3），无需 Redis 分布式锁。AI 网络调用放在数据库事务之外，事务只做毫秒级代次校验与落库。
- career-ops 用目录锁、JobSync 用 DB 唯一约束、jobagent 用 threading.Lock——**没有一个是靠 Redis 起家的**。Redis 应在"多实例部署 + 高频任务队列 + 分布式锁"时才引入。
- 引入时机：第二阶段做"平台自动同步"或"多实例部署"时，用 Redis 做分布式锁 + 任务队列 + 限流。

### Q4：是否需要消息队列（Kafka/RabbitMQ）？——**不需要**
MVP 与可预见第二阶段都没有高吞吐异步需求。ai_tasks（原子领取 + lease 租约 + 过期回收 + 幂等键）+ Spring @Async 足够，DB 任务表即充当可靠队列。消息队列是第三阶段"团队协作/企业功能"才评估的组件。

### Q5：是否需要 LangGraph？——**MVP 不需要，第三阶段评估**
- ai-job-search（02）证明纯提示词 + 确定性 Python 工具（posting_guard/rank_state）就能组织可靠工作流，无需图编排框架。
- jobagent（03）的 Tailor↔Verifier 循环是一个简单 for 循环（最多 3 轮），不值得引入框架。
- LangGraph 适合"多 Agent 动态分支 + 长时状态"的复杂场景，JobPilot 的 AI 流程是固定管线（解析→提取→匹配→生成→核验），用 FastAPI 内的显式函数编排即可。
- 触发条件：当出现"≥5 个 Agent + 动态路由 + 需要跨会话状态机"时再评估。

### Q6：是否需要独立 Agent 服务？——**不需要**
MVP 的"Agent"就是 FastAPI 内的角色化函数（模拟 jobagent 的模块化 Agent），加上 Spring Boot 的审核工作流。MCP/Agent 编排是第三阶段能力；JobSync（07）的 Agent tools + 审批门、Dossier（06）的 MCP server 可作为第三阶段参考，但 MVP 不做独立 Agent 服务。

### Q8（D.1 新增，D.2 完整化）：Spring Boot ↔ FastAPI 之间如何鉴权？
- **MVP 明确选 HMAC-SHA256**（原"或 mTLS"模糊表述已删）；全链路**内部 HTTPS**（不得出现 HTTP 明文）。
- 签名纳入：method(大写) + 规范化 path/query + body 原始字节 SHA-256 + user_id + timestamp(Unix秒,±5min) + nonce + key_id；`hmac.compare_digest()` 恒定时间比较。
- **规范化边界（D.2.2 → D.2.4 定稿，两端必须逐字节一致）**：
  - **拆分优先**：原始 query 按 `&` 拆、每段按**第一个 `=`** 拆 name/value（`%26`/`%3D` **不是**分隔符，不得先解码）；name/value 分别独立解码一次。
  - 解码后按 RFC3986 重编码（十六进制大写）；**`+` 视为字面加号 → `%2B`**；空格 → `%20`（禁止输出 `+`）。
  - **非法输入一律 400 拒绝**：非法百分号编码、非法 UTF-8（禁替换字符）、空参数名。
  - 排序：**按解码后 name 的 UTF-8 字节序**，同名按 value 字节序，**保留重复项**；空值 `a=`、无等号 `a`→`a=`；空 query 与仅有 `?` 等价（都不加 `?`）。
  - **raw path 取值（D.2.4）**：**Spring 发送端**取本次实际发出请求的 `URI.getRawPath()`（与实际发出字节一致，不用浏览器入站 path）；**FastAPI 接收端**取 ASGI `scope["raw_path"]`，**禁止用 `request.url.path`**（已解码，`%2F`→`/`）；`%2F` 全程不解码。
  - **代理契约**：Spring→FastAPI 走 Docker 内网直连不经 Nginx；若必须经代理，**只允许 TLS 终止，不得改写/解码 path**，否则 401 属预期。
  - 签名串术语**统一为 `path_query`**；两侧**共用 27 条规范化测试向量**（`spec/hmac-vectors.json`）在 CI 双侧断言；**未实算的签名值不得写入文档**（本文只固定 `path_query` 期望值）。
- **验签顺序（D.2.1）**：key_id → timestamp窗口 → 算 body_hash → 构造签名串 → 算 HMAC → compare_digest 验签 → **验签成功后才 INSERT nonce** → 唯一冲突判重放 → 执行。**无效签名绝不写 nonce**。
- **业务失败 nonce 仍消耗**：客户端重试须用新 nonce，业务幂等键保持稳定（nonce 防重放、幂等键防重复副作用）。
- **防重放必须有实际 nonce 单次使用**：MySQL `ai_request_nonces(nonce PK UNIQUE, ...)` 唯一插入判重放（仅字段≠防重放）；详见 system-architecture §6.6。
- key_id 支持密钥轮换（新旧并存过渡）；userId 由 Spring 从 TenantContext 填 `X-JobPilot-User-Id` 并纳入签名，FastAPI 校验签名后才采信。
- 数据最小化：只传当前用户 claims 快照 + 任务参数；FastAPI 不访问业务 DB（除 nonce 表）、不跨用户缓存。
- **待决策**：nonce 表归属、密钥存储/轮换周期、内部 TLS 证书管理；落地前不宣称完整防重放。

### D.1 复审：不必要组件清理
| 组件 | 原状态 | 复审结论 |
|---|---|---|
| 高级统计分析（Nivo 类图表库） | 推迟第二阶段 | **从技术栈移除**：MVP/第二阶段用 Element Plus 图表或简单表格即可，不引入 Nivo 等重型图表依赖（Dossier/JobSync 的 nivo 属演化结果，非起点） |
| gRPC（内部通信） | 总表中"HTTP/gRPC" | **MVP 统一为内部 HTTPS + JSON**（明确不用 HTTP 明文；gRPC 第三阶段多服务时再评估） |
| OTel/自研监控 | 未列入技术栈 | **确认不引入**：用 Spring Boot Actuator + Micrometer 起步，不自研（规避 Dossier 自研 OTLP 复杂度） |
| 多 AI Provider | 推迟第二阶段 | 保留 Provider 接口，MVP 固定 1 家（复审确认合理） |

### Q7：哪些组件可推迟到第二阶段？
| 推迟项 | 何时引入 |
|---|---|
| Redis（缓存/分布式锁/限流） | 第二阶段：平台自动同步或多实例部署 |
| 消息队列 | 第三阶段：企业/团队协作 |
| LangGraph / 独立 Agent 服务 | 第三阶段：多 Agent 动态编排 |
| 多 AI Provider 切换 | 第二阶段：MVP 先固定一个 Provider（预留 Provider 接口） |
| ~~高级统计分析（Nivo 类图表）~~ | **D.1 移除**：不引入重型图表库 |
| 平台自动同步适配器 | 第二阶段（且需平台授权） |

---

## 3. 最终技术栈总表

```
┌─────────────────────────────────────────────────┐
│ 前端  Vue3 + TS + Vite + Element Plus + Pinia   │
│       + Vue Router + Axios                      │
└──────────────────┬──────────────────────────────┘
                   │ HTTPS/REST (JWT)
┌──────────────────▼──────────────────────────────┐
│ 业务后端  Spring Boot 3 / Java 17               │
│   Spring Security (多租户) + MySQL>=8.0.16 + Flyway │
│   模块：用户/简历/Claims/岗位/匹配/审批/投递/   │
│         面试/审计/异步任务(ai_tasks)            │
└──────────────────┬──────────────────────────────┘
                   │ 内部 HTTPS/JSON (内部令牌鉴权, 见 §Q8)
┌──────────────────▼──────────────────────────────┐
│ AI 服务  Python + FastAPI + Pydantic             │
│   Provider 抽象(Anthropic/OpenAI/Ollama 预留)   │
│   AI任务：解析/提取/评分/定制/招呼语/Verifier   │
└─────────────────────────────────────────────────┘
基础设施：Docker Compose + Nginx（Redis 第二阶段）
```

## 4. 与调研项目的对照说明

| 我们的选择 | 受哪个项目启发 | 规避了哪个项目的坑 |
|---|---|---|
| 前后端分离 | — | JobSync/Dossier 全栈耦合；career-ops 扁平脚本 |
| 独立 AI 服务 | jobagent、Dossier | Dossier 自研 OTel 的复杂度；JobSync 5 Provider 堆砌 |
| MySQL + Flyway | JobSync Prisma 模型 | JobSync 仅 1 migration、jobagent YAML 单文件无版本 |
| DB 唯一约束做幂等 | JobSync 部分唯一索引 | career-ops 目录锁在分布式环境失效 |
| 不引入 Redis/MQ/LangGraph MVP | ai-job-search 确定性工具 | BossHunter/JobSync 的重依赖 |
| CI 跑全测试 | career-ops、ai-job-search | jobagent 无测试、BossHunter CI 不跑 pytest、Dossier CI 仅 release |

（所有决策可追溯至 phase-d-comparison.md 与 01-07 报告）

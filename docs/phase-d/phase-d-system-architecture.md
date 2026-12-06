# 阶段 D：JobPilot AI 系统架构设计

调研日期：2026-11-23
证据来源：phase-d-comparison.md、phase-d-tech-stack.md、project-01~07

---

## 1. 整体系统架构图

```mermaid
flowchart TB
    subgraph FE[前端 Vue3]
        UI[审核工作台/投递管理/事实库/设置]
    end
    subgraph BE[业务后端 Spring Boot 3]
        GW[Security 过滤器链<br/>JWT + TenantContext]
        MOD[业务模块层<br/>用户/简历/Claims/岗位/匹配/审批/投递/面试/审计]
        SVC[领域服务层<br/>状态机/Verifier编排/幂等/权限]
        REPO[数据访问层<br/>MyBatis/JPA + user_id 强制过滤]
        TASK[异步任务 @Async + ai_tasks 表]
    end
    subgraph AI[AI 服务 FastAPI]
        PROV[Provider 抽象]
        T1[简历解析]
        T2[Claims 提取]
        T3[岗位评分]
        T4[简历定制]
        T5[招呼语/回复]
        T6[Verifier 语义审查]
    end
    DB[(MySQL 8<br/>全部表带 user_id)]
    FS[(对象存储/本地<br/>简历原件, user_id 前缀)]

    UI -->|REST/JWT| GW --> MOD --> SVC --> REPO --> DB
    MOD --> FS
    SVC -->|内部 HTTPS/JSON + HMAC| PROV
    TASK --> DB
    PROV --> T1 & T2 & T3 & T4 & T5 & T6
    T1 & T2 & T4 & T5 --> T6
```

## 2. 前后端与 AI 服务职责划分

| 层 | 负责 | 禁止负责 |
|---|---|---|
| Vue 前端 | 展示、用户交互、待审核内容呈现、审批点击、文件上传 | 直接调 AI 服务；本地保存敏感事实；自行判断"通过" |
| Spring Boot | 鉴权/授权、业务状态机、审批状态机、DB 事务、审计、幂等、调用 AI 编排 | 直接调用 LLM SDK；把 AI 返回当事实 |
| FastAPI | 文档解析、LLM 推理、结构化输出、语义核验 | 用户鉴权、DB 事务、审批状态、投递状态 |

## 3. 核心业务模块（14 个，职责/输入/输出/依赖/禁止）

> D.2.1 阶段标注：模块 1-10、12-14 为 MVP；**模块 11 面试管理为第二阶段 B**（MVP 投递管理只记录投递结果，不做面试轮次/日历/offer 跟踪）；模块 5 的平台自动适配器为第二阶段，MVP 仅手动导入。

| # | 模块 | 职责 | 输入 | 输出 | 依赖 | 禁止 |
|---|---|---|---|---|---|---|
| 1 | 用户与权限 | 注册登录、JWT、TenantContext、资源归属校验 | 凭据 | session/用户上下文 | Spring Security | 信任前端传的 userId |
| 2 | 简历管理 | 上传原件、格式校验、版本管理 | 文件 | resume + resume_version | 对象存储, AI解析 | 覆盖历史版本 |
| 3 | Claims Bank | 事实 CRUD、来源、版本、确认状态 | AI提取/用户补充 | claim + evidence | #2, #14 | 自动认定 AI 提取为真实 |
| 4 | Verifier | 程序化+语义核验，输出 passed/failed/needs_review | 生成内容+claim引用 | 核验报告 | #3, AI服务 | 把 LLM "通过"当唯一依据 |
| 5 | 岗位导入与标准化 | **MVP 手动导入**（公开API适配器第二阶段）、canonical URL、标准化 | JD文本/URL | job + raw_payload（MVP 无 job_sources） | — | 模拟登录/绕验证码/私有接口 |
| 6 | 岗位匹配 | LLM 维度打分 + 程序加权分档 + 硬否决 | job + **允许正常事实消费的 Claim**（已验证、未删除、family 非身份待定） | job_match + reasons/gaps | #3, AI服务 | 用不可解释的单一分 |
| 7 | AI 简历定制 | 基于**允许正常事实消费的 Claim** 生成定制简历（强制 claim 引用） | job + **允许正常事实消费的 Claim**（已验证、未删除、family 非身份待定） | application_version(drafted) | #3, #14 | 不引用事实直接生成 |
| 8 | 招呼语/HR回复 | 生成招呼语与回复建议，事实与承诺检查 | job+**单条HR消息文本**+**允许正常事实消费的 Claim**（MVP 不依赖 conversations） | 待审核文本→application_versions(kind=reply) | #3, #14 | 自动发送 |
| 9 | 人工审核 | drafted→reviewed→approved，内容哈希绑定 | 草稿+用户操作 | approval 记录 | #12 | 审核通过=执行成功 |
| 10 | 投递管理 | 用户自行投递后的记录、状态、去重 | 用户确认的投递结果 | application/状态 | #9 | 自动向平台提交 |
| 11 | 面试管理（**第二阶段 B**） | 面试Event、跟进、结果 | 用户输入 | interview/offer | #10 | 自动发邮件/消息 |
| 12 | 操作审计 | 关键操作日志（谁/何时/改了什么） | 各模块事件 | action_log | 全模块 | 记录密码/令牌/隐私 |
| 13 | AI Provider 抽象 | 模型配置、密钥、超时/重试、成本记账 | 任务+配置 | 模型输出 | ai_tasks | 在代码硬编码密钥 |
| 14 | 异步任务 | 长任务入队、状态、失败补偿 | 任务请求 | ai_tasks 状态 | DB | MVP 引入 MQ/Redis |

## 4. 核心业务调用链（真实业务流程）

```
用户注册登录 → JWT + TenantContext(#1)
上传简历 → #2 存原件 → #14 任务 → AI: T1解析 → 用户确认 → #3 逐条登记 Claim(带 evidence)
导入岗位(JD文本/URL) → #5 标准化(canonical URL, raw_payload保留) → job
#6 匹配：claims + job → AI T3 打维度分(Pydantic) → Java 程序加权分档 + 硬否决 → job_match(reasons/gaps)
#7 定制：claims(必引 claim_id) → AI T4 生成 → #4 Verifier:
      A程序: claim_id有效/数字/日期/雇主/技能白名单/跨用户引用
      B语义: AI T6 审查夸大/参与→负责/熟悉→精通/团队→个人
      → passed/failed/needs_review → #9 审核工作流(drafted)
#8 招呼语/HR回复：单条HR消息文本+claims → AI T5 → #4 核验 → #9 审核（MVP 无 conversations/chat_messages，结果存 application_versions.kind=reply）
用户审核(#9)：drafted→reviewed→approved（内容哈希绑定）
用户**自行**在招聘平台投递/发消息（系统不代做）
用户回填结果 → #10 投递记录 → #11 面试/结果 → #12 全程审计
```

## 5. 人工审核与执行安全（用户第七步）

### 5.1 状态机（D.1 复审修订，严格分离）
```
drafted → reviewed → approved → user_action_required → completed / failed
    ↑          │            │              │
    │          │            │              ├─ user_reported_done（用户自述完成）
    │          │            │              └─ verified_done（平台验证完成，MVP 不实现）
    │          │            └─(consume)→ consumed（审批单次使用）
    │          └─(驳回)→ drafted
    └─(任何内容变更/content_hash变化)→ drafted（旧审批 voided）
```
状态语义（复审五明确定义）：
| 状态 | 含义 | 谁写入 |
|---|---|---|
| drafted | AI 已生成，未经用户检查 | 系统（生成后） |
| reviewed | 用户已检查内容（**不等于批准**） | 用户 |
| approved | 用户批准**特定版本**（绑 content_hash + version） | 用户 |
| user_action_required | 需要用户自行去招聘平台操作 | 系统（批准自动流转） |
| completed | 操作完成的记录（区分 completion_source） | 用户回填 / 未来平台验证 |
| failed | 用户操作失败或系统处理失败 | 用户回填 / 系统 |

### 5.2 审批机制细化（复审五 Q1-Q7，D.2 完善单次消费）
- **唯一内容源**：application_versions 是内容版本与哈希的唯一真相源；applications 不重复存 content_hash；approval 绑 application_version_id + 复制 content_hash。
- **三元组归属（D.2.1）**：approvals 用 `FOREIGN KEY (user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)`，一次保证"version 属于该 application 且同 user"（两条二元外键做不到）；另 `(user_id, application_id) → applications(user_id, id)`。父表前提：applications `UNIQUE(user_id,id)`、application_versions `UNIQUE(user_id,application_id,id)`。
- **content_type 一致性**：approvals.content_type 必须等于 application_versions.kind。
1. **内容变化使旧审批失效**：内容修改（refine/regenerate）→ 新 version + 新 hash → 旧 approval 置 voided（**同一事务**）。
2. **消费事务边界与锁顺序（D.2.2 统一为父记录锁）**：
   ```
   BEGIN;
   SELECT id FROM applications WHERE id=:appId AND user_id=:uid FOR UPDATE;              -- ① 父锁(串行化锚点)
   SELECT id,content_hash,kind FROM application_versions
     WHERE id=:verId AND user_id=:uid AND application_id=:appId FOR UPDATE;              -- ② 版本
   SELECT id,status,consumed_at,content_hash,expires_at,content_type FROM approvals
     WHERE id=:approvalId AND user_id=:uid AND application_id=:appId
       AND application_version_id=:verId FOR UPDATE;                                      -- ③ 审批
   -- 校验：status='approved' AND consumed_at IS NULL AND hash 相等 AND kind 相等 AND 未过期
   UPDATE approvals SET status='consumed', consumed_at=NOW()
     WHERE id=:approvalId AND user_id=:uid
       AND application_id=:appId AND application_version_id=:verId
       AND content_type=:versionKind
       AND status='approved' AND consumed_at IS NULL
       AND content_hash=:expectedHash AND (expires_at IS NULL OR expires_at>NOW());       -- ④ 原子消费(9 项条件与校验逐项一致)
   -- ⑤ 业务副作用 + action_log（同一事务）
   COMMIT;  -- COMMIT 成功后才对外返回 200
   ```
   affected==1 才继续；否则 ROLLBACK → 409（已消费/过期）/422（hash 或 kind 不一致）。**固定加锁顺序 ①②③，防死锁**。
   **条件完整性（D.2.3）**：`id / user_id / application_id / application_version_id / content_type / status / consumed_at / content_hash / expires_at` **九项必须全部写进 UPDATE 的 WHERE**——任一条件只在 Java 侧判断而不进 WHERE，就留下"校验通过后条件被并发改写"的 TOCTOU 窗口。
3. **内容更新与消费的互斥（D.2.2 关键）**：
   - 内容更新事务同样**先锁 `applications` 父行**（`FOR UPDATE`），再插新 version、再把旧 approval 置 voided。
   - 两者共用同一把父行锁 → **在数据库层形成可验证的串行化关系**（不是"应用层约定"）。
   - 验证方式：双线程并发测试（一个 refine、一个 consume），断言只有一个成功，且成功后旧 approval 必为 voided 或 consumed，不存在"both succeed"。
4. **过期判断参与原子消费条件**（`expires_at>NOW()` 写进 UPDATE 的 WHERE），不只在 Java 侧判断。
5. **事务能力边界（D.2.2 明确）**：数据库事务只保证本库内审批状态与业务记录原子一致，**不能回滚外部平台操作**。MVP 不自动投递/不自动发消息，故无此风险；第二阶段若引入外部调用，必须"本地记 intent → 外部幂等执行 → 本地 confirm"补偿，不假设事务覆盖外部副作用。
6. **重复消费**：affected=0 → 409，无副作用，记 action_log。UQ 只防重复审批记录，不是消费保证。
7. **"已投递" ≠ 平台确认成功**：`applications.completion_source` 区分 user_reported（MVP 唯一）/platform_verified（MVP 不实现）；UI 标注"自述，未经平台验证"。
8. **失效场景**：内容修改/重新生成→voided；撤销/驳回→voided；过期→消费拒绝。**已 consumed 的审批不得被 voided**（历史凭证），只新增版本 + 新建 drafted 审批。
9. **历史记录**：MVP 复用 action_logs；第二阶段视复杂度再拆 approval_history。
10. **失败与撤销**：failed 记 failure_reason；withdrawn 独立终态；撤销需二次确认 + 审计。

### 5.3 幂等与审计
- 幂等键：`approval_id + action_type` 唯一约束；`applications UQ(user_id, job_id)` 防重复投递记录；任务 UQ(user_id, idempotency_key)。
- 审计：所有状态变更写 action_log（actor = JWT user 或 internal service，非前端参数），含 before/after、content_hash、时间戳；**禁止记录密码/令牌/简历正文**。
- MVP 禁止：模拟登录、绕验证码、绕风控、私有接口、自动提交简历、自动发送消息（对齐用户总原则）。

## 6. 多租户数据隔离方案（D.1 复审修订，借鉴 JobSync 唯一范本）

### 6.1 Spring Security 如何识别当前用户（复审一 Q1-Q3）
1. 登录：Spring Security `DaoAuthenticationProvider` + BCrypt 校验 `users.password_hash`，登录成功签发 **JWT**（access token 短时效 + refresh token 存服务端）。
2. `JwtAuthenticationFilter` 解析 JWT → 校验签名/过期 → `Authentication.principal = UserPrincipal(id, email)` → 写入 `SecurityContextHolder`。
3. `TenantContext`（ThreadLocal）**只从 `SecurityContextHolder` 的 principal.id 写入**，在过滤器链最前设置、`finally` 清除（防线程池串号）。
4. **userId 完全来自服务端认证上下文**：Controller 方法签名**不得**出现 `userId` 请求参数/DTO 字段；所有 DTO 不接收 userId；Service 一律用 `TenantContext.getUserId()` 或 `requireUser()`。
5. 前端传 userId 的风险处理：即使请求体/路径携带 userId 也**忽略并记为可疑审计事件**；DTO 用 `@JsonIgnoreProperties` 拒绝 userId 反序列化；禁止 `@PathVariable userId` 形式的资源路径。
6. 待决策【开发实现】：refresh token 撤销机制、JWT 轮换策略、并发会话策略——MVP 采用简化版（access 2h / refresh 30d），上线前安全评审。

### 6.2 多租户安全调用链图（新增，复审一要求）
```mermaid
flowchart TD
    A[前端 Vue 请求] -->|JWT Header| B[Spring Security Filter Chain]
    B --> C[JwtAuthenticationFilter<br/>验签/过期 → principal.id]
    C --> D[TenantContext 写入<br/>ThreadLocal = principal.id]
    D --> E[Controller<br/>不接收 userId 参数]
    E --> F[Service requireUser()<br/>从 TenantContext 取 userId]
    F --> G[Repository 拦截器<br/>强制 WHERE user_id = ctx]
    G --> H[(MySQL<br/>user_id 复合唯一键/复合外键)]
    F -->|内部调用| I[AiClient<br/>注入内部服务令牌 + user_id 声明]
    I --> J[FastAPI<br/>校验内部令牌 → 只接受快照数据<br/>不信任任何外部 userId]
    D -.finally 清理.-> K[请求结束]
    F --> L[MCP/cron<br/>owner 来自 DB 行]
```

### 6.3 Controller / Service / Repository 三层隔离（复审一 Q4）
| 层 | 强制措施 | 违规拦截 |
|---|---|---|
| Controller | 不声明 userId 参数；资源 ID 用业务 ID；`@Valid` DTO | 静态扫描：Controller 签名含 userId → 构建失败 |
| Service | 所有方法首行 `Long uid = requireUser()`；按 ID 查询一律 `{id, uid}` 复合条件 | 结构守卫测试扫描：`findById(id)` 无 uid → 告警 |
| Repository | MyBatis 拦截器自动注入 `WHERE user_id=#{ctx}`；`SELECT ... WHERE id=? AND user_id=?` | 代码评审 + 集成测试断言 |
| 数据库 | 复合唯一键 `UQ(user_id, ...)`；**复合外键**（见下） | DB 拒绝跨用户关联 |

### 6.4 复合外键防跨用户关联（复审一 Q5 / D.2.1 统一阶段）
- 关键子表用**复合外键**绑定"父记录 + 同一 user_id"，阻止把 A 用户子记录挂到 B 用户父记录。**以下外键在 MVP 建表时即创建**（与 database-design §2 一致）：
  - `application_versions(user_id, application_id)` → `applications(user_id, id)`（前提 applications `UNIQUE(user_id,id)`）
  - `approvals(user_id, application_id, application_version_id)` → `application_versions(user_id, application_id, id)`（三元组，比二元更强，保证 version 属于该 application）
  - `claim_evidence(user_id, claim_id, claim_family_id)` → `claims(user_id, claim_id, claim_family_id)`（**D.2.4：一条外键同时校验"版本存在 + 同 user + family 与该版本一致"**）；`claim_evidence(user_id, resume_version_id)` → `resume_versions(user_id, id)`；**`claim_evidence(user_id, confirmation_log_id)` → `action_logs(user_id, id)`（D.2.2 问题4，确认记录同用户）**
  - **`claim_evidence(user_id, claim_family_id, superseded_by_evidence_id)` → `claim_evidence(user_id, claim_family_id, evidence_id)`（D.2.4 替换 D.2.3 的 claim_id 域方案：替代链按 **family** 归属，**允许跨 Claim 版本**（V1 证据 → V2 证据），但跨 family / 跨用户仍被 DB 拒绝；`superseded_by_evidence_id` 可 NULL，CHECK 禁止自指；环形链由应用层遍历拒绝）**
  - **`claims(user_id, claim_family_id, supersedes_id)` → `claims(user_id, claim_family_id, id)`（D.2.4：版本替代链只能同用户、同逻辑事实；原 D.2.1 的 `(user_id, supersedes_id)` 允许跨 family 指向，已废弃）**
  - `generation_claim_refs(user_id, claim_id)` → `claims(user_id, claim_id)`；`(user_id, evidence_id, claim_id)` → `claim_evidence(user_id, evidence_id, claim_id)`；`(user_id, application_version_id)` → `application_versions(user_id, id)`
- **第二阶段表**（`conversations`、`chat_messages`、`interviews`）的复合外键在 B 阶段建表时创建：
  - `chat_messages(user_id, conversation_id)` → `conversations(user_id, id)`（**D.2.1 修正：关联 conversations，不是 application_id——chat_messages 无 application_id 字段**）。
- 写操作前 Service 仍做归属校验（双保险），DB 约束为最后防线。
- **阶段统一（D.2.1）**：MVP 复合外键在 Sprint 2 数据模型定稿时创建（与 database-design 一致，不再是"MVP 只靠应用层"）；性能与 Flyway 迁移顺序在实现时评估。

### 6.5 下载/导出/更新/删除的所有权校验（复审一 Q6，新增）
| 操作 | 校验 |
|---|---|
| 简历原件下载/预览 | 按 `resumes.id + user_id` 查记录 → 取 `original_file_key`（key 含 user_id 前缀）→ 生成短时效签名 URL |
| Claims/Evidence 导出 | 导出范围固定为 `WHERE user_id = ctx`，不接受外部传入的 user_id |
| 岗位/投递更新删除 | Service 用 `{id, uid}` 查存在性，不存在返回 404（**不泄露资源是否存在**） |
| 批量操作 | 先按 uid 过滤出可操作 ID 集合，再执行；跨用户 ID 直接忽略并记审计 |
- 待决策【测试验证】：每类操作至少 1 个跨用户越权测试（A 用户操作 B 用户资源 → 404/403）。

### 6.6 FastAPI 服务间鉴权（复审一 Q7/Q8，D.2 完整化 HMAC 规范）
**原则：FastAPI 不暴露公网，不接受浏览器直连，不信任任何客户端传入的 userId。MVP 明确选择 HMAC 方案（不再写"或 mTLS"的模糊表述）。**

**签名规范（MVP HMAC-SHA256）**——逐项明确纳入签名的要素（D.2 十要点）：
| 要素 | 是否纳入签名 | 说明 |
|---|---|---|
| HTTP method | ✅ 纳入 | 防方法替换 |
| `path_query`（path + 可选 `?` + 规范化 query） | ✅ 纳入 | 防路径替换、防参数篡改 |
| 请求体 SHA-256 | ✅ 纳入 | `body_hash = SHA256(raw_body)` 写入签名串，防篡改 |
| user_id（X-JobPilot-User-Id） | ✅ 纳入 | 防篡改 userId 冒充他人 |
| timestamp | ✅ 纳入 | 有效窗口 **±5 分钟**（D.2 定） |
| nonce | ✅ 纳入 | 单次使用（见下） |
| key_id | ✅ 纳入（头中明文 + 参与签名） | 用于密钥轮换选 key |
- 签名串：`HMAC_SECRET(key_id) = UPPER(method)\npath_query\nbody_hash\nuser_id\ntimestamp\nnonce\nkey_id`（**术语统一为 `path_query`，不写 `path`**）；放 `Authorization: HMAC key_id=<..>,ts=<..>,nonce=<..>,sig=<hex>`。

**规范化规则（D.2.1 补充 / D.2.2 补齐边界，签名必须两端逐字节一致）**：

> 总原则：**Spring Boot（发送方）与 FastAPI（接收方）必须对同一请求生成完全相同的规范化串**。以下规则任何一条不明确，都会导致"签名对不上"或"攻击者构造等价但不同串"。

1. **HTTP method**：统一**大写**（GET/POST/PUT/DELETE），不做任何重写。
2. **path（D.2.4 明确两端取值来源，此前只写"raw path"过于笼统）**：
   - **Spring Boot（发送端）**：从**本次实际发出的 HTTP 请求 URI** 取 raw path —— 即 `HttpRequest.getURI().getRawPath()`（`RestTemplate` 用 `UriComponentsBuilder.build(true)` 保留编码；`WebClient` 用 `uri(URI.create(rawUri))`，不要用会重新编码的 `String` 重载）。**必须与实际发送给 FastAPI 的请求逐字节一致**；不得使用浏览器入站请求的 path（那可能带前端前缀 `/api/...`）。
   - **FastAPI（接收端）**：从 **ASGI `scope["raw_path"]`（bytes）** 取原始路径字节，`decode("ascii")` 仅用于转字符串（不做百分号解码）；**禁止使用 `request.url.path`**（Starlette 已解码并可能归一，`%2F` 会变成 `/`，两端必然不一致）。
   - **`%2F` 不得被提前解码为 `/`**：path 全程按原样字节参与签名；`/ai/%2Fscore` 与 `/ai//score` 是**两个不同**的规范化结果。
   - 路径**不做解码再编码**、**不做大小写变换**、**尾斜杠不归一**（`/a/` ≠ `/a`）。
   - **反向代理契约（D.2.4）**：**Spring → FastAPI 走 Docker 内网直连，不经过 Nginx**（Nginx 只服务"浏览器 → Spring"方向），因此不存在前缀剥离导致的签名偏移。若某部署确需中间代理：
     - 代理**只允许做 TLS 终止**，**不得**改写 path、不得增删尾斜杠、不得解码 `%XX`、不得合并 `//`；
     - 任何路径重写都会使 `path_query` 与发送端签名不符 → FastAPI 返回 401（**这是预期行为，不是 bug**，必须改配置而非改签名逻辑）；
     - 两侧契约与 `nginx.conf` 必须同步维护（同一 PR 内变更）。
3. **query 规范化（D.2.2 补齐边界 / D.2.3 补 `+` 与非法编码 / D.2.4 补拆分规则）**：
   - **先按原始分隔符拆分（D.2.4 关键，必须最先做）**：对**原始 query 字节**按 `&` 拆成参数段，每个参数段**按第一个 `=` 拆成 name 与 value**（后续 `=` 属于 value）。
     - `%26`、`%3D` **不是分隔符**，拆分时不得先解码——否则 `q=a%26b` 会被错误拆成两个参数。
     - 例：`a=b=c` → name=`a`，value=`b=c`（value 内的 `=` 后续重编码为 `%3D`）。
   - **name / value 分别独立解码**（各解码一次，UTF-8），不得先拼接再解码。
   - **解码再编码**：解码后按 **RFC 3986** 重新编码（仅保留 `A-Za-z0-9-._~`）。不做解码直接拼原始串会导致 `%2f` 与 `%2F` 被判为不同。
   - **`+` 的处理**：原始 query 中的 `+` **按 RFC 3986 视为字面加号**（不是表单编码的空格），解码后得到字符 `+`，再编码规范化输出为 **`%2B`**。**只有 `%20` 才代表空格**；两端**均不得**采用 `application/x-www-form-urlencoded` 的 `+`→空格语义。
   - **空格**：一律规范化为 **`%20`**，**禁止**输出 `+`。
   - **编码大小写统一为大写十六进制**（`%2F` 而非 `%2f`）。
   - **非法输入直接拒绝（不得容错）**：
     | 情形 | 处理 |
     |---|---|
     | 非法百分号编码（`%` 后不足 2 位十六进制、`%ZZ`、`%` 结尾） | **400 拒绝**，不做猜测或替换 |
     | 解码后**非法 UTF-8** 字节序列 | **400 拒绝**，不得用 U+FFFD 替换字符 |
     | **空参数名**（`=v`，name 长度为 0） | **400 拒绝**（参数名不得为空） |
     | 禁止容错替换 | 任何一侧"替换字符后继续签名"即缺陷——两端同规则、同拒绝 |
     | 非法编码出现在 path | 同样 400（path 虽不解码重编码，仍需校验百分号合法性） |
   - **排序规则（D.2.4 明确选定一种）：按解码后 name 的 UTF-8 字节序升序**；**同名多值按解码后 value 的 UTF-8 字节序升序**，**保留全部重复项**（不去重、不取首尾）。**两端必须使用同一字节序规则**（Java 用 `Arrays.compareUnsigned(name.getBytes(UTF_8), ...)`；Python 用 `sorted(items, key=lambda kv: kv[0].encode("utf-8"))`），**禁止**使用与 locale 相关的 `Collator`/`localeCompare`。
   - **空值参数**（`a=`）：规范化为 `a=`（保留等号，value 为空串）。
   - **无等号参数**（`a`，无 `=`）：规范化为 `a=`（视为空值），**不得丢弃**。
   - 拼接：`name1=value1&name2=value2...`，用 `&` 连接，**无尾随 `&`**；**空 query（无任何参数）与仅有 `?` 均规范化为"无 query"，输出 path 本身，不加 `?`**（两者签名相同，这是显式契约）。
4. **body**：对**原始字节**求 SHA-256（不先 JSON 解析重排，避免序列化差异）；空 body → `body_hash = SHA256("")`（固定值 `e3b0c442...`）。
5. **timestamp**：Unix **秒级整数、10 位、UTC**（非毫秒，非本地时区），字符串形式。
6. **user_id / nonce / key_id**：原样字符串，不做大小写转换（nonce 为 UUID 小写十六进制，两侧生成规则一致）。
7. **规范化串（D.2.3 术语统一）**：`UPPER(method)\npath_query\nbody_hash\nuser_id\ntimestamp\nnonce\nkey_id`，字段间 `\n` 分隔，**无尾随换行、无首部换行**。
   - **全文统一使用 `path_query` 一个术语**：签名串里只有 `path_query` 字段（它是"path + 可选 `?` + 规范化 query"的合成结果），**不得出现"一处写 path、一处写 path_query"的混用**；文档、代码常量名、测试向量命名均统一为 `PATH_QUERY`。
8. **一致性保障与测试向量（D.2.4 最终版，共 27 条，实际列出）**：Spring 与 FastAPI **共用同一份向量文件**（如 `spec/hmac-vectors.json`），CI 双侧对每条断言生成**逐字节相同的 `path_query`**（`sig` 只断言"两侧相同"，不断言具体值——**未实算的签名值不得写成预期值**）。基准 path 均为 `/ai/score`。
   | # | 原始请求 | 规范化后的 `path_query` | 结果 | 说明 / 拒绝原因 |
   |---|---|---|---|---|
   | 1 | `/ai/score`（无 query） | `/ai/score` | 接受 | 空 query 不加 `?` |
   | 2 | `/ai/score?`（仅 `?`） | `/ai/score` | 接受 | **与 #1 签名相同**（显式契约：仅有 `?` ≡ 无 query） |
   | 3 | `/ai/score?a=1&a=2&a=1` | `/ai/score?a=1&a=1&a=2` | 接受 | 重复参数全保留 + 同名按值升序 |
   | 4 | `/ai/score?b=&a=` | `/ai/score?a=&b=` | 接受 | 空值保留等号 |
   | 5 | `/ai/score?flag` | `/ai/score?flag=` | 接受 | 无等号补 `=` |
   | 6 | `/ai/score?q=a+b` | `/ai/score?q=a%2Bb` | 接受 | **原始 `+` → `%2B`（字面加号）** |
   | 7 | `/ai/score?q=a%20b` | `/ai/score?q=a%20b` | 接受 | 空格为 `%20`，不输出 `+` |
   | 8 | `/ai/score?q=%2f` | `/ai/score?q=%2F` | 接受 | 百分号编码大小写归一（大写） |
   | 9 | `/ai/score?q=%2B` | `/ai/score?q=%2B` | 接受 | `%2B` 解码为 `+` 再编码仍 `%2B`（幂等） |
   | 10 | `/ai/score?q=%zz` | — | **拒绝 400** | 非法百分号编码（非十六进制） |
   | 11 | `/ai/score?q=%`（`%` 结尾） | — | **拒绝 400** | 非法百分号编码（不足 2 位） |
   | 12 | `/ai/score?q=%E4%B8` | — | **拒绝 400** | 截断的 UTF-8 序列，禁止替换字符 |
   | 13 | `/ai/score?q=%E4%B8%AD%E6%96%87` | `/ai/score?q=%E4%B8%AD%E6%96%87` | 接受 | 中文 UTF-8 解码再编码 |
   | 14 | `/ai/score?q=a%26b` | `/ai/score?q=a%26b` | 接受 | **`%26` 不是分隔符**，值内保留 |
   | 15 | `/ai/score?q=a%3Db` | `/ai/score?q=a%3Db` | 接受 | **`%3D` 不是分隔符**，值内保留 |
   | 16 | `/ai/score?a=b=c` | `/ai/score?a=b%3Dc` | 接受 | **只按第一个 `=` 拆分**，value 内 `=` 重编码为 `%3D` |
   | 17 | `/ai/score?=v` | — | **拒绝 400** | **空参数名**（name 长度 0） |
   | 18 | `/ai/score?a=1&a=2&b=3` | `/ai/score?a=1&a=2&b=3` | 接受 | 基准顺序 |
   | 19 | `/ai/score?b=3&a=2&a=1` | `/ai/score?a=1&a=2&b=3` | 接受 | **参数顺序变化不影响签名**（与 #18 相同） |
   | 20 | `/ai/score?%61=1` | `/ai/score?a=1` | 接受 | 解码后参与排序（`%61`→`a`） |
   | 21 | `/ai/score?q=1&q=1` | `/ai/score?q=1&q=1` | 接受 | 重复同值**不去重** |
   | 22 | `/ai/score?%E4%B8%AD=1&a=2` | `/ai/score?a=2&%E4%B8%AD=1` | 接受 | **Unicode 参数名按 UTF-8 字节序**排序（`a`=0x61 < 中=0xE4B8AD） |
   | 23 | `/ai/score/a/` | `/ai/score/a/` | 接受 | 尾斜杠**不归一**（与 #24 不同签名） |
   | 24 | `/ai/score/a` | `/ai/score/a` | 接受 | 尾斜杠缺失保持原样 |
   | 25 | `/ai/%2Fscore` | `/ai/%2Fscore` | 接受 | **`%2F` 不解码为 `/`**（与 `/ai//score` 不同） |
   | 26 | `/ai/%E4%B8%AD%E6%96%87?v=1` | `/ai/%E4%B8%AD%E6%96%87?v=1` | 接受 | **非 ASCII path**：由客户端编码，服务端原样纳入、不重编码 |
   | 27 | `/ai/sc%zzre` | — | **拒绝 400** | **path 非法百分号编码** |

   **附加（非 path_query 向量，但同属签名契约）**：
   | # | 输入 | 期望 | 说明 |
   |---|---|---|---|
   | 28 | 空 body | `body_hash = SHA256("")`（`e3b0c442...`） | 空 body 固定值 |
   | 29 | 同一请求「直连 FastAPI」 vs 「经仅做 TLS 终止的代理」 | 两者 `path_query` 完全相同 | **代理不得解码/重写 path**；若代理改写 → 401 属预期 |

   **签名值声明**：上表只规定 `path_query` 的期望值；**`sig` 的具体十六进制值必须在实现期由两端实算并写入向量文件，本文不给出未经计算的签名值**。任何一侧改动规范化实现，必须同步更新向量文件——这是"两端签名一致"的可验证保证，而非口头约定。

**验签顺序（D.2.1 修正，必须先验签、后写 nonce）**：
1. 检查 `key_id` 是否存在于密钥表（否则 401）。
2. 检查 `timestamp` 是否在 **±5 分钟**窗口内（否则 401）。
3. 计算 `body_hash = SHA256(raw_body)`。
4. 按上述规范化规则构造签名串。
5. `expected = HMAC_SHA256(secret(key_id), 规范化串)`。
6. `hmac.compare_digest(expected, sig)` 恒定时间比较；**不等 → 401，且绝不写入 nonce**（无效签名不得消耗 nonce，否则攻击者可用伪造签名耗掉合法 nonce）。
7. **验签成功后**，原子 `INSERT INTO ai_request_nonces(nonce, user_id, created_at)`（nonce 有 UNIQUE 约束）。
8. 插入唯一冲突 → 判定重放 → **401 拒绝**。
9. 插入成功 → 执行请求。

**nonce 语义与失败处理（D.2.1 明确）**：
- nonce 在验签通过后即被消耗；**业务处理失败时 nonce 仍保持已消耗状态**（不回滚 nonce 插入，nonce 表独立事务）。
- 客户端重试同一业务操作必须**生成新 nonce**（新签名），但**业务幂等键保持不变**（`task_id`/`idempotency_key`）——nonce 防重放、幂等键防重复副作用，二者职责分离。
- 定时清理 `created_at` 超过 10 分钟（>5 分钟窗口）的 nonce。
- **代价说明**：FastAPI 访问轻量 nonce 表，不涉及业务数据【待决策：nonce 表归属 vs Spring 集中签发一次性令牌；多实例下本地缓存不可靠，故倾向 DB 表】。

**密钥轮换与比较**：
- `key_id` 头指明使用的密钥；服务端维护 `key_id → secret` 映射（配置/密钥管理），支持新旧密钥并存过渡；轮换时先加新 key、再废弃旧 key。
- 签名比较用 `hmac.compare_digest()`（Python 恒定时间比较）；禁止 `==` 字符串比较。
- **内部 TLS**：MVP 在 Docker 内网启用 TLS（自签证书或内网 CA），防止内网嗅探签名头/简历数据；HTTPS 全链路（Spring↔FastAPI 用 HTTPS，不得出现 HTTP 明文；与 tech-stack 总表一致）。

**userId 来源**：仍仅由 Spring Boot 从 TenantContext 填 `X-JobPilot-User-Id`，并纳入签名；FastAPI 校验签名通过后才采信；浏览器无法直连故无法伪造。

**数据最小化与幂等**：Spring 只传**经过统一准入筛选的** Claim 快照 + 任务参数——快照须同时满足：① Claim **已验证**（verified）；② Claim **未删除**；③ 所属 family **允许正常使用**（非身份待定、非关闭）。**不得**把未经筛选的完整 Claim 集合交给 FastAPI 再依赖模型自行判断。**身份核验专用流程的数据流独立于正常 Claim 快照**，其数据不得混入正常生成上下文。FastAPI 不访问业务 DB（除 nonce 表）、不跨用户缓存，且**不得**把调用方传入的 Claim 当作已通过验证的事实；幂等用 `task_id + user_id`。（说明：family 及其状态——含身份待定——是已确认的业务设计概念，其数据库承载**尚未进入 DDL 规格**，由后续修订批次引入；本条为业务规则表述，不表示相关字段已存在。）

**待决策（D.2 明确未决，不宣称已具备完整能力）**：
- nonce 表由 FastAPI 访问 vs Spring 集中签发方案的取舍；
- 密钥存储（env / Vault）与轮换周期；
- 内部 TLS 证书管理（自签 vs 内网 CA）。
- 在这些落地并测试前，**不宣称"已具备完整防重放能力"**——只有 timestamp+nonce 字段不算实现。

### 6.7 异步任务 / MCP / 定时任务身份（复审一 Q9/Q10，补充）
- **异步任务**：`ai_tasks.user_id` 在入队时由 TenantContext 写入；worker 执行时从任务行取 user_id 并从 DB 加载该用户数据快照；任务结果写回校验 `task.user_id`；禁止任务携带前端传入的 userId。待决策【测试验证】：构造"篡改任务 user_id"测试。
- **MCP（第三阶段）**：token 表绑定 user_id，每个 tool 调用传该 user_id（借鉴 JobSync McpAccessToken）；MVP 不实现，设计预留。
- **定时任务（第二阶段）**：owner 来自 `sync_tasks.user_id` DB 行，不从请求获取（借鉴 JobSync scheduler）；MVP 无定时任务。
- 身份传递统一原则：**任何后台执行的身份都来源于数据库行的 owner 字段，而非客户端或任务参数**。

### 6.8 三类安全措施状态标注（复审一要求，明确区分）
| 类别 | 内容 |
|---|---|
| **已设计**（本文档） | JWT→SecurityContext→TenantContext 链路；Controller 不收 userId；Service requireUser；Repository 注入 user_id；复合外键；文件 key 前缀；FastAPI 内部令牌+快照数据；任务 owner 来自 DB |
| **需开发实现** | 具体 Filter 代码、MyBatis 拦截器、复合外键 DDL、内部令牌签发/校验、签名 URL、DTO 拒绝 userId 反序列化 |
| **需测试验证** | 跨用户 ID 读写全部 404/403；Controller 签名静态扫描；Service 查询结构守卫；FastAPI 拒绝无令牌请求；任务篡改 user_id 被拒；越权下载返回 404 |

### 6.9 零 raw SQL 绕过
- 禁止字符串拼接 SQL；统一 MyBatis 参数化 / JPA；代码评审 + 静态扫描确保无拼接。

## 7. 异步任务身份与恢复（D.2 完整化）

### 7.1 ThreadLocal 不会跨线程传递（D.2 关键澄清）
- TenantContext 是 ThreadLocal，**@Async worker 是新线程，不会自动继承**主线程的 TenantContext/SecurityContext（线程池复用还会串号）。
- 因此禁止在 worker 里直接调用 `TenantContext.getUserId()`（会得到 null 或他人 id）。

### 7.2 worker 原子领取 + 租约 + fencing token（D.2.2 完整时序）
**问题背景**：仅有 `locked_by` 时，旧 worker 若因长阻塞（GC/网络超时）恢复执行，可能与新 worker 同时写业务表。**fencing token（`lease_generation`，单调递增）** 让"代次落后"的 worker 所有写入被拒。

```
【0】入队（主线程）
    Service 从 TenantContext 取 user_id → INSERT ai_tasks(user_id, task_type, idempotency_key, status='queued')

【1】领取（worker 侧，原子条件 UPDATE）
    UPDATE ai_tasks
       SET status='running', locked_by=:workerId,
           lease_until=NOW()+INTERVAL 60 SECOND,
           lease_generation=lease_generation+1,
           started_at=COALESCE(started_at, NOW()), next_retry_at=NULL
     WHERE id=:id AND status='queued'
       AND (next_retry_at IS NULL OR next_retry_at<=NOW());
    -- affected==0 → 已被别处领走 / 尚未到重试时间 → 直接跳过
    -- affected==1 → 回读本行 lease_generation 得到 :myGen（不可自行推算）

【2】建立身份（只信 DB 任务行）
    user_id = SELECT user_id FROM ai_tasks WHERE id=:id;   -- 不信 payload 里的 userId
    TenantContext.set(user_id)

【3】心跳续租（长任务，每 30s）
    UPDATE ai_tasks SET lease_until=NOW()+INTERVAL 60 SECOND
     WHERE id=:id AND status='running' AND locked_by=:workerId
       AND lease_generation=:myGen AND lease_until>NOW();
    -- affected==0 → 租约已易主/已过期/已完成 → 立即停止执行，进入【6】

【3b】AI 网络调用（在数据库事务之外执行）
    -- 调用 FastAPI 的耗时 HTTP 请求在此阶段完成，绝不持有 DB 事务
    -- 目的：避免长事务占锁、避免连接池耗尽、避免事务超时回滚已发出的外部请求

【4】业务写入（短事务，事务内先做**五条件** fencing 守卫）
    BEGIN;                                            -- 事务开始到 COMMIT 应是毫秒级
      SELECT 1 FROM ai_tasks
       WHERE id=:id
         AND status='running'                -- ① 仍处于运行态
         AND locked_by=:workerId              -- ② 仍是本 worker
         AND lease_generation=:myGen          -- ③ 代次未落后
         AND lease_until>NOW()                -- ④ 租约未过期
       FOR UPDATE;                            -- ⑤ 锁住任务行（行锁本身即第五重保证）
      -- 若无返回行（上述任一条件不满足）→ ROLLBACK，整个业务事务不产生任何写入
      ... 业务写入（claims / application_versions / generation_claim_refs）...
      -- 业务写入带幂等键：(user_id, idempotency_key) 或业务唯一键
    COMMIT;

【5】终态写回（条件含状态+Worker+代次+租约）
    UPDATE ai_tasks SET status=:final, result_json=:r, finished_at=NOW()
     WHERE id=:id AND status='running' AND locked_by=:workerId
       AND lease_generation=:myGen AND lease_until>NOW();
    -- affected==0 → 放弃写回（已易主/已回收），仅本地记日志

【5b】显式失败并重试（所有权校验 + 额度判定，D.2.3 / D.2.4）
    -- ① 额度已用尽（retry_count>=3）→ 直接终态，绝不重排
    UPDATE ai_tasks
       SET status='failed', error_code=:err, finished_at=NOW(),
           locked_by=NULL, lease_until=NULL
     WHERE id=:id AND status='running' AND locked_by=:workerId
       AND lease_generation=:myGen AND lease_until>NOW()
       AND retry_count >= 3;

    -- ② 未到上限（retry_count<3）→ 重排（0→1 / 1→2 / 2→3）
    UPDATE ai_tasks
       SET status='queued', retry_count=retry_count+1,
           next_retry_at=NOW()+INTERVAL :backoff SECOND,   -- 1s / 2s / 4s
           locked_by=NULL, lease_until=NULL, error_code=:err
     WHERE id=:id AND status='running' AND locked_by=:workerId
       AND lease_generation=:myGen AND lease_until>NOW()
       AND retry_count < 3;
    -- 两条 WHERE 以 retry_count 的 >=3 / <3 互斥 → **结构上不可能出现第 4 次失败重试**
    -- 两条都 affected==0 → 本 worker 已失去所有权（被回收/被新 worker 领取）
    --                  → 不得修改任务状态、不得写业务数据，仅本地记日志

【6】清理
    TenantContext.clear()   -- 必须，防线程池串号
```

- **旧 worker 恢复后的行为（D.2.2 / D.2.3）**：其 `:myGen` 已落后 → 【4】的五条件守卫查不到行 → ROLLBACK，**无法产生任何新的业务写入**；【5】终态写回与【5b】重试更新同样 affected==0。仅"已在旧租约内提交"的历史写入保留，由幂等键在重跑时跳过。
- **为什么不能只在终态校验**：若只在【5】校验，业务写入已在【4】提交，会留下"任务显示被新 worker 接管、但旧 worker 的业务数据已落库"的无主副作用。故守卫必须在业务事务内部。
- **为什么 AI 调用必须在事务外（D.2.3）**：AI 请求耗时 10–300 秒，若包在事务里会长时间持有 `ai_tasks` 行锁与连接，且 `lease_until` 可能在事务中途过期导致"事务还在跑但租约已失效"的判定歧义。因此**网络调用 → 拿到结果 → 再开短事务做代次校验+落库**。
- **workerId 唯一性**：`实例标识 + 进程启动 UUID`；每次重启必须变；正常停机主动释放（`UPDATE ... SET status='queued', locked_by=NULL, lease_until=NULL WHERE id=:id AND status='running' AND locked_by=:workerId AND lease_generation=:myGen`，retry_count 不递增）。
- 资源所有权检查：worker 处理的每个资源按 task.user_id 复核归属，不匹配则 fail + 审计。

**D.2.3 fencing 三场景测试（必须通过）**：
| # | 场景 | 期望结果 |
|---|---|---|
| A1 | A 领取 → 租约过期（尚未被回收器清扫）→ A 恢复执行 → 尝试业务写入 | 【4】守卫的 `lease_until>NOW()` 不满足 → 查不到行 → **ROLLBACK，无任何业务写入**；终态写回 affected==0 |
| A2 | A 领取 → 租约过期 → 回收器清空 owner 并置 queued → B 领取（代次+1）→ A 恢复执行 | 【4】守卫 `locked_by`/`lease_generation` 均不匹配 → **ROLLBACK**；【5b】若 A 尝试标记失败，affected==0，**不得覆盖 B 的任务状态** |
| A3 | A 显式失败 → 任务重新排队（locked_by=NULL, 代次不变）→ B 领取（代次+1）→ A 继续提交旧任务业务写入 | 【4】守卫代次不匹配 → **ROLLBACK**；A 无法再写入任何业务数据 |

### 7.3 服务重启、崩溃与租约回收（D.2.1 / D.2.2 / D.2.3 / D.2.4 语义定稿）
> **一句话原则**：**除"正常停机主动释放"外，任何 `running` 的异常结局都只有一条出口——租约过期后的统一回收流程**；`interrupted` 是**不可自动重试的终态**，与"重试耗尽"（`failed`）并列，二者都**不能再被领取**。

| # | 事件 | 处理 | retry_count |
|---|---|---|---|
| 1 | **Worker 正常停机主动释放**（优雅关闭/SIGTERM） | `UPDATE ... SET status='queued', locked_by=NULL, lease_until=NULL WHERE id=:id AND status='running' AND locked_by=:workerId AND lease_generation=:myGen` → 任务回到队列，等待被重新领取（**即使 `retry_count=3` 也可 queued**） | **不增加**（非失败，**不消耗失败重试预算**） |
| 2 | **Worker 崩溃 / 异常退出**（kill -9、OOM、宕机） | **不写任何状态**（进程已死）→ 行保持 `status='running'`、`lease_until` 指向过去 → **由事件 4 回收** | 不变 |
| 3 | **服务重启** | 启动时**不改任务状态**：① `queued` 任务照常等待领取（§7.2【1】）；② 扫描到 `running AND lease_until < NOW()` 的残留任务 → 交给事件 4 | 不变 |
| 4 | **租约过期回收（唯一回收入口）** | 定时扫描 `status='running' AND lease_until < NOW()`（按 `locked_by` 逐行，不做无条件批量）→ **`retry_count < 3`**：`status='queued', locked_by=NULL, lease_until=NULL, retry_count=retry_count+1, next_retry_at=NOW()+退避`；**`retry_count >= 3`**：`status='failed'`。**重新领取时代次 +1，旧 worker 的五条件守卫/终态写回/重试更新全部失效** | `<3` → **+1**；`>=3` → 不变（失败重试额度用尽） |
| 5 | **`interrupted`（主动中止终态）** | 直接置 `status='interrupted'`；产生者仅限：管理员终止、用户主动取消、运维强制中止。**永不自动重试，且不被任何领取条件选中** | 不变 |
| 6 | **用户取消 / 鉴权失败 / 跨用户越权等不可重试错误** | 直接置终态（用户取消置 `interrupted`，技术性错误置 `failed`）；**不得先置 queued 再等失败**（那会多消耗一次尝试） | 不变 |
| 7 | **任务超时** | FastAPI Provider timeout（120-300s）→ worker 走【5b】显式失败路径（带所有权条件，按四态判定） | 按 §7.4 四态 |
| 8 | **部分成功** | 批量任务单条失败记日志继续 → 整体 `completed_with_errors`（成功终态，不重试） | 不变 |
| 9 | **回收与新 worker 竞态** | 回收 UPDATE 与【1】领取 UPDATE 均带 `status` 条件，二者互斥；**回收器不得清空已被新 worker 领取的行**（其 WHERE 含 `lease_until<NOW()`，新领取后 `lease_until` 已刷新为未来） | — |

**终态不可复活（D.2.4，防绕过重试上限）**：
- 终态集合 = `{completed, completed_with_errors, failed, interrupted}`，**全部不可被领取**（领取只取 `status='queued'`）。
- **不允许从终态 UPDATE 回 `queued`**；需重跑时由用户显式"重新提交"**新建任务行**（新 `idempotency_key`），旧行保留作审计——因此旧行的 `retry_count` 上限无法被绕过。**注：正常停机主动释放是 `running → queued`（非终态出发），不属于终态复活，不受此限。**
- `interrupted` 与 `failed` 的区别仅在**原因**（主动中止 vs 重试耗尽/不可重试错误），**行为一致：都不自动重试**。

### 7.4 重试上限、退避、幂等（D.2.2 / D.2.3 / D.2.4 定义统一，含终验澄清）
- **两个必须区分的计数概念（D.2.4 终验）**：
  | 概念 | 定义 | 上限 |
  |---|---|---|
  | **执行 / 领取次数** | 任务被 Worker 实际领取（`queued→running`）的次数；正常停机释放后重排、回收后重领都会 +1 | **无固定上限**（可能 > 4，受停机/回收次数影响） |
  | **retry_count** | **失败驱动**的重试次数，仅由「可重试失败」与「租约过期回收」递增 | **最大 3** |
- **上限的正确表述（替代原"总尝试次数上限=4"）**：
  > **最大失败重试次数 = 3**：首次执行失败后最多进行 **三次失败重试**。**正常停机恢复不计入失败重试次数**，因此**不承诺"总 Worker 领取次数最多四次"**。
- **四态判定（唯一规则，仅作用于"可重试失败"与"租约过期回收"两类事件）**：
  | 进入时 retry_count | 本次失败性质 | 失败后 |
  |---|---|---|
  | 0 | 首次执行失败（或首次执行期间租约过期） | `retry_count=1`, queued, `+1s` |
  | 1 | 第 1 次失败重试后仍失败 | `retry_count=2`, queued, `+2s` |
  | 2 | 第 2 次失败重试后仍失败 | `retry_count=3`, queued, `+4s` |
  | 3 | 第 3 次失败重试后仍失败（额度用尽） | **`failed`，不排队** |
- **退避落地（不用 sleep 占线程）**：失败时走【5b】的两条互斥 UPDATE（`retry_count>=3`→failed；`retry_count<3`→queued+`next_retry_at`）；领取条件含 `next_retry_at<=NOW()`，天然形成 1s / 2s / 4s 退避。
- **所有可重试路径共用同一上限**：worker 显式失败、租约过期回收（含崩溃/宕机/重启残留）——**全部按上表判定，任何路径都不得产生第 4 次失败重试**。
- **不进入失败重试判定的路径**（`retry_count` 不变）：
  - **正常停机主动释放 → `queued`**（非终态，**不消耗失败重试预算**；即使 `retry_count=3` 也可 queued，因为它不是"再排一次失败重试"）；
  - `interrupted`、用户取消、鉴权失败、跨用户越权、`completed_with_errors`（均为终态或成功终态）。
- **`retry_count=3` 的准确含义**：禁止的是"**再排一次失败重试**"，不是"禁止任何 queued"。正常停机恢复的 queued 不受此限制；只有"可重试失败/租约过期"在 `retry_count=3` 时必须直接 `failed`。
- **`interrupted` 不占重试额度、但也不参与重试**：它是主动中止的**终态**，与 `failed`（重试耗尽）语义分开；**两者都不会被重新排队**，故不存在"用 interrupted 绕过上限"的路径。
- **所有权丢失时不得重排队（D.2.3）**：`affected==0` 说明任务已被回收或被新 worker 领取，此时若强行 `UPDATE ... SET status='queued'`（不带条件）会把别人正在执行的任务打回队列，造成重复执行——**必须依赖上述 WHERE 条件在 DB 层阻断**。
- **业务写入幂等**：以 `(task.user_id, idempotency_key)` 或业务唯一键约束保证；重复执行（回收重跑）不产生重复行；业务提交走【4】的五条件守卫。
- 不自动重试：用户取消、鉴权失败、跨用户越权 → 直接终态（不进入 retry_count 判定）。

### 7.5 MVP 方案评估（D.2 结论）
- **@Async + ai_tasks 表足够**：MVP 单机、任务量小、无高吞吐；Spring @Async + DB 任务表 + 定时补偿满足需求。
- 不引入 Redis/MQ（用户既定原则）：未发现@Async+DB 不可解决的 MVP 问题；若第二阶段出现多实例抢任务/高并发/延迟队列需求，再评估 Redis（届时用分布式锁 + 任务队列）。
- AI 调用超时/重试由 FastAPI Provider 层负责（JSON 一次重试，参考 Dossier BaseProvider），Java 侧管任务级重试与状态。

### 7.6 成本记账（D.2 补充，明确推迟）
- FastAPI 每次调用返回 token 用量（prompt/completion）；**MVP 把 token 用量写入已有 `ai_tasks.result_json`（不新建 ai_call_logs 表，避免 MVP 表膨胀）**。
- **费用换算、成本报表、预算告警推迟第二阶段**：届时可建 ai_call_logs 表（user_id/task_id/model/tokens/cost/created_at）并接入计费。
- 对应：tech-stack 中"成本记账"在 MVP 仅为 token 记录，非完整成本系统。

## 8. 架构决策的可追溯性

| 设计点 | 来源项目与证据 |
|---|---|
| 强审批+哈希失效 | OpenApply 01 report §7（confirmation code / voidFill / updateStatus 禁自设 approved） |
| Claims 结构化+必引 | jobagent 03 report §3/§5（Claim 模型、TBullet.claim_ids min_length=1） |
| Verifier 双层 | jobagent 03 §5 + career-ops 04 §7（assertFacts block 硬门） |
| 评分程序聚合 | ai-job-search 02 §4（rank_state.py Fraction，已纠正归因） |
| 状态机+账本+快照守卫 | career-ops 04 §4（states.yml/status-log/SHA256 expect） |
| 多租户隔离 | JobSync 07 §7（User 外键/复合查询/结构守卫/MCP owner） |
| 输入净化 | ai-job-search 02 §7（posting_guard 确定性移除隐藏内容） |
| 不做自动发送 | 用户总原则 + career-ops 不代投 + 对 BossHunter/jobagent 自动提交的规避 |

（本文件为设计，不含任何项目代码复制）

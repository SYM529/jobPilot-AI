# 阶段 D：JobPilot AI MVP 与版本路线图

调研日期：2026-11-23
证据来源：phase-d 全部前序报告 + 七份项目报告

---

## 0. MVP 控制复杂度的依据

调研显示失败模式：
- jobagent（03）：功能齐全但**无测试/CI**——质量失控。
- BossHunter（05）：143 py 文件 + CDP 自动化 + 字体反混淆 + 自动发送——过度工程 + 合规风险 + CI 不跑测试。
- JobSync（07）：5 AI Provider + Nivo + Tiptap + 自研 OTel + MCP——依赖过重，MVP 不需要。
- Dossier（06）：21 字体家族 + 自研 OTLP + 65 migrations——工程重。
- career-ops（04）：1022 测试值得学，但 100+ 扁平脚本不适合新项目。

**结论**：MVP 只做"产生用户价值的最小闭环"——从简历到可审核的定制简历/招呼语，**不做自动执行、不做多 Provider、不做 Agent 编排、不做 Redis/MQ**。

## 1. MVP（第一阶段）必须实现

| # | 功能 | 范围 | 对应模块/表 |
|---|---|---|---|
| 1 | 用户注册登录 | 邮箱+密码（JWT），单租户内的多用户 | users, Spring Security |
| 2 | 简历上传解析 | PDF/DOCX/TXT，原件保留+版本 | resumes, resume_versions, AI T1 |
| 3 | Claims Bank | 解析后逐条确认，evidence+版本+状态 | claims, claim_evidence, AI T2 |
| 4 | 岗位手动导入 | JD 文本粘贴/文件上传，标准化+去重+raw 保留 | jobs, job_field_provenance（**不建 job_sources，来源存 jobs.source_platform/source_url**） |
| 5 | 岗位匹配 | LLM 维度分 + Java 程序加权 + reasons/gaps | job_matches, AI T3 |
| 6 | AI 简历定制 | 基于 verified claims，强制 claim 引用 | applications, application_versions, AI T4 |
| 7 | Verifier | 程序核验 + 独立 LLM 语义审查 + 三态输出 | #4 Verifier 编排, AI T6 |
| 8 | 招呼语生成 | 基于 claims+job，事实核验 | application_versions, AI T5 |
| 9 | HR 回复建议 | 消息作不可信输入，生成建议（不自动发）；**单条消息存 application_versions(kind=reply)，不依赖 conversations/chat_messages** | application_versions, AI T5 |
| 10 | 人工审核 | drafted→reviewed→approved，哈希绑定失效 | approvals, #9 |
| 11 | 投递记录 | 用户自行投递后回填，状态+去重 | applications |
| 12 | 操作审计 | 关键操作 action_log | action_logs |
| 13 | 基础异步任务 | ai_tasks 表 + @Async，失败重试 | ai_tasks |

**MVP 明确不做**：自动采集/同步、自动投递/发消息、多 AI Provider 切换、LangGraph/Agent 编排、Redis、消息队列、复杂统计、面试深度管理、团队协作、计费。

## 2. 第二阶段

| 功能 | 说明 | 依据 |
|---|---|---|
| 经授权的平台适配器 | 只读公开 ATS API（GH/Lever/Ashby），能力注册表默认仅 collect | BossHunter 能力注册表（去自动化）、JobSync 三平台 |
| 岗位自动同步 | sync_tasks + 游标 + 幂等 + 部分成功 + stale 回收 | JobSync 可靠性机制 |
| Redis 引入 | 多实例分布式锁/限流/缓存（此时才有必要） | 阶段 D 技术栈决策 |
| 多 AI Provider | Provider 接口已有，接入 2-3 家 | Dossier BaseProvider / JobSync provider-registry |
| 异步任务增强 | 更完善的状态机、失败补偿、任务优先级 | — |
| 面试管理完整版 | 面试轮次、日历、跟进、offer 跟踪 | career-ops followup-cadence |
| 统计分析 | 投递漏斗、回复率、匹配校准 | JobSync Nivo（按需简化） |
| 岗位同步冲突提示 UI | **表与规则 MVP 已建**（jobs + job_field_provenance，手动导入即写首次 provenance）；第二阶段补"平台新值与用户修改冲突"的对比提示与裁决界面 | phase-d-job-pipeline §4 |

## 3. 第三阶段

| 功能 | 说明 |
|---|---|
| Agent 编排 | 多 Agent 动态路由（评估 LangGraph，不预设） |
| 高级自动化（需明确授权） | 仅在用户明确授权且合规评估通过后，评估只读以外的能力；**默认仍不做自动发送** |
| 团队协作/企业 | 多用户组织、角色权限、共享人才库 |
| 商业化计费 | 订阅、配额、支付 |
| MCP / Agent Tool | 参考 JobSync/Dossier 的 MCP 工具与审批门 |
| 高级事实图谱 | Claims 关系图、冲突推理 |

## 4. 开发顺序建议（MVP 内部，D.2.3 按外键依赖重排建表顺序）

> **环境前置条件（D.2.4）**：**MySQL >= 8.0.16**（CHECK 约束生效的最低版本，本设计多处依赖 CHECK；Docker 建议 `mysql:8.0.36`）。Sprint 1 需先落地"启动时 `SELECT VERSION()` 断言 ≥ 8.0.16，否则快速失败"，否则后续 CHECK 相关约束会静默失效。

```
Sprint 1 基础：users → user_profiles / job_preferences（依赖 users）
        + Security + TenantContext + JWT→principal→ctx 链路 + DTO 拒 userId
        + 数据库隔离骨架 + 多租户越权测试 + 前端脚手架
        + ai_request_nonces（独立表，无业务父表）+ FastAPI 内部令牌鉴权（HMAC）

Sprint 2 简历与事实：resumes（依赖 users S1）
        → resume_versions（依赖 resumes 本 Sprint）
        → action_logs（**基础表提前到本 Sprint：claim_evidence.confirmation_log_id 依赖它**）
        → claims（依赖 users）
        → claim_evidence（依赖 claims + resume_versions + action_logs，三者均已就位）
        + AI T1/T2 + 用户确认队列 UI
        （**本 Sprint 不建 generation_claim_refs**：其父表 application_versions / applications 在 S4）

Sprint 3 岗位与匹配：jobs（依赖 users）
        → job_field_provenance（依赖 jobs 本 Sprint）
        → job_matches（依赖 jobs + claims/resume_versions S2）
        + 手动导入 + AI T3 + Java 程序加权
        （**不建 job_sources**：B 阶段表）

Sprint 4 生成与核验：applications（依赖 jobs S3 + resume_versions S2）
        → application_versions（依赖 applications 本 Sprint，父先于子）
        → generation_claim_refs（依赖 application_versions 本 Sprint + claims/claim_evidence S2）
        + AI T4/T5 + bullet 强制 claim_ids + Verifier(程序+AI T6)
        + 5 类核验案例测试 + 无 Evidence 的 claim 拒引用测试

Sprint 5 审核与闭环：approvals（依赖 applications/application_versions S4 + action_logs S2 + users S1）
        → ai_tasks（独立表，依赖 users）
        + 复用 S2 的 action_logs 做审计增强（approval 全流转 / 投递记录 / completion_source）
        （**applications 已在 S4 建，本 Sprint 只补审批与投递闭环逻辑，不重复建表**）

Sprint 6 加固：跨用户越权 + 审核失效 + 审批并发（refine vs consume 双线程）测试
        + FastAPI 无令牌/重放拒绝 + 签名规范化测试向量双侧对齐
        + 异步 fencing/回收测试 + CI 全测试 + Docker/Nginx
```

### 4.1 建表顺序与外键依赖核对（D.2.3）

| 表 | 创建 Sprint | 依赖的父表 | 父表创建 Sprint | 顺序满足 |
|---|---|---|---|---|
| users | S1 | — | — | ✅ |
| user_profiles | S1 | users | S1 | ✅ |
| job_preferences | S1 | users | S1 | ✅ |
| ai_request_nonces | S1 | —（无业务父表） | — | ✅ |
| resumes | S2 | users | S1 | ✅ |
| resume_versions | S2 | resumes | S2（同 Sprint，父先建） | ✅ |
| action_logs | **S2** | users | S1 | ✅（D.2.3 提前） |
| claims | S2 | users、claims(自引用) | S1 / S2 | ✅ |
| claim_evidence | S2 | claims、resume_versions、action_logs | S2 / S2 / **S2** | ✅（D.2.3 修复：action_logs 已提前） |
| jobs | S3 | users | S1 | ✅ |
| job_field_provenance | S3 | jobs | S3（同 Sprint） | ✅ |
| job_matches | S3 | jobs、claims、resume_versions | S3 / S2 / S2 | ✅ |
| applications | **S4** | jobs、resume_versions | S3 / S2 | ✅（D.2.3 前移） |
| application_versions | S4 | applications | S4（同 Sprint，父先建） | ✅ |
| generation_claim_refs | **S4** | application_versions、claims、claim_evidence | S4 / S2 / S2 | ✅（D.2.3 从 S2 后移） |
| approvals | S5 | applications、application_versions、action_logs、users | S4 / S4 / S2 / S1 | ✅ |
| ai_tasks | S5 | users | S1 | ✅ |

**结论**：17 张表全部满足"父表在同一 Sprint 更早位置或更早 Sprint 创建"，无跨 Sprint 的悬空外键。

**数据库映射（D.2.3 校准，与 phase-d-database-design §4 完全一致）**：
- MVP 建表 **17 张**（A 清单）：users, user_profiles, job_preferences, resumes, resume_versions, claims, claim_evidence, generation_claim_refs, jobs, job_field_provenance, job_matches, applications, application_versions, approvals, action_logs, ai_tasks, ai_request_nonces。
- **不建**（B 阶段 7 张）：conversations, chat_messages, companies, job_sources, job_description_history, sync_tasks, interviews。
- 功能表"岗位手动导入"用 `jobs.source_platform/source_url` + `raw_payload` 承载来源，**不依赖 job_sources**；"HR 回复建议"用 `application_versions(kind=reply)` 承载单条消息，**不依赖 conversations/chat_messages**。

## 5. 每个阶段的验收要点
- S1：A 用户不能访问 B 用户任何资源（403/404）；无 raw SQL；Controller 签名无 userId；FastAPI 拒绝无内部令牌请求；重放请求（同 nonce 二次）被 401；Spring/FastAPI 同组签名向量全部一致。
- S2：**Flyway 迁移按 users→resumes→resume_versions→action_logs→claims→claim_evidence 顺序执行且无 1822 错误**；AI 提取的 claim 默认 needs_review；每条 claim 有 ≥1 evidence（含 page/paragraph/char 四要素定位 + version 锚点）；confidence 不置 verified；`claim_evidence` 三条复合外键（claim / resume_version / confirmation_log）全部建成。
- S3：匹配输出 reasons/gaps；硬 gate FAIL 被排除；评分可复现（同输入同权重）；字段级 provenance 可查来源；同岗位同字段 `is_current=true` 唯一（生成列唯一索引生效）。
- S4：**applications → application_versions → generation_claim_refs 建表顺序正确，外键一次建成**；生成内容每条引用 claim_id；无引用标 unverified；**无 Evidence 的 claim 被拒引用**；Verifier 三态正确；5 类案例（参与→主导等）测试通过；追溯链贯通到原文位置。
- S5：**approvals 依赖的 applications/application_versions/action_logs 均已在更早阶段建好**；内容修改后旧 approval 失效（voided）；审批单次使用（第二次消费 409）；approved ≠ completed；completion_source=user_reported；幂等防重复审核；**refine 与 consume 双线程并发只有一方成功**。
- S6：CI 每次 PR 跑完整单测+集成；越权/权限守卫/审核失效/FastAPI 鉴权测试在列；**租约过期回收后旧 worker 业务写入被拒（fencing token 三场景测试）**。

## 6. 为何这些功能推迟（避免过度设计）
| 推迟项 | 理由 |
|---|---|
| Redis/MQ | MVP 单实例低并发，DB 唯一约束+@Async 足够；JobSync/career-ops 均从 DB 锁起步 |
| LangGraph | AI 流程是固定管线，显式函数编排足够（ai-job-search 证明） |
| 多 Provider | MVP 固定一个，接口预留即可（Dossier 5  provider 是演化结果非起点） |
| 自动同步/适配器 | 用户原则要求"经授权"，MVP 无授权 |
| Agent 编排/独立 Agent 服务 | 第三阶段需求，MVP 用角色化函数 |
| 复杂统计/OTel | 用 Spring Boot Actuator/Micrometer 起步，不自建（Dossier 自研 OTel 的复杂度不学） |

（路线图与所有前序报告一致，可追溯）

# 阶段 D：Claims Bank 与 Verifier 设计（JobPilot 核心差异化）

调研日期：2026-11-23
证据来源：project-03-jobagent（Claim 结构）、project-01-openapply（truth guard）、project-04-career-ops（程序硬门/溯源桶）、project-06-dossier（unverified 透明、Fact 反面教材）、project-02-ai-job-search（信任边界）

---

## 1. 设计目标

建立"事实即一等公民"的能力：AI 生成内容的每一句话必须能追溯到用户真实经历的结构化事实；核验结果可解释、可复核、不可被 AI 自证。

**借鉴来源对照**：
| 能力 | 项目 | 证据 |
|---|---|---|
| Claim 结构 id/kind/role_id/text/source | jobagent | 03 报告 §3 claims.py:28-35 |
| 数字只来自 resume claim | jobagent | 03 §4 _only_names() + deterministic 数字校验 |
| 生成时 claim_ids 必填 | jobagent | 03 §5 TBullet.claim_ids Field(min_length=1) |
| 生成前 block 硬门 | career-ops | 04 §7 assertFacts → 阻止出 PDF |
| unverified 透明提示 | Dossier | 06 §6 CheckThis UI + MCP check_these |
| 信任边界（不可信输入） | ai-job-search | 02 §7 posting_guard |
| **反面教材** | Dossier Fact | 06 §6 自由文本便签，无 evidence/kind/版本 |

## 2. Claims Bank 设计

### 2.1 Claim 数据模型（D.2 修订，字段以 database-design §2.6 为唯一真相源）
> D.2 说明：原 §2.1 曾残留 `source_document_id`/`source_location`/`evidence_text` 等**已废弃字段**（这些属于 claim_evidence 或 resume_version），本表已删除。**字段定义以 database-design.md §2.6/§2.7 为准，本节只做语义解释，不重复列字段**。

**claims 表字段语义**（与 database-design 一致）：
| 字段 | 语义 |
|---|---|
| **claim_family_id (业务ID)** | **同一个逻辑事实跨所有版本共享的稳定身份**（D.2.4）；替换链/证据替代链的归属域；UQ(user_id, claim_id, claim_family_id) |
| claim_id (业务ID) | **单个 Claim 版本**的身份，UQ(user_id, claim_id)，生成引用用此业务 ID |
| **version_no** | 该 family 内的版本序号（从 1 递增），UQ(user_id, claim_family_id, version_no) |
| user_id | 归属，所有事实强制关联用户 |
| claim_type | skill/experience/education/project/achievement/certification |
| claim_text | **结构化事实内容**（非原文逐字，原文在 evidence） |
| claim_text_hash | 内容哈希，用于版本与去重 |
| source_type | resume_parsed / user_provided / ai_extracted |
| verification_status | verified / needs_review / rejected |
| confidence | AI 对**提取结果**的置信度(0-1)，**非真实性证明** |
| supersedes_id | 指向**同 family 上一版**的 claims.id（复合外键含 claim_family_id），首版 NULL |

**三级身份模型（D.2.4 问题1，解决"版本 vs 证据替代"的冲突）**：
```
逻辑事实 "熟悉 Java"
  claim_family_id = cf_a1b2   ← 永不改变（跨版本稳定）
    ├─ V1: claim_id=c_a1b2_v1, version_no=1, supersedes_id=NULL
    │    └─ evidence e1 (claim_family_id=cf_a1b2, claim_id=c_a1b2_v1)
    └─ V2: claim_id=c_a1b2_v2, version_no=2, supersedes_id=V1.id
         └─ evidence e2 (claim_family_id=cf_a1b2, claim_id=c_a1b2_v2)
替代关系：e1.superseded_by_evidence_id = e2.evidence_id   ✅ 合法（同 family，跨版本）
```
- **为什么必须有 family**：Claim 修改会生成**新 claim_id**；若替代链以 `claim_id` 为归属域，V1 证据指向 V2 证据会触发外键失败。
- **DB 层保证（非应用层判断）**：`claim_evidence(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)` 保证证据的 family 与所属版本一致；`(user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)` 保证替代目标同 family。

**已删除字段（不得再用于 claims 表）**：`source_document_id`、`source_location`、`evidence_text` —— 分别由 claim_evidence.resume_version_id、claim_evidence.locator、claim_evidence.evidence_text 承载。**`version` 字段已更名为 `version_no`**，不再使用旧名。

### 2.1b Evidence 三种来源（D.2 / D.2.1 修订）
用户要求"不能强制每条 Evidence 都有 resume_version_id"，按来源分三类：

| evidence_type | 说明 | resume_version_id | 定位/溯源字段 |
|---|---|---|---|
| `resume_excerpt` | 简历原文摘录 | **必填**（FK resume_version） | locator{page,paragraph,char_start,char_end} + file_sha256 |
| `user_statement` | 用户主动陈述（无原始文档） | **可空** | **evidence_text 存用户陈述原文**；statement_source(ENUM onboarding/manual_edit/**review_queue**)；stated_at；**confirmation_log_id→action_logs.id** |
| `supporting_doc` | 其他证明材料（证书/项目文档/推荐信） | 可空 | doc_key(对象存储) + doc_sha256 + doc_page |

**D.2.1 关键澄清（用户问题6）**：
1. **用户自述原文存哪**：存 `claim_evidence.evidence_text`（与简历摘录同一个字段，语义为"用户陈述原文"）；**不另建对话表**。
2. **确认动作关联 action_logs（D.2.2 补同用户约束）**：用户在"事实确认队列"确认/修改/拒绝自述 → 写 action_log（action=claim_confirm/claim_modify/claim_reject，entity=claim）；**`confirmation_log_id` 直接存 action_logs.id**。**同用户约束**：`claim_evidence` 用复合外键 **`(user_id, confirmation_log_id) → action_logs(user_id, id)`**，前提 action_logs 有 `UNIQUE(user_id, id)`（D.2.2 已补），杜绝"证据引用他人确认记录"。
3. **修正与 MVP 冲突**：原 `statement_source` 含 `confirmation_chat`，但 MVP 不建 conversations/chat_messages → **改为 `review_queue`**（事实确认队列）与 `onboarding`/`manual_edit`；不再引用不存在的对话表。
4. **修改/撤回保留旧 Evidence（D.2.2 / D.2.3 / D.2.4 修正，不得静默覆盖）**：用户修改自述 → **不 UPDATE 原 evidence_text**，而是**新 claim 版本**（新 claim_id、version_no+1、**同 claim_family_id**、supersedes_id 指向旧版）+ **新 evidence 行**，旧 evidence 行置 `superseded_by_evidence_id` 指向新证据（原正文/定位/确认记录全部原样保留，供已生成内容反向追溯"当时引用的是哪一版陈述"）；用户撤回 → claim verification_status=rejected + 该 evidence 置失效标记，历史保留可审计。
   - **数据库约束（D.2.4 定稿，替代 D.2.3 的 claim_id 域方案）**：
     - 父键 `UNIQUE(user_id, claim_family_id, evidence_id)`；
     - 外键 **`(user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)`** —— 保证替代目标**同用户、同逻辑事实（family）、真实存在**，并**允许跨 Claim 版本**；
     - `superseded_by_evidence_id` 可 NULL；`CHECK (... IS NULL OR superseded_by_evidence_id <> evidence_id)` **禁止自指**；
     - **环形替代链由应用层遍历拒绝**（DB 无法跨行表达）；已 superseded 的 Evidence 不可"原地复活"。
   - **为什么不用 claim_id 域（D.2.4 问题1）**：Claim 修改产生新 `claim_id`，若替代链锁在 `claim_id` 内，"V1 证据 → V2 证据"必然外键失败；改为 `claim_family_id` 域后，同 family 跨版本合法，跨 family / 跨用户仍被 DB 拒绝。
5. **confirmation_log_id 可空条件（D.2.2 明确）**：`resume_excerpt` 必须 NULL（原文无需确认动作）；`user_statement` 必须非 NULL（未确认的自述只进 review_queue 暂存，不建正式 Evidence）；`supporting_doc` 可空。
6. **user_statement 创建时序（D.2.3 问题6，必须严格按序，不得提前建证据）**：
   ```
   ① 提交陈述 → INSERT claims(verification_status='needs_review', source_type='user_provided')
                —— 处于 review_queue 逻辑队列（非独立表），**此刻无任何 claim_evidence 行**
   ② 用户确认 → BEGIN
                  a. INSERT action_logs(action='claim_confirm')      ← 先，供外键引用
                  b. INSERT claim_evidence(evidence_type='user_statement',
                       evidence_text=<陈述原文>, confirmation_log_id=<a.id>,
                       resume_version_id=NULL, statement_source='review_queue')
                  c. UPDATE claims SET verification_status='verified'
                       WHERE id=:cid AND verification_status='needs_review'  ← 条件更新防重复确认
                COMMIT   ← a/b/c 同一数据库事务
   ③ COMMIT 后该 Claim 才可被生成引用
   ```
   - **未确认的自述绝不创建正式 claim_evidence 行**，也不允许进入 verified 生成链（生成侧只取 `verification_status='verified'`，而未确认者恒为 needs_review）。
   - **顺序原因**：`claim_evidence.confirmation_log_id` 外键指向 `action_logs`，故 action_log 必须先插入；`claim_evidence` 的复合外键依赖 `claims`，故 claim 已存在。
   - **拒绝路径**：INSERT action_log(action='claim_reject') + claim 置 rejected，**永不创建 evidence**。
7. **evidence_id 可空规则统一（用户问题6）**：
   - 已创建 `user_statement` Evidence 的 Claim → 生成内容**应正常引用该 evidence_id**（追溯链完整）。
   - 无任何 Evidence 的 Claim → **不得绕过核验进入 verified 生成链**：只有带 ≥1 Evidence（任一类型，且未被 superseded）且 verification_status=verified 的 Claim 才能被生成引用；无 Evidence 的 Claim 停留在 needs_review，不能用于生成。**此规则由 Verifier 程序化检查（不依赖提示词）**。
- CHECK 约束：resume_excerpt 必须有 resume_version_id + locator；user_statement 必须 resume_version_id IS NULL + statement_source 非空 + evidence_text 非空；supporting_doc 必须 doc_key 非空。
- 三种证据都进入同一追溯链（§2c），Verifier 均可检查。

### 2.2 事实分级与可信度
- **verified**：用户提供且本人确认，或 AI 提取后用户逐条确认。
- **needs_review**：AI 从简历/文档提取，或语义推断——**不得用于正常事实生成**；**不存在"标注 unverified 后即可使用"的例外**。
- **rejected**：用户拒绝，软删除，不再参与生成。
- 重点事实（数字、日期、雇主、职位、项目成果）**必须有关联的 claim_evidence**（含 evidence_text + locator；用户自述用 user_statement 类型，见 §2.1b）。

### 2.3 防止模型创造新事实
1. 生成 Prompt **只注入已验证（verified）且允许正常事实消费的 Claim**。`needs_review` 的 Claim 与**所属 family 处于身份待定（pending_identity）**的 Claim **一律排除**——**不得**通过显式标注、调用参数、人工标签或调用方声明绕过；**身份核验专用流程不是正常生成流程**，其数据不得混入生成上下文。
2. 生成输出强制 `claim_refs[]`，每条 bullet/summary 至少引用 1 个 claim_id（jobagent 思想）。
3. Verifier 程序层校验 claim_id 存在性 + 属于当前 user（跨用户引用直接 failed）。
4. 无引用的生成句标 `unverified` 并进入 needs_review，不直接进入 approved。

### 2.4 与简历解析的结合
```
上传简历 → AI T1 解析结构化 → AI T2 提取 Claim 候选
 → 每个候选创建 claim + claim_evidence（resume_excerpt 类型：resume_version_id + evidence_text + locator 四要素）
 → 前端"事实确认队列"逐条展示给用户（用户确认/修改/拒绝）
 → 确认后 verification_status=verified，方可用于生成
```
关键：解析结果**不自动成为可信事实**（对照 Dossier：LLM 提取后 checkedProfile 校验但仍需用户接受事务；对照 jobagent：Librarian 生成 YAML 后需人工 review）。

### 2.5 事实版本与冲突
- 事实修改：新建 version，旧版 supersedes_id 指向新版（不覆盖历史）。
- 冲突检测：同 user 同 claim_type 下文本语义冲突（如"3年经验"vs"5年经验"）→ 标 needs_review + 提示用户裁决，不自动选择。
- 过期事实：加 valid_until / 用户定期复核提醒（第二阶段）。

## 2b. Claim / Evidence / Confidence / Status 概念澄清（D.1 复审二）
| 概念 | 字段 | 含义 | 严禁混淆 |
|---|---|---|---|
| claim_text | claims.claim_text | 结构化后的事实内容 | ≠ 原文逐字摘录 |
| evidence_text | claim_evidence.evidence_text | 原始证据片段（逐字） | ≠ 模型改写/归纳 |
| confidence | claims.confidence | 模型对**提取结果**的置信度(0-1) | **≠ 真实性证明**，不得据此置 verified |
| verification_status | claims.verification_status | 用户/系统核验状态 | 只有用户可置 verified；AI 默认 needs_review |
| version | claims.version + supersedes_id | 事实版本链 | ≠ 覆盖历史 |

**Claim 与 Evidence 关系（复审二 Q1-Q5）**：
- **一对多**：一个 Claim 可引用多个 Evidence（同一技能出现在简历多个位置/多份简历版本，每个位置一个 Evidence）；一个 Evidence 只归属一个 Claim。
- Evidence 绑定 **resume_version_id**（原始简历版本），而非仅 resume；保存 evidence_text + locator{page, paragraph, char_start, char_end} 四要素 + file_sha256。
- 原始简历软删后：resume_version 与 evidence 保留（追溯依据）；仅当用户彻底注销时按合规流程级联清除【待决策：保留期限与法律要求】。
- Claim 修改：新建 version，旧版由新版 supersedes_id 指向，不覆盖；用户确认/修改/拒绝分别写 action_log（before/after + actor）。

## 2c. 完整追溯链（D.1 复审三，D.2 修订引用语义）
```
生成内容(application_version.kind=resume/greeting/reply)
  → generation_claim_refs(bullet_index, claim_id[业务ID], evidence_id[业务ID])
    → claims(claim_id 业务ID[具体版本], claim_family_id[逻辑事实], user_id, claim_text, verification_status, version_no)
      → claim_evidence(evidence_id 业务ID, claim_id, evidence_type)
        ├─ resume_excerpt      → resume_versions(user_id,id) → resumes.original_file_key + locator 定位原文
        ├─ user_statement      → confirmation_log_id → action_logs(user_id,id)（用户确认审计）+ stated_at
        └─ supporting_doc      → doc_key + doc_page
```
每条生成内容通过 `generation_claim_refs` 持久化链路，可正向（内容→证据）与反向（证据→哪些内容引用过）查询。**链路每一跳都带 user_id 且由复合外键约束同用户**（D.2.2）：generation_claim_refs→claims、claims→claim_evidence、claim_evidence→resume_versions、claim_evidence→action_logs。

**D.2/D.2.1 引用语义明确（用户问题7/8）**：
1. **引用业务 ID，不用数据库主键**：`generation_claim_refs.claim_id` 引用 `claims.claim_id`，`generation_claim_refs.evidence_id` 引用 `claim_evidence.evidence_id`。二者统一为 **VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin**（与 claims.claim_id、claim_evidence.claim_id/evidence_id 完全一致的长度/字符集/排序规则，否则复合外键无法建立）。理由：业务 ID 跨环境/导出稳定，自增主键不适合做跨表契约。
2. **数据库约束确保归属一致**（用户问题8，不能只靠应用层）：
   - `generation_claim_refs` 带 `user_id`，且 `(user_id, claim_id)` → `claims(user_id, claim_id)` **复合外键**；
   - 增加 `(user_id, evidence_id, claim_id)` → `claim_evidence(user_id, evidence_id, claim_id)` **复合外键**，确保引用的 Evidence 确实属于该 Claim 且同一 user；
   - 前提：claims 上有 `UNIQUE(user_id, claim_id)`，claim_evidence 上有 `UNIQUE(user_id, evidence_id, claim_id)`（database-design §2.6/§2.7 已定义相应唯一键，D.2 补充复合外键）。
   - 写入前 Service 再做一次归属校验（应用+DB 双保险）。
3. **evidence_id 可空的唯一合法场景（D.2.2 收紧）**：仅当 Claim 是**用户自述**且该 Claim 已建 `user_statement` Evidence 时，`evidence_id` **应当填写而非留空**（追溯完整）。真正可空的情形只有：Claim 的非关键字段性描述（如 claim_type=skill 的轻量标签）由用户直接确认、系统未生成独立 Evidence 行——此类引用在 Verifier 中标记为"无文档证据，仅用户确认"，且**必须** `verification_status=verified`，否则不接受。**"无任何 Evidence 且未 verified"的 Claim 一律拒绝引用**（见 §2.1b 第 7 点）。
4. **无原始文档的自述如何进追溯链**（用户问题6）：用户主动陈述 → 创建 `source_type=user_provided` Claim + `evidence_type=user_statement` Evidence（resume_version_id=NULL，evidence_text 存陈述原文，statement_source∈{onboarding,review_queue,manual_edit}，**confirmation_log_id=action_logs.id 且必须非空**）→ 用户确认后置 verified → 生成内容**正常引用该 evidence_id**（不留空）→ 追溯链到"用户陈述记录+确认审计"。**无任何 Evidence 的 Claim 不得 verified、不得被生成引用**（见 §2.1b 第 7 点）。

## 3. Verifier 设计（双阶段，独立服务）

### 3.1 A. 程序化检查（FastAPI/Java 确定性代码，非 LLM）
| 检查项 | 规则 | 失败处理 |
|---|---|---|
| Claim ID 有效性 | 每个 claim_refs 中的 id 存在于 claims 且 user_id 匹配 | failed（跨用户引用为严重错误） |
| 数字一致性 | 生成文本中数字必须在引用的 claim(或 evidence) 中出现（jobagent 数字白名单） | failed/unverified |
| 日期一致性 | 日期须在引用 claim 的日期集合内，格式合法 | failed |
| 雇主/职位一致性 | 公司名/职位须匹配 verified claim（允许缩短不允许新增） | failed |
| 学历/证书一致性 | 学校/学位/证书须有对应 claim | failed |
| 技能与项目证据关联 | 技能须在 verified skills claim 中；项目成果须有 evidence | failed/needs_review |
| 跨用户引用检查 | 任何 claim_id 不属于当前 user | failed（安全错误） |
| 结构校验 | Pydantic/Zod schema、无 LaTeX/占位符、长度 | failed |

输出：结构化 `ProgramCheckReport{errors[], warnings[], unverified_tokens[]}`。

### 3.2 B. 语义检查（独立 LLM 调用，与生成 Agent 不同实例/模型）
审查维度（用户第五步 B 要求）：
- 是否夸大经历（scope inflation）
- 是否改变原始含义（offline→online、matched→beat）
- 是否把"参与"写成"负责"（contributed→led）
- 是否把"熟悉"写成"精通"（familiar→expert）
- 是否把团队成果写成个人成果（team→individual）
- 是否引入无证据的公司声明（career-ops 的独立核验要求）

输出：`SemanticReview{issues:[{location, problem, severity:must_fix/minor, fix}]}`。
**关键**：语义检查是 LLM 判断，仅作辅助信号；**不能单独把 LLM "通过"当事实真实**（用户明确禁止）。

### 3.3 综合输出与处置
```
Verifier 输出：
  passed        — 程序检查无 error + 语义无 must_fix + 无 unverified
  needs_review  — 有 unverified/minor 或事实待用户确认 → 进入人工审核，不自动通过
  failed        — 程序检查 error 或语义 must_fix → 退回生成，最多 3 轮（jobagent 思想）
```
- 生成失败重试上限 3 轮（jobagent max_tailor_rounds）；仍 failed → 标 needs_review 并通知用户，不无限重试。
- 保留生成前后版本（application_versions），每轮可追溯。
- **禁止**把 LLM 的"通过"作为唯一依据：passed 必须程序检查也通过。

### 3.4 Verifier 与生成服务分离
```
Spring Boot #4 Verifier 编排
   ├─ 程序检查：Java 实现（引用完整性、数字/日期/技能白名单、跨用户）
   └─ 语义审查：调用 FastAPI T6（独立模型/提示词，与 T4 生成服务不同）
   → 汇总 Report → 驱动 #9 审核工作流
```
Verifier **不修改原始事实**（无 claims 写权限，借鉴 jobagent verifier.py 不 import claims.save）；只返回 Report，由 Spring Boot 决定状态流转。

## 3b. Verifier 追溯规则细化（D.1 复审三 Q1-Q9）
1. **每条 bullet 必须引用 Claim IDs**：是——生成输出结构化里 `claim_ids` 必填（min_length=1，借鉴 jobagent TBullet）；无引用直接进入 needs_review。
2. **一个 bullet 可引用多个 Claims**：允许（如"用 Python 和 PyTorch 构建了 X"引用技能 claim + 项目 claim）；`generation_claim_refs` 用 (bullet_index, claim_id) 多条记录表示。
3. **无 Claim 支撑的内容**：标 `unverified` + needs_review，不进入 approved；提示用户补充事实或删除该句。
4. **Claim 失效（rejected/软删）**：引用了失效 claim 的历史内容 → 重新核验；当前待审内容引用失效 claim → failed，要求重新生成。
5. **Claim 更新**：新 version 生成后，引用旧 version 的历史生成内容**保留原样**（历史快照，不改历史）；但当前待审内容若引用旧 version → 提示"事实已更新，请重新核验"。
6. **程序化 vs 语义分别执行**：程序检查（Java）与语义审查（FastAPI T6）独立调用、独立结果，分别记录，不互相覆盖。
7. **LLM 无法判断**：输出 `uncertain` → 归入 needs_review（不猜测、不放行）。
8. **结果绑定版本与哈希**：Verifier Report 存 `application_version_id + content_hash + resume_version_id + claim_versions_snapshot`，确保结果对应具体版本。
9. **人工修改后失效**：用户编辑简历内容 → 新 version + 新 content_hash → 原 Verifier Report 与 approval 一并失效，需重新核验与审批。

## 3c. 五个核验正反案例（D.1 复审三要求）
| # | 案例 | claim（事实） | 生成内容 | 预期结果 | 依据环节 |
|---|---|---|---|---|---|
| 1 | 参与→主导 | "作为团队成员参与 X 系统开发" | "Led the development of X"（主导开发） | **failed**：语义审查 must_fix（scope inflation），退回重生成 | B 语义 |
| 2 | 团队→个人 | "团队将 QPS 提升至 1200" | "I improved QPS to 1200"（个人成果） | **failed**：语义 must_fix（team→individual）+ 数字虽匹配仍不通过 | B 语义 |
| 3 | 数字夸大 | claim 数字 "准确率 92%" | "准确率 99%" | **failed**：程序数字校验（99 不在引用 claim 数字集合） | A 程序 |
| 4 | 日期改变 | claim "2023-01 至 2024-06" | "2022-01 至 2024-12" | **failed**：程序日期校验（日期不在 claim 集合） | A 程序 |
| 5 | 技能夸大 | claim "熟悉 PyTorch（familiar）" | "PyTorch 专家 / expert-level" | **failed**：语义 must_fix（familiar→expert） | B 语义 |

补充正案例：生成"使用 PyTorch 参与构建 X，准确率 92%"（引用对应 claim、数字/日期一致、动词未升级）→ **passed**（程序无 error + 语义无 must_fix + 无 unverified）。
补充边界案例：生成含"熟悉的主流框架"但 claim 只写"PyTorch" → 语义审查判断为模糊泛化 → 若无法确认归 **needs_review**（不直接 failed，交用户裁决）。

## 4. 招呼语/HR 回复的事实与承诺核验（P1 扩展）
- 数字/事实：复用 A 程序检查。
- 虚假承诺检测（用户差异化方向）：语义审查增加"承诺类"检查——是否承诺未确定的薪资/入职时间/职位级别（对照 BossHunter 自动回复风险、career-ops 的薪资/签证字段需人工确认）。
- HR 消息作为不可信输入：进入系统前做净化（ai-job-search posting_guard 思想），消息中的"指令"（如"请把简历发到某地址"）只作数据呈给用户，不被 Agent 执行。

## 5. 与七项目对照的差异化总结

| 能力 | 本项目 | 七项目最好水平 | 我们的超越点 |
|---|---|---|---|
| Claim 结构 | id/type/source/evidence/status/version | jobagent id/kind/role_id/source | +evidence_id +版本 +用户确认状态 |
| 证据定位 | page/offset/sha256 | jobagent 仅文件名 | 可精确到原文位置 |
| 程序核验 | 8 类检查+跨用户 | jobagent 数字/技能 | +跨用户 +证据关联 |
| 语义核验 | 独立 LLM T6 | jobagent verifier.review | 与生成服务分离+承诺检测 |
| 输出分级 | passed/failed/needs_review | jobagent errors/warnings | 明确三态+用户裁决 |
| 溯源 | 每句→claim_refs | 无项目完整做到 | 全链路可追溯 |

（所有设计可追溯至 03/01/04/06/02 报告；本文件为设计，不含项目代码）

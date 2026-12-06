# 阶段 D：JobPilot AI MySQL 数据库设计

调研日期：2026-11-23
证据来源：phase-d-system-architecture.md + 项目 01/03/04/06/07 的数据模型经验

设计原则（来自调研）：
- 所有业务表带 `user_id`，复合唯一约束与索引（JobSync 07）。
- 版本化：简历、申请内容、事实都保留历史（Dossier 06 的 DocumentVersion、jobagent 03 的版本缺失教训）。
- raw payload 保留：岗位与解析结果存 JSON（JobSync 07 缺失 raw 的教训）。
- 软删除：用户可见资源用 `deleted_at`，审计/日志表不软删。
- 幂等：唯一约束 + 状态机 + action_log。

**数据库最低版本（D.2.4 问题5，硬约束）**：**MySQL >= 8.0.16**。
- 本设计大量依赖 **CHECK 约束**（`evidence_type` 与 `confirmation_log_id`/`resume_version_id`/`doc_key` 的联动、`superseded_by_evidence_id <> evidence_id` 禁自指）。**MySQL 8.0.16 之前 CHECK 被解析但静默忽略**，约束不生效 → 安全设计失效。
- 同时依赖 **生成列 + 唯一索引**（§2.7c `current_field = IF(is_current=1, field_name, NULL)`）替代部分唯一索引（**MySQL 8 全系（含 8.0.16+）均不支持 `UNIQUE ... WHERE` 部分索引**）。
- 因此：开发库、CI 容器、生产库**统一 8.0.16+**；应用启动时断言 `SELECT VERSION() >= 8.0.16`，否则快速失败。**技术选型仍为 MySQL 8.x，不升级 MySQL 9**。

---

## 1. ER 图（Mermaid 源码）

> D.2 说明：本图聚焦 **MVP 17 张表**（含 ai_request_nonces）；第二阶段表（COMPANIES/JOB_SOURCES/JOB_DESCRIPTION_HISTORY/CHAT_MESSAGES/INTERVIEWS/CONVERSATIONS）以虚线注释形式说明，不进入 MVP 物理模型。所有 user_id 统一为 **BIGINT**（与 §2 表定义一致）。

```mermaid
erDiagram
    USERS ||--o{ USER_PROFILES : has
    USERS ||--o{ JOB_PREFERENCES : has
    USERS ||--o{ RESUMES : owns
    USERS ||--o{ CLAIMS : owns
    USERS ||--o{ JOBS : owns
    USERS ||--o{ APPLICATIONS : owns
    USERS ||--o{ APPROVALS : grants
    USERS ||--o{ ACTION_LOGS : acts
    USERS ||--o{ AI_TASKS : submits

    RESUMES ||--o{ RESUME_VERSIONS : has
    RESUME_VERSIONS |o--o{ CLAIM_EVIDENCES : anchors
    CLAIMS ||--o{ CLAIM_EVIDENCES : cites
    CLAIM_EVIDENCES |o--o| CLAIM_EVIDENCES : "superseded_by"
    CLAIMS ||--o{ CLAIMS : supersedes
    CLAIMS ||--o{ GENERATION_CLAIM_REFS : referenced_by
    APPLICATION_VERSIONS ||--o{ GENERATION_CLAIM_REFS : has_refs
    GENERATION_CLAIM_REFS |o--o| CLAIM_EVIDENCES : resolves_to

    JOBS ||--o{ JOB_FIELD_PROVENANCE : has_fields
    JOBS ||--o{ JOB_MATCHES : scored_by

    APPLICATIONS ||--o{ APPLICATION_VERSIONS : versions
    JOB_MATCHES |o--o| APPLICATIONS : leads_to
    APPLICATIONS ||--o{ APPROVALS : gated_by
    APPLICATIONS ||--o{ ACTION_LOGS : logs

    USERS {
        BIGINT id PK
        VARCHAR email UK
        VARCHAR password_hash
        DATETIME created_at
        DATETIME deleted_at
    }
    CLAIMS {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR claim_family_id UK
        VARCHAR claim_id UK
        INT version_no
        VARCHAR claim_type
        TEXT claim_text
        VARCHAR source_type
        VARCHAR verification_status
        DECIMAL confidence
        BIGINT supersedes_id FK
    }
    CLAIM_EVIDENCES {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR claim_id FK
        VARCHAR claim_family_id FK
        BIGINT resume_version_id FK
        VARCHAR evidence_id UK
        VARCHAR evidence_type
        TEXT evidence_text
        JSON locator
        VARCHAR file_sha256
        BIGINT confirmation_log_id FK
        VARCHAR superseded_by_evidence_id FK
    }
    GENERATION_CLAIM_REFS {
        BIGINT id PK
        BIGINT user_id FK
        BIGINT application_version_id FK
        VARCHAR claim_id
        VARCHAR evidence_id
        INT bullet_index
    }
    JOBS {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR canonical_url
        JSON raw_payload
        VARCHAR dedupe_key
        VARCHAR company
        VARCHAR source_platform
        VARCHAR source_url
        VARCHAR lifecycle_status
    }
    APPLICATIONS {
        BIGINT id PK
        BIGINT user_id FK
        BIGINT job_id FK
        VARCHAR status
        VARCHAR completion_source
    }
```

> **Claim / Evidence 三级身份（D.2.4，与 §1b / §2.6 / §2.7 完全一致）**：
> - `CLAIMS.claim_family_id` = 同一逻辑事实跨版本稳定身份；`claim_id` = **单个版本**身份；`version_no` = family 内版本序号。
> - `CLAIM_EVIDENCES.claim_family_id` = 该证据所属逻辑事实（**反范式冗余，由复合外键强制与所属版本的 family 一致**）。
> - 关键复合键：`claims UNIQUE(user_id, claim_family_id, version_no)`；`claims UNIQUE(user_id, claim_id, claim_family_id)`；`claims UNIQUE(user_id, claim_family_id, id)`；`claim_evidence UNIQUE(user_id, claim_family_id, evidence_id)`。
> - 关键复合外键：`claims(user_id, claim_family_id, supersedes_id) → claims(user_id, claim_family_id, id)`；`claim_evidence(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)`；`claim_evidence(user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)`（**允许跨 Claim 版本，禁跨 family / 跨用户**）。

> 第二阶段补入的连线：JOBS ||--o{ JOB_SOURCES、JOBS ||--o{ JOB_DESCRIPTION_HISTORY、APPLICATIONS ||--o{ CONVERSATIONS → CHAT_MESSAGES、APPLICATIONS ||--o{ INTERVIEWS、USERS ||--o{ COMPANIES。

## 1b. Claim / Evidence / ResumeVersion ER 关系（D.1 复审二补充）

```mermaid
erDiagram
    RESUME ||--o{ RESUME_VERSION : has
    RESUME_VERSION ||--o{ CLAIM_EVIDENCE : anchors
    CLAIM ||--o{ CLAIM_EVIDENCE : cites
    CLAIM ||--o{ CLAIM : supersedes
    CLAIM_EVIDENCE |o--o| CLAIM_EVIDENCE : "superseded_by"
    APPLICATION_VERSION ||--o{ GENERATION_CLAIM_REF : has
    GENERATION_CLAIM_REF }o--|| CLAIM : references
    GENERATION_CLAIM_REF }o--|| CLAIM_EVIDENCE : resolves_to

    CLAIM {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR claim_family_id UK
        VARCHAR claim_id UK
        INT version_no
        ENUM claim_type
        TEXT claim_text
        ENUM source_type
        ENUM verification_status
        DECIMAL confidence
        BIGINT supersedes_id FK
    }
    CLAIM_EVIDENCE {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR claim_id FK
        VARCHAR claim_family_id FK
        BIGINT resume_version_id FK
        VARCHAR evidence_id UK
        ENUM evidence_type
        TEXT evidence_text
        JSON locator
        VARCHAR file_sha256
        BIGINT confirmation_log_id FK
        VARCHAR superseded_by_evidence_id FK
    }
    RESUME {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR file_sha256
        VARCHAR parse_status
    }
    RESUME_VERSION {
        BIGINT id PK
        BIGINT user_id FK
        BIGINT resume_id FK
        INT version_no
        JSON content
        VARCHAR content_hash
    }
```

**复合外键父表唯一键（D.2.2 问题1，Mermaid 无法表达，故列于此）**：
| 复合外键（子表） | 被引用父表唯一键 | 作用 |
|---|---|---|
| `resume_versions(user_id, resume_id)` → `resumes(user_id, id)` | `resumes UNIQUE(user_id, id)` | 版本属于该用户的该简历 |
| `claim_evidence(user_id, resume_version_id)` → `resume_versions(user_id, id)` | `resume_versions UNIQUE(user_id, id)` | 证据锚定的简历版本属于同一用户 |
| **`claim_evidence(user_id, claim_id, claim_family_id)` → `claims(user_id, claim_id, claim_family_id)`** | **`claims UNIQUE(user_id, claim_id, claim_family_id)`** | **证据属于该用户、该 Claim 版本，且 family 与该版本一致（D.2.4 问题1）** |
| `claim_evidence(user_id, confirmation_log_id)` → `action_logs(user_id, id)` | `action_logs UNIQUE(user_id, id)` | 确认记录属于同一用户（D.2.2 问题4） |
| **`claim_evidence(user_id, claim_family_id, superseded_by_evidence_id)` → `claim_evidence(user_id, claim_family_id, evidence_id)`** | **`claim_evidence UNIQUE(user_id, claim_family_id, evidence_id)`** | **替代目标同用户、同逻辑事实（可跨版本），真实存在（D.2.4 替换 D.2.3 的 claim_id 域方案）** |
| **`claims(user_id, claim_family_id, supersedes_id)` → `claims(user_id, claim_family_id, id)`** | **`claims UNIQUE(user_id, claim_family_id, id)`** | **Claim 版本替代链只能同用户、同 family（D.2.4）** |

**概念区分（复审二要求，禁止混淆）**：
| concept | 存放 | 含义 | 不得当作 |
|---|---|---|---|
| claim_text | claims.claim_text | 结构化后的事实内容 | 原文 |
| evidence_text | claim_evidence.evidence_text | 原始证据片段（逐字摘录） | 模型改写 |
| confidence | claims.confidence | 模型对**提取结果**的置信度（0-1） | **真实性证明** |
| verification_status | claims.verification_status | 用户/系统核验状态（verified/needs_review/rejected） | 模型可自行置 verified |
| **claim_family_id** | claims / claim_evidence | **同一个逻辑事实**跨所有版本的稳定身份 | 单个版本的身份 |
| **claim_id** | claims | **单个 Claim 版本**的身份 | 逻辑事实的身份 |
| **version_no** | claims | 该 family 内的版本序号 | 替代链本身 |
| version history | claims.supersedes_id（同 family 自引用） | 事实版本链 | 覆盖历史 |

## 2. 核心表设计（逐表）

> 通用约定：**目标库 MySQL >= 8.0.16**（CHECK 生效的最低版本，见文首声明）；`id BIGINT AUTO_INCREMENT PK`；`user_id BIGINT NOT NULL` + 外键 users(id)（除 users 自身）；所有业务查询强制带 user_id；`created_at/updated_at DATETIME`；软删除表含 `deleted_at`。

### 2.1 users（用户）
- PK id；UK email；字段 password_hash, display_name, status, created_at, deleted_at。
- 归属：自身。软删除：是。
- 证据：JobSync User 模型（07 §7）。

### 2.2 user_profiles（用户职业档案）
- PK id；FK user_id；字段 headline, summary, location, years_experience, target_roles(JSON), workplace_prefs(JSON)。
- UQ (user_id)；索引 idx_user。归属：user_id。软删除：否（随用户）。

### 2.3 job_preferences（求职偏好）
- PK id；FK user_id；字段 target_titles(JSON), cities(JSON), salary_min, remote_pref, exclude_companies(JSON), deal_breakers(JSON)。
- 归属 user_id。来源：匹配维度输入（ai-job-search 04-job-evaluation 的 target/deal-breakers）。

### 2.4 resumes（简历原件）
- PK id BIGINT；FK user_id；字段 title, original_file_key(对象存储 users/{uid}/...), file_type, file_sha256, parse_status, current_version_id。
- **唯一键（D.2.2 补）**：`UNIQUE(user_id, file_sha256)`（同用户同文件去重）+ **`UNIQUE(user_id, id)`**（供 resume_versions / claim_evidence 的复合外键引用，MySQL 复合外键要求被引用列组合有唯一索引）。
- 索引 idx_user, idx_parse_status。软删除：是。

### 2.5 resume_versions（简历版本，D.2.2 补复合唯一键）
- PK id BIGINT；FK user_id, resume_id；字段 version_no, content_json(JSON 结构化), source(parse/user_edit/ai_tailored), content_hash。
- **唯一键（D.2.2 必须落在表定义中，不能只在说明文字里"已具备"）**：
  - `UNIQUE(resume_id, version_no)` —— 同一简历版本号不重复；
  - **`UNIQUE(user_id, id)`** —— 供 `claim_evidence(user_id, resume_version_id) → resume_versions(user_id, id)` 复合外键引用（§2.7 已引用，此前缺失，D.2.2 补齐）；
  - `UNIQUE(user_id, resume_id, version_no)` —— 供父表联合定位与防跨用户撞键（可选但建议，与首个 UQ 兼容）。
- **归属约束（D.2.2 补）**：`FOREIGN KEY (user_id, resume_id) → resumes(user_id, id)` —— 保证版本属于该 user 的该简历，杜绝"A 用户版本挂 B 用户简历"。前提：resumes 有 `UNIQUE(user_id, id)`（§2.4 已补）。
- 索引 idx_resume。软删除：否（版本不可删）。
- **父表唯一键对应表**：resumes `UNIQUE(user_id,id)` → 被 resume_versions 的 `(user_id,resume_id)` 与 claim_evidence 的 `(user_id,resume_version_id)` 间接依赖；resume_versions `UNIQUE(user_id,id)` → 被 claim_evidence 的 `(user_id,resume_version_id)` 直接依赖。
- 来源：Dossier DocumentVersion（06 §5）、career-ops 快照守卫（04 §4）、D.2.2 问题1。

### 2.6 claims（事实库，D.1 / D.2 / D.2.1 类型统一 / D.2.4 引入 claim_family_id）
- **业务 ID 类型统一规范（D.2.1 全表适用）**：`claim_id`、`claim_family_id`、`evidence_id` 统一为 `VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin`（业务 ID 只含 ASCII，大小写敏感、二进制排序）；所有引用它们的字段（claim_evidence.claim_id/claim_family_id、generation_claim_refs.claim_id/evidence_id）**长度/字符集/排序规则完全一致**，否则复合外键无法建立。
- **三级身份模型（D.2.4 问题1，解决版本身份与证据替代的冲突）**：
  | 字段 | 含义 | 稳定性 | 作用 |
  |---|---|---|---|
  | `claim_family_id` | **同一个逻辑事实**跨所有版本共享的稳定身份 | **永不变** | 证据替代链的归属域；跨版本追溯 |
  | `claim_id` | **单个 Claim 版本**的唯一身份（业务 ID） | 每版本不同 | 证据/生成内容引用**具体版本** |
  | `version_no` | 该逻辑事实的**版本序号**（从 1 递增） | 每版本递增 | 同 family 内唯一 |
  - 例：`"熟悉 Java"` 这一逻辑事实 → family `cf_a1b2`；第 1 版 claim_id `c_a1b2_v1`（version_no=1），用户修改后第 2 版 claim_id `c_a1b2_v2`（version_no=2）——**两者 claim_family_id 相同**。
- PK id BIGINT；FK user_id。
- 字段：claim_family_id VARCHAR(64), claim_id VARCHAR(64) 业务ID, **version_no INT NOT NULL**, claim_type(ENUM), claim_text(结构化事实), claim_text_hash, source_type(ENUM resume_parsed/user_provided/ai_extracted), verification_status(ENUM verified/needs_review/rejected), confidence(DECIMAL 0-1，**仅提取置信度**), supersedes_id BIGINT(指向同 family 上一版的 claims.id，首版为 NULL), valid_until(第二阶段)。
- **唯一键（D.2.4 完整定义）**：
  | 唯一键 | 作用 |
  |---|---|
  | `UNIQUE(user_id, claim_id)` | 单个版本业务 ID 唯一 |
  | `UNIQUE(user_id, id)` | 供子表复合外键引用 |
  | **`UNIQUE(user_id, claim_family_id, version_no)`** | **同一 family 下版本号不重复（场景 D）** |
  | **`UNIQUE(user_id, claim_id, claim_family_id)`** | 供 claim_evidence 的 `(user_id, claim_id, claim_family_id)` 外键引用，**DB 层保证证据的 family 与所属版本的 family 一致**（不靠应用层判断） |
  | **`UNIQUE(user_id, claim_family_id, id)`** | 供 supersedes 复合外键引用 |
  | `UNIQUE(user_id, claim_type, claim_text_hash)` | 同用户同类型同文本去重 |
- **复合外键（D.2.4 修订，supersedes 强制同 user + 同 family）**：
  - **`FOREIGN KEY (user_id, claim_family_id, supersedes_id) → claims(user_id, claim_family_id, id)`** —— 替代链**只能指向同一用户、同一逻辑事实**的上一个版本（替代 D.2.1 的二元 `(user_id, supersedes_id)`，后者允许跨 family 指向，是缺陷）。
- 索引 idx_user_type, idx_status, **idx_family(user_id, claim_family_id)**。软删除：是。
- 规则：AI 提取默认 needs_review；用户确认/修改后才 verified；模型无权写 verified；confirm/modify/reject 写 action_log；**修改 = 新建一行（新 claim_id、version_no+1、同 claim_family_id、supersedes_id 指向旧版 id），旧行永不被覆盖或删除**。
- 来源：jobagent Claim（03 §3）+ D.2.1 类型/归属约束 + D.2.4 版本身份模型。

### 2.7 claim_evidence（事实证据，D.1 / D.2 / D.2.1 / D.2.4）
- PK id BIGINT；FK user_id；**claim_id VARCHAR(64) 业务 ID**（指向**具体 Claim 版本**）、**claim_family_id VARCHAR(64) 业务 ID**（指向**逻辑事实**，D.2.4 新增）、**resume_version_id 可空**。
- **归属约束（D.2.1 / D.2.2 / D.2.4 问题1）**：
  - **`FOREIGN KEY (user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)`** —— **一条外键同时保证**：证据属于该用户、该 Claim 版本存在、且**证据的 family 与该版本的 family 完全一致**（不是应用层查完再判断，而是 DB 强制）。前提 claims 有 `UNIQUE(user_id, claim_id, claim_family_id)`（§2.6 已建）。
  - **resume_version_id 必须与 user 同一用户** —— 复合外键 `(user_id, resume_version_id) → resume_versions(user_id, id)`（前提 `UNIQUE(user_id, id)`，D.2.2 已补）。
  - **确认记录必须与 user 同一用户** —— 复合外键 `(user_id, confirmation_log_id) → action_logs(user_id, id)`（前提 `UNIQUE(user_id, id)`，D.2.2 已补，见 §2.17）。
- 字段：evidence_id VARCHAR(64) 业务ID, evidence_type(ENUM resume_excerpt/user_statement/supporting_doc), evidence_text(逐字原文/用户陈述原文), locator(JSON四要素，resume_excerpt 必填), statement_source(ENUM onboarding/manual_edit/**review_queue**，user_statement 用，**去掉 confirmation_chat 见 D.2.1 问题6**), stated_at, **confirmation_log_id(BIGINT 可空，指向 action_logs.id)**, doc_key/doc_page(supporting_doc), file_sha256, excerpt_hash, created_at, **superseded_by_evidence_id(VARCHAR 可空，Evidence 自身的失效链)**。
- **confirmation_log_id 可空条件（D.2.2 问题4 明确）**：
  | evidence_type | confirmation_log_id | 说明 |
  |---|---|---|
  | `resume_excerpt` | **必须为 NULL** | 简历原文摘录无需"确认动作"，其可信度来自原文 |
  | `user_statement` | **必须非 NULL**（用户确认后才建） | 用户确认/修改自述必须留下 action_log 关联；未确认的自述暂存于 `review_queue`，不建正式 Evidence |
  | `supporting_doc` | 可空 | 用户上传证明材料时若有确认动作则填，否则 NULL |
  - 落地方式：CHECK 约束 `evidence_type='resume_excerpt' → confirmation_log_id IS NULL`、`evidence_type='user_statement' → confirmation_log_id IS NOT NULL`。
- **旧 Evidence 不得被静默覆盖（D.2.2 / D.2.3 问题2）**：用户修改或撤回自述时，**不 UPDATE 原 evidence_text**，而是：① 原 Evidence 置 `superseded_by_evidence_id` 指向新 Evidence；② 新陈述建新 Evidence（新 evidence_id + 新 confirmation_log_id）。**旧行 evidence_text / locator / stated_at / confirmation_log_id 全部原样保留**，供已生成内容的反向追溯（"这条 bullet 当年引用的是哪一版陈述"）。
- **superseded_by 的数据库约束（D.2.3 建立 / D.2.4 改为 family 域，允许跨版本替代）**：
  - 父键 **`UNIQUE(user_id, claim_family_id, evidence_id)`** —— 列顺序必须与外键被引用列**逐列一致**（MySQL 要求被引用列是某索引的最左前缀；`UNIQUE(user_id, evidence_id)` 与旧 `UNIQUE(user_id, claim_id, evidence_id)` 都**不能**满足它，故必须单独建）。
  - 自引用外键：**`FOREIGN KEY (user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)`** —— **一次保证"替代目标是同一用户、同一逻辑事实（family）内真实存在的 Evidence"**，且**天然允许跨 Claim 版本**（V1 证据可指向 V2 证据）。
  - **为什么旧方案不成立（D.2.4 问题1）**：D.2.3 用 `(user_id, claim_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_id, evidence_id)`，把替代链锁在**同一个 claim_id** 内；但 Claim 修改会生成**新 claim_id**（版本），导致"V1 证据指向 V2 证据"必然触发外键失败——与版本模型直接冲突。改用 `claim_family_id` 作为替代链的归属域后，跨版本合法、跨事实/跨用户仍被 DB 拒绝。
  - `superseded_by_evidence_id` **允许 NULL**（未被替代的当前证据为 NULL）。
  - **禁止指向自身**：`CHECK (superseded_by_evidence_id IS NULL OR superseded_by_evidence_id <> evidence_id)`。
  - **环形替代链由应用层禁止**（DB 无法用 CHECK 表达跨行约束）：写入替代关系时做 ancestor 遍历（上限 ≤20 跳），发现环则拒绝。
  - **不允许原地复活**：一旦某 Evidence 被 superseded，不可把其 `superseded_by_evidence_id` 改回 NULL。
  - 撤回场景：claim 置 rejected，Evidence 可指向一条 `evidence_type=user_statement`、`evidence_text='用户撤回'` 的终止证据，或保持 NULL 并依赖 claim 状态判断，二者择一【实现期决策，不阻断】。
  - **必须通过的四个场景（D.2.4）**：
    | 场景 | 数据形态 | 结果 |
    |---|---|---|
    | **A 跨版本替代合法** | family=`cf1`；V1(claim_id=`c1`,version_no=1) 的 evidence `e1` → 指向 V2(claim_id=`c2`,version_no=2) 的 evidence `e2`（e1/e2 的 claim_family_id 均为 `cf1`） | ✅ 允许（外键通过） |
    | **B 不能跨逻辑事实** | `e1`(family=`cf1`) → 指向 `e2`(family=`cf2`) | ❌ 外键失败（family 不匹配） |
    | **C 不能跨用户** | A 用户 `e1` → B 用户 `e2` | ❌ 外键失败（user_id 不匹配） |
    | **D family 内版本号唯一** | 同 user、同 family 插入两条 version_no=2 | ❌ 唯一键冲突（D.2.4 唯一键） |
    | **E 历史保留** | V1 claim 与 e1 保持原样（文本/定位/确认记录不变） | ✅ 只新增行，不 UPDATE 旧行 |
- **user_statement 的创建时序（D.2.3 问题6，必须严格按序）**：
  > **review_queue 不是独立物理表**（否则 MVP 会变 18 张，与 17 张规划冲突）——它是 `claims` 上的一个**逻辑队列**：`WHERE source_type='user_provided' AND verification_status='needs_review'`。
  ```
  ① 用户提交陈述（暂存，不建证据）
       INSERT claims(user_id, claim_family_id=<新 family>,
                     claim_id=<新版本ID>, version_no=1,
                     claim_type, claim_text=<陈述原文>,
                     source_type='user_provided', verification_status='needs_review',
                     confidence=NULL, supersedes_id=NULL)
       -- 此刻处于 review_queue（逻辑队列）中；**无 claim_evidence 行**；
       -- 生成侧只取 verified，故不可能被引用
  ② 用户点击"确认"
       BEGIN
         ②a INSERT action_logs(action='claim_confirm', entity_type='claim',
                entity_id=<claim.id>, before_json/after_json, content_hash)
         ②b INSERT claim_evidence(user_id, claim_id=<claim.claim_id>,
                claim_family_id=<claim.claim_family_id>,        -- 必须与 claim 同 family
                evidence_id=<新业务ID>, evidence_type='user_statement',
                evidence_text=<claim_text 原文>, statement_source='review_queue',
                stated_at=<提交时间>, confirmation_log_id=<②a 的 id>,
                resume_version_id=NULL, superseded_by_evidence_id=NULL)
         ②c UPDATE claims SET verification_status='verified' WHERE id=:cid AND user_id=:uid
                AND verification_status='needs_review'          -- 条件更新，防重复确认
         COMMIT     -- ②a/②b/②c 必须同一事务
  ③ 事务提交后，该 Claim 才可被生成引用
  ```
  - **顺序不可颠倒**：`action_logs` 先插入（`claim_evidence.confirmation_log_id` 外键指向它）；`claims` 必须先于 `claim_evidence`（复合外键 `(user_id, claim_id)`）。
  - **未确认自述不落正式证据**：处于 needs_review 的 claim **没有 claim_evidence 行**，因此 §2.7 的"无 Evidence 的 Claim 不得进入 verified 生成链"由数据结构天然保证，无需额外判断。
  - **同一事务的理由**：任何一步失败整体回滚，杜绝"claim 已 verified 但证据缺失"或"evidence 指向不存在的 action_log"的中间态被生成读到。
  - **拒绝路径**：用户拒绝 → INSERT action_log(action='claim_reject') + `UPDATE claims SET verification_status='rejected'`，**永不创建 evidence**。
- **CHECK 约束**：resume_excerpt → resume_version_id NOT NULL 且 locator 非空；user_statement → resume_version_id IS NULL 且 statement_source 非空；supporting_doc → doc_key 非空。
- **无 Evidence 的 Claim 不得 verified、不得进入生成引用链（D.2.2 强调）**：Verifier 在 T6 检查 `generation_claim_refs.claim_id` 对应 Claim 至少存在 1 条未失效 Evidence（`superseded_by_evidence_id IS NULL`）；否则该引用判 `failed`，即使 Claim 自身状态是 verified。这条在程序层强制，不依赖提示词。
- 关系 Claim 1:N Evidence（按**版本**计）；**唯一键四项（D.2.4 定稿）**：
  | 唯一键 | 用途 |
  |---|---|
  | `UQ(user_id, evidence_id)` | 业务 ID 唯一 |
  | `UQ(user_id, evidence_id, claim_id)` | 供 `generation_claim_refs` 的 `(user_id, evidence_id, claim_id)` 复合外键引用 |
  | **`UQ(user_id, claim_family_id, evidence_id)`** | 供 **superseded_by 自引用外键**引用（列序 user_id→claim_family_id→evidence_id） |
  | **`UQ(user_id, claim_id, claim_family_id, evidence_id)`** | 防御性唯一（同一版本下同一证据不重复登记），并作为三列外键的补充索引 |
  - 索引：idx_claim, idx_resume_version, idx_user, **idx_superseded(superseded_by_evidence_id)**, **idx_family(user_id, claim_family_id)**。
- 原始简历删除：resumes 软删→版本与 evidence 保留；彻底清除按合规级联【待决策：保留期限】。

### 2.7b generation_claim_refs（生成内容→事实追溯，D.1 / D.2 / D.2.1）
- PK id BIGINT；FK user_id；字段 bullet_index, **claim_id VARCHAR(64) 业务ID**, **evidence_id VARCHAR(64) 业务ID(可空)**, claim_role(primary/supporting), **application_version_id BIGINT**, created_at。
- **复合外键（D.2.1，全部同一 user 且版本归属）**：
  - `(user_id, claim_id)` → `claims(user_id, claim_id)`
  - `(user_id, evidence_id, claim_id)` → `claim_evidence(user_id, evidence_id, claim_id)`（evidence_id 非 NULL）
  - `(user_id, application_version_id)` → `application_versions(user_id, id)`（确保应用版本属于该 user）
- 引用语义：claim_id/evidence_id 均为业务 ID（VARCHAR(64) ascii_bin，与源表完全一致）。
- **evidence_id 可空的合法边界（D.2.2 收紧）**：`user_statement` 类 claim **应当填 evidence_id**（其证据已建行，留空即断链）；仅"轻量 confirmed 标签型 claim 无独立 evidence 行"时才允许 NULL，且该 claim 必须 `verification_status=verified`。**无任何 Evidence 且未 verified 的 claim，其引用由 Verifier 程序判 failed**（见 claims-verifier §2.1b/§2c）。
- UQ (application_version_id, bullet_index, claim_id)；索引 idx_version, idx_claim, idx_user。

### 2.7c job_field_provenance（岗位字段级来源，D.1 复审四 / D.2 / D.2.1 修订）
- PK id；FK user_id, job_id；字段 field_name, field_value_text, source_type(ENUM platform/user_edit/ai_inferred), **source_ref(VARCHAR，MVP 存 source_platform/source_url；B 阶段可指 job_sources.id，用 source_ref_type 区分)**, version_no, changed_at, changed_by, is_current(BOOL)。
- **D.2.1 唯一性改为 MySQL 8 兼容的生成列方案**（**MySQL 8 全系不支持 `UNIQUE ... WHERE`，与最低版本 8.0.16 无关**）：
  - 增加生成列：`current_field VARCHAR(128) GENERATED ALWAYS AS (IF(is_current=1, field_name, NULL)) STORED`
  - 唯一索引：`UNIQUE KEY uk_current (job_id, current_field)`
  - 语义：历史行 is_current=0 → current_field=NULL → MySQL 唯一索引允许多个 NULL → 历史记录不受限；当前行 is_current=1 → current_field=field_name → 每个 (job_id, field_name) 只能有一行 current。**同一岗位同一字段只能有一条 is_current=1 记录**。
- **事务规则（D.2.1）**：旧记录置 is_current=0 与新记录置 is_current=1 **必须在同一事务内**（`BEGIN; UPDATE ... SET is_current=0 WHERE job_id=? AND field_name=? AND is_current=1; INSERT ... is_current=1; COMMIT;`），否则中间态会短暂出现两行 current（生成列唯一索引会拒绝，事务回滚保护）。
- **并发更新（D.2.1）**：两个并发写同一 (job_id, field_name) 的 current → 生成列唯一索引触发 `DuplicateKeyException`，后提交者回滚并按策略重读当前值再决定（user_edit 优先则 platform 更新放弃 current，仅记历史行；见 job-pipeline 薪资示例）。
- 其他约束：UQ (job_id, field_name, version_no) 防同版本重复；索引 idx_job, idx_user。
- 冲突规则：platform 更新仅当该字段无 user_edit 当前版本时才写 is_current；user_edit 优先（详见 job-pipeline 薪资示例）。

### 2.7d job_description_history（岗位描述历史，第二阶段 B）
- PK id；FK user_id, job_id；字段 jd_text, jd_text_hash, source_ref(字符串，同 provenance), observed_at。
- D.2：移除 source_job_source_id(FK) 依赖；MVP 不建此表（MVP raw_payload 在 jobs 保留最新原文，描述历史第二阶段启用）。
- UQ (job_id, jd_text_hash)；索引 idx_job, idx_user。

### 2.8 companies（公司）
- PK id；FK user_id（created_by）；字段 name, normalized_name, website, industry。
- UQ (user_id, normalized_name)；索引 idx_user。软删除：否。
- 来源：JobSync createdBy 真实外键（07 §7）。

### 2.9 jobs（岗位，D.2 修订：移除对第二阶段表的强制外键）
- PK id；FK user_id；字段 source_platform, source_job_id, canonical_url, dedupe_key, raw_payload(JSON 原始), title, **company(VARCHAR 标准化公司名，MVP 直接用字符串，不 FK companies)**, company_normalized(VARCHAR 用于去重), location, salary_text, jd_text, jd_text_hash, lifecycle_status(ENUM active/closed/unknown), first_seen, last_seen, **source_url(VARCHAR，MVP 手动导入来源直接存此字段，不 FK job_sources)**。
- **D.2 删除字段**：`company_id(FK)`（依赖 B 阶段 companies）、`user_edited_fields(JSON)`（改由 job_field_provenance 单一承载，见 D.2 问题三）。
- UQ (user_id, source_platform, source_job_id), (user_id, dedupe_key)；索引 idx_user_status, idx_user_dedupe, idx_company_normalized。软删除：是。
- **关键**：MVP 不依赖任何 B 阶段表——company 用字符串、来源用 source_url/source_platform；raw_payload 保留原始。
- **第二阶段迁移**：启用 companies/job_sources 时，按 company_normalized 回填 companies 并过渡到 company_id；按 source_url 回填 job_sources 并让 provenance 指向它（迁移脚本届时生成，本设计不产 SQL）。
- 来源：career-ops 三层去重（04 §3）+ JobSync jobSource（07）。

### 2.10 job_sources（岗位来源/抓取记录，第二阶段 B）
- PK id；FK user_id, job_id(可空)；字段 source_type(ENUM manual/ats_api), source_url, adapter_name, fetched_at, raw_ref。
- 索引 idx_job, idx_user。软删除：否。**MVP 不创建此表**；岗位来源信息 MVP 存 jobs.source_platform/source_url。
- 来源：career-ops 三层去重（04 §3）+ JobSync jobSource（07）。

### 2.11 job_matches（匹配结果）
- PK id；FK user_id, job_id, resume_version_id；字段 score_total, dim_scores(JSON), verdict, reasons(JSON), gaps(JSON), hard_gates(JSON), model_version, weight_config_version。
- UQ (user_id, job_id, resume_version_id, model_version, **weight_config_version**)（D.2：不同权重配置的评分结果都保留，互不覆盖）；索引 idx_user_job, idx_verdict。软删除：否（历史评分保留）。
- 来源：ai-job-search Fraction 加权 + reasons（02 §4）、硬 gate、配置版本化。

### 2.12 applications（投递，D.1 复审五 / D.2 修订）
- PK id；FK user_id, job_id, resume_version_id；字段 status(ENUM drafted/reviewed/approved/user_action_required/completed/failed/withdrawn), applied_at, source(manual/user_reported), **completion_source(ENUM user_reported/platform_verified，MVP 仅 user_reported)**, completion_note, failure_reason, notes。
- **D.2 删除 applications.content_hash**：内容哈希唯一真相源是 application_versions.content_hash（§2.13），applications 不再重复存，避免两处 hash 含义冲突/不一致。
- UQ (user_id, job_id), **(user_id, id)**（D.2.1：供 application_versions/approvals 复合外键引用）；索引 idx_user_status, idx_applied_at。软删除：是。
- 规则：用户点"已投递"仅写 completion_source=user_reported + note，UI 标注"自述未经平台验证"；platform_verified 为第二阶段预留。
- 来源：OpenApply 状态机（01 §7）+ D.2 单一哈希源原则。

### 2.13 application_versions（投递内容版本，D.2.1 补复合唯一键）
- PK id BIGINT；FK user_id, application_id；字段 version_no, kind(ENUM: resume/cover/greeting/reply), content_json, content_hash, cause(ENUM), generator, created_at。
- **父表复合唯一键（D.2.1，供 approvals 三元组外键）**：`UNIQUE(user_id, application_id, id)` + `UNIQUE(user_id, id)`；UQ (application_id, kind, version_no)。
- 注意：`(user_id, application_id, id)` 保证"这个 version 属于这个 application 且属于这个 user"，是审批三元组外键的前提。
- 索引 idx_app。软删除：否。
- 来源：Dossier DocumentVersion + VersionCause（06 §5）。

### 2.14 conversations（对话会话）
- PK id；FK user_id, application_id；字段 channel, participant, status, created_at。
- UQ (user_id, application_id, channel)；索引 idx_user。软删除：是。
- 来源：Dossier ChatConversation（06）、JobSync chat。

### 2.15 chat_messages（消息）
- PK id；FK user_id, conversation_id；字段 role(hr/ai/user), content, content_hash, claim_refs(JSON), created_at。
- 索引 idx_conv, idx_user。软删除：否。
- 来源：hr 消息作为不可信输入（ai-job-search 02 trust boundary）。

### 2.16 approvals（审批，D.1 / D.2 / D.2.1 归属+事务完善）
- PK id BIGINT；FK user_id；字段 application_id BIGINT, application_version_id BIGINT, content_type(ENUM 与 application_versions.kind 对齐), content_hash, version_no, status(ENUM drafted/reviewed/approved/voided/consumed), approved_at, approved_by, consumed_at, expires_at。
- **三元组归属外键（D.2.1，比两条二元外键更强）**：
  - 父表需先有：applications `UNIQUE(user_id, id)`；application_versions `UNIQUE(user_id, application_id, id)`（§2.12/§2.13 已加）。
  - approvals：**`FOREIGN KEY (user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)`** —— 一次保证"version 属于该 application 且同 user"，是两条二元外键做不到的。
  - 附加 `FOREIGN KEY (user_id, application_id) → applications(user_id, id)` 保证 application 属该 user。
- **content_type 一致性校验（D.2.1）**：approvals.content_type 必须等于 application_versions.kind（如 content_type=resume 对应 kind=resume）；由服务层写入时校验 + 可选触发器；不一致拒绝建审批。
- **content_hash 一致性**：approve 时校验 `approval.content_hash == application_version.content_hash`；不等即内容已变更 → 拒绝并置 voided。
- **消费的事务边界、锁定对象、约束（D.2.1 / D.2.2 强化）**：
  ```
  BEGIN;
  -- (1) 按固定顺序加锁，防死锁：先父(application) → 再版本(application_version) → 再审批(approval)
  SELECT id FROM applications WHERE id=:appId AND user_id=:uid FOR UPDATE;            -- 父记录锁 = 串行化锚点
  SELECT id, content_hash, kind FROM application_versions
    WHERE id=:verId AND user_id=:uid AND application_id=:appId FOR UPDATE;            -- 校验版本归属该 application
  SELECT id, status, consumed_at, content_hash, expires_at, content_type
    FROM approvals WHERE id=:approvalId AND user_id=:uid
      AND application_id=:appId AND application_version_id=:verId FOR UPDATE;
  -- (2) 校验（全条件，与 (3) 的 WHERE 保持一致）：
  --     status='approved' AND consumed_at IS NULL
  --     AND approval.content_hash = version.content_hash
  --     AND approval.content_type = version.kind
  --     AND (expires_at IS NULL OR expires_at > NOW())
  -- (3) 原子消费（D.2.3 补齐：9 项 WHERE 条件与 (2) 校验逐项对应，防 TOCTOU）
  UPDATE approvals SET status='consumed', consumed_at=NOW()
    WHERE id=:approvalId
      AND user_id=:uid
      AND application_id=:appId
      AND application_version_id=:verId
      AND content_type=:versionKind          -- 与 application_versions.kind 一致（D.2.3 新增）
      AND status='approved'
      AND consumed_at IS NULL
      AND content_hash=:expectedHash          -- 仍等于 version.content_hash
      AND (expires_at IS NULL OR expires_at > NOW());
  -- (4) 业务副作用（applications.status → user_action_required）在同一事务
  -- (5) 写 action_log（action=approval_consume）
  COMMIT;   -- COMMIT 成功后才对外返回 200
  ```
  - affected rows == 1 才继续业务；== 0 或任一校验失败 → ROLLBACK → 409（已消费/已失效）/ 422（hash 或 kind 不一致）。
  - **条件一致性核对表（D.2.3，SELECT 校验 = 版本类型校验 = 原子 UPDATE 的 WHERE）**：
    | 条件 | SELECT 锁行时 | 版本/类型校验 | 原子 UPDATE WHERE |
    |---|---|---|---|
    | approval id | ✅ | — | ✅ |
    | user_id | ✅ | ✅（version 也带 user_id） | ✅ |
    | application_id | ✅ | ✅（version 必须属该 app） | ✅ |
    | application_version_id | ✅ | ✅ | ✅ |
    | content_type = version.kind | ✅（取出行） | ✅（Java 比对） | ✅（进入 WHERE） |
    | status='approved' | ✅ | — | ✅ |
    | consumed_at IS NULL | ✅ | — | ✅ |
    | content_hash = version.content_hash | ✅（取出行） | ✅（Java 比对） | ✅（进入 WHERE） |
    | expires_at > NOW() | ✅（取出行） | ✅（Java 判断） | ✅（进入 WHERE） |
    —— 任一条件只在 Java 判断而不进 WHERE，就存在"校验通过后条件被并发改写"的 TOCTOU 窗口，故 **9 项必须全部落在 UPDATE 的 WHERE 中**。
  - **过期判断参与原子消费条件**（`expires_at > NOW()` 写进 UPDATE 的 WHERE），不只在 Java 侧判断——否则"校验通过 → 恰好过期 → 消费成功"的窗口存在。
  - **只有 COMMIT 成功后才向外部返回成功**；COMMIT 前不得返回、不得触发任何外部动作。
- **内容更新与消费的互斥（D.2.2 问题5 核心，必须可验证）**：
  | 操作 | 加锁对象与顺序 | 结果 |
  |---|---|---|
  | 内容更新（refine / regenerate / 用户编辑） | `applications FOR UPDATE`（共同父锁）→ INSERT 新 application_version → `UPDATE approvals SET status='voided' WHERE user_id=:uid AND application_id=:appId AND application_version_id=:oldVer AND status IN ('drafted','reviewed','approved')` | 旧审批作废 + 新版本落库，同一事务 |
  | 审批消费 | `applications FOR UPDATE`（**同一把父锁**）→ versions FOR UPDATE → approvals FOR UPDATE → 校验 → 消费 | 两者在 `applications` 行锁上串行化 |
  - **为什么用共同父锁**：若只锁 approvals，内容更新事务先锁 approval 再插 version、消费事务先锁 version 再锁 approval，会出现死锁或漏检。统一从 `applications` 父行开始加锁，两个事务天然串行，**互斥关系可在测试中用双线程并发验证**（一个 update、一个 consume，断言只有一个成功且旧审批必为 voided）。
  - **消费后内容再更新**：新版本不继承旧审批（旧审批已 consumed，新版本无审批），状态回 `drafted`，需重新审核——符合"内容变化使旧审批失效"。
  - **内容更新时若审批已被消费**：不允许再 voided 已 consumed 的审批（它是历史凭证），只新增版本 + 新建 drafted 审批。
- **事务边界的能力声明（D.2.2 明确边界）**：数据库事务只能保证**本库内的审批状态与业务记录**原子一致，**不能回滚任何外部平台操作**。MVP 本身不自动投递、不自动发送消息，故不存在"外部已成功但本地回滚"的问题；第二阶段若引入任何外部调用，必须采用"外部幂等键 + 本地状态机补偿"（本地先记 intent，外部成功后 confirm），**不得假设数据库事务能覆盖外部副作用**。
- **重复消费**：affected=0 → 409，无副作用，记 action_log。
- UQ (application_id, content_type, version_no) 防重复审批记录；索引 idx_user_status。
- approval_history：MVP 复用 action_logs；第二阶段视复杂度再拆。
- 来源：OpenApply confirmation code/voidFill（01 §7）+ D.2.1 事务/锁要求。

### 2.17 action_logs（审计，D.2.2 补同用户唯一键）
- PK id BIGINT；FK user_id；字段 action, entity_type, entity_id, before_json, after_json, content_hash, ip, user_agent, created_at。
- **唯一键（D.2.2 问题4）**：**`UNIQUE(user_id, id)`** —— 供 `claim_evidence(user_id, confirmation_log_id) → action_logs(user_id, id)` 复合外键引用，保证"确认记录"与 Evidence 属同一用户，杜绝把 A 用户的 action_log 挂到 B 用户证据上。
- 索引 idx_user_time, idx_entity。软删除：否。归属 user_id（actor 来自 JWT）。
- 来源：career-ops status-log（04 §4）+ 用户审计要求。**禁止**记录密码/token/隐私正文。

### 2.18 interviews（面试）
- PK id；FK user_id, application_id；字段 round, scheduled_at, format, interviewer, notes, outcome, next_action_at。
- 索引 idx_app, idx_user_time。软删除：是。

### 2.19 ai_tasks（异步任务，D.2.1 原子领取+租约 / D.2.2 补 fencing token）
- PK id BIGINT；FK user_id；字段 task_type, **status(ENUM: queued/running/completed/completed_with_errors/failed/interrupted)**（`completed*`=成功终态；`failed`=重试耗尽或不可重试错误终态；**`interrupted`=不可自动重试的中断终态，仅由主动中止产生，不占重试额度且不可被领取**）, idempotency_key, payload_json, result_json, **retry_count(INT NOT NULL DEFAULT 0，含义=失败驱动的重试次数，仅由「可重试失败」与「租约过期回收」递增；不含正常停机后的恢复执行；取值 0~3，最大失败重试 3 次)**, error_code, started_at, finished_at, **locked_by VARCHAR(64)(worker 实例标识)**, **lease_until DATETIME(租约到期时间)**, **lease_generation BIGINT NOT NULL DEFAULT 0（fencing token，D.2.2 新增）**, **next_retry_at DATETIME NULL（延迟重试时间，D.2.2 新增）**, version(乐观锁，可选)。
- UQ (user_id, idempotency_key)；索引 idx_user_status, **idx_lease(lease_until)**, **idx_retry(next_retry_at)**。软删除：否。
- **fencing token 的作用（D.2.2 问题3 核心）**：仅靠 `locked_by` 无法完全防止"租约过期 → 新 worker 接管 → 旧 worker 从长阻塞中恢复后仍提交写入"。`lease_generation` 单调递增，**每次成功领取 +1**；worker 持有的代次一旦落后于 DB 当前值，其所有写回与业务提交都必须被拒绝。
- **原子领取（D.2.2 强化，含代次递增）**：
  `UPDATE ai_tasks
     SET status='running', locked_by=:workerId,
         lease_until=NOW()+INTERVAL 60 SECOND,
         lease_generation=lease_generation+1,
         started_at=COALESCE(started_at, NOW())
   WHERE id=:id AND status='queued'
     AND (next_retry_at IS NULL OR next_retry_at<=NOW())`
  —— `affected==1` 才执行；执行后 worker **必须回读本行的 `lease_generation` 并作为自己的令牌**（不能用自增值推算，并发下不可靠）。
- **租约续期（D.2.2 加代次校验）**：
  `UPDATE ai_tasks SET lease_until=NOW()+INTERVAL 60 SECOND
   WHERE id=:id AND locked_by=:workerId AND lease_generation=:myGen AND lease_until>NOW()`
  —— `affected==0` 说明租约已易主/已过期 → 当前 worker **立即终止**，不再执行后续步骤与写入。
- **状态写回（D.2.2 / D.2.3 加完整校验）**：所有终态写回（completed/completed_with_errors/failed/interrupted）必须四条件：
  `WHERE id=:id AND status='running' AND locked_by=:workerId AND lease_generation=:myGen AND lease_until>NOW()`；
  `affected==0` 即放弃写回（任务已被回收或已被新 worker 接管）。
- **显式失败并重试（D.2.3 补齐所有权校验 / D.2.4 修正边界）**：
  ```sql
  -- ① 先判额度：retry_count >= 3 → 直接终态，绝不重排
  UPDATE ai_tasks
     SET status='failed', error_code=:err, finished_at=NOW(),
         locked_by=NULL, lease_until=NULL
   WHERE id=:id AND status='running' AND locked_by=:workerId
     AND lease_generation=:myGen AND lease_until>NOW()
     AND retry_count >= 3;

  -- ② 未到上限 → 重排（retry_count 从 0/1/2 → 1/2/3）
  UPDATE ai_tasks
     SET status='queued', retry_count=retry_count+1,
         next_retry_at=NOW()+INTERVAL :backoff SECOND,
         locked_by=NULL, lease_until=NULL, error_code=:err
   WHERE id=:id AND status='running' AND locked_by=:workerId
     AND lease_generation=:myGen AND lease_until>NOW()
     AND retry_count < 3;
  ```
  —— 两条 WHERE 互斥（`>=3` 与 `<3`），**任一路径都不可能产生第 4 次失败重试**。`affected==0`（两条都 0）说明所有权已丢 → 不得改状态、不得写业务数据，仅本地记日志。
- **两个必须区分的计数概念（D.2.4 终验澄清，消除"总尝试上限 4"的误导）**：
  | 概念 | 定义 | 上限 | 存储 |
  |---|---|---|---|
  | **执行 / 领取次数** | 任务被 Worker **实际领取（`queued → running`）的次数**。每次正常停机释放后重新排队、每次租约回收后重新领取，都会 +1 | **无固定上限**（受运维/停机次数影响，可能 > 4） | **不落库**（如需可查 action_log/监控指标，MVP 不建字段） |
  | **retry_count** | **失败驱动**的重试次数：仅由①可重试失败（Worker 显式失败）、②租约过期回收 两类事件递增 | **最大 3** | `ai_tasks.retry_count`（0~3） |
  - **`retry_count` 不统计正常停机后的恢复执行**：正常停机主动释放只把任务放回 `queued`，**不增加 retry_count**；该任务再次被领取属于"执行/领取次数"+1，**不消耗失败重试预算**。
  - 因此**不承诺"总 Worker 领取次数 ≤ 4"**——只有"失败重试次数 ≤ 3"是硬约束。
- **retry_count 四态完整处理表（D.2.4，仅针对"可重试失败"与"租约过期回收"两类事件）**：
  | 进入失败处理时 retry_count | 本次失败性质 | 判定 | 执行结果 |
  |---|---|---|---|
  | **0** | 首次执行失败（或首次执行期间租约过期） | `0 < 3` | `retry_count=1`，`status='queued'`，`next_retry_at=NOW()+1s` |
  | **1** | 第 1 次失败重试后仍失败 | `1 < 3` | `retry_count=2`，`status='queued'`，`next_retry_at=NOW()+2s` |
  | **2** | 第 2 次失败重试后仍失败 | `2 < 3` | `retry_count=3`，`status='queued'`，`next_retry_at=NOW()+4s` |
  | **3** | 第 3 次失败重试后仍失败（**最后一次机会已用尽**） | `3 >= 3` | **`status='failed'`，不再排队**（此后再无失败重试） |
  - **硬约束：最大失败重试次数 = 3**（首次执行失败后最多进行 3 次失败重试），**不允许任何路径产生第 4 次失败重试**。
  - **非硬约束：总 Worker 领取次数**——正常停机恢复不计入失败重试，故领取次数可能超过 4，**本设计不作上限承诺**。
  - 退避对应新 retry_count：1→1s、2→2s、3→4s。
- **同一规则必须应用于全部可重试路径（D.2.4）**：
  | 路径 | 判定与处理 |
  |---|---|
  | Worker 显式执行失败 | 走上两条 SQL（`>=3`→failed；`<3`→queued+退避） |
  | Worker 租约过期（被回收器清扫） | 回收 SQL 同样带 `CASE WHEN retry_count>=3 THEN 'failed' ELSE 'queued'`；**终态一律 `failed`，绝不用 `interrupted` 表示"重试耗尽"** |
  | Worker 崩溃 / 异常退出 | **不写状态**（进程已死）→ 行保持 `running` → 租约到期走回收路径 → 同一上限（详见下节六类事件表） |
  | 服务重启后任务恢复 | 重启不改任务状态；`queued` 照常领取；`running AND lease_until<NOW()` 交给回收路径 |
  | 达到上限后的终态 | `status='failed'` + `error_code`；`locked_by`/`lease_until` 清空；不再被任何领取条件选中 |
  | 正常停机主动释放 / `interrupted` / 用户取消 / 鉴权失败 / 越权 | **不进入重试判定**，`retry_count` 不变（见下节 1、5、6 行） |
- **业务副作用提交必须做五条件 fencing 守卫（D.2.2 / D.2.3 关键，不能只看任务终态）**：业务写入（新增 claim / 生成 application_version / 写 generation_claim_refs）在同一**短事务**内先执行：
  `SELECT 1 FROM ai_tasks WHERE id=:id AND status='running' AND locked_by=:workerId AND lease_generation=:myGen AND lease_until>NOW() FOR UPDATE`
  —— 无返回行（任一条件不满足）→ **ROLLBACK 整个业务事务，不产生任何写入**。**只在最后更新任务状态时校验是不安全的**——业务行可能已提交、任务状态更新才失败，形成"无主副作用"。
  - 五条件逐项对应：① `id` 防错任务；② `status='running'` 防已终态/已回收；③ `locked_by` 防他人接管；④ `lease_generation` 防代次落后；⑤ `lease_until>NOW()` 防"尚未被回收器清扫但租约已过期"的窗口（**这是 D.2.3 新增的第 4 项，之前只比对代次，A1 场景会漏检**）。
- **AI 网络调用在事务外（D.2.3 明确）**：FastAPI 调用（10–300 秒）**不包裹在数据库事务内**；流程为「短事务外调用 AI → 拿到结果 → 开短事务做五条件守卫 + 落库 → COMMIT」。若把 AI 调用放进事务，会长期持有 `ai_tasks` 行锁与连接，且事务中途 `lease_until` 可能过期，判定歧义。
- **代次失效后的行为（D.2.2）**：旧 worker 无法提交任何新业务写入（守卫语句失败即回滚），只能记本地日志；其已提交的历史写入不回收（如需纠偏，由新 worker 的幂等键/唯一约束在重跑时跳过）。
- **workerId 唯一性与生命周期（D.2.2 明确）**：`workerId = 实例标识 + 进程启动 UUID`（如 `node-a:7f3c2e`），**每次进程重启必须生成新值**，不得跨重启复用，避免"同名不同进程"混淆租约归属。进程正常停机时清空自己持有的 `locked_by`（`WHERE id=:id AND status='running' AND locked_by=:workerId AND lease_generation=:myGen` → 置 queued，retry_count 不递增）。
- **六类生命周期事件的语义（D.2.4 定稿，消除 interrupted 与 retry_count 的冲突）**：
  | # | 事件 | 任务状态变化 | retry_count | 是否自动重试 | 说明 |
  |---|---|---|---|---|---|
  | 1 | **Worker 正常停机主动释放租约**（优雅关闭 / SIGTERM） | `running` → **`queued`**，清空 `locked_by`/`lease_until` | **不增加** | ✅ 是（下次被领取） | **非失败**；任务尚未完成，回到队列继续执行，**不消耗失败重试预算**（领取次数 +1，retry_count 不变） |
  | 2 | **Worker 崩溃 / 异常退出（kill -9、OOM、机器宕机）** | **保留 `running` 不动**（进程已无法写库）；租约到期后由回收器处理 | 不变（此处） | 由回收决定 | **崩溃不直接置任何终态**——靠 `lease_until < NOW()` 识别，进入事件 4 的统一回收流程 |
  | 3 | **服务重启** | 启动时不改任何任务状态 | 不变 | — | 只做两件事：① `queued` 任务照常等待被领取；② 扫描到 `running AND lease_until < NOW()` 的任务，交给事件 4 |
  | 4 | **租约过期回收**（统一回收流程，唯一入口） | `running` → `queued`（`retry_count<3`）或 `failed`（`retry_count>=3`） | `<3` → **+1**；`>=3` → 不变 | `<3` 是（失败重试）；`>=3` 否 | **崩溃、宕机、重启后残留的 running 全部走这一条**，不存在第二条回收路径 |
  | 5 | **`interrupted`（人为/系统主动中止终态）** | 直接置 **`interrupted`** | 不变 | **❌ 永不自动重试** | 语义：**不可自动重试的中断终态**。产生者仅限：管理员终止、用户主动取消、以及"重试额度已耗尽但仍被强制中止"的运维操作。**`interrupted` 不会被任何领取条件选中**（领取只取 `status='queued'`），因此**无法通过重新排队绕过最大重试次数** |
  | 6 | **用户主动取消 / 鉴权失败 / 跨用户越权等不可重试错误** | **用户取消 → `interrupted`**；**技术性不可重试错误（鉴权失败/越权）→ `failed`**；二者皆终态 | 不变 | ❌ 否 | **不进入重试判定**，直接终态；不得先置 queued 再靠后续失败转 failed（那会多消耗一次尝试） |
- **状态机约束（D.2.4，防止绕过重试上限）**：
  - **领取条件只接受 `status='queued'`**（且 `next_retry_at IS NULL OR next_retry_at<=NOW()`）→ `interrupted`/`failed`/`completed`/`completed_with_errors` 均**不可被领取**。
  - **`interrupted` 与 `failed` 都是终态**：不允许从终态回到 `queued`；如需重跑必须由用户显式"重新提交"生成**新任务行**（新 `idempotency_key`），而非复活旧行——因此旧行的 `retry_count` 上限无法被绕过。**注：正常停机主动释放是从 `running`（非终态）回到 `queued`，不属于"终态复活"，故不受此限。**
  - **`interrupted` 不占用重试额度、也不参与重试判定**：它是"主动中止"，与"重试耗尽"（`failed`）语义分离，两者都不自动重试。
  - **`completed_with_errors`** 是**成功终态**（部分子项失败），不重试。
- **`retry_count` 与可达状态的对应关系（唯一口径，D.2.4 终验修正）**：
  | retry_count | 可达状态 | 判定依据 |
  |---|---|---|
  | 0 | queued / running / completed / completed_with_errors / interrupted / failed | 首次执行中的任意结局；正常停机释放 → queued |
  | 1 | queued / running / completed / completed_with_errors / interrupted / failed | 同上；失败后 `<3` → queued |
  | 2 | queued / running / completed / completed_with_errors / interrupted / failed | 同上；失败后 `<3` → queued |
  | **3** | **`failed`（可重试失败/租约过期后，不得再排队）** / **`queued`（仅限正常停机主动释放）** / `running` / `completed` / `completed_with_errors` / `interrupted` | **关键区分**：`retry_count=3` 表示失败重试额度已用尽 → **再次"可重试失败"或"租约过期回收"必须 `failed`，不得 queued**；但**正常停机主动释放不是失败**，仍可置 `queued` 等待重新领取（此时不增加 retry_count，领取后仍为 3） |
  - **一句话**：`retry_count=3` 禁止的是"**再排一次失败重试**"，不是"禁止任何 queued"。正常停机恢复不消耗失败重试预算，故不受此限制。
- **延迟重试（D.2.4，落实 1s/2s/4s 且不超限）**：失败时按"显式失败并重试"的两条互斥 UPDATE 执行（均含 `status='running' AND locked_by AND lease_generation AND lease_until>NOW()` 四条所有权条件）；`retry_count<3` 才重排，新 retry_count 决定退避 1s/2s/4s；领取条件含 `next_retry_at<=NOW()`，天然实现退避，不占线程。**`retry_count>=3` 且再次发生"可重试失败/租约过期"时直接 `failed`，任何路径都不得产生第 4 次失败重试**（正常停机释放不在此列，仍可 queued）。**所有权已丢失的 worker 不得把任务改回 queued**，否则会把新 worker 正在执行的任务打回队列造成重复执行。
- 来源：Dossier Job（06 §8）、JobSync AutomationRun（07 §6）+ D.2.1 租约 / D.2.2 fencing token 要求。

### 2.19b ai_request_nonces（HMAC 防重放 nonce 表，D.2 新增，MVP）
- PK nonce(VARCHAR 唯一)；字段 user_id, created_at。**UQ(nonce)** 即防重放核心：FastAPI 收到内部请求先 `INSERT nonce`，唯一冲突即判重放拒绝 401。
- 清理：定时删除 created_at > 10 分钟（>签名窗口 ±5min）的记录；索引 idx_created_at。软删除：否。
- 用途：配合 system-architecture §6.6 的 HMAC 签名（method/path/body_hash/user_id/timestamp/nonce/key_id）；**仅 timestamp+nonce 字段不构成防重放，必须有本表的一次性插入**。
- 待决策：FastAPI 访问此轻量表 vs Spring 集中签发一次性令牌（见 §6.6）。

### 2.20 sync_tasks（第二阶段：岗位同步任务）
- PK id；FK user_id；字段 adapter_name, cursor_json, status, last_sync_at, error_count。
- UQ (user_id, adapter_name)；索引 idx_user。MVP 可建表不用，第二阶段启用。
- 来源：JobSync AutomationRun（07）。

## 3. 多租户隔离检查清单

- [x] 每张业务表有 user_id 非空 + 外键
- [x] 复合唯一键含 user_id（防跨用户撞键）
- [x] 查询强制 WHERE user_id = TenantContext（Service/Repository 拦截器）
- [x] 按 ID 查询一律 {id, user_id} 复合条件
- [x] 文件 key 含 user_id 前缀 + 下载归属校验
- [x] AI 调用只传本用户 claims 子集
- [x] action_logs.actor 来自 JWT，非前端
- [x] 跨用户越权测试（A 改 B 的 ID → 403）
- [x] **复合外键的父表均有对应唯一索引（D.2.2 / D.2.4 逐项核对）**：users(id) / resumes(user_id,id) / resume_versions(user_id,id) / claims(user_id,claim_id) / **claims(user_id,claim_id,claim_family_id)** / **claims(user_id,claim_family_id,id)** / claim_evidence(user_id,evidence_id,claim_id) / **claim_evidence(user_id,claim_family_id,evidence_id)** / action_logs(user_id,id) / applications(user_id,id) / application_versions(user_id,id)+(user_id,application_id,id)
- [x] **所有跨用户业务关联均带 (user_id, …) 复合外键**：resume_versions→resumes、claim_evidence→claims(**含 family**)/resume_versions/action_logs/**claim_evidence(自引用替代链，family 域)**、claims→claims(supersedes，family 域)、generation_claim_refs→claims/claim_evidence/application_versions、approvals→applications/application_versions
- [ ] 禁止 raw SQL 拼接（开发规范约束，参照 JobSync 零 raw 命中）

## 4. 表分阶段规划 A/B/C（D.1 复审六）

> 原设计 20 张表（MVP 19 + B 1）。经 D.1/D.2 复审：推迟无调用场景的表到 B、新增追溯/来源表与 HMAC nonce 表。最终规划：**MVP 17 张 / 第二阶段 7 张 / 第三阶段 3 张**（orgs、team_memberships、billing_subscriptions）。

### A. MVP 必须创建（17 张）
| 表 | 为什么需要 | 使用的业务流程 | 职责重叠/合并判断 |
|---|---|---|---|
| users | 多用户注册登录 | 注册登录 | 无 |
| user_profiles | 用户职业档案（headline/summary） | 资料管理 | 与 claims 部分重叠：years_experience 以 claims 为准，profile 只做展示 |
| job_preferences | 匹配维度输入 | 岗位匹配 | 无 |
| resumes | 简历原件+解析状态 | 上传解析 | 无 |
| resume_versions | 简历结构化版本 | 解析/事实追溯 | 与 application_versions 不同（原件解析 vs 岗位定制） |
| claims | 事实库（核心差异化） | 事实库/生成/核验 | 与 evidence 已拆分职责 |
| claim_evidence | 事实证据 | 事实库/Verifier | 无 |
| generation_claim_refs | 生成内容→事实追溯 | Verifier | 新增，无重叠 |
| jobs | 岗位标准数据+raw_payload | 岗位导入/匹配 | 无 |
| job_field_provenance | 字段级来源 | 岗位冲突处理 | 新增，替代岗位级 source 字段 |
| job_matches | 匹配结果+reasons | 匹配 | 无 |
| applications | 投递状态机 | 投递管理 | 无 |
| application_versions | 生成内容版本+hash | 生成/审批 | 无 |
| approvals | 审批状态+单次使用 | 人工审核 | 无 |
| action_logs | 审计（复用为 approval_history） | 全流程 | 复用避免多表 |
| ai_tasks | 异步任务 | 解析/生成 | 无 |
| ai_request_nonces | HMAC 防重放 nonce 单次使用 | FastAPI 服务间鉴权 | D.2 新增，安全必需 |

**相对原 20 张的裁剪**：移除 `conversations`/`chat_messages`（MVP HR 回复是"单条消息→建议"，用 application_versions.kind=reply 即可）、`companies`（用 jobs.company 字符串）、`job_sources`（用 jobs.source_platform）、`interviews`（推迟 B）、`sync_tasks`（推迟 B）；新增 `generation_claim_refs`/`job_field_provenance`/`ai_request_nonces`。故 MVP = 20 - 6 + 3 = 17 张。

### B. 第二阶段创建（7 张）
| 表 | 业务场景 | 暂缓是否影响 MVP |
|---|---|---|
| job_sources | 平台自动同步的多来源记录 | 否（MVP 手动导入） |
| job_description_history | 平台更新岗位描述的历史 | 否（MVP 无自动更新） |
| companies | 公司归一化/多平台关联 | 否（MVP 用 jobs.company 字符串） |
| sync_tasks | 平台同步任务游标/状态 | 否（MVP 无同步） |
| conversations | HR 对话会话（配合 chat_messages） | 否（MVP 单条回复建议） |
| chat_messages | HR 对话上下文记忆（差异化 P1） | 否（MVP 用 application_versions.kind=reply） |
| interviews | 面试轮次/跟进 | 否（MVP 只记录投递结果） |

### C. 第三阶段预留（3 张，仅设计不建表）
| 表 | 场景 |
|---|---|
| orgs | 团队/组织实体 |
| team_memberships | 用户-组织关系（团队协作/企业功能） |
| billing_subscriptions | 商业化计费 |

### 复审六特别检查项
- **conversations**：B 阶段（MVP 无对话会话场景，不建；第二阶段配合 chat_messages 恢复）。
- **chat_messages**：B 阶段（MVP 用 application_versions.kind=reply 存单条回复）。
- **approvals**：A（人工审核是 MVP 核心，不可推迟）。
- **action_logs**：A（审计要求，MVP 必需；复用为 approval_history）。
- **ai_tasks**：A（异步解析/生成，MVP 必需）。
- **sync_tasks**：B（MVP 无自动同步）。
- **20 张是否都必要**：否——裁剪为 MVP 17 + B 7 + C 3，避免为未来扩展提前建无调用场景的表。

（所有设计可追溯至七份调研报告；本文件为设计，不创建实际数据库；分阶段为 D.1 复审结论）

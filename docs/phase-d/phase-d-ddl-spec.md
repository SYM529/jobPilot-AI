# JobPilot 字段级 DDL 规格（DDL-SPEC）

| 项 | 值 |
|---|---|
| 文档编号 | `phase-d-ddl-spec` |
| 版本 | **0.1-draft**（未批准） |
| 状态 | **待审查** —— 本文件是"字段级规格提案"，**不是已批准的 DDL**，不得直接作为 Flyway 迁移依据 |
| 生成日期 | 2026-11-24 |
| 上游依据 | D.2.4 六份正式设计文档 + ADR-001/002/003 + E.1-B 审查报告 |
| 下游用途 | 经人工批准后，作为 Flyway `V1`/`V2` 迁移脚本的唯一编写依据 |
| 约束 | 不修改 D.2.4 任何原文；不修改 ADR；不创建 SQL |

---

## 0. 状态标记约定（全文强制）

| 标记 | 含义 | 可否写入 DDL |
|---|---|---|
| **【明确】** | D.2.4 或 ADR 原文直接给出该属性 | 可直接写入 |
| **【候选】** | 原文未给，本规格依据字段语义/约束反推提出，**需人工批准** | 批准后方可写入 |
| **【待决】** | 无原文依据，且涉及业务/架构决策，本规格**不提出默认值** | 不得写入，须先决策 |

> **重要**：任何【候选】都不得被误读为已批准。§15 给出逐表成熟度统计，可直接看出哪些表还不能写 DDL。

### 文档缩写

| 缩写 | 全称 | 路径 |
|---|---|---|
| **DB** | 数据库设计 | `docs/phase-d/phase-d-database-design.md` |
| **SA** | 系统架构 | `docs/phase-d/phase-d-system-architecture.md` |
| **CV** | Claims / Verifier | `docs/phase-d/phase-d-claims-verifier.md` |
| **JP** | Job Pipeline | `docs/phase-d/phase-d-job-pipeline.md` |
| **RM** | MVP Roadmap | `docs/phase-d/phase-d-mvp-roadmap.md` |
| **TS** | 技术栈 | `docs/phase-d/phase-d-tech-stack.md` |
| **ADR-002** | 用户会话 | `docs/adr/ADR-002-user-sessions.md` |
| **ADR-003** | MySQL 版本 | `docs/adr/ADR-003-mysql-version.md` |

---

## 1. 文档目的与权威依据

### 1.1 目的

E.1-B 审查结论为**有条件通过**：18 张表的结构约束设计完备（复合外键、CHECK、生成列索引均有依据），但**字段级类型规格严重不足**，18 张表中仅 1 张（`user_sessions`）达到可直接落 DDL 的程度。本文件的目标是：

1. 把 D.2.4 中**散落在说明文字里的类型信息**（如 `VARCHAR(64) ascii_bin`、`BIGINT NOT NULL DEFAULT 0`）系统性归集到字段级表格中；
2. 对**原文未定义**的类型/长度/NULL/默认值，显式标记【候选】或【待决】，**绝不静默填充**；
3. 把 E.1-B 发现的阻断项、复合约束、循环外键、多租户缺口逐项落到可核对的清单；
4. 给出一个**可被逐行批准**的工件，使后续 DDL 编写不再需要"边写边猜"。

### 1.2 权威依据与哈希（本轮只读复核，与 E.1-B 采集值一致）

| 文件 | SHA-256（前 16 位） | 字节数 |
|---|---|---|
| `phase-d-database-design.md` | `a5e8d5b7add1581f` | 63,189 |
| `phase-d-system-architecture.md` | `30b2a32c8025520b` | 49,901 |
| `phase-d-claims-verifier.md` | `704cf4fe33b5886f` | 24,539 |
| `phase-d-job-pipeline.md` | `0cca875aa68454ba` | 12,317 |
| `phase-d-tech-stack.md` | `980c145e943eb140` | 14,806 |
| `phase-d-mvp-roadmap.md` | `faa7bf71d035ca59` | 11,558 |
| `phase-d24-review.md` | `418b24026477927f` | 23,048 |
| `phase-d24-revision-log.md` | `862eb213891418df` | 10,701 |

> D.2.4 文件在本阶段**未被修改**（哈希与接入时逐位一致）。

### 1.3 明确不覆盖的范围

- 不设计 D.2.4 之外的新表；
- 不决定 ENUM 与 `VARCHAR + CHECK` 的最终技术选型（§7 只做对比，选择权保留给审查者）；
- 不决定账号权限模型（§13 只列待决项）；
- 不写任何可直接执行的 SQL/DDL 语句。全文仅三处出现 DDL 字样，且均已标注为**非迁移脚本**：① §3.18 转录 ADR-002 已有的 `CREATE TABLE`（属**引用**，非本规格产物）；② §6.1 的 CHECK 表达式草案（**验证假设**）；③ §12.4 的建表顺序示意（**依赖次序说明**，语句不完备）。

---

## 2. 表清单与数量核验

### 2.1 数量核验（三方一致）

| 来源 | 结论 |
|---|---|
| DB §4 A 表（标题写"17 张"，表格实计 **17 行**） | 17 |
| RM §4.1「17 张表全部满足父表更早创建」 | 17 |
| ADR-002 `user_sessions`（独立 ADR，不在 DB §2 内） | +1 |
| **合计** | **18** |

DB §4 开头的「原设计 20 张（MVP 19 + B 1）」是**演进记录**，后文「MVP = 20 − 6 + 3 = 17」算式自洽（20−6=14，14+3=17），**不构成冲突**。

### 2.2 E.1-B 分类算术矛盾的解决

E.1-B 报告写作「阻断 6 + 高风险 9 + 一般待决 3 + 无问题 1 = 19」，而基线为 18。**本轮逐名核对结论**：

| 分类 | E.1-B 标注数 | 实际列出表名数 | 判定 |
|---|---|---|---|
| 阻断 | 6 | 6 | 一致 |
| **高风险** | **9** | **8** | **统计笔误（写 9，实列 8）** |
| 一般待决 | 3 | 3 | 一致 |
| 无问题 | 1 | 1 | 一致 |
| **合计** | 19 | **18** | **以 18 为准** |

- **不存在重复分类**：18 张表逐名比对，每张仅出现一次（见 §2.3）。
- **不存在遗漏**：17 张 MVP 表 + `user_sessions` 全部被判过类。
- **结论**：`19` 系"高风险"栏计数笔误，**不影响逐表结论**。E.1-B 的逐表判定全部有效。

### 2.3 18 张表清单（阶段 + E.1-B 分类 + 本规格补全状态）

| # | 表名 | 阶段 | E.1-B 分类 | 本规格章节 | 补全后状态 |
|---|---|---|---|---|---|
| 1 | `users` | A | 阻断 | §3.1 | 仍有【待决】 |
| 2 | `user_profiles` | A | 阻断 | §3.2 | 仍有【待决】 |
| 3 | `job_preferences` | A | 阻断 | §3.3 | 仍有【待决】 |
| 4 | `resumes` | A | 高风险 | §3.4 | 仍有【待决】 |
| 5 | `resume_versions` | A | 高风险 | §3.5 | 接近可落地 |
| 6 | `claims` | A | 一般待决 | §3.6 | 接近可落地 |
| 7 | `claim_evidence` | A | 一般待决 | §3.7 | 仍有【待决】 |
| 8 | `generation_claim_refs` | A | 高风险 | §3.8 | 接近可落地 |
| 9 | `jobs` | A | 阻断 | §3.9 | 仍有【待决】 |
| 10 | `job_field_provenance` | A | 高风险 | §3.10 | 接近可落地 |
| 11 | `job_matches` | A | 阻断 | §3.11 | 仍有【待决】 |
| 12 | `applications` | A | 高风险 | §3.12 | 接近可落地 |
| 13 | `application_versions` | A | 高风险 | §3.13 | 仍有【待决】 |
| 14 | `approvals` | A | 高风险 | §3.14 | 接近可落地 |
| 15 | `action_logs` | A | 高风险 | §3.15 | 仍有【待决】 |
| 16 | `ai_tasks` | A | 一般待决 | §3.16 | 仍有【待决】 |
| 17 | `ai_request_nonces` | A | 阻断 | §3.17 | 仍有【待决】 |
| 18 | `user_sessions` | A（ADR-002） | 无问题 | §3.18 | **可直接落地** |

**B 阶段 7 张（本规格不展开字段，仅记录不建）**：`job_sources`、`job_description_history`、`companies`、`sync_tasks`、`conversations`、`chat_messages`、`interviews`。
**C 阶段 3 张（仅设计）**：`orgs`、`team_memberships`、`billing_subscriptions`。

> DB §2 中存在 B 阶段表的章节（§2.7d/§2.10/§2.8/§2.14/§2.15/§2.18/§2.20），**不属于本规格范围**，MVP 不建。

---

## 3. 字段类型与约束（逐表）

### 3.0 全局类型约定（影响全部 18 张表）

| # | 约定 | 依据 | 状态 |
|---|---|---|---|
| G-T1 | 主键 `id BIGINT NOT NULL AUTO_INCREMENT`，**有符号**（禁止 UNSIGNED） | DB L203 通用约定；ADR-002 §2「users.id 为有符号 BIGINT，BIGINT UNSIGNED 会导致外键建立失败」 | 【明确】 |
| G-T2 | `user_id BIGINT NOT NULL`，有符号 | DB L203 | 【明确】 |
| G-T3 | 业务 ID 列（`claim_id`/`claim_family_id`/`evidence_id`）统一 `VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin` | DB L235 | 【明确】 |
| G-T4 | 时间列 `DATETIME`（**不用 TIMESTAMP**） | DB L203 | 【明确】 |
| G-T5 | 时区基准 UTC（服务器 `--default-time-zone=+00:00`，应用会话 `+00:00` 已实测） | ADR-003；`DatabaseVersionGuard` 启动门 | 【明确】 |
| G-T6 | 库/表默认字符集 `utf8mb4`；排序规则取库默认 `utf8mb4_0900_ai_ci`（8.4 默认） | ADR-003 §6「服务器默认字符集采用 utf8mb4」；ADR-003 §8-11 | 【明确】（表级 COLLATE 是否显式声明见 G-03） |
| G-T7 | 软删除表含 `deleted_at DATETIME NULL`；未标软删除的表**不建该列** | DB L203 + 各表"软删除：是/否" | 【明确】 |
| G-T8 | `created_at/updated_at DATETIME` | DB L203 | **【待决】** —— 通用约定写了 `updated_at`，但 §2.1/§2.3/§2.4/§2.5 等表的字段清单**未列** `updated_at`，见 Q-02 |
| G-T9 | SHA-256 类哈希列（`content_hash`/`file_sha256`/`excerpt_hash`/`claim_text_hash`/`jd_text_hash`）统一 `CHAR(64) CHARACTER SET ascii COLLATE ascii_bin` | **原文仅写 `VARCHAR`，未定长度**。长度由「SHA-256 hex = 64 字符」推导；`ascii_bin` 由 G-T3 同类推断 | **【候选】** |
| G-T10 | FK 的 `ON DELETE` / `ON UPDATE` 行为 | **原文仅对 `user_sessions` 明确** `ON DELETE RESTRICT ON UPDATE RESTRICT`（ADR-002 §2）；其余 17 张表**未规定** | **【待决】全局 G-01** |
| G-T11 | 存储引擎 `InnoDB` | ADR-002 示例 `ENGINE=InnoDB`；复合外键与事务要求 | 【明确】 |
| G-T12 | 表级 `COLLATE` 是否逐表显式声明 | 原文未要求；库默认已 utf8mb4 | **【待决】G-03** |

---

### 3.1 `users`（用户）

**依据**：DB §2.1 L205-208（字段清单极简）；ADR-002 §2（id 有符号）。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L206；ADR-002 §2 | 【明确】 |
| `email` | `VARCHAR(254)` | NOT NULL | — | UK `uk_users_email` | 类型/长度为【候选】（254=RFC 5321 上限）；`UK email` 为【明确】DB L206 | 【候选】 |
| `password_hash` | `VARCHAR(255)` | NOT NULL | — | — | 类型【待决】——原文只说"只存哈希"，**未定算法**（bcrypt 60 / argon2id ≈97 / scrypt 可变）；255 为容纳主流算法的【候选】 | 【待决】Q-01 |
| `display_name` | `VARCHAR(64)` | NOT NULL | — | — | 无原文 | 【候选】 |
| `status` | 【待决】 | NOT NULL | — | — | 原文只写字段名 `status`，**未列任何取值**；候选 `ENUM('active','disabled')` 无依据 | 【待决】Q-03 |
| `created_at` | `DATETIME` | NOT NULL | — | — | DB L203 | 【明确】 |
| `deleted_at` | `DATETIME` | NULL | NULL | — | DB L206「软删除：是」 | 【明确】 |

**约束**：`PRIMARY KEY (id)`；`UNIQUE KEY uk_users_email (email)`。
**索引**：无额外索引（原文未列）。
**外键**：无（自身为被引用根）。
**缺口**：① 无 `updated_at`（见 Q-02）；② `status` 无取值；③ `email` 大小写敏感性未规定（utf8mb4_0900_ai_ci 为**大小写不敏感**，可能导致 `A@x.com` 与 `a@x.com` 判重 —— 见 Q-04）。

---

### 3.2 `user_profiles`（用户职业档案）

**依据**：DB §2.2 L210-212。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L211 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK→`users(id)`；UQ | DB L211「FK user_id」「UQ (user_id)」 | 【明确】 |
| `headline` | `VARCHAR(200)` | NULL | NULL | — | 无原文 | 【候选】 |
| `summary` | `TEXT` | NULL | NULL | — | 无原文 | 【候选】 |
| `location` | `VARCHAR(128)` | NULL | NULL | — | 无原文 | 【候选】 |
| `years_experience` | 【待决】 | NULL | NULL | — | DB §4 明确「years_experience **以 claims 为准**，profile 只做展示」→ 存储形态（整数年 / 月 / 小数）无依据 | 【待决】Q-05 |
| `target_roles` | `JSON` | NULL | NULL | — | DB L211 显式 `(JSON)` | 【明确】 |
| `workplace_prefs` | `JSON` | NULL | NULL | — | DB L211 显式 `(JSON)` | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束**：`UNIQUE KEY uk_profiles_user (user_id)`（1:1）；`KEY idx_user (user_id)`；`FOREIGN KEY (user_id) REFERENCES users(id)`。
**软删除**：否（随用户）。
**缺口**：`headline/summary/location` 长度、`updated_at`。

---

### 3.3 `job_preferences`（求职偏好）

**依据**：DB §2.3 L214-216。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L215 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK→`users(id)` | DB L215「FK user_id」 | 【明确】 |
| `target_titles` | `JSON` | NULL | NULL | — | DB L215 | 【明确】 |
| `cities` | `JSON` | NULL | NULL | — | DB L215 | 【明确】 |
| `salary_min` | 【待决】 | NULL | NULL | — | **货币单位/周期（月/年）/是否含税前均未定**；候选 `INT`（分）或 `DECIMAL(12,2)` 均无依据 | 【待决】Q-06 |
| `remote_pref` | 【待决】 | NULL | NULL | — | 取值（onsite/hybrid/remote/any？）无依据 | 【待决】Q-07 |
| `exclude_companies` | `JSON` | NULL | NULL | — | DB L215 | 【明确】 |
| `deal_breakers` | `JSON` | NULL | NULL | — | DB L215 | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束**：`FOREIGN KEY (user_id) REFERENCES users(id)`。
**索引**：**原文未列**（`user_profiles` 有 `idx_user`，本表无）；是否应加 `KEY idx_user (user_id)` 且是否与 profile 一样 1:1 —— **【待决】Q-08**（若 1:1 则需 `UNIQUE(user_id)`，原文未写，本规格**不擅自添加**）。

---

### 3.4 `resumes`（简历原件）

**依据**：DB §2.4 L218-221。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L219 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK→`users(id)` | DB L219 | 【明确】 |
| `title` | `VARCHAR(200)` | NOT NULL | — | — | 无原文 | 【候选】 |
| `original_file_key` | `VARCHAR(512)` | NOT NULL | — | — | 对象存储 key（`users/{uid}/...`）；长度无原文 | 【候选】 |
| `file_type` | `VARCHAR(32)` | NOT NULL | — | — | 无原文（MIME？扩展名？） | 【候选】 |
| `file_sha256` | `CHAR(64) ascii_bin` | NOT NULL | — | UQ 组成列 | 原文仅 `VARCHAR`；参与 `UNIQUE(user_id, file_sha256)` → 需定长（G-T9） | 【候选】 |
| `parse_status` | 【待决】 | NOT NULL | — | idx | 原文只写字段名，**未列取值** | 【待决】Q-09 |
| `current_version_id` | `BIGINT` | NULL | NULL | — | 原文只写字段名；**是否建外键未定** → §12 | 【待决】Q-10 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |
| `updated_at` | `DATETIME` | NOT NULL | — | — | 通用约定 G-T8 | 【待决】Q-02 |
| `deleted_at` | `DATETIME` | NULL | NULL | — | L221「软删除：是」 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE KEY uk_resumes_user_sha (user_id, file_sha256)` —— 同用户同文件去重（DB L220）
- `UNIQUE KEY uk_resumes_user_id (user_id, id)` —— 供复合外键引用（DB L220）
- `KEY idx_user (user_id)`、`KEY idx_parse_status (parse_status)`（DB L221）

**外键**：`FK (user_id) → users(id)`；`current_version_id` 的外键 **待决**（§12）。

---

### 3.5 `resume_versions`（简历版本）

**依据**：DB §2.5 L223-232。本表**依据最充分**，接近可直接落地。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L224 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L224 | 【明确】 |
| `resume_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L224 | 【明确】 |
| `version_no` | `INT` | NOT NULL | — | UQ 组成列 | DB L224（Mermaid L173 `INT version_no`） | 【明确】 |
| `content_json` | `JSON` | NOT NULL | — | — | DB L224 显式 `content_json(JSON 结构化)`；Mermaid L174 `JSON content` | 【明确】 |
| `source` | `ENUM('parse','user_edit','ai_tailored')` | NOT NULL | — | — | DB L224 显式三值 | 【明确】 |
| `content_hash` | `CHAR(64) ascii_bin` | NOT NULL | — | — | 原文仅 `VARCHAR`（G-T9） | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束（原文明确）**：
| 项 | 定义 | 依据 |
|---|---|---|
| UQ1 | `UNIQUE(resume_id, version_no)` | L226 |
| UQ2 | `UNIQUE(user_id, id)` | L227（供 `claim_evidence` 复合外键） |
| UQ3 | `UNIQUE(user_id, resume_id, version_no)` | L228（"可选但建议"→ 本规格列为**建议采纳**，状态【候选-建议】） |
| FK1 | `FOREIGN KEY (user_id, resume_id) → resumes(user_id, id)` | L229 |
| IDX | `KEY idx_resume (resume_id)` | L230 |

**软删除**：否（"版本不可删"，L230）。
**缺口**：无 `updated_at`（版本不可变，是否需要见 Q-02）。

---

### 3.6 `claims`（事实库）

**依据**：DB §2.6 L234-258；CV §2.1 L28-41（枚举值来源）。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L243 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；多个 UQ 组成列 | DB L243 | 【明确】 |
| `claim_family_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | UQ 组成列 | DB L235/L244 | 【明确】 |
| `claim_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | UQ 组成列 | DB L235/L244 | 【明确】 |
| `version_no` | `INT` | NOT NULL | — | UQ 组成列 | DB L244（加粗 NOT NULL） | 【明确】 |
| `claim_type` | `ENUM('skill','experience','education','project','achievement','certification')` | NOT NULL | — | UQ 组成列 | **CV L35 明确 6 值**；DB L244 只写 `(ENUM)` | 【明确】 |
| `claim_text` | `TEXT` | NOT NULL | — | — | 原文只写"结构化事实"，无长度 → `TEXT` 为【候选】 | 【候选】 |
| `claim_text_hash` | `CHAR(64) ascii_bin` | NOT NULL | — | UQ 组成列 | 原文 `VARCHAR`；参与 `UNIQUE(user_id, claim_type, claim_text_hash)` → 需定长（G-T9） | 【候选】 |
| `source_type` | `ENUM('resume_parsed','user_provided','ai_extracted')` | NOT NULL | — | — | DB L244 + CV L38 双处一致 | 【明确】 |
| `verification_status` | `ENUM('verified','needs_review','rejected')` | NOT NULL | — | idx | DB L244 + CV L39 | 【明确】 |
| `confidence` | `DECIMAL(4,3)` | NULL | NULL | — | 原文「DECIMAL 0-1，仅提取置信度」；**精度未定** → `(4,3)` 可表 0.000–1.000 为【候选】；`user_provided` 时原文明确 `confidence=NULL`（DB L300） | 【候选】 |
| `supersedes_id` | `BIGINT` | NULL | NULL | 复合 FK 组成列 | DB L244「首版为 NULL」 | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |
| `updated_at` | `DATETIME` | NOT NULL | — | — | G-T8；**注意**：本表"旧行永不被覆盖"（L257），`updated_at` 语义为"状态变更时间"（如 needs_review→verified） | 【待决】Q-02 |
| `deleted_at` | `DATETIME` | NULL | NULL | — | L256「软删除：是」 | 【明确】 |
| ~~`valid_until`~~ | — | — | — | — | L244「（第二阶段）」→ **MVP 不建列** | 【明确-排除】 |

**唯一键（6 项，原文明确）**：

| # | 定义 | 作用 | 依据 |
|---|---|---|---|
| UQ1 | `UNIQUE(user_id, claim_id)` | 单版本业务 ID 唯一 | L248 |
| UQ2 | `UNIQUE(user_id, id)` | 供子表复合 FK | L249 |
| UQ3 | `UNIQUE(user_id, claim_family_id, version_no)` | family 内版本号唯一（场景 D） | L250 |
| UQ4 | `UNIQUE(user_id, claim_id, claim_family_id)` | 供 `claim_evidence` 三列 FK | L251 |
| UQ5 | `UNIQUE(user_id, claim_family_id, id)` | 供 supersedes 复合 FK | L252 |
| UQ6 | `UNIQUE(user_id, claim_type, claim_text_hash)` | 同用户同类型同文本去重 | L253 |

**复合外键（原文明确）**：`FOREIGN KEY (user_id, claim_family_id, supersedes_id) → claims(user_id, claim_family_id, id)`（L255）。
**索引（原文明确）**：`idx_user_type`、`idx_status`、`idx_family(user_id, claim_family_id)`（L256）。
**CHECK**：原文**未要求** claims 自身的 CHECK（`confidence` 的 0–1 边界是否加 CHECK 无依据 → **Q-11**）。

---

### 3.7 `claim_evidence`（事实证据）

**依据**：DB §2.7 L260-332；CV §2.1b L58-72。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L261 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | 多个复合 FK 组成列 | DB L261 | 【明确】 |
| `claim_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | 复合 FK 组成列 | DB L261 | 【明确】 |
| `claim_family_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | 复合 FK 组成列 | DB L261 | 【明确】 |
| `resume_version_id` | `BIGINT` | NULL | NULL | 复合 FK 组成列 | DB L261「可空」 | 【明确】 |
| `evidence_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | UQ 组成列 | DB L266 | 【明确】 |
| `evidence_type` | `ENUM('resume_excerpt','user_statement','supporting_doc')` | NOT NULL | — | — | DB L266 / L322 | 【明确】 |
| `evidence_text` | `TEXT` | NOT NULL | — | — | DB L266「逐字原文/用户陈述原文」；长度无原文 → TEXT【候选】 | 【候选】 |
| `locator` | `JSON` | NULL | NULL | — | DB L266「JSON 四要素，resume_excerpt 必填」→ 列可空，**内容非空由 CHECK 保证** | 【明确】 |
| `statement_source` | `ENUM('onboarding','manual_edit','review_queue')` | NULL | NULL | — | DB L266 显式三值（明确"去掉 confirmation_chat"）；空值条件见 CHECK | 【明确】 |
| `stated_at` | `DATETIME` | NULL | NULL | — | 原文只列字段名；`resume_excerpt` 无"陈述时间"语义 → 可空【候选】 | 【候选】 |
| `confirmation_log_id` | `BIGINT` | NULL | NULL | 复合 FK 组成列 | DB L266-273（可空条件表） | 【明确】 |
| `doc_key` | `VARCHAR(512)` | NULL | NULL | — | DB L266（supporting_doc 用）；长度无原文 | 【候选】 |
| `doc_page` | `INT` | NULL | NULL | — | DB L266 | 【候选】 |
| `file_sha256` | `CHAR(64) ascii_bin` | NULL | NULL | — | DB L266（G-T9） | 【候选】 |
| `excerpt_hash` | `CHAR(64) ascii_bin` | NULL | NULL | — | DB L266（G-T9） | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |
| `superseded_by_evidence_id` | `VARCHAR(64) ascii_bin` | NULL | NULL | 自引用复合 FK 组成列 | DB L266/L277 | 【明确】 |

**唯一键（4 项，原文明确，L324-330）**：

| # | 定义 | 用途 |
|---|---|---|
| UQ1 | `UNIQUE(user_id, evidence_id)` | 业务 ID 唯一 |
| UQ2 | `UNIQUE(user_id, evidence_id, claim_id)` | 供 `generation_claim_refs` 三列 FK |
| UQ3 | `UNIQUE(user_id, claim_family_id, evidence_id)` | 供 superseded_by 自引用 FK（**列序必须 user_id→claim_family_id→evidence_id**） |
| UQ4 | `UNIQUE(user_id, claim_id, claim_family_id, evidence_id)` | 防御性唯一（同版本同证据不重复登记） |

**外键（4 项，原文明确）**：

| # | 定义 | 依据 |
|---|---|---|
| FK1 | `(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)` | L263 |
| FK2 | `(user_id, resume_version_id) → resume_versions(user_id, id)` | L264 |
| FK3 | `(user_id, confirmation_log_id) → action_logs(user_id, id)` | L265 |
| FK4 | `(user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)` | L277 |

**索引（原文明确，L331）**：`idx_claim`、`idx_resume_version`、`idx_user`、`idx_superseded(superseded_by_evidence_id)`、`idx_family(user_id, claim_family_id)`。

**CHECK（4 项，表达式见 §6.1）**。

---

### 3.8 `generation_claim_refs`（生成内容→事实追溯）

**依据**：DB §2.7b L334-342。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L335 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L335 | 【明确】 |
| `bullet_index` | `INT` | NOT NULL | — | UQ 组成列 | DB L335 | 【明确】 |
| `claim_id` | `VARCHAR(64) ascii_bin` | NOT NULL | — | 复合 FK 组成列 | DB L335 | 【明确】 |
| `evidence_id` | `VARCHAR(64) ascii_bin` | NULL | NULL | 复合 FK 组成列 | DB L335「可空」 | 【明确】 |
| `claim_role` | `ENUM('primary','supporting')` | NOT NULL | — | — | DB L335 显式两值 | 【明确】 |
| `application_version_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L335 | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | DB L335 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(application_version_id, bullet_index, claim_id)`（L342）
- FK1 `(user_id, claim_id) → claims(user_id, claim_id)`（L337）
- FK2 `(user_id, evidence_id, claim_id) → claim_evidence(user_id, evidence_id, claim_id)`（L338，仅 evidence_id 非空时约束）
- FK3 `(user_id, application_version_id) → application_versions(user_id, id)`（L339）
- IDX `idx_version`、`idx_claim`、`idx_user`（L342）

**注意**：UQ **不含 `user_id`**——因 `application_version_id` 为全局唯一主键，语义安全；但若改为业务 ID 则须重审（记录，不修改）。

---

### 3.9 `jobs`（岗位）

**依据**：DB §2.9 L365-371。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L366 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L366 | 【明确】 |
| `source_platform` | `VARCHAR(32)` | NOT NULL | — | UQ 组成列 | 无原文 | 【候选】 |
| `source_job_id` | `VARCHAR(128)` | NULL | NULL | UQ 组成列 | 无原文。手动导入可能无平台 ID → 可空【候选】 | 【候选】 |
| `canonical_url` | `VARCHAR(1024)` | NULL | NULL | — | 无原文（URL 可能长） | 【候选】 |
| `dedupe_key` | `VARCHAR(255)` | NOT NULL | — | UQ 组成列 | 无原文（去重键构成规则见 JP，但**长度/算法未定** → Q-12） | 【候选】 |
| `raw_payload` | `JSON` | NULL | NULL | — | DB L366 显式「JSON 原始」 | 【明确】 |
| `title` | `VARCHAR(255)` | NOT NULL | — | — | 无原文 | 【候选】 |
| `company` | `VARCHAR(255)` | NOT NULL | — | — | DB L366「VARCHAR 标准化公司名」——**类型明确、长度未定** | 【候选】 |
| `company_normalized` | `VARCHAR(255)` | NULL | NULL | idx | 无原文（用于去重与 idx_company_normalized） | 【候选】 |
| `location` | `VARCHAR(255)` | NULL | NULL | — | 无原文 | 【候选】 |
| `salary_text` | `VARCHAR(255)` | NULL | NULL | — | 无原文（原文为文本而非数值，符合"薪资以文本呈现"的设计） | 【候选】 |
| `jd_text` | `MEDIUMTEXT` | NULL | NULL | — | 无原文；JD 可能超 64KB → MEDIUMTEXT【候选】 | 【候选】 |
| `jd_text_hash` | `CHAR(64) ascii_bin` | NULL | NULL | — | G-T9 | 【候选】 |
| `lifecycle_status` | `ENUM('active','closed','unknown')` | NOT NULL | — | idx | DB L366 显式三值 | 【明确】 |
| `first_seen` | `DATETIME` | NOT NULL | — | — | 语义为时间；字段名非 `_at` 但应为 DATETIME【候选】 | 【候选】 |
| `last_seen` | `DATETIME` | NOT NULL | — | — | 同上 | 【候选】 |
| `source_url` | `VARCHAR(1024)` | NULL | NULL | — | DB L366（MVP 手动导入来源） | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |
| `updated_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【待决】Q-02 |
| `deleted_at` | `DATETIME` | NULL | NULL | — | L368「软删除：是」 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, source_platform, source_job_id)`（L368）—— **注意**：`source_job_id` 若可空，MySQL 唯一索引允许多 NULL，故多条"无平台 ID"的岗位可共存；若业务要求"同平台必唯一"则需确认（Q-13）
- `UNIQUE(user_id, dedupe_key)`（L368）
- `idx_user_status`、`idx_user_dedupe`、`idx_company_normalized`（L368）
- `FK (user_id) → users(id)`
- **D.2 已删除字段（禁止再建）**：`company_id`、`user_edited_fields`（L367）

---

### 3.10 `job_field_provenance`（岗位字段级来源）

**依据**：DB §2.7c L344-353。**生成列方案是本表核心**。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L345 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK | DB L345 | 【明确】 |
| `job_id` | `BIGINT` | NOT NULL | — | FK；索引/UQ 组成列 | DB L345 | 【明确】 |
| `field_name` | `VARCHAR(128)` | NOT NULL | — | UQ 组成列 | **上限由生成列反推**：`current_field VARCHAR(128)`（L347）→ `field_name` 必须 ≤128；原文未直接声明，标记【候选】 | 【候选】 |
| `field_value_text` | `TEXT` | NOT NULL | — | — | 原文只写字段名 | 【候选】 |
| `source_type` | `ENUM('platform','user_edit','ai_inferred')` | NOT NULL | — | — | DB L345 显式三值 | 【明确】 |
| `source_ref` | `VARCHAR(512)` | NULL | NULL | — | DB L345「MVP 存 source_platform/source_url」→ 需容纳 URL | 【候选】 |
| `version_no` | `INT` | NOT NULL | — | UQ 组成列 | DB L352 | 【明确】 |
| `changed_at` | `DATETIME` | NOT NULL | — | — | DB L345 | 【明确】 |
| `changed_by` | 【待决】 | NULL | NULL | — | 原文只写字段名；应为 `BIGINT`(user_id) 还是 `VARCHAR`(system/worker 标识) **无依据** | 【待决】Q-14 |
| `is_current` | `TINYINT(1)` | NOT NULL | 1 | 生成列输入 | 原文 `(BOOL)`；MySQL 中 BOOL = TINYINT(1)；默认值无原文 → `DEFAULT 1`【候选】 | 【候选】 |
| `current_field` | `VARCHAR(128) GENERATED ALWAYS AS (IF(is_current=1, field_name, NULL)) STORED` | — | 生成 | `uk_current` 组成列 | DB L347 **逐字明确** | 【明确】 |

**约束（原文明确）**：
- `UNIQUE KEY uk_current (job_id, current_field)`（L348）
- `UNIQUE(job_id, field_name, version_no)`（L352）
- `KEY idx_job`、`KEY idx_user`（L352）
- `FK (user_id) → users(id)`、`FK (job_id) → jobs(id)`

**语义（原文明确）**：历史行 `is_current=0` → `current_field=NULL` → 唯一索引允许多 NULL；当前行 `is_current=1` → `current_field=field_name` → 同 `(job_id, field_name)` 仅一行 current（L349）。**事务内"先置旧 0 再插新 1"**（L350）。

---

### 3.11 `job_matches`（匹配结果）

**依据**：DB §2.11 L378-381。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L379 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L379 | 【明确】 |
| `job_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L379 | 【明确】 |
| `resume_version_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L379 | 【明确】 |
| `score_total` | `DECIMAL(6,3)` | NOT NULL | — | — | 原文只写字段名；分数范围/精度无依据（加权 Fraction 之和？） → 【待决】Q-15 | 【待决】 |
| `dim_scores` | `JSON` | NULL | NULL | — | DB L379 显式 | 【明确】 |
| `verdict` | 【待决】 | NOT NULL | — | idx | 原文只写 `verdict`，**无任何取值** | 【待决】Q-16 |
| `reasons` | `JSON` | NULL | NULL | — | DB L379 | 【明确】 |
| `gaps` | `JSON` | NULL | NULL | — | DB L379 | 【明确】 |
| `hard_gates` | `JSON` | NULL | NULL | — | DB L379 | 【明确】 |
| `model_version` | `VARCHAR(64)` | NOT NULL | — | UQ 组成列 | 无原文（版本串一般 ASCII） | 【候选】 |
| `weight_config_version` | `VARCHAR(64)` | NOT NULL | — | UQ 组成列 | 无原文 | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, job_id, resume_version_id, model_version, weight_config_version)`（L380）
- `idx_user_job`、`idx_verdict`（L380）
- `FK (user_id)`、`FK (job_id)`、`FK (resume_version_id)` —— **均为单列**（见 §9 矩阵）

**索引长度风险**：该 UQ 含 5 列，其中 2 列为 `VARCHAR`。若按 utf8mb4 且长度偏大（如 255），组合键长可达 ~2KB，虽在 InnoDB DYNAMIC 3072 字节限内，但建议版本串使用 **ascii** 或压缩到 `VARCHAR(32)`（**候选，需批准**）。记录为 R-05。

---

### 3.12 `applications`（投递）

**依据**：DB §2.12 L383-388。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L384 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L384 | 【明确】 |
| `job_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L384 | 【明确】 |
| `resume_version_id` | `BIGINT` | NULL | NULL | FK | DB L384 | 【明确】 |
| `status` | `ENUM('drafted','reviewed','approved','user_action_required','completed','failed','withdrawn')` | NOT NULL | — | idx | DB L384 显式 7 值 | 【明确】 |
| `applied_at` | `DATETIME` | NULL | NULL | idx | 投递前（drafted）无投递时间 → 可空【候选】 | 【候选】 |
| `source` | `ENUM('manual','user_reported')` | NOT NULL | — | — | DB L384 显式两值 | 【明确】 |
| `completion_source` | `ENUM('user_reported','platform_verified')` | NULL | NULL | — | DB L384 显式两值 + 「MVP 仅 user_reported」 | 【明确】 |
| `completion_note` | `TEXT` | NULL | NULL | — | DB L384 | 【候选】 |
| `failure_reason` | `VARCHAR(512)` | NULL | NULL | — | DB L384 | 【候选】 |
| `notes` | `TEXT` | NULL | NULL | — | DB L384 | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |
| `updated_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【待决】Q-02 |
| `deleted_at` | `DATETIME` | NULL | NULL | — | L387「软删除：是」 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, job_id)`（L386）—— **业务含义：同一用户同一岗位仅一条投递记录**（业务不变量，见 §11 附录）
- `UNIQUE(user_id, id)`（L386，供子表复合 FK）
- `idx_user_status`、`idx_applied_at`（L386）
- `FK (user_id)`、`FK (job_id)`、`FK (resume_version_id)`
- **D.2 已删除字段**：`content_hash`（唯一真相源在 `application_versions.content_hash`，L385）—— **禁止再建**

---

### 3.13 `application_versions`（投递内容版本）

**依据**：DB §2.13 L390-395。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L391 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L391 | 【明确】 |
| `application_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L391 | 【明确】 |
| `version_no` | `INT` | NOT NULL | — | UQ 组成列 | DB L391 | 【明确】 |
| `kind` | `ENUM('resume','cover','greeting','reply')` | NOT NULL | — | UQ 组成列 | DB L391 显式四值 | 【明确】 |
| `content_json` | `JSON` | NOT NULL | — | — | DB L391 | 【明确】 |
| `content_hash` | `CHAR(64) ascii_bin` | NOT NULL | — | 审批一致性比对 | G-T9；**审批 `content_hash` 必须与之等值**（L414） | 【候选】 |
| `cause` | 【待决】 | NOT NULL | — | — | 原文只写 `cause(ENUM)`，**无取值**；L464 只提到操作名为 refine/regenerate/用户编辑 | 【待决】Q-17 |
| `generator` | `VARCHAR(64)` | NULL | NULL | — | DB L391 | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, application_id, id)`（L392，供 approvals 三元组 FK）
- `UNIQUE(user_id, id)`（L392）
- `UNIQUE(application_id, kind, version_no)`（L392）
- `KEY idx_app (application_id)`（L394）
- `FK (user_id, application_id) → applications(user_id, id)` —— 注意：原文 L391 写"FK user_id, application_id"，但**未显式写出复合形式**；L410 只说 applications 需有 `UNIQUE(user_id,id)` 以供 approvals 引用。**本表自身是否用复合 FK 指向 applications 需确认** → Q-18

---

### 3.14 `approvals`（审批）

**依据**：DB §2.16 L407-473。**业务规则最复杂的一张表**，规格见 §11。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L408 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L408 | 【明确】 |
| `application_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L408 | 【明确】 |
| `application_version_id` | `BIGINT` | NOT NULL | — | 复合 FK 组成列 | DB L408 | 【明确】 |
| `content_type` | `ENUM('resume','cover','greeting','reply')` | NOT NULL | — | UQ 组成列 | DB L408「ENUM 与 application_versions.kind 对齐」→ 4 值与 kind 同 | 【明确】 |
| `content_hash` | `CHAR(64) ascii_bin` | NOT NULL | — | — | G-T9；必须与 version 等值（L414） | 【候选】 |
| `version_no` | `INT` | NOT NULL | — | UQ 组成列 | DB L408 | 【明确】 |
| `status` | `ENUM('drafted','reviewed','approved','voided','consumed')` | NOT NULL | — | idx | DB L408 显式 5 值 | 【明确】 |
| `approved_at` | `DATETIME` | NULL | NULL | — | 未批准时为空 → 可空【候选】 | 【候选】 |
| `approved_by` | 【待决】 | NULL | NULL | — | 原文只写字段名；`BIGINT`(user_id) 或 `VARCHAR`(actor 标识) 无依据 | 【待决】Q-19 |
| `consumed_at` | `DATETIME` | NULL | NULL | 原子消费条件 | DB L408/L438 | 【明确】 |
| `expires_at` | `DATETIME` | NULL | NULL | 原子消费条件 | DB L408（"可空"由 L440 `expires_at IS NULL OR ...` 反证） | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(application_id, content_type, version_no)`（L471）
- `idx_user_status`（L471）
- FK1 `(user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)`（L411）
- FK2 `(user_id, application_id) → applications(user_id, id)`（L412）

**缺口**：本表**无 `UNIQUE(user_id, id)`**——原文未要求（无子表引用它），但若后续 `action_logs` 需引用审批则要补（记录，不修改）。

---

### 3.15 `action_logs`（审计）

**依据**：DB §2.17 L475-479。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L476 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L476 | 【明确】 |
| `action` | `VARCHAR(64)` | NOT NULL | — | — | 无原文。已知取值形态：`claim_confirm`/`claim_modify`/`claim_reject`/`approval_consume`（L305/L442） | 【候选】 |
| `entity_type` | `VARCHAR(32)` | NOT NULL | — | idx 组成列 | 已知取值形态：`claim`（L305-306） | 【候选】 |
| `entity_id` | 【待决】 | NOT NULL | — | idx 组成列 | L305 用 `<claim.id>`（BIGINT），但若审计其他业务 ID 需 VARCHAR → **类型待决** | 【待决】Q-20 |
| `before_json` | `JSON` | NULL | NULL | — | DB L476 | 【候选】 |
| `after_json` | `JSON` | NULL | NULL | — | DB L476 | 【候选】 |
| `content_hash` | `CHAR(64) ascii_bin` | NULL | NULL | — | DB L476（G-T9） | 【候选】 |
| `ip` | `VARCHAR(45)` | NULL | NULL | — | DB L476（IPv6 最长为 45 字符） | 【候选】 |
| `user_agent` | `VARCHAR(512)` | NULL | NULL | — | DB L476 | 【候选】 |
| `created_at` | `DATETIME` | NOT NULL | — | idx | DB L476 + `idx_user_time` | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, id)`（L477，供 `claim_evidence.confirmation_log_id` 复合 FK）
- `idx_user_time`、`idx_entity`（L478）
- `FK (user_id) → users(id)`
- **禁止**记录密码/token/隐私正文（L479，属应用层规范，DB 无法约束）

---

### 3.16 `ai_tasks`（异步任务）

**依据**：DB §2.19 L485-581。**类型信息最完整的一张表**（多处显式写长度/默认值）。

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | DB L486 | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK；UQ 组成列 | DB L486 | 【明确】 |
| `task_type` | 【待决】 | NOT NULL | — | — | 原文只写 `task_type`，**无取值**；SA L362 只提"INSERT ai_tasks(task_type,...)" | 【待决】Q-21 |
| `status` | `ENUM('queued','running','completed','completed_with_errors','failed','interrupted')` | NOT NULL | `'queued'`？ | idx | DB L486 显式 6 值（**取值【明确】**）；**默认值原文未写**（示例 SQL 显式设 `status='queued'`）→ 默认值未定致整列标记为候选，见 **Q-40** | 【候选】 |
| `idempotency_key` | `VARCHAR(128)` | NOT NULL | — | UQ 组成列 | DB L487 `UQ(user_id, idempotency_key)`；长度无原文 | 【候选】 |
| `payload_json` | `JSON` | NULL | NULL | — | DB L486 | 【候选】 |
| `result_json` | `JSON` | NULL | NULL | — | DB L486 | 【候选】 |
| `retry_count` | `INT` | NOT NULL | `0` | — | DB L486 **显式**「INT NOT NULL DEFAULT 0」，取值 0~3 | 【明确】 |
| `error_code` | `VARCHAR(64)` | NULL | NULL | — | DB L486 | 【候选】 |
| `started_at` | `DATETIME` | NULL | NULL | — | DB L486；领取时 `COALESCE(started_at, NOW())`（L494） | 【明确】 |
| `finished_at` | `DATETIME` | NULL | NULL | — | DB L486 | 【明确】 |
| `locked_by` | `VARCHAR(64)` | NULL | NULL | — | DB L486 **显式**「VARCHAR(64)」 | 【明确】 |
| `lease_until` | `DATETIME` | NULL | NULL | idx | DB L486 | 【明确】 |
| `lease_generation` | `BIGINT` | NOT NULL | `0` | — | DB L486 **显式**「BIGINT NOT NULL DEFAULT 0」 | 【明确】 |
| `next_retry_at` | `DATETIME` | NULL | NULL | idx | DB L486 **显式**「DATETIME NULL」 | 【明确】 |
| `version` | 【待决】 | NULL | NULL | — | DB L486「version(乐观锁，可选)」→ **可选字段，是否建列待决** | 【待决】Q-22 |
| `created_at` | `DATETIME` | NOT NULL | — | — | G-T8 | 【明确】 |

**约束（原文明确）**：
- `UNIQUE(user_id, idempotency_key)`（L487）
- `idx_user_status`、`idx_lease(lease_until)`、`idx_retry(next_retry_at)`（L487）
- `FK (user_id) → users(id)`

**状态机约束**：**DB 层无 CHECK**，全部靠 SQL 的 `WHERE` 条件（L490-524）。`retry_count` 的 0~3 边界、状态迁移合法性**均无 CHECK**，属应用层（见 §11.4 分层说明）。

---

### 3.17 `ai_request_nonces`（HMAC 防重放）

**依据**：DB §2.19b L583-587；SA §6.6 L303-318。**E.1-B 标记为阻断，核心是主键长度未定。**

| 字段 | 类型 | NULL | 默认 | 键 | 依据 | 状态 |
|---|---|---|---|---|---|---|
| `nonce` | 【待决】 | NOT NULL | — | **PK**（同时即防重放 UQ） | 原文「PK nonce(VARCHAR 唯一)」，**无长度**；SA L261 称「nonce 为 UUID 小写十六进制」→ 候选 `CHAR(32) ascii_bin`（无连字符）或 `CHAR(36) ascii_bin`（带连字符） | 【待决】Q-23 |
| `user_id` | `BIGINT` | NOT NULL | — | — | DB L584 | 【明确】 |
| `created_at` | `DATETIME` | NOT NULL | — | idx | DB L584-585 | 【明确】 |

**约束（原文明确）**：
- `PRIMARY KEY (nonce)` —— 同时实现 `UQ(nonce)`（L584）
- `KEY idx_created_at (created_at)`（L585）
- **`FK (user_id) → users(id)`：原文未写**。是否加 FK 取决于"FastAPI 是否直连本表"（L587 待决策）——**待决** Q-24
- **无软删除**（L585）

**清理策略（原文明确）**：定时删除 `created_at` 超过 **10 分钟**的记录（L585、SA L317）。

---

### 3.18 `user_sessions`（用户会话）—— 可直接落地

**依据**：ADR-002 §2 给出**完整且可执行**的 `CREATE TABLE`。本规格逐字转录，不做任何修改。

| 字段 | 类型 | NULL | 默认 | 键 | 状态 |
|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL | AUTO_INCREMENT | PK | 【明确】 |
| `user_id` | `BIGINT` | NOT NULL | — | FK→`users(id)`；UQ 组成列 | 【明确】 |
| `family_id` | `CHAR(36) ascii_bin` | NOT NULL | — | UQ 组成列 | 【明确】 |
| `refresh_token_hash` | `CHAR(64) ascii_bin` | NOT NULL | — | UK | 【明确】 |
| `token_version` | `INT` | NOT NULL | `0` | UQ 组成列 | 【明确】 |
| `family_expires_at` | `DATETIME` | NOT NULL | — | — | 【明确】 |
| `issued_at` | `DATETIME` | NOT NULL | — | — | 【明确】 |
| `expires_at` | `DATETIME` | NOT NULL | — | idx 组成列 | 【明确】 |
| `last_used_at` | `DATETIME` | NULL | NULL | — | 【明确】 |
| `rotated_from_id` | `BIGINT` | NULL | NULL | 自引用复合 FK | 【明确】 |
| `device_label` | `VARCHAR(64)` | NULL | NULL | — | 【明确】 |
| `user_agent_hash` | `CHAR(64) ascii_bin` | NULL | NULL | — | 【明确】 |
| `ip_hash` | `CHAR(64) ascii_bin` | NULL | NULL | — | 【明确】 |
| `revoked_at` | `DATETIME` | NULL | NULL | idx 组成列 | 【明确】 |
| `revoke_reason` | `VARCHAR(32)` | NULL | NULL | — | 【明确】（取值：rotated/logout/reuse_detected/admin） |
| `created_at` | `DATETIME` | NOT NULL | — | — | 【明确】 |

**约束（ADR-002 逐字）**：
- `PRIMARY KEY (id)`
- `UNIQUE KEY uk_session_hash (refresh_token_hash)`
- `UNIQUE KEY uk_session_scope (user_id, family_id, id)` —— 供自引用复合外键
- `UNIQUE KEY uk_session_version (user_id, family_id, token_version)`
- `KEY idx_session_user (user_id, revoked_at)`
- `KEY idx_session_user_family (user_id, family_id, expires_at)`
- `CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES users(id)`
- `CONSTRAINT fk_session_prev FOREIGN KEY (user_id, family_id, rotated_from_id) REFERENCES user_sessions (user_id, family_id, id) **ON DELETE RESTRICT ON UPDATE RESTRICT**`
- `ENGINE=InnoDB`

> **本表是全 18 张中唯一不需要任何【候选】即可写 DDL 的表**——因为 ADR-002 给了完整语句。

---

## 4. 主键、唯一键与索引汇总

### 4.1 唯一键总表（含复合键列序要求）

| 表 | 唯一键 | 列序是否受外键约束 | 依据 |
|---|---|---|---|
| `users` | `(email)` | — | DB L206 |
| `user_profiles` | `(user_id)` | — | DB L212 |
| `resumes` | `(user_id, file_sha256)`、`(user_id, id)` | `(user_id,id)` 被 2 处引用 | DB L220 |
| `resume_versions` | `(resume_id, version_no)`、`(user_id, id)`、`[(user_id,resume_id,version_no)]` | `(user_id,id)` 被引用 | DB L226-228 |
| `claims` | 6 项（见 §3.6） | UQ4/UQ5 列序**被外键严格约束** | DB L245-253 |
| `claim_evidence` | 4 项（见 §3.7） | UQ2/UQ3 列序**被外键严格约束** | DB L324-330 |
| `generation_claim_refs` | `(application_version_id, bullet_index, claim_id)` | 无 | DB L342 |
| `jobs` | `(user_id, source_platform, source_job_id)`、`(user_id, dedupe_key)` | 无 | DB L368 |
| `job_field_provenance` | `(job_id, current_field)`（生成列）、`(job_id, field_name, version_no)` | 无 | DB L348/L352 |
| `job_matches` | `(user_id, job_id, resume_version_id, model_version, weight_config_version)` | 无 | DB L380 |
| `applications` | `(user_id, job_id)`、`(user_id, id)` | `(user_id,id)` 被 2 处引用 | DB L386 |
| `application_versions` | `(user_id, application_id, id)`、`(user_id, id)`、`(application_id, kind, version_no)` | 前两个被 approvals 引用 | DB L392 |
| `approvals` | `(application_id, content_type, version_no)` | 无 | DB L471 |
| `action_logs` | `(user_id, id)` | 被 `claim_evidence` 引用 | DB L477 |
| `ai_tasks` | `(user_id, idempotency_key)` | 无 | DB L487 |
| `ai_request_nonces` | `(nonce)` = PK | 无 | DB L584 |
| `user_sessions` | `(refresh_token_hash)`、`(user_id, family_id, id)`、`(user_id, family_id, token_version)` | 前二者参与 FK | ADR-002 §2 |

### 4.2 索引总表

| 表 | 索引（原文明确） |
|---|---|
| `users` | — |
| `user_profiles` | `idx_user(user_id)` |
| `job_preferences` | **原文未列**（Q-08） |
| `resumes` | `idx_user`、`idx_parse_status` |
| `resume_versions` | `idx_resume` |
| `claims` | `idx_user_type`、`idx_status`、`idx_family(user_id, claim_family_id)` |
| `claim_evidence` | `idx_claim`、`idx_resume_version`、`idx_user`、`idx_superseded`、`idx_family` |
| `generation_claim_refs` | `idx_version`、`idx_claim`、`idx_user` |
| `jobs` | `idx_user_status`、`idx_user_dedupe`、`idx_company_normalized` |
| `job_field_provenance` | `idx_job`、`idx_user`（+ `uk_current`） |
| `job_matches` | `idx_user_job`、`idx_verdict` |
| `applications` | `idx_user_status`、`idx_applied_at` |
| `application_versions` | `idx_app` |
| `approvals` | `idx_user_status` |
| `action_logs` | `idx_user_time`、`idx_entity` |
| `ai_tasks` | `idx_user_status`、`idx_lease(lease_until)`、`idx_retry(next_retry_at)` |
| `ai_request_nonces` | `idx_created_at` |
| `user_sessions` | `idx_session_user`、`idx_session_user_family` |

> 索引的**列顺序**原文仅在少数处明确（如 `idx_family(user_id, claim_family_id)`、`idx_session_user_family`）。其余为**单列索引**或名称已含语义，风险低。

---

## 5. 外键与复合外键

### 5.1 复合外键清单（6 组父键 + 使用处）

| # | 子表 → 父表 | 父表所需唯一键 | 语义 | 依据 |
|---|---|---|---|---|
| FK-C1 | `resume_versions(user_id, resume_id)` → `resumes(user_id, id)` | `resumes UNIQUE(user_id, id)` | 版本属该用户的该简历 | DB L182/L229 |
| FK-C2 | `claim_evidence(user_id, resume_version_id)` → `resume_versions(user_id, id)` | `resume_versions UNIQUE(user_id, id)` | 证据锚定的版本同用户 | DB L183/L264 |
| FK-C3 | `claim_evidence(user_id, claim_id, claim_family_id)` → `claims(user_id, claim_id, claim_family_id)` | `claims UNIQUE(user_id, claim_id, claim_family_id)` | 证据 family 与版本 family 一致（**DB 强制**） | DB L184/L263 |
| FK-C4 | `claim_evidence(user_id, confirmation_log_id)` → `action_logs(user_id, id)` | `action_logs UNIQUE(user_id, id)` | 确认记录同用户 | DB L185/L265 |
| FK-C5 | `claim_evidence(user_id, claim_family_id, superseded_by_evidence_id)` → `claim_evidence(user_id, claim_family_id, evidence_id)` | `claim_evidence UNIQUE(user_id, claim_family_id, evidence_id)` | 替代目标**同用户、同 family、可跨版本** | DB L186/L277 |
| FK-C6 | `claims(user_id, claim_family_id, supersedes_id)` → `claims(user_id, claim_family_id, id)` | `claims UNIQUE(user_id, claim_family_id, id)` | 替代链同用户同 family | DB L187/L255 |
| FK-C7 | `generation_claim_refs(user_id, claim_id)` → `claims(user_id, claim_id)` | `claims UNIQUE(user_id, claim_id)` | 引用同用户版本 | DB L337 |
| FK-C8 | `generation_claim_refs(user_id, evidence_id, claim_id)` → `claim_evidence(user_id, evidence_id, claim_id)` | `claim_evidence UNIQUE(user_id, evidence_id, claim_id)` | 证据与 claim 同时匹配 | DB L338 |
| FK-C9 | `generation_claim_refs(user_id, application_version_id)` → `application_versions(user_id, id)` | `application_versions UNIQUE(user_id, id)` | 版本同用户 | DB L339 |
| FK-C10 | `approvals(user_id, application_id, application_version_id)` → `application_versions(user_id, application_id, id)` | `application_versions UNIQUE(user_id, application_id, id)` | 版本属该 app 且同 user（**强于两条二元 FK**） | DB L411 |
| FK-C11 | `approvals(user_id, application_id)` → `applications(user_id, id)` | `applications UNIQUE(user_id, id)` | app 同用户 | DB L412 |
| FK-C12 | `user_sessions(user_id, family_id, rotated_from_id)` → `user_sessions(user_id, family_id, id)` | `user_sessions UNIQUE(user_id, family_id, id)` | 轮换前驱同 family 同用户 | ADR-002 |

> **列序铁律**：MySQL 要求被引用列是某索引的**最左前缀**且**顺序一致**。上表"父表所需唯一键"的列序即为 DDL 中 UQ 的**必写列序**，不得调换。

### 5.2 单列外键清单

| 表 | 单列外键 |
|---|---|
| `user_profiles` | `user_id` |
| `job_preferences` | `user_id` |
| `resumes` | `user_id`（+ `current_version_id` 待决） |
| `claims` | `user_id` |
| `claim_evidence` | `user_id`、`(确认记录已复合)` |
| `generation_claim_refs` | `user_id` |
| `jobs` | `user_id` |
| `job_field_provenance` | `user_id`、`job_id` |
| `job_matches` | `user_id`、`job_id`、`resume_version_id` |
| `applications` | `user_id`、`job_id`、`resume_version_id` |
| `application_versions` | `user_id`+`application_id`（复合形式待决 Q-18） |
| `approvals` | `user_id` |
| `action_logs` | `user_id` |
| `ai_tasks` | `user_id` |
| `ai_request_nonces` | `user_id`（是否加 FK 待决 Q-24） |
| `user_sessions` | `user_id` |

### 5.3 删除/更新行为

**原文只有一处明确**：`user_sessions.fk_session_prev` = `ON DELETE RESTRICT ON UPDATE RESTRICT`（ADR-002 §2）。

其余 **17 张表的全部外键均未规定**删除/更新行为 → **全局待决 G-01**。

> **事实陈述（非决策）**：MySQL InnoDB 在**未显式声明**时，外键默认行为等价于 `RESTRICT`（`NO ACTION` 同义）。因此"不写"与"写 RESTRICT"在运行结果上等价，但**在 DDL 可读性与审计上不等价**。是否显式写出，需在 G-01 中一并决定。
> **本规格不推荐任何 CASCADE/SET NULL 组合**——是否存在"删用户即级联删 claims"的合规要求属业务决策，D.2.4 未涉及。

---

## 6. CHECK 与生成列

### 6.1 `claim_evidence` 的 4 项 CHECK（原文明确"落地方式"）

| # | 语义 | 原文表述 | 表达式草案（**非迁移脚本，供审查**） | 状态 |
|---|---|---|---|---|
| CHK-1 | `resume_excerpt` → `confirmation_log_id` 必须为 NULL | DB L273 | `CHECK (evidence_type <> 'resume_excerpt' OR confirmation_log_id IS NULL)` | 【明确-语义】/【候选-表达式】 |
| CHK-2 | `user_statement` → `confirmation_log_id` 必须非 NULL | DB L273 | `CHECK (evidence_type <> 'user_statement' OR confirmation_log_id IS NOT NULL)` | 【明确-语义】/【候选-表达式】 |
| CHK-3 | `resume_excerpt` → `resume_version_id` NOT NULL **且 locator 非空** | DB L322 | `CHECK (evidence_type <> 'resume_excerpt' OR (resume_version_id IS NOT NULL AND <locator 非空条件>))` | 【明确-语义】/**【待决】locator 非空** |
| CHK-4 | `user_statement` → `resume_version_id IS NULL` **且** `statement_source` 非空 | DB L322、CV L99 | `CHECK (evidence_type <> 'user_statement' OR (resume_version_id IS NULL AND statement_source IS NOT NULL))` | 【明确-语义】/【候选-表达式】 |
| CHK-5 | `supporting_doc` → `doc_key` 非空 | DB L322 | `CHECK (evidence_type <> 'supporting_doc' OR doc_key IS NOT NULL)` | 【明确-语义】/【候选-表达式】 |
| CHK-6 | 禁止自指 | DB L280 | `CHECK (superseded_by_evidence_id IS NULL OR superseded_by_evidence_id <> evidence_id)` | 【明确-语义】/【候选-表达式】 |

> 原文将 CHK-1/2 与 CHK-3/4/5 分两处描述，本规格合并为 6 条（原文 §2.7 的"CHECK 约束"行把 5 个条件压缩成 3 句）。**条目数差异不代表冲突**，实现时应合并为 5 条（CHK-3 与 CHK-4 各自内含两个条件）。

### 6.2 locator 的"非空"语义（E.1-B 高风险 H1，本章重点）

**问题**：原文要求 `resume_excerpt` 的 `locator` 非空（DB L322），但 `locator` 是 `JSON` 列。MySQL 中 JSON 的 `NULL` 与 JSON 空对象 `{}` 是**两种不同状态**：

| 值 | `locator IS NOT NULL` | 语义是否满足"四要素齐备" |
|---|---|---|
| SQL `NULL` | false → 拒绝 | 满足（被拒） |
| `'{}'`（空对象） | **true → 通过** | **不满足（漏放）** |
| `'null'`（JSON null 字面量） | true → 通过 | 不满足 |
| `'{"page":1}'` | true → 通过 | 不满足（缺 3 个键） |

**结论**：`locator IS NOT NULL` **不足以**表达"四要素非空"。需额外条件。

**候选方案对比（不冻结选择）**：

| 方案 | 表达式 | 强度 | 兼容性 | 风险 |
|---|---|---|---|---|
| **L-A** | `JSON_LENGTH(locator) >= 4` | 弱（只保证键数 ≥4，不保证键名） | MySQL 5.7+ 支持 | 可用 `{"a":1,"b":2,"c":3,"d":4}` 绕过 |
| **L-B** | `JSON_CONTAINS_PATH(locator, 'all', '$.page', '$.paragraph', '$.char_start', '$.char_end')` | **强（保证四个键均存在）** | MySQL 5.7+ 支持；8.0.16+ 可作 CHECK | 不校验 value 类型/范围 |
| **L-C** | L-B + `JSON_TYPE(JSON_EXTRACT(locator,'$.page')) = 'INTEGER'` ×4 | 最强 | 同上 | 表达式长、可读性差 |
| **L-D** | 仅应用层校验，DB 只保证 `IS NOT NULL` | 最弱 | — | 违背"DB 强制"取向（DB L263 明确偏好 DB 强制） |

> **本规格倾向 L-B**（在"DB 强制"与"可读性"间平衡），但**不代为决定**——需确认：① locator 的键名是否严格为 `page/paragraph/char_start/char_end`（CV L63 与 DB L266 一致）；② 是否允许 `page` 为 null（PDF 无页码场景）。→ **Q-25**

**生成列可行性**：若 L-B 用于 CHECK，MySQL 8.4.13 **支持在 CHECK 中使用 `JSON_CONTAINS_PATH`**（该函数自 5.7 起为确定性的、非 `NOW()` 类函数）。**E.1-B 已实测该版本支持 CHECK；但具体函数在 CHECK 中的行为需在首次迁移时验证**（R-03）。

### 6.3 生成列唯一索引（`job_field_provenance`）

| 项 | 内容 | 依据 |
|---|---|---|
| 生成列 | `current_field VARCHAR(128) GENERATED ALWAYS AS (IF(is_current=1, field_name, NULL)) STORED` | DB L347（逐字） |
| 唯一索引 | `UNIQUE KEY uk_current (job_id, current_field)` | DB L348 |
| 为何不用部分索引 | **MySQL 8 全系不支持 `UNIQUE ... WHERE`**，与最低版本无关 | DB L346 |
| 多 NULL 语义 | MySQL 唯一索引允许多个 NULL → 历史行不受限 | DB L349 |
| 依赖 | `field_name` 必须 ≤128（否则生成列截断/报错）→ **G-02** | 推导 |
| `STORED` vs `VIRTUAL` | 原文明确 `STORED`（唯一索引可用 VIRTUAL，但原文选定 STORED） | DB L347 |

---

## 7. 枚举值清单

### 7.1 逐字段枚举状态

| # | 表.字段 | 取值 | 依据 | 状态 |
|---|---|---|---|---|
| E-1 | `claims.claim_type` | `skill` / `experience` / `education` / `project` / `achievement` / `certification` | CV L35 | **【明确】** |
| E-2 | `claims.source_type` | `resume_parsed` / `user_provided` / `ai_extracted` | DB L244、CV L38 | **【明确】** |
| E-3 | `claims.verification_status` | `verified` / `needs_review` / `rejected` | DB L244、CV L39 | **【明确】** |
| E-4 | `claim_evidence.evidence_type` | `resume_excerpt` / `user_statement` / `supporting_doc` | DB L266 | **【明确】** |
| E-5 | `claim_evidence.statement_source` | `onboarding` / `manual_edit` / `review_queue` | DB L266（明确删 `confirmation_chat`） | **【明确】** |
| E-6 | `generation_claim_refs.claim_role` | `primary` / `supporting` | DB L335 | **【明确】** |
| E-7 | `resume_versions.source` | `parse` / `user_edit` / `ai_tailored` | DB L224 | **【明确】** |
| E-8 | `jobs.lifecycle_status` | `active` / `closed` / `unknown` | DB L366 | **【明确】** |
| E-9 | `job_field_provenance.source_type` | `platform` / `user_edit` / `ai_inferred` | DB L345 | **【明确】** |
| E-10 | `applications.status` | `drafted` / `reviewed` / `approved` / `user_action_required` / `completed` / `failed` / `withdrawn` | DB L384 | **【明确】** |
| E-11 | `applications.source` | `manual` / `user_reported` | DB L384 | **【明确】** |
| E-12 | `applications.completion_source` | `user_reported` / `platform_verified`（MVP 仅用前者） | DB L384 | **【明确】** |
| E-13 | `application_versions.kind` | `resume` / `cover` / `greeting` / `reply` | DB L391 | **【明确】** |
| E-14 | `approvals.content_type` | 与 `kind` 对齐 → 同上 4 值 | DB L408/L413 | **【明确】** |
| E-15 | `approvals.status` | `drafted` / `reviewed` / `approved` / `voided` / `consumed` | DB L408 | **【明确】** |
| E-16 | `ai_tasks.status` | `queued` / `running` / `completed` / `completed_with_errors` / `failed` / `interrupted` | DB L486 | **【明确】** |
| E-17 | `user_sessions.revoke_reason` | `rotated` / `logout` / `reuse_detected` / `admin` | ADR-002 §2 注释 | **【明确】** |
| **E-18** | `users.status` | — | **无任何依据** | **【待决】Q-03** |
| **E-19** | `resumes.parse_status` | — | **无任何依据** | **【待决】Q-09** |
| **E-20** | `application_versions.cause` | — | 仅知操作名 refine/regenerate/user_edit | **【待决】Q-17** |
| **E-21** | `job_matches.verdict` | — | **无任何依据** | **【待决】Q-16** |
| **E-22** | `ai_tasks.task_type` | — | **无任何依据** | **【待决】Q-21** |
| E-23 | `job_preferences.remote_pref` | — | 无依据（且形态未定：ENUM？JSON？） | **【待决】Q-07** |

**统计**：17 个已明确 + 6 个待决 = 23 个枚举/状态型字段。**6 个待决项必须在写 DDL 前解决**，否则该列无法定义。

### 7.2 MySQL `ENUM` vs `VARCHAR + CHECK` 对比（**不代为选择**）

| 维度 | `ENUM` | `VARCHAR(n) + CHECK` |
|---|---|---|
| 存储 | 1–2 字节内部编码 | 字符串字节 |
| 非法值 | 插入非枚举值：严格模式下报错（`ERROR 1265`），非严格模式静默存空串 | CHECK 拒绝（8.0.16+ 强制） |
| 加值 | `ALTER TABLE ... MODIFY` 需重建表（8.0 起部分场景可 INSTANT，但追加值位置影响） | 仅改 CHECK（也需 ALTER，但无类型变更） |
| 读可读性 | `SELECT` 直接返回字符串 | 直接返回字符串 |
| 排序 | 按**内部编号**而非字典序（易踩坑） | 按排序规则字典序 |
| 与 Java 映射 | MyBatis/JPA 需 `@Enumerated(STRING)` 或 TypeHandler | 天然 String |
| 与 `D.2.4` 的表述 | 原文多处直接写 `ENUM`（如 DB L244/L266/L335/L384/L391/L408/L486） | 原文未提 |
| 迁移可逆性 | 改值集较痛 | 较灵活 |
| 空串陷阱 | `ENUM` 允许 `''`（错误值） | CHECK 可排除 |

**事实**：D.2.4 **在 7 处显式写了 `ENUM`**，但在 `approvals.content_type` 处只写"ENUM 与 kind 对齐"。因此**沿用 ENUM 是"遵循原文"的最小偏差方案**；改为 VARCHAR+CHECK 属**偏离原文的技术决策**，需明确批准。

> 本规格**建议**（非决定）：**沿用 `ENUM`**，理由是原文 7 处显式指定、且 Java 侧可用 `@Enumerated(STRING)` 对齐；但**排序陷阱**（按内部编号）必须写入开发规范（避免 `ORDER BY status` 得到非预期顺序）。→ **Q-27** 请裁决。

---

## 8. 建表依赖关系与迁移边界

### 8.1 依赖拓扑（L0–L4）

```
L0  users                                    ← 无外键依赖（根）
     │
L1   ├─ user_sessions        (→ users)
     ├─ user_profiles        (→ users)
     ├─ job_preferences      (→ users)
     ├─ resumes              (→ users)                    ※ current_version_id 暂不建 FK（§12）
     ├─ jobs                 (→ users)
     ├─ action_logs          (→ users)
     ├─ ai_tasks             (→ users)
     └─ ai_request_nonces    (→ users)                    ※ 是否建 FK 待决 Q-24
     │
L2   ├─ resume_versions      (→ resumes[复合], users)
     ├─ claims               (→ users, self[复合 supersedes])
     ├─ job_field_provenance (→ jobs, users)
     ├─ job_matches          (→ jobs, resume_versions, users)
     └─ applications         (→ jobs, resume_versions, users)
     │
L3   ├─ claim_evidence       (→ claims[复合], resume_versions[复合], action_logs[复合], self[复合])
     └─ application_versions (→ applications, users)
     │
L4   ├─ generation_claim_refs(→ claims, claim_evidence, application_versions)
     └─ approvals            (→ applications[复合], application_versions[复合])
```

**与 RM §4.1「S1–S5」的一致性**：拓扑分层与路线图的建表顺序**完全一致**（E.1-B 已核对），无矛盾。

### 8.2 循环依赖检查

| 潜在循环 | 是否成立 | 处理 |
|---|---|---|
| `claims.supersedes_id` → `claims` | **自引用**（同表） | MySQL 允许；同一 `CREATE TABLE` 内声明即可（无需后置 ALTER） |
| `claim_evidence.superseded_by_evidence_id` → `claim_evidence` | **自引用** | 同上 |
| `user_sessions.rotated_from_id` → `user_sessions` | **自引用** | 同上（ADR-002 已示范） |
| **`resumes.current_version_id` ↔ `resume_versions.resume_id`** | **跨表双向** | **唯一真实循环** → §12 专项决策 |
| 其他 | 无 | — |

### 8.3 迁移边界建议

| 版本 | 内容 | 理由 |
|---|---|---|
| **`V1`** | 17 张 MVP 表（按 L0→L4 顺序，`resumes.current_version_id` 视 §12 决策可能不含 FK） | 一个原子批次，保证 17 张表同时可用 |
| **`V2`** | `user_sessions` | **独立 ADR-002 语义**，与认证模块同批交付；且不阻塞 V1 |
| `V3+` | B 阶段表 | 后续阶段 |

**依赖说明**：`V2` 依赖 `users`（`V1` 已建），顺序正确。若选择"V1 与 V2 合并"亦可，但会削弱 ADR-002 的独立性——属**待确认**（Q-28）。

---

## 9. 多租户完整性矩阵

**背景**：E.1-B 发现 **10 张表仅有单列 `user_id` FK**，DB 无法阻止"A 用户的子行挂 B 用户的父行"（如 A 的 application 指向 B 的 job）。

### 9.1 逐行矩阵（子表 → 父表）

| # | 子表 | 父表 | 当前 FK | 是否要求同 `user_id` | 建议复合 FK | 依据 | 判定 |
|---|---|---|---|---|---|---|---|
| M-1 | `resume_versions` | `resumes` | **已是复合** `(user_id, resume_id)` | 是 | 已有 | DB L229 | **DB 已保证** |
| M-2 | `claim_evidence` | `claims` | **已是复合** 三列 | 是 | 已有 | DB L263 | **DB 已保证** |
| M-3 | `claim_evidence` | `resume_versions` | **已是复合** | 是 | 已有 | DB L264 | **DB 已保证** |
| M-4 | `claim_evidence` | `action_logs` | **已是复合** | 是 | 已有 | DB L265 | **DB 已保证** |
| M-5 | `claims` | `claims`(super) | **已是复合** | 是 | 已有 | DB L255 | **DB 已保证** |
| M-6 | `claim_evidence` | `claim_evidence`(super) | **已是复合** | 是 | 已有 | DB L277 | **DB 已保证** |
| M-7 | `generation_claim_refs` | `claims` | **已是复合** | 是 | 已有 | DB L337 | **DB 已保证** |
| M-8 | `generation_claim_refs` | `claim_evidence` | **已是复合** | 是 | 已有 | DB L338 | **DB 已保证** |
| M-9 | `generation_claim_refs` | `application_versions` | **已是复合** | 是 | 已有 | DB L339 | **DB 已保证** |
| M-10 | `approvals` | `application_versions` | **已是复合** | 是 | 已有 | DB L411 | **DB 已保证** |
| M-11 | `approvals` | `applications` | **已是复合** | 是 | 已有 | DB L412 | **DB 已保证** |
| **M-12** | `job_field_provenance` | `jobs` | **单列 `job_id`** | 是 | `(user_id, job_id) → jobs(user_id, id)` | 需 `jobs UNIQUE(user_id,id)`（**当前无**） | **DB 未保证** → 待决 Q-29 |
| **M-13** | `job_matches` | `jobs` | **单列** | 是 | `(user_id, job_id)` | 同上 | **DB 未保证** → Q-29 |
| **M-14** | `job_matches` | `resume_versions` | **单列** | 是 | `(user_id, resume_version_id)`（父键已存在） | DB L227 已有 `resume_versions UNIQUE(user_id,id)` | **DB 未保证但可补** → Q-30 |
| **M-15** | `applications` | `jobs` | **单列** | 是 | `(user_id, job_id)` | 需 `jobs UNIQUE(user_id,id)` | **DB 未保证** → Q-29 |
| **M-16** | `applications` | `resume_versions` | **单列** | 是 | `(user_id, resume_version_id)` | 父键已有 | **DB 未保证但可补** → Q-30 |
| **M-17** | `application_versions` | `applications` | **单/复合未明**（L391 写"FK user_id, application_id"） | 是 | `(user_id, application_id) → applications(user_id, id)`（父键已有） | DB L386 | **待明确** → Q-18 |
| **M-18** | `job_field_provenance` | `users` | 单列 | 是 | 无需复合（`users` 是根，无 user_id 列） | — | 可接受 |
| **M-19** | `ai_request_nonces` | `users` | **无 FK** | 是 | 待决 | — | **DB 未保证** → Q-24 |

### 9.2 必须由 DB 保证 vs 只能由服务层保证

| 类别 | 关系 | 理由 |
|---|---|---|
| **必须 DB 保证（建议补）** | M-12/M-13/M-15（经 `jobs`） | `job_id` 是用户可任意指定的整数；若只靠服务层 `WHERE user_id`，一旦某条代码路径漏加条件即可写入跨租户引用。且 `jobs` 已有 `id` PK，补 `UNIQUE(user_id,id)` 代价极低（仅多一个二级索引） |
| **可 DB 保证（父键已就绪，零成本）** | M-14/M-16/M-17 | `resume_versions`、`applications` 均已存在 `UNIQUE(user_id,id)`，改为复合 FK **不新增索引** |
| **只能服务层保证** | `claims.confidence ≠ 真实性`、环形替代链、`approvals.content_type = kind`、状态机合法性、`retry_count` 边界、`locator` 键值类型 | DB 无法跨行表达或跨表比对（详见 §11.4） |
| **待决策** | M-19（nonce 是否加 FK） | 取决于 FastAPI 是否直连该表 |

> **不默认"所有表都要复合 FK"**：`user_profiles`/`job_preferences`/`resumes`/`jobs`/`action_logs`/`ai_tasks` 的 `user_id` 指向 `users(id)`，`users` 无 `user_id` 列，**复合形式无意义**。

---

## 10. Claims / Evidence 规格（核心差异化模块）

### 10.1 三级身份关系

| 层 | 字段 | 稳定性 | 唯一性约束 | 作用 |
|---|---|---|---|---|
| 逻辑事实 | `claim_family_id` | **永不变** | 与 `version_no` 组 `UNIQUE(user_id, claim_family_id, version_no)` | 替代链归属域；跨版本追溯 |
| 版本 | `claim_id` | 每版不同 | `UNIQUE(user_id, claim_id)` | 生成内容/证据引用**具体版本** |
| 版本序号 | `version_no` | 每版 +1 | 同上复合 UQ | 同 family 内排序 |

**修改语义（原文强制）**：修改 = **新建一行**（新 `claim_id`、`version_no+1`、同 `claim_family_id`、`supersedes_id` 指向旧版 `id`），**旧行永不覆盖或删除**（DB L257）。→ 因此 `claims` 是**只追加表**，`updated_at` 仅反映"核验状态变更"（Q-02 需确认）。

### 10.2 Claim 与 Evidence 的 1:N

- 关系基数：`claims(单版本) 1 : N claim_evidence`（按**版本**计，DB L324）。
- DB 保证：`claim_evidence(user_id, claim_id, claim_family_id) → claims(...)` 三列复合 FK，**同时**保证"证据属于该用户 + 该版本存在 + family 一致"（DB L263）。
- **无 Evidence 的 Claim 不得 verified、不得进入生成引用链**（DB L323）：**程序层**（Verifier T6）强制，DB 不表达。这是**已知的 DB 缺口**，不是缺陷——因为"至少一条未失效证据"是聚合条件，DB 无法在 INSERT claim 时校验。

### 10.3 `resume_excerpt` 的必填字段

| 字段 | 要求 | 依据 |
|---|---|---|
| `resume_version_id` | **NOT NULL**（CHECK） | DB L322、CV L63 |
| `locator` | **非空四要素**（page/paragraph/char_start/char_end） | DB L266、CV L63 |
| `file_sha256` | 与 `resumes.file_sha256` 对应，用于"证据锚定原文文件" | CV L63/L139 |
| `confirmation_log_id` | **必须 NULL** | DB L273 |
| `evidence_text` | 逐字原文（不得模型改写） | DB L193、L266 |

> **注意**：`file_sha256` 是 `claim_evidence` 的列，与 `resumes.file_sha256` **冗余存储**——目的是"证据自证锚点"，即使原简历被软删也能校验。**是否加 CHECK 保证两值相等**：跨表无法用 CHECK → **只能服务层或触发器**（Q-31）。

### 10.4 `user_statement` 的 NULL 约束

| 字段 | 要求 | 依据 |
|---|---|---|
| `resume_version_id` | **必须 NULL**（CHECK） | DB L322、CV L99 |
| `statement_source` | **非 NULL**，取值 `onboarding`/`manual_edit`/`review_queue` | DB L266 |
| `confirmation_log_id` | **必须非 NULL** | DB L273 |
| `evidence_text` | 用户陈述原文（非空） | CV L99（"evidence_text 非空"） |
| `stated_at` | 语义应非空（陈述时间） | 推导，Q-32 |

**创建时序（原文强制，DB L294-321）**：① 提交陈述只建 `claims`（`needs_review`，**无 evidence 行**）→ ② 确认时同一事务内 ②a `action_logs` → ②b `claim_evidence` → ②c 条件 `UPDATE claims SET verified`。

### 10.5 `locator` 的 JSON 非空语义

见 §6.2。**结论**：`IS NOT NULL` 不足，推荐 `JSON_CONTAINS_PATH(... 'all', 四个键)`，待 Q-25 确认键名与空值策略。

### 10.6 `file_sha256` 格式与长度

| 项 | 值 | 状态 |
|---|---|---|
| 算法 | SHA-256 | 【明确-语义】（名称即算法） |
| 编码 | hex 小写（与 ADR-002 `refresh_token_hash CHAR(64)` 同类惯例一致） | 【候选】 |
| 类型 | `CHAR(64) CHARACTER SET ascii COLLATE ascii_bin` | 【候选】G-T9 |
| NULL | `resumes` 中 NOT NULL；`claim_evidence` 中 NULL（仅 `resume_excerpt`/`supporting_doc` 需要） | 【候选】 |

> **文档冲突 D-01**：CV L63/L66 写 `supporting_doc` 使用 **`doc_sha256`**，而 DB L266 只列 **`file_sha256`**、无 `doc_sha256`。**本规格以 DB §2.7（"字段以 database-design 为准"，CV L26 自己也这么声明）为准，统一用 `file_sha256`**；若需区分文档哈希，应新增列而非改名 → **Q-33**。

### 10.7 CHECK 的完整表达式

见 §6.1 表（CHK-1 ~ CHK-6）。**5 个业务条件合并为 5 条 CHECK**（CHK-3 内含两子条件、CHK-4 内含两子条件）：

```
CHK-1: evidence_type <> 'resume_excerpt' OR confirmation_log_id IS NULL
CHK-2: evidence_type <> 'user_statement' OR confirmation_log_id IS NOT NULL
CHK-3: evidence_type <> 'resume_excerpt' OR (resume_version_id IS NOT NULL AND <L-B 表达式>)
CHK-4: evidence_type <> 'user_statement' OR (resume_version_id IS NULL AND statement_source IS NOT NULL)
CHK-5: evidence_type <> 'supporting_doc' OR doc_key IS NOT NULL
CHK-6: superseded_by_evidence_id IS NULL OR superseded_by_evidence_id <> evidence_id
```

**MySQL 8.4.13 生效性**：E.1-B 已实测 `VERSION() >= 8.0.16` → CHECK **强制生效**；`JSON_CONTAINS_PATH` 为确定性函数，可入 CHECK（**首次迁移须实测**，R-03）。

---

## 11. Approvals 规格

### 11.1 内容哈希

| 项 | 值 | 状态 |
|---|---|---|
| 类型 | `CHAR(64) ascii_bin` | 【候选】G-T9 |
| 语义 | **必须等于** `application_versions.content_hash`（审批时校验；不等 → 内容已变更 → 拒绝 + 置 `voided`） | 【明确】DB L414 |
| 唯一真相源 | `application_versions.content_hash`（`applications` 不再存 hash） | 【明确】DB L385 |

### 11.2 `consumed_at` 单次消费语义

| 层 | 保证方式 | 强度 |
|---|---|---|
| **DB 约束** | **无 CHECK/UK 可表达"仅一次"**（`consumed_at IS NULL` 是行状态，非跨行唯一） | 无 |
| **事务 + 原子 UPDATE** | `WHERE ... status='approved' AND consumed_at IS NULL AND content_hash=:expectedHash AND (expires_at IS NULL OR expires_at>NOW())`；`affected==1` 才算成功 | **实际保证**（DB L431-445） |
| **服务层** | 前置 `SELECT ... FOR UPDATE` 校验 + `affected==0 → 409` | 辅助 |

> **关键结论**：单次消费**不由 schema 保证**，而由"9 项 WHERE 条件的原子 UPDATE + 事务"保证。因此**存储过程/乐观锁缺失时，任何绕过该 UPDATE 的代码路径都能重复消费**——这是**架构约束**，不是 DDL 能解决的问题。

### 11.3 内容变化后审批失效

| 场景 | 机制 | 层 |
|---|---|---|
| 内容更新（refine/regenerate/用户编辑） | 同一事务：`applications FOR UPDATE` → INSERT 新 version → `UPDATE approvals SET status='voided' WHERE ... application_version_id=:oldVer AND status IN ('drafted','reviewed','approved')` | **事务**（DB L464） |
| 消费时发现 hash 不符 | 拒绝 + 置 `voided` | **服务层 + 原子 UPDATE** |
| 已 `consumed` 的审批 | **不允许 voided**（历史凭证），只新增 version + 新 drafted 审批 | **服务层**（DB L468） |

### 11.4 9 项原子消费条件的分层归属（**禁止混淆**）

| # | 条件 | DB 约束 | 事务保证 | 服务层保证 |
|---|---|---|---|---|
| 1 | `id = :approvalId` | PK | — | 参数 |
| 2 | `user_id = :uid` | FK + 索引 | — | **TenantContext 注入**（禁止前端传） |
| 3 | `application_id = :appId` | 复合 FK | 父行锁 | — |
| 4 | `application_version_id = :verId` | 复合 FK | 版本行锁 | — |
| 5 | `content_type = :versionKind` | **无**（ENUM 存在但无跨表 CHECK） | — | **Java 比对 + 进 WHERE** |
| 6 | `status = 'approved'` | ENUM 限定合法值，**不限定当前值** | — | 进 WHERE |
| 7 | `consumed_at IS NULL` | **无**（可重复写入？实际上 UPDATE 会改它） | — | 进 WHERE |
| 8 | `content_hash = :expectedHash` | **无**（无法跨表比对） | — | **取出后比对 + 进 WHERE** |
| 9 | `expires_at IS NULL OR expires_at > NOW()` | **无** | — | 进 WHERE（防"校验通过→恰好过期"） |

> **TOCTOU 铁律（原文 L458）**：任一条件只在 Java 判断而不进 `WHERE`，就存在并发改写窗口。**9 项必须全部落在 UPDATE 的 WHERE 中**。

### 11.5 `completion_source` 允许值

| 值 | 含义 | MVP |
|---|---|---|
| `user_reported` | 用户自述"已投递"，UI 标注"未经平台验证" | **唯一使用** |
| `platform_verified` | 平台回执确认 | 第二阶段预留 |

**依据**：DB L384、L387。

### 11.6 `content_type` 与 `kind` 一致性

- **DB 层无强制**（无法跨表 CHECK）。原文明确"由服务层写入时校验 + **可选触发器**"（DB L413）。
- **本规格不提议触发器**（增加迁移复杂度与调试难度），建议**服务层校验 + 单测覆盖** → **Q-34**（是否接受"仅服务层"）。

### 11.7 `action_logs` 与审批历史

- MVP：`approval_history` **复用 `action_logs`**（DB L472），不单独建表。
- 记录点：`approval_consume`（L442）；审批创建/作废是否也写 log —— **原文未明确** → **Q-35**。

---

## 12. `resumes` ↔ `resume_versions` 循环外键决策记录

> **本节是决策记录（Decision Record），不是决策本身。** 七个问题逐项列出候选与影响，**最终选择留待审查**。

### 12.1 问题清单

| # | 问题 | 原文状态 |
|---|---|---|
| D1 | `resumes.current_version_id` 是否建外键？ | **未规定** |
| D2 | `resume_versions.resume_id` 是否建外键？ | **已规定**：复合 FK `(user_id, resume_id) → resumes(user_id, id)`（DB L229） |
| D3 | 两个约束能否同时存在？ | 见 12.3 |
| D4 | 是否需要复合外键保证版本属于正确 resume？ | **已规定需要**（DB L229，且为防跨用户） |
| D5 | 建表顺序与后置 ALTER 方案 | 见 12.4 |
| D6 | 删除/更新行为 | 见 12.5（G-01 子项） |
| D7 | 可接受的不变量缺口 | 见 12.6 |

### 12.2 三个候选方案

| 方案 | `resumes.current_version_id` | `resume_versions.resume_id` | 建表方式 | 不变量强度 |
|---|---|---|---|---|
| **方案 A（推荐候选）** | **不建 FK**（仅普通列 + 索引） | 建复合 FK（原文要求） | 单批 `V1` 顺序建表，无需 ALTER | 弱：无法阻止 `current_version_id` 指向他人/他简历的版本；**需服务层保证** |
| **方案 B** | 建复合 FK `(user_id, current_version_id) → resume_versions(user_id, id)` | 建复合 FK | **必须后置 ALTER**（先建两表 → 再 `ALTER TABLE resumes ADD CONSTRAINT`） | 强：DB 保证 current 版本属同用户；**但仍不保证"属于本简历"**（需三列 `(user_id, id, current_version_id) → resume_versions(user_id, resume_id, id)`，要求 `resume_versions UNIQUE(user_id, resume_id, id)` —— **原文无此唯一键**） |
| **方案 C** | 不建 FK，且**改由 `resume_versions` 的 `is_current` 标记**（不新增列，用查询 `MAX(version_no)`） | 建复合 FK | 单批，无 ALTER | 中：去掉冗余指针，`current_version_id` 列本身可**不建**（原文却明确列了该字段 → 偏离原文） |

### 12.3 两约束能否共存

- **技术上可以**：MySQL 允许双向跨表外键（各自引用对方的不同列），前提是两侧被引用列都有唯一索引。
- **建表顺序受限**：`resumes` 先建时，`resume_versions` 尚不存在 → `current_version_id` 的 FK **只能后置 ALTER**。
- **插入顺序受限**：新建 `resumes` 行时 `current_version_id` 必为 NULL（尚无版本）；插入 `resume_versions` 后再 `UPDATE resumes`。**这不是循环，但有"两阶段写"成本**（每次上传解析都要额外一次 UPDATE）。

### 12.4 建表顺序建议（若选方案 B）

> 以下代码块是**依赖顺序示意**，**不是迁移脚本**，语句不完备（缺列定义、缺 ENGINE/CHARSET、缺其余约束）。实际语句只能在 §12.7 决策与 §14 相关条目关闭后编写。

```
V1.1  CREATE TABLE resumes        (无 current_version_id FK)
V1.2  CREATE TABLE resume_versions(含 (user_id, resume_id) → resumes(user_id,id))
V1.3  ALTER TABLE resumes
        ADD CONSTRAINT fk_resumes_current
        FOREIGN KEY (user_id, current_version_id) REFERENCES resume_versions(user_id, id);
```
**风险**：`ALTER` 在 17 张表迁移中引入"中间态"（表已存在但约束未加）。若 `ALTER` 失败，需人工介入（Flyway 不支持 DDL 事务回滚，MySQL DDL 隐式提交）。→ **R-02**

### 12.5 删除/更新行为（D6）

| 关系 | 候选 | 理由 |
|---|---|---|
| `resume_versions → resumes` | `ON DELETE RESTRICT`（候选） | 版本不可删（L230）；简历软删，物理删应被阻止 |
| `resumes → resume_versions`（若方案 B） | `ON DELETE RESTRICT`（候选） | 防止删版本后 current 悬空；实际应先置 `current_version_id=NULL` |
| `ON UPDATE` | `RESTRICT`（候选） | 主键不自增改值，RESTRICT 最安全 |

> 全部属 **G-01** 子项，**需批准**。

### 12.6 可接受的不变量缺口（D7）

| 方案 | 缺口 | 是否可接受 |
|---|---|---|
| A | `current_version_id` 可能指向：(a) 不存在的 id；(b) 他人的 `resume_versions.id`；(c) 同一用户**另一份简历**的版本 | **(b)(c) 属跨租户/跨实体污染，不建议长期接受**；须服务层 `WHERE user_id` + 单测覆盖 |
| B | `current_version_id` 仍可能指向同用户**另一份简历**的版本（因缺三列 UQ） | 缺口缩小到"同用户跨简历"，风险显著降低 |
| C | 无冗余指针，无缺口；但需每次查询 `MAX(version_no)` 或额外 `is_current` 列 | 最干净，但偏离原文（原文明确有 `current_version_id` 字段） |

### 12.7 本规格立场

**不代为决定。** 倾向排序：**B > A > C**（B 保留原文字段且把风险压到最小；C 虽最干净但偏离已冻结字段清单）。
**但 B 需要新增 `resume_versions UNIQUE(user_id, resume_id, id)`**（原文无）——这是**新增唯一键**，属对 D.2.4 的补充，**必须批准**（Q-36）。

---

## 13. Flyway 与账号权限待决项

> 本节**只记录设计建议**，不安装依赖、不创建目录、不配置账号。

### 13.1 迁移账号与应用运行账号是否分离

| 方案 | 优点 | 缺点 | 状态 |
|---|---|---|---|
| **共用 `jobpilot` 账号**（现状：`ALL PRIVILEGES ON jobpilot.*`） | 零配置 | 应用进程持有 DDL 权限；一旦 SQL 注入可 DROP 表 | 现状 |
| **分离**：`jobpilot_migrate`（DDL）+ `jobpilot_app`（DML） | 最小权限原则 | 需两个凭据、两套 Compose 环境变量、Flyway 需独立 datasource | **建议（需批准）** |

**事实**：E.1-B 已实测 `jobpilot@%` 具 `ALL PRIVILEGES ON jobpilot.*` → **当前方案下运行账号具备 DDL 权限**。

### 13.2 运行账号是否需要 DDL 权限

| 场景 | 需要 DDL？ |
|---|---|
| Flyway 在应用启动时迁移（默认） | **需要**（同一 datasource） |
| Flyway 独立进程/任务迁移，应用只读 DML | 不需要（推荐目标态） |

→ **待决 Q-37**：是否允许"应用启动即迁移"（MVP 简便）还是"独立迁移步骤"（更安全）。

### 13.3 兼容性验证计划（**未实测，不假设兼容**）

| 项 | 待验证内容 | 验证方式（迁移前） |
|---|---|---|
| Flyway 12.4.0 × MySQL 8.4.13 | 官方支持矩阵是否含 8.4 | 查 Flyway 官方文档 + 首次 `flyway info` |
| Flyway 12.4.0 × Connector/J 26.10.0 | 驱动 API 兼容（`DatabaseType` 注册） | 首次启动观察 `flyway_schema_history` 创建 |
| `flyway-mysql` 模块是否必需 | 12.x 已拆分为 `flyway-mysql`（社区版 MySQL 支持） | 依赖树确认 |
| CHECK 约束在迁移中的保留 | Flyway 是否原样执行含 `CHECK`/生成列的 DDL | 首次迁移后 `SHOW CREATE TABLE` 比对 |

> **不写"已验证兼容"** —— 本轮未安装任何依赖，**兼容性属未验证项**。

### 13.4 版本门必须早于迁移执行（**架构级要求**）

| 事实 | 依据 |
|---|---|
| `DatabaseVersionGuard` 是 `ApplicationRunner` → **在 WebServer 启动后**执行 | E.1-A 实现（`implements ApplicationRunner`） |
| Flyway 在 **Bean 初始化阶段**执行迁移（`FlywayMigrationInitializer`）→ **早于** `ApplicationRunner` | Spring Boot 生命周期 |
| **结论** | **当前顺序下，迁移会在版本门之前执行** → ADR-003 的 fail-fast 语义被破坏（E.1-B 阻断项 B7，**仍未解决**） |

**候选修复路径（需批准，本阶段不实施）**：

| 方案 | 做法 | 影响 |
|---|---|---|
| **F-1（推荐候选）** | 把版本检查从 `ApplicationRunner` 改为 **`BeanFactoryPostProcessor` 或 `DataSource` 初始化的 `@PostConstruct`（在 Flyway 之前）**，或在 Flyway 之前用独立 JDBC 连接做断言 | 需重构 `DatabaseVersionGuard`（**改动 E.1-A 已验收代码，需授权**） |
| F-2 | 禁用 Flyway 自动迁移（`spring.flyway.enabled=false`），改由独立迁移步骤/任务执行 | 需新增运维步骤 |
| F-3 | Flyway 使用**独立 datasource**，其初始化前先跑版本断言 | 配置复杂度上升 |
| F-4 | 接受风险（首次迁移前人工确认版本） | 违背 ADR-003 fail-fast 精神 |

> **不允许把 `ApplicationRunner` 的检查误认为"迁移前检查"** —— 这是本节最重要的结论。

### 13.5 迁移与业务应用是否共用连接配置

- **建议共用 `spring.datasource`**（Flyway 默认复用），避免两套凭据漂移。
- **但若启用 §13.1 的账号分离，则必须独立配置** `spring.flyway.url/user/password`。
- 现状：`application.yml` 已有 `spring.datasource`（E.1-A），**Flyway 尚未引入**。

### 13.6 `flyway_schema_history` 表

| 项 | 内容 | 状态 |
|---|---|---|
| 表名 | 默认 `flyway_schema_history` | 默认值（未配置） |
| 位置 | `jobpilot` 库内 | 默认 |
| 权限 | 需 `CREATE` + `INSERT` + `SELECT` | 由迁移账号提供 |
| 现状 | **不存在**（E.1-B 实测 0 表） | — |
| 命名/前缀 | 原文未规定 → 默认 | **待确认 Q-38**（是否自定义 `table`） |

### 13.7 初次迁移失败恢复策略

| 场景 | 恢复 |
|---|---|
| 迁移中途失败（MySQL DDL 隐式提交，**不可回滚**） | ① 人工评估已执行部分；② `flyway repair` 修正 history；③ 手工回滚 DDL 或 **drop 库重建**（MVP 无数据，可接受） |
| 部分表已建 | 因 MVP 库为空，**最安全是 `DROP DATABASE jobpilot; CREATE DATABASE ...` 重来**（需授权） |
| 生产环境 | **必须先有备份 + 可回滚脚本**；MVP 不涉及 |

> **重要**：Flyway 社区版**不对 MySQL DDL 做事务回滚**。`V1` 若在第 12 张表失败，前 11 张表**已提交**。

### 13.8 环境差异化策略

| 环境 | 策略 | 状态 |
|---|---|---|
| 本地 Docker（当前） | 启动自动迁移，允许 `clean` | 建议 |
| 测试 | 同上 | 建议 |
| 生产 | **禁止自动迁移**，独立审批执行；禁止 `clean` | 建议 |

> `spring.flyway.clean-disabled=true` 是否在所有环境开启 → **待决 Q-39**（MVP 建议开）。

---

## 14. 未决问题清单

### 14.1 阻断级（不解决无法写 DDL）

| # | 问题 | 影响表 | 关联章节 |
|---|---|---|---|
| **Q-01** | `users.password_hash` 算法与长度（bcrypt/argon2id/scrypt） | `users` | §3.1 |
| **Q-03** | `users.status` 取值集 | `users` | §3.1 |
| **Q-05** | `user_profiles.years_experience` 存储形态 | `user_profiles` | §3.2 |
| **Q-06** | `job_preferences.salary_min` 单位/精度/类型 | `job_preferences` | §3.3 |
| **Q-07** | `job_preferences.remote_pref` 形态与取值 | `job_preferences` | §3.3 |
| **Q-09** | `resumes.parse_status` 取值集 | `resumes` | §3.4 |
| **Q-10** | `resumes.current_version_id` 是否建 FK（§12 方案 A/B/C） | `resumes` | §12 |
| **Q-15** | `job_matches.score_total` 精度 | `job_matches` | §3.11 |
| **Q-16** | `job_matches.verdict` 取值集 | `job_matches` | §3.11 |
| **Q-17** | `application_versions.cause` 取值集 | `application_versions` | §3.13 |
| **Q-21** | `ai_tasks.task_type` 取值集 | `ai_tasks` | §3.16 |
| **Q-23** | `ai_request_nonces.nonce` 长度（32 vs 36）与字符集 | `ai_request_nonces` | §3.17 |
| **Q-25** | `locator` 非空表达式（L-A/L-B/L-C/L-D）与键名确认 | `claim_evidence` | §6.2 |
| **Q-40** | `ai_tasks.status` 的 `DEFAULT`（原文未写；示例 SQL 显式赋 `'queued'`） | `ai_tasks` | §3.16 |
| **G-01** | 全部外键的 `ON DELETE`/`ON UPDATE` 行为 | 17 张表（`user_sessions` 已明确） | §5.3 |

### 14.2 高优先级（影响约束强度）

| # | 问题 | 影响 |
|---|---|---|
| **Q-29** | 是否给 `jobs` 补 `UNIQUE(user_id, id)` 并为 `job_field_provenance`/`job_matches`/`applications` 改复合 FK | 多租户 M-12/M-13/M-15 |
| **Q-30** | `job_matches.resume_version_id`、`applications.resume_version_id` 是否改复合 FK | M-14/M-16 |
| **Q-18** | `application_versions → applications` 是否用复合 FK | M-17 |
| **Q-24** | `ai_request_nonces` 是否加 `user_id` FK | M-19 |
| **Q-36** | 是否新增 `resume_versions UNIQUE(user_id, resume_id, id)`（方案 B 前提） | §12 |
| **Q-20** | `action_logs.entity_id` 类型（BIGINT vs VARCHAR） | 审计可扩展性 |
| **Q-19** | `approvals.approved_by` 类型 | §3.14 |
| **Q-14** | `job_field_provenance.changed_by` 类型 | §3.10 |

### 14.3 中优先级（一致性与运维）

| # | 问题 |
|---|---|
| **Q-02** | `updated_at` 是否全表添加（通用约定 vs 逐表清单冲突，**D-02**） |
| **Q-04** | `users.email` 大小写敏感性（`utf8mb4_0900_ai_ci` 不敏感 → 可能误判重） |
| **Q-08** | `job_preferences` 是否需 `idx_user` / `UNIQUE(user_id)` |
| **Q-11** | `claims.confidence` 是否加 `CHECK (confidence BETWEEN 0 AND 1)` |
| **Q-12** | `jobs.dedupe_key` 构成算法与长度 |
| **Q-13** | `jobs.source_job_id` 可空时 `UNIQUE` 的多 NULL 语义是否符合业务 |
| **Q-22** | `ai_tasks.version`（乐观锁，可选）是否建列 |
| **Q-27** | ENUM vs VARCHAR+CHECK 的最终选型（§7.2） |
| **Q-28** | `V1` 与 `V2` 是否合并 |
| **Q-31** | `claim_evidence.file_sha256` 与 `resumes.file_sha256` 一致性校验（触发器等） |
| **Q-32** | `claim_evidence.stated_at` 可空性 |
| **Q-33** | `doc_sha256` vs `file_sha256` 字段命名冲突（**D-01**） |
| **Q-34** | `approvals.content_type = kind` 是否接受"仅服务层校验" |
| **Q-35** | 审批创建/作废是否也写 `action_logs` |
| **G-02** | `field_name` 是否确认上限 128（受生成列约束） |
| **G-03** | 表级 `COLLATE` 是否逐表显式声明 |

### 14.4 Flyway / 运维

| # | 问题 |
|---|---|
| **Q-37** | 迁移账号与运行账号是否分离 |
| **Q-38** | `flyway_schema_history` 是否自定义表名 |
| **Q-39** | `clean-disabled` 是否全环境开启 |
| **B-07** | **版本门早于迁移的修复方案（F-1~F-4）** —— 属**架构阻断**，非字段问题 |

### 14.5 已发现的文档内部不一致（**不修改原文，仅记录**）

| # | 不一致 | 位置 A | 位置 B | 本规格处理 |
|---|---|---|---|---|
| **D-01** | `supporting_doc` 的文档哈希字段名 | CV L66 写 `doc_sha256` | DB L266 只有 `file_sha256` | 以 DB 为准（CV 自述"字段以 database-design 为准"），→ Q-33 |
| **D-02** | `updated_at` | DB L203 通用约定要求 | §2.1/§2.3/§2.4/§2.5 等字段清单未列 | 标记待决 → Q-02 |
| **D-03** | `claim_evidence.stated_at` 可空性 | DB L266 列了字段 | 未说 NULL 还是 NOT NULL | → Q-32 |
| **D-04** | `job_preferences` 索引 | §2.2 有 `idx_user` | §2.3 无 | → Q-08 |
| **D-05** | E.1-B 分类计数 6+9+3+1=19 | E.1-B §二 | 基线 18 | 已判定为笔误（§2.2） |
| **D-06** | `claims` 是否需 CHECK（confidence 0–1） | DB 未提 | 数值语义要求 0–1 | → Q-11 |
| **D-07** | `approvals` 无 `UNIQUE(user_id, id)` | 原文未要求 | 未来若需被引用会缺父键 | 记录，不补 |

---

## 15. 规格成熟度与后续验收标准

### 15.1 逐表成熟度（按 §3 字段状态统计）

| 表 | 字段数 | 【明确】 | 【候选】 | 【待决】 | 可否写 DDL |
|---|---|---|---|---|---|
| `users` | 7 | 3 | 2 | 2 | **否**（Q-01/Q-03） |
| `user_profiles` | 9 | 5 | 3 | 1 | **否**（Q-05） |
| `job_preferences` | 9 | 7 | 0 | 2 | **否**（Q-06/Q-07） |
| `resumes` | 11 | 4 | 4 | 3 | **否**（Q-09/Q-10） |
| `resume_versions` | 8 | 7 | 1 | 0 | **可**（仅 `content_hash` 长度待批） |
| `claims` | 15 | 11 | 3 | 1 | **接近**（`updated_at` + `claim_text` 长度） |
| `claim_evidence` | 18 | 12 | 6 | 0 | **接近**（字段已齐，**约束级**的 locator 表达式见 Q-25） |
| `generation_claim_refs` | 8 | 8 | 0 | 0 | **可** |
| `jobs` | 21 | 6 | 14 | 1 | **否**（14 个长度全为候选） |
| `job_field_provenance` | 12 | 7 | 4 | 1 | **否**（Q-14） |
| `job_matches` | 13 | 9 | 2 | 2 | **否**（Q-15/Q-16） |
| `applications` | 14 | 9 | 4 | 1 | **接近**（`updated_at` + 文本列长度） |
| `application_versions` | 10 | 7 | 2 | 1 | **否**（Q-17） |
| `approvals` | 13 | 10 | 2 | 1 | **接近**（Q-19） |
| `action_logs` | 11 | 3 | 7 | 1 | **否**（Q-20） |
| `ai_tasks` | 17 | 10 | 5 | 2 | **否**（Q-21/Q-40） |
| `ai_request_nonces` | 3 | 2 | 0 | 1 | **否**（Q-23） |
| `user_sessions` | 16 | 16 | 0 | 0 | **可（完整 DDL 已存在）** |
| **合计** | **215** | **136** | **59** | **20** | **3/18 可写** |

> 统计口径：`awk` 按 §3 各表字段行的**状态列**最后一格计数（不含 `claims.valid_until`——该行为"【明确-排除】"，MVP 不建列）。三项相加 136+59+20 = 215，与字段总数一致。
> **20 个字段待决 + 59 个候选 = 79 个属性需人工确认**；其中 20 个待决是**硬阻断**（无值可填），59 个候选是**待批准**（有值但需签字）。

### 15.2 后续验收标准（进入 DDL 编写前必须全部满足）

| # | 标准 | 判定方式 |
|---|---|---|
| A-1 | §14.1 的 **15 项阻断级问题全部关闭** | 逐项书面答复 |
| A-2 | **G-01（FK 删除/更新行为）** 有全局策略 | 一份策略表 |
| A-3 | §14.2 的 8 项高优先级有结论（**Q-29/Q-30 决定是否补复合 FK**） | 逐项答复 |
| A-4 | **Q-27（ENUM vs VARCHAR）** 明确选型 | 单项裁决 |
| A-5 | **B-07（版本门早于迁移）** 有批准的修复方案 | 方案选择 |
| A-6 | 本文件状态由 `0.1-draft` 升级为 `1.0-approved` | 文档版本号变更 |
| A-7 | 批准后**不修改 D.2.4**；所有补充仅在本文档与迁移脚本中体现 | 哈希校验 |

### 15.3 建议的推进顺序

| 步 | 动作 | 产出 |
|---|---|---|
| 1 | 审查者逐项裁决 §14.1（15 项） | 批注后的本文档 |
| 2 | 裁决 G-01 全局 FK 策略 | §5.3 定稿 |
| 3 | 裁决 §14.2（8 项，含复合 FK 补强） | §9 矩阵定稿 |
| 4 | 裁决 Q-27（ENUM 选型） | §7 定稿 |
| 5 | 批准 B-07 修复方案（涉及 Guard 重构，需单独授权） | 方案文档 |
| 6 | 本文档升级 `1.0-approved` | 可写 `V1`/`V2` |
| 7 | 编写 `V1`（17 表）+ `V2`（user_sessions） | 迁移脚本（另阶段授权） |

### 15.4 本规格**未做**的事（明确声明）

- 未修改 D.2.4 任何文件（哈希一致）；
- 未修改 ADR-001/002/003；
- 未修改任何 Java/YAML/XML/Compose/Dockerfile；
- 未安装 Flyway 依赖、未创建 `db/migration`、未创建任何 `.sql`；
- 未执行任何 DDL/DML/Flyway 命令；
- 未修改数据库、账号、权限；
- 未启停任何容器；
- 未执行 Git 写操作；
- 未读取 `.env`；
- 未触碰 NLP 项目与 8080 端口。

---

*本文档由 E.1-B2 阶段生成，状态 `0.1-draft`，等待人工逐项批准。批准前不得作为迁移依据。*

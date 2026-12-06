# E.7-C-R1 报告 — 迁移 SQL 最终静态验收材料

- 阶段：E.7-C-R1（**全只读**：不修改代码/迁移/测试，不创建备份，不执行 Maven、Docker、SQL、Flyway）
- 时间：2026-11-29
- 用途：为人工审查提供 V16–V18 完整 SQL 原文、父键与既有定义原文、逐条复合外键核验结果

---

## 〇、本轮只读声明（先行）

| 项 | 状态 |
|---|---|
| 修改任何文件（V1–V18 / Java / 测试 / 配置） | **未修改** |
| 创建备份 | **未创建**（沿用既有 `backups/`，未新增目录） |
| 执行 Maven 构建或测试 | **未执行** |
| 启动 Docker / Compose / Spring Boot | **未启动** |
| 连接 MySQL / 执行 SQL / 执行 Flyway | **未执行** |
| 创建或修改 `.env` | **未执行** |
| 进入 E.7-D | **未进入** |

本轮唯一写入 = 本报告文件。

---

## 一、基线保护核验

### 1.1 Git 分支与工作区状态

```
$ git branch --show-current
main

$ git log --oneline
fatal: your current branch 'main' does not have any commits yet

$ git ls-files | wc -l
0

$ git status --short
?? .env.example
?? .gitattributes
?? .gitignore
?? ai/
?? docker-compose.yml
?? docs/
?? nginx/
?? scripts/
?? server/
?? web/
```

**结论**：`main` 分支、**零提交**、全部文件未跟踪（与 E.7-A/B/C 记录一致）。因此 `git diff` 不可用，文件级对账一律走 SHA-256 + `backups/` 基线。

### 1.2 E.7-C 报告存在性

```
$ ls -la docs/reports/E.7-C*.md
-rw-r--r-- 1 22530 197609 12160 Nov 29 16:26 docs/reports/E.7-C-decisions-and-flyway-implementation-report.md

$ ls docs/reports/E.7-C-migration-static-validation-report.md
ls: cannot access ...: No such file or directory

$ ls docs/reports/E.7-C-approved-decisions-implementation-report.md
ls: cannot access ...: No such file or directory
```

**如实结论**：E.7-C 实际只产出了 **1 份合并报告**（`E.7-C-decisions-and-flyway-implementation-report.md`，12,160 字节）。本轮任务书中点名的两份报告**从未存在**，不得按不存在的文件"补摘要"。详见 §三。

### 1.3 V1–V18 迁移文件实际存在情况（18 个，无 V19+）

```
$ ls server/src/main/resources/db/migration/*.sql | wc -l
18
$ ls .../migration | grep -E "^V(19|[2-9][0-9])"
NONE
```

| 文件 | 字节 | SHA-256 |
|---|---:|---|
| V1__create_users.sql | 1985 | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` |
| V2__create_user_sessions.sql | 2709 | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` |
| V3__create_user_profiles.sql | 2809 | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` |
| V4__create_resumes.sql | 3837 | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` |
| V5__create_resume_versions.sql | 3313 | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` |
| V6__alter_resumes_add_current_version_fk.sql | 2349 | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` |
| V7__create_jobs.sql | 5046 | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` |
| V8__create_job_field_provenance.sql | 3669 | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` |
| V9__create_job_matches.sql | 2790 | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` |
| V10__alter_jobs_add_user_id_unique.sql | 869 | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` |
| V11__alter_job_matches_decisions.sql | 3448 | `50c8575e67f9495a6b6dda96b1c70c5626f3b0c22a4f5b3ad9d439241358ff55` |
| V12__create_action_logs.sql | 3381 | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` |
| V13__create_claims.sql | 5387 | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` |
| V14__create_claim_evidence.sql | 7950 | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` |
| V15__create_applications.sql | 2178 | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` |
| **V16__create_application_versions.sql** | **3177** | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` |
| **V17__create_generation_claim_refs.sql** | **2835** | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` |
| **V18__create_approvals.sql** | **3672** | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` |

V16/V17/V18 三个哈希与 E.7-C 报告 §八 记录**逐字符一致**，证明自 E.7-C 以来未被改动。

### 1.4 版本号唯一性（静态）

`V1…V18` 连续、无缺号、无重号、无 `V19+`。既有测试 `E7CMigrationStaticCheckTest` 亦按**数值**排序校验（而非文件名字典序，避免 V10 排到 V2 之前）。

---

## 二、三份新迁移完整 SQL 原文

> 下列代码块为**逐字复制**自磁盘文件（含注释），非摘要。

### 2.1 `V16__create_application_versions.sql`（3,177 B；`b6b98e2d…2b115d`）

```sql
-- ============================================================================
-- V16: application_versions（投递内容版本）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.13（DB §2.13 L390-395）
-- 已批准裁决：
--   · Q-17（本阶段落地）：cause ENUM('create','user_edit','refine','regenerate')
--       cause = 材料版本产生的**业务动作**；generator = 生成实现/来源标识。
--       二者语义独立、不得混用（不得把生成器标识写进 cause）。
--   · Q-18（本阶段落地）：复合外键 (user_id, application_id) → applications(user_id, id)。
--       父键：V15 已建 uk_applications_user_row (user_id, id)。
--       语义：版本只能挂到"同用户自己的申请"下，跨用户挂接在数据库层不可能。
--
-- 未裁决项的处理（不擅自补充规则）：
--   · 全局 G-01（FK 的 ON DELETE/ON UPDATE 行为）未裁决 → **不显式声明**，
--     使用 MySQL 默认 RESTRICT（与 V1–V15 一致，不擅自引入级联删除）。
--   · content_json 的结构（纯文本如何编码）属实现细节，不在本迁移内约束。
--
-- 索引与列序（ddl-spec §5.1「列序铁律」：被引用列必须是某索引最左前缀且顺序一致）：
--   · uk_appver_user_app_row (user_id, application_id, id)
--       → 供 approvals 三元组 FK (user_id, application_id, application_version_id) 使用（FK-C10）
--   · uk_appver_user_row (user_id, id)
--       → 供 generation_claim_refs FK (user_id, application_version_id) 使用（FK-C9）
--   · uk_appver_app_kind_no (application_id, kind, version_no)  → 业务唯一（同一申请同类材料版本号唯一）
--   · idx_app (application_id)
--
-- 执行前置：Flyway 引擎（E.7-C 已接入 spring-boot-starter-flyway + flyway-mysql）；
--           迁移前必须完成数据库备份（见 E.7-B 备份方案）。
-- 本文件仅静态编写，未在任何环境执行。
-- ============================================================================

CREATE TABLE application_versions (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    application_id  BIGINT       NOT NULL,
    version_no      INT          NOT NULL,
    kind            ENUM('resume','cover','greeting','reply') NOT NULL,
    content_json    JSON         NOT NULL,
    content_hash    CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cause           ENUM('create','user_edit','refine','regenerate') NOT NULL,
    generator       VARCHAR(64)  NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_appver_user_app_row (user_id, application_id, id),
    UNIQUE KEY uk_appver_user_row (user_id, id),
    UNIQUE KEY uk_appver_app_kind_no (application_id, kind, version_no),
    KEY idx_app (application_id),
    CONSTRAINT fk_appver_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### 2.2 `V17__create_generation_claim_refs.sql`（2,835 B；`c2dd81bc…8bc1d2b`）

```sql
-- ============================================================================
-- V17: generation_claim_refs（生成内容 → 事实追溯）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.8（DB §2.7b L334-342）
-- 本表无待决项（Q 系列不涉及），字段/约束按冻结规格落地。
--
-- 父键前置（均已在既有迁移中建立，本迁移不新增父表索引）：
--   · FK-C7  claims(user_id, claim_id)            ← V13 uk_claims_user_claim
--   · FK-C8  claim_evidence(user_id, evidence_id, claim_id)
--                                                 ← V14 uk_evidence_user_ev_claim
--   · FK-C9  application_versions(user_id, id)    ← V16 uk_appver_user_row
--
-- 约束语义（严格按规格）：
--   · UNIQUE(application_version_id, bullet_index, claim_id)：同一版本同一槽位不得重复引用同一条事实
--     （规格明确该唯一键**不含 user_id**——application_version_id 是全局唯一主键，语义安全）
--   · evidence_id 可空：MySQL 复合外键在任一列为 NULL 时不校验（MATCH SIMPLE），
--     因此"仅当 evidence_id 非空时约束证据存在"由外键天然满足，无需额外 CHECK。
--   · 列序铁律：FK 列表序必须与父表唯一键列序完全一致（§5.1）。
--
-- 执行前置：V16 已建（application_versions）；数据库已备份。本文件未执行。
-- ============================================================================

CREATE TABLE generation_claim_refs (
    id                      BIGINT      NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT      NOT NULL,
    application_version_id  BIGINT      NOT NULL,
    bullet_index            INT         NOT NULL,
    claim_id                VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    evidence_id             VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claim_role              ENUM('primary','supporting') NOT NULL,
    created_at              DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_genrefs_version_bullet_claim (application_version_id, bullet_index, claim_id),
    KEY idx_version (application_version_id),
    KEY idx_claim (claim_id),
    KEY idx_user (user_id),
    CONSTRAINT fk_genrefs_user_claim
        FOREIGN KEY (user_id, claim_id) REFERENCES claims (user_id, claim_id),
    CONSTRAINT fk_genrefs_user_evidence_claim
        FOREIGN KEY (user_id, evidence_id, claim_id)
        REFERENCES claim_evidence (user_id, evidence_id, claim_id),
    CONSTRAINT fk_genrefs_user_version
        FOREIGN KEY (user_id, application_version_id) REFERENCES application_versions (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### 2.3 `V18__create_approvals.sql`（3,672 B；`47b1a6eb…96fbf5fd`）

```sql
-- ============================================================================
-- V18: approvals（审批）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.14（DB §2.16 L407-473）
-- 已批准裁决：
--   · Q-19（本阶段落地）：approved_by BIGINT NULL + FOREIGN KEY (approved_by) → users(id)
--       可空（未使用 NULL 语义：批准发生时必写批准人）；不得改为 NOT NULL
--       （未来可能出现"无个人批准人"的系统动作，且规格明确可空）。
--       当前业务规则不变：批准人 = 认证用户本人（服务层保证），不引入代审批。
--   · Q-20（不改表）：action_logs.entity_id 维持 V12 的 BIGINT（与本表无关，仅登记）。
--   · Q-17/Q-18 的父表 application_versions 由 V16 建立（本表复合外键依赖它）。
--
-- 外键（列序铁律 §5.1）：
--   · FK-C10 (user_id, application_id, application_version_id)
--              → application_versions(user_id, application_id, id)
--       父键：V16 uk_appver_user_app_row (user_id, application_id, id) —— 列序完全一致
--       语义：审批绑定的版本必须属于该申请且属于该用户（强于两条二元外键）
--   · FK-C11 (user_id, application_id) → applications(user_id, id)
--       父键：V15 uk_applications_user_row (user_id, id)
--   · approved_by → users(id)（单列可空外键）
--
-- 唯一键：UNIQUE(application_id, content_type, version_no)
--   → 同一申请、同一材料类型、同一版本号只有一条审批记录（防重复审批）
-- 索引：idx_user_status (user_id, status) —— 规格 idx_user_status
--
-- status 五值严格取自冻结规格（不得扩值）：
--   drafted / reviewed / approved / voided / consumed
--   （当前实现只使用 approved/voided/consumed，见 E.6-C；drafted/reviewed 保留合法取值）
--
-- 未裁决项（不擅自补充）：FK 的 ON DELETE 行为（全局 G-01）→ 使用默认 RESTRICT。
-- 执行前置：V16 已建；数据库已备份。本文件未执行。
-- ============================================================================

CREATE TABLE approvals (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT       NOT NULL,
    application_id          BIGINT       NOT NULL,
    application_version_id  BIGINT       NOT NULL,
    content_type            ENUM('resume','cover','greeting','reply') NOT NULL,
    content_hash            CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no              INT          NOT NULL,
    status                  ENUM('drafted','reviewed','approved','voided','consumed') NOT NULL,
    approved_at             DATETIME     NULL,
    approved_by             BIGINT       NULL,
    consumed_at             DATETIME     NULL,
    expires_at              DATETIME     NULL,
    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_approvals_app_type_no (application_id, content_type, version_no),
    KEY idx_user_status (user_id, status),
    CONSTRAINT fk_approvals_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_approvals_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id),
    CONSTRAINT fk_approvals_approved_by
        FOREIGN KEY (approved_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

---

## 三、请求点名的两份 E.7-C 报告：**不存在**

| 任务书点名文件 | 实际 | 处理 |
|---|---|---|
| `docs/reports/E.7-C-migration-static-validation-report.md` | **不存在** | 不虚构内容；实际验证结论位于下述合并报告 §五/§七 |
| `docs/reports/E.7-C-approved-decisions-implementation-report.md` | **不存在** | 同上 |

**实际存在的 E.7-C 报告（唯一）**：

- 路径：`docs/reports/E.7-C-decisions-and-flyway-implementation-report.md`
- 大小：12,160 字节
- SHA-256：`ef622c55bbaf1deac6729aad9efa3339cc4ccc19d38fbe44a7f9114a6d3bab87`
- 章节结构（原文标题，逐条）：

```
一、执行摘要
二、修改前核验
三、`.gitignore` 修复
四、Flyway 依赖接入
  4.1 pom 变更（server/pom.xml，mysql-connector-j 之后）
  4.2 实际解析与下载记录
  4.3 离线可用性
  4.4 迁移未触发（如实）
五、V16 / V17 / V18 落地
  V16 application_versions（V16__create_application_versions.sql）
  V17 generation_claim_refs
  V18 approvals
六、Q-17 ~ Q-20 落实对照
七、测试与验证（真实命令、退出码）
八、备份与哈希
九、未完成 / 未验证（如实）
十、边界确认
十一、结论与下一步
```

该报告中与本轮直接相关的结论摘要（供审查对照，非替代原文）：

- **§四**：`pom.xml` 仅追加两个坐标、**未写 `<version>`**；BOM 解析 `spring-boot-starter-flyway:4.1.3`、`flyway-mysql:12.4.0`（传递 `flyway-core:12.4.0`）；`./mvnw -o -q compile` EXIT=0；**未启动应用**，迁移从未执行。
- **§六**：Q-20 已符合（未改）；Q-17 / Q-18 / Q-19 分别落到 V16 / V16 / V18。
- **§七**：迁移静态检查 11 例通过（新增 8 + 既有 3）；离线全量 `941 = 893 通过 + 0 FAIL + 0 ERROR + 48 Skipped`。
- **§九**：Java 领域模型**未加** `cause` / `approvedBy`；`content_json` 编码留待实现阶段；46 例 JDBC 测试仍 BLOCKED。

---

## 四、额外只读核验：父键与既有定义原文

### 4.1 V13 — `uk_claims_user_claim`（`V13__create_claims.sql`）

```sql
    user_id             BIGINT       NOT NULL,                                   -- L47
    claim_id            VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,  -- L49
    PRIMARY KEY (id),                                                            -- L63
    UNIQUE KEY uk_claims_user_claim (user_id, claim_id),                         -- L64
```

文件头注释（L11/L13）：`user_id BIGINT NOT NULL FK→users(id)`【明确】；`claim_id VARCHAR(64) ascii_bin NOT NULL`【明确】（单版本业务身份）。

### 4.2 V14 — `uk_evidence_user_ev_claim`（`V14__create_claim_evidence.sql`）

```sql
    user_id                   BIGINT       NOT NULL,                                  -- L65
    claim_id                  VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,  -- L67
    evidence_id               VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,  -- L71
    UNIQUE KEY uk_evidence_user_ev_claim (user_id, evidence_id, claim_id),            -- L84
```

**关键事实**：父侧 `evidence_id` 为 **NOT NULL**；子侧（V17）为 NULL 是允许的（MySQL 不要求子列与父列同为空性），且对复合 FK 产生 MATCH SIMPLE 语义（见 §5.3）。

### 4.3 V15 — `uk_applications_user_row`（`V15__create_applications.sql`）

```sql
    id               BIGINT       NOT NULL AUTO_INCREMENT,   -- L10
    user_id          BIGINT       NOT NULL,                  -- L11
    PRIMARY KEY (id),                                        -- L26
    UNIQUE KEY uk_applications_user_job (user_id, job_id),    -- L27
    UNIQUE KEY uk_applications_user_row (user_id, id),        -- L28
    KEY idx_user_status (user_id, status),                    -- L29
```

### 4.4 V12 — `action_logs.entity_id`（Q-20 已裁决 BIGINT）

```sql
-- 文件注释 L17-18：
--   entity_type   VARCHAR(32) NOT NULL              【候选】当前仅 'claim'
--   entity_id     BIGINT NOT NULL                   【待决】Q-20 —— 候选 BIGINT：

    entity_type     VARCHAR(32)  NOT NULL,   -- L43
    entity_id       BIGINT       NOT NULL,   -- L44
    KEY idx_entity (entity_type, entity_id), -- L54
```

表注释（L57）：`'E.4-D 审计日志（供 claim_evidence.confirmation_log_id 引用；entity_id 类型 Q-20 待决）'` —— **注释仍写"待决"，但列类型已为 BIGINT，与 Q-20 裁决一致**（E.7-C 判定"已符合、未修改"成立）。

### 4.5 ADR-001 — Flyway 依赖要求（原文）

```
L11：阶段 D 冻结设计（D.2.4 FINAL）规定的后端技术栈为 **Spring Boot 3 + Java 17 + Spring Security + MySQL + Flyway**
L32-36：**依赖版本管理**：以 **Spring Boot 4.1.3 BOM 为唯一版本来源**，
        **不得手工覆盖** BOM 已管理的 Spring Framework / Spring Security / Spring Data /
        Hibernate / Flyway / Jackson / Tomcat / HikariCP 版本；实际解析结果以
        `mvn dependency:tree` 为准（见 §6）。
L51：| **Flyway** | **12.x** | 必须 `spring-boot-starter-flyway`；MySQL 另需 **`flyway-mysql`** | Flyway 迁移（E.1） |
L66：| Flyway | `spring-boot-starter-flyway` + `flyway-mysql` |
L100：2. `mvn dependency:tree` 中 Spring Framework = 7.0.x、Security = 7.1.x、Hibernate = 7.4.x、Flyway = 12.x。
```

### 4.6 V16 / V17 / V18 全部约束定义清单

| 表 | UNIQUE KEY | FOREIGN KEY（名 · 列序） | CHECK |
|---|---|---|---|
| `application_versions` | ① `uk_appver_user_app_row (user_id, application_id, id)`<br>② `uk_appver_user_row (user_id, id)`<br>③ `uk_appver_app_kind_no (application_id, kind, version_no)` | `fk_appver_user_app (user_id, application_id) → applications(user_id, id)` | **无** |
| `generation_claim_refs` | ① `uk_genrefs_version_bullet_claim (application_version_id, bullet_index, claim_id)` | ① `fk_genrefs_user_claim (user_id, claim_id) → claims(user_id, claim_id)`<br>② `fk_genrefs_user_evidence_claim (user_id, evidence_id, claim_id) → claim_evidence(user_id, evidence_id, claim_id)`<br>③ `fk_genrefs_user_version (user_id, application_version_id) → application_versions(user_id, id)` | **无** |
| `approvals` | ① `uk_approvals_app_type_no (application_id, content_type, version_no)` | ① `fk_approvals_user_app_version (user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)`<br>② `fk_approvals_user_app (user_id, application_id) → applications(user_id, id)`<br>③ `fk_approvals_approved_by (approved_by) → users(id)` | **无** |

**关于 CHECK**：`grep -c "CHECK ("` 结果为 `V16=0 / V17=0 / V18=0`。这与冻结规格一致——规格中的 CHK-1~CHK-6 全部属于 `claim_evidence`（V14 已实现 6 条），`application_versions` / `generation_claim_refs` / `approvals` 三表规格**未要求任何 CHECK**；本轮**未擅自添加**（如 `version_no > 0`、`expires_at > created_at` 等均无规格依据，添加即越权）。

---

## 五、逐复合外键核验（7 条，全量）

### 5.1 汇总表

| # | 约束名 | 子表列（顺序） | 父表列（顺序） | 父表完全匹配唯一键 | 类型 / 字符集兼容 | 子表索引是否满足最左前缀 | ON DELETE / ON UPDATE |
|---|---|---|---|---|---|---|---|
| 1 | `fk_appver_user_app` | `application_versions(user_id, application_id)` | `applications(user_id, id)` | ✅ `uk_applications_user_row (user_id, id)` | `BIGINT` / `BIGINT`（均 signed） | ✅ 由 `uk_appver_user_app_row (user_id, application_id, id)` 最左前缀覆盖，**无需隐式索引** | 未声明 → **RESTRICT / RESTRICT**（MySQL 默认） |
| 2 | `fk_genrefs_user_claim` | `generation_claim_refs(user_id, claim_id)` | `claims(user_id, claim_id)` | ✅ `uk_claims_user_claim (user_id, claim_id)` | `BIGINT` / `VARCHAR(64) ascii_bin` 双方声明完全一致 | ❌ 无显式最左前缀（`idx_user` 仅 `user_id`）→ **InnoDB 自动建索引** | 未声明 → RESTRICT |
| 3 | `fk_genrefs_user_evidence_claim` | `generation_claim_refs(user_id, evidence_id, claim_id)` | `claim_evidence(user_id, evidence_id, claim_id)` | ✅ `uk_evidence_user_ev_claim (user_id, evidence_id, claim_id)` | 一致；子侧 `evidence_id` 可空、父侧 NOT NULL（MySQL 允许） | ❌ 无 → **自动建索引** | 未声明 → RESTRICT |
| 4 | `fk_genrefs_user_version` | `generation_claim_refs(user_id, application_version_id)` | `application_versions(user_id, id)` | ✅ `uk_appver_user_row (user_id, id)` | `BIGINT` / `BIGINT` | ❌ `idx_version` 以 `application_version_id` 开头，不匹配 → **自动建索引** | 未声明 → RESTRICT |
| 5 | `fk_approvals_user_app_version` | `approvals(user_id, application_id, application_version_id)` | `application_versions(user_id, application_id, id)` | ✅ `uk_appver_user_app_row (user_id, application_id, id)`（V16 专为此键建立） | `BIGINT`×3 / `BIGINT`×3 | ❌ `idx_user_status (user_id, status)` 不匹配 → **自动建索引** | 未声明 → RESTRICT |
| 6 | `fk_approvals_user_app` | `approvals(user_id, application_id)` | `applications(user_id, id)` | ✅ `uk_applications_user_row (user_id, id)` | `BIGINT` / `BIGINT` | ✅ 由 #5 的自动索引 `(user_id, application_id, application_version_id)` 最左前缀复用（声明顺序在后） | 未声明 → RESTRICT |
| 7 | `fk_approvals_approved_by` | `approvals(approved_by)` | `users(id)` | ✅ `PRIMARY KEY (id)` | `BIGINT NULL` → `BIGINT`（可空侧允许） | ❌ 无 → **自动建索引** | 未声明 → RESTRICT |

### 5.2 逐条结论（含语义）

1. **#1（V16 → applications）**：落实 **Q-18**。列序与父唯一键完全相同；语义上使"版本挂到别的用户的申请"在数据库层**不可能**（`applications` 行必须同时匹配 `user_id` 与 `id`）。父键 `uk_applications_user_row` 早在 V15 建立，**不依赖本阶段新增**。
2. **#2（V17 → claims）**：`claim_id` 是**版本级业务 ID**（`c_<family>_v<n>`），因此引用天然锁定历史版本，不会因 Claim 后续修改而漂移——这是 E.6-A/B 引用快照语义的数据库层保障。
3. **#3（V17 → claim_evidence）**：**三重列**确保"证据属于该 Claim 且属于该用户"。子侧 `evidence_id` 可空是规格要求（`user_statement` 无证据行场景），MySQL 在任一 FK 列为 NULL 时**跳过整条约束**（MATCH SIMPLE）——但此时 `(user_id, claim_id)` 仍被 #2 约束，故**不存在"NULL 绕过全部校验"的漏洞**。
4. **#4（V17 → application_versions）**：与 #2/#3 联合，保证"引用行只能指向本人、本申请链下的版本"。
5. **#5（V18 → application_versions 三元组）**：冻结规格 FK-C10 的核心；**父唯一键 `uk_appver_user_app_row` 是 V16 存在的直接理由**（否则 V18 无法建立该键）。语义强于"两条二元外键"：一次比较即锁定（用户、申请、版本）三元组。
6. **#6（V18 → applications 二元组）**：规格 L412 明确要求，虽然可由 #5 + #1 传递推出，但**保留**符合冻结设计（代价是一次额外索引查找）。
7. **#7（V18 → users）**：落实 **Q-19**（`BIGINT NULL`，**未改 NOT NULL**）。可空但当前业务必写（批准人=认证用户本人，由服务层保证）；`approved_by` **不暴露给客户端、不接受客户端传值**（E.6-C 已核验）。

### 5.3 隐式索引观察（**非 FAIL，需人工判断是否接受**）

MySQL/InnoDB 规定：外键列必须是某索引的最左前缀，**若无则自动创建**。本批迁移中 5 条外键依赖自动索引：

| 自动索引（推定形状） | 触发原因 | 附带影响 |
|---|---|---|
| `(user_id, claim_id)`（#2） | 无显式最左前缀 | `idx_user (user_id)` 变**冗余**（新索引已覆盖其前缀） |
| `(user_id, evidence_id, claim_id)`（#3） | 同上 | 无 |
| `(user_id, application_version_id)`（#4） | 同上 | 无 |
| `(user_id, application_id, application_version_id)`（#5） | 同上 | 同时服务 #6 |
| `(approved_by)`（#7） | 同上 | 无 |

**性质**：约束创建**不会失败**；隐式索引名由 InnoDB 生成（通常与约束同名），会出现在 `SHOW CREATE TABLE` 中。**影响**：写放大与磁盘占用略增、`idx_user`/`idx_version` 潜在冗余。

**建议（需单独授权，本轮未改）**：若审查要求"索引完全显式、无冗余"，可在后续迁移中显式补 3 条复合索引并评估删除 `idx_user`；或直接接受隐式索引（行为等价，仅可读性/整洁度差异）。**不属阻断项。**

### 5.4 约束名全局唯一性（MySQL 要求 schema 内 FK 名唯一）

```
$ grep -h "CONSTRAINT fk_" *.sql | sed 's/.*CONSTRAINT \([a-z_]*\).*/\1/' | sort | uniq -c | sort -rn
      2 fk_matches_resume_version
      2 fk_matches_job
      1 fk_versions_resume
      ...
（共 33 条 FK 定义）
```

两处"重复"经核验为 **V11 的 `DROP FOREIGN KEY` + `ADD CONSTRAINT` 重建**：

```
V9__create_job_matches.sql:38:    CONSTRAINT fk_matches_job FOREIGN KEY (job_id) REFERENCES jobs (id),
V11__alter_job_matches_decisions.sql:64:    DROP FOREIGN KEY fk_matches_job;
V11__alter_job_matches_decisions.sql:67:    ADD CONSTRAINT fk_matches_job ...
```

→ **任一时刻均无重名**，V16–V18 的 4 个新约束名（`fk_appver_user_app`、`fk_genrefs_user_claim`、`fk_genrefs_user_evidence_claim`、`fk_genrefs_user_version`、`fk_approvals_*` 3 个）在 V1–V15 中**均无占用**。

---

## 六、逐字段与冻结规格（ddl-spec）比对

### 6.1 `application_versions` vs §3.13

| 字段 | 规格 | V16 实际 | 结论 |
|---|---|---|---|
| `id` | BIGINT NOT NULL AI / PK | 同 | ✅ |
| `user_id` | BIGINT NOT NULL | 同 | ✅ |
| `application_id` | BIGINT NOT NULL | 同 | ✅ |
| `version_no` | INT NOT NULL | 同 | ✅ |
| `kind` | ENUM 4 值 NOT NULL | 同（resume/cover/greeting/reply） | ✅ |
| `content_json` | JSON NOT NULL | 同 | ✅ |
| `content_hash` | CHAR(64) ascii_bin NOT NULL | 同（G-T9） | ✅ |
| `cause` | 【待决 Q-17】 | `ENUM('create','user_edit','refine','regenerate') NOT NULL` | ✅ 按裁决落地；**未扩值** |
| `generator` | VARCHAR(64) NULL | 同 | ✅（与 cause 语义分离） |
| `created_at` | DATETIME NOT NULL（默认"未指定"） | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | ⚠️ 观察：默认值取自 V1–V15 统一惯例（G-T8 原文"默认 —"，但既有 12 张表均用 `DEFAULT CURRENT_TIMESTAMP`），语义一致 |

约束比对：`UNIQUE(user_id, application_id, id)` / `UNIQUE(user_id, id)` / `UNIQUE(application_id, kind, version_no)` / `KEY idx_app` / FK → applications **5 项全中**。

### 6.2 `generation_claim_refs` vs §3.8

| 字段 | 规格 | V17 实际 | 结论 |
|---|---|---|---|
| `id` | BIGINT NOT NULL AI PK | 同 | ✅ |
| `user_id` | BIGINT NOT NULL | 同 | ✅ |
| `bullet_index` | INT NOT NULL | 同 | ✅ |
| `claim_id` | VARCHAR(64) ascii_bin NOT NULL | 同 | ✅ |
| `evidence_id` | VARCHAR(64) ascii_bin **NULL** | 同 | ✅（规格明确"可空"） |
| `claim_role` | ENUM('primary','supporting') NOT NULL | 同 | ✅ |
| `application_version_id` | BIGINT NOT NULL | 同 | ✅ |
| `created_at` | DATETIME NOT NULL | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | ⚠️ 同上惯例 |

约束比对：UQ `(application_version_id, bullet_index, claim_id)`（**不含 user_id**，规格明确）✅；FK1/FK2/FK3 ✅；`idx_version`/`idx_claim`/`idx_user` ✅。

**列序差异（非缺陷）**：规格表按 `bullet_index → claim_id → evidence_id → claim_role → application_version_id` 列举；V17 将 `application_version_id` 前移。**建表列序不影响 FK/唯一键语义**（"列序铁律"约束的是**索引与 FK 的列顺序**，二者均已严格对齐）。记录备审。

### 6.3 `approvals` vs §3.14

| 字段 | 规格 | V18 实际 | 结论 |
|---|---|---|---|
| `id` / `user_id` / `application_id` / `application_version_id` | BIGINT NOT NULL | 同 | ✅ |
| `content_type` | ENUM 4 值（与 kind 对齐） | 同 | ✅ |
| `content_hash` | CHAR(64) ascii_bin NOT NULL | 同 | ✅ |
| `version_no` | INT NOT NULL | 同 | ✅ |
| `status` | ENUM 5 值 | 同（drafted/reviewed/approved/voided/consumed） | ✅ 未扩值 |
| `approved_at` | DATETIME NULL | 同 | ✅ |
| `approved_by` | 【待决 Q-19】 | `BIGINT NULL` + FK users(id) | ✅ 按裁决落地；**未改 NOT NULL** |
| `consumed_at` / `expires_at` | DATETIME NULL | 同 | ✅ |
| `created_at` | DATETIME NOT NULL | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | ⚠️ 同上惯例 |

约束比对：`UNIQUE(application_id, content_type, version_no)` ✅；`idx_user_status` ✅；FK1/FK2 ✅；**新增 FK3（approved_by）** 属 Q-19 裁决的直接产物（规格原本"未规定"）。

**规格已登记的缺口（未擅自补）**：`approvals` 无 `UNIQUE(user_id, id)` —— 当前无子表引用审批，规格明确记录为缺口而非要求；本轮**未添加**。

---

## 七、静态检查结果汇总

| 检查项 | 结果 | 证据 |
|---|---|---|
| V1–V18 文件齐全、编号连续、无 V19+ | **PASS** | §1.3（18 个，`NONE`） |
| V16/V17/V18 哈希与 E.7-C 记录一致（未被改动） | **PASS** | §1.3（逐字符一致） |
| V16 落实 Q-17（4 值 ENUM） | **PASS** | §2.1 L39；§6.1 |
| V16 落实 Q-18（复合 FK） | **PASS** | §2.1 L47-48；§5.1 #1 |
| V18 落实 Q-19（BIGINT NULL + FK users） | **PASS** | §2.3 L44/L56-57；§5.1 #7 |
| Q-20（V12 BIGINT）符合裁决 | **PASS**（未修改） | §4.4 |
| 7 条复合/单列外键：父唯一键完全匹配 + 列序一致 + 类型兼容 | **PASS** | §5.1（7/7） |
| 外键名 schema 内唯一 | **PASS** | §5.4（V11 DROP+ADD 非重复） |
| 所有 FK 的子表索引要求 | **PASS（附观察）** | 2 条显式覆盖、5 条 InnoDB 自动创建 → §5.3 |
| CHECK 约束 | **PASS**（无遗漏：规格未要求） | §4.6 |
| `ON DELETE` / `ON UPDATE` | **PASS（默认 RESTRICT）**，G-01 仍未裁决 | §2.1 L14、§2.3 L30、§5.1 |
| 冻结规格字段逐项比对 | **PASS**（3 处默认值惯例、1 处列序差异，均非缺陷） | §6.1–§6.3 |
| 请求点名的两份 E.7-C 报告 | **FAIL（文件不存在）** | §三 |
| Flyway 依赖声明与 ADR-001 一致（无手写版本） | **PASS（引用 E.7-C 记录）** | §4.5 |
| 真实迁移执行 / `flyway_schema_history` 校验 | **BLOCKED** | 未连库（本轮禁止） |
| `information_schema` 级索引/约束实证 | **NOT_RUN** | 同上 |
| 隐式索引的实际名称与数量实证 | **NOT_RUN** | 同上（§5.3 为静态推定） |

**总体结论**：V16–V18 在**静态层面**与已批准裁决（Q-17/Q-18/Q-19）及冻结规格一致，7 条外键均可成立；**唯一 FAIL 是任务书点名的两份报告文件不存在**（属材料清单错误，非迁移缺陷）。数据库侧的真实约束创建、隐式索引命名、`RESTRICT` 行为仍需 MySQL 环境实证。

---

## 八、需人工判断 / 后续授权的事项

1. **是否接受 5 条 InnoDB 隐式外键索引**（§5.3）。接受=零改动；不接受=需一次新的小迁移显式建索引（涉及改 schema，须单独授权）。
2. **`idx_user`（V17）/ `idx_version`（V17）潜在冗余**：若补显式复合索引，二者可评估删除；当前**保留**（删除属破坏性变更，不在授权范围）。
3. **`created_at DEFAULT CURRENT_TIMESTAMP`**：与 V1–V15 惯例一致，但规格"默认"列为空。如需严格零默认，应全库统一调整（当前不建议，代价大于收益）。
4. **迁移执行前置**：仍需（a）数据库备份、（b）授权启动 MySQL/Docker、（c）授权启动应用触发 Flyway；本阶段**均未执行**。
5. **报告命名**：后续任务书如需引用 E.7-C 报告，请使用实际文件名 `E.7-C-decisions-and-flyway-implementation-report.md`（`ef622c55…`）。

---

## 九、只读自检

- 本轮仅创建本文件 `docs/reports/E.7-C-R1-migration-final-review-materials.md`；
- `server/src/main/resources/db/migration/` 下 18 个文件的 SHA-256 在本轮前后**完全一致**（见 §1.3，与 E.7-C 记录比对）；
- 未新增/修改 `backups/` 内容；未执行任何 `mvn`、`docker`、`mysql`、`flyway` 命令；未创建 `.env`。

**本轮结束，等待人工审查。未进入 E.7-D。**

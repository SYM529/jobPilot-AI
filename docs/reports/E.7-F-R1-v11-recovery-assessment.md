# E.7-F-R1：V11 半执行事故调查与恢复前保护

- 执行时间：2026-11-29 17:26–17:35（CST）
- 性质：**只读调查 + 保护性备份**，不含任何迁移修复/重建动作
- 结论摘要：
  1. V11 失败是**确定性 SQL 缺陷**（`DROP FOREIGN KEY` 不删索引 → 同名重建撞 1061），与 MySQL 版本无关；
  2. 库处于「V1–V10 已应用 + V11 半执行（7/11 条语句已永久生效）」中间态，`flyway_schema_history` 存在 **success=0** 的失败行；
  3. **仅执行 `flyway repair` 无法继续**——repair 后重跑 V11 会在第 4 条语句（`ADD COLUMN resume_id`）以 1060 再次失败，静态推导见 §6.2；
  4. 当前 **8 张业务表全部 0 行**，唯一有数据的是 `flyway_schema_history`（11 行，均为今日 09:22 UTC 本次迁移写入）；
  5. 保护性备份已完成并通过「隔离实例试还原」验证（DDL 与源库逐字节一致）。

---

## 一、V11 源文件与哈希

| 项 | 值 |
|---|---|
| 路径 | `server/src/main/resources/db/migration/V11__alter_job_matches_decisions.sql` |
| 大小 / 行数 | 3448 字节 / 71 行 |
| 文件 mtime | 2026-11-27 21:54 |
| **SHA-256** | `50c8575e67f9495a6b6dda96b1c70c5626f3b0c22a4f5b3ad9d439241358ff55` |
| Flyway 记录 checksum | `-256432182` |
| `success` | **0（失败）** |

> 本轮**未修改**该文件任何字节，只做读取与哈希计算。

### 1.1 语句清单（共 11 条独立语句）

| # | 行号 | 语句（摘要） | 实际执行结果 |
|---|---|---|---|
| 1 | L32–33 | `MODIFY COLUMN score_total DECIMAL(6,3) NULL COMMENT ...` | ✅ 已生效 |
| 2 | L35–36 | `DROP CHECK ck_matches_score_total` | ✅ 已生效 |
| 3 | L38–40 | `ADD CONSTRAINT ck_matches_score_total CHECK (score_total IS NULL OR 0..100)` | ✅ 已生效 |
| 4 | L43–44 | `ADD COLUMN resume_id BIGINT NOT NULL AFTER job_id` | ✅ 已生效 |
| 5 | L46–47 | `ADD KEY idx_user_resume (user_id, resume_id)` | ✅ 已生效 |
| 6 | L50–51 | `DROP FOREIGN KEY fk_matches_resume_version` | ✅ 已生效（**只删约束，索引残留**） |
| 7 | L53–55 | `ADD CONSTRAINT fk_matches_resume FOREIGN KEY (user_id, resume_id) → resumes(user_id,id)` | ✅ 已生效 |
| 8 | **L57–60** | `ADD CONSTRAINT fk_matches_resume_version FOREIGN KEY (user_id, resume_id, resume_version_id) → resume_versions(user_id,resume_id,id)` | ❌ **失败（1061）** |
| 9 | L63–64 | `DROP FOREIGN KEY fk_matches_job` | ⛔ 未执行（被第 8 条中断） |
| 10 | L66–68 | `ADD CONSTRAINT fk_matches_job FOREIGN KEY (user_id, job_id) → jobs(user_id,id)` | ⛔ 未执行 |
| 11 | L70–71 | `ALTER TABLE job_matches COMMENT = '...'` | ⛔ 未执行 |

### 1.2 失败 SQL 原文

```sql
-- V11__alter_job_matches_decisions.sql  L57-L60
ALTER TABLE job_matches
    ADD CONSTRAINT fk_matches_resume_version
        FOREIGN KEY (user_id, resume_id, resume_version_id)
        REFERENCES resume_versions (user_id, resume_id, id);
```

### 1.3 失败时的完整错误信息（E.7-F 运行日志实录）

```
java.sql.SQLSyntaxErrorException: Duplicate key name 'fk_matches_resume_version'
SQL State  : 42000
Error Code : 1061
Message    : Duplicate key name 'fk_matches_resume_version'
Location   : .../db/migration/V11__alter_job_matches_decisions.sql
Statement  : ALTER TABLE job_matches ADD CONSTRAINT fk_matches_resume_version
             FOREIGN KEY (user_id, resume_id, resume_version_id)
             REFERENCES resume_versions (user_id, resume_id, id)
Failed to execute script V11__alter_job_matches_decisions.sql
```

---

## 二、失败根因（精确到机制）

`information_schema` 实测证据：

```
table_constraints(job_matches):
  PRIMARY, uk_matches_user_job_version_model_weight, ck_matches_score_total,
  ck_matches_verdict, fk_matches_user, fk_matches_resume, fk_matches_job
  ← 没有 fk_matches_resume_version（已按 L50-51 删除）

statistics(job_matches) 索引：
  PRIMARY                       (id)
  uk_matches_user_job_version_model_weight (user_id,job_id,resume_version_id,model_version,weight_config_version)
  idx_user_job                  (user_id,job_id)
  idx_verdict                   (verdict)
  fk_matches_job                (job_id)                ← V9 外键自动建的索引，仍在
  fk_matches_resume_version     (resume_version_id)     ← V9 外键自动建的索引，仍在（冲突源）
  idx_user_resume               (user_id,resume_id)     ← V11 L46-47 新增
```

**机制链**：

1. V9 建 `job_matches` 时，`CONSTRAINT fk_matches_resume_version FOREIGN KEY (resume_version_id)` 由 InnoDB **自动创建同名索引** `fk_matches_resume_version (resume_version_id)`。
2. V11 L50–51 的 `DROP FOREIGN KEY` 在 MySQL 中**只删除约束对象，不删除为它创建的索引**（官方文档明确：若要连带删除索引须显式 `DROP INDEX`）。
3. V11 L57 又要创建**同名**外键。InnoDB 在建外键时若无可用索引会**以约束名创建索引**；此时同名索引已存在 → `ER_DUP_KEYNAME`（1061）。
4. 错误发生在 **DDL 阶段、非事务上下文** → MySQL DDL 隐式提交，前 7 条语句**永久生效**，无法回滚。这就是"半执行"的成因。

**同一文件第二处同类隐患（尚未触发）**：L63–64 `DROP FOREIGN KEY fk_matches_job` + L66–68 `ADD CONSTRAINT fk_matches_job`，索引 `fk_matches_job (job_id)` 同样残留，一旦修好第一处，第二处将以**完全相同的 1061** 失败。

**结论**：缺陷是**确定性的、与版本无关的**。任何 MySQL 8.x 干净库重跑都会在同一行失败。

**旁注（仅文档性问题）**：V11 头部注释称「V9 从未执行」，实际 `flyway_schema_history` 第 9 行 `success=1`（V9 已执行，表为空）。该注释不影响迁移逻辑，但会误导后续维护者。

---

## 三、当前 Flyway 状态

`jobpilot.flyway_schema_history` 全部记录（11 行，`installed_on` 为 UTC）：

| rank | version | description | type | script | checksum | success | installed_on | execution_time(ms) |
|---|---|---|---|---|---|---|---|---|
| 1 | 1 | create users | SQL | V1__create_users.sql | 997168559 | 1 | 2026-11-29 09:22:56 | 89 |
| 2 | 2 | create user sessions | SQL | V2__create_user_sessions.sql | -87120128 | 1 | 2026-11-29 09:22:56 | 191 |
| 3 | 3 | create user profiles | SQL | V3__create_user_profiles.sql | 2119593984 | 1 | 2026-11-29 09:22:56 | 132 |
| 4 | 4 | create resumes | SQL | V4__create_resumes.sql | 414282286 | 1 | 2026-11-29 09:22:56 | 160 |
| 5 | 5 | create resume versions | SQL | V5__create_resume_versions.sql | 579355191 | 1 | 2026-11-29 09:22:56 | 167 |
| 6 | 6 | alter resumes add current version fk | SQL | V6__alter_resumes_add_current_version_fk.sql | -1697783040 | 1 | 2026-11-29 09:22:57 | 328 |
| 7 | 7 | create jobs | SQL | V7__create_jobs.sql | -1965317301 | 1 | 2026-11-29 09:22:57 | 172 |
| 8 | 8 | create job field provenance | SQL | V8__create_job_field_provenance.sql | -140490215 | 1 | 2026-11-29 09:22:57 | 184 |
| 9 | 9 | create job matches | SQL | V9__create_job_matches.sql | -1001335163 | 1 | 2026-11-29 09:22:58 | 174 |
| 10 | 10 | alter jobs add user id unique | SQL | V10__alter_jobs_add_user_id_unique.sql | -837193184 | 1 | 2026-11-29 09:22:58 | 69 |
| **11** | **11** | alter job matches decisions | SQL | V11__alter_job_matches_decisions.sql | **-256432182** | **0** | 2026-11-29 09:22:59 | **1274** |

- V12–V18 **完全没有记录**（迁移在中途终止，未进入后续版本）。
- 表中 `installed_by` 均为 `jobpilot`（应用账号）。
- 失败行仍在表中（`success=0`），这是 Flyway 的"失败标记"机制。

---

## 四、Schema 与迁移预期的差异

### 4.1 表级

预期（V1–V18 全部 CREATE TABLE，共 **15 张业务表** + `flyway_schema_history` = 16 张）：

```
users, user_sessions, user_profiles, resumes, resume_versions,
jobs, job_field_provenance, job_matches,
action_logs, claims, claim_evidence, applications,
application_versions, generation_claim_refs, approvals
```

实际（9 张）：

| 表 | 来源 | 状态 |
|---|---|---|
| users | V1 | ✅ |
| user_sessions | V2 | ✅ |
| user_profiles | V3 | ✅ |
| resumes | V4 | ✅ |
| resume_versions | V5 | ✅ |
| jobs | V7 | ✅ |
| job_field_provenance | V8 | ✅ |
| job_matches | V9 | ✅ 建表成功，但被 V11 改到"半新半旧" |
| flyway_schema_history | Flyway | ✅ |

**缺失 7 张**（V12–V18 全部未创建）：`action_logs`、`claims`、`claim_evidence`、`applications`、`application_versions`、`generation_claim_refs`、`approvals`。

> 影响面：E.5（claims/claim_evidence）、E.6（applications/application_versions/approvals/generation_claim_refs）、V12 action_logs 的 JDBC 适配器**全部无表可落**，47 个 JDBC 测试无法进行。

### 4.2 `job_matches` 表级差异（V11 半执行的直接产物）

| 项 | V9 初始 | V11 终态预期 | **当前实测** | 判定 |
|---|---|---|---|---|
| `score_total` | `DECIMAL(6,3) NOT NULL` | `NULL` + CHECK 含 NULL 分支 | `decimal(6,3) DEFAULT NULL` + `is null or 0..100` | ✅ 与预期一致 |
| `resume_id` 列 | 无 | `BIGINT NOT NULL`，位于 job_id 之后 | 存在，`bigint NOT NULL`，位置正确 | ✅ |
| `idx_user_resume` | 无 | `(user_id, resume_id)` | 存在 | ✅ |
| `fk_matches_resume` | 无 | `(user_id,resume_id) → resumes(user_id,id)` | 存在 | ✅ |
| `fk_matches_resume_version` | 单列 `(resume_version_id)` | 复合 `(user_id,resume_id,resume_version_id)` | **约束不存在** | ❌ 缺失 |
| 索引 `fk_matches_resume_version` | `(resume_version_id)` | 复合三列同名索引 | **仍为单列 `(resume_version_id)`** | ⚠️ 残留（冲突源） |
| `fk_matches_job` | 单列 `(job_id) → jobs(id)` | 复合 `(user_id,job_id) → jobs(user_id,id)` | **仍是旧单列外键** | ⚠️ 未升级 |
| 索引 `fk_matches_job` | `(job_id)` | `(user_id,job_id)` | **仍为 `(job_id)`** | ⚠️ 残留（第二冲突源） |
| 表 COMMENT | E.4-A 旧文案 | E.4-B 新文案 | 仍为 `E.4-A 匹配结果（Q-15/Q-16 候选取值，执行前需裁决）` | ⚠️ 未更新 |

**风险提示（当前真实存在）**：由于 `fk_matches_resume_version` 外键已删、`fk_matches_resume` 已建，此刻 `job_matches.resume_version_id` **没有任何外键保护**——可以向不存在的简历版本写入引用。虽表为空，但该状态不可长期停留（若此时误切 `mode=jdbc` 并跑业务，数据完整性无 DB 层兜底）。

### 4.3 前置条件复核（V11 依赖的复合唯一键是否齐备）

| 依赖 | 实测 | 判定 |
|---|---|---|
| `resumes (user_id, id)` UNIQUE | `uk_resumes_user_id (user_id,id)` 存在 | ✅ |
| `resume_versions (user_id, resume_id, id)` UNIQUE | `uk_versions_user_resume_id` 存在 | ✅ |
| `jobs (user_id, id)` UNIQUE（V10 提供） | `uk_jobs_user_id` 存在 | ✅ |

即：V11 的**引用目标全部就绪**，失败纯粹由"索引名冲突"引起，不是父键缺失。

### 4.4 库内其他对象

| 对象类型 | 数量 |
|---|---|
| 视图 | 0 |
| 触发器 | 0 |
| 存储过程/函数 | 0 |
| 事件 | 0 |
| 分区表 | 0 |

字符集/排序规则：全部 `utf8mb4` / `utf8mb4_0900_ai_ci`；引擎全部 InnoDB。

---

## 五、现有数据清单与"可销毁性"调查

### 5.1 各表精确行数（`COUNT(*)`，非估算）

| 表 | 行数 |
|---|---|
| flyway_schema_history | **11** |
| users | 0 |
| user_sessions | 0 |
| user_profiles | 0 |
| resumes | 0 |
| resume_versions | 0 |
| jobs | 0 |
| job_field_provenance | 0 |
| job_matches | 0 |
| **合计业务数据** | **0 行** |

### 5.2 是否存在 V11 之前的历史业务记录

- **不存在**。8 张业务表全为 0 行。
- 唯一有内容的是 `flyway_schema_history`，其 11 行 `installed_on` 全部为 `2026-11-29 09:22:56 ~ 09:22:59`（UTC），即**本次 E.7-F 首次迁移**写入，不含任何更早的历史。
- 佐证：服务端容器 `jobpilot-server`（创建于 4 天前的旧镜像）日志中无任何 Flyway 记录，说明该库在本次之前从未被应用写入过业务数据。

### 5.3 容器 / 卷 / 库 关联关系

| 项 | 值 |
|---|---|
| 容器 | `jobpilot-mysql`（`mysql:8.4.13`），`RestartCount=0`，`StartedAt=2026-11-29T09:18:14Z` |
| 端口映射 | `0.0.0.0:3307 → 3306` |
| 数据卷 | `jobpilot-mysql-data`（创建于 2026-11-24T11:57:07Z，占用约 220 MB） |
| 挂载点 | `/var/lib/docker/volumes/jobpilot-mysql-data/_data → /var/lib/mysql`（RW） |
| 使用该卷的容器 | **仅 `jobpilot-mysql` 一个** |

### 5.4 是否有其他数据库共享此卷

- **没有**。实例内 schema 仅 5 个：`mysql`、`information_schema`、`performance_schema`、`sys`（系统库）+ **`jobpilot`（唯一用户库）**。
- 非系统库表数量统计：`jobpilot → 9`。
- 同宿主另有 `nlp_verify_4_7*`、`agent-*` 等容器与卷，但它们**使用各自独立的卷/容器**，与 `jobpilot-mysql-data` 无关（`docker ps -a --filter volume=jobpilot-mysql-data` 仅返回 `jobpilot-mysql`）。

### 5.5 `jobpilot` 是否可作为可销毁临时测试库

**事实陈述（不做决定）**：

- 支持"可销毁"的证据：8 张业务表 0 行；无视图/触发器/存储过程/事件；唯一数据是今日迁移元数据；无第二使用者。
- 需要保留的考量：当前 schema 快照本身是「V11 半执行」的**唯一现场证据**，一旦销毁即不可再复现（但本轮已完成逻辑备份，可精确还原该状态）。
- 结论：按数据价值衡量，销毁的**数据损失为 0**；按证据价值衡量，已有备份可替代。
- **是否销毁由用户决定，本报告不作主张。**

---

## 六、恢复路径的技术判断（未执行任何一项）

### 6.1 是否需要修复 V11 —— **是，必须**

两处 `DROP FOREIGN KEY` / `ADD CONSTRAINT` 同名重建必然 1061。若不修，任何干净库重跑仍会在同一行失败，与是否重建库无关。

最小修复（两行，均为"补删索引"）：

```sql
-- L50-51 之后补：
ALTER TABLE job_matches DROP INDEX fk_matches_resume_version;

-- L63-64 之后补：
ALTER TABLE job_matches DROP INDEX fk_matches_job;
```

> 注：`fk_matches_resume_version` 索引当前不被任何外键使用（外键已删），`fk_matches_job` 索引在 L64 删外键后也不再被使用，二者均可安全删除。
> 该修改**未实施**，需你明确授权（属"修改迁移文件"）。

### 6.2 是否只需 `flyway repair` 即可继续 —— **否**

repair 只做两件事：删除 `success=0` 的失败行、重建 checksum。它**不撤销**已生效的 DDL。
repair 后 Flyway 会从 V11 第 1 条语句重新执行，静态推导：

| # | 语句 | repair 后重跑的结果 |
|---|---|---|
| 1 | `MODIFY COLUMN score_total ... NULL` | 成功（幂等） |
| 2 | `DROP CHECK ck_matches_score_total` | 成功（当前存在） |
| 3 | `ADD CONSTRAINT ck_matches_score_total CHECK ...` | 成功（刚被删） |
| 4 | `ADD COLUMN resume_id BIGINT NOT NULL` | ❌ **ERROR 1060 Duplicate column name 'resume_id'** |

即 repair 单独使用会在第 4 条再次失败，库进入第二个半执行态，只会更脏。因此 repair 必须配合"手工回退已生效的 5 项变更"（drop `resume_id` 列、drop `idx_user_resume`、drop `fk_matches_resume`、恢复 `score_total NOT NULL` 与旧 CHECK、drop 两个残留索引）——**逆向操作 6 处、且需再改一次表结构**，可复现性差。

### 6.3 是否需要重建数据库 —— **技术上强烈倾向"是"，但取决于你的授权**

| 方案 | 操作 | 优点 | 代价/风险 |
|---|---|---|---|
| **A. 修 V11 + `DROP DATABASE jobpilot` 重建 + 全量重跑** | 改 2 行 SQL；销毁重建库；跑 V1–V18 | 结果 = 干净库的真实迁移验证，可复现；无人工修补痕迹 | 丢弃 11 行迁移元数据 + 8 张空表（**无业务数据**）；需授权 DROP DATABASE |
| B. 修 V11 + 手工回退 6 处 + repair + 重跑 | 直接改库结构 | 不必 DROP DATABASE | 逆向 DDL 易错；若回退不彻底仍失败；"人工修过的库"其迁移验证结果可信度下降 |
| C. 保持现状 | 冻结 | 保留现场 | 缺 7 张表，47 个 JDBC 测试全部阻塞；`job_matches` 缺外键保护 |

**判断**：在"零业务数据 + 已有可还原备份"的前提下，方案 A 是唯一能给出**可信迁移验证结论**的路径；方案 B 能通但结果是"人工修复后可通"，不能证明"干净环境可通"，而后者才是 E.7 要证明的东西。

**但——重建不可逆（除备份），必须由你授权，本轮不执行。**

### 6.4 若重建，可能丢失的数据与影响

| 丢失内容 | 数量 | 影响 | 可恢复性 |
|---|---|---|---|
| 业务数据 | **0 行**（8 张表全空） | 无 | 不适用 |
| `flyway_schema_history` 记录 | 11 行 | 仅迁移审计信息 | 已备份，可原样还原 |
| 表结构（8 张 + 半执行态） | 9 个表定义 | 重建后由 V1–V18 重新生成（且比现状更完整） | 已备份 |
| 本次事故现场证据 | 1 份 | 丢失后不可再复现 | 已备份（还原即得同一现场） |

**唯一需要你确认的风险点**：如果这个库在你我之外还有人手工写入过数据（当前 `COUNT(*)=0` 无任何证据支持），重建会一并清除。若有此怀疑，请先告知，可改为"逐表导出到临时库再比对"。

---

## 七、保护性备份（已完成）

| 项 | 值 |
|---|---|
| 路径 | `backups/db/jobpilot-pre-v11-recovery-20261129T092836Z.sql.gz` |
| 清单文件 | 同名 `.manifest.txt` |
| 校验文件 | 同名 `.sha256` |
| **SHA-256** | `16629f5f927b239ae3d8c71d2484b6b945c742d4f0e04f9f1610f06b1fb48b01` |
| gzip 压缩体积 | 3,233 字节 |
| 解压后体积 | 15,899 字节 / 365 行 |
| **`gzip -t`** | **OK（通过）** |
| mysqldump 选项 | `--single-transaction --quick --routines --triggers --events --hex-blob --default-character-set=utf8mb4 --set-gtid-purged=OFF --no-tablespaces --skip-add-locks` |
| 是否含 CREATE DATABASE | 否（不含 `CREATE DATABASE`/`USE`，便于还原到任意库名） |
| 覆盖范围 | 9 张表的结构 + 全部数据 + 触发器/存储过程/事件（本库该三类均为 0，选项已显式携带以备将来） |
| 备份时刻源库状态 | 9 表 / `flyway_schema_history` 11 行（含 failed 行）/ 业务表 0 行 |

### 7.1 备份可读性与可还原性验证（独立实例，不触碰现有库）

为避免"备份了但还原不了"，执行了**真实还原演练**：

1. 启动隔离临时实例：`docker run --rm` 语义的独立容器 `e7fr1-verify`（`mysql:8.4.13`，`--network none`，数据目录用 **tmpfs**，即内存临时盘，不落宿主磁盘、不挂载任何现有卷）；
2. 该实例**与 `jobpilot-mysql` 无任何共享**（无网络、无卷、无端口）；
3. 在实例内 `CREATE DATABASE rv_verify`（**仅存在于临时实例内存**，不影响 `jobpilot`），导入解压后的 dump；
4. 核验结果：

| 核验项 | 源库 `jobpilot` | 还原库 `rv_verify` | 一致 |
|---|---|---|---|
| 表数量 | 9 | 9 | ✅ |
| `flyway_schema_history` 行数 | 11 | 11 | ✅ |
| 其中 `success=0` 行 | 1 | 1 | ✅ |
| `job_matches` 列数 | 14 | 14 | ✅ |
| `job_matches` 外键数 | 3 | 3 | ✅ |

5. **逐表 DDL 全等校验**：对两侧分别 `mysqldump --no-data`，去除注释后 `diff` → **无差异**，md5 均为 `993fc9f3fa30529cae4cfd5d2ddbad99`。

**验证范围说明**：本次验证证明"备份可被同版本 MySQL 完整还原，且还原后的 schema 与源库逐字节一致"。它**不**证明"还原到其他 MySQL 版本无差异"（未测），也不证明"数据行内容一致"以外的语义（业务表 0 行，无语义可测；`flyway_schema_history` 11 行内容已在 dump 中逐行核对）。

6. 临时容器已销毁：`docker rm -f e7fr1-verify` → 残留检查为 0。

---

## 八、本轮边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 修改 V1–V18 任意迁移文件 | ✅ 未修改（仅读取 + 计算 SHA-256） |
| `flyway repair` / `clean` / `migrate` | ✅ 未执行 |
| `DROP DATABASE` / `DROP TABLE` / `TRUNCATE` | ✅ 未执行（对 `jobpilot`） |
| `ALTER` / `CREATE` / `INSERT` / `UPDATE` / `DELETE` | ✅ 未对 `jobpilot` 执行任何写操作（`CREATE DATABASE rv_verify` 仅发生在隔离临时实例的内存数据目录，该实例已销毁） |
| 重启/删除现有 MySQL 容器 | ✅ 未做（`jobpilot-mysql` `RestartCount=0`，`StartedAt` 早于本会话） |
| 删除/重建 Docker volume | ✅ 未做（`jobpilot-mysql-data` 创建时间仍为 2026-11-24） |
| 修改 `.env` | ✅ 未修改（`size=692`，`mtime=2026-11-29 17:22:15`） |
| 回显/记录密码 | ✅ 全程在容器内以环境变量展开，未输出、未写入任何文件 |
| 提交 Git | ✅ 未提交（仓库 `main` 仍无任何 commit） |

**本轮未做的事**：未修 V11、未 repair、未重建库、未切 `app.persistence.mode`（仍为 `memory`）、未跑 JDBC 测试、未改前端横幅。

---

## 九、等待你的决定

需要你逐项裁决（**默认全部不批准**）：

1. **是否授权修改 V11**：在两处 `DROP FOREIGN KEY` 后各补一行 `ALTER TABLE job_matches DROP INDEX ...`（共 2 行新增，不改动其他语句）？
2. **是否授权销毁重建** `jobpilot` 库（当前 0 业务数据，已有可还原备份）？
   - 若选「重建」→ 方案 A：干净库全量重跑 V1–V18，得到可信验证结论；
   - 若选「不重建」→ 方案 B：手工回退 6 处 DDL + repair，能通但验证可信度下降。
3. 修复后的执行顺序是否仍按 E.7-F 原计划：迁移 → 只读核验 → **立即 dump 到 `backups/db/`** → 备份成功后才切 `mode=jdbc` → 47 个 JDBC 测试 + 真实并发/回滚测试？

在你答复前，我不会执行任何写操作。

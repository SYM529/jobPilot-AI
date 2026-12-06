# E.20-I：V19 迁移执行前只读核验

## 最终状态：**PASS，附 1 项执行方式硬约束（R-1）**

V19 文件身份、DDL 逐项、迁移连续性、目标库配置、安全检查全部核验通过；**发现并锁定 1 项误连风险（datasource 默认指向开发库），执行时必须规避**。本阶段未连接数据库（3306/3307/3308 均未连）、未执行任何 SQL、未启动/停止/重启 Docker、未修改任何文件（本报告为唯一新增）。

---

## 1. 迁移文件身份 — PASS

| 项 | 实测 |
|---|---|
| 路径 | `server/src/main/resources/db/migration/V19__create_claim_reviews.sql` |
| SHA-256 | `4cfd635f70713269da2f5191d27923ba855574959a37a06f0c082f78842ebc53` —— **与 E.20-G 报告记录逐字一致**（E.20-G 后无任何修改） |
| 编码/BOM/行尾 | UTF-8 可解码、无 BOM、纯 LF（6535 B / 103 行） |
| 同版本冲突 | 目录 19 个迁移文件，`V19*` 仅 1 个，**无冲突** |
| 未登记修改 | 哈希与交付时一致 → 无 |

## 2. DDL 与已批准设计一致性 — PASS（逐项实测）

对照基准：E.20-F-R2 定稿（§五）+ E.20-G 交付。逐项：

| 核对项 | 结果 |
|---|---|
| `claim_review_tasks` 15 列 | ✓ 全部在位（类型/长度/字符集逐字：业务 id `VARCHAR(64) ascii_bin`、status ENUM 三值 default 'pending'、note VARCHAR(1000)、revision INT default 0） |
| `claim_review_records` 8 列 | ✓；`revision INT NOT NULL`（无默认值，强制显式）；status ENUM 仅两值（pending 被 ENUM 排除，与领域构造器一致） |
| 生成列 + 待复核唯一 | ✓ `active_family = IF(status='pending', claim_family_id, NULL) STORED`（MySQL 8.4 语法）；`uk_review_active (user_id, active_family, application_version_id)` |
| revision 约束 | ✓ tasks `chk_review_revision_nonneg (>=0)`；records `uk_record_task_revision (task_id, revision)` + `chk_record_revision_positive (>=1)` |
| 复合外键 | ✓ 实际 **7 条**（任务书写作"六条"，实测 4 条复合租户外键 + `fk_review_user_app_version` 复合 + 2 条单列 `reviewed_by` + 1 条 records→tasks 复合——按用途计数为 5+2，此处如实登记计数差异，非缺陷） |
| 父表唯一键存在性 | ✓ **实测**：V13 L64/65/67（`uk_claims_user_claim` / `uk_claims_user_row` / `uk_claims_user_claim_family`）、V15 L28（`uk_applications_user_row`）、V16 L43（`uk_appver_user_app_row`） |
| records→tasks 用户隔离 | ✓ `fk_record_user_task (user_id, task_id) → tasks(user_id, id)`（父键 = 本迁移 `uk_review_user_row`） |
| 索引 | ✓ `idx_user_status` / `idx_user_family` / `idx_record_task` |
| 删除策略 | ✓ 注释明示 ON DELETE 默认 RESTRICT（G-01 全局未裁决项，与 V13–V18 一致） |
| 软删列 | tasks/records **无 deleted_at**——与 E.20-F-R2 裁决一致（任务生命周期由 status 表达，不软删） |

**与已批准设计的差异：零。**

## 3. 迁移历史与数据库目标 — PASS（附 R-1 误连风险）

| 项 | 实测 |
|---|---|
| 迁移连续性 | 19 个文件，V1–V19 连续无缺号无重复（守卫测试 `E7CMigrationStaticCheckTest` 已锁定上界 19） |
| V19 唯一下一版本 | ✓ |
| V1–V18 未被改动 | 抽查 V1/V13/V18 哈希 = `9c1fbb91…` / `d8b6c228…` / `47b1a6eb…`，与 E.19-A 基线逐字一致 |
| Flyway 版本 | `spring-boot-starter-flyway` + `flyway-mysql`（Boot 4.1.3 BOM，Flyway 12.x）；pom 注释明示"引入后应用启动会自动执行 db/migration" |
| **测试目标库静态配置** | `docker-compose.test.yml`：容器 `jobpilot-mysql-test`、镜像 `mysql:8.4.13`、`MYSQL_DATABASE=${TEST_MYSQL_DATABASE:-jobpilot_test}` → 目标明确为 **3308 / jobpilot_test** |
| **误连防护（测试路径）** | `TestDatabaseGuard`：3308 白名单硬编码（`TEST_DB_PORT_REQUIRED` / `TEST_DB_PORT_NOT_ALLOWED`），测试路径不会连 3306/3307 |

### R-1（硬约束）：应用自动迁移的默认目标是开发库

`application.yml:17`：
```
url: jdbc:mysql://${DB_HOST:mysql}:${DB_PORT:3306}/${DB_NAME:jobpilot}...
```
默认 `${DB_HOST:mysql}`（compose 服务名）+ `${DB_PORT:3306}` + `${DB_NAME:jobpilot}` = **开发库**；且 yml **无 `spring.flyway.enabled=false`**（E.19-A 已发现，pom 注释自证"启动会自动执行迁移"）。

**含义**：绝不能以"`persistence=jdbc` 启动应用"的方式执行 V19——那会连开发库并尝试迁移。**执行必须走 E.19-B2 已验证模式**：项目自带 flyway-core 12.x + 仓库外 Migrate.java，URL 显式指向 `127.0.0.1:3308/jobpilot_test`，账户用 `jobpilot_test`（非 root）。该模式在 E.19-B2 成功执行过 V1–V18（18/18），工具链有历史证据。

## 4. 迁移安全检查 — PASS

全文件 grep 命中 4 处敏感字样，**逐一核实全部为注释或合法列定义**：
- L11 注释"无 UPDATE/DELETE 路径"、L17 注释"NULL 互不冲突"、L38 注释"ON DELETE 行为"
- L59 `ON UPDATE CURRENT_TIMESTAMP`（updated_at 列定义，合法）

**实际语句仅 2 条 CREATE TABLE**。无 DROP / TRUNCATE / DELETE / ALTER 既有表 / INSERT 回填 / RENAME / 任何不可逆行为；V1–V18 零触碰。V19 内容严格等于已批准范围，**无超范围内容**。

## 5. 备份与恢复准备 — PASS（仅检查，未执行）

| 项 | 现状 |
|---|---|
| 备份工具 | 本机 `mysqldump`（MySQL 8.0 客户端 bin）——E.19-B2 实测可用（`--single-transaction --no-tablespaces --set-gtid-purged=OFF --column-statistics=0`） |
| 备份资产先例 | `backups/db/` 6 份历史 dump（E.19-A 时 6/6 SHA-256 MATCH）；E.19-B2 迁移前备份（1581 B，含 `CREATE DATABASE` 与 `Dump completed` 尾标）存于仓库外受保护目录 `%LOCALAPPDATA%\JobPilot\secrets\backups\E.19-B2\` |
| 执行前备份要求 | 对 `jobpilot_test` 全量 dump（schema+数据），存**仓库外受保护目录**（建议 `%LOCALAPPDATA%\JobPilot\secrets\backups\E.20-I\`，继承 R2 的最小 ACL），凭据走 `MYSQL_PWD` 环境变量不进 argv |
| 备份验证标准 | ① exit 0；② 文件尾含 `Dump completed`；③ 含 `CREATE TABLE` 数 ≥ 16（既有表）；④ 记录大小与 SHA-256 |
| 失败恢复方案 | MySQL 8.4 DDL 隐式提交**不可事务回滚**：V19 单文件两表，失败时人工检查——若 tasks 建成 records 未建 → 依序 `DROP TABLE claim_review_records`（若存在）→ `DROP TABLE claim_review_tasks` → 重跑；**先 dump 现场再任何 DROP** |
| 数据丢失风险 | **零**（对既有数据）：V19 只建新表，不触 V1–V18 任何表；回滚只需 DROP 两张新表 |
| flyway_schema_history 现状 | 目标库已有 18 条成功记录（E.19-B2 实测），V19 将作为第 19 条追加——**本阶段未连库，此项为 E.19-B2 历史证据 + 当前推断** |

## 6. 风险与阻断项

| # | 项 | 等级 | 处置 |
|---|---|---|---|
| R-1 | 应用自动迁移默认目标 = 开发库（`mysql:3306/jobpilot`） | **高**（已在 §3 锁定规避方式） | 执行阶段禁止 `persistence=jdbc` 启动方式；用 E.19-B2 模式显式指 3308 |
| R-2 | 目标库当前状态未知（容器是否在跑、V18 后是否有额外变更） | 中 | 执行阶段第一步只读核验容器与 `flyway_schema_history`（本阶段未连库，NOT_RUN） |
| R-3 | FK 真实创建行为 / 生成列在 8.4 的实际表现 | 低 | 静态检查不等价于实机——执行后按 E.19-B2 惯例做结构核验 |
| — | 阻断项 | **无** | 无阻断，具备申请执行的条件 |

## 7. 状态汇总

| 类别 | 项 |
|---|---|
| PASS | 文件身份、DDL 逐项（含 7 FK/3 唯一键/2 CHECK/生成列）、父键实测、迁移连续性、目标库静态配置、安全检查、备份恢复方案 |
| FAIL / ERROR | 无 |
| BLOCKED | 无 |
| NOT_RUN | 数据库侧一切实测（容器状态、`flyway_schema_history` 当前值、3308 可达性）——本阶段禁连 |
| SKIPPED | 无 |

## 8. 合规声明

**本阶段没有连接数据库（3306/3307/3308 均未连）、没有执行 SQL 或 Flyway、没有启动停止或重启 Docker、没有修改任何文件**（本报告为唯一新增）；未输出任何密码/令牌/连接凭据；0 commits；V1–V18 哈希抽查与 E.19-A 基线一致、V19 哈希与 E.20-G 交付一致。

## 9. 执行建议（供授权参考，本阶段不执行）

授权后建议顺序：① 备份 jobpilot_test（受保护目录 + 四项验证标准）→ ② 只读核验容器/迁移历史/3308 可达 → ③ E.19-B2 模式执行 V19（显式 URL，禁启动应用）→ ④ 结构核验（19 条 flyway 记录、18+2 表、生成列/唯一键/FK 实机确认）→ ⑤ `JdbcClaimReviewRepositoryTest` 5 例实跑 → ⑥ `persistence=jdbc` 冒烟。

# E.7-C 报告 — 已批准裁决落地与 Flyway 依赖接入

日期：2026-11-29 ｜ 性质：实际实施（按已批准裁决，未扩大授权）｜ 未连库 / 未启 Docker / 未执行 SQL 与迁移

## 一、执行摘要

| 项 | 结果 |
|---|---|
| Q-20（`action_logs.entity_id = BIGINT`） | **已符合，未修改**（V12 与 Java 两处审计模型均为 long/BIGINT） |
| Q-17（`cause ENUM` 四值） | **落地**：V16 `cause ENUM('create','user_edit','refine','regenerate') NOT NULL`，`generator` 独立 |
| Q-18（复合外键） | **落地**：V16 `(user_id, application_id) → applications(user_id, id)`（父键 V15 已有） |
| Q-19（`approved_by BIGINT NULL` + FK users） | **落地**：V18，可空、单列外键，未改 NOT NULL |
| `.gitignore` 追加 `backups/` | **完成**，`git check-ignore` 生效，无已跟踪文件 |
| Flyway 依赖接入 | **完成**：`spring-boot-starter-flyway:4.1.3`（BOM）+ `flyway-mysql:12.4.0`（BOM 传递 `flyway-core:12.4.0`） |
| 迁移文件 V16/V17/V18 | **新建**（V1–V15 零改动） |
| 无数据库验证 | **PASS**：离线编译、离线全量 941 例（0 FAIL / 0 ERROR）、静态检查 8 例 |
| 真实迁移执行 | **NOT_RUN**（本阶段禁止启动应用/连库） |

## 二、修改前核验

| 项 | 实际 |
|---|---|
| Git | 分支 `main`；工作区 11 项未跟踪（无历史提交，沿用 backups + SHA-256） |
| `backups/` 跟踪状态 | `git ls-files backups` = **0**（未跟踪）→ 无需 `git rm` |
| 迁移版本占用 | 目录内仅 V1–V15，**无 V16+ 文件**（无覆盖风险） |
| E.7-B/E.7-A 报告 | 6 份报告全部在位（含 E.7-A 更正注记） |
| ADR-001 | 已读取，未修改（Flyway 12.x / starter + flyway-mysql / BOM 管版本） |
| 父键前置 | V13 `uk_claims_user_claim`、V14 `uk_evidence_user_ev_claim`、V15 `uk_applications_user_row` **均已存在** |

## 三、`.gitignore` 修复

- 核验：追加前**无** `backups` 规则（仅有 `/docs/adr/ADR-003-mysql-version.md.bak` 单文件规则）；`backups/` 未被跟踪 → 无需取消跟踪。
- 追加（`.gitignore` L102–103，位于既有"本地备份（仅保留在磁盘，不入库）"注释块内）：
  ```
  # 阶段备份与数据库 dump（E.7-C：含 SHA256SUMS 与 .sql.gz，绝不入库）
  backups/
  ```
- 验证证据：
  ```
  git check-ignore -v backups/E7-C-.../pom.xml  → .gitignore:103:backups/
  git check-ignore -v backups/db/test.sql.gz    → .gitignore:103:backups/
  git status --short | grep -c backups          → 0
  git ls-files backups | wc -l                  → 0
  ```
- 未删除/移动任何备份文件；未执行 `git rm`。

## 四、Flyway 依赖接入

### 4.1 pom 变更（`server/pom.xml`，mysql-connector-j 之后）
```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-flyway</artifactId>
</dependency>
<dependency>
  <groupId>org.flywaydb</groupId>
  <artifactId>flyway-mysql</artifactId>
</dependency>
```
- **两个坐标均无 `<version>`**（BOM 管理，符合 ADR-001"不得手工固定版本"）；
- 未降级 Spring Boot（parent 仍 4.1.3）、未改 JDK 17、未替换迁移框架。

### 4.2 实际解析与下载记录
```
mvnw dependency:tree -Dincludes=org.flywaydb:*,org.springframework.boot:spring-boot-starter-flyway
  +- org.springframework.boot:spring-boot-starter-flyway:jar:4.1.3:compile
  \- org.flywaydb:flyway-mysql:jar:12.4.0:compile
     \- org.flywaydb:flyway-core:jar:12.4.0:compile
  BUILD SUCCESS
```
下载（`mvnw compile` 触发，来源 central，全部成功）：
| 文件 | 大小 | 来源 |
|---|---|---|
| `spring-boot-starter-flyway-4.1.3.jar` | 4.8 kB | repo.maven.apache.org（central） |
| `spring-boot-flyway-4.1.3.jar` | 77 kB | 同上 |
| `flyway-core-12.4.0.jar` | 768 kB | 同上 |
| `flyway-mysql-12.4.0.jar` | 30 kB | 同上 |

落地确认：`~/.m2/repository/org/flywaydb/flyway-core/12.4.0/flyway-core-12.4.0.jar`、`.../flyway-mysql/12.4.0/flyway-mysql-12.4.0.jar` 均存在。**无版本冲突**（树中 flyway 仅 12.4.0 一个版本）。

### 4.3 离线可用性
```
./mvnw -o -q compile   → EXIT=0（离线模式，证明依赖已本地可用）
```

### 4.4 迁移未触发（如实）
本阶段**未启动 Spring Boot**，因此 Flyway 自动迁移从未执行；`@SpringBootTest` 由 `JOBPILOT_RUN_STARTUP_TEST` 门控（默认 skipped）。**注意**：从现在起应用启动会自动执行 `db/migration` —— 联调时必须先备份再启动（见 E.7-B 备份方案）。

## 五、V16 / V17 / V18 落地

### V16 `application_versions`（`V16__create_application_versions.sql`）
```
id PK / user_id / application_id / version_no INT / kind ENUM(4) / content_json JSON NOT NULL
content_hash CHAR(64) ascii_bin NOT NULL / cause ENUM('create','user_edit','refine','regenerate') NOT NULL
generator VARCHAR(64) NULL / created_at DATETIME DEFAULT CURRENT_TIMESTAMP
UNIQUE uk_appver_user_app_row (user_id, application_id, id)   ← FK-C10 父键
UNIQUE uk_appver_user_row     (user_id, id)                   ← FK-C9 父键
UNIQUE uk_appver_app_kind_no  (application_id, kind, version_no)
KEY idx_app (application_id)
FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id)   ← Q-18
```
- 列序铁律（ddl-spec §5.1）：两个父键唯一键的列序与后续 FK 的引用列**完全一致**；
- 未写 `ON DELETE`（全局 G-01 未裁决 → 默认 RESTRICT，与 V1–V15 一致）。

### V17 `generation_claim_refs`
```
UNIQUE uk_genrefs_version_bullet_claim (application_version_id, bullet_index, claim_id)
FK (user_id, claim_id)                  → claims (user_id, claim_id)                    [V13 父键]
FK (user_id, evidence_id, claim_id)     → claim_evidence (user_id, evidence_id, claim_id)[V14 父键]
FK (user_id, application_version_id)    → application_versions (user_id, id)            [V16 父键]
claim_role ENUM('primary','supporting')；evidence_id 可空（MATCH SIMPLE：非空才校验）
```
无待决项，按冻结 §3.8 落地；唯一键**不含 user_id**（规格明确，理由已写入文件头）。

### V18 `approvals`
```
content_type ENUM(4) / content_hash CHAR(64) / version_no INT
status ENUM('drafted','reviewed','approved','voided','consumed')   ← 五值严格取自规格
approved_at NULL / approved_by BIGINT NULL / consumed_at NULL / expires_at NULL / created_at
UNIQUE uk_approvals_app_type_no (application_id, content_type, version_no)
KEY idx_user_status (user_id, status)
FK (user_id, application_id, application_version_id) → application_versions (user_id, application_id, id)  ← FK-C10
FK (user_id, application_id)                         → applications (user_id, id)                        ← FK-C11
FK (approved_by)                                     → users (id)                                     ← Q-19
```

## 六、Q-17 ~ Q-20 落实对照

| 裁决 | 落实位置 | 核验方式 |
|---|---|---|
| Q-20 = BIGINT | V12（既有，未改）；`ClaimAuditLog.record(..., long claimRowId, ...)`、`ApprovalAuditLog.Entry(long entityId, ...)` 均已是 long | `E7CMigrationStaticCheckTest.v12EntityIdIsBigint` |
| Q-17 = 4 值 ENUM | V16 `cause` | `v16CauseEnumMatchesApprovedDecision`（含"不得追加取值"断言） |
| Q-18 = 复合 FK | V16 FK + V15 父键存在性 | `v16CompositeForeignKeyMatchesApprovedDecision` |
| Q-19 = BIGINT NULL + FK users | V18 `approved_by` | `v18ApprovedByMatchesApprovedDecision`（含"不得 NOT NULL"断言） |

**关于 Java 领域模型（如实）**：`ApplicationVersion` 仍无 `cause` 字段（JDBC 仓储尚未实现，表也未被代码使用）。本阶段只落地"已批准的数据库结构"，**不把内存 Store 伪装成已持久化**。写入阶段的映射约定（待 JDBC 实现时执行，本阶段不写代码）：
- 首版本创建 / 首次生成 → `create`；手工编辑 → `user_edit`；基于反馈精修 → `refine`；重新生成 → `regenerate`；
- `generator` 继续保留具体实现标识（`manual-create` / `manual-edit` / `generation:local-template-v1`），与 `cause` 不混用。

`Approval` 领域模型同样未加 `approvedBy`（V18 表尚未被代码使用）；当前批准人=认证用户本人由服务层保证，实施 JDBC 写入时 `approved_by` 取 `userId`，**不接受客户端传入**。

## 七、测试与验证（真实命令、退出码）

| # | 命令 | 结果 |
|---|---|---|
| 1 | `./mvnw dependency:tree -Dincludes=org.flywaydb:*,...` | **PASS**（4.1.3 / 12.4.0，BUILD SUCCESS） |
| 2 | `./mvnw compile`（联网，触发下载） | **PASS**（4 个 jar 全部 Downloaded） |
| 3 | `./mvnw -o -q compile` | **PASS**（EXIT=0，离线可用） |
| 4 | `./mvnw test -Dtest='E7CMigrationStaticCheckTest,ApplicationMigrationStaticCheckTest'` | **PASS：11 = 11**（新 8 + 旧 3） |
| 5 | `./mvnw -o test`（离线全量） | **PASS：941 = 893 通过 + 0 FAIL + 0 ERROR + 48 Skipped** |
| 6 | `git check-ignore -v backups/...` | **PASS**（命中 `.gitignore:103`） |
| 7 | 前端 typecheck/build | **NOT_RUN**（本阶段未改前端，按提示词"仅在相关代码有变更时"） |
| 8 | 真实迁移 / JDBC 验证 | **NOT_RUN / BLOCKED**（禁止连库；46 例 JDBC 仍 BLOCKED） |

**新增静态检查 8 例**：版本唯一连续（V1–V18）、无危险语句、Q-20 V12 BIGINT、Q-17 四值 ENUM、Q-18 复合 FK + 父键、V17 唯一键与三条 FK + 父键、Q-19 approved_by 可空 + FK、V1–V15 未被改动。

**既有测试的更新（如实）**：`ApplicationMigrationStaticCheckTest.frozenGapMigrationsAreWithheld` 原断言"裁决前不得存在 V16"——Q-17/Q-18 裁决后该断言已过时，**方向反转为"V16 必须存在"**（不是删除测试）；逐项约束由新增 8 例覆盖。

## 八、备份与哈希

备份：`backups/E7-C-20261129T1625Z/`（`SHA256SUMS` 已 `sha256sum -c` 通过）

| 文件 | 修改后（前 16 位） | 基线（前 16 位） |
|---|---|---|
| `.gitignore` | `675435cc…` | `8a797511…` |
| `server/pom.xml` | `94d7489f…` | `29b1ba0e…` |
| `V16__create_application_versions.sql` | `b6b98e2d…` | —（新） |
| `V17__create_generation_claim_refs.sql` | `c2dd81bc…` | —（新） |
| `V18__create_approvals.sql` | `47b1a6eb…` | —（新） |
| `E7CMigrationStaticCheckTest.java` | `0bcd86d8…` | —（新） |
| `ApplicationMigrationStaticCheckTest.java` | `7db99516…` | —（断言方向更新） |

## 九、未完成 / 未验证（如实）

| 项 | 状态 | 原因/后续 |
|---|---|---|
| 真实 Flyway 迁移（`flyway_schema_history`、18 张表） | **NOT_RUN** | 需 MySQL + 授权启动应用；必须"先备份再启动" |
| JDBC 仓储实现（application_versions/refs/approvals） | **未做** | 不在本阶段授权范围；内存 Store 继续承载，`persistence=in_memory` 标注不变 |
| `content_json` 的 JSON 结构 | **未定** | 实现阶段决定（纯文本建议 `{"text": "..."}`），不属裁决 |
| `cause` / `approved_by` 的写入代码 | **未做** | 待 JDBC 实现（映射约定见 §六） |
| 46 例 JDBC 测试 | **BLOCKED** | 需数据库环境 |
| V16–V18 的实机 DDL 校验（FK 能否建、JSON 默认值等） | **BLOCKED** | 需 MySQL；静态检查已覆盖列序/父键/命名 |

## 十、边界确认
未启动 Docker/Compose、未连接任何 MySQL、未执行 SQL 或 Flyway 迁移、未启动 Spring Boot、未创建/修改 `.env`、未注入密钥、未执行备份/恢复、未修改 V1–V15 与 Accepted ADR、未处理其他未决项（Q-11/Q-12/Q-02）、未 commit/push、未投递或发送。

## 十一、结论与下一步
已批准的 Q-17/Q-18/Q-19 已在 V16–V18 精确落地，Q-20 确认无需改动；Flyway 依赖按 ADR-001 接入且离线可用；`.gitignore` 已阻止备份入库；无数据库验证全部通过（941 例，0 FAIL/0 ERROR）。

**下一步（需授权）**：启动 MySQL → 备份 → 启动应用触发迁移 → 核对 `flyway_schema_history`（18 行）与表结构 → 再推进 JDBC 仓储落地（届时才可把 `persistence=in_memory` 改为持久化）。

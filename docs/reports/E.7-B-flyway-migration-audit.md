# E.7-B 报告一 — Flyway 迁移机制核验

日期：2026-11-29 ｜ 性质：**只读核验**（未下载依赖、未改 pom、未执行 Flyway）

## 一、ADR-001 原文（Accepted，优先遵循）

`docs/adr/ADR-001-spring-boot-version.md`：

| 位置 | 原文 |
|---|---|
| L51（技术栈表） | `\| **Flyway** \| **12.x** \| 必须 spring-boot-starter-flyway；MySQL 另需 **flyway-mysql** \| Flyway 迁移（E.1） \|` |
| L66（§3.1 Starter 模块化调整） | `\| Flyway \| spring-boot-starter-flyway + flyway-mysql \|` |
| L54（同表注） | 「实际版本一律以 **4.1.3 BOM 解析结果为准**（`mvn dependency:tree`），不得据本表手动固定版本号」 |

**结论：ADR 已明确"用 Flyway（12.x 线，BOM 管版本）+ 两个坐标"，未采纳 ddl-spec 的 F-2 备选。本阶段按 ADR 推进，不改 F-2。**

## 二、当前工程状态

| 项 | 实际 | 判定 |
|---|---|---|
| `server/pom.xml` parent | `spring-boot-starter-parent 4.1.3`（L9–12） | PASS（版本唯一来源） |
| Java | `java.version=17`、UTF-8（L23–25） | PASS |
| 已有相关依赖 | `spring-boot-starter-jdbc`（L48）、`mysql-connector-j`（L54，BOM 管版本） | PASS |
| **Flyway 依赖** | **不存在**（`grep flyway server/pom.xml` 无结果；`mvnw` 存在但未涉及） | **FAIL（与 ADR 不一致）** |
| 本地 Maven 仓库 | `~/.m2/repository/org/flywaydb/` 下**只有** `maven-metadata-*.xml` 与 `resolver-status.properties`，**无 flyway-core / flyway-mysql 的 jar 或 pom** | **BLOCKED**：加依赖需联网下载 |
| 迁移执行路径 | 无 Flyway → V1–V15 无执行引擎（也无自研迁移器） | **BLOCKED**（E.7-A 已记录） |

## 三、依赖坐标与版本管理方式（不执行，仅结论）

- 坐标：`org.springframework.boot:spring-boot-starter-flyway` + `org.flywaydb:flyway-mysql`；
- 版本：**两个都不写 `<version>`**，由 4.1.3 BOM 决定（ADR 明文禁止手工固定）；`flyway-core` 由 starter 传递引入，不单独声明；
- 预期影响：加入 starter 后 Spring Boot 自动配置会在启动时执行 `db/migration` 下的迁移（`spring.flyway.enabled` 默认 true），**即应用启动 = 自动建表**；这与"迁移前必须备份"的要求绑定，必须在联调计划中前置（见报告四）。

## 四、迁移文件核验（V1–V15）

| 检查项 | 结果 | 证据 |
|---|---|---|
| 文件数 | **15 = 15** | `ls server/src/main/resources/db/migration/` |
| 命名规范 | 全部 `V{n}__{snake_case}.sql` | 如 `V15__create_applications.sql` |
| 版本连续性 | V1…V15 **无缺号、无重复** | 同上 |
| 危险语句 | **无** `DROP TABLE` / `TRUNCATE` / `DELETE FROM` | 全目录 grep 为空 |
| 顺序依赖（关键） | V6 注释明确 `V4 → V5 → V6`（`resumes.current_version_id` 复合 FK 需 `resume_versions` 先建）；V15 依赖 V1/V4/V5/V7 | `V6__alter_resumes_add_current_version_fk.sql` L10–18；`V15` FK 三行 |
| 时间列 | V15 含 `created_at` + `updated_at`（均 `DEFAULT CURRENT_TIMESTAMP`）；V12 含 `created_at` | V15 L22–23、V12 L52 |
| 待决项内嵌 | **V12 `entity_id BIGINT`**（文件注释自标【待决】Q-20）；`applications` 的 `resume_version_id` FK 未写 `ON DELETE`（全局 G-01 待决） | V12 L18/L44、V15 L33–34 |
| 缺失的表 | `application_versions`（V16）、`generation_claim_refs`、`approvals` 均**无迁移文件** | Q-17/Q-18/Q-19 阻断，见报告二 |

## 五、不一致清单（ADR-001 × 迁移文件 × 当前代码）

| # | 不一致 | 位置 | 影响 | 建议 |
|---|---|---|---|---|
| 1 | **ADR 要求 Flyway，pom 无依赖** | ADR-001 L51/L66 vs `pom.xml` L28–100 | 15 个迁移无法执行；46 例 JDBC 测试永久 BLOCKED | 授权联网下载并加两个坐标（不写版本），再验证 `dependency:tree` |
| 2 | V12 按 Q-20 **候选值**成文（`entity_id BIGINT`）且自标待决 | `V12__create_action_logs.sql` L18 | 若裁决为 VARCHAR，需改列型（迁移未执行，改动成本低；但"候选当裁决"的风险在于执行后才改） | 先裁决 Q-20 再执行 V12；或在执行前确认接受候选 |
| 3 | `application_versions.cause` 无取值，但 E.6 已用 `generator` 字符串承载来源 | ddl-spec L528 vs `ApplicationVersion.generator` | 落库时 cause 无值可填 → V16 无法编写 | 裁决 Q-17（报告二推荐 4 值 ENUM + generator 分工） |
| 4 | `applications` 未含 `content_hash`（D.2 已删）而审批一致性依赖 `application_versions.content_hash` | ddl-spec §3.12「D.2 已删除」 | 审批校验必须读版本行；V16 未建前审批只能内存 | 无需改；V16 一并落地 |
| 5 | `.env.example` 的 `SERVER_PORT`/`AI_PORT` 曾被判断为"未生效"（E.7-A §六） | 实际 compose L61/L95 已引用 | 仅是文档判断偏差，非代码不一致 | 见报告三纠正 |

## 六、逐项结论

| 项 | 状态 |
|---|---|
| ADR-001 Flyway 原文提取 | **PASS** |
| BOM/依赖管理方式确认 | **PASS**（BOM 管版本，禁止手工固定） |
| pom 与 ADR 一致性 | **FAIL**（缺 `spring-boot-starter-flyway` + `flyway-mysql`） |
| 本地仓库可用性 | **BLOCKED**（无 jar，需联网） |
| 迁移文件命名/连续性/危险语句 | **PASS** |
| 迁移顺序依赖 | **PASS**（V4→V5→V6 明确；V15 依赖成立） |
| 执行迁移 / `flyway info` | **NOT_RUN**（本阶段禁止） |

## 七、最小实施计划（待授权，本阶段未执行）
1. 联网后执行 `./mvnw -q dependency:get` 或直接加依赖让 Maven 解析（**需授权下载**);
2. `pom.xml` 增加 2 个坐标（**不写 version**），`./mvnw -q dependency:tree | grep flyway` 验证 BOM 解析版本（预期 12.x）；
3. 确认 `spring.flyway.enabled` 是否需要显式配置（默认 true 会在启动时迁移）；
4. 联调前按报告四完成备份，再启动应用让 Flyway 执行 V1–V15；
5. 核对 `flyway_schema_history` 15 行、`SHOW TABLES` 与规格一致。

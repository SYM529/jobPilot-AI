# E.7-A 报告二 — 数据库联调准备（只读核验）

日期：2026-11-29 ｜ 性质：**只读核验 + 操作计划**（未连接 MySQL、未启 Docker、未执行 SQL/Flyway）

## 一、版本与镜像要求

| 项 | 要求 | 实际 | 结论 |
|---|---|---|---|
| MySQL 版本 | `DatabaseVersionGuard`：`major==8 && minor==4 && patch>=13` | ADR-003 固定 **mysql:8.4.13**（2026-10-20 发布，8.4 LTS）；`docker-compose.yml` 镜像 `mysql:8.4.13` | **一致**（镜像版本恰好等于最低要求的下界） |
| 版本比较实现 | 整数元组（禁止字符串/浮点比较） | `VERSION_PREFIX` 正则取三段整数后逐段比较；`DatabaseVersionGuardTest` 14 例覆盖（含 `8.10.0` 反例） | **PASS** |
| 时区 | 会话 `@@session.time_zone` 必须为字面 `+00:00`（不允许 `SYSTEM`） | compose `--default-time-zone=+00:00` + `TZ=UTC`；JDBC URL `connectionTimeZone=SERVER`（继承服务器时区） | **PASS（静态一致，未实测）** |
| 字符集 | utf8mb4 | compose `--character-set-server=utf8mb4`；URL `characterEncoding=utf8`；连接 `useSSL=false`、`allowPublicKeyRetrieval=true`（仅本地） | **PASS（静态一致）** |

## 二、端口与连接参数

| 场景 | 主机 | 端口 | 依据 |
|---|---|---|---|
| 容器 → 容器 | 服务名 `mysql` | **3306** | compose 服务名；`application.yml` 默认值 `${DB_HOST:mysql}:${DB_PORT:3306}` |
| 宿主机 → 容器 | `127.0.0.1` | **3307** | compose `ports: "${MYSQL_PORT:-3307}:3306"`；本机 MySQL80 已占用 3306 |
| 本机直接跑 Spring Boot | 需显式 `DB_HOST=127.0.0.1`、`DB_PORT=3307` | 3307 | 默认值是容器网络语义，直连必须覆盖 |
| 应用端口 | `application.yml` `server.port: 8080` 硬编码 | `.env.example` 声明 `SERVER_PORT=8081` | **不一致**：环境变量当前不生效（见 §六 观察项） |

## 三、迁移文件清单与顺序依赖（只读核验）

15 个文件齐全：`V1`–`V15`（`server/src/main/resources/db/migration/`）。

| 版本 | 内容 | 关键依赖 |
|---|---|---|
| V1 | `users` | 根表 |
| V2 | `user_sessions` | → users |
| V3 | `user_profiles` | → users |
| V4 | `resumes`（含 `current_version_id` 列，**不建 FK**） | → users |
| V5 | `resume_versions` + `uk_versions_user_resume_id (user_id, resume_id, id)` | → users、resumes |
| V6 | `resumes` 补**复合外键** `(user_id,id,current_version_id) → resume_versions(user_id,resume_id,id)` | 必须在 V5 之后（V6 注释明确"V4 → V5 → V6，无循环依赖"） |
| V7 | `jobs` | → users |
| V8 | `job_field_provenance` | → jobs |
| V9 | `job_matches`（唯一键 user/job/version/model/weight） | → users、jobs、resumes、resume_versions |
| V10 | `jobs` 补唯一约束 | 依赖 V7 |
| V11 | `job_matches` decisions 列调整 | 依赖 V9 |
| V12 | `action_logs` | → users |
| V13 | `claims` | → users |
| V14 | `claim_evidence` | → claims、users |
| V15 | `applications`：`UNIQUE(user_id, job_id)`、`UNIQUE(user_id, id)`；FK → users / jobs / resume_versions | 依赖 V1、V4、V5、V7 |

**顺序结论**：现有编号已满足依赖（V6 明确要求 V4→V5→V6）；未见循环依赖；V15 的 `resume_version_id` 可为空（`ON DELETE` 行为未规定，属全局 G-01 待决，不影响建表）。

## 四、迁移执行机制：**缺失（BLOCKED）**

| 项 | 实际 |
|---|---|
| ADR-001 要求 | `spring-boot-starter-flyway` + `flyway-mysql`（Flyway 12.x） |
| `server/pom.xml` 依赖 | webmvc / validation / actuator / **jdbc** / **mysql-connector-j** / webmvc-test / test / spring-security-crypto / spring-security-core / bcprov / nimbus-jose-jwt —— **无任何 flyway 依赖** |
| 全仓 `flyway` 命中 | 仅出现在 `docs/adr/ADR-001`、`docs/adr/ADR-003`、`docs/phase-d/phase-d-ddl-spec.md`（含 §13 对"禁用 Flyway 自动迁移、改独立迁移步骤"的备选方案 F-2） |
| 结论 | **V1–V15 目前没有任何执行引擎**：既未通过 Flyway（依赖缺失），也无自研迁移器。46 例 JDBC 测试 BLOCKED 与"迁移未执行"是同一根因的两面 |

**需要的裁决（不擅自决定）**：
- 方案 A：按 ADR-001 加入 `spring-boot-starter-flyway` + `flyway-mysql`（属**新增依赖**，本阶段禁止）；
- 方案 B：按 ddl-spec F-2 的备选——`spring.flyway.enabled=false` + 独立迁移步骤（需新增运维步骤与脚本，需授权）。

无论哪种，**必须先有该裁决才能进入真实联调**；在此之前任何"建表"操作都不具备可复现的执行路径。

## 五、V15 后续迁移与 Q-17/Q-18/Q-19/Q-20 的阻断关系

| 表 | 状态 | 阻断它的裁决 | 后果（当前系统行为） |
|---|---|---|---|
| `applications`（V15） | 已编写、未执行 | 无（可随迁移机制落地执行） | 申请记录依赖 MySQL；内存测试替身可用 |
| `application_versions` | **未编写** | **Q-17**：`cause` ENUM 取值未定；**Q-18**：→ applications 的 FK 形式未定 | 材料版本只能内存承载（E.6-A 起），重启丢失 |
| `generation_claim_refs` | **未编写** | 依赖 `application_versions`（Q-17/Q-18） | 引用快照同样内存承载 |
| `approvals` | **未编写** | **Q-19**：`approved_by` 类型未定；且 FK 依赖 `application_versions` | 审批只能内存承载（E.6-C），`persistence=in_memory` |
| `action_logs` | **V12 已编写、未执行**（`entity_id BIGINT NOT NULL`，文件注释明确标注【待决】Q-20，候选 BIGINT 并说明"若裁决为 VARCHAR 改列型即可"） | **Q-20**（`entity_id` 最终类型） | 审批审计只能内存承载 |

> 注：V12 已在"候选类型 BIGINT"下成文并自标待决——执行该迁移前应确认 Q-20 已裁决或明确接受候选值，避免"执行后才改列型"。本阶段只读，不作裁决。

**结论**：审批与材料版本的持久化**不可能先于 Q-17/Q-18/Q-19/Q-20 裁决**完成；E.6-C/E.6-E 的 `persistence=in_memory` 标注在裁决前必须继续保留。

## 六、观察项与配置不一致（记录，不擅自修改）

1. **`server.port` 不一致**：`application.yml` 硬编码 `8080`，`.env.example` 声明 `SERVER_PORT=8081`（该变量未被 `application.yml` 引用）→ 当前环境变量无效；联调前需裁决以哪个为准。
2. **无测试专用配置**：`server/src/test/resources` 不存在，测试与生产共享 `application.yml`（datasource host 默认 `mysql`、`DB_USER`/`DB_PASSWORD` 无默认值）。这是 `contextLoads` 无 DB 即失败的诱因（见报告一）。
3. **本机 3306 冲突**：compose 已用 3307 规避（注释与 `.env.example` 一致），但需在联调时确认本机 MySQL80 服务状态，避免误连到本机 MySQL80（版本/时区均不符，会触发 guard 拒绝——这属于**正确行为**，不是缺陷）。
4. **凭据来源**：`DB_USER`/`DB_PASSWORD` 必填且无默认；联调时必须由环境变量提供（不得写入代码或提交 `.env`）。

## 七、备份与恢复验证：**BLOCKED**

| 项 | 实际 |
|---|---|
| `backups/` 内容 | 8 个目录（E6-B1a ~ E6-E），全部是**源代码文件备份** + `SHA256SUMS` 校验清单 |
| 数据库备份 | **无**（无 `mysqldump` 记录、无 `.sql` 备份、无恢复演练记录） |
| 结论 | 真实联调前必须建立"迁移前 dump + 恢复验证"步骤（需授权执行，本阶段未执行） |

## 八、联调操作计划（待单独授权，本阶段未执行）

| # | 步骤 | 前置/校验 |
|---|---|---|
| 1 | 从 `.env.example` 复制本地 `.env` 并填写随机密码（不提交） | 需用户授权创建 `.env` |
| 2 | 确认本机 3306 被占用的进程（MySQL80）不参与本项目；compose 用 3307 | `netstat`/服务检查 |
| 3 | 裁决迁移机制（Flyway 依赖 vs 独立迁移步骤） | §四 |
| 4 | 启动 `docker compose up -d mysql`，等待 healthcheck 通过 | 需授权启动 Docker |
| 5 | 版本/时区/字符集实测：`SELECT VERSION()` / `SELECT @@session.time_zone` / `SHOW VARIABLES LIKE 'character_set_server'` | 期望 `8.4.13` / `+00:00` / `utf8mb4` |
| 6 | **迁移前 dump**（空库也执行一次，验证备份链路）并记录恢复演练 | §七 |
| 7 | 执行 V1–V15 迁移并核对 `flyway_schema_history`（或等价迁移记录） | 依据 §3 顺序 |
| 8 | 以 `DB_HOST=127.0.0.1 DB_PORT=3307` + 真实凭据启动应用，观察 guard 通过日志；启用 `JOBPILOT_RUN_STARTUP_TEST=true` 跑启动测试；再跑 46 例 JDBC 测试 | 需授权连接数据库 |

## 九、逐项结论

| 项 | 状态 |
|---|---|
| MySQL 版本要求与镜像一致 | **PASS**（静态） |
| 时区/字符集/连接参数一致 | **PASS**（静态） |
| 端口规划（3307/3306/本机直连覆盖） | **PASS**（静态） |
| 迁移文件完整性与顺序依赖 | **PASS**（15 个文件齐全、依赖链成立） |
| 迁移执行机制（Flyway） | **BLOCKED**：pom 无 flyway 依赖，需裁决（禁止本阶段新增依赖） |
| `application_versions`/`generation_claim_refs` 迁移 | **BLOCKED**：Q-17/Q-18 |
| `approvals` 迁移 | **BLOCKED**：Q-19 + 依赖上一行 |
| `action_logs` 迁移 | **BLOCKED**：Q-20（`entity_id` 类型） |
| 数据库备份与恢复验证 | **BLOCKED**：不存在，需授权建立 |
| 真实连接/迁移/启动实测 | **NOT_RUN**：本阶段禁止连接数据库与执行 SQL |

## 十、边界确认
未连接 MySQL、未启动 Docker、未执行任何 SQL/Flyway 迁移、未创建 `.env`、未注入密钥、未修改 ADR/冻结 DDL/迁移文件、未裁决 Q-17/Q-18/Q-19/Q-20、未安装/升级依赖。

**结论**：环境要求与迁移资产已核验清楚；**真正阻断联调的是两件事**——①迁移执行机制缺失（Flyway 依赖未加，需裁决）；②Q-17~Q-20 未裁决导致后续表无法编写。这两项都需用户明确授权/裁决后才能推进，不能由本阶段自行决定。

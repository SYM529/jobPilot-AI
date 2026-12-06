# E.19-A 阶段零基线报告（只读核验）

- 阶段：E.19-A 真实环境验证准备与执行方案核验
- 执行时间：2026-12-03 17:32–18:05（CST）
- 执行性质：**只读核验 + 方案编制**。未启动/停止任何容器，未连接数据库，未执行 SQL/Flyway，未修改任何既有文件
- 上游：E.18（人工验收通过并关闭，结论 PASS（有限范围））
- 本阶段产出：4 份新增报告（本文件 + environment-readiness + database-validation-plan + risk-and-recovery-plan）

> **证据口径**：PASS = 已实际执行且通过；BLOCKED = 受授权/环境限制未执行；NOT_RUN = 未执行。SKIPPED / BLOCKED / NOT_RUN 一律不计入 PASS。

---

## 1. 仓库与 Git 状态（实测，非引用历史）

命令：`git rev-parse --show-toplevel`、`git branch --show-current`、`git rev-parse --verify HEAD`、`git rev-list --count --all`、`git status --porcelain=v1 -uall`、`git diff --cached --name-only`、`git diff --name-only`、`git stash list`

| 项 | 实测值 | 结论 |
|---|---|---|
| Git 根目录 | `E:/WorkBuddy/JobPilot AI/jobpilot` | 与任务书一致 |
| 当前分支 | `main` | 一致 |
| HEAD | **不存在**（`fatal: Needed a single revision`） | 0 commits，符合"未提交"约束 |
| 提交总数（`--all`） | **0** | 一致 |
| 未跟踪（折叠模式） | **10 项**（`.env.example`、`.gitattributes`、`.gitignore`、`ai/`、`docker-compose.yml`、`docs/`、`nginx/`、`scripts/`、`server/`、`web/`） | 与 E.18 记录一致 |
| 未跟踪（`-uall` 展开） | **566 个文件条目** | **与历史"10 项"表述不同，属统计口径差异，非状态变化**（历史用折叠模式） |
| 已暂存 | 0 | 一致 |
| 已修改（tracked） | 0（无 HEAD，无法产生 tracked 差异） | 一致 |
| 已删除 | 0 | 一致 |
| stash | 0 | 一致 |
| 未提交的用户工作 | 即上述 10 个未跟踪顶层条目，全部为 E.10-C～E.18 既有交付 | 未清理、未触碰 |

**E.18 关闭后是否有新增/改动**：`find . -newermt "2026-11-30 23:05"`（排除 `.git`/`target`/`node_modules`/`dist`/`__pycache__`）返回**空**。结论：仓库在 E.18 关闭后至本阶段开始前**无任何文件变动**。

---

## 2. E.18 交付物核验

| 文件 | 存在 | SHA-256 前 16 位 | 与 E.18 报告 §10 对比 |
|---|---|---|---|
| `docs/reports/E.18-product-reliability-workflow-verification.md` | 是 | `f2370bf8978edf76` | 报告仅写"见仓库当前文件"，无冲突 |
| `docs/reports/E.18-phase0-baseline.md` | 是 | `a0e0e4a8a2d966d3` | **MATCH** `a0e0e4a8…d761` |
| `docs/reports/E.18-real-environment-verification-matrix.md` | 是 | `b570dcc68a3b3ce2` | **MATCH** `b570dcc6…64ca` |
| `web/scripts/check-routes.mjs` | 是 | `d94385ae1746551c` | **MATCH** `d94385ae…8341` |
| `server/.../common/contract/FrontendApiContractTest.java` | 是 | `8bd1a223da61dea4` | **MATCH** `8bd1a223…5a53` |

**保留的原始状态（不得改写为已验证）**：

- E.18 结论：**PASS（有限范围）**
- 矩阵 §1–§7：**BLOCKED**（未授权 Docker/MySQL）
- 矩阵 §8 浏览器、§9 端到端：**NOT_RUN**
- 77 个 JDBC 相关用例：**SKIPPED**，不计入 PASS
- 全量统计：1188 运行 / 1111 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED（108 个 Surefire XML，本阶段只复核 XML 字段，未重跑）

---

## 3. 冻结文件核验

### 3.1 ADR

| 文件 | mtime | SHA-256 前 16 位 |
|---|---|---|
| `docs/adr/ADR-001-spring-boot-version.md` | 2026-11-23 20:08 | `a389d693ae0703db` |
| `docs/adr/ADR-002-user-sessions.md` | 2026-11-23 20:00 | `4891502b55cf0901` |
| `docs/adr/ADR-003-mysql-version.md` | 2026-11-23 20:12 | `8082a60bc71ec7ca` |

一致性：三份 ADR 的 mtime 全部停留在 2026-11-23（与 E.18 §14 记录一致），**无本阶段修改**。

附带发现（既有文件，非本阶段产物）：`docs/adr/ADR-003-mysql-version.md.bak`（mtime 2026-11-23 20:11，SHA-256 `d90c34131674eaab`）。这是 ADR-003 定稿时的备份残留，未被 Git 跟踪规则单独处理（全部未跟踪）。**登记为观察项，不清理、不修改**。

### 3.2 数据库迁移 V1–V18

目录：`server/src/main/resources/db/migration/`，共 **18 个文件**，编号连续无缺、无重复：

| 版本 | 文件 | mtime | SHA-256 前 16 位 |
|---|---|---|---|
| V1 | `V1__create_users.sql` | 2026-11-27 15:42 | `9c1fbb91c2d4faa4` |
| V2 | `V2__create_user_sessions.sql` | 2026-11-27 15:42 | `b90002ece85a93df` |
| V3 | `V3__create_user_profiles.sql` | 2026-11-27 19:39 | `604febdb27ef8485` |
| V4 | `V4__create_resumes.sql` | 2026-11-27 20:32 | `f53cc1c49b01ff82` |
| V5 | `V5__create_resume_versions.sql` | 2026-11-27 20:33 | `2a86579f53a2b2d3` |
| V6 | `V6__alter_resumes_add_current_version_fk.sql` | 2026-11-27 20:33 | `9a78bb8652960fd1` |
| V7 | `V7__create_jobs.sql` | 2026-11-27 20:53 | `cf3c32564868fe22` |
| V8 | `V8__create_job_field_provenance.sql` | 2026-11-27 20:53 | `8f8200e3a7dc4866` |
| V9 | `V9__create_job_matches.sql` | 2026-11-27 21:20 | `e8b0f9c94deddf98` |
| V10 | `V10__alter_jobs_add_user_id_unique.sql` | 2026-11-27 21:54 | `60cfdfd9df6d9b76` |
| V11 | `V11__alter_job_matches_decisions.sql` | 2026-11-29 17:34 | `7643f6def0b8a5c4` |
| V12 | `V12__create_action_logs.sql` | 2026-11-27 22:22 | `d8d90da19cc3a95f` |
| V13 | `V13__create_claims.sql` | 2026-11-27 22:22 | `d8b6c228da4a401e` |
| V14 | `V14__create_claim_evidence.sql` | 2026-11-27 22:22 | `7cd1fe64dcc3193b` |
| V15 | `V15__create_applications.sql` | 2026-11-28 17:07 | `f71eada25247629f` |
| V16 | `V16__create_application_versions.sql` | 2026-11-29 16:23 | `b6b98e2d3db67776` |
| V17 | `V17__create_generation_claim_refs.sql` | 2026-11-29 16:23 | `c2dd81bc1e09289c` |
| V18 | `V18__create_approvals.sql` | 2026-11-29 16:23 | `47b1a6eb12b0ac06` |

- **无 V19**（目录内不存在任何 `V19*` 文件）
- 无重命名、无删除痕迹（全部 mtime ≤ 2026-11-29）
- 未新增迁移（本阶段零文件写入，见 §6）

---

## 4. 与历史报告的关键差异登记（实测优先）

| 编号 | 历史表述 | 本次实测 | 处置 |
|---|---|---|---|
| P-1 | "10 项未跟踪" | 折叠模式 10 项，`-uall` 展开为 566 个文件条目 | 口径差异，非状态变化；本报告两种口径同时登记 |
| P-2 | E.18 §12："本阶段未授权启动 Docker 或连接数据库"、"Docker 未启动" | **Docker 守护进程可达，且 10 个容器已处于 Up 状态**（含 4 个 `jobpilot-*`），启动时间 `2026-12-03T09:38:52Z` | 见 `E.19-A-environment-readiness.md` §2；**非本阶段启动**（本阶段首条命令为只读 git，早于任何 docker 命令） |
| P-3 | `docker-compose.yml` 头部注释："server / ai 的 Dockerfile 尚未创建" | 两个 Dockerfile 均存在（`server/Dockerfile`、`ai/Dockerfile`） | 注释陈旧，登记为文档缺陷，不修改 |
| P-4 | `.env` 与 `.env.example` 视为同构 | 两者**键集合不同**：`.env` 10 键（5×MYSQL_* + 5×DB_*），示例 8 键（5×MYSQL_* + 3×端口） | 配置不一致，登记为需在 E.19-B 前确认的风险项 |

---

## 5. 任务书 §九 十二问的基线侧回答

| # | 问题 | 回答 | 依据 |
|---|---|---|---|
| 1 | 仓库是否与 E.18 关闭时一致？ | **是** | E.18 后无文件变动；18 迁移 + 3 ADR 哈希/mtime 未变；5 个交付物哈希 MATCH；0 commits 未提交 |
| 5 | V1–V18 是否具备安全验证条件？ | **文件层具备，环境层未授权** | 18 文件齐全、哈希已留档；能否执行迁移属 E.19-B 授权范围（本阶段 BLOCKED） |
| 11 | 是否发现必须先修复的阻断性缺陷？ | **未发现代码级阻断缺陷；发现 3 项环境/配置阻断**（运行镜像过期、启动即自动迁移、端口与 env 键集不一致） | 见 environment-readiness §6/§7 |
| 其余 2/3/4/6/7/8/9/10/12 | 环境、隔离、测试条件、自动迁移、回滚、浏览器前置、是否可申请 E.19-B | 见后续三份报告 | — |

---

## 6. 本阶段文件变更

- **修改既有文件：0**（`git status` 与 mtime 扫描双重佐证）
- 新增：`docs/reports/E.19-A-phase0-baseline.md`（本文件）、`E.19-A-environment-readiness.md`、`E.19-A-database-validation-plan.md`、`E.19-A-risk-and-recovery-plan.md`
- 未新增第五份报告（必要性不足）

---

## 7. 停止条件检查

| 停止条件 | 是否触发 |
|---|---|
| 仓库根目录与预期不符 | 否 |
| Git 状态无法解释的变化 | 否（P-1 为统计口径差异，已解释） |
| ADR 或 V1–V18 非预期修改 | 否（哈希/mtime 一致） |
| 潜在敏感信息泄露 | 否（`.env` 仅记录键名与"是否为空"，未输出任何值） |
| Compose 可能连接/覆盖本机已有库 | **否，但存在需登记的风险**（见 readiness §5.6） |
| 测试会删除/污染非隔离库 | **否**（库名编译期常量化、无 DROP/TRUNCATE，见 plan §3） |
| 迁移会自动执行且无法安全控制 | **是（设计如此）** → 已在 risk §3 给出运行时关闭手段，本阶段不执行 |
| 需修改既有文件才能继续 | 否 |
| 需启动服务/连库/执行 SQL 才能继续 | **是（部分项）** → 已标记 BLOCKED，未绕过 |

**结论：无强制中止项；存在 1 项"设计即自动迁移"风险，已登记并给出控制方案，未擅自执行。**

---

## 8. 交付后只读复核（任务书 §八）

| 复核项 | 方法 | 结果 |
|---|---|---|
| 新增报告存在性 | `stat` + `ls` | 4/4 存在 |
| 内容完整性 | 章节结构自检（A–I 全覆盖） | PASS |
| 是否意外修改其他文件 | `git status --porcelain=v1`；`find . -newermt "2026-12-03 17:32"` | 仅 4 个新增报告；折叠模式仍 **10 项**、`-uall` 由 566 → **570**（+4） |
| ADR 哈希一致 | `sha256sum` 复算 | `a389d693…`、`4891502b…`、`8082a60b…` **全部与 §3.1 一致** |
| V1–V18 哈希一致 | 抽样复算 V1 / V18 | `9c1fbb91…`、`47b1a6eb…` 一致；文件数 **18**；**无 V19** |
| Git 工作区状态 | `git rev-list --count --all` | **0 commits**，未 add/commit/push/reset/clean/checkout/stash |
| 新增文件 SHA-256 | `sha256sum` | 见下表 |
| 敏感信息泄露 | 正则扫描 `PASSWORD=值`/`SECRET=值`/私钥/JWT | **无命中**；报告中仅出现键名与 `${...}` 占位符 |
| 行尾一致性 | `grep -c $'\r'` 对照既有文件 | 新增报告与既有报告/源码同为工作区 **CRLF**；`.gitattributes` 规定 `* text=auto eol=lf`，提交时归一化（与既有文件行为一致，非异常） |

### 8.1 新增文件 SHA-256（AFTER）

| 文件 | 字节 | SHA-256 |
|---|---|---|
| `docs/reports/E.19-A-phase0-baseline.md` | — | **—（自引用文件，不记录自身哈希与大小）** |
| `docs/reports/E.19-A-environment-readiness.md` | 18478 | `84add0ec69942ae1282183fb876bd5909fa2f76b35d85bf932403a727835f4b5` |
| `docs/reports/E.19-A-database-validation-plan.md` | 19371 | `c9970cb25915edb2a06a97238589fbe7f921dff5e4504ff98fbdb3e6704a60ad` |
| `docs/reports/E.19-A-risk-and-recovery-plan.md` | 15277 | `31fb57b54bddc72776f9bef7ab7fba6b33d0df80d4ca564bc74775f1b64334e6` |

> 说明：基线报告正文包含本表，追加内容会改变自身哈希，故不对自身记录哈希（避免自相矛盾）；其余三份为稳定值，可独立复算。

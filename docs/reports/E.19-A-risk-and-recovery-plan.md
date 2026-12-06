# E.19-A 风险与故障恢复方案

- 编制时间：2026-12-03（CST）
- 适用范围：E.19-B（真实库验证）、E.19-C（浏览器/端到端）
- 原则：**任何可能删除数据的操作都不是默认恢复方案**；破坏性操作单列并需二次授权

---

## 1. 风险登记（按阻断性排序）

状态口径：**阻断** = 不解决则 E.19-B 无法产出可信结论；**需裁决** = 需用户业务决策；**观察** = 记录不阻塞。

| ID | 风险 | 证据（实测） | 影响 | 等级 | 缓解/处置 |
|---|---|---|---|---|---|
| **R-1** | **启动即自动执行 V1–V18 迁移（Flyway）** | `pom.xml` 含 `spring-boot-starter-flyway` + `flyway-mysql`，注释原文"引入后应用启动会自动执行 db/migration"；全仓库无 `spring.flyway.enabled=false` | 重建镜像后启动 server 即改写目标库 schema；若 `DB_NAME` 误指 `jobpilot` 将直接改业务库 | **高 / 阻断** | 运行时 `SPRING_FLYWAY_ENABLED=false`（不改文件）；仅在明确授权后对 `jobpilot_test` 开启；启动前对目标库做快照 |
| **R-2** | **运行中镜像过期，与工作区代码不一致** | `jobpilot-server` 镜像 `Created=2026-11-24T13:21Z`；启动日志无任何 Flyway 输出（与 pom 存在 Flyway 矛盾）；`server/target/*.jar` 不存在 | "容器 healthy"不能作为任何代码行为的证据；若直接用它验证会得到假结论 | **高 / 阻断** | A-1（重新 package）+ A-2（重建镜像）；证据必须来自新镜像的镜像 ID 与启动日志 |
| **R-3** | **测试库与业务库共用实例/卷，仅 schema 级隔离** | `TestDatabases.SCHEMA=jobpilot_test` 与 compose `jobpilot-mysql` 同一容器；卷 `jobpilot-mysql-data` | 一次误配置（`DB_NAME`/`DB_PORT`）即污染业务库；root 账号破坏半径覆盖两库 | **高 / 需裁决（D-1）** | 方案 A（schema 级，推荐）或方案 B（实例级，需改 compose，本阶段禁止）；执行前 `SELECT DATABASE()` 复核 + 快照 |
| **R-4** | **`.env` 中 root 与业务账号同口令** | `MYSQL_PASSWORD` 与 `MYSQL_ROOT_PASSWORD` 的 SHA-256 前 8 位相同 | 业务账号泄露即等同 root；测试若用 root 连接，误删风险放大 | 中 / 观察 | 建议后续轮次改为不同口令（属修改 `.env`，需授权）；验证期间禁止 `cat .env` 到日志 |
| **R-5** | **`.env` 缺 `SERVER_PORT` 等 3 键，端口映射不可复现** | 运行中 server 映射 8081，但 `.env` 无 `SERVER_PORT`；`.env.example` 有该键（8081） | 换机器/换人启动会得到不同端口；E.19-C 浏览器脚本易指向错端口 | 中 / 阻断（E.19-C） | 显式传入 `SERVER_PORT`；报告中记录实际端口；不修改 `.env`（本阶段禁止） |
| **R-6** | **compose 未向 server 注入 AI 地址** | compose `server.environment` 无 `APP_AI_BASE_URL`/`app.ai.internal-secret`；`application.yml` 无 `app.ai.*` | 若 `app.generation.generator` 默认为 `ai-service`，容器内 AI 生成将启动失败（配置类有"缺失即抛异常"逻辑） | 中 / 需确认 | E.19-B 启动前确认默认生成器；必要时显式传 `APP_GENERATION_GENERATOR`（运行时，不改文件） |
| **R-7** | **3306 被本机 MySQL80（8.0）占用** | Windows 服务 `MySQL80` Running/Auto；`mysqld` PID 7752 监听 3306 | 任何指向 3306 的连接都会连到 8.0，`DatabaseVersionGuard` 直接失败；也可能污染本机库 | 中 / 可控 | 版本指纹（8.4.13 vs 8.0）+ 端口白名单（仅 3307）；执行脚本禁止 3306 字面量 |
| **R-8** | **`app.persistence.mode=memory`（Q-17/Q-18 既有行为）** | `application.yml` L38 `mode: memory` | 材料版本/引用/审批/审批审计/申请进展审计**重启即丢**；§15/§16 持久化验证在 memory 下只能证明"如实丢失" | 中 / 需裁决（D-2） | 允许切 `jdbc` 则按 §15 验证；不允许则在报告中明确记"仅证明丢失行为如实" |
| **R-9** | **步骤 14 无真实库测试覆盖** | `JdbcApplicationProgressAuditLog`、`JdbcApplicationRepository.markAppliedByUser/reportTerminalOutcomeByUser` 仅被内存/端点测试引用 | "条件更新 + 审计同事务"语义只有内存证据；真实库可能暴露 SQL/锁缺陷 | **高 / 覆盖缺口** | 二选一：手工 HTTP+SQL 比对（推荐，零代码改动）或新增 JDBC 用例（需单独授权） |
| **R-10** | **77 例 SKIPPED 易被误读为通过** | Surefire：1188/1111/0/0/77 | 阶段结论虚高 | 中 | 沿用"SKIPPED 不计 PASS"口径；E.19-B 报告须列出每类 PASS/FAIL/SKIPPED 原始数 |
| **R-11** | **Docker 环境已被他方占用** | 10 个容器 Up；8080 被 `nlp_verify` 占用；同名容器 `nlp_verify_4_7_9_20261021-client-1` 出现两次 | 端口冲突、资源竞争（12 CPU/8 GB 共享）；重名容器可能干扰 `compose` 操作 | 低-中 / 观察 | 只操作 `jobpilot-*` 容器；不清理他方容器；启动前检查端口归属 |
| **R-12** | **配置注释陈旧** | compose 第 8–9 行称 Dockerfile"尚未创建"，实际两个均存在；`.env.example` 未说明 `DB_*` 用途 | 误导后续执行者 | 低 / 观察 | 记录，不修改（本阶段禁止改 compose/.env） |

---

## 2. 故障处理手册（逐场景）

| 场景 | 判定信号 | 处置步骤 | 禁止动作 |
|---|---|---|---|
| Compose 启动失败 | `docker compose up` 非零退出、容器 `Exit` | 读 `docker compose logs <svc>` → 检查端口占用（3307/8081）→ 检查 `.env` 键完整 → 保留日志后停止，报告 BLOCKED | 反复重试；`down -v`；删除卷 |
| MySQL 健康检查失败 | 30s 后仍 `starting`/`unhealthy` | `docker logs jobpilot-mysql` 查初始化错误（磁盘/权限/数据卷不兼容）→ 若数据卷损坏：**先复制卷数据出来**再决定，需二次授权 | 直接删卷重建；`rm -rf` 卷目录 |
| JDBC 连接失败 | `Access denied` / `Communications link failure` | 确认 `DB_HOST=mysql`、`DB_PORT=3306`（容器内）或 `127.0.0.1:3307`（宿主）→ 确认账号对目标 schema 有权限 → 版本指纹核对 | 改连 3306；把 `allowPublicKeyRetrieval` 之外的参数乱改 |
| Schema 初始化失败 | Flyway 报 checksum 不符 / 版本乱序 | **立即停止**；比对 `V1–V18` SHA-256 与 `E.19-A-phase0-baseline.md` §3.2；若校验和不符说明迁移文件被改 → 按冻结约束中止并上报 | 执行 `flyway repair`；手工删 `flyway_schema_history` 行 |
| 测试数据污染 | 业务库出现测试固定 id（7/8/901/950）或 `jobpilot_test` 数据出现在 `jobpilot` | 立即停止测试 → 用 §3 快照回滚 `jobpilot`（需授权）→ 记录污染路径与时间戳 | 直接 `DELETE` 猜测的数据；忽略继续跑 |
| 容器重启后数据丢失 | 重启后行数归零 | 判定：卷是否仍挂载（`docker inspect` Mounts）→ 是否被 `down -v` 删卷 → 若是 memory 模式则**属预期**，须如实记录 | 用"重启成功"表述掩盖数据丢失 |
| 服务重启后数据丢失 | `mode=memory` 下版本/审批消失 | 属 Q-17/Q-18 既有行为；报告中记 `PASS（有限范围：证明丢失行为如实）` 或 `FAIL`（若声称保留） | 把内存丢失写成 PASS（无限定） |

---

## 3. 恢复点与快照策略

### 3.1 已有恢复点（本阶段只读校验，**6/6 SHA-256 MATCH**）

| 文件 | 内容 | 用途 |
|---|---|---|
| `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` | V1–V18 后干净基线：16 表 / 18 迁移 / 业务行全 0 / 5367 字节（解压 31622 字节、657 行） | **首选回滚点** |
| `jobpilot-pre-restore-dirty-20261129T100241Z.sql.gz` | 历史脏库快照 | 取证用 |
| `jobpilot-pre-v11-recovery-20261129T092836Z.sql.gz` | V11 事故前 | 历史取证 |
| `jobpilot-pre-e7fe-restore-20261129T102755Z.sql.gz` | E.7-F-E 前 | 历史 |
| `jobpilot-pre-e7ffc-restore-20261129T131216Z.sql.gz` | E.7-F-F-C 前 | 历史 |
| `jobpilot-pre-final-restore-20261129T103032Z.sql.gz` | 终态恢复前 | 历史 |

### 3.2 E.19-B 执行前的强制快照（**需授权**）

| 对象 | 方式 | 命名建议 |
|---|---|---|
| `jobpilot`（业务库） | `mysqldump --single-transaction --routines --triggers jobpilot \| gzip` | `backups/db/jobpilot-pre-e19b-<UTC>.sql.gz` + `.sha256` |
| `jobpilot_test`（若已存在） | 同上 | `backups/db/jobpilot_test-pre-e19b-<UTC>.sql.gz` |
| 卷元数据 | `docker inspect jobpilot-mysql > backups/db/jobpilot-mysql-inspect-<UTC>.json` | 记录 Mounts/Image/Env(脱敏) |

**规则**：快照必须"生成 → 校验 SHA-256 → 试解压 `gzip -t`"三步全过，才允许进入写操作步骤。

### 3.3 恢复过程（需单独授权，不在 E.19-A 执行）

1. 停止 server（`docker compose stop server`），**MySQL 保持运行**
2. 对当前库再做一次"恢复前快照"（防止恢复本身造成二次丢失）
3. `DROP DATABASE` 属破坏性操作 → **必须先获明确授权**；非破坏替代：新建 `jobpilot_restore_<ts>` 导入后比对，再决定是否切换
4. 导入后校验：16 表、`flyway_schema_history` 18 行、`success=0` 行数为 0
5. 记录恢复前后行数对照表

---

## 4. 破坏性操作清单（默认禁止，需二次授权）

| # | 操作 | 破坏范围 | 替代方案 |
|---|---|---|---|
| X-1 | `docker compose down -v` | **删除 `jobpilot-mysql-data` 卷（业务库+测试库全灭）** | `docker compose stop`（保留卷） |
| X-2 | `docker volume rm jobpilot-mysql-data` | 同上 | 不停机排查；先导出 |
| X-3 | `DROP DATABASE jobpilot` / `jobpilot_test` | 整库 | 建 `_restore_<ts>` 旁路库比对 |
| X-4 | `DROP TABLE` / `TRUNCATE` | 表级 | `DELETE ... WHERE`（限测试库专属 id） |
| X-5 | `flyway repair` / 手改 `flyway_schema_history` | 迁移可信度 | 停止并上报 checksum 差异 |
| X-6 | `git reset --hard` / `clean` | 工作区 566 个未提交文件 | 只读 `git status`；本阶段全禁 |
| X-7 | 清理他方容器（`nlp_verify_*`、`agent-*`） | 他人项目 | 不触碰 |

---

## 5. 日志与诊断保留

| 对象 | 采集命令 | 落盘位置 |
|---|---|---|
| 容器日志 | `docker compose logs --no-color --timestamps <svc> > <file>` | `backups/e19b-logs/<svc>-<UTC>.log` |
| 容器状态 | `docker inspect <c> > <file>`（含 Env，**必须脱敏后再入库**） | 同上 |
| 测试原始统计 | `server/target/surefire-reports/TEST-*.xml`（108+ 文件） | 原地保留 + 复制到 `backups/e19b-logs/surefire-<UTC>/` |
| SQL 输出 | 客户端 `--table` 或 `\T` 重定向 | 同上 |
| 时间基准 | 所有文件名使用 UTC 时间戳（与 compose `TZ=UTC` 对齐） | — |

**脱敏规则**：`*.inspect.json` 中 `MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD`、`DB_PASSWORD`、`JOBPILOT_AI_INTERNAL_HMAC_SECRET` 一律替换为 `<redacted>` 后再落盘。

---

## 6. 遗留业务裁决登记（只登记，不决定）

| ID | 当前事实（可核验） | 影响范围 | 阻塞 E.19-B | 阻塞 E.19-C | 需业务裁决 | 建议后续阶段 |
|---|---|---|---|---|---|---|
| **D-1** | 申请进展审计当前由内存承载；`JdbcApplicationProgressAuditLog` 已实现但未启用 | 时间线审计重启丢失；无法证明落库一致性 | **否**（但影响 §14 结论强度） | **是**（时间线展示依赖） | 是（是否切 jdbc + 何时） | E.19-B 内按 D-2 一并裁决 |
| **D-2** | 结构化面试/招聘方反馈无承载（无表、无状态机） | 申请工作台无法展示面试轮次/反馈 | 否 | 否（可缺省不展示） | 是（是否建模型） | 独立"数据模型裁决"阶段 |
| **D-3** | `reviewed` / `user_action_required` 无写入方（无代码写这两个值） | 状态枚举存在但永不出现；UI 若展示将恒为空 | 否 | 否 | 是（reviewed 是否接线；user_action_required 是否随审批自动流转） | 审批模块变更阶段（需单独授权） |
| **D-4** | 申请状态冲突复用 `42201`（无专用错误码） | 前端无法区分"状态冲突"与其他业务错误 | 否 | 否 | 是（是否允许新增错误码） | 错误码治理阶段 |
| **D-5** | `withdrawn` 备注写入 `completion_note`（无独立撤回备注列） | 撤回原因与完成备注混用同一列 | 否 | 否 | 是（是否加列 → 属 DDL 修订） | V19 规划时一并考虑 |
| **D-6** | `completion_note` 应用层上限 2000，`TEXT` 列无 schema 上限 | 绕过应用层可写超长文本 | 否 | 否 | 是（是否在 DB 层约束） | V19 规划 |
| **D-7** | E.16 有 2 个配置类 Bean 注册改动未在修改前补备份（BEFORE=E.15 交付版本，哈希可追溯） | 流程瑕疵，不影响运行 | 否 | 否 | 否（流程改进） | 已登记，后续轮次"先备份后修改" |
| **Q-17/Q-18** | `app.persistence.mode=memory`：材料版本/引用快照/审批/审批审计/申请进展审计均在进程内存，**重启丢失**；V16–V18 表已建、JDBC 实现已存在但未装配 | E.19-B §15/§16 持久化结论；生产可用性 | **是（决定 §15/§16 口径）** | **是**（重启后数据消失影响演示） | 是（D-2 同上） | E.19-B 前裁决 |
| **Dashboard 精确 total** | Dashboard 统计不提供精确材料/申请总数（需扩展只读 API） | 首页数字缺失或近似 | 否 | 否 | 是（是否扩展只读接口） | 独立只读 API 阶段 |
| **`user_profiles.updated_at`** | 仅记录为**未来 V19 待办**；当前无 V19，未授权创建/执行 | 无法追踪资料更新时间 | 否 | 否 | 是（是否纳入 V19） | V19 规划阶段（当前禁止创建） |

> 以上均**不得**在 E.19-A 转化为代码修改任务；本阶段零业务代码改动。

---

## 7. 阻断问题与最小授权（对应 E.19-B 能否开工）

| 编号 | 阻断问题 | 证据 | 影响 | 解决所需最小授权 |
|---|---|---|---|---|
| B-1 | 运行镜像为旧构建，jar 缺失 | 镜像 `Created=2026-11-24`；`server/target/*.jar` 不存在 | 无可用验证对象 | 允许 `mvnw -B clean package` + `docker compose build server` |
| B-2 | 测试库状态未知且未授权创建 | `jobpilot_test` 不可查（禁止连库） | 77 例无法激活 | 允许建 `jobpilot_test` + 应用 V1–V18 + 载入种子夹具 |
| B-3 | 启动即自动迁移 | `pom.xml` 注释 + 无 `enabled=false` | 业务库可能被改 | 允许运行时 `SPRING_FLYWAY_ENABLED=false` |
| B-4 | 隔离级别未裁决 | 同实例同卷 | 结论可信度与污染风险 | D-1 决策（A 或 B） |
| B-5 | §14 无真实库用例 | 仅内存/端点测试引用 `JdbcApplicationProgressAuditLog` | 该步无自动化证据 | 允许手工 HTTP+SQL 验证，或授权新增用例 |

---

## 8. 下一步建议

1. **先裁决 D-1（隔离级别）与 D-2（是否允许切 jdbc）**——这两项决定 50% 的验证步骤能否产生结论。
2. **批准 B-1～B-3 的运行时授权**（重建镜像、建测试库、关闭自动迁移），E.19-B 即可启动 §4 第 1–5 步（均为低风险只读/建库）。
3. **§14 采用"手工 HTTP 调用 + SQL 比对"**（不新增测试代码，规避"为通过而改测试"的红线）。
4. **E.19-C 暂不启动**：需先有可用后端镜像 + 测试账号 + 浏览器环境；且外部投递必须由用户本人执行。
5. 本阶段到此停止，**不自动进入 E.19-B**。

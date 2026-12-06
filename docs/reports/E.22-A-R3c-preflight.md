# E.22-A-R3c 真实 MySQL 验证 —— 前置核查报告

## 1. 结论摘要

- 本阶段**只做登记与只读核查**：无 V20 文件、无代码修改、无 SQL、无数据库连接、无服务启动。
- 8 项待验证事项已逐项给出**可执行方案 + 前置条件 + 通过判据**，但**均未执行**。
- 执行 R3c 需要你另行授权 5 类操作（见 §6），**本次设计批准不构成授权**。

---

## 2. 已检查的文件（只读）

| 类别 | 文件 | 检查结果 |
|---|---|---|
| 设计 | `docs/design/E.22-A-R3b-server-idempotency-v20.md` | 存在；§3.1 `key_version SMALLINT` 已被 D2 取代 |
| 设计 | `docs/design/E.22-A-R3b-server-idempotency-v20-addendum.md` | 存在；§8 待决项由 D2 关闭 |
| 审查 | `docs/reports/E.22-A-R3b-design-review.md`、`E.22-A-R3b-D1-review.md` | 存在；未覆盖 |
| 迁移 | `server/src/main/resources/db/migration/V1..V19` | **共 19 个，无 V20**；V2 含 `family_id CHAR(36) NOT NULL`、`uk_session_scope`、`uk_session_version`、`fk_session_user`、`fk_session_prev` |
| 实体 | `auth/session/UserSession.java` | 含 `familyId`（第 3 组件）、`revokedAt/revokeReason` |
| 仓储 | `auth/session/JdbcSessionRepository.java` | `LOCK_COLUMNS`（L41-45）含 `family_id`；`lockByTokenHash` L58-66 `FOR UPDATE`；`consumeByTokenHash` L69-80；`insertRotation` L83-97；`revokeFamily` L134-140 |
| 服务 | `auth/session/SessionService.java` | `CONCURRENT_WINDOW=10s`（L32）；`rotate` L54-111；`classifyRevoked` L173-186（`<=` 含端点）；`createSession` L118-127（family UUID 内联） |
| 控制器/服务 | `auth/web/AuthController.java`、`auth/login/AuthService.java` | 登录 201 / 轮换 200；`AuthService#refresh` 分类映射（40901/40104/40103/42202） |
| 测试 | `auth/session/SessionServiceTest.java` | 纯内存替身，含 10s 窗口 / reuse / 过期用例（无 DB 依赖） |
| 测试 | `auth/session/JdbcSessionRepositoryTest.java` | `assumeTrue(dbAvailable)` → 无库时 **SKIPPED**（6 例） |
| 测试设施 | `testsupport/TestDatabaseGuard.java` | 端口白名单 **3308**、`EXPECTED_SERVER_PORT=3306`、`REQUIRED_SCHEMA=jobpilot_test` |
| 编排 | `docker-compose.test.yml` | 项目 `jobpilot-test`、容器 `jobpilot-mysql-test`、`${TEST_MYSQL_PORT:-3308}:3306`、`mysql:8.4.13`、`--default-time-zone=+00:00` |
| 配置 | `application.yml` | 默认 `persistence=memory`；日志仅 `root: INFO`（无 SQL 参数日志） |

**未读取**：`.env.test` 或任何凭据文件（遵守禁止项）。

---

## 3. 八项验证方案（设计，不执行）

### V1：`FOR SHARE` 能否读到另一事务刚提交的 journal 行

| 项 | 内容 |
|---|---|
| 目的 | 验证 RR 隔离下"当前读"可见性，决定幂等分支能否用 `FOR SHARE`（而非必须 `FOR UPDATE`） |
| 准备 | 两个独立 `Connection`（`autoCommit=false`）；建临时表或直接用 journal 表的一条测试行 |
| 步骤 | T2 **先做一次普通 SELECT** 建立快照 → T1 `FOR UPDATE` 锁行 + INSERT journal + COMMIT → T2 对该行 `SELECT … FOR SHARE` |
| 判据 | T2 的 `FOR SHARE` **必须**读到 T1 提交的行；对照：T2 的普通 `SELECT` **应读不到**（证明快照确实旧） |
| 若失败 | 幂等分支改用 `FOR UPDATE`（代价：回放也串行化，可接受） |
| 前置 | 需连接测试库（未授权） |

### V2：新 family 外键与 `fk_session_prev` 的兼容性

| 项 | 内容 |
|---|---|
| 目的 | 确认新增 `fk_session_family(family_id)` 后，`insertInitialSession` / `insertRotation` 的插入顺序与既有自引用 FK 不冲突 |
| 步骤 | 在测试库副本上按 V20 三步建好后：① 插 family → 插 session(version 0)；② 轮换：读旧行 → 插新行(`rotated_from_id`=旧 id)；③ 删除父 family（应被 RESTRICT 拒绝） |
| 判据 | 两条 INSERT 均成功；无死锁；`fk_session_prev` 仍生效；family 删除被拒绝 |
| 风险 | 两个 FK 同时校验可能改变锁顺序 → 需在并发用例中观察死锁计数 |

### V3：回填在真实基线上的结果

| 项 | 内容 |
|---|---|
| 只读预演 | `SELECT COUNT(DISTINCT family_id) AS families, COUNT(*) AS sessions, SUM(revoked_at IS NULL) AS active FROM user_sessions;`（仅统计，不写） |
| 回填后核对 | ① `refresh_families` 行数 = 上面 `families`；② **每个** `user_sessions.family_id` 都有父行（LEFT JOIN 空集）；③ `rotation_key_hash IS NULL` 覆盖 100%（迁移前无 key）；④ `revoked_at` 非空的 family 必须满足"该 family 全部 session 已撤销" |
| 判据 | 四项全为 0 偏差；回填**不修改**任何 `user_sessions` 行（比对前后 `COUNT(*)` 与 `MAX(created_at)`） |
| 备注 | 历史记录中的 users=198 / sessions=45 仅作参考，**以 R3c 实测采集为准** |

### V4：`ALTER TABLE … ADD CONSTRAINT` 的锁表行为

| 项 | 内容 |
|---|---|
| 目的 | 量化加 FK 期间的写阻塞与元数据锁 |
| 步骤 | 在测试库上：开一个会话持续 `INSERT`（模拟写入）→ 另一会话执行 `ALTER TABLE user_sessions ADD CONSTRAINT fk_session_family …` → 记录 `performance_schema.metadata_locks` 与写入等待时长 |
| 判据 | 阻塞时长可测且可接受（测试库无业务流量，预期 < 数秒）；生产窗口需按实测值评估 |
| 说明 | MySQL 8.4 对 `ADD FOREIGN KEY` 支持 `ALGORITHM=INPLACE`，但**不支持 `LOCK=NONE`**（建约束期间阻塞并发 DML）；此结论需 V4 实测确认，本文不预设数值 |
| 回滚预案 | 失败即 `DROP FOREIGN KEY`；回填数据保留（无副作用） |

### V5：两实例并发（同 token + 同 key）

| 项 | 内容 |
|---|---|
| 拓扑 | 同一测试库；两实例 `server.port=18091/18092`，`persistence=jdbc`、`spring.flyway.enabled=false`、相同 `APP_AUTH_ROTATION_*` |
| 步骤 | 真实链路注册+登录（拿 `rotationKey`）→ `CyclicBarrier(2)` 同时 POST `/auth/sessions/rotations`（同 cookie、同 `X-Rotation-Id`） |
| 判据 | ① 两响应 200 且 `code=0`；② 两 `Set-Cookie` 的 refresh token **逐字节相同**；③ `refresh_rotation_journal` 恰 **1 行**；④ 该 family 只新增 **1 条** session；⑤ 两个 access token 都能 `GET /users/me` 200 |
| 清理 | 按 RUN_ID 定向删除（沿用 E.20-M/N 的清理惯例） |

### V6：同 token + 不同 key

| 判据 | 一个 200、一个 **40901**；`refresh_families.revoked_at` 仍为 NULL；无 `revoke_reason='reuse_detected'` 行 |
|---|---|

### V7：清理与回放并发

| 项 | 内容 |
|---|---|
| 步骤 | T1 `SELECT … FOR SHARE` 持有回放目标行 → T2 执行 `DELETE … WHERE expires_at < NOW(3)`（构造该行已过期） |
| 判据 | 二者互斥（T2 等待或删除 0 行）；**任何情况下回放不得返回错误 successor**；若行已被删，回放必须回落 **40901** |
| 反向 | 未过期的行**不得**被清理删除 |

### V8：KID 缺失 / 未知 KID / 密文认证失败

| 场景 | 期望 |
|---|---|
| 行内 KID 为空（理论上被 `NOT NULL` 阻止，构造异常数据） | **500**，无令牌返回 |
| KID 未知（env 无该键） | **500** fail closed；日志仅记 `kid_missing=true`，**不记 KID 原文与密文** |
| 密文被篡改/跨行搬移 | GCM tag 校验失败 → **500**；会话状态不变 |
| 判据 | 三种情况均**不得**降级为 401/409，也不得返回任何 refresh token |

---

## 4. 需要新建/使用的测试资产（R3c 时）

| 资产 | 用途 | 是否需改生产代码 |
|---|---|---|
| 临时 JDBC 探针类（测试源码内） | V1/V2/V7 的双连接时序 | 否（仅测试代码） |
| 回填预演 SQL（只读） | V3 | 否 |
| 双实例启动脚本/测试类 | V5 | 否（运行时配置） |
| 密文篡改工具方法（测试源码内） | V8 | 否 |

**注意**：以上均属"实施动作"，不在本阶段授权内。

---

## 5. 风险与限制

| 风险 | 说明 |
|---|---|
| 测试库与生产库版本差异 | 测试库 `mysql:8.4.13`，`--default-time-zone=+00:00`；生产若不同，V4 的锁行为需重测 |
| 回填耗时 | 当前基线极小（数十行），但方案须能承受更大数据量 → V3 需记录耗时 |
| 双实例测试的资源占用 | 两个 JVM + 一个 MySQL，需本地内存/端口规划（18091/18092 空闲） |
| 幂等窗口与客户端时钟无关 | 判定全用 DB `NOW(3)`；V5/V6 不受本机时钟影响 |
| 本报告未验证任何数值 | 所有"预期"均为设计推断，须由 R3c 实测替换 |

---

## 6. R3c 实测所需操作（**均未授权**）

| # | 操作 | 是否需要 | 说明 |
|---|---|---|---|
| 1 | 启动 Docker / MySQL | **需要** | 测试库容器 `jobpilot-mysql-test`（3308）当前是否运行需现场确认 |
| 2 | 连接现有测试库 | **需要** | 仅 `127.0.0.1:3308 / jobpilot_test`，禁止 3306/3307 |
| 3 | 执行测试数据写入与清理 | **需要** | V5/V6 会产生真实 session/journal 行；须按 RUN_ID 定向清理 |
| 4 | 创建独立测试 schema 或修改库结构 | **需要** | V2/V3/V4 需要 V20 结构；建议在**独立 schema 副本**上做，避免污染 `jobpilot_test` 基线 |
| 5 | 启动两个应用实例 | **需要** | 18091/18092，`persistence=jdbc`，`spring.flyway.enabled=false` |

**未列出的操作一律不做**；且上述 5 项须你逐项明确授权后方可执行。

---

## 7. Git 与工作区

| 项 | 值 |
|---|---|
| 分支 | `HEAD`（仓库 0 commit） |
| `git status --porcelain` | **11 项**未跟踪（与阶段开始一致） |
| 本轮新增 | `docs/design/E.22-A-R3c-decisions.md`、`docs/reports/E.22-A-R3c-preflight.md`（+ `.sha256`） |
| 生产代码 / 测试代码 | **零改动** |
| 迁移文件 | 仍 V1–V19，**无 V20** |
| ADR / `.env.test` | 未读取、未修改 |
| commit / push | 未执行 |

---

## 8. 结论

本阶段完成：裁决 D1/D2 登记、8 项验证的可执行方案、依赖与风险清单、待授权操作清单。
**明确声明：本阶段无 V20、无代码修改、无 SQL 执行、无数据库连接、无服务/Docker 启动。**
进入 R3c 需你先授权 §6 的 5 类操作。

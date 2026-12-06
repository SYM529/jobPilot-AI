# E.22-A-R3b-D1 审查报告（Family 关联与 V20 闭环）

## 1. 最终状态：**PASS（缺口已闭合，设计可进入实施）**

新增：`docs/design/E.22-A-R3b-server-idempotency-v20-addendum.md`（8 问逐答 + 四态判定 + 10s 边界 + 清理并发 + 密钥轮换 + 两实例测试方案）。
**未创建 V20、未改代码、未执行 SQL、未连库。**

---

## 2. 核心结论（一句话）

**family 定位不需要新增任何东西**：`JdbcSessionRepository.LOCK_COLUMNS` 第 3 列就是 `family_id`，
`user_sessions`（V2 L22）本来就有 `family_id CHAR(36) NOT NULL`。
所以 V20 对 `user_sessions` 的唯一改动是**加一条 FK**（回填之后），**零加列**。

---

## 3. 已有代码证据

| 事实 | 位置 |
|---|---|
| `user_sessions.family_id CHAR(36) NOT NULL` + `uk_session_scope(user_id,family_id,id)` + `idx_session_user_family` | `V2__create_user_sessions.sql` **L22、L33、L36** |
| 锁定读已返回 `family_id` | `JdbcSessionRepository.LOCK_COLUMNS` **L41-45**（第 3 列 `family_id`）；`lockByTokenHash` **L58-66** |
| 实体带 `familyId` | `UserSession.java` **L21-37**（第 3 个组件） |
| 登录时 family 由 `UUID.randomUUID()` **内联**生成 | `SessionService#createSession` **L118-127**；`insertInitialSession` **L110-127** |
| 轮换继承 family | `SessionService#rotate` 调 `insertRotation(..., session.familyId(), ...)` **L104-107** |
| 10s 窗口含端点 | `classifyRevoked` **L177-179**（`Duration.between(...) <= CONCURRENT_WINDOW`） |
| 无调度器 | 全仓无 `@Scheduled`/`@EnableScheduling` |

---

## 4. 八个必答问题（结论摘要）

| # | 答案 |
|---|---|
| 1 | 登录时 `createSession` 生成 UUID family；V20 后改为**局部变量 + 同事务先插 family 再插 session**（FK 顺序） |
| 2 | 第一次 refresh：锁内 `session.familyId()` 直接查 `refresh_families`；**journal 不参与定位** |
| 3 | 后续 refresh：同理，family 恒在当次 session 行上（`insertRotation` 原样继承） |
| 4 | `families.user_id→users`；`sessions.family_id→families`（V20 加）；`journal.family_id→families`；`journal.new_session_id→sessions` |
| 5 | **不需要加列**（V2 已有）；V20 只加 FK |
| 6 | 回填覆盖**全部** family（含已撤销），`rotation_key_hash` **可空**；`revoked_at` 仅在"全部行已撤销"时填 `MAX(revoked_at)`；回填后再加 FK |
| 7 | 四道闸门：key 为 NULL / family 已撤销 / 只认 `reason='rotated'` / 回填只增不改 |
| 8 | 每次登录一个新 family；注册不建会话故不建 family；多设备天然多 family |

---

## 5. 补充项结论

| 项 | 结论 |
|---|---|
| `X-Rotation-Id` 四态 | absent（静默走旧路径）/ malformed（忽略 + WARN，**不返 40001**，避免坏 localStorage 永久锁死）/ mismatched（等同 absent，**不撤 family**）/ matched（幂等回放） |
| 10s 边界 | 只用 DB `NOW(3)`；`dbNow <= revoked_at+10s` **含 10.000s**，与既有 `<=` 一致；10.001s → REUSE + 撤 family（**不放宽**） |
| 清理并发 | 清理只删 `expires_at < NOW(3)`；回放 `FOR SHARE` 与之互斥；最坏是"读不到 → 回落 409"，**绝不返回错误令牌** |
| 密钥 | `APP_AUTH_ROTATION_KEYS` + `ACTIVE_KID`，启动校验 32B；解密按行 `key_version`；缺 kid → **500 fail closed**；旧键保留 ≥24h |
| 两实例测试 | 同库两实例（18091/18092）+ `CyclicBarrier`；断言：两 200、`Set-Cookie` 逐字节相同、journal 恰 1 行、session 只 +1 行、两 access token 均可 `/users/me` |

---

## 6. 设计决定 vs 未验证假设 vs 需批准

**设计决定（本阶段确定）**
- `refresh_families.rotation_key_hash` **可空**（迁移前 family 无 key）；
- V20 = 建表 → 回填 → 加 FK（三步顺序固定）；
- malformed 头不返错；mismatched 不撤 family；
- 清理走机会式，不引入调度器。

**尚未验证的假设（实施/R3c 必须实测）**
- `FOR SHARE` 能在第二事务读到刚提交的 journal 行（RR 隔离下的当前读）；
- 新增 `fk_session_family` 后，登录路径的插入顺序调整不会破坏既有 `fk_session_prev` 自引用；
- 回填 SQL 在真实数据（198 users / 45 sessions 基线）上的执行结果与耗时；
- `ALTER TABLE … ADD CONSTRAINT` 在目标库的锁表影响。

**需用户批准**
1. V20 三步方案（含一次 `ALTER` 加 FK）；
2. `key_version` 用数字还是 kid 字符串；
3. 保持"超 10s 重放即 reuse 撤 family"（不放宽）；
4. journal 零流量残留的运维处置（附 SQL，不做定时任务）。

---

## 7. 变更与工作区

| 项 | 值 |
|---|---|
| 分支 / 提交 | `HEAD`，0 commit；`git status` **11 项**未跟踪（与阶段开始一致） |
| 新增 | `docs/design/E.22-A-R3b-server-idempotency-v20-addendum.md`、`docs/reports/E.22-A-R3b-D1-review.md`（+ `.sha256`） |
| 生产代码 | **零改动**（`server/src` 与 `web/src` 均未写入；`auth.ts` `7df2e309…`、`sessionRefresh.ts` `1fd5cc22…`、`http.ts` `89dd034e…` 不变） |
| 数据库 | **无 V20 文件**（`db/migration` 仍 V1–V19）；未执行 SQL、未连 MySQL、未启 Docker |
| 既有文档 | R3b 设计文档**保留未覆盖**；E.22-A/R1/R2/C1 均未动 |
| ADR / `.env.test` / 依赖 | 未触碰 |
| commit / push | 未执行 |

---

## 8. 结论

R3b 的关联缺口已闭合：family 通过**既有 `user_sessions.family_id`** 定位，V20 只需两张表 + 一次 FK；
迁移前数据以"可空 key + 全量回填 + 只增不改"安全过渡，历史撤销会话有四道闸门保护。
**设计具备进入实施（V20 + 后端幂等分支）的条件**，待 §6 四项批准。本阶段停止。

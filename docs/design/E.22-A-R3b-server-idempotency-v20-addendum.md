# E.22-A-R3b 设计补充（D1）：Family 关联与 V20 闭环

> 本补充**不覆盖** `E.22-A-R3b-server-idempotency-v20.md`；以本文为准补充其 §2.2/§3 的关联细节。
> 未创建 V20、未改代码、未连库。

---

## 0. 结论摘要（含对 R3b 的一处澄清）

| 问题 | 结论 |
|---|---|
| `user_sessions` 如何定位 family？ | **锁定读的那一行本来就带 `family_id`**（`LOCK_COLUMNS` 含该列），无需 journal、无需再加列 |
| 是否需要 V20 给 `user_sessions` 加 `family_id`？ | **不需要**。V2 已有 `family_id CHAR(36) NOT NULL`（L22） |
| V20 对 `user_sessions` 的唯一改动 | **一条 FK**（回填后 `family_id → refresh_families.family_id`），**零加列** |
| `rotation_key_hash` 是否 NOT NULL | **必须 NULLABLE**：迁移前已存在的 family 无从得知明文 key |

> R3b 原文只说"无 family 级表"，未点明 `family_id` 已在 `user_sessions` 上；本补充明确该列既存，避免实施时误加列。

---

## 1. 八个必答问题

### Q1 初始登录如何关联 `refresh_families`

`SessionService#createSession`（`auth/session/SessionService.java` **L118-127**）当前：

```java
String refreshToken = RefreshTokens.generate();
long sessionId = repository.insertInitialSession(
        userId, UUID.randomUUID().toString(), RefreshTokens.sha256Hex(refreshToken));  // ← family_id 内联生成
```

`JdbcSessionRepository#insertInitialSession`（**L110-127**）把 `family_id` 直接写进 `user_sessions`。

**V20 后**（同一 `@Transactional` 内，顺序不可颠倒）：

```
1) familyId = UUID.randomUUID()                         // 从内联表达式提取为局部变量
2) INSERT refresh_families(family_id, user_id, rotation_key_hash, created_at)
3) INSERT user_sessions(..., family_id, ...)            // FK 依赖 2) 先存在
4) 返回 CreatedSession(sessionId, refreshToken, rotationKey明文)
```

**实施要点**：① UUID 必须提取为变量（当前无法在插入前引用）；② `rotationKey` 明文只进响应体，库里只存 SHA-256；③ family 行与 session 行必须同一事务，否则会出现"有 session 无 family"（FK 会直接拒绝，属 fail-fast）。

### Q2 第一次 refresh（尚无 journal）如何定位 family

`SessionService#rotate` 的第二步 `repository.lockByTokenHash(hash)`（**L62**）执行的 SQL 由 `LOCK_COLUMNS`（**L41-45**）拼成，其中**第 3 列就是 `family_id`**：

```java
private static final String LOCK_COLUMNS =
        "id, user_id, family_id, refresh_token_hash, token_version, family_expires_at, …";
```

`UserSession` 记录（`UserSession.java` **L21-37**）也有 `String familyId` 字段。

**因此**：锁内直接 `session.familyId()` → `SELECT rotation_key_hash, revoked_at FROM refresh_families WHERE family_id = ?`。**journal 不承担定位职责**，它只在"已 rotated"时用于取回后继明文。

### Q3 后续 refresh 如何定位 family

同上 —— **恒由当次锁定的 session 行的 `family_id` 决定**。每轮换一个新 session 行，`family_id` 由 `insertRotation`（**L83-97**）原样继承（`session.familyId()` 作为参数）。
不依赖客户端任何字段、不依赖上一轮的 journal → 无"链式查找"风险。

### Q4 外键关系

```
users(id) ◄────────────── refresh_families(user_id)
                                   ▲ family_id (PK)
                                   │
                    ┌──────────────┴───────────────┐
        user_sessions(family_id)          refresh_rotation_journal(family_id)
                    ▲                                   │
                    └──────── new_session_id ───────────┘
```

| 子 → 父 | 约束 | 说明 |
|---|---|---|
| `refresh_families.user_id → users(id)` | FK，RESTRICT | 既有惯例（V2/V13/V15 同款） |
| `user_sessions.family_id → refresh_families.family_id` | **V20 新增 FK** | 需先回填；InnoDB 自动补索引（`uk_session_scope` 以 user_id 打头，不能复用） |
| `journal.family_id → refresh_families.family_id` | FK | 保证 journal 只挂在存在的 family 上 |
| `journal.new_session_id → user_sessions(id)` | FK | 后继会话必存在（同事务插入） |

### Q5 是否需要加 `family_id` 列

**不需要。** `V2__create_user_sessions.sql` L22 已有：

```sql
family_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
UNIQUE KEY uk_session_scope (user_id, family_id, id),
KEY idx_session_user_family (user_id, family_id, expires_at),
```

V20 只加 FK，**不做任何 ADD COLUMN**。

### Q6 如何为迁移前的有效 session 回填 family

设计为 V20 的一部分（**本阶段不创建、不执行**）：

```sql
-- ① 先建表（rotation_key_hash 可空 = 迁移前 family 无幂等能力）
CREATE TABLE refresh_families (
  family_id         CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id           BIGINT      NOT NULL,
  rotation_key_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,   -- ← 可空
  created_at        DATETIME(3) NOT NULL,
  revoked_at        DATETIME(3) NULL,
  PRIMARY KEY (family_id),
  KEY idx_family_user (user_id, revoked_at),
  CONSTRAINT fk_family_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;

-- ② 回填：覆盖【所有】family（含全撤销），否则加 FK 会失败
INSERT INTO refresh_families (family_id, user_id, rotation_key_hash, created_at, revoked_at)
SELECT family_id,
       MIN(user_id),
       NULL,                                  -- 迁移前 family 无 key，永不走幂等
       MIN(created_at),
       CASE WHEN MAX(revoked_at) IS NOT NULL
                 AND COUNT(*) = SUM(CASE WHEN revoked_at IS NOT NULL THEN 1 ELSE 0 END)
            THEN MAX(revoked_at) ELSE NULL END
FROM user_sessions
GROUP BY family_id;

-- ③ 回填完成后再加 FK（顺序不可颠倒，否则现有行违反约束）
ALTER TABLE user_sessions
  ADD CONSTRAINT fk_session_family FOREIGN KEY (family_id)
  REFERENCES refresh_families (family_id);
```

要点：① `rotation_key_hash` 必须可空，否则回填无值可写；② 分组键必须是 `family_id` 单列（UUID 全局唯一），`MIN(user_id)` 只是取代表值；③ `revoked_at` 的判定是"该 family **所有**行都已撤销"→ 取 `MAX(revoked_at)`，否则留 NULL，避免把仍在用的 family 误标为已撤销；④ 回填**不修改任何 `user_sessions` 行**。

### Q7 如何保证历史已撤销 session 不被错误恢复

四道闸门（任一不满足即走既有 401/409 语义）：

1. **key 为空**：迁移前 family 的 `rotation_key_hash IS NULL` → 幂等分支的前置条件"hash 相等"永不成立；
2. **family 已撤销**：分支要求 `refresh_families.revoked_at IS NULL`；回填已为"全撤销 family"写入 `revoked_at`；
3. **只作用于 `revoke_reason='rotated'`**：`logout`/`admin`/`reuse_detected` 一律走原分类，不进幂等分支；
4. **回填只增不改**：不触碰 `user_sessions` 的任何状态，历史行保持原样。

### Q8 登录 / 注册 / 多设备如何创建独立 family

| 入口 | 是否建 family | 说明 |
|---|---|---|
| 登录 `POST /auth/sessions` | **是**，每次新 UUID | `createSession` 每调用一次即一个新 family（同用户多设备 = 多 family） |
| 注册 `POST /users` | **否** | 契约 A-1：注册**不**签发令牌、不建会话 → 无 family（避免"注册即会话"的语义漂移） |
| 多设备登录 | 每次登录独立 family | 幂等键含 `old_token_hash`，跨 family 天然不串 |
| 重新登录（同设备） | 新 family | 旧 family 若仍有效则并存（与现状一致） |

---

## 2. `X-Rotation-Id` 四态判定（补充 R3b §2.4）

| 状态 | 判定 | 行为 | 日志 |
|---|---|---|---|
| **absent** | 无该请求头 | 完全按今天走（CONCURRENT/REUSED/…） | 不记（避免噪声） |
| **malformed** | 有头但非 `^[A-Za-z0-9_-]{43}$` | **忽略**，等同 absent | `WARN rotation_key_malformed=true`（**不记值**） |
| **mismatched** | 格式合法但与 `refresh_families.rotation_key_hash` 不等 | 等同 absent（落回既有分类），**不撤销 family** | `INFO rotation_key_mismatch=true` |
| **matched** | 相等且 `family.revoked_at IS NULL`、`reason='rotated'`、`dbNow <= expires_at` | 进入幂等回放 | `INFO rotation_replay_hit=true` |

**为什么 malformed 不返 40001**：损坏的 localStorage 会让用户**永久**无法恢复（比现状更糟）；且格式不是安全边界——真正的不匹配已由 `matched` 分支的 hash 比较兜住。

---

## 3. 10 秒精确过期边界

- 时钟基准：**只用数据库时钟** `NOW(3)`（锁内 `db_now`），不用 JVM 时钟 —— 多实例下避免漂移。
- 既有判定（`SessionService#classifyRevoked` L177-179）：`Duration.between(revokedAt, dbNow) <= 10s` → **端点含 10.000s**。
- journal 的 `expires_at` 必须与之一致：写入时 `expires_at = revoked_at + INTERVAL 10 SECOND`（`revoked_at` 即 `consumeByTokenHash` 的 `NOW(3)`），回放判定 `dbNow <= expires_at`。
- 边界语义：

| 时刻 | 结果 |
|---|---|
| `dbNow = revoked_at + 9.999s` | 幂等命中（若 key 匹配） |
| `dbNow = revoked_at + 10.000s` | **仍命中**（与既有 `<=` 一致） |
| `dbNow = revoked_at + 10.001s` | **不命中** → `TOKEN_REUSED` → 40104 + 撤销 family |

- **已知风险（沿用既有语义，不放宽）**：若 A 的响应在 10.1s 才落地、B 在 10.05s 到，B 会触发 reuse 并踢掉整个 family。这是既有 10s 窗口的固有边界，本设计不改。

---

## 4. journal 清理与回放请求的并发策略

| 场景 | 行为 |
|---|---|
| 清理时机 | 每次 `rotate` 事务内：`DELETE FROM refresh_rotation_journal WHERE expires_at < NOW(3) LIMIT 200`（走 `idx_rotation_expires`） |
| 与回放并发 | 回放读用 `FOR SHARE`；清理 `DELETE` 需排他锁 → 两者互斥，不会读到"删了一半"的行 |
| 最坏情况 | 清理先赢：回放 `SELECT` 返回空 → 落回 `CONCURRENT_REFRESH`（409），**绝不返回错误令牌** |
| 过度删除风险 | 只删 `expires_at < NOW(3)`；活记录（≤10s）不可能被删 |
| 零流量 | 不产生清理（无调度器）→ 残留旧密文；建议随运维手册附 `DELETE … WHERE expires_at < NOW(3) - INTERVAL 1 DAY`，**不引入定时任务** |
| 回滚 | 清理与业务同事务，若业务回滚则清理一并回滚（无害） |

---

## 5. AES 密钥的环境注入与版本轮换

| 项 | 要求 |
|---|---|
| 变量 | `APP_AUTH_ROTATION_KEYS="k1:<base64-32B>,k2:<base64-32B>"`；`APP_AUTH_ROTATION_ACTIVE_KID=k2` |
| 解析 | 启动时解析并校验：每键必须 32 字节、kid 唯一、`ACTIVE_KID` 必须存在；**不合法即启动失败**（fail-fast，与现有 JWT keys 的校验风格一致） |
| 加密 | 用 `ACTIVE_KID` 对应密钥，`key_version` 列存 kid 的数字映射（或 short 常量表） |
| 解密 | 按行内 `key_version` 选键；**找不到该 kid → 500 fail closed**（不得当成 409/401，也不得回退到"无幂等"） |
| 轮换 | 新键上线时保留旧键；**旧键最短保留 = 10s（TTL）+ 一个清理周期**，建议 24h；删除旧键前必须确认无 `key_version=旧` 的未过期行 |
| 密钥位置 | 仅环境变量；**不入库、不入仓、不入 `.env.test`**、不入日志；DB 备份只含密文 |
| 与既有模式一致 | 与 `app.auth.jwt.keys.*` 完全同构（`AuthProperties` 现有做法），不引入 KMS 也能达标 |

---

## 6. 两个 Spring Boot 实例的真实 MySQL 集成测试方案（设计）

**目标**：证明"同 token + 同 key"在两实例并发下只产生一个后继、两响应同一 `Set-Cookie`、无 40901。

| 项 | 设计 |
|---|---|
| 拓扑 | 同一 MySQL（3308/jobpilot_test），两个 `SpringApplication` 实例：`server.port=18091/18092`，相同 `app.auth.*` 与 `APP_AUTH_ROTATION_*`，`app.persistence.mode=jdbc`，`spring.flyway.enabled=false` |
| 前置 | 通过 HTTP 注册+登录拿到 `rotationKey` 与 refresh cookie（真实链路，不伪造） |
| 并发 | `CyclicBarrier(2)` + 两个独立 `HttpClient`，同一时刻 POST `/auth/sessions/rotations`，头 `X-Rotation-Id` 相同、cookie 相同 |
| 断言 1 | 两响应均 **200**，`code=0`；**均无 40901** |
| 断言 2 | 两响应 `Set-Cookie` 的 refresh token **逐字节相同** |
| 断言 3 | `refresh_rotation_journal` 恰 **1** 行（`old_token_hash + rotation_key_hash` 唯一） |
| 断言 4 | `user_sessions` 中该 family 只新增 **1** 行（`token_version = old+1`） |
| 断言 5 | 两 access token 可分别 `GET /users/me` 成功（各自独立签发，同一会话） |
| 反向用例 | 同 token + **不同** key → 一个 200、一个 **40901**，family **未撤销** |
| 唯一键冲突注入 | 测试直接向 journal 预插同键行 → 业务路径捕获 1062 → 回滚重读 → 仍返回同一后继（不 500） |
| 崩溃用例 | 事务提交后 kill 实例（或在 `Set-Cookie` 前关闭连接）→ 重放同 key → 200 且同一 token |
| 时钟边界 | 手工把 journal 的 `expires_at` 改为 `NOW(3)`±1ms，验证 `<=` 含端点 |
| 依赖 | 需真实 MySQL（**本阶段未授权**，R3c 执行时另行申请） |

---

## 7. 对 R3b 设计文档的增补清单（实施时按此改）

| R3b 位置 | 增补 |
|---|---|
| §2.2 绑定关系 | 补"family 定位 = 锁定 session 行的 `family_id`，不依赖 journal" |
| §3.1 DDL | `refresh_families.rotation_key_hash` 改为 **NULL**；新增 V20 三步（建表 → 回填 → 加 FK） |
| §3.3 | 补"清理与回放并发"策略（§4） |
| §5.1 | 补 env 变量名、解析校验、轮换保留期（§5） |
| §8 测试矩阵 | 补"两实例并发"（§6）与"四态请求头"（§2） |

---

## 8. 仍未解决 / 需批准

1. V20 的三步（建表 + 回填 + `ALTER TABLE … ADD CONSTRAINT`）是否可接受——**ALTER 会短暂锁表**，虽在测试库无流量，生产需评估；
2. `key_version` 用 `SMALLINT` 数字还是 `VARCHAR(8)` kid 字符串（影响轮换可读性）；
3. 旧 family（`rotation_key_hash IS NULL`）是否需要"用户下次登录后自动获得 key"的过渡说明（实现上天然满足：新登录 = 新 family）。

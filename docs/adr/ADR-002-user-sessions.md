# ADR-002 新增 user_sessions（Refresh Token 持久化）

- Status: Accepted
- Date: 2026-11-23
- Revision: r3（清理并发与事务语义定稿）
- Impact: MVP 表数 17 → 18（B 阶段 7 / C 阶段 3 不变）
- Related: ADR-001（Spring Boot 4.1.3）、ADR-003（MySQL 8.4.13）

## 1. Context

冻结设计 `phase-d-system-architecture.md` §6.1-1 要求"refresh token 存服务端"，但 27 张表
（MVP 17 / B 7 / C 3）中无任何会话承载结构；§6.1-6 将"refresh token 撤销机制、JWT 轮换策略、
并发会话策略"列为【待决策】。属设计内部未闭合点，需新增承载表。

本 ADR 记录该表的引入、生命周期、轮换协议、清理策略、并发与事务语义，以及验收所需的
真实数据库并发测试要求。**不修改阶段 D 冻结设计正文**。

## 2. Decision

新增 `user_sessions`。**只存 SHA-256 哈希；明文令牌不落库、不落日志。**
令牌本体：32 字节 CSPRNG → base64url（43 字符），服务端仅保存其 sha256 hex。

```sql
CREATE TABLE user_sessions (
  id                 BIGINT      NOT NULL AUTO_INCREMENT,   -- 与 users.id 同为有符号 BIGINT
  user_id            BIGINT      NOT NULL,                  -- 同 users.id，禁止 UNSIGNED
  family_id          CHAR(36)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  refresh_token_hash CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  token_version      INT         NOT NULL DEFAULT 0,
  family_expires_at  DATETIME    NOT NULL,                  -- family 绝对上限，轮换时继承不变
  issued_at          DATETIME    NOT NULL,
  expires_at         DATETIME    NOT NULL,                  -- 单令牌滑动过期
  last_used_at       DATETIME    NULL,
  rotated_from_id    BIGINT      NULL,
  device_label       VARCHAR(64) NULL,
  user_agent_hash    CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NULL,
  ip_hash            CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NULL,
  revoked_at         DATETIME    NULL,
  revoke_reason      VARCHAR(32) NULL,   -- rotated/logout/reuse_detected/admin
  created_at         DATETIME    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_session_hash    (refresh_token_hash),
  UNIQUE KEY uk_session_scope   (user_id, family_id, id),            -- 供自引用复合外键
  UNIQUE KEY uk_session_version (user_id, family_id, token_version),
  KEY idx_session_user        (user_id, revoked_at),
  KEY idx_session_user_family (user_id, family_id, expires_at),      -- 清理与范围锁定的访问路径
  CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES users(id),
  CONSTRAINT fk_session_prev FOREIGN KEY (user_id, family_id, rotated_from_id)
    REFERENCES user_sessions (user_id, family_id, id)
    ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB;
```

**类型约束说明**：`users.id` 为有符号 `BIGINT`（冻结设计通用约定），故 `user_id` 与
`rotated_from_id` 必须同为**有符号 BIGINT**，使用 `BIGINT UNSIGNED` 会导致外键建立失败。

## 3. 生命周期

| 项 | 定义 |
|---|---|
| 单令牌有效期 | **30 天滑动**：每次成功轮换，新令牌 `expires_at = MIN(NOW(3) + INTERVAL 30 DAY, family_expires_at)` |
| family 绝对生命周期 | **90 天**：`family_expires_at = 首次登录 + 90d`，轮换时**原样继承**；到期后即使单令牌未过期也不得轮换 |
| access token | 2h（沿用冻结设计 §6.1），不落库 |
| 会话保留期 | family 到期且末条令牌过期**满 90 天**后清理 |

## 4. 时间基准（统一使用数据库时间）

- **所有时间判断与写入一律以数据库时间为准**，不使用应用服务器时钟：
  - 判定基准：锁定读附带 `NOW(3) AS db_now`，应用层以 `db_now` 比较 `expires_at` / `family_expires_at`；
  - 写入值：`issued_at` / `last_used_at` / `revoked_at` / `created_at` 一律由 SQL 的 `NOW(3)` 生成；
  - `expires_at` 由 SQL 计算，不由应用传入。
- **列精度**：本表时间列沿用通用约定 `DATETIME`（秒级存储）；`NOW(3)` 仅作为**比较基准**提供毫秒精度，
  10 秒窗口判定不受影响。此为本表的局部实现说明，不改变通用约定。
- **JDBC 时区**：连接串显式 `connectionTimeZone=SERVER`（或等价 `serverTimezone`），避免 JVM 时区与
  数据库时区不一致导致的偏移。

## 5. 轮换协议（服务端按 hash 查找，不信任客户端传入的 oldId）

```
BEGIN;                                    -- 隔离级别：InnoDB 默认 REPEATABLE READ
-- ① 以 hash 定位（uk_session_hash 唯一等值，仅锁该行）
SELECT id, user_id, family_id, token_version,
       expires_at, family_expires_at, revoked_at, revoke_reason, NOW(3) AS db_now
  FROM user_sessions WHERE refresh_token_hash = :hash FOR UPDATE;

-- ② 无记录 → 401 TOKEN_INVALID，不撤销任何会话（未知 token 不得误伤他人）

-- ③ 校验（全部基于 db_now）：user_id 与上下文一致；revoked_at IS NULL；
--    expires_at > db_now；family_expires_at > db_now

-- ④ 原子消费（条件含 hash + 未撤销 + 未过期 + family 未到期）
UPDATE user_sessions
   SET revoked_at = NOW(3), revoke_reason = 'rotated', last_used_at = NOW(3)
 WHERE refresh_token_hash = :hash
   AND revoked_at IS NULL
   AND expires_at > NOW(3)
   AND family_expires_at > NOW(3);

-- ⑤ affected_rows 必须 == 1 才签发；否则 ROLLBACK 并进入分类分支

-- ⑥ 插入新令牌（同 user_id、同 family_id；token_version+1；rotated_from_id=旧 id；
--    family_expires_at 原样继承；expires_at = MIN(NOW(3)+30d, family_expires_at)）
COMMIT;
```

## 6. 结果分类

| 分类 | 触发条件 | HTTP | family 处理 |
|---|---|---|---|
| `ROTATED` | ④ affected=1 | 200 | 正常续期 |
| `CONCURRENT_REFRESH` | ④ affected=0，`revoke_reason='rotated'` 且 `db_now - revoked_at ≤ 10s` | 409 | **不撤销** |
| `TOKEN_REUSED` | ④ affected=0，`revoke_reason='rotated'` 且超 10s | 401 | **family 级撤销**（`reuse_detected`） |
| `TOKEN_EXPIRED` | `expires_at <= db_now` 或 `family_expires_at <= db_now` | 401 | 不撤销 |
| `TOKEN_REVOKED` | `revoke_reason IN ('logout','admin','reuse_detected')` | 401 | 不重复撤销 |
| `TOKEN_INVALID` | 无记录 | 401 | **不撤销任何会话** |

### 10 秒窗口的性质（必须原样保留）

- 该窗口是**降低误伤的启发式折中，不是身份判定机制**；系统无法据此可靠区分"合法并发"与"令牌盗用"。
- **双向误判均存在**：
  - 超过 10 秒的**合法延迟请求**（弱网、休眠唤醒、客户端串行重试失败）可能被判为 `TOKEN_REUSED`，
    触发 **family 整体撤销**，用户被强制重新登录；
  - 10 秒内的**恶意重放**会被当作 `CONCURRENT_REFRESH`，返回 409 而**不撤销 family**。
- 因此窗口只影响**误伤概率**与**告警灵敏度**，**不构成安全保证**；不因此引入 Redis / 消息队列 / 新表。

## 7. 撤销

| 场景 | 实现 |
|---|---|
| 单设备退出 | `UPDATE … SET revoked_at=NOW(3), revoke_reason='logout' WHERE id=:id AND user_id=:uid AND revoked_at IS NULL` |
| 全部设备退出 | 同条件按 `user_id` 批量 |
| 复用撤销 | `WHERE user_id=:uid AND family_id=:fid AND revoked_at IS NULL` |

## 8. 清理（以 family 为单位；不要求 revoked_at）

### 8.1 资格语义

- 资格**只看时间**，不要求记录被显式撤销：
  `family_expires_at < NOW(3)` **且** `MAX(expires_at) < NOW(3) - INTERVAL 90 DAY`。
- **不得**使用 `SUM(revoked_at IS NULL) = 0` 之类的条件——自然过期的会话 `revoked_at` 恒为 NULL，
  该条件会导致其永久无法清理。
- **不得**为清理而把自然过期伪造成 `logout` 或 `reuse_detected`：清理**不修改** `revoked_at` /
  `revoke_reason`，直接删除；真实成因只体现在审计的统计字段中。

### 8.2 候选查询（按 user_id + family_id 隔离）

```sql
SELECT user_id,
       family_id,
       COUNT(*)                AS row_cnt,
       MIN(issued_at)          AS first_issued,
       MAX(expires_at)         AS last_expire,
       MAX(family_expires_at)  AS family_exp,
       SUM(revoked_at IS NULL) AS never_revoked_rows   -- 仅用于审计统计
  FROM user_sessions
 GROUP BY user_id, family_id
HAVING MAX(family_expires_at) < NOW(3)
   AND MAX(expires_at)        < NOW(3) - INTERVAL 90 DAY
 ORDER BY MAX(expires_at)
 LIMIT 50;
```

### 8.3 锁定读取 + 应用层资格判定（**不再使用第二条聚合查询**）

> **为什么不用聚合做复核**：非锁定 `SELECT` 在 REPEATABLE READ 下是一致性读（快照读），
> 由事务内第一次一致性读建立快照；前一条 `FOR UPDATE` **不会**为后续普通 SELECT 刷新快照。
> 因此"聚合 + 事后 FOR UPDATE"无法保证判定基于当前数据。MySQL 也不支持对聚合/`GROUP BY`
> 使用锁定读。**正确做法：唯一一条锁定读取回全部判定列，聚合在应用层完成。**

```sql
-- 唯一判定语句（current read）
SELECT id, token_version, issued_at, expires_at, family_expires_at, revoked_at, NOW(3) AS db_now
  FROM user_sessions
 WHERE user_id = :uid AND family_id = :fid
 ORDER BY id
 FOR UPDATE;
```

应用层据此计算：`hasActive = ∃(expires_at > db_now)`、`lastExpire = MAX(expires_at)`、
`familyExp = family_expires_at`（family 内恒定）、`neverRevoked`、`revokedRows`。
不满足资格（`hasActive=0` 且 `lastExpire < db_now-90d` 且 `familyExp < db_now`）→ **正常返回并提交**
（释放锁，不写审计）；满足 → 进入 8.4。

### 8.4 单 family 清理事务（应用层 JDBC，同一连接、同一事务）

```java
// 事务边界：@Transactional(propagation = REQUIRED, rollbackFor = Exception.class)
// 所有 jdbc 调用必须复用同一 Connection / 同一事务
public PurgeResult purgeFamily(long uid, String fid) {

    // ① 锁定读（唯一判定来源）
    List<SessionRow> rows = jdbc.query(
        "SELECT id, token_version, issued_at, expires_at, family_expires_at, revoked_at, NOW(3) AS db_now " +
        "FROM user_sessions WHERE user_id = ? AND family_id = ? ORDER BY id FOR UPDATE",
        rowMapper, uid, fid);

    if (rows.isEmpty()) return PurgeResult.SKIPPED;          // 已被其他 worker 处理

    // ② 应用层资格判定（基准取 db_now，非 JVM 时钟）
    Instant dbNow      = rows.get(0).dbNow;
    boolean hasActive  = rows.stream().anyMatch(r -> r.expiresAt.isAfter(dbNow));
    Instant lastExpire = rows.stream().map(r -> r.expiresAt).max(Instant::compareTo).get();
    Instant familyExp  = rows.get(0).familyExpiresAt;
    long neverRevoked  = rows.stream().filter(r -> r.revokedAt == null).count();
    long revokedRows   = rows.size() - neverRevoked;

    if (hasActive
        || !lastExpire.isBefore(dbNow.minus(90, ChronoUnit.DAYS))
        || !familyExp.isBefore(dbNow)) {
        return PurgeResult.SKIPPED;      // 正常提交（非回滚）
    }

    // ③ 审计先插入：after_json 初始化为对象，避免 NULL 传播
    KeyHolder kh = new GeneratedKeyHolder();
    jdbc.update(con -> {
        PreparedStatement ps = con.prepareStatement(
            "INSERT INTO action_logs(user_id, action, entity_type, entity_id, before_json, after_json, created_at) " +
            "VALUES (?, 'session_purged', 'user_session_family', ?, " +
            "        JSON_OBJECT('family_id', ?, 'row_count_planned', ?, 'first_issued_at', ?, " +
            "                    'last_expires_at', ?, 'never_revoked_rows', ?, 'revoked_rows', ?), " +
            "        JSON_OBJECT('deleted_count', 0), NOW(3))",
            Statement.RETURN_GENERATED_KEYS);
        ps.setLong(1, uid);
        ps.setLong(2, rows.get(0).id);       // entity_id = family 最小 id（BIGINT）
        ps.setString(3, fid);
        ps.setInt(4, rows.size());
        ps.setTimestamp(5, Timestamp.from(rows.stream().map(r -> r.issuedAt).min(Instant::compareTo).get()));
        ps.setTimestamp(6, Timestamp.from(lastExpire));
        ps.setLong(7, neverRevoked);
        ps.setLong(8, revokedRows);
        return ps;
    }, kh);
    long auditId = kh.getKey().longValue();  // 显式保存，避免依赖 LAST_INSERT_ID 二次查询

    // ④ 分批删除：同一连接、同一事务；子→父（token_version 降序）
    long deleted = 0;
    while (true) {
        int n = jdbc.update(
            "DELETE FROM user_sessions WHERE user_id = ? AND family_id = ? " +
            "ORDER BY token_version DESC LIMIT 1000", uid, fid);
        deleted += n;
        if (n == 0) break;
    }

    // ⑤ 回填实际删除数（整字段覆盖，不依赖 JSON_SET 与初始值）
    jdbc.update("UPDATE action_logs SET after_json = JSON_OBJECT('deleted_count', ?) " +
                "WHERE id = ? AND user_id = ?", deleted, auditId, uid);

    return PurgeResult.purged(deleted);
}
```

**要点**
1. 审计插入、全部批次删除、`deleted_count` 回填**处于同一事务**；任一步异常 → 整体回滚，
   不出现"有审计无删除"或"有删除无审计"。
2. `DELETE … ORDER BY token_version DESC LIMIT 1000` 按批执行，**每批以 `update()` 返回值累加**，
   返回 0 时结束；不跨事务拆分（保证审计与实际删除一致）。
3. 删除顺序保证子记录先于父记录，满足 `fk_session_prev` 的 `ON DELETE RESTRICT`；
   **不得**改为 `CASCADE` / `SET NULL`（会破坏历史链）。
4. `entity_id` 存 family 最小 `id`（BIGINT）；`family_id` 放入 JSON——冻结设计 §2.17 未规定
   `entity_id` 类型，而其他实体均用 BIGINT，故不得写入 CHAR(36)。
5. 审计内容不含 token hash、明文令牌与 IP 原文。

## 9. refresh 与 cleanup 的并发

### 9.1 访问路径与锁定范围（**须以 EXPLAIN 实测为准，不得当作既定事实**）

| 候选索引 | 谓词可用性 | 满足 `ORDER BY id` | 锁定形态 |
|---|---|---|---|
| `uk_session_scope(user_id, family_id, id)` | 前两列等值 | 是（天然有序，无 filesort） | 该前缀范围的 next-key 锁（记录 + 前间隙；扫描至末尾时含末端间隙） |
| `idx_session_user_family(user_id, family_id, expires_at)` | 前两列等值 | 否（需 filesort） | 同样 next-key，但间隙边界按 `expires_at` 排列 |
| `idx_session_user(user_id, revoked_at)` | 需再过滤 family_id | 否 | 扫描行数更多 |
| `uk_session_hash` | 无对应谓词 | — | 不可用 |
| 全表扫描 | 小表/统计失真时可能 | 否 | 锁全表记录 |

**实施期必须用 `EXPLAIN` + `performance_schema.data_locks` 验证的条件**：
实际选中的 `key`、是否出现 `Using filesort`、扫描行数；并分别在 100 行与 10k 行规模下复测，
确认执行计划未发生翻转。若计划翻转，需重跑并发测试确认结论不变。

### 9.2 锁竞争行为

| 情形 | 行为 |
|---|---|
| Refresh 先持旧行 X 的排他锁 | Cleanup 的范围锁定读**必然等待 X**；等待期间它已按扫描顺序取得 X 之前记录与间隙的锁，并**保留至事务结束**（处于"部分持锁 + 阻塞"的中间态），**无法"先完成范围锁定"再删除** |
| Cleanup 先持范围锁 | Refresh 的 `SELECT … WHERE hash=? FOR UPDATE` 等待该行；Cleanup 提交后，Refresh 的锁定读**返回空集** → 401，不会进入 INSERT |
| 双方交错 | 标准协议下预期**由锁等待串行化**，收敛为下述两类结果之一 |

**约定与边界（不得表述为"任何执行计划下绝对不可能死锁"）**
- **标准协议下预期通过锁等待串行化**，正常路径收敛为：
  - **A**：Refresh 先完成并提交 → Cleanup 解除等待后，其锁定读按范围重新求值**包含新行** →
    `hasActive=1` → 跳过（不删除、不写审计）；
  - **B**：Cleanup 先完成并提交 → Refresh 的锁定读返回空集 → 401，**不会尝试 INSERT**。
- **实际索引与锁范围必须在 MySQL 8.4.13 实施测试中验证**（见第 11 节）；本节结论以当前索引定义
  与协议为前提，执行计划变化时须重新验证。
- **1213（死锁）/ 1205（锁等待超时）的处理**：必须让**整个事务完整回滚**（不得吞异常后继续执行），
  由**事务外层**决定是否重试；重试不得在已标记 rollback-only 的事务内进行。
- **1452（外键失败）不再作为正常并发结果**：按当前协议，父行被删除需 Cleanup 持有其排他锁，
  而该锁在 Refresh 提交前由其持有，二者互斥，故正常路径不应出现 1452。
  **若实际出现 1452，视为协议或实现偏离（如消费与插入被拆到两个事务），必须调查，不计入合法结果。**

### 9.3 `@Transactional` 语义要求

| 项 | 要求 |
|---|---|
| 资格不满足 | **正常 `return` → 事务提交**（释放锁），**不是 ROLLBACK** |
| 1213 / 1205 | 异常必须抛出以触发**整体回滚**；不得 `catch` 后继续执行（否则部分工作被提交） |
| 重试位置 | **在事务外层**（调度循环）捕获并重试该 family，使用**新事务**；不得在 rollback-only 事务内继续 |
| 受检异常 | 需 `rollbackFor = Exception.class` |
| 时长约束 | 建议 `@Transactional(timeout = …)` 限制单 family 处理时长 |

## 10. 版本唯一性（`uk_session_version`）

| 检查 | 结论 |
|---|---|
| 正常轮换 | 新行 `token_version = 旧+1`，同 family 内唯一 → 不冲突 |
| 并发双刷 | ④ 条件更新保证仅一方 `affected=1`，失败方回滚，不插入重复版本 → 不冲突 |
| 自引用外键 | `fk_session_prev` 依赖 `uk_session_scope`，与 `uk_session_version` 为不同索引 → 兼容 |
| 收益 | 任何竞态/重试路径都无法插入重复代次，作为数据库层最后防线 |

## 11. 验收所需的并发测试（MySQL 8.4.13 实机）

**装置要求**：Testcontainers `mysql:8.4.13`；**两个独立 `Connection`**（`autoCommit=false`）；
`CountDownLatch` 事务屏障精确控制先后；`SET SESSION innodb_lock_wait_timeout = 2` 使等待显式化；
断言基于 `performance_schema.data_locks` / `data_lock_waits`，**不得用 sleep 猜测时序**；
每个用例先执行 `EXPLAIN` 记录实际索引与 filesort 情况。

| ID | 场景 | 合法断言 |
|---|---|---|
| M1 | Refresh 先持 X，Cleanup 后到 | Cleanup **必须阻塞**（`data_lock_waits` 出现指向 Refresh 的等待）；Refresh 提交后 Cleanup 解除阻塞，锁定读含新行 → `hasActive=1` → SKIPPED，**无删除、无审计** |
| M2 | Cleanup 先持范围锁，Refresh 后到 | Refresh 阻塞或 1205；Cleanup 提交后 Refresh 返回空 → 401；**不出现 INSERT** |
| M3 | 双方交错 | 仅允许 **A** 或 **B** 两类结果；**明确断言：不得出现"Cleanup 已删除 + Refresh 收到 1452"**，若出现即判定失败并进入调查 |
| M4 | 锁视图佐证 | `data_locks` 可见记录锁与间隙锁，`data_lock_waits` 可见等待链，证明结论源于锁语义 |
| M5 | 1205 超时 | 事务**完整回滚**（无审计、无删除）；外层捕获后可安全重试 |
| M6 | 1213（防御性构造） | 失败方事务**完整回滚**：`user_sessions` 行数不变、`action_logs` 无孤立 `session_purged`；成功方一致 |
| M7 | 双 Cleanup worker | 仅 1 条审计；另一侧锁定读返回 0 行并跳过 |
| M8 | 计划稳定性 | 100 行 / 10k 行规模下 `EXPLAIN` 记录 `key` 与 filesort；计划翻转则复跑 M1–M3 |
| M9 | 自然过期可清理 | `revoked_at` 全 NULL、`MAX(expires_at)=db_now-95d` → 整 family 删除；审计 `never_revoked_rows=行数`、`revoked_rows=0`、`deleted_count=行数` |
| M10 | 保留期内不删 | `MAX(expires_at)=db_now-30d` → 不删除、不写审计 |
| M11 | 跨租户隔离 | 构造 A/B 同值 `family_id` → 仅删除目标 `(user_id, family_id)` |
| M12 | 时钟解耦 | 应用时钟偏移 ±5 分钟，判定与轮换结果不变（验证 `db_now` 基准生效） |

## 12. Consequences

- MVP 表数 17 → **18**；Sprint 1 建表顺序：users → **user_sessions** → user_profiles →
  job_preferences → ai_request_nonces。
- **不修改阶段 D 冻结设计正文**；本 ADR 为该表的唯一依据。
- 清理为幂等操作，可被调度器重复触发；失败仅影响当轮，不影响已提交数据。

## 13. Alternatives（均否决）

| 方案 | 否决理由 |
|---|---|
| R1 取消 refresh，2h 重登 | 不改表数，但用户体验差，且与冻结设计"refresh 30d"冲突 |
| R2 access 延长至 8h 无 refresh | 令牌泄露窗口显著变大 |
| R3 refresh 存 Redis | 违反"MVP 不引入 Redis"的既定约束，且重启丢失 |

## 14. Rollback

删除本表、前端改为 R1（2h 重登）。仅限 E.1 内；进入 E.2 后不再回退。

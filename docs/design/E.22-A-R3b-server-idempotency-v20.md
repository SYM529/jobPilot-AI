# E.22-A-R3b-D：服务端 Refresh Token 幂等 与 V20 安全设计

> 状态：**设计定稿，待人工审查**。本阶段未创建 V20、未改任何代码、未连库。
> 目标场景：R1 复现的 **A（标签页 1）卸载、请求在途；B（标签页 2，同 BrowserContext、旧 Cookie）立即发起轮换**。
> 本设计让 B 用**与 A 相同的 `rotationKey`** 命中服务端幂等记录，**直接拿回与 A 完全相同的后继 refresh token**，不产生第二个后继、不返回 40901。

---

## 1. 当前真实实现（只读核验）与设计假设的差异

| 项 | 实际代码 | 与设计假设的差异 |
|---|---|---|
| 登录端点 | `AuthController#login` `POST /api/v1/auth/sessions` → `AuthService#login`（`server/.../auth/web/AuthController.java` L86-99） | 响应体 `TokenResponse.bearer(accessToken, expiresIn)` **只有 3 个字段**，需**加性**新增 `rotationKey` |
| 刷新端点 | `AuthController#rotate` `POST /api/v1/auth/sessions/rotations`（L101-118），校验 `X-Requested-With`，无请求体 | 需新增**可选**请求头 `X-Rotation-Id`；现有 CSRF 头保持不变 |
| 轮换事务 | `SessionService#rotate`（`auth/session/SessionService.java` **L54-111**）`@Transactional(rollbackFor=Exception.class)` | 幂等分支必须插在"已撤销→分类"处（L71-73），**不得**放到 `AuthService`（那里只做分类→HTTP 映射，L143-156） |
| 行锁 | `JdbcSessionRepository#lockByTokenHash` **L58-66** `SELECT … FOR UPDATE` | 已具备；新流程沿用同一把锁，不新增锁顺序 |
| 原子消费 | `#consumeByTokenHash` **L69-80**（四条件 UPDATE） | 不变 |
| 后继插入 | `#insertRotation` **L83-97**（`LEAST(NOW+30d, family_expires_at)`） | 不变；幂等记录须**同事务**插入 |
| 并发窗口 | `SessionService.CONCURRENT_WINDOW = 10s`（**L32**）、`classifyRevoked` **L173-186** | 不变；幂等查询的 `expires_at` 必须**等于**该窗口，不引入新窗口 |
| 40901 | `ApiErrorCode.CONCURRENT_REFRESH(40901)`；`AuthService#refresh` L152 映射 | 不变（仅"同 token+同 key 重放"走新分支） |
| 表结构 | `V2__create_user_sessions.sql`：`family_id CHAR(36) ascii_bin`、`uk_session_hash`、`uk_session_version(user_id,family_id,token_version)`、自引用复合外键 `fk_session_prev` | **无 family 级表、无 rotation 相关列** → 需 V20 新增；V2 由 ADR-002 冻结，**不得改** |
| 调度器 | 全仓**无** `@Scheduled`/`@EnableScheduling`（E.20-L 已核验） | 清理**不能**依赖定时任务 |
| 仓储风格 | 纯 `JdbcTemplate` + 手写 SQL + `RowMapper`，无 JPA | 新仓储须同风格 |

**结论**：不存在可复用的 rotationKey / 幂等结构，全部为新增；但与现有"行锁 + 条件更新 + 同事务"的骨架完全兼容，**无需改动既有 SQL 语义**。

---

## 2. rotationKey 设计

### 2.1 生成

| 项 | 决定 |
|---|---|
| 随机源 | `SecureRandom`（`java.security.SecureRandom`），**不**从 userId / sessionId / token / 时间戳推导 |
| 长度与编码 | **32 字节（256 bit 熵）→ Base64URL 无填充 = 43 字符**（`[A-Za-z0-9_-]{43}`） |
| 是否存明文 | **否**。库内只存 `SHA-256(rotationKey)` 的 64 位小写 hex（与 `refresh_token_hash` 同惯例） |
| 是否凭据 | **不是**。不参与认证、不用于换取任何权限；泄漏它**不能**替代 refresh token |
| 生成方 | **仅服务端**（浏览器不得生成） |

### 2.2 绑定关系

| 对象 | 关系 |
|---|---|
| user | `refresh_families.user_id`（FK `users.id`），一 family 一 user |
| user_session | 通过 `family_id` 关联；一个 family 有多条 session（token_version 0..n） |
| refresh token family | **1:1**（`refresh_families.family_id` 即 PK）——这就是"同一 family 内稳定"的落点 |
| 当前 token hash | **无绑定**（key 不随 token 版本变化）；幂等记录的**复合键**才把 `(old_token_hash, key_hash)` 绑在一起 |
| logout | 单设备登出：撤销 session 行，**不**删 family（同 family 其它版本已失效）；`logoutAll`：撤销该用户全部 family → 幂等失效 |
| 新登录 | **新 family = 新 key**（UUID 新 family_id） |
| 多设备登录 | 每设备独立 family、独立 key → **天然不共享轮换结果** |

**证明不共享**：幂等记录唯一键是 `(old_token_hash, rotation_key_hash)`，而 `old_token_hash` 全局唯一（`uk_session_hash`），因此即使两个 family 偶然用了同一个 key，也**不可能**命中彼此的记录。反向：同 key 不同 token 由复合键区分（业务决策 #7）。

### 2.3 生命周期

| 事件 | 行为 |
|---|---|
| 登录成功 | 与 `insertInitialSession` **同事务**插入 `refresh_families`（含 key_hash）→ 明文 key 只出现在登录响应体 |
| 轮换 | key **不变**；新 session 行沿用同一 family |
| 单设备登出 | `revokeById(reason='logout')`；family 行保留（`revoked_at` 可空），幂等仍可用（无害：其 token 已撤销，后续走 REVOKED） |
| family 撤销（reuse/admin/logoutAll） | `revokeFamily` 后置 `refresh_families.revoked_at = NOW(3)` → **幂等查询一律失败**，退回既有 401 语义 |
| 重新登录 | 新 family + 新 key；旧 key 无记录可命中 |
| session 过期 | `expires_at` 判定在锁内进行；过期 → 既有 EXPIRED 语义，**不**走幂等分支 |
| 旧标签页持旧 key | 与当前 family 的 key_hash 不匹配 → **不进入幂等分支**，退回既有分类（10s 内 40901 / 超窗 reuse），**不新增错误码、不撤销 family**（避免把"用户开了两个账号"升级为安全事故） |

### 2.4 API 契约

**登录响应（加性）**

```json
{ "code": 0, "message": "ok", "requestId": "…",
  "data": { "accessToken": "…", "tokenType": "Bearer", "expiresIn": 900,
            "rotationKey": "3xJ8…（43 字符 base64url）" } }
```

**刷新请求（加性，可选）**

```
POST /api/v1/auth/sessions/rotations
X-Requested-With: XMLHttpRequest
X-Rotation-Id: 3xJ8…（43 字符）
```

| 情形 | 行为 |
|---|---|
| 缺头 | **完全保持现有行为**（40901 / 40104 / 40103 不变）——旧客户端零影响 |
| 头存在且与 family key 匹配 | 进入幂等分支（仅当该 token 已被 rotated） |
| 头存在但与 family 不匹配 | 视为"不可幂等"，退回现有分类；**不报新错、不撤销 family** |
| 格式非法（长度/字符集不符） | **忽略该头**（按缺头处理）+ `WARN` 日志（只记 `rotation_key_malformed=true`）。理由：若返回 40001，一个损坏的 localStorage 值会让用户永久无法恢复（比现状更糟）；格式校验不是安全边界（不匹配已在上一行处理） |
| 明文泄漏 | 任何日志/异常/审计**不得**记录 key 或其 hash；只允许记录布尔存在性 |

---

## 3. V20 候选结构（MySQL 8.4.13，仅设计，不创建文件）

### 3.1 两张新表

```sql
-- ① family 级：rotationKey 的归属（一 family 一行）
CREATE TABLE refresh_families (
  family_id          CHAR(36)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id            BIGINT      NOT NULL,
  rotation_key_hash  CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at         DATETIME(3) NOT NULL,
  revoked_at         DATETIME(3) NULL,
  PRIMARY KEY (family_id),
  KEY idx_family_user (user_id, revoked_at),
  CONSTRAINT fk_family_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;

-- ② 幂等流水：一次逻辑轮换一行（成功后才有行）
CREATE TABLE refresh_rotation_journal (
  id                BIGINT       NOT NULL AUTO_INCREMENT,
  user_id           BIGINT       NOT NULL,
  family_id         CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  old_token_hash    CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  rotation_key_hash CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  new_session_id    BIGINT       NOT NULL,
  successor_iv      VARBINARY(12)  NOT NULL,   -- GCM nonce
  successor_ct      VARBINARY(256) NOT NULL,   -- 密文 + 16B tag
  key_version       SMALLINT     NOT NULL,
  created_at        DATETIME(3)  NOT NULL,
  expires_at        DATETIME(3)  NOT NULL,     -- = created_at + 10s（与 CONCURRENT_WINDOW 同值）
  PRIMARY KEY (id),
  UNIQUE KEY uk_rotation_idem (old_token_hash, rotation_key_hash),
  KEY idx_rotation_expires (expires_at),
  KEY idx_rotation_family (user_id, family_id),
  CONSTRAINT fk_rotation_user FOREIGN KEY (user_id) REFERENCES users(id),
  CONSTRAINT fk_rotation_family FOREIGN KEY (family_id) REFERENCES refresh_families(family_id),
  CONSTRAINT fk_rotation_session FOREIGN KEY (new_session_id) REFERENCES user_sessions(id)
) ENGINE=InnoDB;
```

**为什么两张表而不是给 `user_sessions` 加列**：
- 幂等键是**二元组** `(old_token_hash, key_hash)`，单列无法表达唯一性；
- `user_sessions` 由 ADR-002 冻结，加轮换密文列会污染"会话即令牌"的语义；
- family 级 key 与 token 级行是 1:N，放在 session 行上会重复并产生"哪一行是权威"的问题。

### 3.2 状态语义（刻意不设 pending）

| 概念 | 表达方式 | 理由 |
|---|---|---|
| pending | **不存在** | 记录与"消费旧 token + 插入后继"在同一事务提交；未提交即不可见，无需中间态 |
| completed | 行存在 | — |
| expired | `expires_at <= NOW(3)` | 不落状态位，避免清理任务成为正确性依赖 |
| failed | **不落库** | 事务失败即回滚；不存在"失败记录" |

> 若坚持要状态位，只会引入"pending 行被误读"的新故障面，故不采纳。

### 3.3 唯一键冲突的恢复路径

`uk_rotation_idem` 冲突 = 另一事务已写入同一逻辑轮换（正常情况下被行锁挡在前面，属兜底）：
捕获 `DuplicateKeyException` 且消息含 `uk_rotation_idem` → **整个事务回滚** → 重读旧行 + 读 journal → 走幂等返回。**只重试一次**，仍冲突则抛 500（不伪造成功）。

---

## 4. 事务时序与多实例协调

### 4.1 单实例（现状）→ 幂等分支插入点

```
BEGIN
  locked = lockByTokenHash(hash) FOR UPDATE          -- L58-66，串行化同一旧 token
  if empty → INVALID
  if session.isRevoked():
      if reason=='rotated':
          family = SELECT * FROM refresh_families WHERE family_id=?
          if headerOk && family.rotation_key_hash==headerHash && dbNow<=revoked_at+10s:
              row = SELECT … FROM refresh_rotation_journal
                    WHERE old_token_hash=? AND rotation_key_hash=? FOR SHARE   -- 当前读
              if row && row.expires_at > dbNow:
                  plain = decrypt(row)                -- AEAD 校验失败 → 抛异常（fail closed）
                  COMMIT → return ROTATED(plain, row.new_session_id)
          -- 否则落回既有：≤10s → CONCURRENT；>10s → REUSED(+revokeFamily)
  …既有校验（过期/账号状态）…
  consumeByTokenHash(hash)          -- 必须 affected==1
  newId = insertRotation(...)
  INSERT refresh_rotation_journal(... encrypted successor ...)   -- 同事务
COMMIT
```

**为什么幂等查询必须用"当前读"**：InnoDB 默认 REPEATABLE READ，普通 SELECT 读快照；第二个事务在等锁期间快照可能早于第一个事务提交。`FOR SHARE`（或 `FOR UPDATE`）是当前读，能看到刚提交的行。

### 4.2 两实例并发（同 token + 同 key）

| 时刻 | 实例 A | 实例 B | MySQL |
|---|---|---|---|
| t0 | BEGIN，`FOR UPDATE` 锁住旧行 | BEGIN，`FOR UPDATE` **阻塞** | 行锁被 A 持有 |
| t1 | consume → insert 后继 → insert journal → COMMIT | 仍在阻塞 | 提交，锁释放 |
| t2 | 返回 200 + Set-Cookie(new) | 获得锁，读到 `revoked('rotated')`，`FOR SHARE` 读到 journal | — |
| t3 | — | 解密 → 返回 **同一** new | 无第二次插入 |

**结论**：两响应携带**完全相同的** `Set-Cookie` 值；数据库中只有一条后继 session、一条 journal。全程只有 MySQL 行锁与唯一键，无 JVM 状态。

### 4.3 两实例并发（同 token + **不同** key）

A 正常轮换 → B 命中 `reason='rotated'` 且 key 不匹配 → 落回 `CONCURRENT_REFRESH` → **40901**（既有语义不变，family 不撤销）。

### 4.4 锁与故障分析

| 风险 | 分析 |
|---|---|
| 死锁 | 锁顺序恒为：`user_sessions` 行 → `refresh_families` 行（读）→ `refresh_rotation_journal` 行。无反向获取，且 journal 插入不回头锁 session 行（FK 只加共享锁在父行，方向一致） |
| 锁等待 | t2 的阻塞时长 = A 的事务时长（毫秒级）；`innodb_lock_wait_timeout` 默认 50s，远大于此 |
| 唯一键冲突 | 仅兜底路径；单次重试 |
| 请求超时 | 客户端 15s 超时；若 A 事务卡住，B 可能超时 → 客户端表现为网络错误 → 前端有界退避重试（L1），仍安全（幂等） |
| 长事务 | 加密+插入均为内存与单行写，无外部调用，事务不会长 |

---

## 5. 后继明文暂存的安全评审

### 5.1 加密

| 项 | 决定 |
|---|---|
| 算法 | **AES-256-GCM**（认证加密，防篡改） |
| IV | 每条记录 **12 字节随机**（`SecureRandom`），存 `successor_iv`；**禁止**复用 IV |
| Tag | 16 字节，附在 `successor_ct` 尾部（`ciphertext ‖ tag`） |
| 密钥 | 32 字节，来自**环境变量** `APP_AUTH_ROTATION_KEYS="<kid>:<base64>,<kid2>:<base64>"`；与既有 `app.auth.jwt.keys.*` 同一种注入方式（已有先例，不引入新基础设施） |
| 版本 | `key_version` 列存 kid；解密时按行内 kid 选键，支持轮换期新旧并存 |
| 密钥位置 | **不得**与密文同库（DB 备份不含密钥）；**不得**硬编码、**不得**写入 `.env.test` |
| 失败处理 | `AEADBadTagException` → 抛 `IllegalStateException` → **500**（fail closed）；**绝不**降级为 409/401，也绝不返回明文猜测 |

### 5.2 AAD（防跨记录调换）

```
AAD = user_id ‖ family_id ‖ old_token_hash ‖ rotation_key_hash ‖ key_version
```

把五者纳入 AAD：攻击者若把 A 记录的密文搬到 B 记录，AAD 不匹配 → tag 校验失败。**不含 `id`**（自增 id 在插入前未知，会造成先有鸡还是先有蛋）。

### 5.3 暂存生命周期

| 项 | 决定 |
|---|---|
| 保存起点 | 与 journal 插入同事务（提交即生效） |
| TTL | `expires_at = created_at + 10s`，**与 `CONCURRENT_WINDOW` 严格同值**，不新增窗口 |
| 安全缓冲 | **不加**。加缓冲会延长"旧 token 可换回后继"的时间，属安全性让步；宁可让极边界请求落回 409 |
| 清理 | **机会式**：每次 rotate 事务内 `DELETE FROM refresh_rotation_journal WHERE expires_at < NOW(3) LIMIT 200`（走 `idx_rotation_expires`），无调度器依赖 |
| 清理与在线并发 | 只删**已过期**行；在线请求只读 `expires_at > NOW(3)` 的行 → 不会读到被删的活记录 |
| 过期密文 | 保留至被清理；读取时一律先判 `expires_at`，过期即视为不存在 |
| 密钥轮换 | 新记录用新 kid；旧记录按 `key_version` 解密，故轮换期必须**保留旧键**至少 10s+ 一个清理周期（建议 24h，配置化） |
| 备份/日志 | 备份只含密文；密钥不在库内 → 备份泄漏不等于令牌泄漏（除非环境变量同时泄漏） |

### 5.4 明文暴露面清单

| 面 | 处置 |
|---|---|
| 应用日志 | **禁止**打印 token / rotationKey / 密文；`RotationOutcome.toString()` 已对 token 脱敏，新记录类必须照做 |
| 异常栈 | 自定义异常不带值；`IllegalStateException("rotation journal decrypt failed")` 不带密文 |
| SQL 参数日志 | 生产 `logging.level` 不含 `org.springframework.jdbc` DEBUG；本次设计要求**显式确认**生产 profile 无 SQL 参数日志（当前 `application.yml` 只有 `root: INFO`，符合） |
| APM | 无 APM 接入；若未来接入，需在 instrumentation 层排除 `successor_ct`/`rotationKey` |
| 调试/管理接口 | 无 actuator 自定义端点；`/actuator` 仅 health,info → 不暴露 |
| 测试报告 | 测试断言只比对 hash 与长度，不打印明文 |
| JVM heap dump | 明文在 10s 窗口内存在于堆（不可避免）；限制：仅授权运维可 dump，dump 文件按凭据处理 |
| 数据库备份 | 仅密文（见 5.3） |

**BLOCKED 判定**：**不 BLOCKED**。项目已有"密钥经环境变量注入、绝不入库"的既定做法（JWT keys），本设计沿用同一模式；若后续引入 KMS 属增强，不阻塞。

---

## 6. 前端配套设计（不实施）

1. 登录成功：把 `rotationKey` 写入 `localStorage["jobpilot:rotation.key"] = {"v":1,"key":"…","email":"…","savedAt":…}`（**不写 sessionStorage**：跨标签页必须共享）。
2. 刷新请求：`X-Rotation-Id` 取该值；缺失/异常 → 不带头（退回现有行为）。
3. 登出 / logoutAll / 40103·40104 / 切换账号：删除该键。
4. 旧标签页：key 与当前 family 不匹配时，服务端只退化为 409/401 → 前端按既有逻辑处理（必要时回登录页），**不会**因 key 过期而被永久拒绝。
5. localStorage 被禁用/写入失败：try/catch → 不带头 → 明确降级（与今天行为一致），**不**伪造成功。
6. 40901 与幂等成功的区分：幂等成功是 **200 + 正常响应体**（含新 access token），前端无需特判；40901 仍走退避（L1）。
7. `rotationKey` **不得**放入 Authorization、URL、日志、埋点；它只在 `localStorage` 与一个请求头里出现。

---

## 7. 错误与兼容性

| 场景 | 行为 |
|---|---|
| 旧客户端（无头） | 完全等于今天 |
| 头格式非法 | 忽略（WARN），等于无头 |
| 头与 family 不匹配 | 退回既有分类（40901 / reuse） |
| 幂等命中 | **200**，与首次轮换响应同形（新 access token + 同一 refresh token 的 Set-Cookie） |
| 密文校验失败 | **500**（fail closed），不返回 token、不改会话状态 |
| 超 10s 重放（同 key） | **40104 + 撤销 family**（既有安全语义，不因幂等而放宽） |
| family 已撤销 | 40103/40104（既有） |
| `X-Requested-With` 缺失 | 403 40301（既有，且不消费 token） |

**不变量保持**：family 语义、单次消费、10s 窗口、40901 语义（除批准的同 key 重放分支）、API 路径、响应信封、Cookie 四属性（HttpOnly/Secure/SameSite=Strict/Path）。

---

## 8. 测试矩阵（设计，不执行）

| # | 场景 | 类型 |
|---|---|---|
| 1 | R1：A 卸载、B 新标签页立即启动、服务端延迟 1200ms → B 200 且与 A 同一 refresh token | 真实 Chrome + 集成 |
| 2 | 同 token + 同 key（并发两实例）→ 只一个后继、两响应 Set-Cookie 相同 | 多实例集成 |
| 3 | 同 token + 不同 key → 40901、family 未撤销 | JDBC 集成 |
| 4 | 不同 token + 同 key → 互不命中，各自正常轮换 | JDBC 集成 |
| 5 | 唯一索引冲突兜底路径（人为插队） | JDBC 集成 |
| 6 | 事务提交前崩溃（kill）→ 无 journal、旧 token 未消费 | 故障注入 |
| 7 | 事务提交后响应丢失 → 重放同 key 拿回同一后继 | 集成 |
| 8 | 10s 边界：≤10s 幂等命中；>10s → 40104 + family 撤销 | 集成（可控时钟或改 `created_at`） |
| 9 | 密文损坏 / 跨记录搬移 → 500，无令牌泄漏 | 安全测试 |
| 10 | 密钥版本切换（旧 kid 解密、新 kid 加密） | JDBC 集成 |
| 11 | 暂存过期与清理并发（DELETE 与 SELECT 竞争） | 集成 |
| 12 | 缺头旧客户端 → 行为与今天一致 | 单元 + 集成 |
| 13 | S1 同标签页导航（sessionStorage 场景） → 复用 localStorage key | 真实 Chrome |
| 14 | S2 新标签页接管（R1） | 真实 Chrome |
| 15 | 多设备 / 多账号切换 → key 不串 | 集成 + 浏览器 |
| 16 | localStorage 禁用 → 不带头，降级可恢复 | 浏览器 |
| 17 | 复制标签页（Chromium duplicate）兼容性 | 浏览器（补充） |

---

## 9. 风险与待决问题

| # | 问题 | 性质 |
|---|---|---|
| 1 | 密钥以环境变量注入（与 JWT 同模式）是否满足安全要求，还是必须 KMS | **需批准** |
| 2 | journal 保留策略：机会式清理在"零流量"时不会执行，最长残留多久可接受 | 需决策（建议：另附运维 SQL，不做定时任务） |
| 3 | 同浏览器多账号：localStorage 单键，后登录覆盖前者 → 另一标签页退化为无幂等（不报错、不锁死） | 已接受为限制 |
| 4 | 10s 边界：>10s 的迟到重放仍会撤销 family（既有语义）。若 A 的响应在 10.1s 才落地，B 已在 10.05s 触发 reuse → 用户被登出 | **既有风险**，本设计不放宽；如需放宽须单独立项 |
| 5 | `refresh_families` 与既有 `user_sessions` 的一致性（登录事务内双写） | 设计中已同事务；需集成测试 |
| 6 | 前端 localStorage 键名与版本（`v:1`）迁移 | R3a 细节 |

---

## 10. 是否具备进入实施阶段的条件

**具备，但需三项批准**：

1. **V20**（两张新表）批准；
2. **密钥注入方式**（env map，与 JWT 同模式）批准；
3. 确认**保持**"超 10s 重放即 reuse 撤销 family"的既有语义（本设计不放宽）。

不满足则不得进入实施：本设计**不依赖**单实例、JVM 内存或新基础设施，符合业务决策 #8/#9。

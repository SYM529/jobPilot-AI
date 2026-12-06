# E.22-A-R3e 服务端 refresh 幂等与 rotationKey 实现报告

> 日期：2026-12-06
> 依据：`docs/design/E.22-A-R3b-server-idempotency-v20.md`、`...-addendum.md`、
> `docs/design/E.22-A-R3c-decisions.md`（D1/D2）、`docs/reports/E.22-A-R3c-verification.md`
> 范围：后端实现 + 测试；未改前端，未改 compose 部署注入。

---

## 1. 结论摘要

| 项 | 结果 |
|---|---|
| 登录签发 `rotationKey` + 同事务写 family | **PASS** |
| `X-Rotation-Id` 四态判定 | **PASS** |
| 同 token + 同 key 幂等回放（返回同一后继） | **PASS** |
| 同 token + 不同 key → 409、family 不撤销 | **PASS** |
| 未知 KID / 密文失败 → 500 fail closed | **PASS** |
| V20 在真实 MySQL 经 Flyway 执行 | **PASS** |
| 后端全量测试 | **1311 例，0 失败、0 错误、93 跳过** |
| 前端回归（未改前端） | typecheck/build + 28 静态断言全绿 |
| 双实例真实链路（V5） | **PASS** |
| 真实链路反向用例（V6/V8） | **PASS** |

---

## 2. 交付内容

### 2.1 生产代码

| 文件 | 说明 |
|---|---|
| `auth/session/RefreshTokenCipher.java` | AES-256-GCM 加解密；AAD 五元组；未知 KID/校验失败 fail-closed |
| `auth/session/RotationKeyHeader.java` | `X-Rotation-Id` 四态清洗（malformed 只记布尔 WARN） |
| `auth/session/RefreshFamily.java` | family 行领域记录 |
| `auth/session/RotationJournalEntry.java` | journal 行（密文、KID、过期时间） |
| `auth/session/NewRotationJournalEntry.java` | 待写入 journal 参数 |
| `auth/session/RotationJournalConflictException.java` | 唯一键冲突内部信号（只带两个 hash） |
| `auth/session/SessionRepository.java` | 新增 family / journal / tokenVersion / 清理原语 |
| `auth/session/JdbcSessionRepository.java` | 对应 SQL（含 `FOR SHARE` 回放读、`revoked_at+10s`） |
| `auth/session/SessionService.java` | 登录签 rotationKey；轮换幂等分支；journal 写入；冲突信号；机会式清理 |
| `auth/login/AuthService.java` | 登录结果带 rotationKey；冲突后新事务回放；错误映射 |
| `auth/login/LoginResult.java` | 加性 `rotationKey`（toString 脱敏） |
| `auth/web/TokenResponse.java` | 加性 `rotationKey`（非 null 才序列化） |
| `auth/web/AuthController.java` | 登录响应携带 rotationKey；轮换读取 `X-Rotation-Id` |
| `auth/config/AuthProperties.java` | `app.auth.rotation.active-kid` / `keys` |
| `auth/config/AuthConfiguration.java` | 条件装配 `RefreshTokenCipher`；注入 SessionService |
| `db/migration/V20__create_refresh_idempotency.sql` | V20（上一阶段 R3d 交付，本阶段实际执行验证） |

### 2.2 测试

| 测试 | 内容 |
|---|---|
| `RefreshTokenCipherTest`（5） | 往返、篡改、AAD 搬移、未知 KID、配置校验 |
| `SessionServiceIdempotencyTest`（7） | 登录签发 key、同 key 回放、不同 key 409、非法头、10s 边界、历史 family、无密钥表 fail-closed |
| `AuthEndpointTest`（新增 4） | 登录含 rotationKey、同 key 回放同一 cookie、不同 key 409、非法头忽略 |
| `InMemorySessionRepository` | family/journal/清理替身，支持上述用例 |
| `E7CMigrationStaticCheckTest` | 迁移上界 19 → 20 |

---

## 3. 关键实现语义

### 3.1 登录

```text
① refreshToken = 32B CSPRNG
② familyId = 新 UUID
③ rotationKey = 32B CSPRNG（启用加密时）；库内只存 SHA-256
④ INSERT refresh_families（同事务、先于 session）
⑤ INSERT user_sessions(version=0)
⑥ 响应体返回 rotationKey（仅当启用 rotation 密钥）
```

无 rotation 密钥时：`rotation_key_hash = NULL`，登录照常成功，幂等能力关闭。

### 3.2 轮换与四态请求头

| 请求头 | 行为 |
|---|---|
| absent | 完全按既有 40901 / 40104 / 40103 |
| malformed（非 43 位 base64url） | 忽略，等价 absent，WARN 仅记 `rotation_key_malformed=true` |
| mismatched | 不写 journal、不撤销 family，落回既有分类，INFO 记 `rotation_key_mismatch=true` |
| matched 且 journal 未过期 | 解密 journal，返回**同一后继 refresh token**，INFO 记 `rotation_replay_hit=true` |

- 幂等回放仅在 `revoke_reason='rotated'` 且 `dbNow <= expires_at` 时生效；`expires_at` 与既有 10 秒窗口严格同值。
- journal 只在“头合法且与 family key hash 匹配”时写入；历史 family（hash NULL）不写。
- 唯一键冲突：捕获后抛内部信号 → 当前事务回滚 → `AuthService` 在新事务中重读 journal 回放；仍失败则 500。

### 3.3 加密与时间

- 算法：AES-256-GCM，12B 随机 IV，16B tag 附在密文尾部。
- AAD：`userId|familyId|oldTokenHash|rotationKeyHash|keyVersion`（防跨记录搬移）。
- 时间：`created_at=NOW(3)`，`expires_at=revoked_at+10s`（`revoked_at` 即消费旧令牌的时间）。
- 清理：每次正常轮换事务内 `DELETE … WHERE expires_at < NOW(3) LIMIT 200`（走 `idx_rotation_expires`）。

### 3.4 配置

```text
APP_AUTH_ROTATION_ACTIVE_KID=k1
APP_AUTH_ROTATION_KEYS=k1:<base64 32B>,k2:<base64 32B>
```

- 缺 `active-kid` → 不创建 cipher，rotation 能力关闭；
- 配置存在但非法（base64/长度/kid 重复/activeKid 不在表）→ 启动失败（fail-closed）；
- 密钥不写入数据库、仓库或日志。

---

## 4. 验证证据

### 4.1 单元与接口

| 测试集 | 结果 |
|---|---|
| 后端全量 `mvn test` | `Tests run: 1311, Failures: 0, Errors: 0, Skipped: 93` → **BUILD SUCCESS** |
| `RefreshTokenCipherTest` | 5/5 |
| `SessionServiceIdempotencyTest` | 7/7 |
| `AuthEndpointTest` | 27 例，0 失败（含新增 4 例） |
| 前端 `npm run typecheck` / `build` | exit 0 |
| `auth-copy` / `check-routes` / `session-refresh` | 10/10、8/8、10/10 |

### 4.2 真实 MySQL 端到端（V5/V6/V8）

环境：MySQL 8.4.13（3308，UTC），草稿库 `jobpilot_r3e`，Flyway 实际执行 **V1–V20**；
两个 Spring Boot 实例 18091/18092（相同 JWT/rotation 密钥，实例 2 `spring.flyway.enabled=false`）。

| 用例 | 断言 | 实测 |
|---|---|---|
| V5 同 token + 同 key 并发两实例 | 两响应 200、code=0、无 40901；`Set-Cookie` 逐字节相同；journal=1；后继 session=1；两 access token 均可 `GET /users/me` 200 | **全部 PASS** |
| V6 同 token + 不同 key | 一个 200；另一 409 40901；family 未撤销；后继 token 仍可 200 | **PASS** |
| V8 未知 KID | 500 50001；无 Set-Cookie；无令牌泄漏 | **PASS** |

V5 数据库断言原文：
- `refresh_rotation_journal` 按 `(old_token_hash, rotation_key_hash)` 命中 **1** 行；
- 该 family 的 `token_version=1` 行 **1** 条。

### 4.3 清理与隔离

| 项 | 结果 |
|---|---|
| 草稿库 `jobpilot_r3e` | 验证后 DROP（`information_schema` 计数 0） |
| 18091 / 18092 | 进程已停止，端口已释放 |
| `jobpilot_test` | 未改动：198 用户 / 45 会话 / 18 表 / 无 `refresh_families` |
| 临时脚本与日志 | 已删除 |

---

## 5. 已知限制与未完成项

| # | 项 | 说明 |
|---|---|---|
| 1 | 前端未接入 | 登录虽返回 `rotationKey`，但前端尚未写入 localStorage、尚未发送 `X-Rotation-Id`；在接入前线上仍按既有 409 退避逻辑运行，幂等严格保证不生效。 |
| 2 | compose 未注入密钥 | `docker-compose.yml` 目前也未传 JWT keys；生产需补 `APP_AUTH_JWT_*` 与 `APP_AUTH_ROTATION_*`。 |
| 3 | 超 10s 语义不变 | 迟到重放仍触发 reuse 并撤销 family（设计明确不放宽）。 |
| 4 | 零流量残留 | 无调度器；零流量时过期密文会残留，运维可按需执行 `DELETE … WHERE expires_at < NOW(3) - INTERVAL 1 DAY`。 |
| 5 | V20 生产窗口 | R3c 在 45 行基线上实测 ALTER 约 0.3s；生产需按真实数据量重测锁表时间。 |
| 6 | 密钥管理 | env 注入与 JWT 同模式；旧 KID 至少保留 10s + 一个清理周期（建议 24h）。 |

---

## 6. Git 与工作区

| 项 | 值 |
|---|---|
| 新增生产文件 | 6 个（含 cipher / header / records / exception） |
| 修改生产文件 | 9 个 |
| 新增测试文件 | 2 个 |
| 修改测试文件 | 4 个 |
| V20 迁移 | `V20__create_refresh_idempotency.sql` |
| 本报告 | `docs/reports/E.22-A-R3e-backend-idempotency.md`（+ `.sha256`） |

---

## 7. 下一步

1. **前端接入（R3f）**：登录保存 rotationKey 到 `localStorage`，轮换发送 `X-Rotation-Id`；登出/40103/40104 清理；随后重跑 `q4-unload-race`（期望 exit 3 → 0）。
2. **部署注入**：compose/生产环境补齐 JWT 与 rotation 环境变量。
3. **可选增强**：把 journal 新增方法补进 JDBC 仓储测试；补双实例故障注入（提交后响应丢失）。

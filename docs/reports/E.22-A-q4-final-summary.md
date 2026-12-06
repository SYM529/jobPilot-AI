# E.22-A Q-4 最终闭环总结报告

> 日期：2026-12-06
> 范围：refresh token 并发轮换缺陷（Q-4）从定位、设计、真库验证、V20、后端、前端到部署的完整闭环
> 关联报告：`E.22-A-refresh-token-concurrency-fix.md`、`E.22-A-R1-refresh-unload-race.md`、
> `E.22-A-R2-design-review.md`、`E.22-A-R2-C1-review.md`、`E.22-A-R3b-design-review.md`、
> `E.22-A-R3b-D1-review.md`、`E.22-A-R3c-preflight.md`、`E.22-A-R3c-verification.md`、
> `E.22-A-R3e-backend-idempotency.md`、`E.22-A-R3f-q4-closure.md`

---

## 1. 结论摘要

**Q-4 已闭环。** 从“页面卸载导致 keepalive 轮换响应丢失、下一文档用旧 cookie 再轮换 → 40901 → 踢回登录页”，
演进为“客户端携带同一 `X-Rotation-Id`，服务端在 10 秒窗口内回放同一后继 refresh token”。

| 维度 | 最终状态 |
|---|---|
| 客户端竞态 | 结构性消除：旧 cookie + 同 key → 200，不再 40901 |
| 服务端幂等 | `(old_token_hash, rotation_key_hash)` 唯一 + 同事务 journal + 10s 回放 |
| 数据迁移 | V20 已落地并在开发库执行到 v20 |
| 双实例并发 | V5 两实例 200、同一 Set-Cookie、journal=1、successor=1 |
| 反向用例 | V6 不同 key → 409 且不撤销 family；V8 未知 KID → 500 fail-closed |
| 最终回归 | 后端 1311 例、AI 153 例、前端 36 项静态断言、Chrome 8 项全部通过 |

---

## 2. 问题与根因（Q-4）

**失败链路**：

```text
文档 A 发起 refresh（keepalive）
→ A 被卸载；服务端已消费旧 token 并生成新 token
→ 响应 Set-Cookie 未能落到浏览器（或无 keepalive 时请求被取消）
→ 文档 B 拿着旧 cookie 再轮换
→ 服务端判定“10s 内重复使用 rotated 令牌” → 40901
→ 前端串行重试仍是 40901 → 踢回登录页
```

**根因层次**：

1. **客户端**：轮换请求随文档卸载被取消 / 响应丢失（E.22-A 用 `keepalive` + 单飞协调器缓解）；
2. **时序**：Web Lock 生命周期绑定文档，锁先于“响应落地”释放，B 可在 A 响应前拿锁（R1 复现）；
3. **结构性**：纯前端无法同时满足“不得提前用旧 Cookie”与“不得永久阻塞”（R2 结论）；
4. **正解**：服务端幂等键，让“同一逻辑轮换”可被安全重放（R3b/R3c/R3e）。

---

## 3. 最终方案

### 3.1 分层结构

| 层 | 机制 |
|---|---|
| L1 客户端 | `keepalive` 轮换 + 单文档单飞 + `navigator.locks` 跨标签页互斥 + 40901 仅重试一次 |
| L2 标识 | 登录签发 `rotationKey`（32B CSPRNG → 43 字符 base64url），库内只存 SHA-256 |
| L3 服务端 | V20 `refresh_families` + `refresh_rotation_journal`；10s 内按 `(old_hash, key_hash)` 回放同一后继 |
| L4 多实例 | 全部依赖 MySQL 行锁 / 唯一键 / 当前读，无 JVM 内存或 Redis 状态 |

### 3.2 关键语义

- **登录**：同事务先写 `refresh_families`（含 key hash），再写 session；明文 key 只进响应体。
- **轮换**：`X-Rotation-Id` 四态处理：
  - absent → 既有 409/401；
  - malformed → 忽略 + WARN（不记值）；
  - mismatched → 不回放、不撤销 family，落回既有分类；
  - matched → 10s 内命中 journal，返回**同一后继 refresh token**。
- **加密**：AES-256-GCM，12B IV，AAD = `userId|familyId|oldTokenHash|rotationKeyHash|keyVersion`。
- **时间**：`expires_at = revoked_at + 10s`，端点取 `<=`，与 ADR-002 既有窗口严格一致。
- **失败**：未知 KID / 密文校验失败 → **500 fail-closed**，绝不降级为 401/409，绝不返回令牌。
- **清理**：每次成功轮换机会式 `DELETE … WHERE expires_at < NOW(3) LIMIT 200`，无调度器。

### 3.3 V20 迁移

| 步骤 | 内容 |
|---|---|
| ① | 建 `refresh_families`（`rotation_key_hash` 可空） |
| ② | 从 `user_sessions` 全量回填（含历史全撤销 family，只增不改） |
| ③ | 回填后添加 `fk_session_family` |
| ④ | 建 `refresh_rotation_journal`（幂等唯一键 + 过期索引 + 三种 FK） |

---

## 4. 阶段演进

| 阶段 | 结论 |
|---|---|
| E.22-A | 定位客户端卸载丢 cookie；加 `keepalive` + 协调器 |
| R1 | 真 Chrome 3/3 复现“锁先释放、响应后落地”竞态（exit 3） |
| R2 / R2-C1 | 证明纯前端无法严格修复；提出服务端幂等 + `rotationKey` |
| R3b / D1 | 完成服务端幂等、V20 两表、family 关联与安全设计（D1/D2 批准） |
| R3c | 真库验证 V1/V2/V3/V4/V7：当前读、回填、FK、ALTER 锁、清理并发全部 PASS |
| R3d | 编写 `V20__create_refresh_idempotency.sql` |
| R3e | 后端实现；V5/V6/V8 真库通过 |
| R3f | 前端接入 rotationKey；`q4-unload-race` exit 3 → 0 |
| 部署 | compose 注入 JWT/rotation 密钥；开发库 migrates V19+V20；真实链路验收 PASS |

---

## 5. 验证证据

### 5.1 服务端设计假设（R3c，草稿库）

| 项 | 结果 |
|---|---|
| V1 `FOR SHARE` 当前读 | PASS（普通 SELECT 0，`FOR SHARE` 读到已提交行） |
| V2 FK 兼容 | PASS（删父 family 1451；非法 `rotated_from_id` 1452；20 并发 20/20） |
| V3 回填 | PASS（35 family；孤儿 0；key 非空 0；校验和前后一致） |
| V4 ALTER 锁 | PASS（45 行基线 ALTER 322ms；并发写最大延迟 325ms） |
| V7 清理 vs 回放 | PASS（DELETE 阻塞 2005ms；释放后仅删 1 条；回放不可见） |

### 5.2 服务端真实链路（R3e，双实例）

| 用例 | 结果 |
|---|---|
| V5 同 token + 同 key | 两 200、同一 Set-Cookie、journal=1、successor=1、两 access token 均 `/users/me` 200 |
| V6 同 token + 不同 key | 409 40901，family 未撤销，后继 token 仍 200 |
| V8 未知 KID | 500 50001，无 Set-Cookie、无令牌泄漏 |

### 5.3 前端竞态（R3f，真实 Chrome）

```text
B.lock=4  A.resp=10  B.cookie=old  B.result=200/0  race=true  409=false  replay=true  cookie=new1
```

- 3/3 轮：B 在 A 响应前拿锁、仍携带旧 cookie，但同一 `X-Rotation-Id` 命中幂等 → 200 + 同一后继。
- `q4-unload-race` 判定 5/5 PASS，退出码 **0**。

### 5.4 部署验收

| 项 | 结果 |
|---|---|
| Flyway | 开发库 `jobpilot` V18 → **v20**（V19+V20），两新表存在 |
| 登录 | 201，rotationKey 43 字符 |
| Cookie | HttpOnly；本地 http 下 `Secure=false` |
| 轮换 / 回放 | 200；同 key 重放 200 且 Set-Cookie 完全相同 |
| 不同 key | 409；后继 token 仍可 200 |

### 5.5 最终全量回归

| 测试 | 结果 |
|---|---|
| 后端 `mvn test` | **1311 例，0 失败、0 错误、93 跳过** |
| AI 服务 | **153/153** |
| 前端 typecheck / build | exit 0 / exit 0 |
| 前端静态断言 | **36/36** |
| `q4-browser-behavior` | **3/3** |
| `q4-unload-race` | **5/5 PASS，exit 0** |
| 工作区 | 干净（0 变更） |

### 5.6 后续独立变更回归（2026-12-06 补记）

Q-4 闭环后合入的**材料核验（Verifier）**为独立特性，不改动 refresh token 任何路径。
合入后（commit `ba78204`）重新执行后端全量：

| 测试 | 结果 |
|---|---|
| 后端 `mvn test` | **1325 例，0 失败、0 错误、93 跳过**（含新增 Verifier 14 例） |
| Q-4 相关路径 | 未改动：`SessionService`、`JdbcSessionRepository`、`RefreshTokenCipher`、V20、`web/src/api/*` |

因此 Q-4 的闭环结论与既有证据不受影响。

---

## 6. 不变量与安全边界

- family 语义、单次消费、10 秒窗口、API 路径、响应信封、Cookie 四属性均未改变。
- 超 10s 的迟到重放仍为 **40104 + 撤销 family**，不因幂等放宽。
- rotationKey 不是凭据：不参与认证，不进入 Authorization/URL/日志；泄漏不能替代 refresh token。
- 密钥只经环境变量注入；不入库、不入仓、不入日志；备份只含密文。
- 不同 key 不撤销 family，避免把“多账号/坏 localStorage”升级为安全事故。
- 未知 KID、密文篡改、AAD 不匹配一律 500 fail-closed。

---

## 7. 已知限制与运维事项

| # | 项 | 说明 |
|---|---|---|
| 1 | 10s 固有边界 | A 响应在 10.1s 落地、B 在 10.05s 到达时仍会触发 reuse；属既有语义，本设计不放宽。 |
| 2 | 多账号单键 | localStorage 单键，后登录覆盖前者；另一标签页退化为无幂等（不报错、不锁死）。 |
| 3 | localStorage 禁用 | try/catch → 不带头 → 既有 409 退避；不伪造成功。 |
| 4 | 零流量残留 | 无调度器；建议运维按需 `DELETE … WHERE expires_at < NOW(3) - INTERVAL 1 DAY`。 |
| 5 | V20 生产窗口 | R3c 在 45 行基线 ALTER 约 0.3s；生产需按真实数据量重测锁表时间。 |
| 6 | 密钥轮换 | 旧 KID 至少保留 10s + 一个清理周期（建议 24h）；删除前确认无未过期旧 KID 行。 |
| 7 | 部署 Cookie | compose 默认 `Secure=true`；本地 http 必须在 `.env` 显式 `APP_AUTH_COOKIE_SECURE=false`。 |

---

## 8. 提交与交付物

| Commit | 内容 |
|---|---|
| `c718617` | 统一 JDBC 集成测试跳过策略 |
| `f021236` | R3c 真库验证报告 |
| `f811e3e` | 服务端幂等 + rotationKey 实现 |
| `2525444` | R3e 后端实现报告 |
| `aba94f8` | 前端 rotationKey 接入 + Q4 脚本幂等模拟 |
| `1e9739d` | R3f Q-4 闭环报告 |
| `e3d6b67` | compose 注入认证与 rotation 密钥 |
| `ba78204` | 后续独立特性（非 Q-4 范围）：材料核验三态只读端点 |

核心文件：
- `server/src/main/resources/db/migration/V20__create_refresh_idempotency.sql`
- `server/src/main/java/com/jobpilot/auth/session/RefreshTokenCipher.java`
- `server/src/main/java/com/jobpilot/auth/session/SessionService.java`
- `server/src/main/java/com/jobpilot/auth/session/JdbcSessionRepository.java`
- `web/src/api/rotationKey.ts`
- `web/src/api/auth.ts`
- `web/scripts/q4-unload-race.test.mjs`
- `docker-compose.yml`、`.env.example`

---

## 9. 结论

Q-4 从“时序性缓解”升级为“结构性保证”：

1. 客户端负责**稳定携带同一个 key**；
2. 服务端负责**把同一逻辑轮换识别为幂等并回放同一后继**；
3. 数据库唯一键与行锁提供**跨实例**保证；
4. 全链路在真库、双实例、真实 Chrome 与真实部署栈上均有可复现证据。

**状态：CLOSED。** 后续仅需按运维事项关注 10s 边界、密钥轮换与零流量清理。

**补记（2026-12-06）**：其后合入的材料核验（Verifier，`ba78204`）为独立特性，未改动 Q-4 涉及的认证链路；Q-4 状态仍为 **CLOSED**。

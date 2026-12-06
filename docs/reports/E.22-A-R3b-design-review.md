# E.22-A-R3b 设计审查报告（服务端幂等 + V20）

## 1. 最终状态：**PASS（设计完成，具备实施条件，待三项批准）**

交付：`docs/design/E.22-A-R3b-server-idempotency-v20.md`（10 节，含 V20 候选 DDL、事务时序、加密方案、测试矩阵）。
**未创建 V20 文件、未改任何代码、未连库、未启 Docker。**

核心机制一句话：**`(old_token_hash, rotation_key_hash)` 唯一 + 同事务写入 + 10s 内命中则解密回放同一后继令牌**；
并发靠 `SELECT … FOR UPDATE` 串行化，跨实例完全由 MySQL 协调，**无 JVM 状态、无 Redis**。

---

## 2. 设计决定（已定，非疑问）

| # | 决定 | 依据 |
|---|---|---|
| D1 | rotationKey = `SecureRandom` 32B → base64url 43 字符；库内只存 SHA-256 hex | 与 `refresh_token_hash` 同惯例；明文不落库 |
| D2 | key 绑定 **family**（新表 `refresh_families`，1 family 1 行） | 业务决策 #2/#3（family 内稳定） |
| D3 | 幂等流水独立表 `refresh_rotation_journal`，唯一键 `(old_token_hash, rotation_key_hash)` | 二元组唯一，单列/单表扩列都表达不了 |
| D4 | **不设 pending 状态** | 记录与消费+后继插入同事务提交，未提交不可见；加状态位只会引入"pending 被误读" |
| D5 | 幂等查询用**当前读**（`FOR SHARE`），不用快照读 | RR 隔离下快照可能早于对方提交，必须当前读 |
| D6 | 幂等窗口 `expires_at = created_at + 10s`，**不加缓冲** | 与 `CONCURRENT_WINDOW` 同值，不新增安全让步 |
| D7 | AES-256-GCM，12B 随机 IV/条，AAD = `user_id‖family_id‖old_token_hash‖rotation_key_hash‖key_version` | 防跨记录搬移；不含 id（插入前未知） |
| D8 | 密文与密钥分离：密钥来自 env map（与 JWT keys 同注入方式） | 备份不含密钥；不引入 KMS 也能达标 |
| D9 | 密文校验失败 → **500 fail closed** | 绝不降级成 409/401，绝不返回猜测 |
| D10 | 头格式非法 → **忽略该头**（按缺头处理）+ WARN | 若返 40001，坏 localStorage 会把用户永久锁死 |
| D11 | 头与 family 不匹配 → 退回既有分类，**不撤销 family** | 多账号/旧标签页是正常用户行为，不能升级为安全事件 |
| D12 | 清理为**机会式**（rotate 事务内 `DELETE … LIMIT 200`） | 全仓无调度器（E.20-L 已核验），不新增调度基础设施 |

---

## 3. 已有代码证据（只读核验，非历史报告转述）

| 事实 | 位置 |
|---|---|
| 登录响应仅 `accessToken/tokenType/expiresIn` | `auth/web/TokenResponse.java` + `AuthController#login` L86-99 |
| 刷新端点校验 `X-Requested-With`，无请求体 | `AuthController#rotate` L101-118 |
| 轮换事务与六分类 | `SessionService#rotate` **L54-111**；`classifyRevoked` **L173-186**；`CONCURRENT_WINDOW=10s` **L32** |
| 40901 映射 | `AuthService#refresh` L152 → `ApiErrorCode.CONCURRENT_REFRESH` |
| 行锁 | `JdbcSessionRepository#lockByTokenHash` **L58-66**（`FOR UPDATE`） |
| 原子消费 | `#consumeByTokenHash` **L69-80**（四条件） |
| 后继插入 | `#insertRotation` **L83-97**（`LEAST(NOW+30d, family_expires_at)`） |
| `user_sessions` 结构 | `V2__create_user_sessions.sql`：`family_id CHAR(36)`、`uk_session_hash`、`uk_session_version`、自引用 FK |
| 无 family 表 / 无 rotation 列 | 同上（V2 由 ADR-002 冻结，不得改） |
| 无调度器 | 全仓 grep 无 `@Scheduled`/`@EnableScheduling` |
| 生产日志级别 | `application.yml` 仅 `root: INFO`，无 SQL 参数日志 |

---

## 4. 尚未验证的假设（设计推断，实施前需实测）

| # | 假设 | 验证方式 |
|---|---|---|
| A1 | `FOR SHARE` 在第二个事务中能读到第一个事务刚提交的 journal 行 | JDBC 集成测试（两连接） |
| A2 | journal 插入的 FK 共享锁不会与行锁形成反向顺序导致死锁 | 多实例并发测试 + `SHOW ENGINE INNODB STATUS` |
| A3 | 内存中明文仅在 10s 窗口内存在，未泄漏到日志 | 关闭 DEBUG 后跑一遍，grep 日志无明文 |
| A4 | 机会式清理在高压下不会与读路径竞争 | 并发测试（DELETE 与 SELECT 同时） |
| A5 | Chromium 复制标签页的 localStorage 共享行为 | 真实浏览器补充测试 |

---

## 5. 需要用户进一步批准的事项

1. **V20 迁移**（`refresh_families` + `refresh_rotation_journal` 两张表）；
2. **密钥注入方式**：env map（`APP_AUTH_ROTATION_KEYS`），与现有 JWT keys 同模式，是否接受（或必须 KMS）；
3. **确认保持**"超 10s 重放 → 40104 且撤销 family"的既有语义（本设计**不放宽**）；
4. journal 的**保留策略**（零流量时的最长残留，是否接受"另附运维 SQL、不做定时任务"）。

---

## 6. 与前置结论的衔接

- R1 复现的 S2（A 卸载 + B 新标签页、旧 Cookie）→ 本设计用 **key 匹配 + journal 回放** 覆盖：B 拿到的 refresh token **与 A 完全相同**，只签发新的 access token；**不产生第二个后继**、**不返回 40901**。
- C1 指出的"sessionStorage 覆盖不了 S2"→ 本设计改用 **localStorage 共享 + 服务端签发**，S1/S2 同时覆盖，且无客户端生成竞争。
- L1（前端 keepalive/单飞/退避）仍然保留，作为"无 key、旧客户端、localStorage 被禁"时的降级路径。

---

## 7. 变更与工作区

| 项 | 值 |
|---|---|
| 分支 / 提交 | `HEAD`，0 commit；`git status` **11 项**未跟踪（与阶段开始一致） |
| 新增 | `docs/design/E.22-A-R3b-server-idempotency-v20.md`、`docs/reports/E.22-A-R3b-design-review.md`（+ `.sha256`） |
| 生产代码 | **零改动**：`sessionRefresh.ts` `1fd5cc22…`、`auth.ts` `7df2e309…`、`http.ts` `89dd034e…`；`server/src` 未写入 |
| 数据库 | 未创建 V20、未执行任何 SQL、未连 MySQL、未启 Docker |
| 既有报告 | E.22-A / R1 / R2 / C1 均未覆盖或删除 |
| ADR / `.env.test` / 依赖 | 未触碰 |
| commit / push | 未执行 |

---

## 8. 结论

设计**满足**业务决策 1–10：rotationKey 服务端签发并绑定 family、跨实例由 MySQL 持久化协调、同 token 同 key 幂等回放、不同 key 保持 40901、不同 token 不共享结果、无新基础设施；
安全上以 AES-256-GCM + AAD + 10s TTL + fail-closed + 日志脱敏覆盖明文暂存风险。

**具备进入实施阶段的条件**，但须先获得 §5 的四项批准。**本阶段停止**，不创建 V20、不改代码、不 commit。

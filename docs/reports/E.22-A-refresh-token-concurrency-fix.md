# E.22-A：Q-4 Refresh Token 并发轮换问题修复

## 1. 最终状态：**PASS**

Q-4 的根因定位在**客户端**：轮换请求随文档卸载被取消 → 服务端已消费旧 token 但新 cookie 丢失 → 下一文档拿旧 cookie 再轮换 → 40901 → 盲目重试仍 40901 → 踢回登录页。
修复三处：① 轮换改用 `fetch(keepalive:true)`（消除"消费了但 cookie 丢了"的窗口）；② 单文档单飞；③ 跨标签页 `navigator.locks` 互斥。
**后端零改动**（轮换原子性与 10 秒并发窗口语义本就正确），仅补跑既有 111 例认证测试证明无回归。
前端 5 条命令全部 exit 0；新增 10 例协调器测试 + 3 例真浏览器行为测试全部 PASS。

---

## 2. Q-4 根因与代码证据

### 2.1 完整的失败链（每条都有代码落点）

| # | 环节 | 证据 |
|---|---|---|
| ① | 每次页面加载都会轮换一次 | `router/index.ts` `beforeEach` → `auth.restoreSession()` → `api/auth.ts` `refreshSession()`；内存 access token 不持久化，刷新即丢 |
| ② | 旧 `refreshSession()` **没有去重** | 原实现是 `for (attempt<2)` 循环里直接 `rotateOnce()`；没有在途 Promise，N 个调用方 = N 次 POST |
| ③ | 401 拦截器会对**每个并发 401** 各调一次 | `http.ts` 响应拦截器：`apiError.code === 40101 → authIntegration.refreshSession()` |
| ④ | 服务端一次性消费，只有第一个能赢 | `JdbcSessionRepository.consumeByTokenHash`：`UPDATE … WHERE refresh_token_hash=? AND revoked_at IS NULL AND expires_at>NOW(3) …` |
| ⑤ | 其余请求命中 `revoke_reason='rotated'` | `SessionService.classifyRevoked`：`rotated` 且 `db_now-revoked_at ≤ 10s` → `rotationOutcome.concurrent()` → **40901，family 不撤销**（正确语义） |
| ⑥ | **关键缺陷**：文档卸载使轮换请求被取消 | 无 `keepalive` 的 fetch/XHR 在导航时中止；服务端可能已提交轮换，而响应里的 `Set-Cookie` 永远不会落到浏览器 |
| ⑦ | 于是下一文档只剩旧 cookie → 40901 → 重试一次仍是 40901 → `refreshSession()` 返回 false → 守卫跳 `/login` | 原 `refreshSession` 的 `maxAttempts=2` |

### 2.2 决定性实验（真 Chrome，新增测试 `A1/A2` 固化）

同一时序（发起轮换后**立刻**跳转，等价 goto 后紧接 reload）：

| 条件 | 服务端收到请求 | 浏览器最终 cookie |
|---|---|---|
| `keepalive:false` | 1 次 | **无**（`[]`）→ 旧 token 已被消费而新 cookie 丢失 |
| `keepalive:true` | 1 次 | `jp_refresh=NEW`（HttpOnly）→ 正常落地 |

结论：第 ⑥ 步是真实存在的窗口，不是"概率问题"；`keepalive` 能把它彻底关掉。

---

## 3. 修复前后的调用流程

**修复前**

```
[文档A] guard → refreshSession() ──POST /rotations(旧cookie)──▶ 200 + Set-Cookie(新)
                                        ✗ 文档A卸载，响应被丢弃 → cookie 未更新
[文档B] guard → refreshSession() ──POST /rotations(旧cookie)──▶ 40901（10s 窗口内）
                 └─ 立即重试（同一旧 cookie）───────────────▶ 40901
                 └─ return false → 跳 /login   ← 用户被踢出
```

**修复后**

```
[文档A] guard → coordinator.refresh()
                 ├ 单文档单飞：并发的第 2、3 次调用复用同一 Promise
                 ├ navigator.locks('jobpilot:auth:rotate', exclusive)   ← 跨标签页互斥
                 └ fetch keepalive → 即使 A 立刻卸载，请求与 Set-Cookie 仍完成 ✅
[文档B] guard → coordinator.refresh()
                 ├ 等到锁（A 已释放/文档已销毁）
                 └ 用「A 已换好的新 cookie」轮换 → 200 ✅
40901（真并发）：锁内串行重试 1 次即止；仍失败 → false（不无限重试）
```

---

## 4. 采用的修复机制与适用范围

| 机制 | 解决的问题 | 边界 |
|---|---|---|
| `fetch(keepalive:true)` | 文档卸载导致轮换响应丢失、cookie 不落地 | 仅用于 `/auth/sessions/rotations` 一个调用；请求语义（URL/CSRF 头/信封校验/错误映射）不变 |
| 单文档单飞（在途 Promise 复用） | 守卫 + 401 拦截器并发触发的重复轮换 | 模块级 `inFlight`，落定即清空 |
| `navigator.locks` 独占锁（`jobpilot:auth:rotate`） | **跨标签页/跨文档**竞争 | 同源共享、文档销毁自动释放；不支持时退化为单文档单飞（不阻断恢复） |
| 40901 锁内重试 1 次 | 契约 §3 的串行重试保留 | 不增加次数、不延迟、不吞错 |

**没有做的事**（明确边界）：不改 refresh token 生命周期/family 语义/10 秒窗口；不改 API 路径、请求头、响应体；不引入 Redis/MQ；不把 40901 当 401；不共享 access token 给其他标签页（连 BroadcastChannel 都没用，避免扩大令牌暴露面）。

---

## 5. 修改清单

| 文件 | 类型 | 说明 |
|---|---|---|
| `web/src/api/sessionRefresh.ts` | **新增**（约 150 行） | 协调器：单飞 + 锁 + 40901 单次重试；纯逻辑、全依赖注入，可在 Node 直接测 |
| `web/src/api/auth.ts` | 修改 | `rotateOnce` 改 `fetch(keepalive)`；`refreshSession` 委托协调器 |
| `web/src/api/http.ts` | 修改（1 词） | `createRequestId` 加 `export`（供轮换请求复用同一套请求 ID 生成） |
| `web/scripts/session-refresh.test.mjs` | **新增**（10 例） | 协调器并发行为（Node 直跑 TS 源码） |
| `web/scripts/q4-browser-behavior.test.mjs` | **新增**（3 例） | 真 Chrome：keepalive 落地 + 跨标签页锁互斥 |
| `web/scripts/auth-copy.test.mjs` | 修改（1 条断言） | 端点守护从「axios `url:` 写法」改为「路径字面量」——因为轮换改了传输方式，路径未变 |

**后端**：`server/src` **零改动**（`git`/mtime 双证，见 §9）。

---

## 6. 关键并发测试结果

**`node --experimental-strip-types scripts/session-refresh.test.mjs`（10/10 PASS）**

| # | 场景 | 结果 |
|---|---|---|
| 1 | 同一文档两个并发恢复 → 只发 1 次轮换 | PASS |
| 2 | 并发期间第三个调用复用在途 Promise（`isRefreshing()=true`） | PASS |
| 3 | 结束后在途状态清空，下次恢复重新发起 | PASS |
| 4 | 40901 串行重试一次即成功（rotate 调用 2 次） | PASS |
| 5 | 连续 40901 → 只重试一次后失败（**不是无限重试**） | PASS |
| 6 | 非并发错误（503）→ 不重试 | PASS |
| 7 | 两个上下文共享同一把锁 → 轮换严格串行（`maxConcurrent=1`，各轮换 1 次） | PASS |
| 8 | 无锁能力 → 单文档单飞仍生效 | PASS |
| 9 | 锁在整段（含 40901 重试）只获取/释放一次 | PASS |
| 10 | `onToken` 仅成功时调用且携带新令牌 | PASS |

**`node scripts/q4-browser-behavior.test.mjs`（3/3 PASS，真 Chrome headless）**

| # | 场景 | 结果 |
|---|---|---|
| A1 | `keepalive=false` + 立刻跳转 → 新 cookie **丢失**（复现 Q-4 机理） | PASS |
| A2 | `keepalive=true` + 立刻跳转 → 新 cookie **落地**（HttpOnly 保留） | PASS |
| B1 | 同一上下文两个标签页请求同名锁 → enter/exit 严格配对、无交错、两页均获锁 | PASS |

> 说明：A1/A2 直接验证"修复必要性"的浏览器事实；B1 验证锁原语**真正覆盖跨标签页**（不是单页 Promise 锁）；§6 表格 7 再用锁的假实现验证"协调器确实用了这把锁"。

---

## 7. 全部测试命令与退出码

| # | 命令 | 退出码 | 结果 |
|---|---|---|---|
| 1 | `npm run typecheck`（`web/`） | **0** | 无类型错误 |
| 2 | `npm run build`（`web/`） | **0** | `✓ built in 1.61s` |
| 3 | `node scripts/check-routes.test.mjs` | **0** | `total=8 pass=8` |
| 4 | `node scripts/auth-copy.test.mjs` | **0** | `total=10 pass=10`（改 1 条断言后） |
| 5 | `node --experimental-strip-types scripts/session-refresh.test.mjs` | **0** | `total=10 pass=10` |
| 6 | `node scripts/q4-browser-behavior.test.mjs` | **0** | `total=3 pass=3` |
| 7 | `./mvnw -Dtest='SessionServiceTest,RefreshTokensTest,AuthServiceTest,AuthEndpointTest,AuthConfigurationTest,JwtCodecTest,JwtAuthenticationFilterTest,JdbcSessionRepositoryTest' -DfailIfNoTests=false test` | **0** | `Tests run: 111, Failures: 0, Errors: 0, Skipped: 7` |

后端 7 个 skipped = `JdbcSessionRepositoryTest` 6 例（需真实 MySQL）+ `AuthEndpointTest` 1 例，**未计入 PASS**。

---

## 8. 备份与 SHA-256

**备份目录**：`backups/E22-A-20261205T1938Z/`

| 文件 | 修改前 | 修改后 |
|---|---|---|
| `web/src/api/auth.ts` | `79a7413e8374a65777aaac833844b212f58cedeb727e9b108d43afe369f2c97c` | `7df2e30995189cf2d0f0532c23ff8128845e904f64b59c7042493fc792aaf34d` |
| `web/src/api/http.ts` | `0b611bf143b62532c663b68769daf12e169814070c8bcd3d650d9fe27c91f562` | `89dd034e2efdd2e7d5a2d62015bac8af3f549f0762a121ce9ce6daabb1528d01` |
| `web/src/api/sessionRefresh.ts` | 不存在（新增） | `1fd5cc22d542ba2129db47f238eb25753ddf9ec1f8230c3b9966fb89ef014ec7` |
| `web/scripts/session-refresh.test.mjs` | 不存在（新增） | `e8a3be7f0fa4b094ae5898818cfa2e3d41edf264b8b1f6b6ad29ac71d0b21bf7` |
| `web/scripts/q4-browser-behavior.test.mjs` | 不存在（新增） | `27095114bb02209abc002f9f0c43493d776b0386c7030de3a8bd69e6203c4059` |
| `web/scripts/auth-copy.test.mjs` | `d68222fc9fced47316bcd2a8ce9964c4270b18c5231a166951d90c7e63ab4a01` | `1294287317c375f470c70b1a5e00daeee8dab1558e8f74b50079f39cc4bc64f9` |

### ⚠️ 流程偏差（如实披露）

`auth.ts` / `http.ts` 的**编辑先于备份**，因此这两份"修改前备份"是**事后重建**的：用本次 diff 的逆替换还原，并通过"逆向替换后正向再替换 == 当前文件逐字节相等"的自校验（脚本断言通过），换行符为纯 LF（已确认无 CRLF 混入）。
**影响**：`auth.ts`/`http.ts` 的"修改前哈希"是重建产物，不是编辑前实测值；其余 4 个文件的前值均为真实记录。可回滚性不受影响（重建文件即可还原）。

---

## 9. 完整 diff（生产代码）

```diff
--- web/src/api/http.ts
@@
 /** 生成请求 ID：优先用浏览器原生 UUID，缺失时退化为时间戳+随机串。 */
-function createRequestId(): string {
+export function createRequestId(): string {

--- web/src/api/auth.ts
@@
-import { request, requestEnvelope, configureAuthIntegration } from './http'
+import { API_BASE_URL, createRequestId, request, configureAuthIntegration } from './http'
 import { ApiError } from './errors'
+import { createRefreshCoordinator } from './sessionRefresh'
+import type { LockManagerLike } from './sessionRefresh'
@@
 async function rotateOnce(): Promise<TokenPayload> {
-  const envelope = await requestEnvelope<TokenPayload>({
-    method: 'post',
-    url: '/auth/sessions/rotations',
-    headers: CSRF_HEADERS
-  })
-  return envelope.data as TokenPayload
+  let response: Response
+  try {
+    response = await fetch(`${API_BASE_URL}/auth/sessions/rotations`, {
+      method: 'POST',
+      keepalive: true,
+      credentials: 'same-origin',
+      cache: 'no-store',
+      headers: { ...CSRF_HEADERS, 'X-Request-Id': createRequestId() }
+    })
+  } catch (cause) {
+    throw new ApiError({ kind: 'network', message: '无法连接后端服务', cause })
+  }
+  …（响应信封校验 + 错误映射为 ApiError，与原 requestEnvelope 语义一致）…
 }
-export async function refreshSession(): Promise<boolean> {
-  const maxAttempts = 2
-  for (…attempt…) { try { … } catch { … } }
-}
+const refreshCoordinator = createRefreshCoordinator({
+  rotate: rotateOnce,
+  isConcurrentConflict: (error) => error instanceof ApiError && error.code === 40901,
+  locks: typeof navigator !== 'undefined' && 'locks' in navigator
+    ? (navigator.locks as unknown as LockManagerLike) : null,
+  onToken: (token) => { accessToken = token }
+})
+
+export async function refreshSession(): Promise<boolean> {
+  return refreshCoordinator.refresh()
+}
```

（完整逐行 diff 可用 `diff -u backups/E22-A-20261205T1938Z/<file> web/src/api/<file>` 复现；新增文件 diff 即全文。）

---

## 10. 未执行 / 不计入 PASS

| 项 | 原因 |
|---|---|
| **NOT_RUN**：真实 MySQL 下的多连接并发轮换集成测试 | 本阶段明确未授权连接 MySQL / 启动 Docker；现有 `JdbcSessionRepositoryTest` 6 例因此 SKIPPED。服务端并发语义已由 `SessionServiceTest` 的 10 秒窗口用例覆盖（并发→40901 不撤销 family；超窗→reuse 撤销 family） |
| **NOT_RUN**：整仓 `./mvnw test` | 其中多个 `Jdbc*` 集成测试在无数据库时会 fail-closed 报错（`DB_PORT` 缺失即抛），运行它只会得到环境错误，不构成并发修复的验证；改用定向 111 例认证测试 |
| **NOT_RUN**：真实前后端端到端复跑（浏览器 + 真后端 18082） | 需要 MySQL/Docker，未授权 |

以上三项均**未标记 PASS**。

---

## 11. 边界确认

| 项 | 状态 |
|---|---|
| 数据库 / SQL / Flyway / V1–V19 | 未触碰（`server/src` 零写入，mtime 未变） |
| ADR | 未新增/修改 |
| `.env.test` | 未触碰（mtime 仍 `2026-12-03 18:23`） |
| API 契约 | 未变：`POST /api/v1/auth/sessions/rotations`、`X-Requested-With` 头、响应信封、错误码（含 40901）全部一致 |
| refresh token 生命周期 / family 语义 / 10 秒窗口 | 未变（`SessionService` 未改） |
| 安全检测 | 未削弱：reuse 判定、family 撤销、fail-closed 分支原样；未把 40901 当 401 |
| 无关业务与文案 | 未触碰：`LoginView.vue` `c4dba951…`、`RegisterView.vue` `c03a6deb…`（与 A2/A3 结束时一致） |
| `package.json` / lock / Vite 配置 | 未触碰（mtime `2026-11-23 21:52`）；未新增依赖（测试用 Node 内置 + 已装 playwright-cli） |
| Git | 0 commit / 11 项未跟踪，**未 commit、未 push** |
| 本轮写入文件 | 仅 §5 的 6 个（`sessionRefresh.ts`/`auth.ts`/`http.ts` + 3 个脚本）；`server/src` 与 `web/src/views` 无本轮写入 |

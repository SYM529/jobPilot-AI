# E.22-A-R1：Refresh Token 文档卸载竞态补充验证

## 1. 最终状态：**FAIL**（竞态已复现，生产代码未改，等待授权 R2）

**结论先行**：E.22-A 的跨文档保证是**时序性**的，不是**结构性**的。
`navigator.locks` 的锁随**文档销毁**释放，而 keepalive 轮换请求仍在服务端执行 —— 两者之间确实存在窗口。
真实 Chrome、3/3 轮复现：A 卸载后 **B 在 A 的响应落地之前就拿到锁**，并用**旧 cookie** 发起轮换，收到 **40901**；A 的新 cookie 在其后才落地。

| 问题 | 答案 |
|---|---|
| 1. A 卸载时 Web Lock 是否先于 keepalive 完成而释放？ | **是**（事件 #4 早于 #9） |
| 2. B 是否可能在 A 请求完成前拿到锁？ | **是**，3/3 轮 |
| 3. B 是否携带旧 cookie 发起轮换并收到 40901？ | **是**，3/3 轮 |
| 4. 当前实现是否真正保证跨文档轮换安全？ | **否**（仅在"后端响应快于 B 启动"时安全） |
| 5. 最小修复方案？ | 见 §12（跨文档租约，需 R2 授权） |

---

## 2. 现有 Web Lock 生命周期（代码证据）

`web/src/api/sessionRefresh.ts`：

```ts
// L105
return deps.locks.request(lockName, { mode: 'exclusive' }, rotateWithSingleRetry)

// L79-99 rotateWithSingleRetry：内部 await deps.rotate()，其中 rotate 是 keepalive fetch
```

- 锁的持有范围 = `rotateWithSingleRetry` 这个 **async 回调的执行**；
- 回调内 `await deps.rotate()` 即 `fetch(..., { keepalive: true })`（`auth.ts` L60-70）；
- **关键**：锁的释放条件由**浏览器**按"文档是否存活"决定，而不是"Promise 是否 settle"。文档销毁后 JS 上下文被丢弃，`await` 永远不会恢复，锁随之释放；但 keepalive 请求归网络栈所有，仍会完成（E.22-A 的 A2 测试已证明其 `Set-Cookie` 会落地）。
- 因此存在结构性窗口：**锁已释放 / 响应未落地**。

`inFlight`（L76、L113-127）是**单文档内**的去重，跨文档无效。

---

## 3. 实测：锁释放与 keepalive 响应的真实先后

场景 A 的一轮完整事件时间线（序号 = 服务端单调事件序号，同一时钟）：

```
#1 lock-acquired(A)                 ← A 拿到锁
#2 rotate-request(A)  cookie=old    ← A 发出 keepalive 轮换
#3 rotate-held(A)     pending       ← 服务端挂起响应（模拟慢后端）
#4 lock-acquired(B)                 ← ★ A 已卸载，B 拿到锁（A 的响应还没发）
#5 rotate-request(B)  cookie=old    ← ★ B 用旧 cookie 发起第二次轮换
#6 rotate-response(B) 409           ← ★ 40901
#7 rotate-result(B)   409/40901     ← B 的 refreshSession 失败 → 守卫会跳 /login
#8 lock-released(B)
#9 rotate-response(A) 200 old→new1  ← A 的新 cookie 最后才落地
```

即：**B 的锁获取与请求（#4、#5）严格早于 A 的响应（#9）**，这正是任务书 §5 判定为 FAIL 的形态。

---

## 4. 每轮结果（真实 Chrome headless，3 轮）

| 轮次 | B 拿锁序号 | A 响应序号 | B 携带 cookie | B 结果 | 竞态 |
|---|---|---|---|---|---|
| 1 | #4 | #9 | `old` | **409 / 40901** | **是** |
| 2 | #4 | #9 | `old` | **409 / 40901** | **是** |
| 3 | #4 | #9 | `old` | **409 / 40901** | **是** |

三轮事件序列完全一致（无抖动），说明不是偶发调度噪声，而是机制层面的顺序。

---

## 5. A / B 请求与 Cookie 状态

| 项 | 值 |
|---|---|
| A 请求携带 | `jp_refresh=old`（测试服务内置 token，非真实凭据） |
| A 结果 | `200`，响应头 `Set-Cookie: jp_refresh=new1`（在 B 失败之后才落地） |
| B 请求携带 | `jp_refresh=old`（**旧值**，因为 A 的 Set-Cookie 尚未到） |
| B 结果 | `409` + `{"code":40901}` |
| 最终 jar | `jp_refresh=new1`（A 的响应最终仍落地，证明 keepalive 生效，但也证明"落地晚于 B 的尝试"） |

---

## 6. 是否复现 40901

**是，3/3 轮**。且按现有 `refreshSession()` 语义：40901 → 锁内串行重试 1 次 → 立即再发（此时 A 的响应仍未落地）→ 再 40901 → 返回 `false` → 路由守卫 `return { name: 'login' }`。**用户会被踢回登录页**，与 E.20-N 观察到的现象一致，只是触发条件从"每次快速 reload"收敛为"后端响应慢于新文档启动"。

---

## 7. 对照测试

| 场景 | 条件 | 结果 | 说明 |
|---|---|---|---|
| **A**（主） | A 卸载时轮换被挂起（慢后端） | B 拿旧 cookie → 40901，3/3 | 竞态确认 |
| **A2** | A 卸载 + 服务端 **30ms** 真实延迟（无人工挂起） | A 响应 #4 早于 B 拿锁 #5/#6 → B 用 `new1` → **200**，3/3 | 说明正常网络下不易触发（时序性安全） |
| **C1** | A **先完成**轮换再卸载 | B 用 `new1` → 200，3/3 | 对照成立 |
| **B1**（既有） | 两个标签页**同时存活** | 锁互斥、enter/exit 不交错，3/3 | 只覆盖"都存活"，**不能**代表"卸载后仍安全" |

> B1 与本次 A 的区别正是任务书要确认的点：B1 里持锁文档始终存活，锁自然在 Promise 完成后释放；一旦文档先死，锁的释放与请求的完成就脱钩了。

---

## 8. 新增文件与 SHA-256

| 文件 | 说明 | SHA-256 |
|---|---|---|
| `web/scripts/q4-unload-race.test.mjs` | 新增（340 行）：本地回环测试服务 + 真实 Chrome 时序验证；含 A / A2 / C1 三组场景、每轮事件时间线、退出码 3 表示"竞态复现" | `b6519108fd6e2bdaadeaf7a5f5042cf4b06e69815e15bfcd88c2c0b0ffe77a14` |

无其他新增/修改文件。

---

## 9. 测试环境与命令

| 项 | 值 |
|---|---|
| 浏览器 | 本机 Google Chrome（`channel: 'chrome'`），headless，Playwright 来自已装 `playwright-cli` 工具包 |
| 服务 | 本脚本内置 `127.0.0.1:15202`，**不访问真实后端**、不连 MySQL、不启 Docker |
| Cookie / token | 测试专用 `jp_refresh=old → new1 → new2`，非真实凭据；未修改任何 Cookie 安全属性来造 PASS |
| 时序控制 | 服务端**挂起响应直到显式释放**（非 sleep 猜测）；事件带单调序号 + 时间戳 |

| # | 命令（在 `web/`） | 退出码 | 结果 |
|---|---|---|---|
| 1 | `node scripts/q4-unload-race.test.mjs` | **3** | 三组场景共 9 轮跑完；判定输出 `A: 3/3 竞态`、`B: 3/3 40901`、`C1: 3/3 200`、`A2: 3/3 200`；**退出码 3 = 竞态复现**（脚本自身无错误；1 才表示脚本失败） |
| 2 | `node scripts/q4-browser-behavior.test.mjs`（既有，作 D 对照） | **0** | `total=3 pass=3`（keepalive 落地 + 双活标签页互斥） |

---

## 10. 是否修改生产代码：**否（零改动）**

| 文件 | 本阶段前后 SHA-256 | 结论 |
|---|---|---|
| `web/src/api/sessionRefresh.ts` | `1fd5cc22…ec7`（未变） | 未改 |
| `web/src/api/auth.ts` | `7df2e309…34d`（未变） | 未改 |
| `web/src/api/http.ts` | `89dd034e…d01`（未变） | 未改 |

三个文件 mtime 仍为 **19:40 / 19:41（E.22-A 写入时刻）**；本轮仅新增 1 个测试脚本（19:5x）。
`server/src`、数据库、Flyway、ADR、`.env.test`、`package.json` 均未触碰；Git 仍 0 commit / 11 项未跟踪，**未 commit / push**。

---

## 11. 仍未验证的边界

| 边界 | 状态 |
|---|---|
| 其他浏览器（Firefox / Safari）的锁释放与 keepalive 行为 | **NOT_RUN**（本机仅有 Chrome；结论不外推到其他浏览器） |
| `page.close()`（关标签页）而非导航卸载 | **NOT_RUN**（本轮用真实导航卸载，与 E.20-N 场景一致；关标签页可能直接取消 keepalive，行为可能不同） |
| 真实后端的响应延迟分布 | **NOT_RUN**（用 30ms / 挂起两档模拟；真实 p99 未测） |
| 慢网络（3G/高 RTT）下的自然触发率 | **NOT_RUN** |
| 与真实 Spring Boot 的端到端复现 | **NOT_RUN**（需 MySQL/Docker，未授权） |

---

## 12. 最小修复建议（待 R2 授权，本阶段未实施）

**根因一句话**：锁的生命周期绑在"文档"上，而临界区的真正结束点是"响应落地"，两者在卸载时脱钩。

**方案 1（推荐，结构性）**：把"轮换"移出文档生命周期 —— 用同源 `SharedWorker` 充当单例协调者：
- 页面只向 worker 发 "refresh"，worker 持锁 + 发 keepalive 请求 + 收响应；
- worker 的存活期是"同源还有任一标签页"，A 卸载不会销毁它 → 锁与请求同生共死；
- worker 完成后通过 `MessagePort` 把 access token 回给所有等待的页面。
- 代价：新增 1 个 worker 文件（无新依赖），需要页面侧改造；Safari 对 SharedWorker 支持需确认。

**方案 2（最小改动，概率收敛）**：给 40901 的重试加**有界退避**（如 3 次 × 200ms）。A 的响应通常几十毫秒内落地，第二次尝试即成功。代价：把"结构正确"换成"窗口很窄"，仍需实测触发率；且与 E.22-A"不靠延迟"的原则相悖，属于权衡。

**方案 3（折中）**：`localStorage` 跨文档租约——A 在发请求前写 `{rotatingAt}`，成功后清除；B 拿到锁后若发现租约新鲜（<2s）则**不轮换**，等租约过期/清除再轮换。
- 能覆盖"A 死掉、租约残留"的情况（B 最多等 2s，而不是立即用旧 cookie 撞 409）；
- 纯前端、无 worker、无协议变更；代价是极端情况下多一次最长 2s 的等待，且依赖本机时钟一致性（同源同机，风险可接受）。

**共同前提**：三种方案都不需要动后端、不改 refresh 生命周期/family 语义/10 秒窗口/API 契约。

**建议**：R2 采用方案 3 作为最小修复（可立即验证），同时评估方案 1 作为长期结构。

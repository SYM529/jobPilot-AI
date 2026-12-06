# E.22-A-R2：跨文档 Refresh Token 轮换协调 —— 设计评估

> 状态：**设计定稿，待人工审查**。本阶段未修改任何生产代码。
> 结论摘要：**纯前端方案无法严格满足不变量 2**（A 的轮换结果未落地前，B 不得用旧 Cookie 轮换）。
> 推荐"**L1 前端收敛（降概率）+ L2 轮换幂等键（严格保证，需后端 + V20，另行授权）**"。

---

## 1. 当前问题与 R1 证据摘要

R1 用真实 Chrome 稳定复现（3/3 轮，事件序号三轮完全一致）：

```
#1 lock-acquired(A)            A 持锁
#2 rotate-request(A) old       A 发 keepalive 轮换
#3 rotate-held(A)              服务端挂起响应（慢后端）
#4 lock-acquired(B)          ★ A 已卸载，锁已释放，B 拿到锁（A 响应未落地）
#5 rotate-request(B) old     ★ B 用旧 cookie 第二次轮换
#6 rotate-response(B) 409    ★ 40901
#9 rotate-response(A) 200 old→new1   A 的新 cookie 最后落地
```

对照：A 先完成再卸载（C1）→ B 用 `new1` → 200；服务端 30ms 真实延迟（A2）→ A 响应早于 B 拿锁 → 200；
两个标签页都存活（B1）→ 锁互斥。**即：安全性取决于"A 的响应是否快于 B 的启动"，是时序性而非结构性。**

用户可见后果：409 → 现有逻辑重试一次（此刻 cookie 仍旧）→ 再 409 → `refreshSession()` 返回 false → 路由守卫跳 `/login`。

---

## 2. 现有实现的准确生命周期（逐项核实，非推断）

| 对象 | 生命周期 | 代码位置 | 关键事实 |
|---|---|---|---|
| `inFlight` | 单文档（模块实例级） | `sessionRefresh.ts` L76 / L113-127 | 落定即清空；**跨文档完全无效** |
| Web Lock | **文档存活期** | `sessionRefresh.ts` L105 `locks.request(name, {mode:'exclusive'}, rotateWithSingleRetry)` | 锁的持有范围 = 该 async 回调；文档销毁 → JS 上下文消失 → `await` 永不恢复 → 锁由浏览器释放，**与请求是否完成无关** |
| keepalive 请求 | **网络栈**（文档卸载后仍完成） | `auth.ts` `rotateOnce()` `fetch({keepalive:true})` | 响应 `Set-Cookie` 会在卸载后落地（R1 的 A2 已实测），但**只有响应到达时才落地**，到达时刻不受锁控制 |
| 40901 处理 | 锁内串行重试 1 次 | `sessionRefresh.ts` `rotateWithSingleRetry` | 不无限重试；重试仍是同一个（可能已过期的）cookie |
| 页面关闭/崩溃 | 文档销毁 | 浏览器行为 | 锁释放；keepalive 请求的去留取决于浏览器（导航卸载可存活，进程被杀必然丢失） |
| 无 Web Locks | 直接执行（仅单飞） | `sessionRefresh.ts` `runExclusive()` 的 catch 分支 | **降级后完全没有跨文档互斥**，R1 的窗口 100% 存在 |

**结论**：现有实现在"单文档内并发"和"多标签页同时存活"两件事上是正确的；在"A 卸载 + 请求在途"上不安全。

---

## 3. 方案比较

### 3.1 方案 A：localStorage 跨文档租约

| 维度 | 分析 |
|---|---|
| 数据结构 | `{ownerId, rotationId, startedAt, heartbeatAt, phase:'rotating'|'done', ttlMs}` |
| 互斥获取 | localStorage 无原子 CAS：`read → if empty → write` 之间存在竞态窗口，两个文档可同时认为"我拿到了"。可用"写入后回读校验 ownerId + 随机退避重写"降低，但**无法消除**（HTML 规范无锁语义） |
| 续期/完成 | 存活文档可 `heartbeatAt` 续期；完成后写 `phase:'done'` 并清除 |
| 异常退出 | A 崩溃 → 租约残留，无人清除 |
| 残留与唤醒 | 只能靠 `storage` 事件 + 轮询 + **TTL 过期**；而"TTL 到期"**不能**证明 A 的请求已结束 |
| 请求超 TTL | B 在 TTL 到期后会用旧 Cookie 轮换 → **必然复现 R1** |
| 多标签页 | 同上 read-modify-write 竞态 |
| 时钟 | 依赖本机时钟单调性（同机风险低，但睡眠/改表会跳） |

**判定**：**只能降低概率，不能严格保证**。固定 TTL 恰恰是任务书禁止当作安全条件的东西：A 请求仍在途时，TTL 到期 ≠ 轮换结束。
**保留价值**：可作为"提示性租约"帮助 B 少发一次必然失败的请求，但**不得**作为安全依据。

### 3.2 方案 B：SharedWorker 单例协调

| 维度 | 分析 |
|---|---|
| 生命周期 | 同源 + 至少一个 client 连接时存活；**最后一个 client 卸载 → Worker 终止** |
| A 卸载后是否存活 | **关键缺陷**：R1 的失败场景正是"单标签页导航卸载"。此刻 client 数归零，Worker 与 A 同时死；B 连上时得到的是**新 Worker 实例**，不持有任何在途状态 |
| 请求归属 | 若由 Worker 发起，请求随 Worker 存活；Worker 被终止 → 请求被取消（比 keepalive 更脆） |
| 多标签页 | 只要 ≥2 页常驻，singleflight 效果良好 |
| 崩溃/休眠 | 浏览器可回收 Worker；无完成通知 |
| 协议 | `MessagePort` 请求/响应 + 广播 |
| Cookie | 仍由浏览器管理（同源请求自动携带） |
| 接入成本 | Vite 支持 `new SharedWorker(new URL(...), {type:'module'})`；需注意 CSP `worker-src`、部署 base 路径 |
| 兼容性 | Chrome/Edge/Firefox 支持；Safari 长期不支持 SharedWorker |

**判定**：对"多标签页"有效，对 R1 的"单标签页卸载"**无效**（Worker 与页面同生共死）。
**不能**仅凭"Worker 比页面活得久"判定安全 —— 在最关键的那一次卸载里，它活得不比页面久。

### 3.3 方案 C：Service Worker（其他最小可行方案）

| 维度 | 分析 |
|---|---|
| 现有基建 | **无**（项目未注册 SW，无 manifest/缓存策略） |
| 生命周期 | 事件驱动，页面全关仍可被唤醒；`FetchEvent.waitUntil()` 可在请求期间保活 → **唯一真正与页面解耦的客户端所有者** |
| 限制 | 浏览器可在空闲/低电时终止 SW；更新周期（skipWaiting）会带来版本切换复杂度；全 origin scope 拦截需要谨慎 |
| 令牌交付 | SW 拿到 access token 后须经 `postMessage` 交给页面（内存态），引入新的令牌传递面 |
| 安全边界 | 不改变 HttpOnly/SameSite/CSRF；但"SW 持有令牌并广播"扩大了令牌暴露面（同源脚本均可监听） |
| 覆盖 R1 | **能**（请求由 SW 持有，`waitUntil` 期间不随页面卸载取消），但 SW 被终止的边界仍需兜底 |

**判定**：技术上最接近"严格保证"的纯客户端方案，但**成本/复杂度显著**（SW 注册、更新、scope、令牌传递），且仍有终止边界。列为"若后端协议不可改时的备选"。

### 3.4 方案 D（本阶段提出，需后端配合）：轮换幂等键 rotationId

| 维度 | 分析 |
|---|---|
| 客户端 | `sessionStorage` 保存 `rotationId`（**同 tab 跨 reload/导航保留，跨 tab 天然不同**）；轮换请求头带 `X-Rotation-Id` |
| 服务端 | 10 秒窗口内，若同一 `refresh_token_hash` + 同一 `rotationId` 的重放请求到达，**返回同一后继令牌**（而不是 40901） |
| 为什么能严格满足不变量 2 | B（同一 tab 的新文档）带着**同一个 rotationId** 来，服务端能判定"这是同一次逻辑轮换的重放"，直接补发后继 → B 不需要依赖"cookie 是否已落地"，也不需要等 TTL |
| 代价 | ① `user_sessions` 需要记录 `rotation_id`（**V20 迁移**）；② 服务端需在 10s 内能取回**后继明文令牌**（内存 TTL 缓存或加密列）→ 涉及安全策略评审 |
| 是否改 family/单次消费/10s 窗口 | **不改**：旧 token 仍只消费一次；超窗重放仍判 reuse 并撤销 family；rotationId 只是把"同一次轮换的重放"与"攻击者重放"区分开（攻击者拿不到 rotationId，仍走原判定） |
| 风险 | 若攻击者能读 sessionStorage，说明已 XSS，此时 access token 也已泄露；风险增量有限但需评审 |

---

## 4. 推荐方案与淘汰理由

**推荐：L1 + L2 分层；拒绝把任何纯前端方案当作"已修复"。**

| 层 | 内容 | 定位 | 授权状态 |
|---|---|---|---|
| **L1** | 保留 keepalive + 单飞 + Web Locks；把 40901 的"立即重试一次"改为**有界退避重试**（≤3 次、总预算 ≤1.2s、指数退避 150/300/600ms） | **只降概率**：把窗口从"必然失败"缩到"仅当 A 的响应 > 1.2s" | 纯前端，可在 R3 实施 |
| **L2** | 轮换幂等键 `rotationId`（sessionStorage + `X-Rotation-Id` + 服务端 10s 幂等） | **严格保证** 不变量 2 | **需后端 + V20，另行授权** |

**淘汰理由**：
- 方案 A（localStorage 租约）：无原子 CAS + 无完成信号 + TTL 不是证明 → **不满足**"不得以固定 TTL 作为唯一安全条件"。
- 方案 B（SharedWorker）：在最关键的"单标签页卸载"场景中与页面同生共死 → **不满足**不变量 2。
- 方案 C（Service Worker）：能覆盖，但引入 SW 生命周期与令牌广播面，成本远高于收益；作为**备选**（若 L2 不被批准）。

---

## 5. 状态机（L1 + L2 合并后的目标态）

```
                    ┌─────────────┐
                    │   IDLE      │◄──────────── 成功后清 inFlight
                    └──────┬──────┘
                           │ refresh()
                    ┌──────▼──────┐
                    │  WAIT_LOCK  │◄── 已有 inFlight：直接复用（不新增请求）
                    └──────┬──────┘
                           │ 获得锁（Web Locks / 无锁则直通）
                    ┌──────▼──────┐
                    │  ROTATING   │  fetch keepalive + X-Rotation-Id
                    └──┬───┬───┬──┘
            200         │   │   │   40901
        ┌───────────────┘   │   └──────────────┐
        │                   │                  │
┌───────▼──────┐      401/5xx            ┌─────▼─────────┐
│   SUCCESS    │            │            │ CONFLICT_BACK │
│ 写内存 token │            │            │ OFF（≤3 次）  │
└───────┬──────┘            │            └───┬───────┬───┘
        │                   │       成功      │       │ 预算耗尽
        └──────────► IDLE ◄─┘        └────────┘       │
                                                     ▼
                                            ┌────────────────┐
                                            │  FAILED(401 语义)│ → 守卫跳登录
                                            └────────────────┘
```

**转移条件**：
| 从 | 事件 | 到 | 副作用 |
|---|---|---|---|
| IDLE | `refresh()` | WAIT_LOCK | 若 `inFlight` 已存在 → 直接复用 |
| WAIT_LOCK | 获得锁 | ROTATING | 生成/复用 `rotationId`（sessionStorage） |
| ROTATING | 2xx + `code=0` | SUCCESS | 写内存 token；清 inFlight；清除 rotationId |
| ROTATING | `40901` | CONFLICT_BACKOFF | **退避**（150/300/600ms），携带**同一** rotationId |
| CONFLICT_BACKOFF | 重试成功 | SUCCESS | 同上 |
| CONFLICT_BACKOFF | 3 次仍 40901 | FAILED | 不走无限重试；交由守卫跳登录 |
| ROTATING | 401xx / 5xx / 网络 | FAILED | 不重试（5xx 不在此处重试，避免风暴） |

---

## 6. 时序图

### 6.1 A 卸载、请求仍在途、B 启动（R1 的失败场景）

```
A(doc)                    浏览器锁            服务端                  B(doc)
  │ request lock            │                   │                      │
  ├────────────────────────►│                   │                      │
  │◄──── granted ───────────┤                   │                      │
  ├── fetch keepalive(R_A) ─┼──────────────────►│ 消费 old → new1      │
  │   (响应被挂起/较慢)      │                   │ (Set-Cookie 未发出)  │
  ├── 卸载 ─────────────────► 锁释放（文档销毁） │                      │
  │                         │                   │        │ new page    │
  │                         │◄── request lock ──┼────────┤             │
  │                         ├──── granted ──────┼───────►│             │
  │                         │                   │◄─ rotate(R_A) ───────┤
  │                         │                   │  ├ L2：同 rotationId │
  │                         │                   │  │   → 返回 new1 ✅  │
  │                         │                   ├──┴ 返回 200+SetCookie│
  │                         │                   │        │ 旧实现：409 ❌│
```

**L2 关键点**：B 与 A 同属一个 tab，`sessionStorage.rotationId` 相同 → 服务端识别为同一次逻辑轮换的重放 → 直接补发后继令牌，**不依赖 cookie 何时落地**。

### 6.2 A 正常成功、B 等待后恢复

```
A: lock → rotate(R_A) → 200 + Set-Cookie(new1) → 释放锁 → 卸载
B: request lock（等待） → granted（A 已释放） → rotate(R_A?)
   ├ 若同 tab 且 A 已清除 rotationId：B 生成新 R_B，携带 **new1** cookie → 200 ✅
   └ 若 B 用的是 A 的 R_A（A 未清除）：服务端幂等返回 new1 → 200 ✅
```

### 6.3 A 崩溃 / 请求长期挂起后的恢复

```
A: lock → rotate(R_A) → ✗ 进程被杀（请求丢失、cookie 未更新、锁随文档消失）
B: request lock → granted → rotate(R_A) 
   ├ 服务端：R_A 未见 → 旧 token 仍有效 → 200 + new1 ✅（A 从未提交）
   └ 服务端：R_A 已消费 → 同 rotationId 幂等补发 new1 ✅
   └ 若 A 的请求到达但已超 10s 窗口：判 reuse → 40104 → 撤销 family（既有安全语义，不因本方案放宽）
```

**不变量 4（不得永久阻塞）**：L2 下 B 永远只有"成功 / 明确 401"两种结局，不存在"等租约"的死等；L1 的退避有预算上限。

---

## 7. 超时、重试、清理与唤醒规则（建议值）

| 规则 | 值 | 理由 |
|---|---|---|
| 单次轮换超时 | 复用 `http.ts` 的 15s（fetch 侧需显式 `AbortController` 或保持默认） | 与既有约定一致 |
| 40901 退避重试 | 最多 3 次：150 / 300 / 600 ms，总预算 **1050ms** | 覆盖常见慢响应，又不超过用户可感知阈值 |
| 锁等待超时 | 不设（Web Locks 由浏览器管理）；无锁时直通 | 避免自造死锁 |
| rotationId 生命周期 | 生成于锁内、成功后清除；tab 关闭即随 sessionStorage 消失 | 与"一次逻辑轮换"同生命周期 |
| 服务端幂等窗口 | **沿用既有 10s**（不新增窗口） | 不改安全语义 |
| 残留清理 | rotationId 在 200/401 后即清；崩溃残留由下次覆盖 | 无后台清理任务 |
| 唤醒 | 无需唤醒机制（B 是主动请求方） | 避免 BroadcastChannel 的令牌广播面 |

---

## 8. 浏览器兼容性与降级

| 能力 | Chrome/Edge | Firefox | Safari | 降级策略 |
|---|---|---|---|---|
| Web Locks | ✅ | ✅ | ✅（15.4+） | 不可用 → 仅单飞 + L1 退避，**明确标注"无跨文档保证"** |
| `fetch keepalive` | ✅ | ✅ | ✅ | 不可用 → 轮换在卸载时可能丢失（回到 Q-4 原始风险），**须在 UI 上体现"会话可能需重新登录"** |
| sessionStorage | ✅ | ✅ | ✅（隐私模式可能受限） | 不可用 → 每次生成新 rotationId（退化为 L1） |
| SharedWorker | ✅ | ✅ | ❌ | 本设计不依赖 |
| Service Worker | ✅ | ✅ | ✅ | 本设计不依赖（备选） |

**降级原则**：不支持协调能力时，**不得**宣称具备跨文档保证；只能在 UI/文档层面承认"极端情况下需重新登录"。

---

## 9. 对现有代码的预计修改点（本阶段不实施）

| 文件 | 预计修改 | 规模 |
|---|---|---|
| `web/src/api/sessionRefresh.ts` | ① 40901 由"立即重试一次"改为**有界退避**（可注入 `sleep`/`now` 便于测试）；② 新增 `rotationId` 生命周期钩子（`deps.rotationId.get/set/clear`）；③ 状态机显式化（可选，保持现有结构更小改动） | 中 |
| `web/src/api/auth.ts` | `rotateOnce` 增加 `X-Rotation-Id` 头（来自 sessionStorage 或内存）；保持 keepalive / CSRF / 信封校验不变 | 小 |
| `web/src/api/http.ts` | **无需改动**（`createRequestId` 已导出；rotationId 由 auth.ts 自行管理） | 无 |
| `web/scripts/*.test.mjs` | 新增/扩展：退避次数与总预算、rotationId 复用与清除、无锁降级、R1 场景在 L1 下的新期望（409 后经退避成功） | 中 |

**服务端（仅 L2，需授权）**：`SessionService.rotate` 增加幂等分支；`user_sessions` 增加 `rotation_id`（V20）+ 10s 内在内存/加密列保留后继令牌。

---

## 10. 对后端、数据库与 API 的影响声明

| 项 | L1 | L2 |
|---|---|---|
| 后端代码 | 无 | 有（`SessionService` 幂等分支；`SessionRepository` 读写 rotation_id） |
| 数据库 | 无 | **V20 迁移**（新增列 + 索引），向后兼容（NULL 允许） |
| API 路径 | 无 | 无（`POST /auth/sessions/rotations` 不变） |
| 请求头 | 无 | 新增可选 `X-Rotation-Id`（缺失时行为与现在完全一致 → 向后兼容） |
| 响应体 | 无 | 无（仍是同一信封） |
| family / 单次消费 / 10s 窗口 | 不变 | **不变**（幂等只作用于"同一 rotationId 的重放"） |
| HttpOnly / Secure / SameSite / CSRF | 不变 | 不变 |

---

## 11. 安全不变量验证矩阵

| # | 不变量 | L1 单独 | L1+L2 | 归类 |
|---|---|---|---|---|
| 1 | 同一浏览器上下文不得有两个文档用同一旧 token 并发轮换 | 部分（Web Locks 覆盖"都存活"；卸载瞬间失效） | **满足** | L2：可严格保证 |
| 2 | A 结果未落地前，B 不得仅因锁释放/TTL 用旧 Cookie 轮换 | **不满足**（R1 3/3 复现） | **满足**（幂等补发，B 不依赖 cookie 落地） | L2：可严格保证 |
| 3 | A 成功后 B 必须用新 Cookie 或安全确认 | 满足（B 拿新 cookie 或 409） | 满足（幂等补发） | 可保证 |
| 4 | A 失败/卸载/崩溃不得永久阻塞 | 满足（有界退避 + 最终 401） | 满足 | 可保证 |
| 5 | 不得无界重试 | 满足（≤3 次、≤1.05s） | 满足 | 可保证 |
| 6 | 40901 不得当成功或静默忽略 | 满足（仍按失败处理，仅退避） | 满足（幂等命中时是**真实**成功，有服务端确认） | 可保证 |
| 7 | 不改 family/单次消费/10s 窗口/契约 | 满足 | 满足 | 可保证 |
| 8 | 不削弱 HttpOnly/Secure/SameSite/CSRF | 满足 | 满足（rotationId 不含凭据） | 可保证 |
| 9 | 无协调能力须明确降级 | 满足（标注无保证） | 满足（无 sessionStorage → 退化为 L1） | 可保证 |

**如实声明**：
- L1 对不变量 1/2 是**降低概率**，不是保证；
- L2 才能**严格保证**，且需要后端 + V20；
- 两者都**依赖浏览器行为**的部分：keepalive 的存活范围、Web Locks 的释放时机。

---

## 12. 实施阶段拆分与测试要求

| 阶段 | 内容 | 必须先通过的测试 |
|---|---|---|
| **R3a（前端 L1）** | 有界退避 + rotationId 生成（先只生成不带后端语义，或直接随 L2 上线） | 单元：退避次数/总预算/不无限重试；R1 测试在 L1 下的新期望（30ms 延迟仍 200；慢响应在 1.05s 内 200）；无锁降级；多 B 并发 |
| **R3b（后端 L2）** | V20 + 幂等分支 | 单元：同 rotationId 重放 → 同一后继；不同 rotationId → 仍 40901；超窗 → reuse 撤销 family；缺头 → 行为不变。**需真实 MySQL 集成测试（另行授权）** |
| **R3c（联合）** | 前后端联调 | R1 的 q4-unload-race 在"挂起 1200ms"下必须转为 **B 200**（退出码从 3 变 0）；连续 3 轮；真后端慢响应注入 |

**测试设计清单**（覆盖任务书 §6 全部项）：

| 场景 | 手段 | 期望 |
|---|---|---|
| 慢响应卸载竞态（R1） | 现有 `q4-unload-race.test.mjs`，服务端挂起 | L2 后 B 拿到 200；L1 下若响应 ≤1.05s 也 200 |
| 无人工挂起的真实延迟 | 30ms 档（已实现） | B 200 |
| A 卸载后 B 立即启动 | `page.goto('/blank')` 后立刻开 B | 同 ① |
| 请求超过 L1 退避预算 | 挂起 3000ms | B 最终失败但**不无限重试**；记录消耗次数 |
| 请求超时/连接中断 | 服务端 destroy socket | 走 5xx/网络分支，不重试、不误判成功 |
| A 页面崩溃 | `pageA.close()` / `context.close()` | 锁释放、cookie 未更新时 B 依 L2 幂等恢复 |
| 多 B 同时启动 | 3 个新页并发 | 仅 1 次真实轮换（L2 幂等 + 锁） |
| 多标签连续刷新 | 循环 5 次 reload | 无 401 跳登录 |
| 协调者终止 | 本设计不依赖 Worker；若选 C 需专测 | — |
| 不支持协调 API | `delete navigator.locks` 注入 | 明确降级、不宣称保证 |
| Cookie 携带值 | 服务端记录每请求 cookie | 与事件时间线对齐 |
| 无限重试/死锁 | 计数断言 | 请求数有上限 |

---

## 13. 未解决风险与明确限制

| 风险 | 说明 | 缓解 |
|---|---|---|
| L2 需要保存后继明文令牌（10s） | 与"明文不落库"的既有原则冲突 | 仅内存 TTL、单实例；多实例需共享存储（Redis，当前禁止）→ **需评审** |
| 多实例部署 | 内存幂等表在扩缩容/多副本下失效 | 现阶段单实例；若扩容则需粘性会话或集中存储 |
| 浏览器无法保证 keepalive 在所有卸载路径存活 | 进程被杀必然丢 | L2 的 rotationId 幂等可在请求未到达时仍走"旧 token 有效"路径；到达并提交则幂等补发 |
| sessionStorage 隐私模式 | 可能抛异常/受限 | try/catch + 退化为每次新 id |
| 攻击者持有旧 token 且猜中 rotationId | 理论上可获补发 | rotationId 为 128bit 随机、仅存 sessionStorage；且旧 token 本就受 10s 窗口与 reuse 检测约束 |
| 安全保证不可跨浏览器泛化 | 仅在 Chrome 实测 | 文档声明；R3 需补 Firefox/Safari |

---

## 附：本设计未做的事

- 未修改任何生产代码（`sessionRefresh.ts` / `auth.ts` / `http.ts` 哈希与 E.22-A 完全一致）；
- 未修改后端、数据库、API 契约、ADR、`.env.test`；
- 未新增依赖；
- 未执行 commit / push。

# E.22-A-R2 补充（C1）：页面身份核验与幂等标识设计闭环

> 本补充**不覆盖**原设计文档 `E.22-A-R2-cross-document-refresh-coordination.md`；
> 原文档中"用 `sessionStorage` 保存 `rotationId`"的结论**部分失效**，以本文为准。
> 本阶段未修改任何生产代码。

---

## 1. R1 的真实页面身份（代码证据）

### 1.1 逐条结论

| 问题 | 结论 | 代码位置 |
|---|---|---|
| A 是导航卸载还是关闭页面？ | **同一个 Page 真实导航卸载**（`goto('/blank')`），未 `close()` | `q4-unload-race.test.mjs` L186-188 创建、**L199** `await pageA.goto('/blank')` |
| B 是同一 Page 导航后的新 Document，还是新 Page？ | **新 Page（新标签页）**：`context.newPage()` | **L200** `const pageB = await context.newPage()`，L201 goto `/page` |
| A、B 是否同一 BrowserContext？ | **是**（共享 cookie jar） | L186 `const context = await browser.newContext()`，A/B 都从该 context 派生 |
| A、B 是否共享同一标签页的 sessionStorage？ | **否**。两个 Page = 两个 top-level browsing context，sessionStorage 按标签页隔离；B 的 sessionStorage 为空 | 浏览器语义 + 上述 `newPage()` 调用 |
| 是否验证过两个独立标签页各自启动轮换？ | **部分**：`q4-browser-behavior.test.mjs` B1 用两个 Page 测的是**锁互斥**（都存活），**没有**测两个标签页各自发起轮换时的幂等标识 | `q4-browser-behavior.test.mjs` L138-140 |
| 是否验证过"复制标签页"的 sessionStorage 行为？ | **从未验证**（属设计推断，见 §5.3） | 无 |

### 1.2 由此得出的硬结论

> **R1 复现的是"同标签页导航卸载 + 新标签页启动"的跨标签页场景，不是同标签页 reload。**
> 因此"B 从 `sessionStorage` 读到 A 的 `rotationId`"这一假设 **在 R1 场景下不成立** ——
> 原 R2 设计把 `newPage()` 当成了"同一标签页的新文档"，是对测试语义的误读。

同时要区分两个不同的真实场景（两者都要覆盖）：

| 场景 | 典型触发 | sessionStorage 是否延续 |
|---|---|---|
| **S1 同标签页重载/导航** | 用户按 F5、站内跳转（E.20-N 的原始 Q-4） | **延续**（同一 tab） |
| **S2 新标签页/新窗口** | 用户开新 tab、R1 的 B | **不延续**（新 tab 为空） |

R1 覆盖的是 **S2**（更难）；E.20-N 观察到的是 **S1**。原设计只覆盖 S1 却声称覆盖了 Q-4，需要修正。

---

## 2. 原 sessionStorage 方案的覆盖范围（修正）

| 场景 | 原方案是否覆盖 | 原因 |
|---|---|---|
| S1 同标签页 reload/导航（A 未卸载完就重载） | ✅ 覆盖 | sessionStorage 跨文档延续，B(=A 的新文档) 读到同一 id |
| S2 新标签页（R1 的 B） | ❌ **不覆盖** | 新 tab sessionStorage 为空 → 生成新 id → 服务端视为"不同轮换" → 仍 40901 |
| 两标签页同时首次初始化 | ❌ 不适用/不解决 | 各自独立生成，必然不同 |
| 浏览器"复制标签页" | ⚠️ 未定义（Chrome 会克隆 sessionStorage，Firefox 不克隆） | 未验证 |

**结论：sessionStorage 只能解决 S1，无法解决 R1 已复现的 S2。原设计的"严格保证"结论必须降级。**

---

## 3. 两条安全边界（必须分开陈述）

| 边界 | 定义 | 可达到的强度 | 依赖 |
|---|---|---|---|
| **B1（同 tab）** | 同一标签页的多次文档加载 | 若 id 在 sessionStorage 延续 → **可严格保证**（配合服务端幂等） | 浏览器 sessionStorage 语义（标准保证） |
| **B2（跨 tab / 新窗口）** | 不同 tab 共享 old cookie 但存储隔离 | **sessionStorage 无解**；需要同源共享存储 + 无竞争的标识来源，或服务端兜底 | localStorage 共享性 + 标识签发方式 |

---

## 4. rotationId 作用域比较（逐场景）

缩写：`SS`=sessionStorage，`LS`=localStorage，`SRV`=服务端登录时签发的稳定标识。

| 场景 | SS | LS（客户端生成） | SRV 签发（存 LS） |
|---|---|---|---|
| 同标签页导航 | ✅ 同 id | ✅ 同 id | ✅ 同 id |
| 两个独立标签页 | ❌ 各自为空 | ✅ 共享 | ✅ 共享 |
| 两标签页同时首次初始化 | 不适用 | ⚠️ **写竞争**：`read→write` 非原子，可能各自写入不同值后被覆盖，先发者用的是已被覆盖的值 | ✅ **无竞争**（登录时签发一次） |
| A 在途卸载、B 启动（R1/S2） | ❌ | ✅（若已存在） | ✅ |
| A 成功后 B 才启动 | 需清理；但 key 与 `token_hash` 绑定，复用旧 key 无害 | 同 | 同 |
| A 崩溃/请求超时 | 同 tab 可复用 | 共享可复用 | 共享可复用 |
| 浏览器复制标签页 | ⚠️ Chrome 克隆、Firefox 不克隆 | ✅ 天然共享（预期内） | ✅ 天然共享 |
| 多用户切换/重新登录 | ⚠️ 残留旧 key | ⚠️ 残留旧 key（需按会话命名空间） | ✅ 服务端签发新 key，天然隔离 |

**关于 localStorage 原子性**：`localStorage` 的 `read → 判断 → write` **不是**原子操作，没有 CAS。
任何"写入后回读校验"都只能缩小窗口、不能消除；两个标签页同时首次初始化时"双主"概率不为零。
**因此不能把客户端生成的 localStorage 键当作结构性保证**，只能标为"降低概率"。

---

## 5. 推荐：服务端签发的 rotationKey（作用域 = 会话）

### 5.1 方案

- **登录成功时**，服务端在响应中额外下发 `rotationKey`（128bit 随机，绑定该 `family_id`）；
- 客户端存入 `localStorage`，键名带会话隔离：`jobpilot:rotationKey:<sessionEpoch>`（`sessionEpoch` 由登录时生成，与 key 一起存）；
- 轮换请求带 `X-Rotation-Id: <rotationKey>`；
- **登出/切换用户**：清除对应键（`logout` 已是既有接口，客户端在 finally 中清理）。

**为什么它能覆盖 S2**：key 由服务端一次性签发，客户端只是**读取**，不存在"两个标签页各自生成"的竞争；新标签页从 localStorage 读到同一个 key → 与 A 相同 → 服务端幂等命中。

**为什么它不削弱安全**：key 只在登录响应里出现一次，之后只在 localStorage；攻击者若只有旧 refresh token（无 key），仍走 409 → 超窗 reuse 撤销 family（原语义不变）。

### 5.2 生命周期

| 事件 | 动作 |
|---|---|
| 登录成功 | 服务端签发 key（同时写入该 family 的会话记录），客户端写 localStorage |
| 轮换成功 | **不更换 key**（key 绑定 family，与 token 版本无关）；`(token_hash, key)` 保证幂等记录按 token 版本区分 |
| 登出（单设备/全部） | 客户端删除 key；服务端清理该 family 的幂等记录 |
| 会话过期/被撤销 | 客户端在 401 处理中删除 key |
| 重新登录 | 新 key（新 family），与旧 key 无关联 |
| 崩溃 | key 残留在 localStorage，下次仍可用（与 token 绑定，无害） |

### 5.3 复制标签页

- Chrome "Duplicate tab" 会克隆 sessionStorage，**localStorage 本来就共享** → 复制出的 tab 与本 tab 用同一 key：**符合预期**（同一会话）。
- 风险：复制出的 tab 与本 tab 同时轮换 → 同一 `(old_hash, key)` → 幂等返回同一后继（不会产生两个有效 token）。✅
- Firefox 不复刻 sessionStorage，但 localStorage 仍共享 → 同样符合预期。
- **这一条属设计推断，尚未实测**（R3 需补 Chromium 的 duplicate-tab 用例）。

### 5.4 若不允许改登录响应（备选，降级）

退化为"客户端在 localStorage 生成 key + 写入后回读采纳"：能覆盖 S2 的绝大多数情况，但**首次初始化的双主窗口无法结构性消除**，只能标为"降低概率"。**不建议作为最终态**。

---

## 6. 服务端幂等方案的完整性问题（逐条回答）

前提：`(refresh_token_hash, rotation_id)` 唯一；记录与后继令牌在同一事务落库。

| # | 问题 | 结论 / 要求 |
|---|---|---|
| 1 | 同 hash + 同 id | 必须返回**完全相同的后继令牌**（同一个明文），而不是"再轮换一次"。否则 B 拿到的 token 会让 A（若存活）持有的 token 失效 |
| 2 | 同 hash + 不同 id | **保持现有 40901**（并发窗口语义不变），绝不因为"有别的 id"而放宽 |
| 3 | 不同 hash + 同 id | 两条独立记录（键含 hash），互不影响；**不允许**用 id 跨 token 复用后继 |
| 4 | 多实例 | 内存 Map **不可用**（扩缩容/多副本失效）。必须落库（V20）。若落库，需同时解决"后继明文"的存储（见 #5）；否则只能声明**单实例前提**，并在部署上强制（当前单实例，可接受但要写明） |
| 5 | 明文令牌暂存 | 三条硬要求：① 只存 **10s**（与既有窗口同长，不新增窗口）；② 加密存储（AES-GCM，密钥来自环境变量；或仅内存 + 单实例）；③ **绝不进日志**（复用 `RotationOutcome.toString()` 的脱敏思路）；④ 访问仅限 `SessionService.rotate` 内部，不做任何对外读取接口 |
| 6 | 并发只生成一个后继 | 现有 `SELECT … FOR UPDATE`（`JdbcSessionRepository.lockByTokenHash` L58-66）已把同一 token 的轮换串行化；幂等记录插入必须在**同一事务**内，并靠唯一索引兜底（重复插入 → 回读既有记录并返回其令牌） |
| 7 | 崩溃恢复 | 事务提交后崩溃：幂等记录存在 → 重放可恢复；提交前崩溃：无记录、旧 token 未消费 → 重试走正常路径。**不存在"消费了但没有记录"的中间态**（同一事务） |

**Redis 不在架构内**：上述方案不依赖 Redis；多实例场景直接落库，代价是 V20 + 加密列，需授权。

---

## 7. 修正后的安全不变量矩阵

| # | 不变量 | L1（纯前端收敛） | L1 + L2（服务端 key 签发 + 幂等） | 归类 |
|---|---|---|---|---|
| 1 | 不得两个文档用同一旧 token 并发轮换 | 部分（仅"都存活"） | **满足**（幂等 + 唯一索引） | L2 严格 |
| 2 | A 结果未落地前 B 不得用旧 Cookie | **不满足**（R1 3/3） | **满足**（B 用同一 key 重放 → 直接拿后继） | L2 严格 |
| 3 | A 成功后 B 用新 Cookie 或安全确认 | 满足 | 满足 | 可保证 |
| 4 | 不得永久阻塞 | 满足 | 满足（幂等命中或明确 401） | 可保证 |
| 5 | 不得无界重试 | 满足（≤3 次/≤1.05s） | 满足 | 可保证 |
| 6 | 40901 不得当成功/静默忽略 | 满足 | 满足（幂等命中是服务端确认的真实成功） | 可保证 |
| 7 | 不改 family/单次消费/10s 窗口/契约 | 满足 | ⚠️ **需在登录响应新增 `rotationKey` 字段** → 属契约**加性**变更，须授权 | 需授权 |
| 8 | 不削弱 HttpOnly/Secure/SameSite/CSRF | 满足 | 满足（key 不是凭据，不参与认证） | 可保证 |
| 9 | 无协调能力须明确降级 | 满足 | 满足（无 localStorage → 无 key → 行为回到今天） | 可保证 |

**与 R2 原文的差异（必须明示）**：原矩阵把"sessionStorage 版 rotationId"标为"可严格保证"；**C1 修正为：仅 S1 成立，S2（R1 场景）不成立**。

---

## 8. R3 实施前仍需解决的问题

| # | 问题 | 类型 |
|---|---|---|
| 1 | 登录响应新增 `rotationKey` 是否批准（**契约加性变更**） | 需人工决策 |
| 2 | 多实例下幂等记录落库 + 后继明文加密列，是否可接受（V20） | 需人工决策 |
| 3 | 若坚持单实例：部署上如何强制（当前 compose 单副本，但无技术约束） | 需决策 |
| 4 | 复制标签页（Chromium duplicate）行为需实测 | 需测试 |
| 5 | 无 localStorage（隐私模式/被清）时的降级提示是否需要 UI 文案 | 需产品决策 |
| 6 | S1 与 S2 是否都需要专门测试（当前 R1 只覆盖 S2） | 测试补充 |

---

## 9. 哪些是代码证据，哪些是设计推断

| 结论 | 性质 |
|---|---|
| A 是同 Page 导航卸载、B 是新 Page、同 context 不同 tab | **代码证据**（`q4-unload-race.test.mjs` L186-201） |
| B1 只测锁互斥、未测两 tab 各自轮换的幂等 | **代码证据**（`q4-browser-behavior.test.mjs` L138-140） |
| sessionStorage 按标签页隔离、不跨 tab 共享 | **浏览器标准语义**（未在本项目实测，但属规范级事实） |
| 复制标签页时 Chrome 克隆 sessionStorage / Firefox 不克隆 | **设计推断**（未实测，R3 需补） |
| localStorage `read→write` 非原子 | **Web 标准语义**（无锁 API） |
| 服务端幂等的唯一索引 + 同事务可保证单后继 | **设计推断**（基于现有 `FOR UPDATE` 代码，未实测） |
| 多实例内存 Map 失效 | **工程常识 + 现有架构为单实例的事实** |

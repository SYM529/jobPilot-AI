# E.22-A-R2-C1：R1 页面身份核验与幂等标识设计闭环

## 1. 最终状态：**PASS（核验完成，设计已修正）**，生产代码零改动

核心发现：**R1 里 B 是 `context.newPage()` 新建的标签页，不是同一标签页的新文档**。
因此 R2 原设计"B 从 `sessionStorage` 读到 A 的 `rotationId`"的假设 **在 R1 场景下不成立** ——
原方案只覆盖"同标签页重载"，不覆盖 R1 已复现的"新标签页"场景，已在新补充文档中修正。

---

## 2. A/B 页面身份的代码证据

| 事实 | 证据 |
|---|---|
| A 用**真实导航卸载**（非 close） | `web/scripts/q4-unload-race.test.mjs` **L199** `await pageA.goto(\`${BASE}/blank\`)`；页面在 L186-188 由 `browser.newContext()` + `context.newPage()` 创建 |
| B 是**新 Page（新标签页）** | **L200** `const pageB = await context.newPage()`；L201 `await pageB.goto(\`${BASE}/page?tag=B\`)` |
| A、B **共享同一个 BrowserContext** | L186 `const context = await browser.newContext()`，A/B 均由该 context 派生 → 共享 cookie jar |
| A、B **不共享 sessionStorage** | 两个独立 Page = 两个 top-level browsing context；sessionStorage 按标签页隔离（Web 标准语义），B 的 sessionStorage 为空 |
| 跨标签页各自启动轮换是否测过 | **未测**：`q4-browser-behavior.test.mjs` L138-140 的两个 Page 只用于验证**锁互斥**，两页都存活，没有幂等标识参与 |
| 复制标签页的 sessionStorage 行为是否测过 | **从未测**（属未验证推断） |

**结论**：R1 测的是"**同标签页卸载 + 新标签页启动**"（记 S2），不是"同标签页 reload"（S1）。
把 S2 描述成"同标签页重载"是错误的；本文不这样描述。

---

## 3. sessionStorage 方案是否覆盖 R1 真实场景：**不覆盖**

| 场景 | 覆盖 | 原因 |
|---|---|---|
| S1 同标签页 reload/导航（E.20-N 的原始 Q-4） | ✅ | sessionStorage 跨文档延续 |
| **S2 新标签页（R1 的 B）** | ❌ | 新 tab 的 sessionStorage 为空 → 生成新 id → 服务端视为不同轮换 → 仍 40901 |

所以 R2 中"sessionStorage 版 rotationId 可严格满足不变量 2"的结论**只在 S1 成立**，已在追加章节中降级修正。

---

## 4. 是否覆盖独立标签页：**否**

- 两个独立标签页同时启动轮换：sessionStorage 各自独立 → 幂等键必然不同 → 服务端按"不同 id"处理 → 40901（现有语义不变，未变坏但也没修好）。
- 两个标签页同时**首次初始化**：客户端生成 + localStorage 共享的方案存在 `read→write` 写竞争，可能"双主"（A 写入后被 B 覆盖，A 已用被覆盖的值发请求）→ **只能降概率**。
- 复制标签页：Chrome 克隆 sessionStorage、Firefox 不克隆 → 行为不一致，**未实测**，不能作为设计依据。

---

## 5. rotationId 最终建议

**推荐：服务端在登录时签发 `rotationKey`（128bit，绑定 `family_id`），客户端存 `localStorage`，作为 `X-Rotation-Id` 发送。**

| 维度 | 取值 |
|---|---|
| 作用域 | 会话（family）级；`localStorage` 键带会话命名空间 `jobpilot:rotationKey:<sessionEpoch>` |
| 生命周期 | 登录时签发 → 轮换不更换（与 token 版本无关，幂等键 = `(token_hash, key)`）→ 登出/401 时清除 |
| 覆盖 | **S1 ✅、S2 ✅**（B 从共享 localStorage 读到同一 key） |
| 初始化竞争 | **结构性消除**（只读，不生成） |
| 多用户切换 | 新登录 = 新 key，天然隔离；旧 key 随登出清除 |
| 安全 | 旧 token 无 key 仍 409；超窗仍判 reuse 撤 family；key 不是凭据，不参与认证 |
| 代价 | **需在登录响应新增加性字段**（契约加性变更，需授权） |

**若不允许改登录响应**：退化为"客户端 localStorage 生成 + 写入后回读采纳"，可覆盖绝大多数 S2，但首次初始化双主窗口**无法结构性消除**，只能标"降低概率"。不建议作为最终态。

---

## 6. 服务端幂等剩余安全问题（七问结论）

| # | 问题 | 结论 |
|---|---|---|
| 1 | 同 hash + 同 id | 必须返回**同一后继明文**；不能"再轮换一次"（会让先赢者的 token 失效） |
| 2 | 同 hash + 不同 id | **保持 40901**，不放宽 |
| 3 | 不同 hash + 同 id | 独立记录（键含 hash），互不影响 |
| 4 | 多实例 | 内存 Map 失效；必须落库（V20）。否则只能**声明单实例前提**并强制部署 |
| 5 | 明文暂存 | 仅 10s（不新增窗口）、加密（密钥来自环境变量）或仅内存、**绝不进日志**、无对外读取接口 |
| 6 | 并发单后继 | 现有 `SELECT … FOR UPDATE` 已串行化；幂等记录插入须在**同一事务** + 唯一索引兜底 |
| 7 | 崩溃恢复 | 提交后崩溃 → 记录在、可重放；提交前 → 无记录、旧 token 未消费。**不存在"消费了却没记录"的中间态** |

**未引入 Redis 或任何新基础设施。**

---

## 7. 新增文件与 SHA-256

| 文件 | 说明 | SHA-256 |
|---|---|---|
| `docs/design/E.22-A-R2-cross-document-refresh-coordination-addendum.md` | 新增（设计补充，9 节） | `e44508918319f2c666bf859901d3962e2d29e6f78b20bdd548fc26b063119a7f` |
| `docs/reports/E.22-A-R2-C1-review.md` | 新增（本报告） | `06053e5919562848d62e188922b02a80a63cebbff9279e5db06012dfa6198d31` |
| `docs/reports/E.22-A-R2-design-review.md` | **追加**第 9 节（未删除原文） | `9b26c82f81f0debfff79cfc8aac1856538be259adc229f99af154d45fd393169` |

（哈希见文末 `*.sha256`，生成后回填。）

---

## 8. 生产代码零改动证明

| 文件 | SHA-256（与 E.22-A 结束、R1 结束、R2 结束逐字一致） |
|---|---|
| `web/src/api/sessionRefresh.ts` | `1fd5cc22d542ba2129db47f238eb25753ddf9ec1f8230c3b9966fb89ef014ec7` |
| `web/src/api/auth.ts` | `7df2e30995189cf2d0f0532c23ff8128845e904f64b59c7042493fc792aaf34d` |
| `web/src/api/http.ts` | `89dd034e2efdd2e7d5a2d62015bac8af3f549f0762a121ce9ce6daabb1528d01` |

本阶段仅新增/追加文档；未创建 V20、未改后端、未连库、未启 Docker、未改 `.env.test`、未加依赖、未 commit。

---

## 9. Git 状态

| 项 | 值 |
|---|---|
| 分支 | `HEAD`（仓库 0 commit） |
| 工作区 | `git status --porcelain` = **11 项**未跟踪（与阶段开始一致） |
| 本轮写入 | 仅 `docs/design/*-addendum.md`、`docs/reports/E.22-A-R2-C1-review.md`、`docs/reports/E.22-A-R2-design-review.md`（追加）及其 `.sha256` |

---

## 10. 待人工决策

1. 登录响应新增 `rotationKey` 字段（加性契约变更）是否批准；
2. 多实例下幂等记录落库 + 后继明文加密列（V20）是否可接受，或明确接受"单实例前提"；
3. 复制标签页行为是否需要实测（R3 测试补充）；
4. 是否补 S1（同 tab reload）专测 —— 当前 R1 只覆盖 S2。

**已停止，未进入 R3。**

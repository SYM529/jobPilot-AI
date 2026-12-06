# E.6-B1-b 报告 — 结构化生成接口与服务端确定性组装

日期：2026-11-28 ｜ 前置：E.6-B1-a / a1 / a2 已验收 ｜ 性质：实际代码改造（消除生成器自由文本通道）

## 一、基线与实际代码路径

只读核验确认（改造前）：
- `MaterialGenerator.generate(...)` 返回 `Result(content, bullets)`——**生成器可直接产出入库的自由文本 content**（a2 审计的缺口根源）；
- `MaterialGenerationService.validateResult` B1–B8 为事后校验，非列表自由文本不受约束（a2 六个反例 PASS）；
- refs 从 `result.bullets()` 组装、content 独立——同源靠事后校验；
- 测试基线：生成专项 27 例 + 端点 3 例；后端全量 878。

无背景不一致，未触发"停止局部改造"条件。

## 二、生成器契约改造前后对比

| 维度 | 改造前（B1-a/a1） | 改造后（B1-b） |
|---|---|---|
| 返回类型 | `Result(content, bullets)` | `Selection(orderedClaimIds)` |
| 文本通道 | content 自由文本 + bullet 文本 | **零**（record 组件只有 `orderedClaimIds`，A1 反射测试锁定） |
| Claim 原文 | 由生成器回显（服务端事后等值校验） | **生成器根本接触不到**——服务端从准入结果直接构造 |
| 职责 | 排版 + 文本 + 选择 | 仅槽位选择与确定性排序 |
| 固定文本（标题/称谓/占位/footer） | 生成器渲染 | **服务端组装器持有** |

新契约（`MaterialGenerator.java`）：
- `Slot(claimId, category)`——候选事实槽位，只有身份与类别，无文本；
- `Selection(orderedClaimIds)`——选择结果，服务端逐一校验；
- `selectFacts(kind, slots)`——纯函数；一条事实槽位对应一条 Claim（多 Claim 合并不在本阶段放宽）。

`local-template-v1` 确定性能力保留：`LocalTemplateMaterialGenerator.selectFacts` 按类别固定序（skill→experience→project→education→achievement→certification）+ 类别内 claimId 字典序输出全部候选。

## 三、服务端组装方案

新类 `MaterialContentAssembler`（服务端固定骨架，`MaterialGenerationService` 持有）：
- 输入：kind + jobTitle/company（服务端 DB）+ `StatedFact(claimId, category, text)`——**text 由服务端从已通过 D-1/D-2/pending 准入的 Claim 原文构造**；
- 输出：`Assembled(content, statedClaimIds)`——content 与实际陈述的 claimId 有序集合**由同一份代码路径产出**；
- 固定文本（目标行/类别标题/称谓/开场结尾/占位「（待补充…）」/footer）全部服务端持有，不含任何个人事实。

`MaterialGenerationService.generate` 新流程：上下文加载（40409/40405/40404）→ 可选匹配一致性（42201）→ `factsForGeneration`（D6：空 → 422 42207；内部异常失败关闭）→ 锚点逐字校验（50001 fail-closed）→ 槽位化 → 生成器选择 → **选择校验**（非空/无重复/每个 ID ∈ 服务端分配集合——未知、跨用户、重复、空选择全部 50001 fail-closed）→ 服务端构造 StatedFact → 组装 → 建版本 → refs 从 `statedClaimIds` 构造 → 失败 `removeVersion` 精确补偿（suppressed 保留）。

## 四、四种 kind 的模板行为（全部迁入服务端）

| kind | 骨架 | 事实 |
|---|---|---|
| RESUME | 目标行 → 类别【标题】→ 缺失类别占位行 → footer | 全量选择，按类别分组 |
| COVER | 称谓 → 开场段 → 结尾段 → footer | 全量 `- ` 行 |
| GREETING | 问候 + 首条事实内联 + 「另有 N 项」计数 → footer | **仅首条**（stated 同源） |
| REPLY | 开场段 → 结尾段 → footer | 全量 `- ` 行 |

四 kind 骨架回归测试锁定（C25）；输出意图与改造前一致。

## 五、Claim 校验与 D-1/D-2/pending_identity 兼容性

- 事实获取完全复用 `ClaimService.factsForGeneration`（零重复实现、零弱化）：D-1 同族最新 verified 不回退、D-2 陈述画像、pending_identity 整族排除全部既有裁决（B12/B13 测试保持）；
- 生成器选择的每个 Claim ID 必须在本次服务端分配集合内——未知（A4）、跨用户（A5）、重复（A6）、空（附加）全部 fail-closed；
- 简历摘录锚点逐字校验保持（摘录与原文不符 → 50001）；user_statement 由服务端构造文本，结构性不可能携带简历锚点（B11）。

## 六、content 与 refs 同源证明

**构造级保证**（不再是事后校验）：
1. refs 的唯一输入是 `assembler.assemble(...)` 返回的 `statedClaimIds`——与 content 由同一方法、同一份数据产出；
2. 占位行不进入 `statedClaimIds`（B14 组装器直测）；
3. GREETING 的 stated 只含首条事实（与 content 陈述一致，修复 a2 发现的"引用比陈述多"脱节）；
4. 测试 B15+B16 双向锁定：content 每个事实行 ∈ refs 对应 Claim 原文、refs 每个 Claim 原文 ∈ content，且数量相等。

## 七、失败补偿验证

调用顺序与补偿原则保持：版本创建失败 → 原始异常传播、零 refs（C19）；refs 失败 → `removeVersion` 精确移除本次版本（C20）；补偿失败 → 原始异常为主、suppressed 附加（C21）；无可用事实 → 422 零版本（C17）；内部异常不伪装 422（C18）。

## 八、测试统计（真实）

| 范围 | 结果 |
|---|---|
| `MaterialGenerationServiceTest`（重写） | **27 = 27 通过 + 0 FAIL**：A 组 5（契约反射/服务端构造文本/未知/跨用户/重复）+ B 组 5（逐行来源审计/陈述无锚点/pending/D-1/占位）+ B15+B16 同源 + C 组 9（D6/内部异常/版本失败/refs 补偿/suppressed/不继承/历史不变/状态不变/四 kind 回归）+ 既有语义 7（generator 标识/确定性/锚点失败/选择异常/空选择/跨用户/匹配一致性） |
| 申请模块合计 | **72 = 72 通过 + 0 FAIL**（生成 27 + 端点 10 + 服务 18 + 一致性 14 + 迁移 3） |
| 后端全量 `mvnw test` | **878 = 830 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，数据库未连接，单列不归因本阶段） |
| 前端 / AI 服务 | 未改动（不适用） |

提示词测试要求 1–25 语义全部覆盖（其中 7–10 以"逐行来源审计"方式证明——编造内容在结构上不可能，而非事后拒绝）。

## 九、备份路径及哈希对账

- 备份：`backups/E6-B1b-20261128T2205Z/`（5 文件 + SHA256SUMS，未覆盖历史备份）；
- 修改后哈希（前 16 位）：
  - `MaterialGenerator.java` `ef51e376…`（原 `d6da8844…`）
  - `LocalTemplateMaterialGenerator.java` `b4e4a107…`（原 `43fd2b0b…`）
  - `MaterialGenerationService.java` `e070aff0…`（原 `bddc9d66…`）
  - `MaterialContentAssembler.java` `b2abecd2…`（**新增**）
  - `MaterialGenerationServiceTest.java` `4dfcdfba…`（原 `df876c9f…`）
  - `ApplicationEndpointTest.java` `b793ddac…` = 基线一致（**未修改**，端点断言与新契约兼容）

## 十、未解决风险

1. 跨 Store commit 时点失败窗口（DB 申请 vs 内存版本/引用）——延续 E.6-A1 如实声明；
2. 生成器选择子集的自由度：当前本地模板恒选全量；真实模型若选择子集，RESUME 占位语义（"没选" vs "没有"）需届时裁决；
3. 合并多条 Claim 为一条陈述仍不支持（保持一条槽位一条 Claim）；
4. JDBC BLOCKED 与既有 `contextLoads` error 延续既往口径。

## 十一、是否建议代码阶段通过

**建议通过**。生成器自由文本通道已由 record 类型系统结构性消除（非事后校验）；content 全文事实边界由服务端固定骨架构造保证（a2 的 6 个反例在结构上不可能再造出）；content 与 refs 构造级同源；D-1/D-2/pending、D6/D8、四 kind 输出意图、补偿语义全部保持；72 例申请模块测试 + 后端全量通过。

**完成后停止，等待人工验收，不进入 E.6-B1-c 或真实模型接入。**

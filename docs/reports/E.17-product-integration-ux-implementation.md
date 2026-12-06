# E.17 — JobPilot Product Integration & UX 实施报告

- 阶段：E.17（产品整体整合与体验完善）
- 执行时间：2026-11-30 22:38–22:50（GMT+8）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`
- 执行策略：最小只读基线核验 → 完整备份 → 直接实施安全整合 → 测试 → 冻结审计 → 报告 → 停止

---

## 1. 阶段结论

| 项 | 结论 |
|---|---|
| 总体判定 | **PASS（有限范围）** —— 所有已识别、无需数据库/业务裁决的整合缺陷均已修复并验证 |
| 实际完成 | 全局导航补齐 7 个工作区并统一选中态；Dashboard 补材料/申请入口与可点击统计卡；工作流文案延伸到材料→审批→人工外部投递→跟踪；审批状态术语统一；移除过时开发标记；跨页上下文复核无需改动 |
| 未完成（有因） | Dashboard 材料/申请"精确总数"聚合需扩展只读 API 语义，留作业务裁决；结构化面试/反馈/提醒无数据模型（E.16 已登记）；浏览器交互验证 NOT_RUN；真实库测试 BLOCKED |
| 是否建议关闭 E.17 | **建议关闭**：本阶段目标（连贯、可理解、可导航的产品体验）已在冻结边界内达成；剩余项均需独立决策或外部验证环境，不应在 E.17 内擅自推进 |

## 2. 基线

- 核验时间：22:38–22:45，只读，报告 `docs/reports/E.17-phase0-baseline.md`
- Git：`main`、0 提交、10 项未跟踪（与 E.16 交付一致），保留了本轮之外所有已有工作区修改
- 修改前测试基线：后端 1187 运行 / 1110 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED（107 类）；前端 `vue-tsc` + `build` 通过
- 实际检查：`router/index.ts`、`App.vue`、`HomeView.vue`、`ApplicationsView.vue`、`ApplicationDetailView.vue`、`JobsView.vue`、`JobDetailView.vue`、`ResumesView.vue`、`MatchesView.vue`、`ClaimsView.vue`、`api/applications.ts`、`api/approvals.ts`、`api/claims.ts`；后端只读确认各工作区 API 仍存在（Dashboard Summary / Jobs / Resumes / Claims / Matching / Materials Overview / Applications / Timeline / Approval）
- 实测问题 P-1～P-7 见基线报告 §2；均为前端展示/文案层，不涉及业务语义或权限

## 3. 工作流整合

| 路径 | 整合结果 |
|---|---|
| Dashboard → Jobs | 侧栏"职位管理"入口补齐并保持工作流首位；Dashboard 4 个职位相关统计卡（总数/进行中/已有匹配/高匹配）现可点击进入职位管理或匹配页；最近职位项保留 `/jobs/:id` 深链 |
| Jobs → Resumes / Matching | 侧栏简历/匹配入口按工作流顺序排列；JobDetail 已有"去发起匹配"与 by-job 幂等材料入口（无需改动）；Dashboard 工作区卡补 `/materials`、`/applications` |
| Resumes → Claims | 保持既有 `ResumesView → /claims?resumeVersionId=…`，且 `ClaimsView` 已通过 `watch(route.query.resumeVersionId)` 消费该上下文（只读复核确认，无需改动） |
| Matching → Materials | 侧栏补 `/matches`、`/materials` 入口；MatchesView 已有 by-job 幂等"进入该职位的材料工作区"（E.15/E.16 已实现，无需改动）；Dashboard 工作流文案明确"从匹配结果进入申请材料" |
| Materials → Approval | 侧栏"求职材料"入口指向 `/materials`（与 `/applications` 别名共用组件但语义分别高亮）；ApplicationDetail 已有审批前核对区与 ApprovalPanel；术语统一后 `voided` 在审批面板与材料列表同为"已作废" |
| Applications → Timeline | 侧栏入口文案由"投递记录"改为"申请跟踪"，与 E.16 能力一致；详情时间线、用户报告入口、四类状态区分保持 E.16 实现；Dashboard"待处理材料"卡可点击进入申请跟踪 |

**边界声明**：所有导航与文案均明示"人工操作 · 不自动投递"；材料批准 ≠ 已投递；用户自述 ≠ 平台验证。未新增任何自动登录/投递/发消息行为。

## 4. 文件变更清单

| 文件 | 状态 | 变更原因 | 核心改动 | BEFORE SHA-256 | AFTER SHA-256 | 备份路径 |
|---|---|---|---|---|---|---|
| `web/src/App.vue` | 修改 | P-1/P-2/P-3 | NAV_ITEMS 补齐 `/matches`、`/materials` 并按工作流排序；`activeMenu` 前缀归一（详情路由高亮）；顶栏过时标记改为"人工操作 · 不自动投递"并窄屏隐藏 | `8d313c2b796212e7aa4655f67c9567c84e5c8862ce3ce86f9df678d7877b95a9` | `eb416e0890a0670b…` | `backups/E17-20261130T144025Z/web/App.vue` |
| `web/src/views/HomeView.vue` | 修改 | P-4/P-5/P-7 | 工作流卡 +2（求职材料/申请跟踪，count=null 不编造）；统计卡可点击（键盘可达）指向对应工作区；核心工作流补材料→审批→人工外部投递→跟踪；最近匹配明示点击目标 | `881bb7bb07e0dcf2fd143122b2cf82da30c3d0c99e34222800a5f575b0ecfcbb` | `ad1f3e894254e6bd…` | `backups/E17-20261130T144025Z/web/views/HomeView.vue` |
| `web/src/api/approvals.ts` | 修改 | P-6 | `approvalStatusLabels.voided` 与 40910 文案统一为"已作废"（与 `materialApprovalText` 一致）；consumed 文案统一"已消费" | `69941909cd43627492edf1dbf4dbd15ca33b57211982ca39a9033a44913c0987` | `b726c9dd4460d221…` | `backups/E17-20261130T144025Z/web/api/approvals.ts` |
| `docs/reports/E.17-phase0-baseline.md` | 新增 | 阶段一交付 | 路由/入口/问题/改进项/测试基线 | — | 文件见仓库 | 新文件无需 BEFORE |
| `docs/reports/E.17-product-integration-ux-implementation.md` | 新增 | 阶段六交付 | 本报告 | — | 文件见仓库 | 新文件无需 BEFORE |

**备份完整性**：目录 `backups/E17-20261130T144025Z/`，`manifest.txt` 记录 3 个文件的原始路径 / 备份路径 / BEFORE SHA-256 / 行尾（全部 LF）；备份在**任何修改之前**创建，未覆盖其他阶段备份。

**行尾核验**：3 个修改文件 BEFORE/AFTER 均为 LF，diff 按 `diff --strip-trailing-cr` 统计为 App.vue 44 行 / HomeView.vue 56 行 / approvals.ts 8 行，均为纯内容改动，无整文件行尾漂移。

## 5. 测试报告

| 命令 | 退出码 | 结果 |
|---|---|---|
| `cd jobpilot/server && mvn -q test` | 0 | 107 个 Surefire XML：tests=**1187**，PASS=**1110**，FAIL=**0**，ERROR=**0**，SKIPPED=**77**；与 E.16 基线完全一致（本阶段未改后端，无回归） |
| `cd jobpilot/web && npx vue-tsc --noEmit` | 0 | 无类型错误 |
| `cd jobpilot/web && npm run build` | 0 | `✓ built in 1.81s`；仅有既有 chunk>500kB 提示（非错误） |

分类统计（不得混算）：

| 分类 | 数值 / 说明 |
|---|---|
| PASS | 后端 1110；前端类型检查 + 构建 2 项 |
| FAIL | 0 |
| ERROR | 0 |
| SKIPPED | 77（真实库用例，与 BLOCKED 同一批，不重复计入总数） |
| BLOCKED | **本阶段未授权启动 Docker 或连接数据库** —— 77 例真实 JDBC 用例 |
| NOT_RUN | 浏览器交互（导航高亮、卡片点击、时间线渲染、撤回确认弹窗）—— 无浏览器自动化框架且禁止新增依赖；项目未配置前端自动化测试 |

测试报告路径：`server/target/surefire-reports/TEST-*.xml`（107 文件）。日志中出现的 `ERROR ... /api/v1/_probe/boom`、`resume storage unavailable` 为既有测试故意触发的错误路径日志，不是测试失败（exit 0、XML failures/errors 均为 0）。

## 6. 冻结约束核验

| 项 | 结果 |
|---|---|
| V1–V18 | **18/18 SHA-256 MATCH**（脚本逐文件比对 matched=18 / mismatched=0） |
| V19 | 未创建（迁移目录 18 个 `V*.sql`） |
| ADR-001/002/003 | mtime 2026-11-23，未修改；未擅自修改 ADR-004 |
| 数据库 / Docker | 未启动容器、未连接 MySQL、未执行 SQL/Flyway/迁移 |
| 业务状态与错误码 | 未新增状态枚举/错误码；仅前端展示文案统一（`voided`→"已作废"，不改后端值 `voided`） |
| Approval / Claim / Matching / Application | 后端零改动；content_hash、单次消费、pending_identity、五类 verdict、E.16 报告语义全部未变 |
| 用户隔离 | 未改任何服务端鉴权/租户逻辑；导航仅使用既有路由，无客户端 userId |
| 自动投递边界 | 未新增自动登录/投递/发消息；顶栏明示"人工操作 · 不自动投递"；Dashboard 工作流明确用户自行外部投递 |
| 依赖 | `server/pom.xml`（mtime 2026-11-29）、`web/package.json`（mtime 2026-11-23）未改；无 Redis/MQ/LangGraph |
| 持久化模式 | `app.persistence.mode: memory` 未改；`persistence=in_memory`/`reliable=false` 标注未改 |
| Git | `main`、0 commits、10 项未跟踪；未 add/commit/push；未清理或回滚其他阶段修改 |
| 备份 | 修改前完成，manifest 齐全，BEFORE/AFTER SHA-256 与 diff 均可复现 |

## 7. 遗留问题

### 7.1 本阶段可修复但未完成
- 无（已识别的 P-1～P-7 全部修复并通过构建/类型检查）。

### 7.2 需要业务裁决
- **Dashboard 精确聚合总数**：材料数量、申请总数、待审批数需要新的只读聚合 total 字段或额外查询；`/materials/overview` 当前只返回分页列表，扩展其契约属语义变更，本阶段选择显示"—"并在卡片说明，不编造数字。
- **五类 Verdict / Claim 状态文案跨页统一**：现有 MatchesView 与 ClaimsView 各自维护映射表，文案语义已保持一致（5 类 verdict、pending_identity 均明确区分）；若要求收敛为共享常量模块，属跨页重构，本阶段未做（避免无关重构）。
- `user_action_required` 流转、`reviewed` 写入（E.16 已登记 D-3）。

### 7.3 需要真实数据库验证
- 77 例 JDBC 用例（含 E.16 新增的 `JdbcApplicationProgressAuditLog` INSERT/JSON 往返与条件 UPDATE 行锁行为）。
- Dashboard 统计卡与筛选条件在真实数据下的行为。

### 7.4 需要浏览器人工验证
- 侧栏在 `/jobs/5`、`/applications/3`、`/materials` 下的高亮实际渲染；窄屏抽屉展开/收起。
- Dashboard 统计卡点击与键盘可达性（Enter）；工作流卡与最近列表的跳转。
- 术语统一后的实际展示（审批面板"已作废"、材料列表"已作废"）。

### 7.5 后续阶段建议
- 若后续授权"只读聚合扩展"，优先为 `/materials/overview` 增加 total 元数据（不改变现有列表项语义），再让 Dashboard 展示真实材料/申请总数。
- 若需要结构化面试/反馈/跟进提醒，先完成数据模型裁决与迁移授权，不在 UI 阶段倒逼模型。

---

## 停止条件确认

- E.17 已完成并**停止**；未开始 E.18。
- 未启动 Docker、未连数据库、未执行 SQL/Flyway、未改业务语义/错误码/持久化、未提交 Git。
- 交付物：可运行前端（类型检查 + 构建通过）、未改动的后端（1187 例无回归）、阶段零基线报告、本实施报告与完整 BEFORE 备份/manifest。

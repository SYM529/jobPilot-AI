# E.17 阶段零：产品整合与体验 — 最小只读基线报告

- 核验时间：2026-11-30 22:38–22:45（GMT+8）
- 性质：只读核验，未修改任何文件
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交，10 项未跟踪）
- 测试基线（E.16 交付值，未重跑）：后端 1187 运行 / 1110 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED（107 类）；前端 `vue-tsc --noEmit` 与 `npm run build` 通过
- 无法运行：真实数据库用例（BLOCKED，未授权 Docker/MySQL）；浏览器自动化（NOT_RUN，无框架，不新增依赖）

---

## 1. 实际检查的路由与工作区入口

`web/src/router/index.ts`：`/`（alias `/dashboard`）、`/jobs`、`/jobs/:jobId`、`/resumes`、`/resumes/:resumeId`、`/matches`、`/claims`、`/applications`（alias `/materials`）、`/applications/:applicationId`、`/profile`、`/settings`。

`web/src/App.vue` 侧栏 `NAV_ITEMS`：`/`、`/profile`、`/resumes`、`/jobs`、`/claims`、`/applications`、`/settings`（7 项）。

**七个主要工作区**（任务 §5.1）与侧栏对照：

| 工作区 | 路由是否存在 | 侧栏入口 |
|---|---|---|
| Dashboard | `/` | 有（标签"概览"，与页面标题"JobPilot AI 工作台"不一致） |
| Jobs | `/jobs` | 有 |
| Resumes | `/resumes` | 有 |
| Claims | `/claims` | 有（标签"事实库"） |
| **Matching** | `/matches` | **缺失** |
| **Materials** | `/materials` | **缺失** |
| Applications | `/applications` | 有（标签"投递记录"，与 E.16 跟踪语义不一致） |

工作流顺序也不符合建议顺序（当前把个人资料/设置插在工作区之间）。

## 2. 已发现的整合问题（均为实测，非推断）

| 编号 | 问题表现 | 根因 | 涉及文件 |
|---|---|---|---|
| P-1 | Matching / Materials 无侧栏入口 | `NAV_ITEMS` 未包含 `/matches`、`/materials` | `App.vue` |
| P-2 | 进入详情页（`/jobs/5`、`/applications/3`、`/resumes/2`）侧栏不高亮 | `activeMenu = route.path` 精确匹配，无前缀归一 | `App.vue` |
| P-3 | 顶栏仍显示开发阶段标签"E.2-A 基础设施" | 历史调试标记未随产品化清理 | `App.vue` |
| P-4 | Dashboard 工作流卡只有简历/事实/职位/匹配四项，缺 Materials / Applications；职位概览的"待处理材料"数字不可点击 | `workflowCards` 固定四项；统计卡仅展示数字 | `HomeView.vue` |
| P-5 | "核心工作流"步骤只到"审查报告"，缺材料 → 审批 → 用户自行外部投递 → 申请跟踪 | 文案停留在 E.5 阶段 | `HomeView.vue` |
| P-6 | 同一审批状态 `voided` 在审批面板显示"已撤销"、在材料列表显示"已作废" | `api/approvals.ts` 与 `api/applications.ts` 各自独立映射 | `api/approvals.ts` |
| P-7 | Dashboard"最近匹配结果"点击跳到职位详情，但列表项没有说明 | 复用 `/jobs/:id` 深链是合理行为，只是文案未明示 | `HomeView.vue` |

## 3. 可直接实施的安全改进（不依赖数据库）

1. `App.vue`：补齐 7 个工作区入口并按工作流排序；`activeMenu` 前缀归一（详情路由高亮对应工作区，`/materials` 别名高亮材料项）；移除过时阶段标签；保留窄屏抽屉与既有辅助入口（个人资料、设置）。
2. `HomeView.vue`：工作流卡补 Materials / Applications（无可靠 total 的卡显示"—"并说明含义，**不编造数字**）；统计卡点击进入对应工作区（Jobs/Matches/Applications；JobsView 与 MatchesView 不支持 query 筛选，故不传无效参数）；工作流步骤补材料→审批→人工外部投递→跟踪；最近匹配项明示"打开对应职位详情"。
3. `api/approvals.ts`：`voided` 文案统一为"已作废"，并同步错误提示文案。
4. 上下文传递复核：`ResumesView → Claims` 已传 `resumeVersionId` 且 `ClaimsView` 已消费（watch route.query）；`JobDetailView / MatchesView / JobsView → Application` 均已走 by-job 幂等入口——**无需改动**。

## 4. 需要业务裁决或数据库支持（本阶段不做）

- Dashboard 若要显示"材料数量/审批中数量/已投递数量"的精确聚合总数：现有 `/materials/overview` 是分页列表，无 total 字段；新增 total 会扩展只读 API 语义，需单独裁决（本阶段不编造，显示"—"）。
- 结构化面试/反馈/提醒：无数据模型（E.16 已登记 D-2）。
- `user_action_required` 流转、`reviewed` 写入：属业务语义/审批模块改动（E.16 已登记 D-3）。

## 5. 冻结边界

V1–V18 18/18 MATCH、无 V19、ADR 未改、`persistence=memory` 未改、Git 0 commits；本阶段改动范围仅限前端展示与文案（除新增测试外不触碰后端业务规则）。

---

核验完成，未发现安全阻断项。按任务要求直接进入备份与实施。

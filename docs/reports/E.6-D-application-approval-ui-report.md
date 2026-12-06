# E.6-D 报告 — 申请管理与人工审批前端闭环

日期：2026-11-29 ｜ 性质：前端实施（接真实后端 API）｜ 前置：E.6-C / E.6-C1 已验收

## 一、最小基线核验（只读）

| 项 | 实际状态 |
|---|---|
| 申请列表页 | `ApplicationsView.vue`（E.6-A，真实加载/空态/失败态、40908 跳转） |
| 申请详情页 | `ApplicationDetailView.vue`（323 行）：材料类型切换、编辑追加版本、历史版本只读、引用快照、`versionHistoryLostLikely` 提示 |
| 后端审批路由 | `POST/GET /api/v1/applications/{id}/approvals`、`GET /api/v1/approvals/{id}`、`GET .../audit`、`POST .../void`、`POST .../consume` |
| 审批 DTO | 视图：`id/applicationId/applicationVersionId/contentType/versionNo/contentHash/status/approvedAt/consumedAt/expiresAt/createdAt/persistence/reliable/notice`；审计：`sequence/action/entityType/entityId/contentHash/at/reason` |
| 错误码 | 40411 / 40910 / 42208 / 42209 / 42210 / 40001 / 40409 |
| 可靠性 | 响应体 `persistence=in_memory`、`reliable=false`、notice；响应头 `X-JobPilot-Approval-Persistence` / `X-JobPilot-Approval-Reliable`（E.6-C1） |
| 前端请求封装 | `api/http.ts`：统一 axios 实例 + `ApiError`（`code/httpStatus/requestId`），无硬编码域名 |
| 前端测试框架 | **无**（`package.json` 只有 vue-tsc/vite，无 vitest/jest）→ 组件测试见 BLOCKED |

核验完成，无阻断（除测试框架），直接实施。

## 二、实施内容

### 2.1 新增 `web/src/api/approvals.ts`
- 类型：`ApprovalView`、`ApprovalAuditEntry`（与后端字段逐一对应）；
- 方法：`listApprovals` / `approveVersion` / `voidApproval` / `listApprovalAudit`；
- **未实现 `consume`**（系统无投递能力，暴露该按钮属于禁止项）；
- `approvalErrorText`：仅做展示层映射（40910/42208/42209/42210/40411/40409/40001），不改后端语义；
- 可靠性头常量（供后续统一横幅使用）。

### 2.2 新增 `web/src/components/ApprovalPanel.vue`（审批区域组件）
覆盖提示词第二节 1–8：

| 要求 | 实现 |
|---|---|
| ① 展示材料类型/当前版本/状态/绑定版本与有效性 | 卡片头显示当前 kind；表格列：材料类型、绑定版本（`vN` + 「当前/旧版本」标签）、状态（approved/voided/consumed → 已批准/已撤销/已使用）、内容哈希前缀、有效期（空=不自动过期）、批准时间、「可授权当前内容？」（是 / 否：已被当前版本取代） |
| ② 主动批准当前版本 | 「批准当前版本 vN」按钮：仅当该 kind 有版本且当前版本无有效批准时可用；调用 `POST /applications/{id}/approvals`（哈希由服务端取，前端不传） |
| ③ 撤销未消费批准 | 行内「撤销」（仅 `status=approved` 可见），调用 `POST /approvals/{id}/void` |
| ④ 审批历史 + 审计公开字段 | 表格 + 「审计」对话框（序号/动作/时间/原因/哈希前缀；明确标注"不含材料正文"） |
| ⑤ 版本更新后旧审批失效提示 | 顶部 warning：`有 N 条批准已绑定在旧版本上` + 「旧审批不能授权新版本，请重新批准当前版本」；行内「否：已被当前版本取代」（由 `versions` prop 派生，材料编辑产生新版本后自动更新） |
| ⑥ 真实 API | 全部经 `api/approvals.ts`；无模拟数据（自检 grep 通过） |
| ⑦ 失败保留状态、无乐观更新 | 批准/撤销仅以服务器返回记录为准，成功后 `load()` 重取；失败只显示错误提示，列表与表单状态原样保留；加载失败不清空成"没有审批" |
| ⑧ 防重复点击 | `busyKey` 单一在途标记（`'approve'` 或 `'void-<id>'`）：在途期间所有操作按钮 disabled + loading |

### 2.3 详情页接入
`ApplicationDetailView.vue` 在「申请材料」卡之后插入 `<ApprovalPanel :application-id :versions :kind="editKind" />`——切换材料类型时审批区域自动跟随（当前版本、旧审批失效判断均由 props 派生）。

### 2.4 风险提示（第三节，逐条落实）
当 `persistence=in_memory` 或 `reliable=false`（列表为空时按已知契约同样提示）显示 warning alert（醒目但不过度夸张）：
- 审批记录与审计日志均未落库：**服务重启后可能全部丢失**（approvals 表未建，Q-17/Q-18 阻断）；
- **不能作为真实投递的可靠授权依据**，系统尚不具备投递能力；
- **批准不等于已投递**：只记录"你同意这份材料"，不会发送到任何平台。

同时：批准成功提示语内含"批准不等于已投递，且记录保存在服务内存中"；无任何文案把内存审批表述为持久化或已投递。

## 三、测试与验证（真实）

| 项 | 结果 |
|---|---|
| `npm run typecheck`（vue-tsc） | **EXIT=0** |
| `npm run build`（vue-tsc + vite build） | **EXIT=0**（仅既有 chunk>500kB 提示，非错误） |
| 禁止项静态自检 | PASS：无 `consume` API 调用（仅注释/状态文案）；无硬编码 URL/域名；无 mock/fixture 数据；无投递/发送调用 |
| 后端回归（未改后端） | **39 = 39 通过**：`ApprovalServiceTest` 17、`ApprovalEndpointTest` 12、`ApplicationEndpointTest` 10 |
| 前端组件测试 / API 交互测试 | **BLOCKED**：项目无测试框架（无 vitest/jest/@vue/test-utils），且本阶段禁止安装依赖——无法新增组件测试；已用 typecheck + build + 静态自检替代，并在本报告如实登记该缺口 |
| 真实浏览器交互验证（批准/撤销/错误提示/警告） | **NOT_RUN**：需启动后端（依赖 MySQL 数据源，本阶段不连库）与交互式浏览器，未执行；UI 逻辑按 API 契约静态核对 |

## 四、工程边界确认
- 未实现自动投递/发送/登录;未提供"消费审批"按钮（后端也无调用方）；
- 未改后端审批状态机、语义、错误码与全局 `ApiResponse`；
- 未裁决 Q-17/Q-18/Q-19/Q-20；未修改 ADR/冻结 DDL/迁移；未执行 SQL、未连库、未启 Docker；未安装/升级依赖；
- 未把内存审批展示为持久化审批或已完成投递。

## 五、备份与 SHA-256

备份：`backups/E6-D-20261129T1605Z/`（`ApplicationDetailView.vue` + SHA256SUMS）

| 文件 | 修改后（前 16 位） | 基线（前 16 位） | 状态 |
|---|---|---|---|
| `web/src/views/ApplicationDetailView.vue` | `89ca40d2…` | `73c1a8fe…` | 修改（接入审批区域） |
| `web/src/components/ApprovalPanel.vue` | `d9abaa8d…` | — | **新增** |
| `web/src/api/approvals.ts` | `69941909…` | — | **新增** |

## 六、未完成 / 阻塞项（如实）

| 项 | 状态 | 原因 |
|---|---|---|
| 审批区域组件测试、API 交互测试 | **BLOCKED** | 无前端测试框架；禁止新增依赖。建议后续单独裁决引入 vitest + @vue/test-utils |
| 真实浏览器端到端验证（批准→刷新→撤销→重启后丢失） | **NOT_RUN** | 需要运行后端（MySQL 数据源）与浏览器；本阶段不连库 |
| 审批有效期输入（`expiresAt`） | 未提供 | 后端支持 `null=不自动过期`；当前审批不持久化、无执行，UI 提供有效期收益极低，且易暗示"长期有效授权"——留待执行阶段再设计 |
| 审批响应头（`X-JobPilot-Approval-*`）前端读取 | 未使用 | 页面已用响应体 `persistence/reliable/notice`（更直接）；头为其他调用方/网关预留 |

## 七、结论
申请详情页的人工审批可视化闭环已完成：真实 API 驱动、批准/撤销/审计可用、无消费与投递入口、可靠性风险按四条要求醒目展示、无乐观更新与重复提交。typecheck/build 通过，后端 39 例回归通过。**建议验收通过**；组件测试与端到端浏览器验证如实标 BLOCKED/NOT_RUN，依赖测试框架与运行环境裁决。

**完成后停止，未启动下一阶段。**

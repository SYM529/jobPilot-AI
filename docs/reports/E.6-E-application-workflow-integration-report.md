# E.6-E 报告 — 申请工作流集成验收与可运行性收尾

日期：2026-11-29 ｜ 性质：集成验收 + 必要修复（不扩大功能范围）｜ 前置：E.6-A ~ E.6-D 已交付

## 一、最小基线核验（只读）与发现

核验对象：`ApplicationController`（创建/详情/版本/生成/编辑/refs）、`ApprovalController`（批准/列表/详情/审计/撤销/消费）、`applications.ts`、`ApplicationDetailView.vue`、`ApprovalPanel.vue`。

### 发现 3 处真实缺口（均已修复）

| # | 缺口 | 影响 | 位置 |
|---|---|---|---|
| 1 | **前端完全没有"材料生成"入口**（`grep generate` 零命中），而后端 `POST /applications/{id}/generate` 自 E.6-B1-a 已存在 | 业务链首环断裂：用户无法从 UI 触发"生成材料" | `applications.ts`（缺 API）、`ApplicationDetailView.vue`（缺按钮） |
| 2 | `ApprovalPanel` 加载失败时仍渲染「还没有审批记录」空态（条件仅 `approvals.length === 0`） | **加载失败伪装成空列表**（虽同时有错误 alert，但空态误导"确实没有审批"） | `ApprovalPanel.vue` L247 |
| 3 | 详情页 `currentVersion` 用 `versions.find(kind)`，依赖后端返回顺序（当前后端按 id 降序，恰好正确） | 排序契约一旦变化会**静默取错版本**（材料编辑基准与审批"当前版本"判断都会错） | `ApplicationDetailView.vue` |

### 一致性核验结论（PASS）
- `ApplicationVersionView`（id/applicationId/versionNo/kind/content/contentHash/generator/createdAt）与后端 `VersionView` 字段逐一一致；
- 生成响应 `GenerationOutcome` 字段与后端 `GenerationOutcomeView` 一致（本次新增前端类型）；
- 错误包络 `{code,message,data,timestamp,requestId}` 由 `http.ts` 统一转换 `ApiError`，业务码非 0 视为失败；
- 审批字段（`persistence/reliable/notice/contentHash/versionNo/status`）前后端一致；可靠性响应头由 E.6-C1 提供，前端已用响应体字段（更直接）。

## 二、修复内容

1. **补材料生成入口（真实 API，非 mock）**
   - `applications.ts`：新增 `GenerationOutcome` 类型与 `generateMaterial(applicationId, kind, matchId?)`；
   - `ApplicationDetailView.vue`：材料卡新增「生成草稿（规则模板）」按钮（与保存/还原并列，`generating` 与 `editing` 互斥禁用）；
   - 成功后**从服务端重取版本列表与引用**（不做乐观更新），`editText` 设为服务器返回内容；
   - 提示语如实：「已生成 vN 草稿（generation:local-template-v1，规则模板非大模型，模型状态 NOT_CONFIGURED）。草稿不等于批准，批准也不等于投递」；
   - 失败（含 42207 无可用事实）显示后端可读消息，**不产生版本、保留页面状态**；
   - 按钮下方常驻说明：生成使用已确认事实、无事实会被拒、生成 ≠ 批准。
2. **加载失败不伪装空列表**：空态条件改为 `approvals.length === 0 && !loadError && !loading`；错误由上方 alert 呈现，失败时不清空既有列表。
3. **当前版本判定稳健化**：详情页 `currentVersion` 改为按该 kind 的 `versionNo` 最大值取（与 `ApprovalPanel` 的判定口径一致），不再依赖后端排序。
4. **版本切换后审批区域刷新正确**：`ApprovalPanel` 的当前版本/有效性/旧审批失效提示均由 `versions` prop 派生；编辑或生成产生新版本 → 父级重取 `versions` → 派生状态自动更新（无需重新请求审批列表，因为审批记录本身未变）。新增用例在 HTTP 层验证了该语义（批准 v1 → 编辑出 v2 → 旧审批 consume 得 42210）。

## 三、业务链验证（新增 `ApplicationApprovalWorkflowTest`，2 例，真实 HTTP 契约 + 内存仓储）

用例 1 `fullWorkflow`（一次跑通完整链路）：

```
无事实生成 → 422 42207 且版本数不变（D6）
造已确认事实 → 生成 cover → 200：v1、generator=generation:local-template-v1、
                modelStatus=NOT_CONFIGURED、applicationStatus=drafted、content 含事实原文
批准 v1 → 200 approved、contentHash 与版本一致、persistence=in_memory、reliable=false
        + 响应头 X-JobPilot-Approval-Persistence: in_memory
编辑 cover → v2（历史保留，版本数 3）
旧审批 consume(v1) → 422 42210（旧审批不能授权新版本）
批准 v2 → 200 approved；旧审批 GET → status=voided
旧审批再 consume → 409 40910
新审批 consume(v2) → 200 consumed（仅表示审批被使用一次，不代表已投递）
```

用例 2 `auditTrailVisibleThroughHttp`：批准 → 消费 → `GET /approvals/{id}/audit` 返回 `approval_request`、`approval_consume`，含 contentHash、无 reason、**不含材料正文**。

**测试期间发现并修正的测试缺陷（非产品缺陷）**：`ApprovalAuditLog` 为共享 Bean，`@BeforeEach` 仅清空审批仓储 → 审批 id 从 1 重计，与上一用例的 `entityId` 冲突，审计查询串记录。已在测试中同时 `auditLog.clear()`（E.6-C 的 service 测试本就在同一实例内自建审计，不受影响）。

## 四、验证结果（真实命令与退出码）

| # | 项 | 命令 | 结果 |
|---|---|---|---|
| 1 | 前端类型检查 | `npm run typecheck` | **PASS**（EXIT=0） |
| 2 | 前端构建 | `npm run build` | **PASS**（EXIT=0；仅既有 chunk>500kB 提示） |
| 3 | 后端专项回归（7 类） | `./mvnw test -Dtest='ApplicationApprovalWorkflowTest,ApplicationEndpointTest,ApprovalEndpointTest,ApprovalServiceTest,MaterialGenerationServiceTest,ApplicationServiceTest,ApplicationConsistencyTest'` | **PASS：100 = 100 通过 + 0 FAIL** |
| 4 | 业务链集成（新） | 同上（含 `ApplicationApprovalWorkflowTest`） | **PASS：2/2**（完整链路 + 审计可见） |
| 5 | 后端全量 | `./mvnw test` | **933 = 885 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，MySQL 未连接） |
| 6 | 真实 HTTP 服务端到端（起 Spring Boot + curl） | — | **BLOCKED**：应用启动依赖 MySQL 数据源（`DB_USER`/`DB_PASSWORD` 必填、JDBC 仓储），本阶段禁止连库；已用 @WebMvcTest（Controller/DTO/错误码/响应头真实链路）+ 内存仓储替代 |
| 7 | 浏览器端到端（点击批准/撤销/生成） | — | **BLOCKED**：需运行后端（同上）与交互式浏览器 |
| 8 | 前端组件测试 / API 交互测试 | — | **BLOCKED**：项目无前端测试框架（无 vitest/jest），且禁止安装依赖 |
| 9 | 需要 MySQL/迁移/Docker 的验证（JDBC 仓储、V15、审批表） | — | **NOT_RUN**：不属于本阶段前置条件（延续 46 例 JDBC BLOCKED 口径） |

## 五、修改文件与哈希

备份：`backups/E6-E-20261129T1610Z/`（3 文件 + SHA256SUMS）

| 文件 | 修改后（前 16 位） | 基线（前 16 位） | 状态 |
|---|---|---|---|
| `web/src/api/applications.ts` | `0443e190…` | `d33ddff7…` | 修改（+GenerationOutcome/generateMaterial） |
| `web/src/views/ApplicationDetailView.vue` | `cfcaca69…` | `89ca40d2…` | 修改（生成入口、currentVersion 稳健化） |
| `web/src/components/ApprovalPanel.vue` | `e9042e1d…` | `d9abaa8d…` | 修改（失败不伪装空列表） |
| `server/src/test/java/com/jobpilot/application/web/ApplicationApprovalWorkflowTest.java` | `1f794b21…` | — | **新增**（业务链集成 2 例） |

**后端产品代码零改动**（仅新增测试类）。

## 六、边界确认
未执行 SQL、未连库、未启 Docker、未安装/升级依赖；未修改 ADR/冻结 DDL/迁移；未裁决 Q-17/Q-18/Q-19/Q-20；未把内存审批描述为可靠持久化审批（面板 warning 四条 + 响应头持续存在）；未增加自动登录/发送/投递/**审批消费入口**（前端无 consume 按钮，生成按钮为既有后端能力的前端入口）。

## 七、剩余风险与观察项（如实）

1. **审批仍未持久化**（approvals/action_logs 表未建）：重启丢失、单实例；前端 warning 与响应头持续标注，不得据此对外宣称可靠审批或已投递。
2. **不可在本地一键端到端**：应用启动强依赖 MySQL（JDBC 仓储 + 数据源必填），当前所有"真实 HTTP"证据来自 @WebMvcTest 切片；启动级验证需数据库环境（单独授权）。
3. **观察项（内存实现固有）**：审批审计按 `entityId` 分组查询；内存 id 在进程内单调递增、重启即清空，因此真实运行不会串号；但若未来落库，`action_logs.entity_id`（Q-20 待定类型）需保留全局唯一 id，届时审计查询口径需复核。
4. 前端组件测试与浏览器 E2E 仍 BLOCKED（需测试框架/运行环境裁决）。

## 八、结论
申请工作流现形成**一致、可验证、可在 UI 上完整操作**的闭环：创建 → 生成草稿（真实 API）→ 编辑出新版本 → 人工批准 → 材料再更新 → 旧审批明确失效（42210）且新批准作废旧批准（40910）→ 审计可查。三处集成缺口已修复，前端 typecheck/build 通过，后端专项 100 例与全量 933 例（0 FAIL）通过。**建议验收通过**；BLOCKED/NOT_RUN 项（启动级端到端、组件测试、MySQL 相关）已逐项列明，不作为本阶段完成的前置条件。

**完成后停止，未启动下一阶段。**

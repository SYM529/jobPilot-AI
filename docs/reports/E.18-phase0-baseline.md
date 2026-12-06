# E.18 阶段零：产品可靠性与工作流验证 — 最小只读基线报告

- 核验时间：2026-11-30 22:49–22:58（GMT+8）
- 性质：只读核验；未修改任何项目文件（仅使用临时目录中的静态检查脚本）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`

---

## 1. Git 与文件状态

| 项 | 实测 |
|---|---|
| 分支 | `main` |
| HEAD | **不存在**（`git rev-list --count --all` = 0，无提交） |
| 工作区 | 10 项未跟踪：`.env.example`、`.gitattributes`、`.gitignore`、`ai/`、`docker-compose.yml`、`docs/`、`nginx/`、`scripts/`、`server/`、`web/` |
| 本阶段开始前已有工作 | 是——E.10-C / E.11–E.17 全部交付但未提交；**不得误认为 E.18 产生**，本轮不清理、不回滚 |
| 依赖版本 | Vue 3.5.46 / Vue Router 5.5.1 / Pinia 4.1.0 / Element Plus 2.14.8 / TypeScript 6.0.3 / Vite 8.3.8；Spring Boot 4.1.3 / Java 17 |
| 测试类文件 | 106 个（`server/src/test/java/**/*Test.java`） |
| 关键文件行尾 | 已核验 E.17 修改的 3 个文件均 LF；本轮核验不修改 |

## 2. 核验范围与方法

- **路由**：`web/src/router/index.ts`、`web/src/App.vue`（E.17 已补齐 7 工作区与前缀高亮）、各视图的 `route.params` / `route.query` 消费点。
- **API 契约**：`web/src/api/*.ts` 的 48 个 URL 字面量 vs `server/src/main/java/**/*Controller.java` 的 55+ 个方法级映射（静态正则比对，归一化路径变量）。
- **关键业务边界**：现有测试源码检索（见 §4）。
- **内存持久化边界**：`PersistenceConfiguration`、`application.yml`、E.15/E.16 前端如实提示文案（只读）。
- 未启动 Docker、未连接数据库、未执行 SQL/Flyway、未安装任何依赖。

## 3. 核验结果

### 3.1 路由与上下文

- 路由名称/路径/组件映射完整：Dashboard(`/`,alias `/dashboard`)、`/jobs`、`/jobs/:jobId`、`/resumes`、`/resumes/:resumeId`、`/claims`、`/matches`、`/applications`(alias `/materials`)、`/applications/:applicationId`、`/profile`、`/settings`、catch-all `/:pathMatch(.*)*`。
- 导航入口（E.17）指向真实路由；`/materials` 别名与 `/applications` 分别高亮。
- 详情参数有格式校验：`ApplicationDetailView` / `ApplicationsView` 用 `/^\d+$/` 解析 ID，非法 ID → `notfound` 状态。
- query 消费：`ApplicationsView` 消费 `createJobId`（已改 by-job 幂等）；`ClaimsView` 消费 `resumeVersionId`（`watch`）；`Login/Register` 消费 `redirect`。**未发现传递后未消费的参数**。
- 深链刷新：SPA history 模式 + 服务端 fallback 未在本次只读核验中验证（需浏览器/部署环境，NOT_RUN）。

### 3.2 API 契约（静态）

48 个前端 URL 与后端映射逐条比对，**未发现断链**。三处脚本假阳性已逐一排除：

1. `/api/v1/health` —— `HealthController` 类级使用常量 `@RequestMapping(ApiConstants.API_V1)`，正则无法识别常量，实际映射正确；
2. `/api/v1/applications`、`/api/v1/claims` 等列表路径 —— 方法级 `@GetMapping` 无 value，实际继承类级路径，正确；
3. 模板变量 `${id}` —— 已归一化为 `{}` 后比对，全部命中。

字段契约抽查：`MaterialOverview.appliedAt/completionSource`、`ApplicationView` 4 个投递字段、`TimelineEvent.derived`、`ReportResultView.before/after` 与后端 record 组件一致；前端 `completionSourceText` 对 null 显示"来源未记录"，未把 null 当成功。

### 3.3 关键业务边界测试覆盖

| 边界 | 覆盖测试 | 结论 |
|---|---|---|
| pending_identity 不进入验证/匹配/生成 | `ClaimAdmissionPolicyTest`、`ClaimBatchReviewServiceTest`、`ApplicationServiceTest`、`MaterialGenerationServiceTest`、`MaterialsOverviewServiceTest` | 已有 |
| 五类 verdict 区分 / insufficient≠not_matched | `MatchingEngineTest`、`OverallVerdictAggregatorTest`、`MatchEndpointTest`、`MatchReportCodecTest` | 已有 |
| 无 verified Claim 不创建版本 | `MaterialGenerationServiceTest`、`ApplicationServiceTest` | 已有 |
| 材料版本 50 上限 / 42211 | `ApplicationConsistencyTest`、`ApplicationVersionLockProtocolTest`、`VersionLimitJdbcIntegrationTest`(BLOCKED) | 内存层已有，真实库 BLOCKED |
| Approval content_hash 不匹配 | `ApprovalServiceTest`、`ApprovalEndpointTest` | 已有 |
| Approval 重复消费 / 终态保护 | `ApprovalServiceTest`、`ApprovalEndpointTest` | 已有 |
| 用户报告投递不覆盖 applied_at / 来源固定 | `ApplicationTrackingServiceTest`、`ApplicationTrackingEndpointTest` | 已有 |
| Timeline derived ≠ 真实审计事件 | `ApplicationTrackingServiceTest`（`derived=true` 断言）、`ApplicationTrackingEndpointTest` | 已有 |
| 用户隔离（跨用户 404） | 各 `*EndpointTest` + Service 测试；真实关联资源层属 JDBC BLOCKED | 内存/HTTP 层已有 |

**未发现明显测试缺口**；按任务要求仍补充"不引入新依赖"的可重复静态验证（路由检查脚本 + API 契约 JUnit）。

### 3.4 内存持久化边界

- `app.persistence.mode=memory`（默认，未改）：材料版本/引用、审批记录与审计、事实审计、申请进展审计均为进程内存，重启丢失；`applications/jobs/resumes/claims` 走 JDBC 仓储。
- 前端如实提示：材料详情"版本历史可能已丢失"、审批面板"仅保存在服务进程内存"、时间线"由当前记录派生"——**未发现把内存数据承诺为永久保存的文案**。
- 跨 Store 补偿与重启持久化验证需真实 DB，BLOCKED。

## 4. 可运行验证与限制

| 类别 | 状态 |
|---|---|
| 后端全量 Maven 测试 | 可运行（本阶段将执行） |
| 前端 `vue-tsc` / `npm run build` | 可运行 |
| 前端路由 / API 契约静态检查 | 可运行（新增脚本与 JUnit，不引入新包） |
| 真实 MySQL / JDBC 并发 / 事务 / 重启持久化 | **BLOCKED — 本阶段未授权启动 Docker 或连接数据库** |
| 真实浏览器点击 / 深链刷新 / 错误态渲染 | **NOT_RUN — 无已连接且已授权的浏览器测试环境，不新增依赖** |
| FastAPI AI 测试 | 本阶段未修改 AI 代码，不做无关运行 |

## 5. 基线结论

未发现 P0（安全/业务语义）缺陷；未发现前端断链或契约字段不一致。进入备份阶段，随后执行静态验证脚本与全量测试。

# E.16 — Application Tracking Workspace 实施报告

- 阶段：E.16（求职申请跟踪工作台：直接代码实施）
- 性质：忠于冻结设计的最小写路径 + 只读时间线；**不发明业务模型、不新增状态枚举、不新增错误码、不迁移数据库**
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交）
- 执行时间：2026-11-30 21:50–22:20（GMT+8）
- 环境：Java 17 / Spring Boot 4.1.3 / Maven；Vue 3 + TypeScript + Vite；未启动 Docker、未连接 MySQL、未执行任何 SQL/Flyway
- 前序：E.10-C / E.11–E.15 已完成并停止

---

## 1. 阶段执行时间

只读基线核验 21:50–21:58 → 备份 21:58 → 实施 22:00–22:12 → 测试 22:12–22:16 → 冻结核验与报告 22:16–22:20。

## 2. 基线核验

详见 `docs/reports/E.16-phase0-baseline.md`。核心结论：

- Application 状态字段已冻结（7 值 ENUM），但**全系统无任何写路径**；`applied_at` / `completion_source` / `completion_note` / `failure_reason` 列均存在且语义与"用户报告进展"精确匹配（设计 L387："用户点'已投递'仅写 completion_source=user_reported + note"），**无需新表即可安全承载**；
- `ClaimAuditLog`（claim 专用）不能承载申请事件；审批域已有 `entity_type='approval'` 复用 `action_logs` 的先例，设计 MVP roadmap 明确预期"投递记录 / completion_source"入 action_logs；
- 无面试 / 反馈 / 提醒模型；申请列表/详情缺投递维度展示。

## 3. 真实数据模型（实施涉及的列，全部为 V15/V12 既有列）

| 列 | 本轮用途 | 写入规则 |
|---|---|---|
| `applications.applied_at` | 用户自述投递时间 | 仅 `delivered` 报告写入；条件 `applied_at IS NULL` 防覆盖；禁未来时间 |
| `applications.completion_source` | 完成来源 | 服务端**固定**写 `user_reported`（delivered/completed）；请求体无来源参数；`platform_verified` 永不写入（无真实验证流程） |
| `applications.completion_note` | 用户备注 | delivered/completed/withdrawn 的 note |
| `applications.failure_reason` | 失败原因（≤512 域常量） | 仅 `failed` 的 note |
| `applications.status` | 申请进度状态 | 仅 completed/failed/withdrawn 三值白名单回填；终态不可再变更 |
| `action_logs`（`entity_type='application'`） | 进展审计 | 只追加；summary 仅状态/来源键值串，不写备注正文 |

**未新增任何列、表、枚举值、错误码。**

## 4. 本阶段实施范围

| 编号 | 内容 | 落地 |
|---|---|---|
| E16-1 | 入口 | 沿用 E.15 已统一的 by-job 幂等链路与 `/applications`、`/applications/:id` 路由，无新页面 |
| E16-2 | 申请列表 | overview 加性下发 `appliedAt / completionSource`（真实列值）；新增"投递记录（自述）"列；未提供字段一律显示"未记录"，不编造 |
| E16-3 | 申请详情 | 详情视图加性下发 4 个投递字段；新增"四类状态严格区分"说明条（材料准备 ≠ 材料审批 ≠ 申请进度 ≠ 投递记录；材料已批准 ≠ 申请已提交） |
| E16-4 | 手动记录进展 | `POST /applications/{id}/report`：delivered（不改状态）+ completed/failed/withdrawn（终态三值白名单）；全部 user_reported；withdrawn 前端二次确认 |
| E16-5 | 面试记录 | **未实现**（无模型）；自述内容仅可落 completion_note 并强制 user_reported 标注 |
| E16-6 | 招聘方反馈 | **未实现**（无模型）；自述展示与"平台验证"严格区分 |
| E16-7 | 后续跟进 | **未实现**（无 reminder 能力；不引入调度框架/MQ/Redis，不伪造提醒） |
| E16-8 | 活动时间线 | `GET /applications/{id}/timeline`：创建 / 材料版本 / 审批审计事件 / 用户报告审计；审计不可用时由真实列值派生并显式标注 `derived=true` |
| E16-9 | 状态与来源 | 来源仅 user_reported / platform_verified 两种语义；null 显示"来源未记录"，不推断 |
| E16-10 | 错误与边界 | 全部沿用既有错误码（40101/40001/40409/42201），无新增；终态保护、重复投递拒绝、并发条件更新、非法时间/长度校验 |

## 5. 新增和修改文件

**新增（7 代码 + 2 报告）**

| 文件 | 说明 |
|---|---|
| `application/repository/ApplicationProgressAuditLog.java` | 申请进展审计端口（`action_logs`、`entity_type='application'`；只追加；summary 不写正文） |
| `application/repository/InMemoryApplicationProgressAuditLog.java` | 内存实现（当前装配；重启即丢，如实声明） |
| `application/repository/JdbcApplicationProgressAuditLog.java` | JDBC 实现（未装配；模式同 JdbcApprovalAuditRepository；BLOCKED 未验证） |
| `application/service/ApplicationTrackingService.java` | 报告写路径（父行锁 + 条件更新 + 同事务审计）+ 只读时间线 |
| `application/web/ApplicationTrackingController.java` | `GET timeline` / `POST report`；请求体**无来源/自由状态字段** |
| `test/.../ApplicationTrackingServiceTest.java` | 7 例单元测试 |
| `test/.../ApplicationTrackingEndpointTest.java` | 6 例 HTTP 契约测试 |
| `docs/reports/E.16-phase0-baseline.md`、本报告 | 交付文档 |

**修改（8 备份 + 2 配置）**

| 文件 | 改动 |
|---|---|
| `ApplicationRepository.java` | +2 条件更新方法（`markAppliedByUser` / `reportTerminalOutcomeByUser`，javadoc 载明设计依据） |
| `JdbcApplicationRepository.java` | 两方法实现（条件 UPDATE + 非终态白名单 + `deleted_at IS NULL`） |
| `InMemoryApplicationRepository.java`（test） | 同条件语义的内存实现（`applied_at IS NULL` / 终态判定） |
| `ApplicationController.java` | `ApplicationView` 加性下发 `appliedAt/completionSource/completionNote/failureReason` |
| `MaterialsOverviewService.java` | `MaterialOverview` 加性下发 `appliedAt/completionSource` |
| `web/src/api/applications.ts` | Timeline/Report 类型与函数；`completionSourceText`；详情/列表接口类型加字段 |
| `web/src/views/ApplicationDetailView.vue` | 投递信息展示、四状态区分说明、时间线卡片、手动报告卡片（撤回二次确认） |
| `web/src/views/ApplicationsView.vue` | "投递记录（自述）"列 |
| `ApplicationConfiguration.java`、`PersistenceConfiguration.java` | 注册 `ApplicationTrackingService` Bean；装配进展审计 Bean（memory/jdbc 互斥） |

## 6. 备份目录

```
backups/E16-20261130T135800Z/
├── server/  ApplicationRepository.java, JdbcApplicationRepository.java,
│            ApplicationController.java, MaterialsOverviewService.java
├── test/    InMemoryApplicationRepository.java
└── web/     applications.ts, ApplicationDetailView.vue, ApplicationsView.vue
```

共 **8 个 BEFORE 文件**（BEFORE SHA-256 见 §7），未覆盖历史备份。

**P-1（流程瑕疵，如实记录）**：`ApplicationConfiguration.java` 与 `PersistenceConfiguration.java` 的 Bean 注册改动发生在补备份之前，未捕获 E.16 BEFORE 快照。其修改前内容 = E.15 交付版本（`ApplicationConfiguration` AFTER 哈希 `c578bdda1dcff69e…` 见 E.15 报告 §5；`PersistenceConfiguration` 自 E.7-E 后从未改动）。改动为纯加性 `@Bean` 方法（见 §8 摘录），不涉及既有 Bean/行为。

## 7. BEFORE / AFTER SHA-256

| 备份文件 | BEFORE | AFTER | diff 行数 | 行尾 |
|---|---|---|---|---|
| server/ApplicationRepository.java | `0647de7e7a8fd7cc…` | `1381b7e8f7dd3662…` | 47 | LF |
| server/JdbcApplicationRepository.java | `d3575293a50f9697…` | `a4b081db51220931…` | 30 | LF |
| server/ApplicationController.java | `888545a6a6ebcbe8…` | `c9133aae2b15abae…` | 19 | LF |
| server/MaterialsOverviewService.java | `e5cf912346f031c9…` | `d196495668f121ce…` | 13 | LF |
| test/InMemoryApplicationRepository.java | `983d7843d054e50e…` | `c7e2b9c25c590054…` | 55 | LF |
| web/applications.ts | `38c6598e50f5eab8…` | `d1355460ea4a6e21…` | 94 | LF |
| web/ApplicationDetailView.vue | `a00eab1942b76ad1…` | `f72f260d1453775c…` | 190 | LF |
| web/ApplicationsView.vue | `344122d6b28e2e53…` | `fec17e6e6d10f2f5…` | 13 | LF |

（完整 64 位哈希可由备份与当前文件用 `sha256sum` 复现；BEFORE/AFTER 行尾**全部 LF**，无 CRLF→LF 漂移；diff 按 `diff --strip-trailing-cr` 统计。）

**新增文件 AFTER SHA-256（前 16 位）**：`ApplicationProgressAuditLog` `25f3e95e738570be`、`InMemoryApplicationProgressAuditLog` `6d1268c701566d46`、`JdbcApplicationProgressAuditLog` `45a67206f0fafdd8`、`ApplicationTrackingService` `f86b4479c81b5879`、`ApplicationTrackingController` `47662583409a766e`、`ApplicationTrackingServiceTest` `2e532754457fecca`、`ApplicationTrackingEndpointTest` `f826eec8bf8c2080`。

## 8. 真实 diff（关键摘录）

**`ApplicationRepository`（+47 行，接口契约）**
```java
+int markAppliedByUser(long userId, long applicationId, Instant appliedAt, String completionNote);
+int reportTerminalOutcomeByUser(long userId, long applicationId, ApplicationStatus outcome,
+        CompletionSource completionSource, String completionNote, String failureReason);
```

**`JdbcApplicationRepository`（+30 行；条件 UPDATE 是并发与终态保护的最终保障）**
```java
+public static final String ACTIVE_STATUSES =
+        "('drafted','reviewed','approved','user_action_required')";
+// markAppliedByUser：
+UPDATE applications SET applied_at = ?, completion_source = 'user_reported', completion_note = ?
+WHERE user_id = ? AND id = ? AND deleted_at IS NULL AND applied_at IS NULL
+  AND status IN (...)            -- 不覆盖已有投递记录；终态不可报投递
+// reportTerminalOutcomeByUser：
+UPDATE applications SET status = ?, completion_source = ?, completion_note = ?, failure_reason = ?
+WHERE user_id = ? AND id = ? AND deleted_at IS NULL AND status IN (...)
```

**`ApplicationTrackingService`（报告铁律，节选）**
```java
+Instant appliedAt = command.appliedAt() == null ? clock.instant() : command.appliedAt();
+if (appliedAt.isAfter(clock.instant())) throw 40001("投递时间不能晚于当前时间");
+applications.lockByIdAndUserId(userId, applicationId);      // N-7 父行锁
+if (applications.markAppliedByUser(...) == 0) throw 42201;  // 条件更新兜底
+progressAudit.append(userId, ACTION_DELIVERY_REPORTED, applicationId,
+        "event=delivered;status=drafted->drafted;source=user_reported");  // 同事务审计
```

**`ApplicationTrackingController`（请求体故意无来源/自由状态字段）**
```java
+public record ReportRequest(@NotBlank String event, Instant appliedAt,
+        @Size(max = 2000) String note) {}
```

**`PersistenceConfiguration`（加性装配，纯新增段落）**
```java
+@Bean @ConditionalOnProperty(memory) ApplicationProgressAuditLog memoryApplicationProgressAuditLog()
+@Bean @ConditionalOnProperty(jdbc)   ApplicationProgressAuditLog jdbcApplicationProgressAuditLog(JdbcTemplate)
```

## 9. API 变化

| 端点 | 方法 | 说明 | 错误码 |
|---|---|---|---|
| `/api/v1/applications/{id}/timeline` | GET | 只读时间线；事件含 `time/type/label/detail/source/approvalId/derived` | 401 40101、404 40409 |
| `/api/v1/applications/{id}/report` | POST | `{event, appliedAt?, note?}`；event ∈ delivered/completed/failed/withdrawn；返回 before/after 快照 + notice | 401、400 40001（非法 event/未来时间/超长）、404 40409、422 42201（终态/重复投递/并发冲突） |

既有端点契约零改动（`ApplicationView` / `MaterialOverview` 仅加性字段）。**未新增任何业务错误码**；42201（`BUSINESS_ERROR`）承载"终态保护 / 重复投递 / 并发冲突"并在 message 中给出明确原因——409 家族（40901–40911）均已被占用且有专属语义，跨域复用会造成误导，此为登记项 P-2（见 §25）。

## 10. 页面和路由

| 路由 | 变化 |
|---|---|
| `/applications`（含 `/materials` 别名） | 新增"投递记录（自述）"列（真实 `appliedAt`/来源；null 显示"未记录投递"） |
| `/applications/:applicationId` | 详情新增投递记录/完成来源/备注/失败原因行；"四类状态严格区分"说明条；"申请活动时间线"卡片（el-timeline，系统记录/用户自述分标签、derived 显式标注）；"手动记录申请进展"卡片（四事件单选 + 可选时间 + 备注；撤回 ElMessageBox 二次确认；成功后重拉详情与时间线） |

入口（职位详情 / 匹配结果 / 材料工作区 / 申请列表）全部沿用既有 by-job 幂等链路（E.15 已统一），不重复创建 Application。

## 11. 申请状态展示

- 状态文案沿用既有 7 值 `statusLabels`；**未新增任何状态枚举**（无 interview/offer/rejected 等）。
- 四类状态分开展示：材料准备（版本/generator）、材料审批（approvals）、申请进度（`applications.status`）、投递记录（`applied_at` + 来源）。材料已批准**不**显示为已提交；投递记录标注"自述，未经平台验证"。
- `user_action_required` 的"批准自动流转"未实现（属审批模块语义，登记 G-5）；`reviewed/approved` 状态无写入口（保持 drafted 可达性，登记 §25）。

## 12. 用户报告进展能力

- **delivered**：写 `applied_at`（用户自述时间，禁未来，缺省服务端当前时间）+ `completion_source='user_reported'` + `completion_note`；**不改 status**（设计 L387 逐字 + E16-3 四区分）；条件 `applied_at IS NULL`——重复报告 42201，不覆盖先前记录。
- **completed**：`status=completed` + `completion_source='user_reported'` + `completion_note`（设计 §5.1"用户回填"+"区分 completion_source"）。
- **failed**：`status=failed` + `failure_reason`（≤512 域常量；设计"failed 记 failure_reason"）；不写 completion_source。
- **withdrawn**：`status=withdrawn` + `completion_note`（无专属备注列，G-7）；前端二次确认（设计"撤销需二次确认 + 审计"）。
- **审计**：每笔报告同事务写 `action_logs`（`entity_type='application'`），summary 仅 `event/status_old->new/source` 键值串，**不写备注正文**（对齐审批审计"不放正文"纪律）。
- 客户端无法指定来源或任意状态：请求体无 source 字段，状态仅由 event 白名单决定；未知字段全局严格反序列化 → 400。

## 13. 面试和反馈记录能力

**未实现结构化能力**（无模型，E16-5/E16-6 明确不新增表、不塞不合适字段）。当前唯一承载：用户自述备注（completion_note / failure_reason），全部强制 `user_reported` 标注并显示"未经平台验证"；用户复制粘贴的招聘方消息不会被系统当作平台验证数据。结构化裁决建议见 §25。

## 14. 活动时间线

| 事件类型 | 来源 | 数据源（全部真实） |
|---|---|---|
| `application_created` | system | `applications.created_at / source` |
| `material_version` | system | `application_versions`（versionNo/kind/cause/generator/createdAt） |
| `approval_audit` | system | `ApprovalAuditRepository.forApproval` 审计条目（真实 at/action/reason；approval_request/void/consume/reject/reapproval_rejected） |
| `progress_reported` | user_reported | 进展审计（`entity_type='application'`）；每条含真实 at |
| 派生补充（`derived=true`） | user_reported | 进展审计不可用（内存承载重启丢失）时，由 `applied_at` / 终态 + `updated_at` 真实列值派生，**显式标注** |

按时间升序（ISO Instant 排序）；后端按认证上下文隔离；不把审批事件解释成招聘平台事件；不把不存在的事件补成历史。

## 15. completion_source 处理

- 服务端固定写 `user_reported`；`platform_verified` 全链路无写入入口（无真实验证流程，永不伪造）。
- 展示三态：`用户自述（未经平台验证）` / `平台验证` / `来源未记录`（null 时不推断）。
- `completion_source` 语义、枚举两值、MVP 仅 user_reported 的冻结约束全部未变。

## 16. 租户隔离证据

| 证据 | 结论 |
|---|---|
| 两端点 `currentUserProvider.requireCurrentUserId()` | userId 只来自服务端认证上下文 |
| `report` → `requireApplication`（`findByIdAndUserId`） | 跨用户/不存在 40409，不泄露存在性 |
| 条件 UPDATE `WHERE user_id = ? AND id = ?` | SQL 层再挡一层跨用户写入 |
| `timeline` → `applications.findByIdAndUserId` / `store.findVersions(userId,…)` / `approvals.findByUserId(userId)` 过滤 / `approvalAudit.forApproval(userId,…)` / `progressAudit.forApplication(userId,…)` | 全部带 userId；JDBC 审计查询 SQL 带 `user_id` 且 `entity_type='application'`，不串入 claim/approval 事件 |
| `ApplicationTrackingServiceTest.crossUser*`、`ApplicationTrackingEndpointTest.crossUserRejected` | 真实断言覆盖 |

## 17. 测试统计

命令：`cd jobpilot/server && mvn -q test`（2026-11-30 22:15 GMT+8 前后，Surefire XML 独立统计，107 个 `TEST-*.xml`）。

| 指标 | 数值 |
|---|---|
| 测试类 | **107** |
| 运行（tests） | **1187** |
| **PASS** | **1110** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **77** |
| BLOCKED（真实库，与 SKIPPED 同一批，不重复计入总数） | **77** |
| NOT_RUN | 见 §19 |

与 E.15 交付（1174/1097/0/0/77，105 类）相比：**+13 运行、+13 PASS，FAIL/ERROR/SKIPPED 不变**。SKIPPED/BLOCKED/NOT_RUN 均未计入 PASS。

新增用例（13，全部 PASS）：

| 测试类 | 用例数 | 覆盖点 |
|---|---|---|
| `ApplicationTrackingServiceTest` | 7 | 报告投递写三列且**不改 status**；重复投递拒绝且原记录不被覆盖；终态后四事件全拒且状态不被改写；completed/failed/withdrawn 列语义逐列断言（含 failed 不写 completion_source）；非法 event/未来时间/超长备注 40001；跨用户 40409；时间线排序+审计与派生互斥；审计丢失时派生并标注 derived；空时间线只含真实创建事件 |
| `ApplicationTrackingEndpointTest` | 6 | 两端点匿名 401 40101；delivered 200（来源固定 user_reported、status 不变、notice 提示）；completed 200；非法 event 400；重复投递/终态 422；跨用户 40409；时间线 200 结构（data[0]=application_created/system/derived=false） |

E.16 任务书 §6.1 覆盖项对照：Application/Job/进展记录用户隔离 ✓、活动记录 Application 归属 ✓（forApplication 按 entityId 过滤）、user_reported 写入 ✓、用户不能指定 platform_verified ✓（请求体无字段 + 服务端固定写）、未验证信息不展示为平台验证 ✓、终态保护 ✓、非法转换拒绝 ✓（白名单外一律 40001/42201）、ActionLog 查询隔离 ✓、时间线排序/空时间线/未知来源 ✓、重复提交 ✓（条件更新 42201）、并发更新 ✓（条件 UPDATE 语义；真实 DB 并发线程测试属 BLOCKED）。

**前端**：`npx vue-tsc --noEmit` PASS；`npm run build` PASS（`✓ built`，exit 0；chunk 大小提示为既有告警）。未新增前端测试框架与依赖。

## 18. BLOCKED

| 项 | 原因 |
|---|---|
| 77 例真实 JDBC 用例（含 `JdbcApplicationProgressAuditLog` 的 INSERT/JSON 往返、条件 UPDATE 在 MySQL 的行锁行为） | 未启动 Docker、未连接 MySQL；SKIPPED 未计为 PASS |
| 条件 UPDATE 的多线程并发竞态验证（refine/consume 同款双线程测试模式） | 需真实 MySQL 行锁 |
| `action_logs` JSON 列往返与 `entity_id BIGINT` 映射 | 需 MySQL 环境（与审批审计 JDBC 实现同一状态） |

## 19. NOT_RUN

| 项 | 说明 |
|---|---|
| 浏览器交互（时间线渲染、报告表单、撤回二次确认弹窗） | 需后端 + MySQL |
| 前端组件/API 自动化测试 | 无框架，禁止新增依赖 |
| FastAPI AI 测试 | 本阶段未修改任何 AI 代码，按任务书 §6.4 不重复运行 |

## 20. 未实施能力和原因

| 能力 | 原因 | 依据 |
|---|---|---|
| 结构化面试记录（轮次/方式/反馈） | 无数据模型；不新增表/列 | E16-5"不新增数据库表、不伪造结构化面试能力" |
| 结构化招聘方反馈 | 无数据模型；自述与平台验证必须区分 | E16-6 |
| 后续跟进提醒 | 无 reminder 能力；禁引入调度框架/MQ/Redis | E16-7 |
| `reviewed / approved / user_action_required` 状态写入 | approved 由审批语义承载（记录在 approvals 表）；user_action_required 的"批准自动流转"属审批模块语义，E.16 禁改审批规则 | 基线 §2 状态表 |
| 状态变更历史回放（多次报告） | 进展审计为内存承载（与审批审计同状态）；重启后仅剩当前列值 + derived 事件 | G-1/G-2 |

## 21. V1–V18 核验

**18/18 SHA-256 MATCH**（比对基线 `E.10-C-N7-N8-N9-phase0-baseline.md` §3.1，脚本逐文件比对 matched=18 / mismatched=0）。未执行任何迁移。

## 22. V19 检查

迁移目录共 18 个 `V*.sql`；`V19*` 不存在。

## 23. ADR 核验

ADR-001/002/003 mtime 均为 2026-11-23，未修改。`app.persistence.mode: memory` 未改；`persistence=in_memory` / `reliable=false` 标注未改；全仓无 Redis / MQ / LangGraph 引入。

## 24. Git 状态

`main`、0 提交、10 项未跟踪（与 E.15 一致）；本轮未执行 git add/commit/push。

## 25. 后续待决事项

| 编号 | 事项 | 建议 |
|---|---|---|
| D-1 | 申请进展审计当前为内存承载（重启丢失） | 授权 MySQL 后切 `app.persistence.mode=jdbc`，`JdbcApplicationProgressAuditLog` 已实现待联调（BLOCKED） |
| D-2 | 结构化面试 / 招聘方反馈无承载 | 如需结构化能力，须先做数据模型裁决（新表或 action_logs 扩展），不得由 UI 需求倒逼迁移 |
| D-3 | `reviewed / user_action_required` 无写入方 | 需产品裁决：reviewed 是否接线（用户检查材料动作）；user_action_required 是否随审批自动流转（属审批模块改动，需单独授权） |
| D-4 | 申请状态冲突复用 42201（P-2） | 若未来允许新增错误码，建议增加专用"申请状态冲突"码；当前按"不新增错误码"约束执行 |
| D-5 | withdrawn 备注落 completion_note（G-7） | 如需独立撤回备注列，属 DDL 修订，登记待决 |
| D-6 | completion_note 应用层上限 2000（TEXT 列无 schema 上限） | 防滥用措施，无冻结依据，登记 |
| D-7 | P-1：两个配置类的 BEFORE 快照未捕获 | 流程瑕疵已如实记录；后续轮次在修改任何文件前先补入备份 |

---

## 停止条件确认

- E.16 已完成并**停止**；未开始 E.17。
- 未启动 Docker、未连接数据库、未执行 SQL/Flyway、未改 `persistence` / `reliable`、未提交 Git、未自动登录/投递/发送消息。
- 交付物：可运行代码（后端 1187 例测试 + 前端 `vue-tsc` / `build` 全通过）、测试结果、基线报告与本实施报告。

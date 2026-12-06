# E.18 — Product Reliability & Workflow Verification 实施报告

- 阶段：E.18（产品可靠性与工作流验证）
- 执行时间：2026-11-30 22:49–23:00（GMT+8）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`
- 执行顺序：最小只读基线 → 基线报告 → 完整备份 → 可运行验证 → 新增不依赖新包的自动化检查 → 全量测试 → 真实环境矩阵 → 冻结审计 → 本报告 → 停止

---

## 1. 阶段结论

| 项 | 结论 |
|---|---|
| 总体判定 | **PASS（有限范围）** —— 当前环境可执行的路由、API 契约、关键业务边界与全量回归测试全部通过；未发现 P0/P1 缺陷 |
| 实际完成 | 只读基线核验；静态路由检查脚本 + API 契约 JUnit（均不引入新依赖）；后端全量 1188 例；前端类型检查、构建、路由静态检查；真实环境验证矩阵；冻结审计 18 项 |
| 未完成（隔离） | 真实 MySQL/JDBC/并发/重启持久化 **BLOCKED**；浏览器点击/深链刷新/错误态 **NOT_RUN** |
| 缺陷修复 | 本轮未发现服务端或前端业务缺陷；新增的两个验证工具本身在首次运行时暴露 2 个脚本假阳性（Windows 路径编码、路由守卫同名），均已修正并复测 PASS（见 §9） |
| 是否建议关闭 E.18 | **建议关闭**：本阶段目标（验证当前环境能验证的、明确不能验证的）已达成；剩余项需独立授权或人工验收 |

## 2. 基线与检查范围

见 `docs/reports/E.18-phase0-baseline.md`。

- Git：`main`、**HEAD 不存在**（0 提交）、10 项未跟踪（E.10-C～E.17 的既有工作，本轮未清理/回滚/提交）。
- 修改前基线：后端 1187/1110/0/0/77（107 类）；前端 `vue-tsc` + `build` 通过。
- 依赖版本未变：Vue 3.5.46 / Vue Router 5.5.1 / Pinia 4.1.0 / Element Plus 2.14.8 / TypeScript 6.0.3 / Vite 8.3.8；Spring Boot 4.1.3 / Java 17。
- 实际检查：14 条路由 + 2 个别名 + 9 个导航项；`web/src/api/*.ts` 48 个 URL；后端 49+ 个 Controller 映射；现有 106 个测试类；持久化配置与前端内存提示文案。

## 3. 路由和上下文验证结果

| 检查项 | 结果 |
|---|---|
| 路由名称/路径/组件映射 | PASS（14 条路由、2 别名；名称无重复；catch-all 位于末尾） |
| 七个主要工作区入口 | PASS（App.vue 9 项含工作流 7 项；静态脚本逐项校验） |
| 导航与 `router.push('/literal')` 断链 | PASS（脚本扫描全部视图，无断链） |
| 详情 ID 格式校验 | PASS（`ApplicationDetailView`、`ApplicationsView` 以 `/^\d+$/` 解析；非法 ID → notfound 状态） |
| query 消费 | PASS（`/applications?createJobId=` 已改 by-job 幂等；`ClaimsView` `watch(route.query.resumeVersionId)`；Login/Register 消费 `redirect`）——无"传了不消费"参数 |
| 深链刷新实际渲染 | **NOT_RUN**（需浏览器环境；history 模式的服务端 fallback 未在部署环境验证） |
| 不存在资源/路由显示 | 静态层面 PASS（catch-all + 视图 notfound 分支）；真实渲染 **NOT_RUN** |
| 详情页侧栏高亮 | 静态规则 PASS（E.17 前缀归一）；真实渲染 **NOT_RUN** |
| 重复导航/重复请求 | 未发现静态缺陷；浏览器层 **NOT_RUN** |

## 4. API 契约验证结果

| 检查项 | 结果 |
|---|---|
| 前端 URL ↔ 后端映射 | PASS（48 个 URL 全部命中；1 处脚本假阳性为 `HealthController` 使用常量 `ApiConstants.API_V1`，实际路径 `/api/v1/health` 正确） |
| 字段契约抽查 | PASS：`MaterialOverview.appliedAt/completionSource`、`ApplicationView` 4 个投递字段、`TimelineEvent.derived`、`ReportResultView.before/after` 与后端 record 组件一致 |
| null 语义 | PASS：`completionSourceText(null)` → "来源未记录"；`dashboard` 失败显示"—"而非 0；审批无记录显示"未审批" |
| 前端自推断服务端状态 | 未发现（当前版本判定已改服务端指针 `currentVersionId`，E.15；来源固定服务端写，E.16） |
| 用户隔离错误被吞掉 | 未发现（各视图区分 401/404/422 alert；实测详见 §6） |

新增可重复验证：`web/scripts/check-routes.mjs`（Node 内置模块）、`server/.../FrontendApiContractTest.java`（JUnit 静态源码检查，1 例 PASS）。

## 5. 关键业务边界测试结果

| 边界 | 覆盖 | 结果 |
|---|---|---|
| pending_identity 不进入验证/匹配/生成 | `ClaimAdmissionPolicyTest`、`ClaimBatchReviewServiceTest`、`ApplicationServiceTest`、`MaterialGenerationServiceTest`、`MaterialsOverviewServiceTest` | PASS（全量回归） |
| 五类 verdict 区分 / insufficient_evidence ≠ not_matched | `MatchingEngineTest`、`OverallVerdictAggregatorTest`、`MatchEndpointTest`、`MatchReportCodecTest` | PASS |
| 用户必须主动选择简历版本 | E.14 移除自动选择；前端静态检查无残留 `Math.max(versionNo)` 推断 | PASS（静态） |
| 无 verified Claim 不创建版本 | `MaterialGenerationServiceTest`、`ApplicationServiceTest` | PASS |
| 材料版本每 application × kind 50 / 42211 | `ApplicationConsistencyTest`、`ApplicationVersionLockProtocolTest`、`GlobalExceptionHandlerTest` | PASS（内存层）；真实库并发 **BLOCKED** |
| Approval content_hash 不匹配 / 重复消费 / 终态保护 | `ApprovalServiceTest`、`ApprovalEndpointTest` | PASS（内存/HTTP 层）；真实行锁 **BLOCKED** |
| 重复报告投递不覆盖 applied_at / 来源固定 user_reported | `ApplicationTrackingServiceTest`、`ApplicationTrackingEndpointTest` | PASS |
| Timeline derived ≠ 真实审计事件 | `ApplicationTrackingServiceTest`（derived 断言）、`ApplicationTrackingEndpointTest` | PASS |

**测试层级声明**：以上均为内存实现 / MockMvc HTTP 层；不宣称 JDBC 并发、事务或锁行为已验证。

## 6. 用户隔离测试结果及测试层级

| 层 | 覆盖 | 结果 |
|---|---|---|
| Service（内存仓储） | 跨用户 Application / Report / Timeline / Claim / Match / Material 读取与写入 | PASS（各 `*ServiceTest`） |
| HTTP（MockMvc + JWT） | 401 匿名、跨用户 40409/40403 等，请求体 userId 不生效 | PASS（各 `*EndpointTest`，含 E.16 `ApplicationTrackingEndpointTest.crossUserRejected`） |
| 真实关联资源（JDBC 复合外键、跨用户 version/evidence/approval 关联） | 77 例 JDBC 测试 | **BLOCKED**（未授权数据库） |
| 前端权限 | 路由守卫仅 UX，不作为授权依据；后端统一 401 | 静态 PASS；浏览器 **NOT_RUN** |

## 7. 错误处理与状态一致性结果

- 400（参数非法）/ 401（未认证）/ 404（不存在或隔离）/ 409（冲突）/ 422（业务拒绝）/ 5xx（兜底）在既有 `GlobalExceptionHandlerTest` 与端点测试中覆盖，PASS。
- 前端各视图对 loading / empty / error 使用独立分支；Dashboard 后端不可用时显示"暂不可用"而非 0，报告 §4 抽查通过。
- 错误文案未包含 SQL/堆栈/密钥/HMAC 内部信息（前端统一用 `ApiError.toDisplayText()` 与后端安全 message）；静态检查未发现泄露点。
- 浏览器实际渲染的错误态 **NOT_RUN**。

## 8. 内存持久化限制核验

| 项 | 结果 |
|---|---|
| `app.persistence.mode=memory` | 未改（application.yml line 38） |
| 内存中承载的数据 | 材料版本与引用、审批记录与审计、事实审计、申请进展审计（重启丢失） |
| JDBC 承载 | applications / jobs / resumes / claims 等（需真实库，本阶段未连） |
| 前端是否误导为永久保存 | 未发现：材料详情"版本历史可能已丢失"、审批面板"仅保存在服务进程内存"、时间线 derived 事件显式标注 |
| 重启后行为验证 | **BLOCKED**（需真实库 + 服务重启授权） |

## 9. 发现的缺陷及修复记录

| 编号 | 问题表现 | 根因 | 涉及文件 | 修改方案 | 测试覆盖 |
|---|---|---|---|---|---|
| S-1 | 新增路由检查脚本首次运行报 `ENOENT E:\E:\...` | Windows 下 `new URL(import.meta.url).pathname` 含盘符与 `%20` 编码 | `web/scripts/check-routes.mjs`（新增文件） | 改为约定从 `web/` 运行并用 `process.cwd()` | `node scripts/check-routes.mjs` exit 0（routes=14 / aliases=2 / nav=9） |
| S-2 | 脚本误报"重复的路由名称：login" | 正则扫描范围覆盖路由守卫中的 `{ name: 'login' }` | 同上 | 把提取范围限制在 `const routes` 数组内 | 同上 |
| S-3 | 静态契约脚本首版把 `${id}` 归一化为 `${}` | 替换顺序错误（先 `{...}` 再 `${...}`） | 临时脚本（不在仓库内） | 先替换 `${...}` 再 `{...}` | 48 个 URL 全部命中，唯一未匹配为常量假阳性并已人工排除 |

**未发现业务缺陷**：无 P0（隔离/安全/审批/投递语义）、P1（错误展示/断链/上下文丢失）问题；因此**未修改任何已有业务或前端文件**。

## 10. 修改文件和 BEFORE/AFTER SHA-256

本阶段**未修改任何已有文件**；仅新增以下文件（新文件不伪造 BEFORE 哈希）：

| 文件 | 类型 | AFTER SHA-256 | 备份状态 |
|---|---|---|---|
| `web/scripts/check-routes.mjs` | 新增 | `d94385ae1746551c5cb4f09f134832c8e31fd80719f07b24e32278f5f82f8341` | 新文件，manifest 记录路径 |
| `server/src/test/java/com/jobpilot/common/contract/FrontendApiContractTest.java` | 新增 | `8bd1a223da61dea4e1843f7f3679128deb381d2074cd657aec3535599e8d5a53` | 新文件，manifest 记录路径 |
| `docs/reports/E.18-phase0-baseline.md` | 新增 | `a0e0e4a8a2d966d3b6ee12c1876f0c3c902030b7111a91f42cf8291495d2d761` | 新文件 |
| `docs/reports/E.18-real-environment-verification-matrix.md` | 新增 | `b570dcc68a3b3ce2cef9b556ec3d97a3a31ea4ee98f571d30ff820a39b6a64ca` | 新文件 |
| `docs/reports/E.18-product-reliability-workflow-verification.md` | 新增 | 见仓库当前文件 | 新文件 |

备份目录：`backups/E18-20261130T145225Z/manifest.txt`（明确记录"BEFORE entries: NONE"，未伪造哈希；本阶段修改前无任何已有文件改动）。因此行尾变化检查不适用（无已有文件修改）。

## 11. 测试命令、退出码和原始统计

| 命令 | 退出码 | 原始统计 |
|---|---|---|
| `cd jobpilot/server && mvn -q test` | 0 | 108 个 Surefire XML；tests=**1188**，PASS=**1111**，FAIL=**0**，ERROR=**0**，SKIPPED=**77** |
| `cd jobpilot/server && mvn -q -Dtest=FrontendApiContractTest test` | 0 | tests=1, failures=0, errors=0, skipped=0 |
| `cd jobpilot/web && npx vue-tsc --noEmit` | 0 | 无输出（无类型错误） |
| `cd jobpilot/web && npm run build` | 0 | `✓ built in 1.93s`（仅有既有 chunk>500kB 提示） |
| `cd jobpilot/web && node scripts/check-routes.mjs` | 0 | `routes=14 aliases=2 nav=9` / `PASS: 路由静态检查通过` |

统计口径：PASS / FAIL / ERROR / SKIPPED 来自 Surefire XML 原始字段；SKIPPED 未计入 PASS；与 E.17 基线（1187/1110/0/0/77，107 类）相比 +1 运行、+1 PASS（新增契约测试），无回归。测试报告路径：`server/target/surefire-reports/TEST-*.xml`（108 文件）。

## 12. BLOCKED / NOT_RUN 项

| 分类 | 项 | 原因 |
|---|---|---|
| BLOCKED | 77 例真实 JDBC 集成测试、MySQL 事务/锁/并发、重启持久化、真实 SQL | **本阶段未授权启动 Docker 或连接数据库** |
| NOT_RUN | 浏览器点击、深链刷新、错误态渲染、侧栏高亮实际表现 | 无已连接且已授权的浏览器测试环境；禁止新增依赖 |
| NOT_RUN | FastAPI AI 测试 | 本阶段未修改 AI 代码，按任务要求不做无关运行 |
| NOT_RUN | 端到端完整求职流程 | 需真实 DB + 浏览器 + 外部人工投递动作 |

## 13. 真实环境验证矩阵路径

`docs/reports/E.18-real-environment-verification-matrix.md` —— 9 个领域（MySQL 基础、JDBC、用户隔离、事务、Approval、Application、持久化、浏览器、完整流程），每项含前置条件、执行步骤、预期结果、证据要求、当前状态与单独授权需求。**该矩阵是后续执行清单，不代表本阶段已完成真实环境验证。**

## 14. 冻结约束审计结果（18 项）

| # | 项 | 结果 |
|---|---|---|
| 1 | V1–V18 未修改 | PASS（18/18 SHA-256 MATCH） |
| 2 | 未创建 V19 | PASS |
| 3 | ADR-001/002/003 未修改 | PASS（mtime 2026-11-23） |
| 4 | ADR-004 未被擅自修改 | PASS（未触碰） |
| 5 | 未新增表/字段/索引/枚举/错误码 | PASS（仅新增测试与脚本） |
| 6 | 未启动 Docker | PASS |
| 7 | 未连接数据库 | PASS |
| 8 | 未执行 SQL / Flyway | PASS |
| 9 | 未修改持久化模式 | PASS（`mode: memory`） |
| 10 | 未引入新依赖 | PASS（pom.xml / package.json mtime 未变） |
| 11 | 未引入 Redis / MQ / LangGraph | PASS |
| 12 | 无自动投递/发送行为 | PASS（未改任何业务代码） |
| 13 | 用户隔离保持 | PASS（全量隔离测试通过） |
| 14 | Claim/Matching/Materials/Approval/Application 语义保持 | PASS（零业务代码改动） |
| 15 | BEFORE 备份与 SHA-256 完整 | PASS（manifest 明确无 BEFORE 条目，因无已有文件修改） |
| 16 | 换行符无意外变化 | PASS（无已有文件修改，不适用） |
| 17 | 保留本阶段外既有工作区修改 | PASS（10 项未跟踪保持不变） |
| 18 | Git 仍未提交 | PASS（0 commits、未 add/commit/push） |

## 15. 遗留问题及后续建议

| 类别 | 事项 | 建议 |
|---|---|---|
| 本阶段可修复但未完成 | 无 | — |
| 需要业务裁决 | Dashboard 精确材料/申请总数需扩展只读 API；`reviewed` / `user_action_required` 写入方（E.16 D-3） | 独立决策，不在验证阶段改契约 |
| 需要真实数据库验证 | §12 全部 BLOCKED 项 | 按真实环境矩阵执行，需单独授权 |
| 需要浏览器人工验证 | §12 全部 NOT_RUN 项 | 接入浏览器环境或人工走查，保留截图/录屏证据 |
| 后续阶段建议 | 将 `check-routes.mjs` 与 `FrontendApiContractTest` 纳入常规 CI（当前未改 package.json/pom，命令手工运行） | 需授权后加入脚本入口，不在 E.18 改依赖文件 |
| 测试工具自身 | 静态检查基于正则，可能对常量映射/复杂模板产生假阳性（本轮已处理 3 处） | 后续如新增写法，及时同步检查规则 |

---

## 停止条件确认

- E.18 已完成并**停止**，等待人工验收；未开始 E.19。
- 未启动 Docker、未连接数据库、未执行 SQL/Flyway、未改业务语义/错误码/持久化、未提交 Git、未清理其他阶段修改。
- 交付物：最小基线报告、本实施报告、真实环境验证矩阵、2 个可重复静态验证工具、全量测试统计（1188/1111/0/0/77）。

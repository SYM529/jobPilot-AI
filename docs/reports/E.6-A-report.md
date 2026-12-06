# E.6-A — 申请管理与材料版本基础实施报告

日期：2026-11-28 ｜ 状态：代码实施完成，等待人工验收 ｜ 承接：E.5-E1（不重做审查）

## 一、最小基线核验结论（以实际文件为准）

1. **无任何 application 相关迁移或代码**（V1–V14 不含；`docs/reports` 无申请阶段记录）。
2. **冻结设计**（`docs/phase-d/phase-d-ddl-spec.md` §3.12/§3.13/§3.7b、`phase-d-database-design.md` §2.12/§2.13）：
   - `applications`：字段/约束完整明确——**UQ(user_id, job_id) = 同一用户同一岗位仅一条申请**；**不存 resume_id / job_match_id 列**（绑定关系为 user_id + job_id + resume_version_id，匹配一致性只在创建时校验）；**无 content_hash**（D.2 已删除，禁止再建）。
   - `application_versions`：**`cause` ENUM 无取值（Q-17 待决）**；指向 applications 的 **FK 形式待决（Q-18）**。
   - `generation_claim_refs`：定义完整，但 FK 依赖 application_versions。
3. 匹配报告/Job/Resume/Claim 模型与前端路由就绪；路由中已有 `/applications` 占位页。

**按提示词第十节"冻结设计缺失即停止迁移"裁决**：
- **V15__create_applications.sql 已编写**（不执行）；静态检查测试锁定其与冻结设计一致。
- **application_versions 与 generation_claim_refs 迁移停止**（Q-17/Q-18），缺口单列报告；版本与引用功能以内存 Store（`ApplicationMaterialStore`）承载语义（沿用 E.5-C 任务注册表先例），字段即未来表列，落库后平移。

## 二、实际交付

### 1. 迁移（未执行）
`V15__create_applications.sql`：七值 status ENUM、source/completion_source 两值、UQ(user_id, job_id) + UQ(user_id, id)（E.6-B 审批三元组外键前提）、idx_user_status/idx_applied_at、三外键（user/job/resume_version）。**无 content_hash**（静态检查测试断言其"有意缺席"，防止复活）。

### 2. 申请领域模型与 Repository（application 新包）
- `Application` record（字段严格按 §3.12；无自创字段）、`ApplicationStatus`（7 值）、`ApplicationEnums.Source/CompletionSource`（2 值）。
- `ApplicationRepository` + `JdbcApplicationRepository`（UQ 冲突→40908 与前置检查语义一致）+ `InMemoryApplicationRepository`（测试替身）。不在 Controller 直接操作数据库。

### 3. 申请 API（`ApplicationController`，userId 只来自 CurrentUserProvider）
- `POST /applications`：职位归属（40405）→ 简历版本归属（40404）→ 匹配一致性（40406/42201：match 必须属于当前用户且 jobId/resumeVersionId 与申请一致）→ 重复申请 40908 → 落库（drafted/manual）→ 首个材料版本。
- `GET /applications`、`GET /applications/{id}`（40409）、`GET .../versions`、`GET .../versions/{versionId}`（40410）、`PUT .../content`（追加新版本）、`GET/POST .../generation-refs`。
- 错误码新增：**40409 / 40410 / 40908 / 40909 / 42206**。
- **审批边界**：本阶段零状态推进端点；审批与执行分离（E.6-B 保留：UQ(user_id,id) 与版本 content_hash 即审批三元组与一致性校验前提）。

### 4. 材料版本（内存 Store，Q-17/Q-18 缺口）
`ApplicationVersion`（kind 四值 ENUM、versionNo **按 kind 独立递增**、content_json 语义（{"text":...}）、contentHash=SHA-256、generator）、历史不可变（编辑=追加）、UQ(application_id, kind, version_no) 的内存等价（synchronized 取最大+写入，并发修改版本号唯一——测试锁定 1..6 无重复）。上限 50 条/申请为容量上限非业务规则；重启丢失在前端如实提示。

### 5. 事实引用（D-1/D-2 硬约束）
- 引用记录为 **Claim 版本级 ID**（引用时点版本），绝不保存 family ID 动态读最新内容冒充历史；
- 记录校验链：Claim 存在且属当前用户（40407）→ pending_identity 整族排除（42204）→ **verified 且族内最新**（否则 42206，不回退旧 verified；needs_review 候选不是已验证事实）→ evidenceId 若提供必须属于该 Claim（42201）；
- 一次性定格（重放 40909）；旧版本引用不随 Claim 修改/材料编辑变化；手动编辑材料无法识别实际使用的 Claim → **不伪造引用**（refs 为空 = 尚未追溯内容，前端明示）。

### 6. 前端
- `api/applications.ts`；路由 `/applications`（列表，requiresAuth）+ `/applications/:applicationId`（详情，新增）。
- 列表：公司·职位（由职位列表映射 jobId）、关联简历版本、状态（冻结 7 值中文）、最近更新；真实加载/空态/失败态。
- 详情：关联职位、简历版本、匹配报告入口、材料编辑（kind 四值选择、失败保留输入、服务器响应为准）、历史版本只读列表、事实引用记录（无引用明示"尚未追溯"）、**内存历史如实提示横幅**。
- 入口：JobsView 每行「创建申请」（→ /applications?createJobId=，40908 自动跳已有申请）；MatchesView 报告「用该简历版本创建申请」（携带 jobId+resumeVersionId+matchId）。

## 三、测试（新增 27 例，全过）

| 测试类 | 例数 | 覆盖（对应提示词编号） |
|---|---|---|
| `ApplicationServiceTest` | 18 | 创建 1–8（含匹配不一致、重复 40908、无半成品）、版本 9–15（追加/历史保留/并发版本号唯一/跨用户/40410/空内容）、引用 16–22（verified、needs_review 42206、不回退 42206、pending 42204、跨用户 40407、快照不变、40909） |
| `ApplicationEndpointTest` | 6 | 401、201 创建形态、40908、跨用户 404、编辑+历史只读、非法 kind 400 |
| `ApplicationMigrationStaticCheckTest` | 3 | V15 与冻结设计一致（七值 ENUM/双唯一键/外键）、content_hash 有意缺席、Q-17/Q-18 迁移未擅自创建 |

前端测试项 23–27 由 typecheck/build + 页面真实 API 逻辑覆盖（无前端单测框架，属既有项目约定）。

## 四、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 后端全量 | **Tests run 831 = 783 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因）。794 → 831 的 +37 = 申请模块 27 例 + **5 个新错误码使参数化契约测试自动扩展约 10 例**（`ApiErrorCodeContractTest` 按枚举值循环，84 例运行） |
| 本阶段申请模块 | **27 = 27 通过 + 0 FAIL** |
| AI 服务 | 未改动（136 OK 保持） |
| 前端 | vue-tsc EXIT=0；build EXIT=0 |
| JDBC BLOCKED | `JdbcApplicationRepository` 无实机验证（连同全部既有 JDBC 测试标 BLOCKED）；Flyway/V15 未执行 |

## 五、修改文件清单与 SHA-256 对账

备份：`backups/E6-A-20261128T1705Z/`（5 文件 + SHA256SUMS，含占位页备份）。

修改（5，修改后前 16 位）：`ApiErrorCode.java` ff5a626821596e27、`router/index.ts` a090f95d6bd1c3ca、`JobsView.vue` ade17ace485c047c、`MatchesView.vue` 1adc46dc2593d76e、`ApplicationsView.vue` 54b20321a24b3b9b。

新增（19）：V15 迁移；application 包 15 个主代码文件（domain 7 / repository 2 / service 2 / web 1 / config 1 / 迁移另计）；测试 3 类；`ApplicationDetailView.vue`；`api/applications.ts`。

## 六、未完成项与真实缺口（等待裁决）
1. **Q-17**：application_versions.cause 取值集——裁决后编写 V16（含冻结全部约束）并将内存 Store 平移落库。
2. **Q-18**：application_versions→applications 复合 FK 形式——随 V16 一并落地。
3. **generation_claim_refs 迁移**：依赖 V16（FK3），随其落地。
4. **跨 Store 事务**：申请（DB）与版本（内存）无跨库事务——V16 落地后恢复单事务（javadoc 已声明现状）。
5. **JDBC BLOCKED**：申请仓储 SQL 未实机验证。
6. **既有 error**：contextLoads 单列非本阶段引入。

## 七、下一阶段（E.6-B）接口边界已就绪
审批闭环可直接使用：`application_versions.content_hash`（审批一致性比对真相源）、`UNIQUE(user_id, application_id, id)`（三元组外键前提）、版本 kind 与 approvals.content_type 对齐、本阶段零状态推进端点（无越权状态机）。

**完成后停止，等待人工验收，不自动进入 E.6-B。**

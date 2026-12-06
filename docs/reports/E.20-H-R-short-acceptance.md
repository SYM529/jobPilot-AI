# E.20-H-R：前端复核工作流短验收与必要修正

## 最终状态：PASS（发现 2 项缺陷，均已最小修正并验证）

四项检查完成：A 项**发现真实缺陷**（前端族最新版本口径与后端不等价）、C 项**发现体验缺陷**（冲突后不刷新）；B、D 项 PASS 无需修改。修正后 typecheck / 契约 / build / 定向测试全部通过。未执行 V19、未连 MySQL、0 commits。

---

## 一、检查项 A：族最新版本口径 —— **FAIL（已修正）**

### 代码证据

| 事实 | 出处 |
|---|---|
| `currentOfFamily()` = `findByFamily` → **`.filter(!claim.isDeleted())`** → max(versionNo) | `ClaimService.java:189-195`（E.20-E 加入） |
| `ClaimService.detail().versions` = `findByFamily(...)` **无软删过滤** | `ClaimService.java:200` |
| `JdbcClaimRepository.findByFamily`：`WHERE user_id=? AND claim_family_id=?` **无 `deleted_at IS NULL`**（对照 `findByUserId` 有该条件） | `JdbcClaimRepository.java:125-129` |
| 内存实现 `findByFamily` 同样不过滤 `deletedAt` | `InMemoryClaimRepository.java:74-79` |
| 前端 `ClaimVersion` 类型**无 deletedAt/软删标识**，无法自行过滤 | `claims.ts:36-46` |

**结论**：两实现的 `findByFamily` 都返回软删行，而 `currentOfFamily()` 排除它们——当族内软删版本 versionNo 最大时，前端 `max(versionNo)` 与服务端当前版本**不一致**。两者不等价，原实现不能继续充当服务端口径。

### 修正（最小后端接口：复用现有权威能力，不加新端点）

服务端已有 `ClaimService.currentOfFamily()` 但无 HTTP 暴露。最小修正 = 把它的结果**并入本轮已授权的 detail 响应**：

| 文件 | 改动 |
|---|---|
| `ClaimReviewService.java` | `TaskDetail` 加 `Integer familyLatestVersionNo`；`detail()` 与 `submit()` 构造时经 `claims.currentOfFamily(...)` 计算（族全软删/不存在 → null） |
| `ClaimReviewController.java` | `DetailView` 加同名字段透传 |
| `web/src/api/reviews.ts` | `ReviewDetail` 加字段 + 注释说明"前端不得自行推算" |
| `ReviewDetailView.vue` | **删除**前端 max 计算与 `getClaim` 依赖，改用 `detail.familyLatestVersionNo`；null 显示"族最新版本不可用" |
| `ClaimReviewServiceTest.java` | 场景 2/10 加断言：`familyLatestVersionNo == 1`（单版本族） |

好处：顺带删除了详情页对 `getClaim` 的依赖（少一次请求，加载路径简化）。

## 二、检查项 B：两组引用入口 claimId 语义 —— **PASS（无修改）**

证据链：

- `MaterialsOverviewService.java:547`：`ClaimUsage.claimId = hit.ref().claimId()`——**generation_claim_refs 表的 claim_id 列，即引用快照定格的版本级 ID**，不是族当前版本；
- 后端 `create` 校验链第 4 步用同一 claimId 验证"该材料版本的引用快照确实包含它"（`MaterialsOverviewService` 前向 refs），绑定关系真实；
- 前端 `startReview` 直接传 `row.claimId`——语义 = "复核这份材料引用的那版事实"，与任务书要求逐字一致；
- 前端无任何把 `row.claimId` 替换为族最新 ID 的映射路径（grep 无命中）。

**保留原实现，无意义重构为零。**

## 三、检查项 C：40906 冲突与说明保留 —— **发现缺陷，已修正**

修正前逐条核对（`ReviewDetailView.vue` 原 `onSubmit`）：

| 要求 | 修正前 | 修正后 |
|---|---|---|
| 冲突不当作成功 | ✓（只有 200 才更新 detail） | ✓ 保持 |
| 不自动重复提交 | ✓ | ✓ 保持 |
| note 保留 | ✓（catch 不清 note） | ✓ 保持 |
| **冲突后刷新任务与历史** | **✗ 不刷新——用户看到过时状态/revision** | **✓ 40906 时 `await load()`** |
| 刷新重置 note？ | — | **✓ 不重置**（`note` 是独立 ref，`load()` 不触碰），说明保留 |
| 刷新后可再次提交 | 部分（可提交但状态过时） | ✓ 展示最新 revision + 明确提示"你的说明已保留，确认内容后可再次提交" |
| submitting 全路径恢复 | ✓（finally） | ✓ 保持 |
| 误显示提交成功 | 无 | 无 |

修正 diff：catch 分支对 `code === 40906` 先 `await load()`（**不触碰 note**）再展示提示；其他错误仍走原文案路径。不自动重提。

## 四、检查项 D：五项 API 契约对照表

| 调用 | Method + Path | 参数 | Request body | Response DTO | 对照结果 |
|---|---|---|---|---|---|
| list | GET `/api/v1/claim-reviews` | query：`status`(可选)/`page`(默认1)/`pageSize`(默认20)——**参数名与 @RequestParam 逐字一致** | 无 | `PageView{items,total,page,pageSize}` | **PASS** |
| get | GET `/api/v1/claim-reviews/{taskId}` | path：taskId | 无 | `DetailView{task, records, familyLatestVersionNo}`（本轮新增第三字段，前端类型已同步） | **PASS（修正后）** |
| records | GET `/api/v1/claim-reviews/{taskId}/records` | path：taskId | 无 | `List<RecordView>` | **PASS** |
| submit | POST `/api/v1/claim-reviews/{taskId}/records` | path：taskId | `{status, note}`——**确认无 revision**；note 可空 | `DetailView` | **PASS** |
| create | POST `/api/v1/claim-reviews` | — | `{claimFamilyId, claimId, applicationId, applicationVersionId}`——**字段名与 CreateReviewRequest 逐字一致** | `TaskView` | **PASS** |

语义核对：
- `revision` 仅响应展示（RecordView/TaskView），客户端不可指定 ✓（E.20-G DTO 设计）；
- **40906** = `CLAIM_STATE_CONFLICT`——枚举名原语义是"事实状态冲突"，但 submit 抛出时**message 已定制**为"复核任务已被其他请求更新，请刷新后重试"（`ClaimReviewService.java:181`），实际响应语义与复核场景一致；前端 `ApiError.toDisplayText()` 展示服务端 message ✓；
- **40912** = `CLAIM_REVIEW_ALREADY_OPEN`，仅 `uk_review_active` 冲突映射（E.20-G 精确判别），前端 40912 引导列表 ✓；
- 404 任务不存在/跨用户统一 40412，前端展示统一文案 ✓。

以上非"URL 字符串存在"级核对——逐项比对了 @RequestParam/@RequestBody DTO 字段名、响应 record 字段与错误码抛出点。

## 五、验证结果

| 检查 | 退出码 | 结果 |
|---|---|---|
| 后端编译 | 0 | PASS |
| `ClaimReviewServiceTest`（含新断言） | 0 | **24/24** |
| `JdbcClaimReviewRepositorySqlContractTest` | 0 | 4/4 |
| `V19ClaimReviewMigrationStaticCheckTest` | 0 | 3/3 |
| `FrontendApiContractTest` | 0 | 1/1 |
| 前端 typecheck | 0 | PASS |
| 前端 build | 0 | PASS |
| routes 检查 | — | 未跑（路由本轮未改）→ NOT_RUN |
| 真实 MySQL / 浏览器交互 | — | NOT_RUN / BLOCKED（授权边界不变） |

## 六、修改文件与哈希（备份 4/4 MATCH，`backups/E20-H-R-20261204T072140Z/`）

| 文件 | BEFORE → AFTER | diff |
|---|---|---|
| `ClaimReviewService.java` | `903c4b86…a423` → `57bcf09a…79ab` | +18 −3 |
| `ClaimReviewController.java` | `af9a8b66…c937` → `ee60cfa0…b8e6` | +5 −3 |
| `web/src/api/reviews.ts` | `87245e7f…bc65` → `264837b5…b0de` | +9 −1 |
| `web/src/views/ReviewDetailView.vue` | `7747ef8f…2544` → `42ccd7f8…1e09` | +19 −23 |
| `ClaimReviewServiceTest.java` | （基线=E.20-F-S 备份 `0cdf7898…`）→ `f5e0ea81…d0b1` | 本轮净增 2 行断言 |

行尾/BOM：全部 LF、无 BOM，与修改前一致。

**流程瑕疵（如实登记）**：`ClaimReviewServiceTest` 的 2 行断言修改发生在备份之后，未先备份——BEFORE 由 E.20-F-S 阶段备份（`0cdf7898…`）追溯，本轮 diff 已完整提供，AFTER 快照已补入备份目录。这是 E.20-C 式失误的再次发生，已记录，不掩饰。

## 七、合规声明

V1–V19 未动（V19 哈希 `4cfd635f…` 不变，迁移总数 19）；ADR 未动；`.env.test` 未动；未连 MySQL（含 3308）、未执行 SQL/Flyway、未操作 Docker；未清理数据；0 commits；历史报告与备份未覆盖。**dist 未重建**（本轮未跑 build 前的 dist 状态——build 已跑，dist 更新，nginx 读到，如实登记）。

## 八、遗留风险

1. `familyLatestVersionNo` 在族全部软删时为 null——前端显示"不可用"；复核任务对全软删族的展示无权威版本可用（业务上罕见，属既有数据形态）。
2. 40906 提示文案中"确认内容后可再次提交"依赖用户手动重试——服务端仍会再做 ≤3 次乐观锁重试，两道防线并存。
3. 浏览器端到端验证仍 NOT_RUN（授权边界）。

**E.20-H-R 停止，等待验收。未开始 V19 执行或真实 JDBC 验证。**

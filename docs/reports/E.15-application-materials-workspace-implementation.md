# E.15 — Application Materials Workspace 实施报告

- 阶段：E.15（求职材料工作区：直接代码实施）
- 性质：前端工作流建设 + 只读聚合后端；**不重写材料生成引擎、不改审批业务规则、不改数据库**
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交）
- 执行时间：2026-11-30 20:39–21:45（GMT+8）
- 环境：Java 17.0.21.1 / Spring Boot 4.1.3 / Maven；Node + Vite + Vue 3 + TypeScript；未启动 Docker、未连接 MySQL、未执行任何 SQL/Flyway
- 前序状态：E.10-C / E.11 / E.12 / E.13 / E.14 已完成并停止；E.15 在阶段零基线与备份后因限流中断，本轮从中断点继续并交付

---

## 1. 基线核验结果

阶段零只读报告：`docs/reports/E.15-phase0-baseline.md`。核验真实代码后的结论：

| 能力 | 基线结论 |
|---|---|
| Application CRUD + by-job 幂等 | 已实现，本轮只复用 |
| ApplicationVersion（追加/历史/50 上限 42211/父行锁/cause） | 已实现且已验收，本轮不改 |
| 生成材料 `local-template-v1` + Claim 引用快照 | 已实现，准入走 `factsForGeneration`，无事实 422 不建版本 |
| Approval（创建/批准/作废/消费/审计、content_hash、42210/40911） | 已实现且已验收，本轮不改 |
| 前端列表 / 详情 / 版本抽屉 / 审批面板 | 已实现，但列表缺材料维度、追溯只有 ID、无 `/materials` 入口 |
| 服务端"当前版本" | 无 application 级指针列；语义为同 kind 内 `findCurrent`（最大 version_no），`ApprovalService.approve` 用同一口径判 42210 |

**本轮只补三件事**：列表展示维度、引用追溯深度、材料工作区入口；并把"当前版本"由服务端显式下发（E15-4 要求前端不得自行推断）。

**中断点修复**：`ApprovalService.auditTrail(long, long)` 的方法签名与 `require(userId, approvalId)` 两行在中断时被误删（残留孤立 `return`，会导致编译失败）。已按备份原样恢复，恢复后该文件与 BEFORE SHA-256 **完全一致**（见 §5）。`ClaimService` 中断前新增的 `claimTrace` / `TraceItem` 保留并纳入本轮（见 §10）。

---

## 2. 实施范围

| 编号 | 内容 | 落地方式 |
|---|---|---|
| E15-1 | 材料工作区入口 | `/materials` 别名路由；职位列表、职位详情、匹配结果三处统一改走 `POST /applications/by-job/{jobId}` 幂等入口 |
| E15-2 | Application 列表维度 | 新增只读 `GET /api/v1/materials/overview`：职位名/公司/各 kind 当前版本号/审批状态/最近版本时间 |
| E15-3 | 材料详情 | 补 Application ID、材料类型、当前版本号、cause、生成器、创建时间、审批状态；完整正文在编辑区、审批核对区、版本抽屉三处均可查看 |
| E15-4 | 版本历史 | 新增 `GET /api/v1/applications/{id}/current-versions` 下发**服务端当前版本指针**；列表/详情/审批面板/版本抽屉一律按指针判定，不再按最大 versionNo 推断；旧版本只读不可审批 |
| E15-5 | 编辑材料 | 复用 `PUT /{id}/content` 追加版本；编辑框内容取服务端当前版本；42211 明示"已达上限（50），历史不删除"；生成/保存后重拉指针 |
| E15-6 | Claim / Evidence 追溯 | 新增 `GET /api/v1/applications/{id}/versions/{vid}/trace`：事实原文、验证状态、来源类型、Family/版本、证据定位四要素、简历版本；按需复用 E.13 定位接口 |
| E15-7 | 生成材料 | 复用既有生成入口；新增"生成前核对"条（职位 / Application / 材料类型 / 操作），明示规则模板非大模型、需用户主动操作、不自动批准/投递 |
| E15-8 | 审批工作区 | 新增"审批前核对"区（完整正文 + 版本号 + 材料类型 + Claim 引用 + content_hash）；审批面板接收服务端当前版本指针；批准 ≠ 已投递 |
| E15-9 | 状态展示 | 按真实枚举 `approved / voided / consumed` + "未审批（草稿）" + "已批准（已过期）"派生提示；不新增数据库状态；不混淆生成/审批/投递 |

**明确不做**：版本规则、50 上限、父行锁协议、审批语义、生成准入、数据库迁移、`persistence` / `reliable` 配置、自动投递/批准/发消息。

---

## 3. 新增和修改文件

### 3.1 新增文件（4 个代码文件 + 1 个阶段零报告）

| 文件 | 说明 |
|---|---|
| `server/src/main/java/com/jobpilot/application/service/MaterialsOverviewService.java` | 只读聚合：列表维度 / 当前版本指针 / 版本追溯 |
| `server/src/main/java/com/jobpilot/application/web/MaterialsController.java` | 三个只读端点（独立 Controller，不动既有 `ApplicationController` 构造契约） |
| `server/src/test/java/com/jobpilot/application/service/MaterialsOverviewServiceTest.java` | 11 例单元测试（内存替身，不连库） |
| `server/src/test/java/com/jobpilot/application/web/MaterialsEndpointTest.java` | 7 例 `@WebMvcTest` HTTP 契约测试 |
| `docs/reports/E.15-phase0-baseline.md` | 阶段零只读基线（中断前已生成） |
| `docs/reports/E.15-application-materials-workspace-implementation.md` | 本报告 |

### 3.2 修改文件（9 个）

| 文件 | 改动 |
|---|---|
| `server/.../application/config/ApplicationConfiguration.java` | 注册 `MaterialsOverviewService` Bean（依赖既有端口，`Clock.systemUTC()`） |
| `server/.../claim/service/ClaimService.java` | 中断前新增的 `claimTrace` / `TraceItem`（批量读事实 + 当前有效证据 + 身份状态，只读不改状态） |
| `web/src/api/applications.ts` | 新增 3 个端点类型/函数 + 状态文案/定位文案辅助 |
| `web/src/router/index.ts` | `/applications` 增加 `alias: '/materials'` |
| `web/src/views/ApplicationsView.vue` | 材料维度列、后端职位名、`/materials` 标题、遗留 `createJobId` 改 by-job 幂等 |
| `web/src/views/ApplicationDetailView.vue` | 服务端当前版本指针、追溯抽屉、E.13 定位入口、审批前核对区、生成前核对条 |
| `web/src/components/ApprovalPanel.vue` | 新增 `currentVersionId` prop，按服务端指针判定当前版本 |
| `web/src/views/MatchesView.vue` | "用该简历版本创建申请"改为"进入该职位的材料工作区"（by-job 幂等） |
| `web/src/views/JobsView.vue` | "创建申请"改为"材料工作区"（by-job 幂等） |

### 3.3 备份但未改动（4 个，churn = 0）

`ApplicationController.java`、`ApprovalService.java`（中断破坏已完全恢复）、`ApplicationEndpointTest.java`、`ClaimServiceTest.java`。

---

## 4. 备份目录

```
backups/E15-20261130T124121Z/
├── server/app/      ApplicationConfiguration.java, ApplicationController.java
├── server/approval/ ApprovalService.java
├── server/claim/    ClaimService.java
├── test/app/        ApplicationEndpointTest.java
├── test/claim/      ClaimServiceTest.java
└── web/             applications.ts, index.ts, ApplicationsView.vue,
                     ApplicationDetailView.vue, ApprovalPanel.vue,
                     MatchesView.vue, JobsView.vue
```

共 **13 个 BEFORE 文件**。原 10 个为中断前备份；`ApprovalPanel.vue` / `MatchesView.vue` / `JobsView.vue` 为本轮新增待改文件时补入，**未覆盖任何历史备份**。目录名与 `/tmp/e15dir` 记录一致。

---

## 5. BEFORE / AFTER SHA-256

| 备份文件 | BEFORE SHA-256 | AFTER SHA-256 | diff 行数 | 行尾 |
|---|---|---|---|---|
| server/app/ApplicationConfiguration.java | `e0bcd9a0949d7008409392881cce3b6f66fa773a90afea6b7415394d4168a88c` | `c578bdda1dcff69e8219faa535e65699de2c8cb87bcb6fd942ebca2e1f6c5911` | 18 | LF |
| server/app/ApplicationController.java | `888545a6a6ebcbe8fd30896ec6038f325de7c5920021b87465b132f5fdecf726` | 同 BEFORE | 0 | LF |
| server/approval/ApprovalService.java | `5a495c08842a3ef20862e2b3c25233e2de28fe692c0212387c033a990b151bdc` | 同 BEFORE | 0 | LF |
| server/claim/ClaimService.java | `812024ffbba6a1364c24b7c5aaf6bf7dc881b988fad08719c23eaccfd01fdea2` | `1f9378fc436e89f1cd26f6288b5ef501dbd662557b6258683bc9f698ea2bfe90` | 63 | LF |
| test/app/ApplicationEndpointTest.java | `585f863f77f684c2223578303513ca77b050db20610ad2727268a3e43a38ede8` | 同 BEFORE | 0 | LF |
| test/claim/ClaimServiceTest.java | `827280194dcc0d7a2b223386b45572268a5b4097ea443a95c28eca501ffa023b` | 同 BEFORE | 0 | LF |
| web/applications.ts | `d806fac3587dc40cb9e352018aed7c2b7361eda6d567a1c7e9fdcdbea954789b` | `38c6598e50f5eab8824d118ecb6f0fb7df28c8b2eaf4dbe880ddfb649900df06` | 176 | LF |
| web/ApplicationsView.vue | `54b20321a24b3b9b8a99aca579fd257341639fe0e673435a2f89de20af520fec` | `344122d6b28e2e53c7947336c4482c6ee558b25d0a41e3aaabbf64c519783ff7` | 140 | LF |
| web/ApplicationDetailView.vue | `6b015fd7ad0a130d8c94d14aa0cc15cfc43e7f8af4a60d0e75d38d3e120b7346` | `a00eab1942b76ad1146f24336d3636ca0ecb8e46e9d20bd1c4ad8fd3a5ab8360` | 293 | LF |
| web/MatchesView.vue | `873b17c38dee4d3217a726ce6ac33743fc4da8d4600d2e108a084de5d772b208` | `5177bf238af79eba9620f155924202c8d53b0448c2b7f08d0d32a498374f260c` | 32 | LF |
| web/ApprovalPanel.vue | `ad3e9eb17962c1f325df9ca253844b537118e066e849d17eb571717283b0cbd4` | `4787eb9656a519ec91ae33074ff7e01f0937fac8a9408cc38d713c50554e350f` | 31 | LF |
| web/JobsView.vue | `a140516fb54e1bdd3fc50a0d08cd6c8e429d12ec9c7e9595caac3c20a8461fba` | `0562d1d798145a5856523f99a186d10f3e9a8085755421f5e6f980501003fc34` | 30 | LF |
| web/index.ts | `36103553506c99cc7815742dff4fca6e2de0717c661bd0bf6fdce8ded278b158` | `c75b484fef23a1d80aab26b211073f03ee05b58085531f9e2c6635a01b44904f` | 4 | LF |

**新增文件 AFTER SHA-256**

| 文件 | AFTER SHA-256 |
|---|---|
| `MaterialsOverviewService.java` | `e5cf912346f031c904dba52bae06d384d20dc43d082a4bb4fb2b20a0b46b03c3` |
| `MaterialsController.java` | `5c5645a2792d00d6aa173cb0436b17c2b0dd1cec5a9e673131b5249d8ff8679f` |
| `MaterialsOverviewServiceTest.java` | `6ca2c1c24fc1e8128ac60e6b5ab817195a852edd4740c431811e53705fb0d03e` |
| `MaterialsEndpointTest.java` | `80de70f051046e806f283b7b66d5509d2369d6d8b346e229d1d3400f5e711764` |

**行尾核验**：13 个备份文件与对应当前文件 BEFORE/AFTER 行尾全部为 **LF**，无 CRLF→LF 整文件漂移（E.14 曾出现的问题本轮未复现）；churn 均按 `diff --strip-trailing-cr` 统计，为纯内容改动。

---

## 6. 真实 diff

完整 diff 可复现：

```bash
diff --strip-trailing-cr \
  backups/E15-20261130T124121Z/<备份相对路径> \
  <当前仓库相对路径>
```

关键片段（摘录，非全部）：

**后端 — `ApplicationConfiguration.java`（+18 行）**
```java
+    @Bean
+    public MaterialsOverviewService materialsOverviewService(
+            ApplicationRepository applicationRepository,
+            JobRepository jobRepository,
+            ApplicationMaterialRepository applicationMaterialRepository,
+            ApprovalRepository approvalRepository,
+            ClaimService claimService) {
+        return new MaterialsOverviewService(..., Clock.systemUTC());
+    }
```

**后端 — `ClaimService.java`（+63 行，中断前已完成）**
```java
+    public List<TraceItem> claimTrace(long userId, Collection<String> claimIds) {
+        // 只读：不写审计、不改 verificationStatus、不合并族；
+        // 软删除 Claim 不返回；证据只取 findCurrentByClaimIds（当前有效）；
+        // 身份状态随每条事实返回。
+    }
+    public record TraceItem(Claim claim, List<ClaimEvidence> evidence,
+                            ClaimIdentityStatus identity) {
+        public boolean pendingIdentity() { ... }
+    }
```

**后端 — `ApprovalService.java`（0 行，恢复）**
```java
     /** 某审批的审计轨迹（完整留痕查询）。 */
+    public List<ApprovalAuditRepository.Entry> auditTrail(long userId, long approvalId) {
+        require(userId, approvalId);
         return auditLog.forApproval(userId, approvalId);
     }
```

**前端 — `router/index.ts`（+4 行）**
```ts
     path: '/applications',
+    alias: '/materials',
     name: 'applications',
```

**前端 — `ApprovalPanel.vue`（关键替换）**
```ts
-// 该 kind 最大 versionNo 推断
-const currentVersion = computed(() => group.reduce(max...))
+// 只认服务端 currentVersionId 指针
+const currentVersion = computed(() =>
+  props.currentVersionId === null ? null
+    : props.versions.find(v => v.id === props.currentVersionId) ?? null)
```

**前端 — `MatchesView.vue` / `JobsView.vue`（关键替换）**
```ts
-@click="router.push({ path: '/applications', query: { createJobId: ... } })"
+@click="enterMaterialsWorkspace(row.id)"   // ensureApplicationForJob(jobId)
```

---

## 7. API 变化

三个**新增只读端点**，全部 `userId` 来自 `CurrentUserProvider`（不接受客户端传入），统一 `ApiResponse` 包装，跨用户 404。既有端点（`/applications`、`/versions`、`/generation-refs`、`/generate`、`/approvals`、`/by-job/{jobId}`）**契约零改动**。

| # | 端点 | 请求 | 响应 `data` | 错误码 |
|---|---|---|---|---|
| 1 | `GET /api/v1/materials/overview` | `page`(默认1)、`pageSize`(默认20，上限100)、`status`(可选，与 `/applications` 同口径) | `MaterialOverview[]` | 401 40101（匿名）；400 40001（非法 status，`INVALID_ARGUMENT`，不新增业务码） |
| 2 | `GET /api/v1/applications/{applicationId}/current-versions` | 路径 `applicationId` | `CurrentVersionPointer[]` | 404 40409（跨用户/不存在） |
| 3 | `GET /api/v1/applications/{applicationId}/versions/{versionId}/trace` | 路径两个 id | `MaterialTrace` | 404 40409（申请）；404 40410（版本） |

`MaterialOverview` 字段：`applicationId / jobId / jobTitle / company / resumeVersionId / status / source / createdAt / updatedAt / latestVersionAt / materials[]`。`jobTitle`、`company` 取不到时为 `null`（不编造）；`latestVersionAt` 无版本时为 `null`（不拿 `updatedAt` 伪装）。

`MaterialKindState` 字段：`kind / currentVersionId / currentVersionNo / cause / generator / createdAt / versionCount / approvalStatus / approvalExpired / approvalId`。`approvalStatus` 为真实枚举 `approved|voided|consumed`，无审批为 `null`；`approvalExpired` 是**展示派生信号**（APPROVED 且 `expiresAt` 已过且未消费），不是新增状态。

`MaterialTrace` 字段：`applicationId / versionId / versionNo / kind / current / items[]`；`items[]` 含 `claimReadable / claimFamilyId / claimVersionNo / claimText / verificationStatus / claimSourceType / identityStatus / pendingIdentity / evidence[] / note`；`evidence[]` 含 `page / paragraph / charStart / charEnd / resumeVersionId / docPage / statementSource / matchesSnapshot`（定位四要素可空，paragraph 1-based 且可为 null）。

查询次数：审批 1 次（`findByUserId` 后按版本 id 建索引）、每个申请 1 次版本读取、每个不重复 jobId 1 次职位读取；无新表、无 N+1。

---

## 8. 页面和路由

| 路由 | 页面 | 本轮变化 |
|---|---|---|
| `/applications`、`/materials` | `ApplicationsView.vue` | 新增材料类型·当前版本、当前审批状态两列；后端职位名优先；`/materials` 显示"求职材料工作区"标题；`createJobId` 遗留参数改 by-job 幂等 |
| `/applications/:applicationId` | `ApplicationDetailView.vue` | 补 Application ID、服务端当前版本指针、审批前核对区、生成前核对条、版本抽屉追溯视图、历史版本"是否当前"列 |
| `/jobs` | `JobsView.vue` | "创建申请" → "材料工作区"（by-job 幂等） |
| `/jobs/:jobId` | `JobDetailView.vue` | 已有 `ensureApplicationForJob`，本轮未改 |
| `/matches` | `MatchesView.vue` | "用该简历版本创建申请" → "进入该职位的材料工作区"（by-job 幂等） |

三处入口统一链路：`ensureApplicationForJob(jobId)` → `POST /api/v1/applications/by-job/{jobId}`（幂等 create-or-get）→ `router.push('/applications/{id}')`。不重复创建、不自动生成、不自动批准、不自动投递。

---

## 9. 材料版本管理

- **版本不可变**：编辑 = 追加新版本（`PUT /{id}/content` → `USER_EDIT`），旧版本正文/哈希原样保留；本轮未触碰写路径。
- **当前版本**：服务端 `ApplicationVersionRepository#findCurrent`（同 kind 内最大 `version_no`）通过 `current-versions` 端点显式下发 `versionId`；前端 `ApplicationsView` 列表、`ApplicationDetailView.currentVersion`、`ApprovalPanel.currentVersion`、历史版本表、版本抽屉全部按指针判定，**删掉所有 `Math.max(...versionNo)` / `reduce(max)` 前端推断**。指针加载失败时 `currentVersion = null`，批准入口禁用（fail-closed，不回退猜测）。
- **历史版本**：抽屉查看完整正文 + cause + generator + 该版本自己的引用 + 追溯；旧版本 `current=false`，不可审批（服务端 42210 是真正边界，前端隐藏按钮不是授权依据）。
- **上限 50**：达到上限时既有 42211；前端 `generateDraft` / `saveEdit` 的 `isVersionLimitError` 分支明示"已达上限（50），历史版本不删除，如需继续请新建申请"，无静默裁剪。

---

## 10. Claim / Evidence 追溯

- **历史隔离**：`TRACE` 端点读 `store.findRefs(userId, versionId)` —— 版本保存时一次性定格的快照，只含 `claimId / evidenceId / role`；按快照里的**版本级 claimId** 批量读 `ClaimService.claimTrace`（Claim 版本不可变，原文不串版）。**不拿当前 Claim 集合替代历史材料引用**（单测 `historicalVersionKeepsItsOwnSnapshot` 覆盖）。
- **事实层**：`claimText`（原文）、`claimFamilyId`、`claimVersionNo`、`verificationStatus`、`claimSourceType`、`identityStatus` / `pendingIdentity`。身份待定族如实标注"不参与生成"，不当作正常已验证事实。
- **证据层**：`page / paragraph / charStart / charEnd / resumeVersionId / docPage / statementSource / matchesSnapshot`。paragraph 为 `null` 时展示"段落：无法确定（允许为空）"，**不折算成 0 或 1**。
- **不伪造**：事实软删除/不存在 → `claimReadable=false` + `note`（不编造内容）；快照指定的证据不在当前有效证据中（已被替代/删除）→ `evidence=[]` + `note`（不拿别的证据冒充）。
- **定位上下文**：前端"查看原文定位上下文（E.13）"按钮按需调用 `GET /api/v1/claims/evidence/{id}/location`；`locatable=false` 时展示服务端真实 `failureReason`（`locationFailureText`），不猜测。简历名称/版本标题由该接口提供，不在聚合端点重复拼装。

---

## 11. 生成准入

- 复用 `POST /api/v1/applications/{id}/generate`（`local-template-v1` 规则模板，非 LLM）。
- 生成前信息条明确：当前职位（含 jobId）、Application ID、材料类型、操作=生成草稿、用户主动点击。
- 既有准入不变：`MaterialGenerationService` → `ClaimService.factsForGeneration`（D-1 最新版本 + D-2 陈述 + pending_identity 排除），无可用 verified Claim 返回既有 422 且**不创建材料版本**；匹配分数高不绕过准入；`modelStatus=NOT_CONFIGURED` / `applicationStatus=drafted` 明示草稿语义。
- 生成成功只追加草稿版本并重拉版本列表与当前版本指针；**不自动批准、不自动投递**。

---

## 12. 审批流程

- 新增"审批前核对"区：Application ID、职位、材料类型、当前版本号（含服务端指针 ID）、完整 `contentHash`、完整材料正文 `<pre>`、本版本 Claim 引用列表。
- `ApprovalPanel` 只接收 `currentVersionId` 指针判定可审批版本；批准仍走 `POST /{id}/approvals`，`content_hash` 由服务端取版本记录精确绑定，客户端不传哈希。
- 语义不变：仅当前版本可审批（旧版本 42210）；重复批准幂等；终态重批 40911；单次消费（CAS）；拒绝审计 REQUIRES_NEW；作废为 `VOIDED`。
- 状态展示按真实枚举 `approved / voided / consumed`；无审批显示"未审批（草稿）"；`approved` 且 `expiresAt` 已过显示"已批准（已过期）"（派生提示，不改数据库状态）；**批准成功不显示为已投递**，页面无消费/投递按钮。
- 可靠性如实标注：`persistence=in_memory` / `reliable=false` 未改，审批记录内存承载、重启丢失，不能作为真实投递依据。

---

## 13. 版本上限与并发保护

本轮**未修改**任何写路径（生成 / 编辑 / 审批 / 消费），既有保护原样保留：

- 每 `application × kind` 50 版本上限，内存与 JDBC 共用 `MAX_VERSIONS_PER_KIND`，达上限 42211 拒绝、不删除不覆盖。
- E.10-C / N-7 父行锁协议：`ApplicationRepository#lockByIdAndUserId` → 读水位 → 判上限 → 分配 versionNo → INSERT，三条写路径均接入；审批 `approve/consume` 锁顺序 `applications → approvals → application_versions` 不变。
- `findCurrentForUpdate`（当前读）与 42210 判定口径不变。
- 新增的 `MaterialsOverviewService` **只读**，不取锁、不写状态、不参与并发水位判定。

---

## 14. 租户隔离

| 证据 | 结论 |
|---|---|
| `MaterialsController` 三端点 `currentUserProvider.requireCurrentUserId()` | userId 只来自服务端认证上下文，客户端不可传 |
| `overview` → `applications.findByUserId(userId, Query)` | 列表天然按用户过滤；`jobs.findByIdAndUserId(id, userId)` 取职位名；`approvals.findByUserId(userId)` 只读本人审批；`store.findVersions(userId, ...)` 带 userId |
| `currentVersions` / `trace` → `requireApplication` (`findByIdAndUserId`) | 跨用户/不存在统一 404（40409），不泄露存在性 |
| `trace` → `store.findVersion(userId, applicationId, versionId)` | 版本归属校验，跨用户/不存在 40410 |
| `ClaimService.claimTrace` → `claims.findByClaimIds(userId, ids)` + `evidence.findCurrentByClaimIds(userId, ids)` | 事实与证据读取均带 userId，不混入他人 Evidence |
| 单测 `crossUserAccessIsRejected` / `overviewDoesNotLeakOtherUsersApplications`、HTTP 测试 `crossUserRejected` | 真实断言覆盖（401 / 40409 / 列表不串用户） |
| 前端 | 无 userId 参数；隐藏按钮不作为授权依据 |

---

## 15. 测试统计

命令：`cd jobpilot/server && mvn -q test`（2026-11-30 21:31 GMT+8 前后，Surefire XML 独立统计，105 个 `TEST-*.xml`）。

| 指标 | 数值 |
|---|---|
| 测试类 | **105** |
| 运行（tests） | **1174** |
| **PASS** | **1097** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **77** |
| BLOCKED（真实库，与 SKIPPED 同一批，不重复计入总数） | **77** |
| NOT_RUN | 见 §17 |

与上一轮 E.14（1156 / 1079 / 0 / 0 / 77，103 类）相比：**+18 运行、+18 PASS，FAIL/ERROR/SKIPPED 不变**。新增 18 例全部 PASS，无 SKIPPED 计入 PASS，无 BLOCKED/NOT_RUN 计入 PASS。

| 新增测试类 | 用例数 | 结果 | 覆盖点 |
|---|---|---|---|
| `MaterialsOverviewServiceTest` | 11 | 11 PASS | 列表维度（职位名/公司/当前版本号/审批状态/真实更新时间）；当前版本指针前移（追加 v2 后 cause=user_edit）；追溯返回事实原文/验证状态/来源类型/证据定位/快照一致；历史版本读自己的引用（v2 无引用、v1 有引用且 current=false）；事实软删除不可读 + note；快照证据已被替代如实标记；pending_identity 标注；过期审批派生信号且枚举不变；无审批不伪造；跨用户 40409；概览不串用户、职位名取不到为 null |
| `MaterialsEndpointTest` | 7 | 7 PASS | 三端点匿名 401 40101；overview 200 字段；current-versions 200 指针；trace 200 结构；跨用户 40409；版本不存在 404；非法 status 400 |

**E.15 要求的后端覆盖项对照**（既有测试 + 本轮新增）：Application/Version 用户隔离、历史版本读取、当前版本指针、编辑追加版本、历史不可变、50 上限、42211 映射、Claim 引用归属、Evidence 归属、pending_identity 排除、无可用事实不创建版本、审批 content_hash、旧版本不能审批、终态不可重批、重复批准幂等、审批成功不等于投递 —— 均由 `ApplicationServiceTest` / `ApplicationEndpointTest` / `ApplicationApprovalWorkflowTest` / `ApplicationConsistencyTest` / `ApplicationVersionLockProtocolTest` / `ApprovalServiceTest` / `ApprovalEndpointTest` / `MaterialGenerationServiceTest` 及本轮两个新类覆盖；**未通过修改生产业务语义来满足测试**。

**前端检查**

| 命令 | 结果 |
|---|---|
| `npx vue-tsc --noEmit` | **PASS**（exit 0，无类型错误） |
| `npm run build` | **PASS**（`✓ built in 1.76s`，exit 0） |

构建仅有既有的 `Some chunks are larger than 500 kB` 提示（非错误、非本轮引入）。未新增前端测试框架、未新增依赖（`server/pom.xml` mtime 2026-11-29 16:21、`web/package.json` mtime 2026-11-23 21:52，均未改动；pom `<dependency>` 仍 13 项）。

---

## 16. BLOCKED

| 项 | 原因 |
|---|---|
| 77 例真实 JDBC 集成测试（含 `JdbcApplicationVersionRepository` / `JdbcGenerationClaimRefRepository` / `JdbcApprovalRepository` 系列） | 未启动 Docker、未连接 MySQL、未执行 SQL/Flyway；**SKIPPED 未计为 PASS** |
| 新增只读端点在真实库上的查询计划 / 索引命中 | 需 MySQL；当前实现为"审批一次读 + 按申请读版本 + 按 jobId 缓存职位"，无新表 |
| 版本/引用快照与审批的落库一致性 | `app.persistence.mode=memory`（Q-17/Q-18 冻结缺口），重启丢失，未落库 |

---

## 17. NOT_RUN

| 项 | 说明 |
|---|---|
| 浏览器端交互（`/materials` 跳转、追溯抽屉高亮、定位按钮、审批核对区） | 需后端 + MySQL；本轮只做类型检查与构建 |
| 前端组件/API 自动化测试 | 无框架，禁止新增依赖 |
| 真实 AI 服务下的生成成功路径（503 分支之外） | 未启动 AI 服务；本轮未修改 FastAPI/Pydantic，AI 测试无需重跑 |
| 真实投递/消费后的端到端展示 | 系统无投递能力，本阶段明确不实现 |

---

## 18. V1–V18 哈希核验

比对基线：`E.10-C-N7-N8-N9-phase0-baseline.md` §3.1（该组值在多份报告中重复且从未变化）。

| 文件 | SHA-256（本轮实测） | 判定 |
|---|---|---|
| V1__create_users.sql | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` | MATCH |
| V2__create_user_sessions.sql | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` | MATCH |
| V3__create_user_profiles.sql | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` | MATCH |
| V4__create_resumes.sql | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` | MATCH |
| V5__create_resume_versions.sql | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` | MATCH |
| V6__alter_resumes_add_current_version_fk.sql | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` | MATCH |
| V7__create_jobs.sql | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` | MATCH |
| V8__create_job_field_provenance.sql | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` | MATCH |
| V9__create_job_matches.sql | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` | MATCH |
| V10__alter_jobs_add_user_id_unique.sql | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` | MATCH |
| V11__alter_job_matches_decisions.sql | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` | MATCH |
| V12__create_action_logs.sql | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` | MATCH |
| V13__create_claims.sql | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` | MATCH |
| V14__create_claim_evidence.sql | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | MATCH |
| V15__create_applications.sql | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` | MATCH |
| V16__create_application_versions.sql | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` | MATCH |
| V17__create_generation_claim_refs.sql | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` | MATCH |
| V18__create_approvals.sql | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` | MATCH |

**统计：matched=18 / mismatched=0 / total=18。** 未执行任何数据库迁移。

---

## 19. V19 检查

`find server/src/main/resources/db/migration -name 'V19*'` → **无结果**；迁移目录共 18 个 `V*.sql`。未创建 V19。

---

## 20. ADR 核验

| 文件 | mtime | 判定 |
|---|---|---|
| `docs/adr/ADR-001-spring-boot-version.md` | 2026-11-23 20:08 | 未修改 |
| `docs/adr/ADR-002-user-sessions.md` | 2026-11-23 20:00 | 未修改 |
| `docs/adr/ADR-003-mysql-version.md` | 2026-11-23 20:12 | 未修改 |

`server/src/main/resources/application.yml` mtime 2026-11-29 17:06（早于本轮），`app.persistence.mode: memory` 未改；`persistence=in_memory` / `reliable=false` 标注未改（源码中 11 处保持原样）。全仓检索无 Redis / MQ / LangGraph 实际引入（仅注释与业务文本中提及）。

---

## 21. Git 状态

```
分支：main
提交数：0（未提交、未推送）
git status --short：
?? .env.example   ?? .gitattributes   ?? .gitignore   ?? ai/
?? docker-compose.yml   ?? docs/   ?? nginx/   ?? scripts/
?? server/   ?? web/
```

与阶段零基线一致（10 项未跟踪），本轮**未执行 git add / commit / push / checkout**。

---

## 22. 未解决问题

| 编号 | 问题 | 影响 | 建议 |
|---|---|---|---|
| R-1 | 材料版本、引用快照、审批仍为进程内存承载（Q-17/Q-18 冻结缺口），重启丢失 | 历史不可用；前端已如实提示"版本历史可能已丢失" | 待迁移授权后按 V16–V18 落库并联调 |
| R-2 | 77 例真实库用例 BLOCKED | 只读聚合在真实库上的查询代价/索引未验证 | 授权 Docker 后跑 JDBC 测试 + `EXPLAIN` |
| R-3 | 浏览器交互 NOT_RUN | 页面行为未经真机验证 | 需后端 + MySQL 后人工/自动化验收 |
| R-4 | 数据库层无 application 级"当前版本指针"列 | E15-4 已通过 `current-versions` 端点把 `findCurrent` 口径显式下发、前端不再推断；但 DB 层仍无独立指针 | 冻结约束禁止新增列/迁移，登记不擅自实现 |
| R-5 | 审批枚举只有 `approved/voided/consumed`，无独立 `expired` 状态 | "已过期"仅能作展示派生信号，不改变数据库状态（符合 E15-9 约束） | 保持现状，不新增状态 |
| R-6 | E.13 定位接口对陈述类证据返回 `locatable=false` + `failureReason` | 无简历原文锚点，前端如实显示原因，不伪造定位 | 保持现状 |
| R-7 | Vite 构建提示 `Some chunks are larger than 500 kB` | 既有告警，非错误、非本轮引入 | 后续按需做代码分割（不在本阶段范围） |

---

## 停止条件确认

- E.15 已完成并**停止**；未开始 E.16。
- 未启动 Docker、未连接数据库、未执行 SQL/Flyway、未改 `persistence` / `reliable`、未提交 Git。
- 交付物：可运行代码（后端编译 + 1174 例测试 + 前端 `vue-tsc` / `build` 全通过）、测试结果、本实施报告与阶段零基线报告。

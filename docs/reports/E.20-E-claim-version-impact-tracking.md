# E.20-E：事实变更后的影响追踪与人工复核入口

- 阶段：E.20-E
- 执行时间：2026-12-03 21:16–21:24（GMT+8）
- 交付内容：usages 增加「引用的事实版本」维度（当前/旧版本）+ 前端按事实版本分组 + 材料详情复核入口 + 保存后重新拉取影响面
- **最终状态：PARTIAL**（实现与后端验证通过；前端交互与真库验证 NOT_RUN）

---

## A. 现状核验（只读结论）

### A.1 七个必答问题

| # | 问题 | 结论 | 证据 |
|---|---|---|---|
| 1 | 更新后 claimId / familyId / versionNo 的关系 | 新 claimId = `claimId(familyId, nextVersionNo)`；**familyId 不变**；versionNo+1；状态回落 `NEEDS_REVIEW`；`supersedesId` 指向上一条记录的数据库 id | `ClaimService.modify()` L230–260 |
| 2 | usages 每条引用能否识别实际引用的 Claim 版本 | **改造前不能**：`ClaimUsage` 只有材料侧字段，**没有 claimId / claimVersionNo**。只能整体按族聚合 | E.20-C/D 的 DTO |
| 3 | 能否可靠比较"引用版本 vs 族当前版本" | **改造前不能**（缺 2 的字段）。改造后可以：`ClaimService.currentOfFamily()` = `findByFamily` → 排除软删除 → 取 `versionNo` 最大 | 新增方法，复用 `pendingIdentityClaims` 同款口径 |
| 4 | 材料当前版本 / 历史版本 | 能。`currentVersion` 来自服务端指针 `store.findCurrent`，前端不按版本号推断 | E.20-C 既有实现 |
| 5 | 能否从 usage 定位到材料详情 | 能到**申请详情页**：`/applications/{applicationId}`。**不能深链到具体版本**——`ApplicationDetailView` 没有 `route.query` 版本参数处理，用户需在页内自行打开版本抽屉 | `router/index.ts`、`ApplicationDetailView.vue` |
| 6 | 能否识别已批准/已消费/已撤销/无审批 | 能。`approved / voided / consumed / null` 全部来自真实审批记录（`approvals.findByUserId` 按版本建索引），**不靠版本新旧推断** | E.20-D 实现 |
| 7 | 修改 Claim 后前端是否**自动刷新**影响面 | **改造前不刷新**：E.20-D 只把 `usages` 置 `null`（清空），未重新拉取；用户需手动再点"查看引用情况" | `onEdit()` 旧实现 |

### A.2 由核验得出的唯一必要缺口

第 2、3、7 项是真实缺口。其中 2 是**数据缺口**（必须改后端），3 依赖 2，7 是前端行为缺口。

**注意**：这不是"猜测字段语义"——`GenerationClaimRef.claimId` 的注释明确写着"Claim **版本级**业务 ID（记录引用那一刻的版本），绝不保存 family ID 后动态读取最新内容冒充历史引用"。所以引用确实指向某个具体版本，只是此前没有把它返回给调用方。

---

## B. 功能说明

### B.1 当前版本引用如何识别

```java
// 一次取族当前版本（只读，不改任何状态）
Claim familyCurrent = claimService.currentOfFamily(userId, familyId).orElse(targetClaim);
boolean referencesCurrentClaimVersion = hit.ref().claimId().equals(familyCurrent.claimId());
```

要点：**以入参 claimId 所在族的当前版本为准**，不以入参本身为准。用旧版本 id 查询时，分类结果与用新版本 id 查询一致（有专门用例覆盖）。

### B.2 旧版本引用如何识别与呈现

`referencesCurrentClaimVersion == false` → 归入"仍引用旧事实版本"分组，前端排在最前并配 warning 提示，措辞明确：

> 旧版本引用不等于事实错误。这些材料生成时引用的是该事实的较早版本，引用快照不会被自动改写。是否需要重新生成并重新审批，由你判断。

后端 `note` 同步给出："有 N 条引用仍指向该事实的旧版本（当前版本为 vX）……系统不会自动改写"。

### B.3 无法判断如何展示

引用目标事实版本已不可读（软删除）时**无法判定归属**，只计 `unreadableRefCount`，不进任何分组、不猜归属。前端单独一组"无法判断的引用（N）"，文案说明"只保留数量、不猜测归属"。

### B.4 审批状态如何取得

`approvals.findByUserId(userId)` 一次读入，按 `applicationVersionId` 建索引（`putIfAbsent` 取最新一条），逐行取状态。**`consumed` 与 `approved` 严格分开**，有专门用例 `usagesConsumedApprovalIsNotApproved` 断言 `consumed` 不计入 `approvedUsages`。

### B.5 人工复核如何进入材料详情

每行提供「打开材料」按钮 → `router.push('/applications/{applicationId}')`。进入后用户可看到材料正文、版本号、类型、cause、引用追溯、审批状态、版本对比（E.20-A 已交付的能力）。

**没有新增第二套材料详情页**，复用既有 `ApplicationDetailView`。

**语义边界（重要）**：「打开材料」只表示"用户去人工看"，**不代表已复核**。系统内**没有持久化的复核工作流**，因此前端不显示"已复核/已处理/已修复/已同步"，也不在内存里打任何完成标记——页面明确写"系统不记录'已复核'状态"。

### B.6 保存后如何刷新

```ts
const updated = await updateClaimContent(...)
usages.value = null            // 旧结论立即作废，绝不当成最新
acknowledgedClaimId.value = null
detail.value = updated         // 新版本的 claimId / versionNo
await reload()
await loadUsages()             // 按新版本重新拉取
```

刷新失败时：`loadUsages` 内部设置 `usagesError`，界面显示错误 + 保留"重新查询"按钮，**不显示旧数据**。
保存本身已成功，**不因刷新失败回滚**，也不会重复提交（`acting` 门控 + 单次调用）。

### B.7 展示分组（互斥、不重复）

| 组 | 条件 | 位置 |
|---|---|---|
| 仍引用旧事实版本的材料 | `!referencesCurrentClaimVersion` | 第 1 组（最需判断） |
| 引用当前事实版本的材料 | `referencesCurrentClaimVersion` | 第 2 组 |
| 无法判断的引用 | 不可读，仅有数量 | 第 3 组（只有提示，无明细） |

**审批状态是行属性，不是分组**——若把"已批准"也做成分组，同一条引用会在两个组里出现两次，与任务书"不要重复展示同一条引用"冲突。因此在概览行给出计数（已批准 N 条 · 审批已消费 M 条），逐行用标签展示。

---

## C. 文件变更

BEFORE 备份：`backups/E20-E-20261203T131655Z/`（5 文件 + BEFORE/AFTER 清单）
**备份一致性：5/5 MATCH**（逐文件 SHA-256 比对通过后才开始改）

| # | 文件 | BEFORE SHA-256 | AFTER SHA-256 | 行数 | diff |
|---|---|---|---|---|---|
| 1 | `server/.../claim/service/ClaimService.java` | `1f9378fc436e89f1cd26f6288b5ef501dbd662557b6258683bc9f698ea2bfe90` | `a4a92295f574d17cdb4509dbd28143c186e9b794b72abb04150054f29c0f6fa9` | 790 → 811 | +20 / −0 |
| 2 | `server/.../application/service/MaterialsOverviewService.java` | `77d73341a3dfd7d1a755c22775533804a8cf110659f50aa5eeac7ced01cb25c0` | `49e66fbc8eafe5b87c12ceb250a70b7afa6ecc926fa736c0cebc4b7ed0b64115` | 736 → 772 | +48 / −12 |
| 3 | `server/src/test/.../web/MaterialsEndpointTest.java` | `509ca876cf364f513252fa23e563b1de0d5179853ff054e752c5cfdda85b4bc0` | `0c3fa0c63c4a2bd5d4bbfd33c6b34acac6d27206014c24c729f53d5438df7c21` | 672 → 773 | +90 / −2 |
| 4 | `web/src/api/claims.ts` | `6e9e5e433fb8bab75449c42d831937707c81206146c995e3e5f4c5493afb6cef` | `85b6341c25590f89037b0beca5b7a3997071c7d4c621b800c59285cc3907c4f6` | 278 → 292 | +14 / −0 |
| 5 | `web/src/views/ClaimsView.vue` | `c7fbf4aa98311a960cc21007d7daf5a1225ea64bdd4c4a01ef93e42648e83a1f` | `c920d92a0e6dde3475bf55cb75c55fc6df4dfb356d0e110a95518fdbd1189916` | 1013 → 1296 | +158 / −44 |

**新增 / 删除文件：无。**

### C.1 删除行性质（逐条核对，非功能删除）

| 文件 | 删除内容 |
|---|---|
| `MaterialsOverviewService` | `Map<String,String> familyByClaimId` 改为 `Map<String,Claim> claimById`（需要版本号）；`hitFamily` 判断改为 `refClaim`；排序链加一层；DTO 注释改写 |
| `MaterialsEndpointTest` | 旧 `seedClaim` 函数体被链式版本化实现替换（`supersedesId` 支持） |
| `ClaimsView` | 单表模板被三组模板替换；概览统计行改写 |

### C.2 行尾与 BOM（全部保持）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `ClaimService.java` | LF ×790、无 BOM | LF ×811、无 BOM |
| `MaterialsOverviewService.java` | LF ×736、无 BOM | LF ×772、无 BOM |
| `MaterialsEndpointTest.java` | LF ×672、无 BOM | LF ×773、无 BOM |
| `claims.ts` | LF ×278、无 BOM | LF ×292、无 BOM |
| `ClaimsView.vue` | **CRLF ×1013**、无 BOM | **CRLF ×1296**、无 BOM（`loneLF=0`） |

### C.3 核心 diff

**新增只读方法（ClaimService）**

```java
public Optional<Claim> currentOfFamily(long userId, String claimFamilyId) {
    requirePositive(userId, "userId");
    String family = requireText(claimFamilyId);
    return claims.findByFamily(userId, family).stream()
            .filter(claim -> !claim.isDeleted())
            .max(Comparator.comparingInt(Claim::versionNo));
}
```

**DTO 加性扩展**

```java
+ claimId, claimVersionNo, referencesCurrentClaimVersion   // ClaimUsage
+ familyCurrentClaimId, familyCurrentVersionNo             // Report
+ currentClaimVersionUsages, staleClaimVersionUsages       // Report
```

**前端分组（互斥）**

```ts
const staleClaimRefs = computed(
  () => usages.value?.usages.filter((row) => !row.referencesCurrentClaimVersion) ?? [])
const currentClaimRefs = computed(
  () => usages.value?.usages.filter((row) => row.referencesCurrentClaimVersion) ?? [])
```

---

## D. 验证结果

| # | 命令 | 退出码 | tests | PASS | FAIL | ERROR | SKIPPED |
|---|---|---|---|---|---|---|---|
| 1 | `./mvnw -q compile` | 0 | — | — | — | — | — |
| 2 | `./mvnw -q -Dtest=MaterialsEndpointTest test` | 0 | 31 | 31 | 0 | 0 | 0（4.013 s） |
| 3 | `./mvnw -Dtest='MaterialsEndpointTest,MaterialsOverviewServiceTest,ClaimServiceTest,ClaimEndpointTest,ClaimConcurrencySafetyTest,ClaimBatchReviewServiceTest,MatchAdmissionRegressionTest,ApplicationEndpointTest,ApplicationApprovalWorkflowTest,FrontendApiContractTest' test` | 0 | **132** | 132 | 0 | 0 | 0（18 s） |
| 4 | `cd web && npm run typecheck` | 0 | — | — | — | — | — |
| 5 | `cd web && npm run build` | 0 | — | — | — | — | —（1.96 s） |
| 6 | `cd web && node scripts/check-routes.mjs` | 0 | — | PASS `routes=14 aliases=2 nav=9` | — | — | — |

### D.1 本阶段新增后端测试（4 例，全 PASS）

| # | 用例 | 断言 |
|---|---|---|
| 1 | `usagesSeparateCurrentAndStaleClaimVersions` | 族 v1/v2，材料分别引用 → 用**旧版本 id** 查询仍得 `familyCurrentVersionNo=2`、`currentClaimVersionUsages=1`、`staleClaimVersionUsages=1`，逐行 `claimVersionNo` 与 `referencesCurrentClaimVersion` 正确 |
| 2 | `usagesCountMultipleStaleClaimVersions` | 族 v1/v2/v3，材料引用 v1 与 v2 → `stale=2`、`current=0` |
| 3 | `usagesMaterialCurrentButClaimStale` | 材料是**当前版本**但引用**旧事实版本** → `currentVersionUsages=1` 且 `staleClaimVersionUsages=1`（两个维度不混用） |
| 4 | `usagesFamilyCurrentNotCited` | 族当前 v2 未被任何材料引用，材料只引用 v1 → 仍如实返回 `familyCurrentVersionNo=2` |

### D.2 测试过程中被领域不变量拦下一次（如实记录）

首轮 4 个新用例全部 ERROR：

```
java.lang.IllegalArgumentException: 非首版必须指向上一版（supersedesId 不能为 null）
    at com.jobpilot.claim.domain.Claim.<init>(Claim.java:98)
```

原因是我用 `versionNo=2` 直接插记录、`supersedesId` 传 `null`。这是**测试种子写错**，不是产品缺陷——恰好证明 `Claim` 的版本链不变量是有效的。改为链式构造（v2.supersedesId = v1.id）后 4/4 通过。

### D.3 NOT_RUN / BLOCKED

| 项目 | 状态 | 原因 |
|---|---|---|
| 前端交互（保存后重载、分组渲染、取消编辑、重复点击等 8 项） | **NOT_RUN** | 项目无前端测试框架（无 vitest），且任务书禁止擅自安装依赖、不授权启服务 |
| E.20-D 遗留的 10 项前端交互用例 | **仍为 NOT_RUN** | 同上，**未改写成 PASS** |
| 真实 MySQL 上的影响面 / 事实版本解析 | **NOT_RUN** | 不授权连接数据库；版本与引用由 memory Store 承载 |
| 浏览器端到端点击 | **NOT_RUN** | 不授权启动服务 |
| E.19-B2 全量 76 例 JDBC 套件 | **NOT_RUN** | 与本次改动无关且需连库 |

---

## E. 安全约束

| 约束 | 确认 | 依据 |
|---|---|---|
| 未修改历史材料 | **是** | 未调用 `appendVersion` / `removeVersion` / `editContent`；本功能不生成任何材料版本 |
| 未改变 `content_hash` | **是** | 未触碰 `application_versions` 写路径 |
| 未改变审批状态 | **是** | 只读 `approvals.findByUserId`；未调用 `compareAndConsume` / `compareAndVoid` |
| 未自动重新生成 / 撤销 / 投递 / 发消息 | **是** | 代码中无 regenerate / void / apply / message 调用 |
| 未修改 `generation_claim_refs` | **是** | 只读 `findRefs` |
| 未新增数据库表或字段 | **是** | 仅 Java record 字段（DTO），无 DDL |
| 未修改 V1–V18 / 未创建 V19 | **是** | 迁移 18 个，`V19 = none` |
| 未修改 ADR | **是** | `a389d693… / 4891502b… / 8082a60b…` |
| `persistence=memory` | **未改** | `mode: memory` |
| 未连接 MySQL / 未执行 SQL 或 Flyway | **是** | 本阶段无任何 DB 连接 |
| 未操作 Docker | **是** | 未启停、未重启容器 |
| 未 Git commit / push | **是** | 0 commits，分支仍 `main` |
| 租户隔离 | **保持** | `userId` 仅来自 `CurrentUserProvider`；`currentOfFamily` 带 `userId`；跨用户仍 404 40407（既有用例） |
| 未改 E.20-A/B/C/D 无关代码 | **是** | `MaterialVersionDiffEngine a2c1703a`、`check-routes 78934538`、`ClaimUsageController 8f33e2e2`、`ApplicationDetailView 6feedf9f` 均未变 |

### E.1 前端构建

**必要性**：新增/改写了 `.vue` 模板（三组表格 + 分组标题），需要 Vite 编译验证；`vue-tsc` 不覆盖模板编译全部细节。

| 项 | 构建前 | 构建后 |
|---|---|---|
| `web/dist/index.html`（前 16） | `b2d7ab1c61cacb4a` | `89650472065f294b` |
| `web/dist` 文件数 | 40 | 40 |

**副作用**：`web/dist` 被运行中 nginx 挂载，静态资源已被运行中的 Nginx 读取到新版本；未重启容器，**未做也无法声称部署验证**。

---

## F. 最终状态

### **PARTIAL**

| 判定项 | 状态 |
|---|---|
| 后端补齐"引用的事实版本"维度与分类计数 | **PASS** |
| 前端按事实版本分组 + 复核入口 + 保存后重取 | **PASS（代码级）** |
| 新增后端测试 4/4 | **PASS** |
| 模块回归 132/132（10 类） | **PASS** |
| 前端类型检查 / 构建 / 路由检查 | **PASS** |
| BEFORE 备份与哈希核验 | **PASS（5/5 MATCH）** |
| 前端 8 项交互用例 | **NOT_RUN** |
| E.20-D 遗留 10 项交互用例 | **NOT_RUN**（未改写为 PASS） |
| 真实 MySQL 路径 | **NOT_RUN** |

**为何不是 PASS**：用户点击后的真实行为一次都没在浏览器里验证过；真库路径也未跑。
后端分类逻辑有 4 个用例支撑，前端只有类型与构建证据。

### 遗留

| # | 事项 | 说明 |
|---|---|---|
| 1 | 无深链到具体材料版本 | 只能到申请详情页；如需 `?versionId=` 深链要改 `ApplicationDetailView`，超出本阶段范围 |
| 2 | 无持久化复核工作流 | 系统不记录"已复核"，属产品能力缺口；如需需新表（V19 未授权） |
| 3 | 前端无测试框架 | 交互用例无法自动化，需单独授权引入 vitest |
| 4 | E.20-B 路由盲区 | 按任务书要求**未处理** |
| 5 | 扫描上限 50 页 | 超大账号可能截断（已显式 `note`） |

---

## 审计信息

| 项 | 值 |
|---|---|
| 备份 | `backups/E20-E-20261203T131655Z/`（5 文件 + BEFORE/AFTER，5/5 MATCH） |
| 日志 | `/tmp/e20e_compile.log`、`/tmp/e20e_ep2.log`、`/tmp/e20e_batch.log`、`/tmp/e20e_tsc.log`、`/tmp/e20e_build.log`、`/tmp/e20e_routes.log` |
| 报告 | `docs/reports/E.20-E-claim-version-impact-tracking.md`（SHA-256 见同名 `.sha256`） |
| Git | 分支 `main`，0 commits，未跟踪 607（本阶段未新增代码文件） |

E.20-E 完成并停止，未进入 E.20-F。

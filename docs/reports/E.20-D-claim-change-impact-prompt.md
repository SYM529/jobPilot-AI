# E.20-D：事实变更前的材料影响提示

- 阶段：E.20-D
- 执行时间：2026-12-03 21:08–21:14（GMT+8）
- 交付内容：影响面补齐**真实审批状态**（后端加性字段）+ 前端风险提示与保存前知情确认 + 5 例端点测试
- **最终状态：PARTIAL**（实现与已授权验证通过；浏览器交互与真库验证 NOT_RUN）

---

## A. 功能说明

### A.1 用户操作流程

```
打开事实详情
   → 影响面区块（默认显示"尚未查询"，可主动点"查看引用情况"）
   → 点"修改（生成新版本）"：若尚未查询，自动查询一次再进入编辑
   → 编辑框上方显示本次修改的影响统计
   → 点"保存为新版本"：若存在已批准引用 → 弹出知情确认（可取消）
   → 确认后保存（生成新版本；旧版本与已批准内容都不动）
```

关键取舍：**确认框只放在"保存"那一刻**，不放在"点修改"时。用户点开编辑只是想看看影响面时，不该被弹窗拦住。

### A.2 展示的影响信息

| 字段 | 来源 | 说明 |
|---|---|---|
| 申请标识 | `applicationId` + 可点击跳转 | 链接到 `/applications/{id}` |
| 职位名 | 真实 `jobs.title` | 查不到显示"职位信息不可用"，不编造 |
| 材料类型 / 版本号 | `kind` + `versionNo` | 简历 / 求职信 / 打招呼语 / 回复 |
| **当前 / 历史** | 服务端 `currentVersion`（服务端指针，不由前端按版本号推断） | 标签区分 |
| **审批状态** | **真实审批记录**（`approved / voided / consumed / 尚无审批`） | 已过期时显示"已批准（已过期）" |
| 引用位置 | `bulletIndex` + `role` | 主证据 / 辅助 |
| 不可读引用数 | `unreadableRefCount` | 单独提示，不并入明细 |

### A.3 已批准材料的风险提示（本阶段核心）

当 `approvedUsages > 0` 时，影响面顶部显示 warning 级提示，明确三件事：

1. 有 N 条引用落在**已批准**材料版本上；
2. 已批准材料**保留批准时的正文与 content_hash，不会因这次修改被改动或自动撤销审批**；
3. 但新事实与已批准内容会出现差异，**是否重新生成并重新审批由用户判断**。

保存时再弹一次知情确认，按钮为「我已了解，继续保存」/「取消修改」。取消则**不保存**，编辑内容保留。

若影响面查询失败（`usageRisk === null`），不假设"没有影响"，而是弹「无法确认影响范围 / 仍要保存 / 取消」——
**"查不到"不等于"安全"**。

### A.4 空状态与异常状态（五种，互不冒充）

| 状态 | 呈现 |
|---|---|
| 尚未查询 | "尚未查询"（**不显示成"没有引用"**） |
| 加载中 | 按钮 loading |
| 无引用 | success 提示"目前没有材料引用，修改不会影响已生成的材料" |
| 仅不可读引用 | info 提示"没有可展示明细，但存在无法读取的引用记录……这不等于没有被引用" |
| 查询失败 | error 提示 + 编辑区 warning "保存前会再次提示你确认" |

---

## B. 文件修改

BEFORE 备份：`backups/E20-D-20261203T130815Z/`（4 个文件 + `SHA256SUMS-BEFORE.txt` + `SHA256SUMS-AFTER.txt`）
**备份一致性：4/4 MATCH**（逐文件 SHA-256 比对通过后才开始改代码）

| # | 文件 | 修改前 SHA-256 | 修改后 SHA-256 | 行数 | diff |
|---|---|---|---|---|---|
| 1 | `server/.../application/service/MaterialsOverviewService.java` | `713824276505e1298b82aef6488f3c2b396ebbcf1e11e8a4b0b1697d210dbb63` | `77d73341a3dfd7d1a755c22775533804a8cf110659f50aa5eeac7ced01cb25c0` | 704 → 736 | +35 / −3 |
| 2 | `server/src/test/.../web/MaterialsEndpointTest.java` | `cdc79c4755c12445ce78e4ef3d823aad45de57c346024cef42c3699916fe3d9e` | `509ca876cf364f513252fa23e563b1de0d5179853ff054e752c5cfdda85b4bc0` | 566 → 672 | +93 / −0 |
| 3 | `web/src/api/claims.ts` | `a64c4ceccab059936719227800e68bea3724cd91110ded9c365dfd17c9e99b3e` | `6e9e5e433fb8bab75449c42d831937707c81206146c995e3e5f4c5493afb6cef` | 270 → 278 | +8 / −0 |
| 4 | `web/src/views/ClaimsView.vue` | `80cf161c9bb789ad5046bf857e2618e74c8ef8893150f147f31a42cc27c81d97` | `c7fbf4aa98311a960cc21007d7daf5a1225ea64bdd4c4a01ef93e42648e83a1f` | 1013 → 1175 | +153 / −6 |

**新增 / 删除文件**：无（本阶段只改既有文件，未新增商品代码文件）。

### B.1 行尾与 BOM（全部保持）

| 文件 | 修改前 | 修改后 |
|---|---|---|
| `MaterialsOverviewService.java` | LF ×704、无 BOM | LF ×736、无 BOM |
| `MaterialsEndpointTest.java` | LF ×566、无 BOM | LF ×672、无 BOM |
| `claims.ts` | LF ×270、无 BOM | LF ×278、无 BOM |
| `ClaimsView.vue` | **CRLF ×1013**、无 BOM | **CRLF ×1175**、无 BOM |

`ClaimsView.vue` 是全仓少数 CRLF 文件，本次逐次编辑后复核仍为纯 CRLF（`loneLF=0`），未混入 LF。

### B.2 核心 diff

**后端（`claimUsages` 内新增审批索引与计数）**

```java
// E.20-D：审批状态一次读入，按 applicationVersionId 建索引（与 overview 同口径：
// 只取每个版本最新一条），不逐行查审批、不靠版本新旧推断状态
Map<Long, Approval> approvalByVersion = new HashMap<>();
for (Approval approval : approvals.findByUserId(userId)) {
    approvalByVersion.putIfAbsent(approval.applicationVersionId(), approval);
}
```

```java
Approval approval = approvalByVersion.get(hit.version().id());
boolean approved = approval != null && approval.status() == ApprovalStatus.APPROVED;
if (approved) approvedUsages++;
...
usages.add(new ClaimUsage(..., current,
        approval == null ? null : approval.status().dbValue(),
        approval != null && approvalExpired(approval, now), ...));
```

`note` 增加两条如实说明：已批准引用数（含"不会改动已批准内容"的边界）、历史版本引用数。

**DTO 加性扩展**（`ClaimUsageReport` / `ClaimUsage`）

```java
+ approvedUsages        // 落在已批准材料版本上的引用数
+ historicalUsages      // 落在历史（非当前）材料版本上的引用数
+ approvalStatus        // approved/voided/consumed；null = 尚无审批
+ approvalExpired       // 派生信号
```

**前端（保存前门禁）**

```ts
async function onEdit(): Promise<void> {
  if (usages.value === null && !usagesLoading.value) await loadUsages()

  const risk = usageRisk.value
  if (risk === null) {
    // 查询失败：不假设"没有影响"
    await ElMessageBox.confirm('影响面查询失败，无法确认……', '无法确认影响范围',
      { confirmButtonText: '仍要保存', cancelButtonText: '取消', type: 'warning' })
  } else if (risk.hasApproved && acknowledgedClaimId.value !== claimId) {
    await ElMessageBox.confirm(`该事实被 ${risk.approved} 条已批准材料引用。……`,
      '该事实已被已批准材料引用',
      { confirmButtonText: '我已了解，继续保存', cancelButtonText: '取消修改', type: 'warning' })
    acknowledgedClaimId.value = claimId
  }
  // 取消时 return，不保存、不清空编辑内容
}
```

保存成功后把 `usages` 置空、`acknowledgedClaimId` 清空——内容变了，旧的影响面结论不再适用于新版本。

### B.3 后端是否新增查询/扫描

**没有新增扫描。** 复用 E.20-C 的反向聚合，只在同一次循环里补上审批索引与两个计数：

- 审批：`approvals.findByUserId(userId)` 一次读入（与材料概览同一口径），**不是**逐行查；
- 无新表、无新字段、无新索引、无迁移、无新错误码。

---

## C. 测试结果

| # | 命令 | 退出码 | tests | PASS | FAIL | ERROR | SKIPPED | 耗时 |
|---|---|---|---|---|---|---|---|---|
| 1 | `./mvnw -q compile` | 0 | — | — | — | — | — | — |
| 2 | `./mvnw -q -Dtest=MaterialsEndpointTest test` | 0 | 27 | 27 | 0 | 0 | 0 | 4.029 s |
| 3 | `./mvnw -Dtest='MaterialsEndpointTest,MaterialsOverviewServiceTest,ClaimEndpointTest,ClaimServiceTest,ApplicationEndpointTest,ApplicationApprovalWorkflowTest,FrontendApiContractTest' test` | 0 | **97** | 97 | 0 | 0 | 0 | 18 s |
| 4 | `cd web && npm run typecheck` | 0 | — | — | — | — | — | 7 s |
| 5 | `cd web && npm run build` | 0 | — | — | — | — | — | 1.96 s |
| 6 | `cd web && node scripts/check-routes.mjs` | 0 | — | PASS（`routes=14 aliases=2 nav=9`） | — | — | — | <1 s |

### C.1 本阶段新增后端测试（5 例，全 PASS）

| # | 用例 | 断言 |
|---|---|---|
| 1 | `usagesShowApprovedStatus` | 已批准版本 → `approvalStatus=approved`、`approvalExpired=false`、`approvedUsages=1`、`note` 非空 |
| 2 | `usagesShowNullApprovalWhenNeverApproved` | 未审批 → `approvalStatus` 缺失、`approvedUsages=0`（不伪装成已批准） |
| 3 | `usagesConsumedApprovalIsNotApproved` | `consumed` → `approvedUsages=0`，且状态原样返回（**已消费 ≠ 已批准**） |
| 4 | `usagesMarkHistoricalVersions` | 追加 v2 后 v1 成为历史 → `historicalUsages=1`、`currentVersionUsages=0`、行 `currentVersion=false` |
| 5 | `usagesCountRepeatedRefsOnSameVersion` | 同版本两条引用 → `totalUsages=2` 但 `versionCount=1`、`applicationCount=1`（不产生重复版本计数） |

既有 22 例（含 E.20-C 的 6 例影响面、E.20-A 的 10 例版本对比、材料概览/指针/追溯等）全部保持 PASS，**未修改任何既有断言**。

### C.2 前端十个用例的执行情况（**如实标注**）

| # | 用例 | 状态 | 说明 |
|---|---|---|---|
| 1 | 初始未查询状态 | **NOT_RUN** | 无前端测试框架，未安装依赖 |
| 2 | 加载状态 | **NOT_RUN** | 同上 |
| 3 | 查询成功且无引用 | **NOT_RUN** | 同上 |
| 4 | 有普通材料引用 | **NOT_RUN** | 同上 |
| 5 | 有已批准材料引用 | **NOT_RUN** | 同上 |
| 6 | 同时存在历史版本引用 | **NOT_RUN** | 同上 |
| 7 | 不可读引用计数 | **NOT_RUN** | 同上 |
| 8 | 查询失败 | **NOT_RUN** | 同上 |
| 9 | 用户取消编辑 | **NOT_RUN** | 同上 |
| 10 | 用户确认知情后继续编辑 | **NOT_RUN** | 同上 |

**不掩饰**：这 10 项只经过了 `vue-tsc` 类型检查与构建，**没有在浏览器里实际点击过**。
按任务书 §九「不得擅自安装依赖」，未引入 vitest；因此这批用例只能算代码级实现，不算验证通过。
对应分支在代码中可直接核对（`usageRisk` 计算、四段 `el-alert` 分支、`onEdit` 两处 confirm 与 `catch { return }`）。

### C.3 其他 NOT_RUN

| 项目 | 原因 |
|---|---|
| 真实 MySQL 上的影响面查询（JDBC 路径） | 不授权连接数据库；版本/引用/审批当前由 memory Store 承载 |
| 真库下审批状态读取（`approvals.findByUserId` 的 JDBC 实现） | 同上 |
| 启动服务 + 手工 HTTP 验证 | 不授权启动服务 |
| E.19-B2 全量 76 例 JDBC 套件 | 与本次改动无关且需连库 |

---

## D. 安全约束

| 约束 | 结论 | 依据 |
|---|---|---|
| 租户隔离 | **保持** | `userId` 仅来自 `CurrentUserProvider`；事实经 `claimTrace(userId,…)`；申请/版本/引用/职位/审批全部按 `userId` 读取；跨用户仍 404 40407（既有用例覆盖） |
| 审批状态未被改变 | **保持** | 只读 `approvals.findByUserId`；未调用 `compareAndConsume` / `compareAndVoid`；未写任何审批 |
| 历史材料未被修改 | **保持** | 未调用 `appendVersion` / `removeVersion` / `editContent`；本功能不生成任何版本 |
| `content_hash` 未被改变 | **保持** | 未触碰 `application_versions` 任何写路径；前端只读展示 |
| 自动撤销 / 自动重建 / 自动投递 | **未实现**（也不应实现） | 代码中无 `void`、无 regenerate、无 apply 调用 |
| `generation_claim_refs` | **未改动** | 只读 `findRefs`；未 delete/save |
| Application 状态 | **未改动** | 未触碰 `ApplicationTrackingService` |
| 数据库迁移 | **未修改** | V1–V18 共 18 个，无 V19，未执行 SQL/Flyway |
| ADR | **未修改** | `a389d693…` / `4891502b…` / `8082a60b…` |
| `persistence=memory` | **未修改** | `mode: memory` |
| 依赖 | **未新增** | `pom.xml`(11-29)、`package.json`/`lock`(11-23) mtime 未变 |
| 容器 | **未操作** | 未启停、未重启任何容器 |
| Git | **未提交** | 0 commits |
| E.20-A / B / C 成果 | **完好** | `MaterialVersionDiffEngine a2c1703a`、`ApplicationDetailView 6feedf9f`、`applications.ts 9c81d294`、`check-routes 78934538`/`ee3e8072`、`ClaimUsageController 8f33e2e2` 均未变 |

### D.1 前端构建（必要性与副作用）

**必要性**：本次改的是 `.vue` 模板（新增两个 `el-alert` 分支、一个表格列、`el-dialog` 无关）与 `claims.ts` 类型；
`vue-tsc` 不覆盖 Vite 模板编译的全部细节，构建是证明 SFC 可编译的唯一手段。

| 项 | 构建前 | 构建后 |
|---|---|---|
| `web/dist/index.html` SHA-256（前 16） | `e17ff351901b8219` | `b2d7ab1c61cacb4a` |
| `web/dist` 文件数 | 40 | 40 |

**副作用**：`web/dist` 被运行中的 nginx 容器挂载，**静态资源已被运行中的 Nginx 读取到新版本**；
未重启容器，**未做也无法声称部署验证**。

---

## E. 最终状态

### **PARTIAL**

| 判定项 | 状态 |
|---|---|
| 后端补齐审批状态与风险计数 | **PASS** |
| 前端影响提示 + 保存前知情确认 | **PASS（代码级）** |
| 新增后端测试 5/5 | **PASS** |
| 模块回归 97/97（7 类） | **PASS** |
| 前端类型检查 / 构建 / 路由检查 | **PASS** |
| 前端十个交互用例 | **NOT_RUN** |
| 真实 MySQL 路径 | **NOT_RUN** |
| BEFORE 备份与哈希核验 | **PASS（4/4 MATCH）** |

**为何不是 PASS**：前端交互一次都没在浏览器里跑过（无测试框架，且不授权启服务），真库路径也未验证。
代码与后端行为有测试支撑，但"用户点击后会怎样"目前只有代码证据，没有运行证据。

### 遗留（不擅自处理）

| # | 事项 | 说明 |
|---|---|---|
| 1 | 前端无测试框架 | 十个交互用例无法自动化；引入 vitest 需单独授权（新依赖） |
| 2 | E.20-B 路由规则盲区 | 按任务书要求**未处理**（catch-all 使断链判定失效） |
| 3 | 已批准内容与事实新版本的差异处理 | 本阶段只提示风险，未设计任何自动处置策略（属后续业务裁决） |
| 4 | `acknowledgedClaimId` 只在当前页面生命周期内有效 | 刷新后再改会重新确认（保守但可能打扰；如需"记住一次"需产品决策） |

---

## 审计信息

| 项 | 值 |
|---|---|
| 备份 | `backups/E20-D-20261203T130815Z/`（4 文件 + BEFORE/AFTER 清单，4/4 MATCH） |
| 日志 | `/tmp/e20d_compile.log`、`/tmp/e20d_ep.log`、`/tmp/e20d_batch.log`、`/tmp/e20d_tsc.log`、`/tmp/e20d_build.log`、`/tmp/e20d_routes.log` |
| 报告 | `docs/reports/E.20-D-claim-change-impact-prompt.md`（SHA-256 见同名 `.sha256`） |
| Git | 分支 `main`，0 commits，未跟踪 605（本阶段未新增文件） |
| 改动范围 | 仅 4 个源文件；窗口内 `find -newermt` 无其它命中（除备份目录） |

E.20-D 完成并停止，未进入 E.20-E。

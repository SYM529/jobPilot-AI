# E.10-C 第二阶段：材料版本审查与审批闭环实施

- 阶段：E.10-C 第二阶段（代码实施 + 非数据库验证）
- 依据：`docs/reports/E.10-C-approval-material-baseline.md`（第一阶段，已验收）
- 执行时间：2026-11-30 18:05–18:40（GMT+8）
- Docker：**未运行、未启动**（`docker info` 报 daemon 不可达，仅查询）
- 结论：六项裁决中 **N-1 / N-2 / N-3 / N-4 / N-6 已实施**；**N-5 未实施**（按裁决不启动 Docker）。
  全量后端 **1092 运行 / 1018 通过 / 0 失败 / 0 错误 / 74 跳过**，前端类型检查与构建通过。
  真实 MySQL 相关断言 **BLOCKED**（18 + 6 = 24 例），未计入 PASS。

---

## 1. 基线与环境状态

| 项 | 值 |
|---|---|
| 仓库根 | `E:\WorkBuddy\JobPilot AI\jobpilot` |
| Git 分支 | `main` |
| Git commit 数 | **0**（`your current branch 'main' does not have any commits yet`） |
| `git status --short` | 全部未跟踪（`?? .env.example` …），无已跟踪文件可对比 |
| `app.persistence.mode` | `memory`（`server/src/main/resources/application.yml` L38） |
| 可靠性标记 | `persistence=in_memory` / `reliable=false`（**未修改**，`ApprovalController.ApprovalView.from` 仍硬编码） |
| V1–V18 | 18 个文件，**无 V19**；哈希与第一阶段逐条一致（见 §13） |
| Docker | daemon 不可达；**未启动/未停止，未连接任何数据库** |
| 第一阶段报告 | 存在（42,086 字节，2026-11-30 18:02） |

### 1.1 阶段零核验结论：基线一致

第一阶段报告记录的 10 个关键文件 BEFORE 哈希，与本次修改前实测值**逐条相等**（`fd24214b…`、`9512cb71…`、`6735549c…`、`2aed1e81…`、`481c22c8…`、`7965dc21…`、`3cf4edad…`、`36994c1c…`、`2faeebbc…`、`0e7a5c5a…`），说明两个阶段之间工作区无漂移，**无需差异分析，未发生盲目覆盖**。

---

## 2. 六项裁决执行情况

| 编号 | 裁决 | 执行 | 证据 |
|---|---|---|---|
| **N-1** | approve 拒绝非当前材料版本，复用 42210 | ✅ 已实施 | §7；`ApprovalService.approve` 新增 ④ |
| **N-2** | 修复 consume 的 REPEATABLE READ 快照竞态 | ✅ 已实施 | §8；`consume` 锁序 + 两处当前读 |
| **N-3** | 编辑/再生成不自动 void 旧审批 | ✅ 遵守（未改） | `ApplicationService.editContent` / `MaterialGenerationService` 零改动；哈希未变 |
| **N-4** | memory 达到 50 上限后明确拒绝，不静默裁剪 | ✅ 已实施 | §9；`ApplicationMaterialStore` 删除 `trimIfNeeded` |
| **N-5** | 暂不授权真实 JDBC 测试 | ✅ 遵守（未执行） | 未启动 Docker；24 例标记 BLOCKED |
| **N-6** | 补齐历史版本审查界面与 cause 展示 | ✅ 已实施 | §10；后端 `VersionView.cause` + 前端版本表/抽屉 |

---

## 3. 修改文件清单（18 个）

### 3.1 生产代码（10）

| # | 文件 | 目的 |
|---|---|---|
| 1 | `server/.../approval/service/ApprovalService.java` | N-1 非当前版本拒绝；N-2 锁序 + 当前读 |
| 2 | `server/.../approval/service/ApprovalRejectAuditRecorder.java` | 新增 `recordNonCurrentVersionRejected`（REQUIRES_NEW） |
| 3 | `server/.../approval/repository/ApprovalRepository.java` | 新增 `findByIdAndUserIdForUpdate`（default 退化） |
| 4 | `server/.../approval/repository/ApprovalAuditRepository.java` | 新增 `appendNonCurrentVersionRejected`（default 方法，不动 DDL） |
| 5 | `server/.../approval/repository/JdbcApprovalRepository.java` | 当前读 SQL `FIND_BY_ID_FOR_UPDATE_SQL` |
| 6 | `server/.../application/repository/ApplicationVersionRepository.java` | 新增 `findCurrentForUpdate`（default 退化） |
| 7 | `server/.../application/repository/JdbcApplicationVersionRepository.java` | 当前读 SQL `FIND_CURRENT_FOR_UPDATE_SQL` |
| 8 | `server/.../application/repository/JdbcApplicationMaterialRepository.java` | 组合端口透传当前读 |
| 9 | `server/.../application/service/ApplicationMaterialStore.java` | N-4 上限拒绝，删除静默裁剪 |
| 10 | `server/.../application/web/ApplicationController.java` | N-6 `VersionView` 增 `cause` |

### 3.2 测试代码（5）

| # | 文件 | 变更 |
|---|---|---|
| 11 | `ApprovalServiceTest.java` | +3 例（⑳a/⑳b/⑳c）；重写 ⑩a（见 §15 偏差 D-1） |
| 12 | `ApprovalEndpointTest.java` | +1 例（HTTP 42210 非当前版本） |
| 13 | `ApplicationConsistencyTest.java` | +2 例（N-4 50/51 边界 + 隔离） |
| 14 | `ApplicationEndpointTest.java` | +1 例（N-6 审查字段 + 跨用户） |
| 15 | `ApprovalJdbcConcurrencyIntegrationTest.java` | +3 例（N-1/N-2 真实库时序）；10 例按 N-1 调整版本选择（见 §15 偏差 D-2/D-3） |

### 3.3 前端（3）

| # | 文件 | 变更 |
|---|---|---|
| 16 | `web/src/api/applications.ts` | `ApplicationVersionView.cause`、`getApplicationVersion`、`causeLabels` |
| 17 | `web/src/components/ApprovalPanel.vue` | 新增 `changed` 事件（审批后通知父组件重新拉取） |
| 18 | `web/src/views/ApplicationDetailView.vue` | 版本表（来源/审批状态/生成器/查看）+ 版本审查抽屉 + 审批状态加载 |

> 未新增任何文件（除本报告）。未新增依赖。

---

## 4. 每个修改文件的 BEFORE / AFTER SHA-256

### 4.1 生产代码

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| ApprovalService.java | `fd24214b06eb845a4b8d50cc199f1eb044eca12e5bd7ed93f981de93ab76b026` | `5a495c08842a3ef20862e2b3c25233e2de28fe692c0212387c033a990b151bdc` | 57 |
| ApprovalRejectAuditRecorder.java | `0e7a5c5afc57e964c910f2c0c904af5ddcd1b8dbef0e3c7e90c0011eb2d7b6e2` | `4235daf898f5bf6a7c1a679292ed236e884f60330476419c2272e64f50905d5b` | 18 |
| ApprovalRepository.java | `36994c1ca78d6e58ad237b25b89f25335f6eccec3809a2784ec42e256acdfe82` | `412bf3a9ad950a34f257b973ae25ba896e91c9b14e3017572dcaaf96e5ed4beb` | 18 |
| ApprovalAuditRepository.java | `2faeebbc6eaa781108032fe0fd094bd22aa30e53825770ef7b64562c2a4b24ea` | `122dfc8df724136a25a896b97d97aa56799a83ada130a80bf7ee4ca8803e4fb5` | 32 |
| JdbcApprovalRepository.java | `6735549c964afa733e7ad64f079a0a657ef4a778c9106e8db939f714820c94b4` | `f8710064279630c469f98f602c17cc2b05809c2df936797ebc6564b99a84a2ee` | 14 |
| ApplicationVersionRepository.java | `481c22c89a92429cc21a5a7c75f79fd3874492c761b6b1ece6ccbc238efd3419` | `8f0a80ac3b845f542116e320a05bd34ec1c255efb07e8148f44f121d35bfe441` | 26 |
| JdbcApplicationVersionRepository.java | `7965dc21e88c74ba870f94da91fdda4ae167706f5cd5dfda6c521f8a1e40e076` | `e528c14fa044d5b0f33a27e0ad802021cd64c6c7cddc5adce7bb48531820132a` | 23 |
| JdbcApplicationMaterialRepository.java | `3cf4edad2fc71c7a2668afd743461619e478316f1c8ab166ea7ed7feea2ecef8` | `e154b679d94b33253d81f52a3ca5b74f3a2f84a2c0d8ec3fce64c0697eda72f1` | 7 |
| ApplicationMaterialStore.java | `2aed1e81333baa44cb8954b05d33d9166552398aba9151312c33a57e2c5e248f` | `f22384d86db8ba955c56d9e8adc8740c05e800299d811c71cc5866fba2d11da9` | 31 |
| ApplicationController.java | `9512cb7144b46cf0327a7954862b5e401bc76d5047bda9636f4cd33512a389d5` | `ecec411f1620285114ac2a1c9ebf6878c67e3204d12a013750ff19547fd9eae3` | 16 |

### 4.2 测试代码

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| ApprovalServiceTest.java | `de00a2d2fcd237e8f9fe37a7f1d5eb6f968b8d925919a2627c5b75b1a93a06a4` | `4999b9f30a58c61b1f054f637a790b64870aa6443244bf44107e31c54fe54f10` | 133 |
| ApprovalEndpointTest.java | `023a7767c61d359274c822b49044ac8fff9382e291efa5796eecafb10ae5b1e2` | `d87526b259c382674833dc7ff3ea0455cbfa348c796679704ca5f4f274db741a` | 19 |
| ApplicationConsistencyTest.java | `7463c9345fe05bda2d83252ac443b0cbffde7532673a3728f07871cf2779cae4` | `18b14797a51c083cae63fc9839dd0efdd2151e2581a00caef8dc42f7f6829450` | 104 |
| ApplicationEndpointTest.java | `b793ddac139f69907ce5237ecd1c2b99b6a4a998d4077a475c8f16a20fa65c46` | `585f863f77f684c2223578303513ca77b050db20610ad2727268a3e43a38ede8` | 59 |
| ApprovalJdbcConcurrencyIntegrationTest.java | `08ae74b5db8be4e8a2c25b5bb90af690160687f55167da1d6a00215c2442164d` | `c1bcc63c75131ccf665b2bd5a8b4c7d43a0d0cea54370389495b519cd94df1c8` | 238 |

### 4.3 前端

| 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|
| applications.ts | `0443e19083578eb3c6ff4d3a2499805dcaf70efe7ae3c534d47db895d32996ec` | `3da78bc4312a8f74965d433b291f175cef465f27601dae44a663d7bc9116e379` | 26 |
| ApprovalPanel.vue | `e9042e1d7555005aee0ef78033b5549cb9150662aefb0fc12115ff9b8c3a866c` | `ad3e9eb17962c1f325df9ca253844b537118e066e849d17eb571717283b0cbd4` | 11 |
| ApplicationDetailView.vue | `cfcaca6970e685108cbcf7545b4f69bf0232f8dd3ba97d6c7a45a4f8fc2d04b9` | `33a3a9b389401215a987e31c2145127194f33df24f72d5c7806cf34f51e536b2` | 216 |

> 变更行数 = `diff` 中 `+`/`-` 行合计（含注释）。

---

## 5. 备份路径

```
backups/E10-C-2-20261130T100634Z/
├── server/
│   ├── approval/   ApprovalService.java, ApprovalRejectAuditRecorder.java,
│   │               ApprovalRepository.java, ApprovalAuditRepository.java,
│   │               JdbcApprovalRepository.java
│   └── application/ ApplicationVersionRepository.java, JdbcApplicationVersionRepository.java,
│                   JdbcApplicationMaterialRepository.java, ApplicationMaterialStore.java,
│                   ApplicationController.java
├── test/
│   ├── approval/   ApprovalServiceTest.java, ApprovalEndpointTest.java,
│   │               ApprovalJdbcConcurrencyIntegrationTest.java
│   └── application/ ApplicationConsistencyTest.java, ApplicationEndpointTest.java
└── web/            applications.ts, ApprovalPanel.vue, ApplicationDetailView.vue
```

- 备份在任何修改**之前**创建；18 个文件全部在列，可逐文件回滚。
- 备份目录为**新建**（时间戳 `E10-C-2-20261130T100634Z`），未覆盖任何历史备份。

---

## 6. 关键 diff

### 6.1 N-1：`ApprovalService.approve` 插入 ④（在 ③ 之后、⑤ 之前）

```java
            Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(
                    userId, applicationId, version.id());
            if (sameVersion.isPresent()) { ... }            // ③ 幂等 / 40911

+           // ④ 【E.10-C / N-1】目标版本必须仍是该申请的"当前版本"。
+           Optional<ApplicationVersion> currentVersion = versions.findCurrentForUpdate(
+                   userId, applicationId, version.kind());
+           if (currentVersion.isPresent() && currentVersion.get().id() != version.id()) {
+               rejectAudit.recordNonCurrentVersionRejected(userId, applicationId, version.id(),
+                       version.kind().dbValue(), version.versionNo(),
+                       currentVersion.get().versionNo(), version.contentHash());
+               throw new BusinessException(
+                       ApiErrorCode.APPROVAL_SUPERSEDED,
+                       ApiErrorCode.APPROVAL_SUPERSEDED.defaultMessage());
+           }

            // ⑤ 新批准取代旧批准（同申请同材料类型）。
            for (Approval stale : approvals.findApprovedByApplicationAndKindForUpdate(...)) { ... }
```

三处关键点：
1. **位置**：必须是 ③ 之后。否则"新版本取代后重批旧版本"会从 40911 退化为 42210，违反既有裁决与 JDBC 用例 B/C/D。
2. **当前读**：`findCurrentForUpdate` 而非 `findCurrent`——版本水位是决策依据，不能读快照。
3. **零副作用**：拒绝发生在 ⑤ 之前，因此不会作废任何现有 APPROVED、不会插入任何行。

### 6.2 N-2：`ApprovalService.consume` 锁序与当前读

```java
-       Approval approval = require(userId, approvalId);
+       // ① 仅定位（取 applicationId）；application_id 不可变，此读不参与决策
+       Approval located = require(userId, approvalId);
+       // ② 先锁父申请行，顺序与 approve 相同：applications → approvals → application_versions
+       approvals.lockApplicationForApproval(userId, located.applicationId());
+       // ③ 锁后当前读：审批行的权威状态（绕过步骤①建立的快照）
+       Approval approval = approvals.findByIdAndUserIdForUpdate(approvalId, userId)
+               .orElseThrow(() -> new BusinessException(ApiErrorCode.APPROVAL_NOT_FOUND, null));
        Instant now = clock.instant();
        ...
-       ApplicationVersion current = versions.findCurrent(
+       ApplicationVersion current = versions.findCurrentForUpdate(
                userId, approval.applicationId(), approval.contentType()).orElse(null);
```

### 6.3 N-4：`ApplicationMaterialStore` 上限拒绝

```java
-       versions.put(id, version);
-       trimIfNeeded(applicationId);
-       return version;
+       if (versions.size() >= MAX_VERSIONS_PER_APPLICATION) {
+           throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
+                   "该申请的材料版本数量已达上限（50），无法继续新增；历史版本不会被删除或覆盖");
+       }
+       // ... 之后才分配 versionNo / id 并写入
        versions.put(id, version);
        return version;
```

`trimIfNeeded`（旧 223-233 行）**整个方法删除**——不再有任何"删除最旧版本"的路径。

### 6.4 N-6：后端 `VersionView` 增字段

```java
    public record VersionView(
-           Long id, Long applicationId, int versionNo, String kind, String content,
-           String contentHash, String generator, String createdAt) {
+           Long id, Long applicationId, int versionNo, String kind, String cause,
+           String content, String contentHash, String generator, String createdAt) {
        static VersionView from(ApplicationVersion version) {
            return new VersionView(version.id(), version.applicationId(), version.versionNo(),
-                   version.kind().dbValue(), version.content(), version.contentHash(),
-                   version.generator(), version.createdAt().toString());
+                   version.kind().dbValue(), version.cause().dbValue(), version.content(),
+                   version.contentHash(), version.generator(), version.createdAt().toString());
        }
    }
```

加性字段；`cause` 来自 V16 既有列，**未新增数据库字段、未改 DDL**。

---

## 7. N-1 实现与测试证据

### 7.1 实现要点

| 要求 | 落实 |
|---|---|
| 在作废/插入之前核验 | ④ 位于 ③ 之后、⑤ 之前（⑤ 才作废、之后才 insert） |
| 使用服务端数据库读取，不信任客户端 versionNo | 客户端只传 `versionId`（`ApproveRequest` 无 versionNo/hash 字段）；水位由 `versions.findCurrentForUpdate(userId, applicationId, version.kind())` 判定 |
| 复用 42210 | `ApiErrorCode.APPROVAL_SUPERSEDED`，**未新增错误码** |
| 不创建 Approval | 抛异常在 insert 之前；测试断言 `findByUserId` 数量不变 |
| 不作废当前有效 APPROVED | 抛异常在 ⑤ 之前；测试断言 APPROVED 仍在且 id 不变 |
| 拒绝审计遵守 REQUIRES_NEW | 新增 `ApprovalRejectAuditRecorder.recordNonCurrentVersionRejected`，`@Transactional(propagation = REQUIRES_NEW)` |
| 不改唯一键 / DDL | 未触碰 V18 |
| APPROVED 幂等、VOIDED/CONSUMED 仍 40911 | ③ 位置未动；⑳c 用例断言 40911 优先 |
| 不引入锁顺序反转 | 只新增 applications → application_versions 方向的当前读，未新增反向路径 |

### 7.2 拒绝审计的载荷与 entity_id

- 事件类型复用 `action_logs.action='approval_reject'`（不新增 action 值），
  `after_json.reason` 为稳定键值串：`not_current_version;applicationId=…;targetVersionId=…;contentType=…;versionNo=…;currentVersionNo=…`。
- `entity_id` 固定写 **0**：审批语境下 `entity_id` 等于 `approvals.id`（自增，从 1 开始）。此处没有审批行，若写 versionId 会与某个真实 approvalId 撞号，把审计错误挂进别人的审批轨迹（`forApproval` 会查出来）。此取舍已在 `ApprovalAuditRepository` 的 javadoc 中写明。

### 7.3 测试证据（本轮真实执行）

| 用例 | 层级 | 断言 | 结果 |
|---|---|---|---|
| `ApprovalServiceTest.⑳a` 当前版本（更旧版本存在）首次批准成功 | Service | 绑定当前 versionNo；仅 1 行 | **PASS** |
| `ApprovalServiceTest.⑳b` 非当前版本且从无审批行 → 42210 | Service | ① 当前 APPROVED 未被作废（id/versionNo 不变）② 审批行总数仍为 1 ③ 无 `approval_void` ④ 拒绝审计 1 条、`entityId=0`、载荷含上下文、哈希为被拒版本 ⑤ 该有效审批随后仍能 **consume 成功** | **PASS** |
| `ApprovalServiceTest.⑳c` 非当前版本但已有 VOIDED 行 → 仍 40911 | Service | 错误码为 `APPROVAL_VERSION_ALREADY_TERMINAL`；仍 1 行 | **PASS** |
| `ApprovalServiceTest.⑩a`（重写）并发批准当前 + 非当前 | Service（2 线程） | 恰好 1 个 42210；仅 1 条审批；APPROVED 数 = 1 且 versionNo = 当前；无 void 审计；`approval_reject` 1 条 | **PASS** |
| `ApprovalEndpointTest.approveNonCurrentVersionRejected` | HTTP | 422 + `code=42210` + 可靠性头仍在 + 零审批 | **PASS** |
| `ApplicationApprovalWorkflowTest.fullWorkflow`（既有全链路） | HTTP 端到端 | 生成 → 批准 → 编辑 → 旧审批 42210 → 新批准作废旧批准 → 消费 | **PASS**（未回归） |
| `ApprovalJdbcConcurrencyIntegrationTest.approveStaleVersion_rejected` | 真实 MySQL | 42210 + 零审批 + 拒绝审计 | **BLOCKED** |
| `ApprovalJdbcConcurrencyIntegrationTest.approveWaitsForConcurrentVersionInsert_thenRejects` | 真实 MySQL | 并发插入更高版本未提交 → 批准阻塞 → 提交后 42210 | **BLOCKED** |
| `ApprovalJdbcConcurrencyIntegrationTest.concurrentApprove_differentVersions_atMostOneApproved`（重写） | 真实 MySQL | 1 成功 + 1 个 42210；无 version_no=1 的行 | **BLOCKED** |
| 既有 A/B/C/D/E/F 重批用例（按 N-1 调整版本选择） | 真实 MySQL | 40911 / 幂等回归 | **BLOCKED** |

> "两个事务并发发生版本变化时，不能成功批准过时版本"——由
> `approveWaitsForConcurrentVersionInsert_thenRejects` 承担，**只能真实 MySQL 验证 → BLOCKED**，
> 未用内存单测替代为 PASS。

---

## 8. N-2 锁顺序、当前读与竞态证据

### 8.1 锁顺序（两侧统一）

```
approve:  applications(父行 FOR UPDATE) → approvals(identity/kind FOR UPDATE) → application_versions(当前版本 FOR UPDATE) → INSERT
consume:  applications(父行 FOR UPDATE) → approvals(id FOR UPDATE)           → application_versions(当前版本 FOR UPDATE) → UPDATE(CAS)
editContent:                              （无父行锁）                      → INSERT(version_no+1)
```

- `consume` 的唯一"锁前读"是 `require(userId, approvalId)`，用途**仅为取 `applicationId`**（该字段不可变）。
  该读会建立快照，但其后所有**决策性**读取（审批行状态、版本水位）都是 `FOR UPDATE` 当前读，绕过快照。
- 因此不存在 `approve` 与 `consume` 的锁顺序反转（两者都是 applications → approvals → versions）。
- `editContent` 只取版本插入锁，不取父行锁，因此不会与上面两条路径形成环。

### 8.2 当前读带来的额外串行化

`FIND_CURRENT_FOR_UPDATE_SQL`（JDBC）：

```sql
SELECT ... FROM application_versions
WHERE user_id = ? AND application_id = ? AND kind = ?
ORDER BY version_no DESC LIMIT 1
FOR UPDATE
```

- 在 `uk_appver_app_kind_no (application_id, kind, version_no)` 上取记录锁 + 间隙锁；
  并发 `INSERT` 更高 `version_no` 的事务会被阻塞到本事务结束 → "判定当前版本"与"判定仍成立"在同一事务内不被破坏。
- **未验证**：优化器是否一定选择该唯一索引（若改走 `idx_app` 全表扫，加锁范围会变大）。
  因此新增的时序用例在真实库上若失败，退路是去掉 `LIMIT 1`、对整个 `(app, kind)` 范围加锁。已在 §17 列为待验证项。

### 8.3 测试证据

| 用例 | 断言 | 结果 |
|---|---|---|
| `consumeWaitsForConcurrentVersionInsert_thenRejects`（新增） | 未提交的 v3 使 consume 阻塞（`isDone()==false`）；提交后 42210；审批保持 APPROVED 且 `consumedAt` 为 null | **BLOCKED** |
| `concurrentConsume_onlyOneWins`（既有） | CAS 只有一次成功，另一个 40910，落败方拒绝审计 1 条 | **BLOCKED** |
| `expiredApproval_isRejected_andAudited`（既有） | 42209 + 拒绝审计独立提交 | **BLOCKED** |
| `ApprovalServiceTest.⑦⑧⑨⑪⑫⑬`（内存等价语义） | 正常消费/重复消费 40910/过期 42209/哈希不符 42208/撤销后 40910 | **PASS** |
| `ApplicationApprovalWorkflowTest`（HTTP） | 消费成功一次、第二次 40910 | **PASS** |

> 结论口径：N-2 的**代码路径已改**，非数据库等价语义有 PASS 证据；
> "并发编辑与消费的真实时序"**无 PASS 证据**，明确记为 BLOCKED。

---

## 9. N-4 50/51 边界测试证据

### 9.1 实现

- 保留 `MAX_VERSIONS_PER_APPLICATION = 50`。
- `appendVersion` 在**分配 id/versionNo 之前**检查 `versions.size() >= 50` → `BusinessException(BUSINESS_ERROR, …)`。
- 删除 `trimIfNeeded`，不再有任何删除历史路径；`removeVersion` 仅服务生成失败补偿（按精确 versionId）。
- JDBC 实现**零改动**（`JdbcApplicationVersionRepository` 仅因 N-2 增了当前读 SQL，上限逻辑不涉及）。

### 9.2 错误码选择（未新增契约）

既有错误码中没有"容量/上限"专用码。候选与结论：

| 候选 | 语义 | 评价 |
|---|---|---|
| `INVALID_ARGUMENT` 40001「请求参数校验失败」 | 参数不合法 | ✗ 请求参数本身合法，是状态受限 |
| `BUSINESS_ERROR` 42201「业务处理失败」 | 业务规则拒绝 | ✓ 仓库内既有用法（"匹配记录与申请不一致""证据与该事实不匹配"），语义贴合 |
| 新增 `VERSION_LIMIT_EXCEEDED` | 最精确 | ✗ 违反"不擅自新增错误码契约"，留待裁决 |

**采用 42201**（`BUSINESS_ERROR`），并在报告登记：若后续需要前端区分"容量上限"，应新增专用码（需裁决）。

### 9.3 测试证据

| 用例 | 断言 | 结果 |
|---|---|---|
| `ApplicationConsistencyTest.versionCapRejectsFiftyFirstVersionAndKeepsHistory` | ① 50 个版本全在库，版本号 1..50 无缺号无重复 ② 第 51 个 → 42201 ③ 失败后仍读到 50 个 ④ v1 正文/哈希不变 ⑤ v50 正文/哈希不变 ⑥ 不存在第 51 号版本 | **PASS** |
| `ApplicationConsistencyTest.versionCapIsPerApplicationAndPerUser` | A 满 50 后 B（同用户另一申请）仍可追加到 v2；另一用户申请同样可到 v2；他人读本申请版本 → 40409 | **PASS** |
| JDBC 仓储行为不受影响 | `JdbcApplicationVersionRepository` 无上限逻辑（静态核对：无 `MAX_VERSIONS` 引用）；相关 JDBC 测试 BLOCKED | 静态 **PASS** / 运行 **BLOCKED** |

---

## 10. N-6 后端接口与前端页面

### 10.1 后端（加性字段，零新端点）

| 字段 | 来源 | 说明 |
|---|---|---|
| `id` / `applicationId` / `versionNo` / `kind` | 既有 | 未变 |
| **`cause`** | V16 `application_versions.cause` | **新增**；`create/user_edit/refine/regenerate` |
| `content` | 既有 | 完整正文（全文返回，无截断） |
| `contentHash` / `generator` / `createdAt` | 既有 | 未变 |

- 端点复用：`GET /api/v1/applications/{id}/versions` 与 `.../versions/{versionId}`（**未新增接口**）。
- 租户隔离：`ApplicationService.version()` → `requireApplication(userId, applicationId)`(40409) + `store.findVersion(userId, …)`(40410)。
- 兼容性：record 增字段只影响本模块 `VersionView.from`；JSON 为加性字段，既有消费者（前端旧代码）不受影响。

### 10.2 前端

| 能力 | 实现 |
|---|---|
| 材料版本列表 | `ApplicationDetailView.vue` 版本表：版本 / 类型 / **来源(cause)** / **审批状态** / 生成器 / 创建时间 / 查看正文 |
| 查看完整正文 | 新增 `el-drawer`（62%），调用既有 `getApplicationVersion`，`<pre>` 原样展示全文（可滚动） |
| Claim 引用与事实来源 | 抽屉内按该版本 `versionId` 调 `listGenerationRefs`，展示条目序号/Claim/证据/角色；无引用时明示"不伪造引用" |
| 当前审批状态 | 版本行 tag：`未审批` / `已批准（当前内容）` / `已批准（已被更新版本取代）` / `已撤销` / `已消费` |
| 当前版本可发起审批 | 复用 `ApprovalPanel`（只对当前版本），抽屉内注明"当前版本：可在上方审批区发起批准" |
| 旧版本只读 | 版本表**没有**批准按钮；抽屉内注明"旧版本：只能查看，不可再发起批准" |
| 审批成功显示"已批准" | `ApprovalPanel` 既有提示（"已批准 vN … 批准不等于已投递"） |
| 拒绝显示清晰错误 | `approvalErrorText`（42210/42208/42209/40910/40911→40411 均有中文文案） |
| 刷新后重新拉取 | `loadAll()` / `loadApprovals()` 全部走后端；`ApprovalPanel` 成功后 `emit('changed')` → 父组件重新拉取（无本地缓存真相） |
| 安全 | 前端只传 `applicationId`/`versionId`；不传 userId、不传 content_hash、不计算哈希；隐藏按钮不作为授权依据（后端 42210 独立校验） |
| 不出现"已投递" | 页面全部文案为"批准 ≠ 投递"；无自动投递入口 |

### 10.3 前端验证证据与边界

| 检查 | 结果 |
|---|---|
| `npx vue-tsc --noEmit` | **通过**（exit 0） |
| `npm run build` | **通过**（`✓ built in 2.00s`；`ApplicationDetailView-*.js` 22.54 kB） |
| 浏览器端运行时验证 | **NOT_RUN**——需后端 + MySQL（`applications` 表在库），Docker 未授权启动；项目无前端测试框架（`package.json` 只有 typecheck/build） |
| 截图 | 无（同上；不以伪造截图代替运行证据） |

---

## 11. 完整测试统计

### 11.1 本轮真实执行（命令与汇总）

```
cd jobpilot/server && ./mvnw -o test            # 2026-11-30 18:31
```

| 指标 | 数值 |
|---|---|
| 测试类 | 96 |
| 运行 | **1092** |
| **PASS** | **1018** |
| **FAIL** | **0** |
| **ERROR** | **0** |
| **SKIPPED** | **74** |
| BUILD | **SUCCESS** |

与第一阶段（1082/1011/0/0/71）相比：**+10 运行、+7 PASS、+3 SKIPPED**（新增 7 例非 DB 用例全部通过；新增 3 例真实库用例全部跳过）。

### 11.2 分类明细

| 分类 | 数量 | 说明 |
|---|---|---|
| **PASS** | 1018 | 含本轮新增 7 例：⑳a/⑳b/⑳c、HTTP 42210、N-4 ×2、N-6 ×1 |
| **FAIL** | 0 | — |
| **ERROR** | 0 | — |
| **SKIPPED** | 74 | 见下 |
| **BLOCKED** | 24 | `ApprovalJdbcConcurrencyIntegrationTest` 18 + `MaterialGenerationJdbcIntegrationTest` 6（需真实 MySQL） |
| **NOT_RUN** | 3 项 | 前端浏览器运行时验证、`JobPilotApplicationTests.contextLoads`（启动门控）、真实库时序补测 |

跳过分解（74）：

| 类 | 数量 |
|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest` | 18（15 既有 + 3 新增） |
| `MaterialGenerationJdbcIntegrationTest` | 6 |
| `JdbcResumeRepositoryTest` | 10 |
| `JdbcClaimRepositoryTest` | 8 |
| `JdbcJobMatchRepositoryTest` | 7 |
| `JdbcSessionRepositoryTest` | 6 |
| `JdbcJobRepositoryTest` | 6 |
| `JdbcUserProfileRepositoryTest` | 6 |
| `JdbcUserRepositoryTest` | 5 |
| `AuthEndpointTest` | 1 |
| `JobPilotApplicationTests` | 1 |

### 11.3 与 E.10-C 相关类的逐类结果

| 类 | 运行 | 通过 | 跳过 |
|---|---|---|---|
| `ApprovalServiceTest` | 23 | 23 | 0 |
| `ApprovalEndpointTest` | 15 | 15 | 0 |
| `ApplicationConsistencyTest` | 16 | 16 | 0 |
| `ApplicationEndpointTest` | 11 | 11 | 0 |
| `ApplicationApprovalWorkflowTest` | 2 | 2 | 0 |
| `ApprovalConcurrencyReadinessTest` | 6 | 6 | 0 |
| `ApprovalApprovedByTest` | 6 | 6 | 0 |
| `MaterialGenerationServiceTest` | 28 | 28 | 0 |
| `ApprovalJdbcConcurrencyIntegrationTest` | 18 | 0 | **18（BLOCKED）** |
| `MaterialGenerationJdbcIntegrationTest` | 7 | 1 | **6（BLOCKED）** |

---

## 12. 数据库访问与写入证据

| 检查 | 结果 |
|---|---|
| Docker daemon | `docker info` → `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine`；**未启动** |
| MySQL 连接 | 本轮**零连接**：`TestDatabases.reachable()` 为 false，所有 JDBC 用例在 `@BeforeEach` 的 `assumeTrue` 处跳过 |
| SQL 执行 | 无。未执行 migrate / repair / clean / DROP / TRUNCATE / 恢复 / 任何 DML |
| `jobpilot` 主库 | 未连接 |
| `jobpilot_test` | 未连接 |
| 迁移 | 未执行（无新增迁移文件） |
| 唯一写入 | 文件系统：18 个源文件 + 本报告 + `target/`（编译产物）+ `web/dist/`（构建产物） |

---

## 13. V1–V18 文件哈希对比

| 文件 | SHA-256（本轮） | 与第一阶段 |
|---|---|---|
| V1 | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` | 一致 |
| V2 | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` | 一致 |
| V3 | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` | 一致 |
| V4 | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` | 一致 |
| V5 | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` | 一致 |
| V6 | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` | 一致 |
| V7 | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` | 一致 |
| V8 | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` | 一致 |
| V9 | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` | 一致 |
| V10 | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` | 一致 |
| V11 | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` | 一致 |
| V12 | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` | 一致 |
| V13 | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` | 一致 |
| V14 | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | 一致 |
| V15 | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` | 一致 |
| V16 | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` | 一致 |
| V17 | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` | 一致 |
| V18 | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` | 一致 |

- **无 V19**；未修改任何迁移；未执行任何迁移。

---

## 14. `persistence=memory` / `reliable=false` 状态

| 项 | 状态 |
|---|---|
| `app.persistence.mode` | `memory`（未改） |
| API `persistence` 字段 | `in_memory`（`ApprovalController.ApprovalView.from` 硬编码，未改） |
| API `reliable` 字段 | `false`（未改） |
| 响应头 | `X-JobPilot-Approval-Persistence: in_memory` / `X-JobPilot-Approval-Reliable: false`（未改） |
| 前端提示 | 保留"审批仅存内存 / 重启可能丢失 / 不能作为投递依据 / 批准≠已投递" |

---

## 15. Git 状态与审计偏差

### 15.1 Git

- 分支 `main`，**0 commits**，未 `git add`、未 commit、未 push。
- 因仓库从未提交，`git status` 无法表达 diff；本轮以 18 个文件的 BEFORE/AFTER SHA-256（§4）+ 备份（§5）作为变更证据。

### 15.2 审计偏差（如实登记）

| 编号 | 偏差 | 原因与判定 |
|---|---|---|
| **D-1** | 重写了既有用例 `ApprovalServiceTest.⑩a`（原断言"两个不同版本都能批准成功，后批准作废先批准"） | 该断言描述的是 N-1 判定为**缺陷**的行为（批准非当前版本）。裁决后该场景变为"1 成功 + 1 个 42210"。**不是放宽断言**：新断言更严格（零审批行、无 void 审计、当前 APPROVED 唯一）。原并发不变量（APPROVED 至多一条）已保留并加强。 |
| **D-2** | `ApprovalJdbcConcurrencyIntegrationTest` 中 A/D/E/F 与"锁等待"用例把目标版本从 V1 改为 V2 | 该夹具的 seed 同时存在 V1(1)/V2(2) 同 kind，V2 为当前版本；N-1 后 V1 **不可能被批准**，沿用 V1 会让这些用例在 Docker 恢复后立即失效。改后测试点不变（VOIDED/CONSUMED 重批 40911、幂等、锁等待）。 |
| **D-3** | `B｜新版本取代后重批旧版本` 改为先用 SQL 预置"V1 曾被批准"的历史 | N-1 之后无法通过服务入口"先批准 V1 再批准 V2"（V1 从开始就不是当前版本）。用真实 SQL 构造历史，正是"V1 在过去是当前版本时被批准"的等价前置；断言不变（40911 + A2 仍 APPROVED）。 |
| **D-4** | N-4 未新增错误码，复用 `BUSINESS_ERROR(42201)` | 遵循"若没有合适错误码先报告候选方案"；候选与取舍见 §9.2。 |
| **D-5** | 拒绝审计 `entity_id` 用 0 | 该场景无审批行；写 versionId 会与真实 approvalId 撞号。已在 javadoc 与 §7.2 说明。 |
| **D-6** | 前端未做浏览器运行时验证 | 需后端 + MySQL；Docker 未授权。仅 typecheck + build 通过，明确标 NOT_RUN。 |
| **D-7** | `ApprovalView` 的 `persistence/reliable` 未随存储模式变化 | 冻结约束明确禁止修改；本轮遵守。 |

### 15.3 未触碰清单

ADR（`docs/adr/`）、V1–V18、`app.persistence.mode`、`reliable` 标记、Claim 准入规则、`content_hash` 语义、40911 规则、40910/42208/42209 语义、前端"无消费入口"边界、`.workbuddy/`、Docker、数据库。

---

## 16. 尚未解决的问题

| # | 问题 | 状态 | 影响 |
|---|---|---|---|
| R-1 | N-2 的**真实时序**未经真实 MySQL 验证（3 例 BLOCKED） | 未解决 | 代码路径已改，但"并发编辑与消费的真实阻塞/拒绝"无运行证据 |
| R-2 | `findCurrentForUpdate` 是否命中 `uk_appver_app_kind_no`（决定间隙锁范围） | 未验证 | 若走 `idx_app`，加锁范围变大（性能/阻塞面），正确性不受影响但需实测确认 |
| R-3 | consume 的"锁前一次 `require()`"仍会建立快照（仅用于取 applicationId） | 已接受 | 所有决策读均为当前读；若要求"零快照"，需改为单条 `SELECT application_id ... FOR UPDATE`，但那会造成 applications/approvals 锁序反转，故不采用 |
| R-4 | N-4 的 42201 与"参数错误"共用错误码，前端无法区分"容量上限" | 已接受 | 前端直接显示后端中文文案；若要区分需新增错误码（待裁决） |
| R-5 | 内存模式仍无跨实例保证；`synchronized(approveLock)` 在 jdbc 模式仍全局串行 | 既有 | 未在本阶段处理（不影响正确性） |
| R-6 | `ApprovalView.persistence/reliable` 与真实存储模式无关 | 冻结 | 需专项裁决才能改 |
| R-7 | `refine` cause 仍无调用点 | 既有 | 枚举四值冻结，不虚构使用 |
| R-8 | 前端无自动化测试框架，本轮只做静态验证 | 未解决 | 页面行为回归依赖人工 |

---

## 17. 真实 MySQL 后续补测清单（待授权启动 Docker）

固定使用 `com.jobpilot.testsupport.TestDatabases` → `jobpilot_test`（**不得**指向 `jobpilot`）。

| # | 用例 | 预期 | 备注 |
|---|---|---|---|
| 1 | `ApprovalJdbcConcurrencyIntegrationTest.approveStaleVersion_rejected` | 42210 + 0 行 + 1 条 `approval_reject` | 验证 N-1 在真库的行为 |
| 2 | 同上 `approveWaitsForConcurrentVersionInsert_thenRejects` | 先阻塞、提交后 42210 | 验证间隙锁 + 当前读 |
| 3 | 同上 `consumeWaitsForConcurrentVersionInsert_thenRejects` | 先阻塞、提交后 42210；审批仍 APPROVED | 验证 N-2 |
| 4 | 同上 `concurrentApprove_differentVersions_atMostOneApproved`（已重写） | 1 成功 + 1 个 42210，无 version_no=1 行 | N-1 并发 |
| 5 | 同上 A/B/C/D/E/F（已按 N-1 调整） | 40911 / 幂等 / REQUIRES_NEW 不回滚 | 历史终态不被破坏 |
| 6 | 同上 `waitingApprove_readsCommittedStateAfterLock`（改为 V2） | 等锁事务读到已提交状态，幂等返回同 id | 方案 A 回归 |
| 7 | 同上 `approve_blocksOnApplicationRowLock`（改为 V2） | 阻塞 ≥700ms | 行锁回归 |
| 8 | 同上 `concurrentConsume_onlyOneWins` | 1 成功 + 1 个 40910 | CAS 回归 |
| 9 | `MaterialGenerationJdbcIntegrationTest` 6 例 | 真实落库/回滚/隔离 | E.10-B 遗留 |
| 10 | 新增建议：`EXPLAIN` 确认 `FIND_CURRENT_FOR_UPDATE_SQL` 使用 `uk_appver_app_kind_no` | 命中唯一索引 | R-2 |
| 11 | 新增建议：JDBC 路径 `content_hash == sha256(正文)` 列值断言 | 相等 | 第一阶段 I-11 |
| 12 | 新增建议：N-4 上限在 JDBC 模式下**不**适用（JDBC 无上限）——确认不会误判 | 第 51 个仍成功 | 边界确认 |

命令（获得授权后）：

```
./mvnw -o test -Dtest=ApprovalJdbcConcurrencyIntegrationTest,MaterialGenerationJdbcIntegrationTest
```

---

## 附：合规自检

| 约束 | 状态 |
|---|---|
| 未修改 V1–V18 / 未创建 V19 | ✅（§13 逐条一致） |
| 未执行 migrate / repair / clean / SQL / DROP / TRUNCATE / 恢复 | ✅（零数据库连接） |
| 未启动/停止 Docker、MySQL | ✅ |
| 未修改 Accepted ADR | ✅ |
| 未修改 `content_hash` 语义 | ✅（仍为 SHA-256(UTF-8 正文)，仍由服务端计算并比对） |
| 未修改 40911 规则 | ✅（③ 位置与逻辑未动，⑳c 与 JDBC A/B 均断言 40911 优先） |
| 未修改 Claim 准入规则 | ✅（`ClaimService` / `ClaimAdmissionPolicy` 零改动） |
| 不自动登录/投递/发送 | ✅（无投递代码；前端无消费入口） |
| 未改 `persistence=memory` / `reliable=false` | ✅ |
| 未提交 Git | ✅（0 commits，未 add） |
| 未新增 Redis/MQ/LangGraph/依赖 | ✅（`pom.xml`、`package.json` 未改） |
| 测试失败时未删测试/放宽断言/扩大 skip | ✅（唯一重写的 ⑩a 见 D-1，新断言更严格） |
| 未把 Skipped 记为 PASS | ✅（74 单列；24 例标 BLOCKED） |

**本阶段结束，停止。等待验收；未获准前不进入 E.10-D，不启动 Docker，不提交 Git。**

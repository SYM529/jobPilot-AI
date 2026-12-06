# E.7-F-F-B：审批历史重新批准规则统一实施与真实数据库验证

- 执行时间：2026-11-29 20:31–20:52（CST）
- 授权依据：D-FF-01（方案 A）、D-FF-02（独立错误码 40911）、D-FF-03（内存/JDBC 统一规则）
- **结论：规则已统一落地；内存与 JDBC 行为一致；全量 1007 运行 / 1006 通过 / 0 失败 / 0 错误 / 1 跳过**

---

## 一、基线核验（只读）

| 项 | 结果 |
|---|---|
| Git | 分支 `main`，**0 commits**；工作区 10 项全部未跟踪 |
| E.7-F-E 报告 | 24,047 B（18:31） |
| E.7-F-F-A 报告 | 25,222 B（18:45） |
| `jobpilot`（业务库） | 16 表 / 18 迁移 / 0 failed；`uk_approvals_app_type_no (application_id, content_type, version_no)` |
| `jobpilot_test`（测试库） | 存在，16 表 / 18 迁移 / 0 failed，唯一键相同 → 可承接真实 DB 测试 |
| MySQL | 8.4.13，`transaction_isolation = REPEATABLE-READ`，`innodb_lock_wait_timeout = 50` |
| `app.persistence.mode` | `memory`（未改） |
| `reliable` | `false`（未改） |
| 错误码现状 | 40910 已占用，**40911 空缺**；42210 之后无冲突 |

核查确认的关键事实（与 F-A 结论一致）：
- 幂等分支原本只认 `status == APPROVED`，VOIDED/CONSUMED 会落到插入分支；
- 唯一键不含 `status`，一个 `version_no` 键位一经占用即永久归属于那一行；
- 内存实现 `insert` 无唯一性校验，JDBC 由数据库兜底 → 两者语义分裂。

---

## 二、业务规则实现说明

规则**集中实现在 `ApprovalService.approve` 的一处判断**，两个 Repository 不复制规则（D-FF-03 的实现方式）：

| 该版本是否已有审批行 | 状态 | 行为 |
|---|---|---|
| 不存在 | — | 正常创建（④ 作废其他版本的 APPROVED → 插入） |
| 存在 | `APPROVED` | **幂等返回原审批**：不新建、不重复作废、不重复审计、不改状态 |
| 存在 | `VOIDED` | **40911**，不改任何现有行，不作废其他版本 |
| 存在 | `CONSUMED` | **40911**，同上 |
| 存在 | 其他终态（当前模型无 `REJECTED`） | 同一分支统一 **40911**（按"非 APPROVED 即终态"实现，未来新增枚举值自动纳入） |

实现要点：

1. 判断位置在 **③**、在 ④"作废旧批准"**之前** —— 这是关键：被拒绝的那次请求**不会**先把其他版本的 APPROVED 作废掉（F-A 分析中 JDBC 旧行为正是"先作废再撞键"）。
2. 判断用 `findByIdentityForUpdate`（JDBC 为 `SELECT … FOR UPDATE` 当前读），仍在 `lockApplicationForApproval` 的父记录行锁之内 —— 并发安全机制不变。
3. 未改隔离级别，未删/改唯一键，未捕获 `DuplicateKeyException` 冒充成功。
4. 拒绝时先写独立事务审计，再抛 `BusinessException(40911)`。

---

## 三、修改文件与 BEFORE / AFTER SHA-256

备份目录：`backups/E7-F-F-B-20261129T123308Z/`（BEFORE 清单见其中 `SHA256SUMS`）

| # | 文件 | BEFORE | AFTER | 变更行 |
|---|---|---|---|---|
| 1 | `common/api/ApiErrorCode.java` | `1f0b1a5d6188250dbae34a4b6ab1b2b0a9fb72822bc680d454bf4fef1a08eeaa` | `5a2a4541ec0388bb156a379dd33434ad605c01e3929b236db9f270056ed5b540` | 15 |
| 2 | `approval/repository/ApprovalAuditRepository.java` | `e8e086a9c697121d4fb7c2389d900b2371eb75c12aaaa9d379bc9879b3b5577b` | `2faeebbc6eaa781108032fe0fd094bd22aa30e53825770ef7b64562c2a4b24ea` | 39 |
| 3 | `approval/service/ApprovalRejectAuditRecorder.java` | `bcf494ed2017fdd9b0eae551cd6cdc9421a60b50f70ac7559a7b2f604a2c9ef9` | `0e7a5c5afc57e964c910f2c0c904af5ddcd1b8dbef0e3c7e90c0011eb2d7b6e2` | 15 |
| 4 | `approval/service/ApprovalService.java` | `35f85b4222520cb1539afc8bf290d27f28306d297ea5b49b7f06434a2ce2f8dd` | `fd24214b06eb845a4b8d50cc199f1eb044eca12e5bd7ed93f981de93ab76b026` | 27 |
| 5 | `test/.../ApprovalServiceTest.java` | `37f2a3eb9a2c2438ff414de240c9954cff91bbf46c7a5ce30ad089cf71775c94` | `de00a2d2fcd237e8f9fe37a7f1d5eb6f968b8d925919a2627c5b75b1a93a06a4` | 86 |
| 6 | `test/.../web/ApprovalEndpointTest.java` | `d70364748e993393e384c0d14754e7425a34ef4dcd34065b462866f234282bb2` | `023a7767c61d359274c822b49044ac8fff9382e291efa5796eecafb10ae5b1e2` | 42 |
| 7 | `test/.../ApprovalJdbcConcurrencyIntegrationTest.java` | `048307ed6d53161c58d53ebaa5da8c2d53d69453f45f394c161ecdaed5cd6451` | `7655a1d36bb32ef332e52618067be8de450e743985a6ac2d0b456fc0a2f070dd` | 147 |

**新增文件：无。** 未新增迁移、未新增类（审计写入复用既有 `ApprovalRejectAuditRecorder`）。

---

## 四、diff 摘要

### 4.1 错误码（`ApiErrorCode`）

```java
APPROVAL_STATE_CONFLICT(40910, "该审批已消费或已作废，不能重复使用", HttpStatus.CONFLICT),

+ /**
+  * 该版本已存在历史审批终态，不能重新批准。409xx / 11
+  * <p>冻结唯一键不含 status，键位一经占用即永久属于那一行；终态后不可能再插入第二条。
+  * 与 40910（针对消费/作废动作）语义区分，且不泄露审批归属与内容。
+  */
+ APPROVAL_VERSION_ALREADY_TERMINAL(40911,
+         "该版本的审批已终结（已作废或已消费），不能再次批准；如需修改请生成新版本",
+         HttpStatus.CONFLICT),
```

### 4.2 业务规则（`ApprovalService.approve` ③ 处）

```diff
-            // ③ 幂等：同版本已批准 → 返回既有。
-            Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(
-                    userId, applicationId, version.id());
-            if (sameVersion.isPresent() && sameVersion.get().status() == ApprovalStatus.APPROVED) {
-                return sameVersion.get();
-            }
+            // ③ 同一版本的历史审批判定（E.7-F-F-B / D-FF-01：方案 A）
+            //    · 无行 → 继续；· APPROVED → 幂等返回；· 其他终态 → 40911
+            Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(
+                    userId, applicationId, version.id());
+            if (sameVersion.isPresent()) {
+                Approval existing = sameVersion.get();
+                if (existing.status() == ApprovalStatus.APPROVED) {
+                    return existing;
+                }
+                rejectAudit.recordReapprovalRejected(userId, applicationId, existing.id(),
+                        version.kind().dbValue(), version.versionNo(),
+                        existing.status().dbValue());
+                throw new BusinessException(
+                        ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL,
+                        ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL.defaultMessage());
+            }
```

### 4.3 审计端口与独立事务写入

```java
// ApprovalAuditRepository
+ String ACTION_APPROVAL_REAPPROVAL_REJECTED = "approval_reapproval_rejected";
+
+ default Entry appendReapprovalRejected(long userId, long applicationId, long approvalId,
+         String contentType, int versionNo, String originalStatus) {
+     String reason = "version_terminal"
+             + ";applicationId=" + applicationId
+             + ";contentType=" + contentType
+             + ";versionNo=" + versionNo
+             + ";originalStatus=" + originalStatus;
+     return append(userId, ACTION_APPROVAL_REAPPROVAL_REJECTED, approvalId, null, reason);
+ }
```

```java
// ApprovalRejectAuditRecorder
+ @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
+ public void recordReapprovalRejected(long userId, long applicationId, long approvalId,
+         String contentType, int versionNo, String originalStatus) {
+     auditLog.appendReapprovalRejected(userId, applicationId, approvalId,
+             contentType, versionNo, originalStatus);
+ }
```

**为什么不需要 DDL 变更**：`action_logs` 已有 `entity_type` + `entity_id`（关联原审批）与 `after_json`（JSON），
申请 id / 材料类型 / 版本号 / 原状态 / 拒绝原因全部写入 `after_json.reason` 的稳定键值串。
`action` 列 `VARCHAR(64)`，新事件名 30 字符，安全。

### 4.4 内存 / JDBC 如何做到"同一规则"

规则在 **Service 层唯一一处**；两个 Repository 只提供 `findByIdentityForUpdate` 的等价能力：

| 能力 | JDBC | 内存 |
|---|---|---|
| 按 (user, app, version) 取行 | `SELECT … FOR UPDATE`（当前读，锁内） | `LinkedHashMap` 线性扫描（`synchronized`） |
| 行是否存在 | 结果集判空 | 同上 |
| 唯一性由谁保证 | 数据库 `uk_approvals_app_type_no` | **不再需要**——Service 已不允许重复插入 |

---

## 五、40911 错误响应证据

`ApprovalEndpointTest.reapproveVoidedVersionRejectedWith40911`（真实 MockMvc + 真实 Controller/Service/内存仓储）：

```
POST /api/v1/approvals/{id}/void                     → 200，data.status = voided
POST /api/v1/applications/{id}/approvals {versionId} → 409
      $.code    = 40911
      $.message contains "已终结"
      X-JobPilot-Approval-Persistence: in_memory
      X-JobPilot-Approval-Reliable: false
GET  /api/v1/applications/{id}/approvals             → 200
      $.data.length() = 1
      $.data[0].status = "voided"        ← 没有新增记录、原状态未变
```

`ApiErrorCodeContractTest` 从 98 → **100** 个用例（该契约测试按错误码生成用例），说明新码被纳入统一契约校验（HTTP 状态、码值唯一性等）。

---

## 六、内存与 JDBC 行为统一的验证方式

同一组业务场景在**两种持久化**下各跑一遍，断言完全一致：

| 场景 | 内存（`ApprovalServiceTest`） | JDBC（`ApprovalJdbcConcurrencyIntegrationTest`） | 结果一致 |
|---|---|---|---|
| APPROVED 重复批准 | ② `approveIsIdempotentForSameVersion` | F `reapproveApproved_isIdempotent` | ✅ 同一 id、1 行 |
| VOIDED 重批 | ⑮ `auditTrailIsComplete`（重定义） | A `reapproveVoidedVersionRejected` | ✅ 40911、1 行、审计 1 条 |
| CONSUMED 重批 | ⑰ `reapproveConsumedVersionRejected` | C `reapproveConsumedVersionRejected` | ✅ 40911、1 行 |
| 拒绝对其他版本无副作用 | ⑱ `rejectedReapprovalKeepsOtherVersionApproved` | B `reapproveSupersededVersionRejected` | ✅ A2 仍 APPROVED |
| 无历史 → 正常创建 | ⑲ `firstApprovalCreatesRecord` | 现有用例（各场景首批准） | ✅ |

---

## 七、拒绝审计独立事务证据

### 7.1 真实数据库现场（用例 A 单独执行后，`jobpilot_test`）

```
approvals:
  id=55  application_version_id=901  content_type=cover  version_no=1  status=voided   ← 只有一行

action_logs（同一 entity_id=55）:
  1  approval_request            content_hash=aaaa…(64)  after_json=NULL
  2  approval_void               content_hash=aaaa…(64)  after_json={"reason":"user_revoked"}
  3  approval_reapproval_rejected content_hash=NULL      after_json={"reason":
       "version_terminal;applicationId=901;contentType=cover;versionNo=1;originalStatus=voided"}
```

第 3 条正是 `REQUIRES_NEW` 的产物：它由 `approve` 抛出 40911 之前的独立事务提交，
外层事务随异常回滚，但这条审计存活；同时**没有**产生任何 `approval_request` 或 `approval_void` 的多余行。

### 7.2 外层回滚仍存活（用例 E）

`reapprovalRejectedAudit_survivesOuterRollback`：
外层 `TransactionTemplate` 内插入 `outer_tx_marker_rr` → 触发重批被拒 → `setRollbackOnly()`。
结果：`outer_tx_marker_rr` = **0**（外层确实回滚）、`approval_reapproval_rejected` = **1**（内层独立提交）、`approvals` 仍 1 行。

### 7.3 传播方式

`ApprovalRejectAuditRecorder` 是独立 `@Component`，由 `ApprovalConfiguration` 注入 `ApprovalService` 构造参数
——拿到的是 **Spring 代理**，`REQUIRES_NEW` 真实生效；不存在同类内部调用绕过代理的情况。

---

## 八、真实 MySQL 测试结果

### 8.1 环境

| 项 | 值 |
|---|---|
| JDBC URL | `jdbc:mysql://127.0.0.1:3307/jobpilot_test?connectionTimeZone=SERVER&useSSL=false&allowPublicKeyRetrieval=true` |
| 目标库 | **`jobpilot_test`**（库名在代码中硬编码，不接受环境变量覆盖；业务库 `jobpilot` 不会被本类写入） |
| MySQL | 8.4.13，REPEATABLE-READ，`innodb_lock_wait_timeout=50` |
| 连接数 | 单线程用例 1 条；并发用例 **2 条独立连接 + 2 个独立 `ApprovalService` 实例** |
| 事务 | 真 `DataSourceTransactionManager`；`@Transactional(REQUIRED)` 业务事务 + 审计 `REQUIRES_NEW` 独立事务 |
| 夹具 | `user_id=901`、`application_id=901`、`job_id=901`、`V1(version_no=1)`、`V2(version_no=2)`，每用例前清理该用户 |

### 8.2 用例与结果（15 个，全部 PASS）

| # | 用例 | 连接/时序 | 关键断言 | 结果 |
|---|---|---|---|---|
| A | VOIDED 后重批 | 单连接 | 40911；`approvals` 仍 1 行；状态仍 voided；拒绝审计 1 条 | **PASS** |
| B | 新版本取代后重批旧版本 | 单连接 | 40911；A1 仍 voided、**A2 仍 approved**；总行数 2；approved=1 | **PASS** |
| C | CONSUMED 后重批 | 单连接 | 40911；1 行；审计载荷含 `originalStatus=consumed` | **PASS** |
| D | 并发重批同一 VOIDED 版本 | 2 连接 + `CountDownLatch` 同时放行 | 两边都 40911；`unexpected=0`；无新行；拒绝审计 2 条 | **PASS** |
| E | 拒绝审计独立事务 | 外层 `TransactionTemplate` + `setRollbackOnly` | 外层标记行 0；拒绝审计 1；审批仍 1 行 | **PASS** |
| F | APPROVED 幂等 | 两个实例串行 | 返回同一 id；1 行；无拒绝审计 | **PASS** |
| — | 既有 9 个（同版本并发、不同版本并发、确定性反向时序、并发消费、过期拒绝、审计失败回滚、拒绝审计失败、行锁等待等） | — | 全部保持通过 | **PASS** |

**连续执行 3 次均为 15/15 PASS**（并发类用例的稳定性证据）。

### 8.3 用例 A 的数据库现场（见 §7.1）

`approvals` 仅 1 行（voided）；`action_logs` 3 行（request / void / reapproval_rejected），
无 1062、无多余 `approval_request`。

---

## 九、数据库 DDL 与迁移零修改证据

| 检查 | 结果 |
|---|---|
| V1–V18 文件哈希 | `V11 = 7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654`、`V18 = 47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd`，与 E.7-F-E 结束时**逐字相同** |
| 是否新增迁移 | **无**（未创建 V19） |
| `flyway repair` | **未执行** |
| `jobpilot` 表结构 | 16 表 / 18 迁移 / 0 failed；**剥离 `AUTO_INCREMENT` 计数后 DDL md5 = `aff1a11d1d34c7422552a3ee3d585cd8`，与基线完全一致** |
| 唯一键 | `uk_approvals_app_type_no (application_id, content_type, version_no)` 未变（未删除、未放宽） |
| `jobpilot_test` | 16 表 / 18 迁移 / 0 failed，承担全部真实数据库测试写入 |

> 说明：`jobpilot` 未经 `mysqldump` 原始 md5 与基线不同，**唯一原因是 `AUTO_INCREMENT=` 计数器因全量测试写入而变化**；
> 剥离该计数器后 md5 与基线逐字节一致，证明**结构零变化**。

### 9.1 数据库写入范围（按指令保留现场，未清理、未恢复、未 DROP/CREATE）

全量测试中，5 个 JDBC 仓储测试类仍按 `DB_NAME` 指向 `jobpilot`（其设计如此），写入后的行数：

| 表 | 行数 |
|---|---|
| users | 38 |
| user_sessions | 9 |
| user_profiles | 7 |
| resumes | 10 |
| resume_versions | 8 |
| jobs | 8 |
| job_field_provenance | 2 |
| 其余（job_matches / action_logs / claims / claim_evidence / applications / application_versions / generation_claim_refs / approvals） | **0** |

按指令「不得恢复或覆盖 jobpilot、不得 DROP/CREATE、无法安全清理时保留现场并报告」，
本轮**未清理**这些测试残留，也未触碰用户数据。审批相关表（approvals / action_logs / applications / application_versions）在业务库中为 **0 行**。

---

## 十、全量测试统计

```
mvnw -o clean test-compile          → 成功（离线）
mvnw -o test（DB=jobpilot，启动门控开启）→ BUILD SUCCESS
Tests run: 1007, Failures: 0, Errors: 0, Skipped: 1
```

| 指标 | 数值 |
|---|---|
| 运行 | 1007 |
| **PASS** | **1006** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **1** |
| BLOCKED | 0 |
| NOT_RUN | 0（除下述设计占位） |

**唯一 Skipped** = `AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess`：代码内 `assumeTrue(false)` 的 NOT_RUN 占位，**不计入 PASS**。

### 10.1 与上一轮（E.7-F-E：995 / 994 / 0 / 0 / 1）的差异

| 测试类 | 上轮 | 本轮 | 增量 |
|---|---|---|---|
| `ApprovalServiceTest` | 17 | 20 | +3（⑰ CONSUMED 重批 / ⑱ 拒绝对他版无副作用 / ⑲ 无历史才创建） |
| `ApprovalEndpointTest` | 13 | 14 | +1（40911 响应） |
| `ApprovalJdbcConcurrencyIntegrationTest` | 9 | 15 | +6（A–F） |
| `ApiErrorCodeContractTest` | 98 | 100 | +2（新错误码自动纳入契约校验） |
| **合计** | 995 | **1007** | **+12** |

### 10.2 关键类的实际计数

| 测试类 | 运行 | PASS | FAIL | ERROR | SKIPPED |
|---|---|---|---|---|---|
| `ApprovalServiceTest` | 20 | 20 | 0 | 0 | 0 |
| `ApprovalEndpointTest` | 14 | 14 | 0 | 0 | 0 |
| `ApprovalJdbcConcurrencyIntegrationTest` | 15 | 15 | 0 | 0 | 0 |
| `ApprovalConcurrencyReadinessTest` | 6 | 6 | 0 | 0 | 0 |
| `ApprovalApprovedByTest` | 6 | 6 | 0 | 0 | 0 |
| `ApiErrorCodeContractTest` | 100 | 100 | 0 | 0 | 0 |

---

## 十一、Git 状态

| 项 | 状态 |
|---|---|
| 分支 | `main` |
| 提交 | **0**（仓库仍无首个 commit） |
| 本轮是否 add/commit | **否** |
| 工作区 | 与调查前一致（全部未跟踪） |

---

## 十二、遗留问题

1. **`jobpilot` 存在全量测试写入的残留行**（§9.1）。按本轮指令未清理、未恢复。
   因为审批相关表为 0 行，若后续需要回到"零业务数据"基线，可另行授权用
   `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz` 恢复（该备份仍在，SHA-256 未变）。
2. **`REJECTED` 状态在模型中不存在**：`ApprovalStatus` 只有 APPROVED/VOIDED/CONSUMED，
   规则实现为"非 APPROVED 即终态"，未来若新增终态枚举值会被自动纳入 40911 分支，
   但**需要在新增枚举值时补一条对应用例**（当前无测试可覆盖尚不存在的值）。
3. **`drafted` / `reviewed` 两个 DDL 枚举值仍无路径可达**（既有口径空白，与本题无关）。
4. **审计载荷是键值串而非结构化 JSON 字段**：受 `ApprovalAuditRepository.append(...String reason)` 签名限制，
   申请 id / 类型 / 版本号 / 原状态写在 `after_json.reason` 里。若未来需要按这些维度做 SQL 聚合，
   应评估新增结构化 append（需改端口签名，属独立改动）。
5. **单 JVM `synchronized` 仍保留**（性能而非正确性问题，未动）。
6. **`jobpilot_test` 中累积了测试夹具与审批数据**（用户 901 每用例前清理，但历史 id 持续增长）。
   属测试库正常状态，未清理。

---

## 十三、状态确认

| 项 | 状态 |
|---|---|
| `app.persistence.mode` | **`memory`**（未改） |
| `persistence=in_memory` | **未改** |
| `reliable=false` | **未改** |
| 前端可靠性提示 | **未改**（`ApprovalPanel.vue` / `ApplicationDetailView.vue` mtime 仍 2026-11-29 16:01） |
| 审批与投递分离 | **未改**（消费仍只翻转状态，不触发任何投递） |
| Flyway / DDL / 唯一键 | **零修改** |
| 备份 | 新增 `backups/E7-F-F-B-20261129T123308Z/`；既有备份**一份未删** |

完成报告，停止，等待人工验收。

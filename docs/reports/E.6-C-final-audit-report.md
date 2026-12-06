# E.6-C 最终定向审计报告

日期：2026-11-29 ｜ 性质：**只读定向审计**（未修改任何代码；本文件为唯一新增）｜ 范围：E.6-C 审批实现四项

## 审计方法
读取：`docs/reports/E.6-C-approval-workflow-report.md`、`approval/domain/{Approval,ApprovalStatus}.java`、`approval/repository/{ApprovalRepository,InMemoryApprovalRepository}.java`、`approval/service/{ApprovalService,ApprovalAuditLog}.java`、`approval/web/ApprovalController.java`、`application/service/ApplicationMaterialStore.java`（版本水位依赖）、`ApprovalServiceTest`、`ApprovalEndpointTest`。未运行全量测试，未执行 SQL，未连库。

## 项 1：版本取代（旧版本审批不能授权新版本）

**判定：PASS**

| 代码位置 | 事实 |
|---|---|
| `ApprovalService.consume` L157–165 | 消费前用 `versions.findCurrent(userId, applicationId, approval.contentType())` 取**同一材料类型**的当前版本，`current.versionNo() > approval.versionNo()` 即 `APPROVAL_SUPERSEDED(42210)` 并留审计 `superseded_by_newer_version` |
| `ApplicationMaterialStore.findVersions` L96–107 | 按 `ApplicationVersion::id` **降序**；`findCurrent` L119–126 取该 kind 的第一个即**最大 id** |
| `ApplicationMaterialStore.appendVersion` L69 起 | id 单调自增、versionNo 按 (applicationId, kind) 独立递增 → **id 序与 versionNo 序一致**，故 `findCurrent` 确为当前最新版本 |

另有三重绑定在消费时同时生效：`versionId` 必须等于审批绑定的版本（L150）、`contentHash` 必须等于审批记录的哈希（L150–153）——即使绕过项目名检查直接传参，旧审批也无法授权新内容。

**测试证据**：`ApprovalServiceTest.contentChangeInvalidatesOldApproval`（v2 批准 → v3 产生 → 消费 v2 得 42210，审批仍 APPROVED）；`ApprovalServiceTest.contentMismatchRejected`（错哈希/错版本 42208）；`ApprovalServiceTest.newApprovalVoidsPreviousOne`（旧审批消费 40910）。

**边缘观察（不构成 FAIL，当前不可达）**：`current == null`（该 kind 版本全部消失）时 L161 不拒绝、会继续 CAS 成功——只有 `removeVersion`（生成 refs 失败补偿）能删版本，被删版本不可能已有审批，故当前不可达；落库后需保持"版本不可物理删除"的既有约束。

## 项 2：批准幂等与旧审批作废

**判定：FAIL（仅并发场景；顺序场景 PASS）**

### 顺序场景 PASS
| 场景 | 代码 | 测试 |
|---|---|---|
| 同版本重复批准幂等 | `ApprovalService.approve` L96–103：同 applicationId + 同 versionId + APPROVED → 直接返回既有，不建新行、不重复审计 | `approveIsIdempotentForSameVersion`（返回同 id、`approvals.size(USER)==1`、审计 1 条） |
| 新版本批准作废旧批准 | L105–117：`findApprovedByApplicationAndKind` → `compareAndVoid`（CAS，仅 APPROVED→VOIDED）→ 审计 `superseded_by_new_approval` | `newApprovalVoidsPreviousOne`（旧 VOIDED、新 APPROVED、审计 reason 正确、旧审批消费 40910） |

### 并发场景 FAIL（状态唯一性）
**问题位置**：`ApprovalService.approve`（L85–125）——方法无进程内互斥（类中 **无 `synchronized` 字段/方法**，仅仓储方法各自加锁），"作废旧批准 → 插入新批准"不是一个原子步骤。

**可复现时序（两个并发请求分别批准 v2、v3）**：
```
T1: findByUserId → 无 v2 批准
T2: findByUserId → 无 v3 批准
T1: findApprovedByApplicationAndKind → [A_v1]
T2: findApprovedByApplicationAndKind → [A_v1]
T1: compareAndVoid(A_v1) → 1
T2: compareAndVoid(A_v1) → 0（已 void，静默跳过）
T1: insert(A_v2) → APPROVED
T2: insert(A_v3) → APPROVED        ← 终态两个 APPROVED 并存
```
**影响评估（如实）**：① **不会越权授权**——旧的 A_v2 在 `consume` 时会被项 1 的水位检查以 42210 拒绝，核心安全不变量（旧审批不能授权新版本）仍成立；② 但 E.6-C 报告"避免并存多条有效批准"的陈述在并发下不成立，且后续执行流程若枚举"某申请的有效批准"会拿到两条，产生歧义；③ 多实例下该窗口只会更宽（内存实现本就不跨实例，属已知阻断）。

**最小修复方案（不实施，供裁决）**：
- 方案 A（推荐，最小）：`approve` 方法加进程内互斥（`private final Object approvalLock = new Object(); synchronized (approvalLock) { ... }` 或方法级 `synchronized`）——顺序化"作废 + 插入"，与 `InMemoryApprovalRepository` 的单实例假设一致；落库后改为对 `(user_id, application_id, content_type)` 加唯一约束或用"择一有效"的 `UPDATE ... SET status='voided' WHERE ... AND id <> new` 条件更新同事务完成。
- 方案 B（补充防御）：插入新批准后复检同 kind 是否有 `versionNo` 更大的 APPROVED，若有则自我 `compareAndVoid` 并留审计（最终收敛到一条，但会短暂并存）。

## 项 3：审计与租户隔离

**判定：PASS**

| 检查点 | 代码/测试证据 |
|---|---|
| 跨用户访问统一拒绝 | 所有读/写入口经 `ApprovalService.require`（L209–215）→ `APPROVAL_NOT_FOUND(40411)`；`approve` 走 `applications.findByIdAndUserId`（40409）与 `versions.findVersion`（40410）；`listForApplication` 先校验申请归属（40409）。跨用户与"不存在"**同码同文案**，不泄露存在性 |
| 跨用户测试 | `ApprovalServiceTest.crossUserApproveRejected`（40409 + 跨申请版本 40410）、`crossUserReadConsumeVoidRejected`（detail/consume/void/audit 全 40411，且原审批状态不变）、`listScopedToApplication`（40409）；`ApprovalEndpointTest.crossUserApproveNotFound`（404/40409）、`listDetailAudit`（跨用户详情 404/40411）、`voidThenConsumeAndCrossUserConsume`（跨用户消费 404/40411） |
| 审计不含正文/敏感数据 | `ApprovalAuditLog.Entry`（L40–49）仅 `sequence/userId/action/entityType/entityId/contentHash/at/reason`；全部 9 处 `auditLog.append` 均只传 id、hash、固定原因字符串（无 claimText、无简历正文、无令牌）；`reason` 为枚举式常量（`expired`/`content_mismatch`/`superseded_by_newer_version`/`not_consumable:<status>`/`concurrent_consume_lost`/`user_revoked`/`superseded_by_new_approval`） |
| 审计完整性 | `auditTrailIsComplete`（request→void(user_revoked)→request→consume 按序、含 hash、断言不含"正文"字样）；`repeatConsumeRejected`/`expiredApprovalRejected` 断言拒绝路径也落审计 |
| 审计查询隔离 | `auditTrail` 先 `require(userId, approvalId)` 再按 `(userId, approvalId)` 过滤（L203–207） |

## 项 4：可靠性标识

**判定：成功响应 PASS；错误响应 FAIL（低风险）**

### 成功响应 PASS
`ApprovalView.from`（`ApprovalController` L155–190）为**所有**成功响应统一附加：
- `persistence = "in_memory"`、`reliable = false`；
- `notice` 明确三段：记录在服务内存（approvals 表未建）、重启后丢失、"**不能作为真实投递的可靠依据 / 批准不等于已投递**"。

覆盖：approve / list / detail / void / consume 全部返回 `ApprovalView`（consume 也走同一 `from`，含 consumed 状态与 notice）。测试证据：`ApprovalEndpointTest.approveReturnsBoundApprovalWithReliabilityNotice`（断言 `persistence=in_memory`、`reliable=false`、notice 含"不能作为真实投递的可靠依据"）。

**无误导性表述**：notice 不宣称"已持久化/已投递"；`status` 只表达审批状态（approved/voided/consumed），`applicationStatus` 不在响应中出现。轻微改进点（非 FAIL）：consume 响应复用同一段 notice，"消费仅表示审批被使用一次、不代表已投递/已发送"可以写得更直白。

### 错误响应 FAIL
**问题位置**：`ApprovalController` 全部错误路径返回通用 `ApiResponse`/全局错误包络（`ApiResponse` 字段为 `code/message/data/timestamp/requestId`，`common/` 下 `persistence` 零出现）——**没有任何可靠性标注**。

**风险（低但真实）**：`42210 "已有更新的材料版本，旧审批不能授权当前材料"`、`42208 "...请重新审批"`、`40910 "该审批已消费或已作废"` 的字面会引导用户"重新审批后即可继续"——而当前审批**不持久化、不能用于真实投递**。这与项 4"适用的错误响应"要求不符。

**最小修复方案（不实施）**：在审批控制器（或该路径的 `@ControllerAdvice`/Filter）统一追加响应头 `X-JobPilot-Approval-Persistence: in_memory` 与 `X-JobPilot-Approval-Reliable: false`（成功与错误响应均覆盖，不改全局 `ApiErrorCode` 文案、不影响其他模块）；前端固定横幅消费该头。比逐条改 error message 更安全（不改契约文本）。

## BLOCKED（本审计无法验证，依赖外部环境/裁决）
| 项 | 原因 |
|---|---|
| 审批持久化、重启后行为 | `approvals` / `action_logs` 表未建（Q-17/Q-18 阻断；Q-19/Q-20 待决） |
| SQL 级原子消费（条件 UPDATE）与跨实例并发 | 需 MySQL 环境（JDBC BLOCKED，46 例既有口径） |
| 落库后 `(user_id, application_id, content_type)` 唯一有效批准的数据库约束 | 依赖 V16 设计与裁决 |

## 结论

| 审计项 | 判定 |
|---|---|
| 1. 版本取代（旧审批不能授权新版本） | **PASS**（代码 L157–165 + 排序依据 + 三重绑定；测试 3 例） |
| 2. 批准幂等与旧审批作废 | **FAIL（并发）**：顺序场景 PASS；并发批准不同版本可并存两条 APPROVED（不越权，但状态不唯一） |
| 3. 审计与租户隔离 | **PASS**（跨用户统一 40411/40409/40410；审计仅 id/hash/固定原因；6 例测试） |
| 4. 可靠性标识 | 成功响应 **PASS**；错误响应 **FAIL（低风险）** |

**是否建议关闭 E.6-C**：**暂不建议**。两项 FAIL 均不破坏"旧审批不能授权新版本"的核心安全不变量，但都与本阶段自我承诺（"不会留下两个有效审批"、"所有审批响应体现可靠性"）不一致。建议按上表两个最小修复（① `approve` 进程内互斥；② 审批路径统一响应头标注）修复并补 1 例并发批准测试 + 1 例错误响应头断言后，再关闭 E.6-C 进入下一阶段。若裁决为"接受为已知限制"，应在 E.6-C 报告与本报告中显式登记该两项限制（不得声称四项全部 PASS）。

**审计到此停止（只读，未修改任何代码），等待人工验收。**

---

## 九、问题状态更新（E.6-C1 修复后，2026-11-29）

> 本节为状态更新，**不修改上文原始审计结论**（保留判定与证据原文）。

| 审计项 | 原判定 | 修复后状态 | 修复证据 |
|---|---|---|---|
| 1. 版本取代 | PASS | **PASS（不变）** | 未改动；`contentChangeInvalidatesOldApproval` 等保持通过 |
| 2. 批准幂等与旧审批作废（并发） | FAIL | **FIXED → PASS** | `ApprovalService.approve` 加 `synchronized (approveLock)` 临界区；新增 `concurrentApproveDifferentVersionsLeavesSingleApproved`（双线程批准 v2/v3 → APPROVED 恰 1 条，存活者为最后插入、被取代者 VOIDED + 审计）；幂等测试 `approveIsIdempotentForSameVersion` 保留通过 |
| 3. 审计与租户隔离 | PASS | **PASS（不变）** | 未改动 |
| 4. 可靠性标识（成功/错误） | 成功 PASS / 错误 FAIL | **全部 PASS（FIXED）** | 新增 `ApprovalReliabilityHeaderFilter` + `FilterRegistrationBean`：审批路径成功/401/42210/40910 均带 `X-JobPilot-Approval-Persistence: in_memory`、`X-JobPilot-Approval-Reliable: false`，非审批路径不带（`reliabilityHeadersCoverErrorResponses` 断言）；响应体 `ApprovalView` 三项标注不变 |

**修复后测试**：审批专项 29 例全过；后端全量 **931 = 883 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**。
**BLOCKED 项不变**：持久化/重启、SQL 级原子消费、跨实例并发、"唯一有效批准"的数据库约束——仍依赖 Q-17/Q-18 裁决与 V16。
**附注（如实）**：进程内锁与响应头不改变"审批未持久化、非可靠审批"的事实；本阶段**不建议**据此对外宣称可靠审批。

**结论更新：四项审计项现全部 PASS（项 2、4 由 E.6-C1 修复），建议关闭 E.6-C，等待人工验收后进入下一阶段。**

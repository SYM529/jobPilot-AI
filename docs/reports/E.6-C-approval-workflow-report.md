# E.6-C 报告 — 人工审批闭环

日期：2026-11-29 ｜ 性质：实际代码实施 + **明确识别持久化阻断** ｜ 前置：E.6-B1-c 已验收

## 一、最小基线核验（实际代码/冻结核验）

| 项 | 实际状态 |
|---|---|
| `approvals` 冻结 DDL | §3.14 明确：5 状态 `drafted/reviewed/approved/voided/consumed`；`content_hash CHAR(64)`；`consumed_at`/`expires_at` 为原子消费条件；`UQ(application_id, content_type, version_no)`；复合 FK 指向 `application_versions(user_id, application_id, id)`；`approved_by` **类型待决（Q-19）** |
| `action_logs` 冻结 DDL | §3.15：`entity_id` **类型待决（Q-20）**；已知 action 取值含 `approval_consume` |
| 迁移现状 | V1–V15 全部存在、**均未执行**；`approvals` / `action_logs` **无迁移文件** |
| application_versions | 内存 Store 承载（Q-17/Q-18 阻断，E.6-A 起） |
| `content_hash` | `ApplicationVersion.contentHash`（SHA-256，append 时计算）在位 |
| Approval 代码 | **不存在**（全项目零审批代码，本次从零实施） |

**阻断判定（本阶段核心结论）**：`approvals` 表未建，且其 FK 强依赖尚未落库的 `application_versions`（Q-17/Q-18）——**审批无法持久化**。按提示词"不得用内存假实现冒充可靠审批"：本阶段实现完整审批业务逻辑（可独立验证），但承载在内存仓储，并在 **API 契约、代码 javadoc、本报告**三处显式标注 `persistence=in_memory` / `reliable=false`，**不宣称可靠审批、不用于真实投递**。

## 二、实施内容

### 2.1 领域层（`com.jobpilot.approval`，9 个主代码文件）
- `Approval`（record，字段即冻结表行）：`applicationVersionId + contentHash + contentType + versionNo` 强绑定；`consumableAt` / `consumed` / `voided` 状态流转；构造时校验 contentHash 为 64 位。
- `ApprovalStatus`：实现 **approved / voided / consumed** 三值（声明：`drafted/reviewed` 属起草/复核前置流程，本阶段材料生成直接产草稿，审批不需要再建 drafted 记录；未使用不影响列取值合法性）。
- `ApprovalRepository` 接口：`compareAndConsume` / `compareAndVoid` 即未来单条条件 UPDATE 的契约（CAS 语义）。
- `InMemoryApprovalRepository`：synchronized 原子 CAS；javadoc 明示"不持久化、单实例、非可靠"。
- `ApprovalAuditLog`：对齐 action_logs 语义（action/entity_type/entity_id/content_hash/at/reason），append-only，不记正文/密钥。
- `ApprovalService`：
  - `approve`：申请归属（40409）→ 版本归属+属于该申请（40410）→ 有效期必须晚于当前（40001）→ **同版本幂等返回**（不重复建、不重复审计）→ **同材料类型旧 APPROVED 自动 VOIDED**（reason=`superseded_by_new_approval`，审计留痕）→ 创建 APPROVED（哈希取服务端版本，**不接受客户端哈希**）+ 审计 `approval_request`。
  - `consume`：40411 → 非 APPROVED/已消费 40910 → 过期 42209 → **版本或哈希不一致 42208** → **已被更新版本取代 42210** → CAS 消费（并发只成功一次）→ 审计 `approval_consume`；所有拒绝路径也留审计（reason 明确）。
  - `voidApproval`：仅 APPROVED 可撤销，审计 `user_revoked`。
  - **不修改 application**：无任何状态写入路径（生命周期字段零触及）。
- `ApprovalController`：`POST/GET /api/v1/applications/{id}/approvals`、`GET /api/v1/approvals/{id}`、`GET .../audit`、`POST .../void`、`POST .../consume`；userId 只来自 `CurrentUserProvider`；所有响应带 `persistence`/`reliable`/`notice`（含"批准不等于已投递"）。
- `ApprovalConfiguration`：装配内存实现 + 阻断说明。

### 2.2 错误码（+4，码段无冲突）
40411 审批不存在（跨用户同码）｜40910 审批状态冲突（已消费/已作废）｜42208 版本或哈希不一致｜42209 过期｜42210 被更新版本取代。

### 2.3 未做（如实）
- **前端未接**：审批在执行能力（投递）尚不存在时没有实际业务出口；且审批数据非持久化，接 UI 会误导用户"已可靠批准"。审批 UI 建议与执行阶段（E.6-D/E.7）一起交付。
- **未建迁移**：`approvals` 表需等 Q-17/Q-18 裁决（application_versions 落库）后才能定 FK；`approved_by`（Q-19）、`action_logs.entity_id`（Q-20）待决——**不擅自裁决**。

## 三、测试（真实）

### 服务层 `ApprovalServiceTest`（16 例，全过）
正确用户批准正确版本（版本/哈希/versionNo/审计）；同版本幂等；过去有效期 40001；跨用户批准 40409/40410；跨用户读/消费/作废/审计 40411 且原审批不受影响；**内容变更后旧审批消费 42210**；**新批准作废旧批准**（状态+审计 reason+旧审批消费 40910）；正常消费（CONSUMED+consumedAt+审计两条）；**重复消费 40910**（含审计 reason）；**并发双线程只成功一次**（成功 1 / 冲突 1 / 审计 consume 恰好 1 条）；**过期 42209**（推进时钟）；**哈希与版本不一致 42208**；撤销后消费 40910 且重复撤销 40910；**审批不改变申请生命周期**（status/notes/createdAt 不变、appliedAt 仍空 = 批准≠投递）；审计完整按序（request→void(user_revoked)→request→consume，含 hash、不含正文）；列表按申请隔离。

### 端点 `ApprovalEndpointTest`（11 例，全过）
匿名 401/40101；批准 200（绑定版本+哈希、`persistence=in_memory`、`reliable=false`、notice 含"不能作为真实投递的可靠依据"）；缺 versionId 400/40001；跨用户批准 404/40409；列表/详情/审计真实返回、跨用户详情 404/40411；消费 200+consumed+consumedAt；重复消费 409/40910；哈希不一致 422/42208；作废后消费 409/40910 + 跨用户消费 404/40411；不存在审批 404/40411；哈希长度非法 400/40001。

### 全量统计
| 范围 | 结果 |
|---|---|
| 本阶段新增 | **27 = 27 通过 + 0 FAIL** |
| 后端全量 `mvnw test` | **929 = 881 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，MySQL 未连接，单列不归因） |
| 其中 | 892 → 929 = +27 新增 + 10（4 个新错误码使 `ApiErrorCodeContractTest` 参数化自动扩展） |
| 生成/申请/Claim 回归 | MaterialGenerationServiceTest 27、ApplicationEndpointTest 10、ApplicationServiceTest 18、ApplicationConsistencyTest 14、MatchAdmissionRegressionTest 16 全部保持通过 |
| 前端 | 未修改（不构建） |

## 四、工程边界确认
未修改 ADR / V1–V15 / Q-17/Q-18/Q-19/Q-20；未执行 SQL、未连库、未启 Docker；零新增依赖；未接入真实模型；**无自动批准入口**（唯一 APPROVED 来源是已认证用户 POST）；**无投递/发送能力**；跨用户零泄露（统一 404）；未改 E.6-B1 生成契约。

## 五、备份与 SHA-256

备份：`backups/E6-C-20261129T1600Z/`（`ApiErrorCode.java` 基线 + SHA256SUMS）

| 文件 | 修改后（前 16 位） |
|---|---|
| `common/api/ApiErrorCode.java` | `1f0b1a5d…`（基线 `b3b32feb…`） |
| `approval/domain/Approval.java` | `8e1bbbee…`（新） |
| `approval/domain/ApprovalStatus.java` | `2c884686…`（新） |
| `approval/repository/ApprovalRepository.java` | `b658532f…`（新） |
| `approval/repository/InMemoryApprovalRepository.java` | `feeec05f…`（新） |
| `approval/service/ApprovalAuditLog.java` | `631fc7fb…`（新） |
| `approval/service/ApprovalService.java` | `f86a2a4d…`（新） |
| `approval/web/ApprovalController.java` | `9190e410…`（新） |
| `approval/config/ApprovalConfiguration.java` | `26676225…`（新） |
| `test/.../ApprovalServiceTest.java` | `f62049cd…`（新） |
| `test/.../ApprovalEndpointTest.java` | `13a28736…`（新） |

## 六、未解决风险与阻断项（如实）

1. **【阻断】审批未持久化**：`approvals` / `action_logs` 表均未建 → 记录与审计重启即丢、单实例；**当前审批不能作为真实投递的可靠依据**。解除条件：Q-17/Q-18 裁决 → `application_versions` 落库 → 建 approvals/action_logs 迁移（同时定 Q-19/Q-20）。
2. 并发消费的 JVM 内原子性由 synchronized 保证，**跨实例不安全**（落库后必须改为条件 UPDATE）。
3. 冻结 5 状态只实现 3 值（drafted/reviewed 未用，属流程设计问题，不阻塞）。
4. 无审批 UI；无执行（投递）能力——"批准 ≠ 已投递"由结构保证。
5. JDBC BLOCKED 46 例、既有 contextLoads error 延续既往口径。

## 七、结论与建议

**业务闭环（可验证部分）已完成**：批准绑定确切版本+哈希、单次消费、并发唯一、过期/哈希/取代全部拒绝、审计完整、生命周期零改动、零跨用户泄露。**但"可靠审批"尚不成立**——必须等 `approvals` 表落库（需 Q-17/Q-18 裁决）后把内存仓储替换为 JDBC 实现（接口与 CAS 语义已按条件 UPDATE 设计，平移成本低）。

**建议**：本阶段作为"审批逻辑与契约就绪、持久化阻断待裁决"验收；下一步优先推进 Q-17/Q-18 裁决与 V16（application_versions + generation_claim_refs + approvals + action_logs），再补审批 UI 与执行链。

**完成后停止，等待人工验收。**

---

## 八、E.6-C1 修复记录（2026-11-29）

依据 `E.6-C-final-audit-report.md` 两项 FAIL 完成最小修复（详见 `E.6-C1-fix-report.md`）：

| 审计问题 | 修复 | 证据 |
|---|---|---|
| 项 2 FAIL：并发批准不同版本可并存两条 APPROVED（approve 无进程锁） | `ApprovalService.approve` 全部逻辑纳入 `synchronized (approveLock)`（仅 JVM 单实例；跨实例需落库后约束，如实声明） | `ApprovalServiceTest.concurrentApproveDifferentVersionsLeavesSingleApproved`（双线程批准 v2/v3 → APPROVED 恰 1 条，存活者为最后插入） |
| 项 4 FAIL：错误响应无可靠性标注 | 新增 `ApprovalReliabilityHeaderFilter`（HIGHEST_PRECEDENCE，仅审批路径，chain 前置设头）+ `FilterRegistrationBean`；头 `X-JobPilot-Approval-Persistence: in_memory` / `X-JobPilot-Approval-Reliable: false` | `ApprovalEndpointTest.reliabilityHeadersCoverErrorResponses`（401 / 42210 / 40910 均带头；非审批路径不带）+ 成功响应头断言 |

**语义零变更**：审批绑定、版本水位 42210、哈希 42208、过期 42209、撤销、消费、审计全部原样（既有 16 例服务测试 + 11 例端点测试保持通过）。
**测试**：审批专项 29 例全过；后端全量 **931 = 883 通过 + 0 FAIL + 47 Skipped + 1 既有 error**。
**备份**：`backups/E6-C1-20261129T1555Z/`（4 文件 + SHA256SUMS）。
**状态**：原报告"未解决风险"章节（审批未持久化/单实例/JDBC BLOCKED）**仍然有效**，本次修复未改变任何持久化事实。

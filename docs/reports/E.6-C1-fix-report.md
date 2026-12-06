# E.6-C1 修复报告 — 最终审计两项 FAIL 最小修复

日期：2026-11-29 ｜ 依据：`docs/reports/E.6-C-final-audit-report.md` ｜ 范围：仅两项 FAIL，未扩大

## 一、修复项 1：并发批准唯一性（审计项 2 FAIL）

### 根因（审计确认）
`ApprovalService.approve` 无进程内互斥："幂等检查 → 旧批准作废 → 新批准插入" 三步非原子。两个并发请求分别批准不同版本时，各自都看不到对方尚未插入的新批准，作废 CAS 一次成功一次静默跳过，终态并存两条 APPROVED。

### 修复
- `ApprovalService` 新增 `private final Object approveLock`；
- `approve` 全部逻辑纳入 `synchronized (approveLock)`：同一申请同一材料类型的批准流程**整体串行**；
- javadoc 如实声明：**仅当前 JVM 单实例有效**，跨实例安全需落库后的数据库约束/条件更新（Q-17/Q-18 解除后），不宣称跨实例安全。

**未改动**：审批绑定（versionId/contentHash/contentType/versionNo）、版本水位 42210、哈希校验 42208、过期 42209、撤销与消费语义、审计行为——全部零变更（既有 16 例测试原样通过）。

### 新增测试
`ApprovalServiceTest.concurrentApproveDifferentVersionsLeavesSingleApproved`：
- 双线程 + CountDownLatch 同时批准 v2、v3；
- 断言两个请求都成功（各产生一条记录）、**同申请同材料类型 APPROVED 恰好 1 条**、存活批准是最后插入的那条（id 最大）、被取代者已 VOIDED 且审计含 `superseded_by_new_approval`。

## 二、修复项 2：错误响应可靠性标识（审计项 4 FAIL）

### 根因（审计确认）
可靠性标注只存在于成功响应体（`ApprovalView.persistence/reliable/notice`）；错误响应走通用 `ApiResponse` 包络，无任何标注，`42210"请重新审批"`、`40910"已消费"` 易被误读为"重新审批即可投递"。

### 修复
- 新增 `approval/web/ApprovalReliabilityHeaderFilter`（`OncePerRequestFilter` + `Ordered`，order=`HIGHEST_PRECEDENCE`）：
  - 仅对审批路径（`/api/v1/approvals[/...]`、`/api/v1/applications/{id}/approvals`）设置
    `X-JobPilot-Approval-Persistence: in_memory`、`X-JobPilot-Approval-Reliable: false`；
  - 在 `chain.doFilter` **之前**设置 → 覆盖成功响应、全局异常处理器错误响应、以及认证/安全过滤器生成的 401；
  - 其他路径原样放行，**不加头、不改任何模块响应契约**。
- `ApprovalConfiguration` 注册为 `FilterRegistrationBean`（`/api/v1/*` + `HIGHEST_PRECEDENCE`）。

**未改动**：全局 `ApiResponse` 契约、错误码、错误消息、控制器逻辑（响应体保持原样）。

### 新增测试
`ApprovalEndpointTest.reliabilityHeadersCoverErrorResponses`：
- 401（未认证，安全过滤器生成）→ 两头齐全；
- **42210**（批准 v1 → 追加 v2 → 用 v1 消费）→ 两头齐全；
- **40910**（对 v2 重新批准 → 连续消费两次）→ 第二次 40910 + 两头齐全；
- 非审批路径 404 → **不含**该头（不污染其他模块）。
成功响应的头断言同时追加到 `approveReturnsBoundApprovalWithReliabilityNotice`。

## 三、测试结果（真实）

| 范围 | 结果 |
|---|---|
| 审批专项 | **29 = 29 通过 + 0 FAIL**（服务 17：原 16 + 并发批准 1；端点 12：原 11 + 头覆盖 1） |
| 新增用例 | 2（并发批准唯一性、头覆盖 401/42210/40910/非审批路径） |
| 保留验证 | 同版本幂等 `approveIsIdempotentForSameVersion`、并发消费 `concurrentConsumeOnlyOneSucceeds`、顺序作废 `newApprovalVoidsPreviousOne`、版本取代 `contentChangeInvalidatesOldApproval` 全部原样通过 |
| 后端全量 `mvnw test` | **931 = 883 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，MySQL 未连接，单列不归因） |
| 增量核对 | 929 → 931 = +2（本阶段新增 2 例），无其他变化 |
| 前端 / AI 服务 | 未修改（不构建） |

## 四、修改文件与哈希

备份：`backups/E6-C1-20261129T1555Z/`（4 文件 + SHA256SUMS，未覆盖历史备份）

| 文件 | 修改后（前 16 位） | 基线（前 16 位） | 状态 |
|---|---|---|---|
| `approval/service/ApprovalService.java` | `fdfb1a8b…` | `f86a2a4d…` | 修改（+临界区） |
| `approval/config/ApprovalConfiguration.java` | `6d1cbd19…` | `26676225…` | 修改（+Filter 注册） |
| `approval/web/ApprovalReliabilityHeaderFilter.java` | `87d9b0be…` | — | **新增** |
| `test/.../ApprovalServiceTest.java` | `07484b94…` | `f62049cd…` | 修改（+1 例） |
| `test/.../ApprovalEndpointTest.java` | `3cc50562…` | `13a28736…` | 修改（+1 例 + 成功响应头断言） |

## 五、工程边界确认
未修改 ADR / 既有迁移 / 冻结设计；未裁决 Q-17/Q-18/Q-19/Q-20；未执行 SQL、未连库、未启 Docker；未接前端；未增加自动投递；**未把内存审批描述为可靠持久化审批**（成功响应 notice 与新增响应头持续标注 `in_memory`/`false`）。

## 六、剩余风险（与 E.6-C 报告一致，未变化）
1. 审批仍未持久化（approvals/action_logs 表未建），重启丢失、**单实例**——进程内锁与响应头都建立在同一事实上；
2. 跨实例并发安全未解决（需数据库约束/条件更新，Q-17/Q-18 解除后）；
3. JDBC BLOCKED 46 例、既有 contextLoads error 延续。

## 七、结论
审计项 2、4 的两个 FAIL 已按最小修复方案关闭，未触碰其余语义；审批专项 29 例 + 后端全量 931 例（0 FAIL）通过。**建议关闭 E.6-C（C1 完成后）**，等待人工验收后进入下一阶段。

**完成后停止，未启动 E.6-D。**

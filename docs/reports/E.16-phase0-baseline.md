# E.16 阶段零：求职申请跟踪工作台 — 基线核验报告

- 核验时间：2026-11-30 21:50–22:05（GMT+8）
- 性质：**只读**核验（本轮不修改任何文件）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，0 提交，10 项未跟踪）

---

## 1. 结论摘要

| 能力 | 现状 |
|---|---|
| Application 状态字段 | **已有**（冻结 7 值 ENUM），但**全系统无任何写路径** |
| `applied_at`（申请提交时间） | **已有列**（NULL=未投递），仅创建时为空、无写入点 |
| 结束时间 | **无独立列**（`updated_at` 由 DB `ON UPDATE` 维护，是唯一"最近活动时间"） |
| 用户备注 | 已有 `notes` / `completion_note` / `failure_reason` 列，均无写入口 |
| 申请进度历史 | **无**（applications 只存当前值；无事件表接入申请域） |
| ActionLog | `action_logs` 表列通用，但唯一实现 `ClaimAuditLog` 是 **claim 专用**（动作枚举封闭 3 值、`entity_type='claim'`、接口按 `claims.id` 设计），无查询 API |
| 审批审计 | `ApprovalAuditRepository`（内存）：Entry 有真实 `at/action/reason`，按 approvalId 可查，**可复用于时间线** |
| completion_source | 语义冻结：`user_reported`（MVP 唯一）/ `platform_verified`（MVP 不实现）；**当前无写入点**；设计原文明确"用户点'已投递'仅写 completion_source=user_reported + note" |
| 面试 / 招聘方反馈 / 跟进提醒 | **无任何数据模型与代码** |
| 前端 | 三处 by-job 幂等入口已统一（E.15）；无时间线、无手动进展入口 |

**结论**：设计文档已为"用户回填状态/报告投递"定义了明确的承载列与规则（无需新表）；本轮实现**忠于设计原文的最小写路径 + 只读时间线**，结构化面试/反馈/提醒登记为缺口，不发明模型。

---

## 2. Application 真实数据模型（V15，逐列核对）

```
id, user_id, job_id, resume_version_id(NULL),
status ENUM('drafted','reviewed','approved','user_action_required',
            'completed','failed','withdrawn') NOT NULL,
applied_at DATETIME NULL,
source ENUM('manual','user_reported') NOT NULL,
completion_source ENUM('user_reported','platform_verified') NULL,
completion_note TEXT NULL,
failure_reason VARCHAR(512) NULL,
notes TEXT NULL,
created_at, updated_at(ON UPDATE CURRENT_TIMESTAMP), deleted_at NULL
UQ(user_id, job_id)、UQ(user_id, id)、idx_user_status、idx_applied_at
```

- `status` 语义（`ApplicationStatus` javadoc + 设计 §5.1 状态表"谁写入"）：

| 状态 | 含义 | 设计规定的写入者 | 当前实现 |
|---|---|---|---|
| drafted | 草稿（材料准备中，未投递） | 系统（生成后） | 创建即 drafted ✓ |
| reviewed | 用户已检查内容（≠批准） | **用户** | 无写入口 |
| approved | 用户批准特定版本 | 用户 | 无写入口（审批记录在 approvals 表，不改 applications.status） |
| user_action_required | 需用户自行去平台操作 | 系统（批准自动流转） | **未实现**（属审批模块语义，本轮不改，登记缺口） |
| completed | 操作完成的记录（区分 completion_source） | **用户回填** / 未来平台验证 | 无写入口 |
| failed | 用户操作失败或系统处理失败 | **用户回填** / 系统（failed 记 failure_reason） | 无写入口 |
| withdrawn | 独立终态；撤销需二次确认 + 审计 | 用户 | 无写入口 |

- **状态流转设计**（job-pipeline §10）：drafted → reviewed → approved → user_action_required → completed/failed；实现中 reviewed/approved/user_action_required 均不可达（无人写入），实际可达转换只有 drafted →（用户回填）→ completed/failed/withdrawn。
- **无状态变更代码**：`ApplicationRepository` 接口无 update 方法（JDBC/内存实现一致）；`ApplicationService` 无状态变更方法；`ApprovalService` 明确不改 application 生命周期字段。
- **并发/审计现状**：无状态写入因此无流转校验、无并发保护、无审计；父行锁协议（E.10-C/N-7 `lockByIdAndUserId`）与条件 UPDATE（CAS）模式在材料/审批域已验收，**可直接沿用**。

## 3. ActionLog 与审计能力

- `action_logs`（V12）列通用：`action VARCHAR(64) / entity_type VARCHAR(32) / entity_id BIGINT / before_json / after_json / content_hash / ip / user_agent / created_at`，索引 `idx_user_time`、`idx_entity`。
- **唯一实现是 claim 专用**：`ClaimAuditLog.record(userId, ClaimAuditAction, claimRowId, before, after)`——动作枚举封闭 3 值（`claim_confirm/claim_modify/claim_reject`，注释明令"不擅自新增未定义动作"），`entity_type` 固定 `'claim'`，无任何查询/读取 API。
- 审批审计独立：`ApprovalAuditRepository.Entry(sequence/action/entityType/entityId/contentHash/at/reason)`，按 approvalId 查询（`forApproval`），内存承载，**有真实时间戳，可复用于时间线**。
- **判定**：`action_logs` 不适合直接承载申请事件（端口/动作名/查询能力三缺）。设计 MVP roadmap 虽写明"复用 action_logs 做审计增强（投递记录/completion_source）"，但当前端口泛化属**能力缺口**，本轮登记不扩展（不伪造端口语义、不发明动作名）。

## 4. completion_source 实际用法

- 定义：`ApplicationEnums.CompletionSource`（`user_reported` / `platform_verified`，"MVP 仅 user_reported"）。
- 写入点：**零**（仅 insert 映射为 NULL）。读取点：无展示。
- 设计规则（database-design L387，逐字）："用户点'已投递'仅写 completion_source=user_reported + note，UI 标注'自述未经平台验证'；platform_verified 为第二阶段预留。"
- system-architecture L143："已投递 ≠ 平台确认成功……UI 标注'自述，未经平台验证'"。
- **本轮规则**：服务端固定写 `user_reported`，请求体不接受来源参数；`platform_verified` 仅当既有可信验证流程存在时才可写（当前不存在，永不写入）。

## 5. 当前申请详情 API 与前端

- `GET /api/v1/applications/{id}`（`ApplicationView`）：`status/source/notes/createdAt/updatedAt/versions/versionCount/versionHistoryLostLikely`——**不含** `appliedAt / completionSource / completionNote / failureReason`（本轮加性补齐）。
- `GET /api/v1/materials/overview`（E.15）：列表维度（职位/公司/材料当前版本/审批状态/updatedAt）。
- 审批 API：`GET /{id}/approvals`、`GET /approvals/{id}/audit`（真实审计条目）。
- 前端：`/applications`（+`/materials` 别名）、`/applications/:id`；三处 by-job 幂等入口已统一；无时间线、无手动进展入口、无跟进提醒。

## 6. 可直接复用的能力

1. 父行锁协议 `ApplicationRepository.lockByIdAndUserId`（N-7）+ 条件 UPDATE（CAS）模式；
2. `ApprovalRepository.findByUserId` + `ApprovalAuditRepository.forApproval`（时间线审批事件，真实时间）；
3. `ApplicationMaterialRepository.findVersions`（材料版本事件，真实 createdAt/cause/generator）;
4. `MaterialsOverviewService.overview`（列表维度，加性扩展）；
5. 统一响应/错误码体系（**不新增错误码**：参数错误 40001、归属 40409、状态冲突复用 `BUSINESS_ERROR(42201)`——40901–40911 均已被占用且有专属语义，登记说明）。

## 7. 不足的业务承载能力（缺口登记，不擅自扩展）

| 编号 | 缺口 | 本轮处理 |
|---|---|---|
| G-1 | 用户报告事件无历史表（applications 仅当前值 + updated_at；action_logs 端口 claim 专用） | 时间线中"用户报告投递"以 `applied_at`/`completion_source` 当前值 + `updated_at` 真实时间呈现；**多次报告的历史不可回放**，登记待决（建议未来泛化 action_logs 端口） |
| G-2 | 状态变更无审计写入（设计 §5.3 要求 action_log） | 响应返回 before/after 快照供前端展示；持久审计登记 G-1 同源缺口 |
| G-3 | 无结构化面试/招聘方反馈模型 | 不实现结构化能力；用户自述内容只落 `completion_note`/`failure_reason` 并强制 `user_reported` 标注 |
| G-4 | 无 reminder / follow-up 能力 | 不实现（不引入调度框架/MQ/Redis，不伪造提醒） |
| G-5 | `user_action_required` 的"批准自动流转"未实现 | 属审批模块语义，本轮不改，登记 |
| G-6 | 申请状态冲突无专用错误码 | 复用 42201 + 明确 message（禁止新增码） |
| G-7 | withdrawn 的用户备注无专属列 | 落 `completion_note`（实现选择，报告说明） |

## 8. 测试基线（上一轮，未重跑）

后端全量 **1174 运行 / 1097 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED**（105 类，E.15 交付值）。相关：`ApplicationServiceTest`、`ApplicationEndpointTest`、`ApplicationConsistencyTest`、`ApplicationVersionLockProtocolTest`、`MaterialsOverviewServiceTest`、`MaterialsEndpointTest`。

## 9. 冻结边界

| 项 | 结果 |
|---|---|
| V1–V18 | 18/18 SHA-256 MATCH（比对基线 E.10-C-N7-N8-N9-phase0 §3.1） |
| V19 | 不存在 |
| ADR | 三个 Accepted ADR mtime 2026-11-23 未修改（ADR-003 旁存在历史遗留 `ADR-003-mysql-version.md.bak`，2026-11-23 20:11，非本轮产生，不触碰） |
| `persistence=memory` / `reliable=false` | 未改；applications 仓储为无条件 `@Repository` JDBC 实现（生产运行本就需要 DB 连接），测试一律用内存替身 |
| Git | `main`、0 提交、10 项未跟踪 |
| Docker / MySQL | 不可达 / 未连接 |

---

## 10. 本轮实施计划（基线完成后直接实施）

1. **E16-4 写路径（忠于设计原文）**：`ApplicationRepository` 新增两个条件更新方法
   - `markAppliedByUser`：`applied_at`（用户自述时间，禁未来）+ `completion_source='user_reported'` + `completion_note`；**不改 status**（设计"仅写 completion_source + note"；E16-3 四状态区分）；条件 `applied_at IS NULL AND status 非终态`（重复投递 42201、终态保护）；
   - `reportTerminalOutcome`：用户回填 `completed`（+`completion_source='user_reported'`+`completion_note`）/ `failed`（+`failure_reason`）/ `withdrawn`（+`completion_note`）；条件 `status 非终态`（终态保护；状态白名单仅此三值，**不新增枚举**）；
   - 两者均 `@Transactional` + 父行锁 + 条件 UPDATE（affected=0 → 42201 并发冲突）。
2. **E16-8 只读时间线**：`GET /applications/{id}/timeline`——申请创建、材料版本、审批审计事件（真实 at/action/reason）、用户报告投递（自述标注）；全部带真实时间与来源（system / user_reported），按时间升序；后端用户隔离。
3. **E16-2/3 展示补齐**：`MaterialsOverviewService.overview` 加性下发 `appliedAt/completionSource`（真实列）；详情 `ApplicationView` 加性下发 `appliedAt/completionSource/completionNote/failureReason`；前端区分"材料准备 / 材料审批 / 申请进度 / 投递（自述）"四类状态，来源为空显示"来源未记录"。
4. **E16-1 入口**：沿用 E.15 已统一的 by-job 幂等链路，无新页面。
5. 不做：结构化面试/反馈、提醒、状态机矩阵、action_logs 扩展、任何迁移。

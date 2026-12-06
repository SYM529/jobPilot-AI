# E.7-F-F-A：已作废审批版本重新批准语义审查

- 执行时间：2026-11-29 18:33–18:45（CST）
- 性质：**只读调查 + 方案设计**。未修改任何 Java/SQL/测试/配置，未写库，未提交 Git
- 结论摘要：**该操作在 JDBC 持久化下会以 500（唯一键 1062）失败；在内存持久化下却"成功"并产生重复 version_no 行 —— 同一业务场景在两种持久化实现下行为相反。这是本轮查明的核心缺陷。**

---

## 一、基线核验（只读）

| 项 | 结果 |
|---|---|
| Git 分支 | `main` |
| 提交数 | **0**（`git rev-list --count HEAD` = 0，仓库尚无首个 commit） |
| 工作区 | 全部未跟踪（`?? .env.example / ai/ / docs/ / server/ / web/ …`），无暂存内容 |
| E.7-F-E 报告 | `docs/reports/E.7-F-E-approval-concurrency-and-audit-fix.md`（24,047 B，18:31） |
| `ApprovalService.java` | 14,931 B，mtime 18:22（E.7-F-E 修复后版本） |
| `ApprovalRepository.java` | 4,496 B，18:18（含 E.7-F-E 新增的 2 个当前读方法） |
| `JdbcApprovalRepository.java` | 10,714 B，18:18 |
| `InMemoryApprovalRepository.java` | 5,823 B，18:19 |
| 数据库 | `jobpilot` @ 127.0.0.1:3307，16 表 / 18 迁移 / 0 failed（E.7-F-E 最终恢复后的干净基线） |
| `app.persistence.mode` | `memory`（未修改） |
| `reliable` | `false`（未修改） |

**本轮所有数据库访问仅为 `information_schema` / `SHOW` 类只读元数据查询**，未执行任何 INSERT/UPDATE/DELETE/DDL。

---

## 二、唯一键定义与 DDL 证据

### 2.1 迁移定义（V18，只读）

```sql
CREATE TABLE approvals (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT       NOT NULL,
    application_id          BIGINT       NOT NULL,
    application_version_id  BIGINT       NOT NULL,
    content_type            ENUM('resume','cover','greeting','reply') NOT NULL,
    content_hash            CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no              INT          NOT NULL,
    status                  ENUM('drafted','reviewed','approved','voided','consumed') NOT NULL,
    approved_at             DATETIME     NULL,
    approved_by             BIGINT       NULL,
    consumed_at             DATETIME     NULL,
    expires_at              DATETIME     NULL,
    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_approvals_app_type_no (application_id, content_type, version_no),  -- ★
    KEY idx_user_status (user_id, status),
    CONSTRAINT fk_approvals_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_approvals_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id),
    CONSTRAINT fk_approvals_approved_by
        FOREIGN KEY (approved_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### 2.2 线上库实测（只读元数据，与迁移一致）

```
uk_approvals_app_type_no   1  application_id  non_unique=0
uk_approvals_app_type_no   2  content_type    non_unique=0
uk_approvals_app_type_no   3  version_no      non_unique=0
```

约束清单：`PRIMARY KEY(id)`、`UNIQUE uk_approvals_app_type_no`、3 个 FOREIGN KEY；**无 CHECK 约束**。

### 2.3 这个唯一键意味着什么（关键）

唯一键**不含 `status`、不含 `application_version_id`、不含审批轮次**。因此：

> 对任意一个 `(application_id, content_type, version_no)` 三元组，**整张表生命周期内只允许存在一行**，无论它是 APPROVED / VOIDED / CONSUMED。

也就是说：**数据库层面根本不表达"同一版本可以被批准多次"这件事**。而 `status` 是行内可变字段——一旦某行被置为 VOIDED，这个三元组就被永久占用了。

配套的版本表也有对应约束：`application_versions` 上 `uk_appver_app_kind_no (application_id, kind, version_no)`，保证「同申请同类型下 version_no 唯一」，两表语义是自洽的。

### 2.4 幂等判断与唯一键的口径不一致

`ApprovalService.approve` 的幂等分支只对 `status == APPROVED` 生效：

```java
Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(userId, applicationId, version.id());
if (sameVersion.isPresent() && sameVersion.get().status() == ApprovalStatus.APPROVED) {
    return sameVersion.get();          // 幂等返回
}
// ↓ VOIDED / CONSUMED 的行落到这里，继续走"作废旧批准 + 插入新行"
```

幂等判定口径 = 「**该版本当前是否 APPROVED**」
唯一键口径 = 「**该版本是否曾经存在过任何审批行**」

两者不等价 → VOIDED/CONSUMED 的历史行会让幂等失配，随后 `INSERT` 必然撞键。

---

## 三、当前业务执行路径（`approve` 完整追踪）

`POST /api/v1/applications/{applicationId}/approvals` → `ApprovalController.approve` → `ApprovalService.approve`（`@Transactional(rollbackFor = Exception.class)`）

| 步 | 位置 | 语句 | 读方式 | 在事务内 | 可能命中唯一键 | 是否写入 | 失败是否回滚 | 是否留审计 |
|---|---|---|---|---|---|---|---|---|
| ① | L140 | `approvals.lockApplicationForApproval` → `SELECT id FROM applications WHERE user_id=? AND id=? FOR UPDATE` | **当前读** | 是 | 否 | 否 | — | 否 |
| ② | L143 | `applications.findByIdAndUserId` | 一致性读 | 是 | 否 | 否 | — | 否 |
| ③ | L146 | `versions.findVersion(userId, appId, versionId)` | 一致性读 | 是 | 否 | 否 | — | 否 |
| ④ | L148–150 | 有效期校验（仅内存判断） | — | 是 | 否 | 否 | — | 否 |
| ⑤ | L155–159 | `approvals.findByIdentityForUpdate` → `SELECT … WHERE user,app,version FOR UPDATE` | **当前读** | 是 | 否 | 否 | — | 否 |
| ⑥ | L163–172 | `findApprovedByApplicationAndKindForUpdate` + 逐条 `compareAndVoid` | **当前读 + CAS 写** | 是 | 否 | **是**（旧批准 → VOIDED） | **是** | **是**（`approval_void` / `superseded_by_new_approval`，同事务） |
| ⑦ | L176–179 | `approvals.insert(...)` | 写 | 是 | **是（1062）** | **是** | **是** | 否 |
| ⑧ | L180–181 | `auditLog.append(ACTION_APPROVAL_REQUEST)` | 写 | 是 | 否 | 是 | 是 | 是 |

关键点：

1. **③ `findVersion` 不限制"必须是最新版本"**（`FIND_VERSION_SQL` 只按 `user_id + application_id + id` 精确匹配），所以旧版本能通过校验进入后续步骤——这是本缺陷能走到 `INSERT` 的前提。
2 ⑥ 的作废发生在 ⑦ 的插入**之前**，且都在同一事务：⑦ 失败 → 整事务回滚 → ⑥ 的 VOIDED 也被撤销。**因此不会留下"新批准没成功、旧批准却被作废"的部分写入**。
3. ⑦ 抛出的 `DuplicateKeyException` 在服务层**没有任何捕获/翻译**；`GlobalExceptionHandler` 也没有 `DataAccessException` 分支，最终落入 `@ExceptionHandler(Exception.class)` → **HTTP 500 `INTERNAL_ERROR`**，服务端以 ERROR 级记录完整堆栈。
4. 这条路径**不属于拒绝路径**，没有调用 `rejectAudit`，回滚后**数据库里连一条拒绝审计都不会留下**（只有服务端日志）。

---

## 四、场景矩阵 A–F

状态记号：`A1` = 对版本 `V1`（version_no=1）的审批行；`A2` = 对 `V2`（version_no=2）的审批行；同一 application、同一 kind=`cover`。

| # | 场景 | 初始状态 | 用户动作 | 当前实现结果 | 业务预期是否明确 | 约束是否允许 | 自动化测试覆盖 | 真实 DB 证据 |
|---|---|---|---|---|---|---|---|---|
| **A** | 相同版本、相同类型，重复批准**当前 APPROVED** | A1=APPROVED | 再批准 V1 | ⑤ 命中 APPROVED → **幂等返回 A1**，无新行、无新审计 | 明确（幂等） | 允许（无插入） | ✅ `approveIsIdempotentForSameVersion`（②） | **TEST_BACKED（内存）** |
| **C** | 当前版本已 APPROVED，重复提交相同请求 | A1=APPROVED | 重复 POST | 同 A | 明确 | 允许 | ✅ 同 A | TEST_BACKED（内存） |
| **E1** | 旧版本 APPROVED，新版本存在但**未批准**，重提旧版本 | A1=APPROVED，V2 存在但无审批行 | 再批准 V1 | ⑤ 命中 APPROVED → 幂等返回 A1 | 明确 | 允许 | ✅ 同 A | TEST_BACKED（内存） |
| **F** | 同一 application 的**不同 approval kind** | A1(cover)=APPROVED，另建 A3(resume) | 各自批准 | 唯一键含 `content_type` → 两组互不冲突，各自独立 | 明确 | 允许 | ⚠️ 部分（`listScopedToApplication` ⑯ 涉及多 kind） | TEST_BACKED（内存，间接） |
| **E2** | 旧版本曾被**用户撤销**为 VOIDED，新版本未批准，重提旧版本 | A1=VOIDED（reason=`user_revoked`），V2 无审批 | 再批准 V1 | **JDBC：⑤ 视为非幂等 → ⑦ `INSERT` 撞 1062 → 全事务回滚 → HTTP 500**；**内存：成功新建 `A1'`（同 app/kind/version_no=1）** | **不明确** | **不允许** | ✅ 已覆盖且**断言"成功"**：`auditTrailIsComplete`（⑮） | **内存 TEST_BACKED / JDBC STATIC_PROVEN** |
| **B** | 旧版本曾被**新版本批准取代**为 VOIDED，重提旧版本 | A1=VOIDED（`superseded_by_new_approval`），A2=APPROVED | 再批准 V1 | **JDBC：⑥ 先把 A2 作废 → ⑦ 撞 1062 → 回滚（A2 恢复 APPROVED）→ 500**；**内存：成功，A2 被作废、新建 A1'** | **不明确** | **不允许** | ⚠️ 间接（⑦ 覆盖取代，⑮ 覆盖重批，但两条路径未被组合断言） | **内存 STATIC_PROVEN（由 ⑦+⑮ 组合）/ JDBC STATIC_PROVEN** |
| **D** | 旧版本 VOIDED，新版本 APPROVED，再批准旧版本 | 同 B | 再批准 V1 | 同 B（B 与 D 是**同一终态的两种叙述**） | 不明确 | 不允许 | 同上 | 同上 |

### 4.1 证据等级说明

| 等级 | 含义 |
|---|---|
| **TEST_BACKED（内存）** | 有自动化测试在 `ApprovalServiceTest` 中执行并通过（该测试使用 `InMemoryApprovalRepository`，非 JDBC） |
| **STATIC_PROVEN** | 由代码分支 + 数据库约束定义可直接推导，**本阶段禁止写库，故未取得运行时证据** |
| **NOT_VERIFIED** | 既无测试也无静态确定性 |

> 按用户要求：**没有真实测试证据的一律不标 PASS**。上表中 JDBC 侧结论全部为 STATIC_PROVEN，**不是**运行时验证结果。

### 4.2 最关键的一条证据：测试 ⑮ 已经"替 JDBC 做了决定"

`ApprovalServiceTest.auditTrailIsComplete`（第 481–503 行）实际执行的就是 **E2**：

```java
Approval first = approve(v1.id());          // A1 = APPROVED
service.voidApproval(USER, first.id());     // A1 = VOIDED（user_revoked）
Approval second = approve(v1.id());         // ★ 再次批准同一版本
service.consume(USER, second.id(), …);
```

并断言 `second` 是一条**新的、可消费的**审批记录（有自己的 request/consume 审计）。

也就是说：**内存实现把"重新批准已作废版本"当成合法行为写进了回归测试并长期通过**；而 JDBC 侧的 `uk_approvals_app_type_no` 让同一操作必然失败。

**这不是"JDBC 实现少写了一段代码"，而是"两种持久化实现承载了互相矛盾的业务语义"。** 当前默认 `mode=memory`，意味着线上跑的是"允许重批"的那一套；一旦切 JDBC，同一操作立刻变成 500。

---

## 五、可复现的失败路径（静态推导，本阶段未执行）

### 5.1 最短复现（E2：撤销后重批）

前置：`application_id=APP`、版本 `V1`（`version_no=1`）、`kind='cover'`

| 步 | 操作 | 数据库状态 | 说明 |
|---|---|---|---|
| 1 | `POST .../approvals {versionId: V1}` | 新增行 `(APP,'cover',1) APPROVED` | 成功 |
| 2 | `POST /approvals/{id}/void` | 同一行 → `VOIDED` | 成功（状态列变更，不删行） |
| 3 | `POST .../approvals {versionId: V1}` | **无变化** | ⑤ 命中该行但 `status=VOIDED` → 不幂等返回；⑥ 无 APPROVED 行可作废；⑦ `INSERT (APP,'cover',1)` → **ERROR 1062 Duplicate entry** → 事务回滚 → **HTTP 500** |

### 5.2 较复杂复现（B/D：被新版本取代后重批）

| 步 | 操作 | 数据库状态 |
|---|---|---|
| 1 | 批准 V1 | `(APP,'cover',1) APPROVED` |
| 2 | 批准 V2 | `(APP,'cover',1) VOIDED`、`(APP,'cover',2) APPROVED` |
| 3 | 再批准 V1 | ⑥ 先 CAS 把 `(APP,'cover',2)` 置 VOIDED；⑦ `INSERT (APP,'cover',1)` → 1062 → 整事务回滚 → **两条记录回到步骤 2 的状态** → HTTP 500 |

### 5.3 该路径的副作用清单

| 问题 | 结论 |
|---|---|
| 触发唯一键冲突 | **是**（`uk_approvals_app_type_no`，MySQL 1062） |
| 是否部分写入 | **否**（⑥ 的作废在 ⑦ 失败后被同一事务回滚） |
| 是否留下审计 | **否**（`approval_void` 随事务回滚；这条路径不调用 `rejectAudit`） |
| 客户端可见结果 | **HTTP 500 INTERNAL_ERROR**（不是可读的业务错误） |
| 服务端可观测性 | 仅 ERROR 日志 + 堆栈；数据库无痕迹 |
| 是否存在幂等性误判 | **是**（幂等口径只认 APPROVED，与唯一键口径不一致，见 §2.4） |

---

## 六、方案对比（不代替裁决）

### 方案 A：禁止重新批准已作废版本（fail-closed）

- **业务语义**：审批是"对某个确切版本的最终决定"。一旦该版本的审批被作废（被取代或用户撤销），就不再允许对**同一版本**重新批准；要改内容就产生新版本（与 `uk_appver_app_kind_no` 的版本化思路一致）。
- **DDL 影响**：**无**。唯一键不变。
- **代码影响**：`ApprovalService.approve` 在 ⑤ 之后加一个分支——若 `sameVersion` 存在且 `status != APPROVED`，抛业务异常（新增错误码，或复用 40910）。约 10 行。
- **API 影响**：需要一个明确的错误码（如 `40911 APPROVAL_VERSION_ALREADY_DECIDED`），需在 api-convention 里登记；前端需处理该码的提示文案。
- **历史数据兼容**：完全兼容（不改变已有行）。
- **并发安全**：⑤ 已是当前读且被父记录行锁保护，判定与写入同事务，**天然安全**。
- **测试成本**：低。需新增 1–2 个用例；**并且必须改写现有测试 ⑮**（它现在断言"重批成功"，与方案 A 冲突）。
- **风险**：用户"撤销后再批同一版本"会被拒，必须重新生成版本；若产品认为"撤销是无害操作、应可反悔"，则语义偏严。

### 方案 B：允许重新批准已作废版本（复用同一行，原地恢复）

- **业务语义**：同一版本的审批行是"该版本的决定记录"，允许 `VOIDED → APPROVED` 的复活；不新增行。
- **DDL 影响**：**无**。唯一键不变（这正是它最大的优点）。
- **代码影响**：新增 CAS 方法 `compareAndRestore(id, userId, expected=VOIDED)`；`approve` 的 ⑤ 分支改为「存在 VOIDED 行 → CAS 恢复 → 审计 → 返回该行」。约 30–40 行（含接口、JDBC、内存三处）。
- **API 影响**：无新增错误码；**返回的 `approvalId` 与上次相同**——若外部已按该 id 做过幂等缓存或以 id 关联过投递记录，会产生歧义。
- **历史数据兼容**：兼容（不改变已有行，只改状态）。
- **并发安全**：CAS + 父记录行锁，安全。
- **测试成本**：中（需覆盖 `VOIDED→APPROVED` 的 CAS 竞争、CONSUMED 不可恢复）。
- **风险**：① **审批 id 复用**，时间线只能靠 `action_logs` 还原（`approvals` 行本身只剩最终状态）；② `CONSUMED` 是终态不可复活，需要额外区分，否则语义半开半闭；③ "同一行反复 APPROVED↔VOIDED"会让 `approved_at` 被覆盖，历史批准时间丢失（除非加列）。

### 方案 C：允许重新批准，但生成新的审批轮次（round）

- **业务语义**：同一版本可以有第 1 轮、第 2 轮……第 N 轮审批；每轮独立成行、独立留痕，只有"当前轮"有效。
- **DDL 影响**：**需要新增迁移 V19**：`approvals` 加 `round_no INT NOT NULL DEFAULT 1`；唯一键改为 `(application_id, content_type, version_no, round_no)`；存量行 `round_no=1`。**这会改动已冻结的 DDL，属新裁决范畴。**
- **代码影响**：`Approval` 领域 + 映射 + 插入 SQL + 查询（"当前轮"= `MAX(round_no)`）；幂等改为"当前轮是否 APPROVED"；作废范围限定在当前轮。改动面最大（约 150+ 行）。
- **API 影响**：`ApprovalView` 需暴露 `roundNo`；前端展示可能需要区分轮次。
- **历史数据兼容**：兼容（默认 1），但唯一键变更需在 V19 里先删旧键再建新键。
- **并发安全**：轮次取号需在父记录行锁内 `MAX(round_no)+1`，可行；但要防止并发插入同轮次（唯一键兜底）。
- **测试成本**：高（DDL 迁移 + 领域 + 仓储 + 端到端 + 并发）。
- **风险**：改动最大、触及冻结 DDL；但**唯一能同时满足"允许重批""保留完整历史""id 不复用"**的方案。

### 6.1 对比总表

| 维度 | A 禁止重批 | B 复用行恢复 | C 新轮次 |
|---|---|---|---|
| 业务语义 | 版本决定唯一，改内容请出新版本 | 可反悔，同一行承载最终态 | 同版本可多轮，历史完整 |
| DDL 影响 | 无 | 无 | **需 V19（加列 + 改唯一键）** |
| 代码影响 | 最小（~10 行） | 中（~35 行 + 新 CAS） | 大（~150 行） |
| API 影响 | 新增/复用错误码 | 无（但 id 复用） | 响应加 `roundNo` |
| 历史数据兼容 | 完全 | 完全 | 需默认值 + 键重建 |
| 并发安全 | 安全 | 安全（CAS） | 安全（锁内取号 + 唯一键） |
| 测试成本 | 低（含改 ⑮） | 中 | 高 |
| 主要风险 | 语义偏严 | id 复用 / 时间线丢历史 | 改动最大、动冻结 DDL |
| 两种持久化一致性 | **可一致**（内存也拒） | **可一致**（内存也恢复同 id） | 可一致 |

---

## 七、推荐（仅供裁决参考，不代替决定）

**倾向方案 A**，理由：

1. 唯一键 `(application_id, content_type, version_no)` 本身就表达"一个版本一个决定"，方案 A 是**顺着既有 DDL 语义走**，不与之对抗；
2. **零 DDL 变更**，不触碰冻结设计，不需要新迁移；
3. 改动最小（一个分支 + 一个错误码），且能与现有父记录行锁/当前读天然配合；
4. 能立刻消除"内存允许 / JDBC 500"的分裂——两种实现都变成"明确拒绝"；
5. 与版本表的 `uk_appver_app_kind_no` 语义自洽：内容要变就出 V(n+1)，而不是在同一版本上反复表决。

**但方案 A 有一个必须一并接受的代价**：现有测试 ⑮（`auditTrailIsComplete`）断言"撤销后可重批"，选 A 就必须改写它（改为断言明确拒绝 + 拒绝审计留痕）。这不是"为了过测试而改测试"，而是业务语义变更后测试必须同步——需要你在裁决时一并确认。

**若产品口径是"撤销应可反悔"**，则选 B（成本可控），但要接受"审批 id 复用"和"需靠 action_logs 还原时间线"。
**若未来要做"多次审批/多轮复核"的产品能力**，则 C 是唯一正解，但应作为独立阶段（含 V19）单独立项。

---

## 八、真实 MySQL 测试设计（本阶段仅设计，未执行）

统一前置：`user_id=901`、`application_id=901`、`job_id=901`；`V1/version_no=1`、`V2/version_no=2`；`kind='cover'`；每个用例前清理该用户的 approvals / application_versions / applications / jobs / action_logs。所有用例在**两个独立 `ApprovalService` 实例 + 真实 DataSource + `DataSourceTransactionManager`** 下运行（即 E.7-F-E 已建立的容器形态）。

| # | 用例 | 初始数据 | 事务/时序 | 预期状态 | 断言 |
|---|---|---|---|---|---|
| T1 | 当前 APPROVED 重复批准 | A1(APPROVED) | 单线程，连续两次 `approve(V1)` | 仍 1 行 APPROVED | 两次返回同一 id；`COUNT(*)=1`；`approval_request` 审计=1（不重复） |
| T2 | **旧版本 VOIDED 后重新批准**（E2，当前缺陷） | A1(VOIDED, user_revoked) | 单线程 `approve(V1)` | **取决于方案**：A→40911；B→同一 id 恢复 APPROVED；C→新行 round=2 | 记录实际异常类型/错误码；`COUNT(*)`；审计条数与顺序 |
| T3 | 新版本 APPROVED 后重批旧版本（B/D） | A1(VOIDED), A2(APPROVED) | 单线程 `approve(V1)` | A→拒绝且 **A2 仍 APPROVED**；B/C→按各自语义 | 关键断言：**A2 不得因本次失败而变成 VOIDED**（当前实现靠回滚保证，需实测确认） |
| T4 | 相同版本并发重复批准 | 无审批行 | 2 连接 + `CountDownLatch` 同时 `approve(V1)` | 1 行 APPROVED | 两次返回同一 id；无 `DuplicateKeyException`；`COUNT(*)=1` |
| T5 | 不同版本并发批准 | 无审批行 | 2 连接同时 `approve(V1)` / `approve(V2)` | 1 条 APPROVED + 1 条 VOIDED | `approved=1`、`voided=1`（E.7-F-E 已覆盖，此处回归） |
| T6 | 不同 approval kind | V1(cover)、V3(resume) | 单线程分别批准 | 两行并存，各自 APPROVED | `COUNT(*)=2`；互不作废 |
| T7 | **唯一键冲突后的事务回滚** | A1(VOIDED), A2(APPROVED) | 强制走 T3 的失败路径 | 无部分写入 | `A2.status == 'approved'`（回滚生效）；`COUNT(*)=2`；无 `approval_void` 新审计；**HTTP/异常层面需断言错误码而非 500**（依赖方案） |
| T8 | 审计记录完整性 | 同 T2/T3 | 单线程 | 审计条数 = 状态变更次数 | 每次 request/void/consume 各一条；`after_json.reason` 正确；**拒绝场景必须有 `approval_reject`（当前缺陷下为 0，选 A 后应=1）** |

### 8.1 断言的"现状对照"（用于后续判定是否修好）

| 用例 | 当前 JDBC 预期（未运行，静态） | 修复后应有的断言 |
|---|---|---|
| T2 | 抛 `DuplicateKeyException` → 500 | 方案 A：抛 `BusinessException(40911)`；方案 B：返回原 id 且状态 APPROVED；方案 C：新行 round=2 |
| T3 | 抛 `DuplicateKeyException`，A2 回滚回 APPROVED | 方案 A：A2 保持 APPROVED + 明确错误码；且**必须有 `approval_reject` 审计** |
| T7 | 无部分写入（靠 `@Transactional` 回滚） | 同上，且错误码可读 |

> T2/T3 的"当前预期"是**静态推导**，本阶段未执行任何写入，故不标注 PASS/FAIL，只作为后续验证的基线。

---

## 九、修改文件清单

**空。** 本轮未修改任何 Java / SQL / 测试 / 配置文件。

（唯一新增的产物是本次交付的报告本身：`docs/reports/E.7-F-F-A-approval-reapproval-semantics-audit.md`。）

已核验：`V1–V18` 的 mtime 与 SHA-256 与 E.7-F-E 结束时一致；`application.yml`、`ApprovalReliabilityHeaderFilter`、前端文件均未触碰。

---

## 十、数据库变更清单

**空。** 本轮仅执行只读元数据查询（`information_schema.statistics` / `table_constraints` / `schemata`、`SHOW` 类），未执行任何 DDL/DML，未创建/删除数据库，未插入或删除任何测试数据，未启动或停止 Docker。

当前 `jobpilot` 仍为 E.7-F-E 最终恢复的干净基线：16 表 / 18 迁移 / 0 failed / 业务表 0 行。

---

## 十一、Git 变更情况

| 项 | 状态 |
|---|---|
| 分支 | `main` |
| 提交 | **0**（仓库仍无首个 commit） |
| 本轮是否 `git add` / `commit` | **否** |
| 工作区 | 与调查前一致（全部未跟踪） |

---

## 十二、未确认问题（需要业务裁决或后续验证）

1. **【需裁决】重新批准已作废版本的业务口径**：禁止（A）/ 允许并复用行（B）/ 引入轮次（C）？这是本轮唯一需要你决定的根本问题。
2. **【需裁决】若选 A，错误码怎么定**：新增 `40911` 并在 api-convention 登记，还是复用 `40910 APPROVAL_STATE_CONFLICT`？前者语义更准，后者零契约变更。
3. **【需裁决】内存与 JDBC 的不一致如何处置**：无论选哪个方案，都必须让两种实现行为一致；当前 `mode=memory` 是默认运行态，用户的真实体验是"允许重批"。
4. **【未验证】JDBC 侧 1062 的实际发生位置**：本阶段禁止写库，全部为静态推导；需在下一阶段用 T2/T3 在真实 MySQL 上确认（包括"回滚是否确实把 A2 恢复为 APPROVED"）。
5. **【未验证】`CONSUMED` 版本的重新批准**：本文档主要分析 VOIDED；`CONSUMED` 也是终态、也占用同一唯一键三元组，重批同样会 1062。是否与 VOIDED 同等处理，需在裁决时一并明确。
6. **【未验证】并发下的重批竞争**：两个连接同时重批同一个已作废版本，在方案 B/C 下的行为（CAS 竞争 / 轮次取号）尚无测试。
7. **【设计遗留】`approvals.status` 中的 `drafted` / `reviewed` 未使用**：`ApprovalStatus` 枚举只实现三值，DDL 五值枚举的另两值目前无路径可达。与本题无关，但属同一张表的口径空白。

---

## 十三、停止声明

本阶段仅完成只读调查与方案设计，**未修改任何代码/DDL/配置，未写库，未提交 Git，未选定业务方案**。

请就 §12 第 1–3 条给出明确业务裁决；收到裁决后我再进入实施阶段。

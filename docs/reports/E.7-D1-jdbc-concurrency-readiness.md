# E.7-D1 报告二 — JDBC 接线准备与跨实例审批并发控制

- 阶段：E.7-D1
- 时间：2026-11-29
- 结论先行：**并发控制代码已实现（行锁 + 条件更新），但跨实例保证尚未实测 → BLOCKED**；
  四个 JDBC 适配器逐项复核通过（发现并修复 1 处时钟不一致）；服务层依赖已收敛到端口，**仍未装配 JDBC**。

---

## 一、V18 结构分析（只用已批准 DDL）

`server/src/main/resources/db/migration/V18__create_approvals.sql`（只读，未改）：

| 要素 | 实际定义 | 对并发控制的意义 |
|---|---|---|
| 唯一键 | `uk_approvals_app_type_no (application_id, content_type, version_no)` | 防"同一版本重复审批"；**不能**防"v2 与 v3 各一条 APPROVED"（version_no 不同） |
| 复合外键 1 | `(user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)` | 审批版本必属该申请、该用户 |
| 复合外键 2 | `(user_id, application_id) → applications(user_id, id)` | 审批必属该申请 |
| 单列外键 | `approved_by → users(id)`（NULL 允许） | Q-19 |
| 状态 | `ENUM('drafted','reviewed','approved','voided','consumed')` | 只实现 3 值（E.6-C 既有决定） |
| 消费条件列 | `consumed_at`、`expires_at` | CAS 的两个判据 |

**结论**：V18 **没有**可用于"同一申请同时只有一条 APPROVED"的数据库约束，
必须在事务层加锁；且**不得**为了省事新增唯一约束（未获批准）。

---

## 二、方案：以 `applications` 父记录作为串行化点

### 2.1 为什么锁父记录而不是锁 `approvals`

- `approvals` 在"首次批准"时还没有对应行，`SELECT ... FOR UPDATE` 锁不到"将要插入的那一行"（无行可锁，只能锁间隙，语义随隔离级别漂移）；
- `applications` 行**必然存在**（批准前已校验 40409），且它的粒度恰好是
  `(user_id, application_id)`——正是需要串行化的范围；
- 锁父行后，同一申请的所有批准事务排队，旧审批作废与新审批插入在临界区内完成。

### 2.2 实现

**端口新增**（`ApprovalRepository`）：

```java
void lockApplicationForApproval(long userId, long applicationId);
```

| 实现 | 行为 |
|---|---|
| `InMemoryApprovalRepository` | **空操作**（javadoc 明示：单 JVM 的互斥由服务层临界区提供，该方法不提供也不宣称跨实例能力） |
| `JdbcApprovalRepository` | `SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE` |

SQL 常量（`public static final`，供静态契约测试）：

```sql
SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE
```

两个占位符 → **不是全表锁**（静态测试断言 `split("?").length-1 == 2`）。

**调用顺序**（`ApprovalService.approve`，已改）：

```
① applications.findByIdAndUserId        → 40409（存在性 + 租户）
② versions.findVersion                  → 40410（版本归属）
③ approvals.lockApplicationForApproval  ← 新增：临界区入口
④ expiresAt 校验                        → 40001
⑤ 幂等扫描（同版本 APPROVED）           → 命中直接返回（也已持锁）
⑥ 作废旧批准（compareAndVoid + 审计）
⑦ 插入新批准（approvedBy = 认证 userId + 审计）
```

顺序由 `ApprovalConcurrencyReadinessTest.approveLocksBeforeInserting` 用记录型替身证明：
调用序列必须恰为 `["lock:<uid>:<appId>", "insert"]`。

### 2.3 失败关闭

锁失败（连接/超时/死锁）→ 异常上抛，**不产生任何审批**，不吞异常继续写
（`lockFailureIsFailClosed`：零落库 + 原异常类型保留）。

---

## 三、事务边界：能证明什么、不能证明什么

### 3.1 静态可证（已有测试）

| 命题 | 证据 |
|---|---|
| `approve` 处于事务内 | 反射断言方法上有 `@Transactional(rollbackFor = Exception.class)` |
| 审批与审计共用同一 `JdbcTemplate` 类型 | 两个适配器构造器首参均为 `org.springframework.jdbc.core.JdbcTemplate` |
| 版本与引用共用同一 `JdbcTemplate` | `JdbcApplicationMaterialRepository` 由**同一个** `JdbcTemplate` 派生两个委托（构造器实现） |
| 消费是单条条件 UPDATE | `CAS_CONSUME_SQL` 含 `status = ?` + `consumed_at IS NULL` + `expires_at ... > ?`（静态断言） |

### 3.2 仍不能证明（BLOCKED）

| 命题 | 为什么不能 |
|---|---|
| "锁真的覆盖了后续写入" | 需要真实连接 + 事务管理器在**同一连接**上执行；`@Transactional` 与 `JdbcTemplate` 在同一 `DataSource` 下成立，但未实测 |
| "两个实例并发批准只剩一条 APPROVED" | 需两进程/两连接并发实测（本环境禁止连库） |
| "死锁/超时被正确回滚" | 需 MySQL 的 `innodb_lock_wait_timeout` 行为 |
| "审计与审批同事务提交/回滚" | 需真实事务回滚观测 |

**因此本报告不声称跨实例安全已成立**，只声称"代码已按行锁方案就位、静态契约有测试锁定"。

### 3.3 已知限制（不隐瞒）

1. `ApprovalService` 仍保留 `synchronized (approveLock)`：内存装配下它是**唯一**保证；
   JDBC 装配后它变成冗余（同 JVM 串行化），**不能**被当作跨实例保证，注释已如此写明；
2. `JdbcApprovalRepository.clear()` 抛 `UnsupportedOperationException`（JDBC 不应有清空能力）；
3. `ApprovalStatus` 仍只有 3 值实现（`drafted`/`reviewed` 未使用，属既有决定，未扩大）；
4. 行锁依赖 `applications` 行存在；若未来允许"无申请的审批"，本方案需重新设计（当前业务不成立）；
5. **注释文档债务（本阶段未改，登记）**：审批包 6 处 javadoc 仍写"Q-17/Q-18 阻断"，而两项裁决与
   V16–V18 迁移均已完成——真实原因已变为"迁移未执行、无数据库环境、JDBC 未装配"。
   事实陈述（"表未建"）仍成立，但归因过时；属文档清理项，不影响行为，未在本阶段扩大改动面。

---

## 四、四个 JDBC 适配器逐项复核（实施 D）

| 检查项 | 版本 | 引用 | 审批 | 审计 |
|---|---|---|---|---|
| 列与 V16/V17/V18/V12 一致 | ✅ 10 列 | ✅ 8 列 | ✅ 13 列 | ✅ 写入 6 列 |
| BIGINT | ✅ `setLong`/`getLong` | ✅ | ✅ 含 `approved_by` 的 `setNull(Types.BIGINT)` + `wasNull` 还原 | ✅ `entity_id` long |
| ENUM | ✅ kind/cause `fromDbValue` 严格 | ✅ claim_role | ✅ content_type/status 严格 | — （action 是 VARCHAR） |
| NULL | ✅ generator | ✅ evidence_id | ✅ approved_at 非空、consumed/expires/approved_by 可空 | ✅ after_json 可空 |
| JSON | ✅ `content_json` 用 JsonMapper 双向；读缺 `text` 抛错 | — | — | ✅ `after_json` 仅写 reason |
| UTC 时间 | ✅ `Timestamp.from(instant)`（依赖连接时区 UTC） | ✅ | ✅ | ✅ |
| 每条 SQL 带 `user_id` | ✅ | ✅ | ✅ | ✅ |
| 无"只按 id 访问"的路径 | ✅ 三元 WHERE | ✅ 二元 WHERE | ✅ `id + user_id` | ✅ `user_id + entity_type(+entity_id)` |
| 参数绑定 | ✅ 全 `?`（静态断言无引号字面量） | ✅ 7 个 | ✅ 6/12 个 | ✅ 6 个 |
| 事务边界 | `removeVersion` `@Transactional`（先删 refs 后删 version） | `save` `@Transactional` | 由服务层 `approve/consume/void` 事务承载 | 随调用方事务 |
| 异常不被伪装成 404 | ✅ 仅"零行"→40410；`DataAccessException` 上抛 | ✅ 重复键→40909，其余上抛 | ✅ 仅零行→empty/0，不造 404 | ✅ 上抛 |
| 无 JVM 锁 | ✅ 无 | ✅ 无 | ✅ 无（锁在 SQL） | ✅ 无 |

**复核中发现并修复的问题（1 处）**：

| 问题 | 修复 |
|---|---|
| `JdbcApprovalAuditRepository.append` 用 `Instant.now()` 而非注入的 `Clock`，与其余三个适配器不一致（测试无法固定时间、审计时间与研究时钟漂移） | 构造器新增 `Clock`，改用 `clock.instant()`；类仍无 Spring 注解，未装配 |

**保持不动的既有设计（复核确认无误）**：
`JdbcClaimAuditLog`（既有）只写必要列、不写正文 —— 与本阶段四个适配器口径一致。

---

## 五、接线准备：服务层依赖收敛（本阶段新增，非任务书条目但属必要）

E.7-D 的服务层依赖**具体内存类** `ApplicationMaterialStore`，JDBC 侧无法替换。本阶段处理：

| 变更 | 内容 |
|---|---|
| 新增组合端口 | `ApplicationMaterialRepository extends ApplicationVersionRepository, GenerationClaimRefRepository`（**空接口，只做类型组合**） |
| Store 实现组合端口 | `ApplicationMaterialStore implements ApplicationMaterialRepository` |
| `ApplicationService` / `MaterialGenerationService` | 字段与构造参数类型 → `ApplicationMaterialRepository`（**调用面无改动**） |
| `ApprovalService` | 只依赖更窄的 `ApplicationVersionRepository` |
| 新增 JDBC 组合实现 | `JdbcApplicationMaterialRepository`（委托两个适配器，**同一 JdbcTemplate**；无 Spring 注解） |

**测试零改动**：所有测试仍传 `ApplicationMaterialStore` 实例（它是子类型），964→979 的通过数变化全部来自新增用例。

---

## 六、接线前剩余清单（仍不做）

1. **装配开关**：配置类按属性在 `ApplicationMaterialRepository` 的二选一实现间切换（内存 / JDBC）；
2. **JDBC 审批装配**：`ApprovalRepository` 与 `ApprovalAuditRepository` 同时切 JDBC（否则"锁在 JDBC、写在内存"毫无意义）；
3. **迁移执行 + 备份**（需授权）；
4. **跨实例并发实测**（两连接，验证只剩一条 APPROVED、消费一次、过期拒绝）；
5. **`persistence=in_memory` 改持久化**——必须等 1–4 全部通过，本阶段一行未改。

---

## 七、BLOCKED / NOT_RUN

| 项 | 状态 |
|---|---|
| 行锁真实行为（`FOR UPDATE` 是否按预期阻塞） | **BLOCKED**（无 MySQL） |
| 跨实例"仅一条 APPROVED" | **BLOCKED** |
| 审计与审批同事务回滚 | **BLOCKED** |
| 死锁/超时处理 | **BLOCKED** |
| generated key 真实取值 | **BLOCKED** |
| 迁移执行 / `flyway_schema_history` | **NOT_RUN**（禁止） |
| JDBC Bean 装配 | **未做**（任务书明令禁止） |

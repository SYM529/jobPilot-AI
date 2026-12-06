# E.7-E 报告二 — 事务与并发保证

- 阶段：E.7-E
- 时间：2026-11-29
- 定位：本阶段最高优先级项（任务书 §五）。**静态可证的部分逐条给证据；不可证的明确 BLOCKED，不用注解代替证明。**

---

## 一、C1 事务代理核验

### 1.1 事务管理器与 DataSource 是否同源

| 事实 | 证据 |
|---|---|
| 只有一个 `DataSource` | `application.yml` 仅 `spring.datasource`（Hikari）；无第二个数据源声明 |
| 只有一个 `JdbcTemplate` | Boot 自动配置；`PersistenceModeWiringTest.jdbcModeWiresJdbcOnly` 断言 `hasSingleBean(JdbcTemplate.class)` |
| 只有一个事务管理器 | Boot `DataSourceTransactionManagerAutoConfiguration` 在单 DataSource 下自动配置唯一 `DataSourceTransactionManager`；项目无自定义 `PlatformTransactionManager`（`grep transactionManager` 仅命中无） |
| `JdbcTemplate` 参与事务 | `JdbcTemplate` 通过 `DataSourceUtils.getConnection(dataSource)` 取连接，事务同步激活时复用事务连接（Spring 既定契约） |
| 启用 `@Transactional` | Boot `TransactionAutoConfiguration` 在存在 `PlatformTransactionManager` 时自动 `@EnableTransactionManagement` |

**结论**：同源成立（静态）。真实提交/回滚 = **BLOCKED**。

### 1.2 `@Transactional` 方法清单与调用来源

| 方法 | 所在 Bean | 调用来源 | 是否经代理 |
|---|---|---|---|
| `ApprovalService.approve` | `ApprovalService` | `ApprovalController`（跨 Bean） | ✅ |
| `ApprovalService.consume` | 同上 | `ApprovalController` | ✅ |
| `ApprovalService.voidApproval` | 同上 | `ApprovalController` | ✅ |
| `JdbcApplicationMaterialRepository.save` | 组合实现（新增注解） | `ApplicationService.recordRefs` / `MaterialGenerationService.buildAndRecordRefs`（跨 Bean） | ✅ |
| `JdbcApplicationMaterialRepository.removeVersion` | 同上 | `MaterialGenerationService` 补偿路径（跨 Bean） | ✅ |
| `JdbcApplicationVersionRepository.removeVersion` | 委托对象（**非 Bean**） | 仅被组合实现内部调用 | ❌ **代理不生效**（已由组合实现接管事务） |
| `JdbcGenerationClaimRefRepository.save` | 委托对象（**非 Bean**） | 仅被组合实现内部调用 | ❌ 同上 |

**自调用检查**：三个服务内部无 `this.xxx()` 调用自身的 `@Transactional` 方法
（`ApprovalService` 的私有 `require(...)` 无注解；`ApplicationService` 的 `create` 无注解）。

### 1.3 发现并修复的真实缺陷（本轮）

`JdbcApplicationMaterialRepository` 用 `new` 创建两个委托对象——**它们不是 Spring Bean，
其 `@Transactional` 永远不会被代理**。若不处理，"COUNT + 多条 INSERT"与"先删引用再删版本"
将没有事务边界（自动提交下逐条生效，失败即半成品）。

**修复**：在组合实现上声明事务（`save`、`removeVersion`），使事务边界落在**唯一被代理的 Bean** 上；
类 javadoc 明确"委托非 Bean、其注解不生效、边界由本类决定"。委托对象上的注解**保留**（若将来
改为注入 Bean 仍然正确），但注释说明当前不生效，避免误读。

> 局限（如实）：`MaterialGenerationService.generate` 是"建版本 → 写引用 →（失败）删版本"三个
> 独立事务，靠**补偿**保证一致性；不是单事务。原因：该方法在中间会调用外部 AI 服务
> （HTTP），把 DB 事务跨在网络调用上会长时间持锁。补偿语义已有测试（C20/C21），
> 但"进程在两步之间崩溃"仍会留下有版本无引用的行 → 登记为**已知风险**（需后续用
> 状态位或 outbox 解决，不属本阶段）。

---

## 二、C2 批准流程（JDBC 模式）

### 2.1 调用链与事务边界

```
ApprovalController.approve                        （无事务）
  └─ ApprovalService.approve                      @Transactional(rollbackFor=Exception)  ← 代理入口
       ① applications.findByIdAndUserId            JdbcApplicationRepository（同 JdbcTemplate）
       ② versions.findVersion                      → 组合实现 → JdbcApplicationVersionRepository
       ③ approvals.lockApplicationForApproval      → SELECT id FROM applications
                                                       WHERE user_id = ? AND id = ? FOR UPDATE
       ④ expiresAt 校验（早于当前 → 40001）
       ⑤ 幂等扫描（同版本 APPROVED → 直接返回，也持锁）
       ⑥ 旧批准作废：compareAndVoid（条件 UPDATE）+ 审计 append
       ⑦ 插入新批准（approvedBy = 认证 userId）+ 审计 append
       ── 方法返回 → 事务提交（一次） ──
```

| 要求 | 实现 | 证据 |
|---|---|---|
| 同一 `(userId, applicationId)` 串行化 | 父记录行锁，**WHERE 带 user_id** | `LOCK_APPLICATION_SQL`（静态断言含 `user_id = ?` 且仅 2 个占位符，非全表锁） |
| 锁在读写之前 | 顺序 ③ 早于 ⑤⑥⑦ | `approveLocksBeforeInserting`（记录型替身断言序列 `[lock, insert]`） |
| 只用 `applicationId` 锁他人记录 | **不可能**：SQL 同时带 `user_id` | 同上静态断言 |
| 锁失败 → 回滚 | 异常上抛，事务回滚 | `lockFailureIsFailClosed`（零落库） |
| 审计与审批同事务 | 同一 `@Transactional` 方法内、同一 `JdbcTemplate` | 见 §四 |

**JDBC 模式下 `synchronized (approveLock)` 仍在**（保留内存模式的线程安全），
但注释明确它**不是**跨实例保证；跨实例依赖行锁。

### 2.2 不能证明的部分

- `FOR UPDATE` 在真实 InnoDB 上是否按预期阻塞 → **BLOCKED**；
- 两连接并发批准是否只剩一条 APPROVED → **BLOCKED**（`ApprovalConcurrencyReadinessTest` 只证明
  调用顺序与静态 SQL 形状，**不替代**并发实测）；
- 死锁检测/`innodb_lock_wait_timeout` 行为 → **BLOCKED**。

---

## 三、C3 消费流程

单条条件 UPDATE（`JdbcApprovalRepository.CAS_CONSUME_SQL`）：

```sql
UPDATE approvals SET status = ?, consumed_at = ?
 WHERE id = ? AND user_id = ? AND status = ? AND consumed_at IS NULL
   AND (expires_at IS NULL OR expires_at > ?)
```

| 要求 | 满足方式 |
|---|---|
| 只消费一次 | `status = 'approved'` + `consumed_at IS NULL` 双重条件，返回行数 1/0 |
| 租户隔离 | `user_id = ?` |
| 过期不可消费 | SQL 内 `expires_at` 条件（**纵深防御**：服务层已先判 42209） |
| contentHash / 版本绑定 | 服务层先比对 `applicationVersionId` 与 `contentHash`（42208），再 CAS |
| 并发只有一次成功 | 条件 UPDATE 的行锁语义（静态）；**实测 BLOCKED** |
| 错误码语义不变 | 40910 已消费/状态冲突；42208 哈希不符；42209 过期；42210 被新版本取代（未改） |

---

## 四、C4 审计一致性

| 检查 | 结果 |
|---|---|
| 审计与状态变更在同一 `@Transactional` 方法内 | ✅（`approve`/`consume`/`voidApproval` 内调用 `auditLog.append`） |
| 审计写入走同一 DataSource | ✅（`JdbcApprovalAuditRepository` 构造参数为同一 `JdbcTemplate` Bean） |
| 审计实现是否可能自建连接 | ❌ 不会：只用注入的 `JdbcTemplate`，无 `DriverManager`/新 `DataSource` |
| "审批成功但审计丢失" | 静态上不可能（同事务，任一抛异常 → 整体回滚）；**实测 BLOCKED** |
| "审计成功但审批回滚" | 同上（同一事务的写入一起回滚） |
| 事务代理失效导致部分提交 | 已核验：所有 `@Transactional` 方法均由**跨 Bean 调用**进入（§1.2）；组合实现的委托对象问题已由 §1.3 修复 |

**审计失败会回滚审批**：`auditLog.append` 抛 `DataAccessException` → 传播出 `approve` →
`rollbackFor=Exception` 生效。**未用 Mockito 模拟**这一点（会变成"测 mock"），
真实回滚观测 → **BLOCKED**。

---

## 五、BLOCKED / NOT_RUN（事务与并发）

| 项 | 状态 | 说明 |
|---|---|---|
| 真实连接上的 `FOR UPDATE` 阻塞与释放 | **BLOCKED** | 需 MySQL |
| 两实例并发批准仅一条 APPROVED | **BLOCKED** | 需两连接；单 JVM 测试不能替代 |
| 并发消费仅一次成功（DB 级） | **BLOCKED** | 同上 |
| 审计失败导致回滚 | **BLOCKED** | 需真实约束/异常注入 |
| 死锁/超时回滚 | **BLOCKED** | 需 InnoDB 行为 |
| 时区往返（UTC） | **BLOCKED** | 需真实连接 |
| 迁移执行 | **NOT_RUN** | 明令禁止 |
| Spring Boot 启动 | **NOT_RUN** | 明令禁止 |

---

## 六、结论

- **静态层面**：事务边界、锁位置、租户条件、审计同源均有代码与测试证据；
- **修复了一处真实缺陷**：组合实现的委托对象非 Bean，其 `@Transactional` 不生效 → 事务已上移到组合实现；
- **不宣称**跨实例安全、不宣称可靠持久化、不改 `persistence=in_memory` / `reliable=false`；
- 真实并发/回滚/锁行为一律 **BLOCKED**，等数据库环境。

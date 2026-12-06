# E.7-E 报告三 — 测试与验证

- 阶段：E.7-E
- 时间：2026-11-29
- 环境：Windows + JDK 17 + Maven Wrapper；**未连 MySQL、未启 Docker/Spring Boot、未执行 SQL/Flyway**

---

## 一、真实结果

### 1.1 后端全量（`./mvnw clean test`）

```
[INFO] Tests run: 985, Failures: 0, Errors: 0, Skipped: 48
```

| 指标 | 数值 | 说明 |
|---|---|---|
| 运行总数 | **985** | E.7-D1 基线 979 |
| 通过 | **937** | +6（全部为新增装配测试） |
| 失败 | **0** | — |
| 错误 | **0** | 既有 `contextLoads` 仍为 Skipped（门控），不是 error |
| 跳过 | **48** | **47 = JDBC 集成（BLOCKED）** + **1 = 启动测试（NOT_RUN）** |
| 构建 | SUCCESS | — |

Skipped **不计入**通过数。

### 1.2 离线编译

```
./mvnw -o -q compile → 退出码 0
```

### 1.3 受接线影响的专项（7 类，94 例）

```
Tests run: 94, Failures: 0, Errors: 0, Skipped: 0
```

| 测试类 | 例数 | 说明 |
|---|---|---|
| `ApplicationServiceTest` | 18 | 申请服务（构造参数改为端口后行为不变） |
| `MaterialGenerationServiceTest` | 28 | 生成闭环（含补偿 C20/C21） |
| `ApplicationApprovalWorkflowTest` | 2 | 全链路 HTTP（申请→生成→批准→编辑→旧审批失效） |
| `ApplicationEndpointTest` | 10 | 申请端点切片 |
| `ApprovalConcurrencyReadinessTest` | 6 | 锁顺序/失败关闭/事务注解 |
| `ApprovalServiceTest` | 17 | 审批服务（并发批准、水位、哈希、过期） |
| `ApprovalEndpointTest` | 13 | 审批端点（含可靠性响应头与正文标注断言） |

### 1.4 前端 / AI

| 项 | 状态 | 原因 |
|---|---|---|
| 前端 typecheck / build | **NOT_RUN** | 未修改任何前端文件 |
| AI 服务测试 | **NOT_RUN** | 未修改 `ai/` |

---

## 二、新增测试：`PersistenceModeWiringTest`（6 例，全 PASS）

只加载 `PersistenceConfiguration`，用 `ApplicationContextRunner` 验证装配；
`jdbc` 分支注入的 `JdbcTemplate` 基于 `DriverManagerDataSource`，**构造不建立连接**。

| 用例 | 断言 |
|---|---|
| `defaultModeWiresMemoryOnly` | 未配置 → 三端口均为内存实现；`Jdbc*` **未被注册**（`doesNotHaveBean`） |
| `explicitMemoryModeWiresMemoryOnly` | 显式 `memory` 与默认一致；每端口 `hasSingleBean`（无重复候选） |
| `jdbcModeWiresJdbcOnly` | 三端口均为 JDBC 实现；内存实现**未被注册**；`JdbcTemplate` 仅 1 个 |
| `invalidModeFailsFast` | `mode=mysql` → 启动失败，根因 `IllegalArgumentException`，消息含 `memory`/`jdbc` |
| `jdbcModeWithoutJdbcTemplateFails` | 缺 `JdbcTemplate` → `NoSuchBeanDefinitionException`（消息含 `JdbcTemplate`），**不回退内存** |
| `servicesDependOnPortsOnly` | 反射：三个服务的所有构造参数都不是具体存储实现类 |

### 2.1 测试过程中修正的两处（如实记录）

| 问题 | 处理 |
|---|---|
| 首次运行 1 例失败：在**启动失败**的上下文上调用 `doesNotHaveBean(...)`，Boot 的断言会直接抛错（拒绝检查失败上下文） | 改为断言失败根因类型（`NoSuchBeanDefinitionException`）+ 消息含 `JdbcTemplate`；"未回退内存"由"根本不注册内存 Bean"的另外两个用例覆盖 |
| 报告初稿把用例名写成 `explicitMemoryModeWiresOnlyMemoryBeans` | 已更正为实际方法名 `explicitMemoryModeWiresMemoryOnly` |

---

## 三、任务书测试要求 → 覆盖对照

| 要求 | 覆盖 | 结果 |
|---|---|---|
| 默认 memory 只装配内存 Bean | `defaultModeWiresMemoryOnly` | PASS |
| jdbc 仅装 JDBC Bean | `jdbcModeWiresJdbcOnly` | PASS |
| 两种模式无重复 Bean | 两用例中的 `hasSingleBean` + `doesNotHaveBean` | PASS |
| JDBC 缺依赖明确失败 | `jdbcModeWithoutJdbcTemplateFails` | PASS |
| 不允许静默降级 | `invalidModeFailsFast` + 上一条 | PASS |
| 五个 Repository 端口注入正确 | 三端口装配断言（`ClaimAuditLog` 既有 JDBC，未改）；另两个为组合端口的组成端口，由同一 Bean 实现 | PASS（部分为类型断言） |
| userId 租户隔离 | `RepositoryTenantIsolationTest`（5 例，E.7-D）+ 静态 SQL 断言 | PASS |
| 引用返回真实生成 ID | `GenerationClaimRefSaveTest`（5 例，E.7-D1） | PASS |
| 审批与审计同事务资源的配置契约 | 单一 `JdbcTemplate` Bean 断言 + `jdbcAdaptersShareJdbcTemplate`（反射首参类型）+ `approveIsTransactional` | PASS（静态） |
| 批准先锁父记录再写 | `approveLocksBeforeInserting`（序列 `[lock, insert]`） | PASS |
| 作废+插入同事务 | 同一 `@Transactional` 方法内的调用顺序（代码路径）+ 注解断言 | PASS（静态） |
| 审计失败回滚审批 | **BLOCKED**（需真实数据库异常注入；不以 Mockito 替代） | BLOCKED |
| 并发消费一次成功 | 内存 CAS（既有测试）+ DB 级 **BLOCKED** | 部分 PASS / BLOCKED |
| JDBC SQL 含租户字段 | `JdbcAdapterSqlContractTest`（6 例）+ `lockSqlIsScopedToTenantRow` | PASS |
| 真实跨实例/回滚/SQL 执行 | **BLOCKED** | BLOCKED |

---

## 四、回归确认（默认 memory 下工作流不变）

| 检查 | 证据 |
|---|---|
| 申请 HTTP 工作流 | `ApplicationEndpointTest` 10 例 + `ApplicationApprovalWorkflowTest` 2 例全过 |
| 生成闭环 | `MaterialGenerationServiceTest` 28 例全过（含 D6 422、来源集合校验、补偿） |
| 审批闭环 | `ApprovalServiceTest` 17 + `ApprovalEndpointTest` 13 全过 |
| 响应头 `X-JobPilot-Approval-Persistence: in_memory` | `ApprovalEndpointTest` 断言（成功/401/42210/40910 均带头） |
| 响应体 `persistence=in_memory` / `reliable=false` | `ApprovalEndpointTest` jsonPath 断言 |
| 内存实现未被删除 | `ApplicationMaterialStore` / `InMemoryApprovalRepository` / `ApprovalAuditLog` 均在，且为默认装配 |

---

## 五、BLOCKED / NOT_RUN（完整）

| 项 | 状态 | 原因 |
|---|---|---|
| 47 个 JDBC 集成测试 | **BLOCKED** | 无 MySQL；禁止连接 |
| 1 个启动测试 `JobPilotApplicationTests` | **NOT_RUN** | 需完整启动 + DB |
| 真实 `FOR UPDATE` 阻塞 | **BLOCKED** | 需两连接 |
| 跨实例"仅一条 APPROVED" | **BLOCKED** | 同上 |
| 审计失败回滚 | **BLOCKED** | 需真实异常 |
| generated key / ENUM / JSON / 时区往返 | **BLOCKED** | 需真实插入 |
| Flyway 迁移执行 | **NOT_RUN** | 禁止 |
| 前端构建 | **NOT_RUN** | 未改前端 |

---

## 六、Git 与备份

```
分支：main        提交：无        已跟踪文件：0
git status --short：全部未跟踪
backups/：被 .gitignore 忽略
```

- 备份：`backups/E7-E-20261129T1705Z/`（4 主文件 + 1 测试 + `SHA256SUMS`）
- 遗漏：`ApplicationService.java` 修改前未备份（仅构造参数类型 + 一行 javadoc；前置哈希 `935253df` 已在 E.7-D1 报告登记）
- `ApprovalEndpointTest` 本轮未改，仅作参照备份（`d7036474` 前后一致）

---

## 七、结论

- 存储模式接线：**完成**（默认 memory，jdbc 可显式切换，失败显式）；
- 事务边界：**修复了"委托非 Bean 导致无事务"的真实缺陷**；静态契约有测试，真实行为 **BLOCKED**；
- 可靠性状态：`persistence=in_memory` / `reliable=false` **未改**（响应头 + 响应体均有断言锁定）；
- 全量：**985 = 937 通过 + 0 失败 + 0 error + 48 Skipped**；离线编译 EXIT=0；
- **未装配为默认**：jdbc 模式代码就位但默认关闭，未连库、未迁移、未启应用、未提交 Git。

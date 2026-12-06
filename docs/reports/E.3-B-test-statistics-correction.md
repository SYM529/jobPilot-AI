# E.3-B 测试统计更正（只读核对）

- 生成时间：2026-11-27
- 依据：`jobpilot/server/target/surefire-reports/TEST-*.xml`（46 个报告文件，实测解析）
- 性质：**只更正统计，不改业务代码、不改历史报告文件**

## 1. 全量测试总数（算术矛盾更正）

E.3-B 报告原文写的是「总数 508、通过 507、Skipped 33、既有 error 1」。这组数字自身不成立：
`508 − 33 − 1 = 474`，不是 507。**507 的算法是 `508 − 1`，把 33 个 Skipped 当成了通过。**

以 Surefire XML 逐文件求和（`tests / failures / errors / skipped` 四个属性）得到的真实结果：

| 口径 | 数值 |
|---|---|
| 测试总数 | **508** |
| 通过（passed） | **474** |
| 失败（failures） | **0** |
| 错误（errors） | **1** |
| 跳过（skipped） | **33** |

校验：474 + 0 + 1 + 33 = 508（闭合）。

### 那 1 个 error 的归属（保持原归因）

| 测试类 | 用例 | 结果 | 根因 |
|---|---|---|---|
| `com.jobpilot.JobPilotApplicationTests` | `contextLoads` | ERROR | 完整 Spring 上下文启动时 `DatabaseVersionGuard` 连库失败（`UnknownHostException: mysql`）。**属"无数据库"环境约束，不归因于 E.3-B 业务代码**，未禁用、未隐去 |

### 33 个 Skipped 的构成（逐类）

| 测试类 | Skipped | 性质 |
|---|---|---|
| `JdbcSessionRepositoryTest` | 5 | 真实 JDBC 集成（无 MySQL → BLOCKED） |
| `JdbcResumeRepositoryTest` | 10 | 真实 JDBC 集成（BLOCKED） |
| `JdbcUserProfileRepositoryTest` | 6 | 真实 JDBC 集成（BLOCKED） |
| `JdbcUserRepositoryTest` | 5 | 真实 JDBC 集成（BLOCKED） |
| `JdbcJobRepositoryTest` | 6 | 真实 JDBC 集成（BLOCKED，E.3-B 新增） |
| `AuthEndpointTest` | 1 | **NOT_RUN**：HTTP 层数据库故障注入无法用内存替身模拟（不以 Mock 冒充） |
| 合计 | **33** | 其中 32 = JDBC BLOCKED，1 = NOT_RUN |

## 2. E.3-B 新增测试数（36 vs 38）

报告写的分项相加是 38，总数写 36。逐类核对 Surefire XML 与源码注解：

| 测试类 | 实测用例数 | 结果 | 说明 |
|---|---|---|---|
| `JobDomainTest` | 7 | 7 PASS | 领域（状态/去重键/归一） |
| `JobServiceTest` | 11 | 11 PASS | 服务（创建/列表/详情/编辑/状态/隔离/失败） |
| `JobEndpointTest` | 9 | 9 PASS | HTTP（认证/校验/越权/更新/状态） |
| `JobMigrationStaticCheckTest` | 3 | 3 PASS | V7/V8 静态核验（无 DB 也能守约束） |
| `JdbcJobRepositoryTest` | 6 | **6 Skipped（BLOCKED）** | 真实 JDBC |
| `AuthUnconfiguredHttpTest`（E.3-B 新增 2 例） | 2 | 2 PASS | 认证未配置时 `/jobs` → 503 |
| **合计** | **38** | 32 PASS + 6 BLOCKED | — |

**结论：38 才是真实新增用例数；36 的口径是"只统计 `com.jobpilot.job` 包"（7+11+9+3+6=36），漏加了 `AuthUnconfiguredHttpTest` 里的 2 例 fail-closed 测试。**

原报告错在两处：
1. 分项表列了「未配置认证 2」，总计却用 36（只算 job 包）；
2. 全量"通过 507"把 33 个 Skipped 计为通过。

不存在重复统计；也不存在"少数了 2 个用例"的实现缺失——2 个用例真实存在且通过。

## 3. 更正后的 E.3-B 结论（可直接引用）

> 后端全量：508 例 = **474 通过 + 0 失败 + 33 跳过 + 1 既有 error**（`contextLoads`，无 MySQL 导致，非本阶段代码）。
> E.3-B 新增 38 例：**32 通过（含 6 例 V7/V8 静态核验）+ 6 例 JDBC 集成 BLOCKED**。

## 4. 未改动项

- 未修改任何 E.3-B 业务代码、测试代码或历史报告文件；
- 未修改 Surefire 输出；
- 本文件是**唯一**的统计更正记录，供后续报告引用。

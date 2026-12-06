# E.20-K：Claim Review JDBC 集成测试 — BLOCKED（测试种子与真库外键不兼容）

## 最终状态：**BLOCKED（测试未执行）**

`JdbcClaimReviewRepositoryTest` 的 5 个用例**全部依赖内存仓储生成的种子 id**，而 `claim_review_tasks` 的 5 条复合外键要求父行真实存在于真库——实测父行不存在，**5/5 必然外键违规 ERROR**。这是可静态判定的确定性失败，按任务书 §三"测试依赖未隔离的固定数据 → 先停止、报告风险、不自行修改测试代码"停止。

**测试类未执行**（NOT_RUN）；数据库零写入（`claim_review_tasks` / `claim_review_records` 均 0 行）。

---

## 一、阶段一：测试安全性只读检查

### 1.1 安全项全部通过

| 检查项 | 结果 |
|---|---|
| 连接 URL 来源 | `TestDatabases.dataSource()` → `TestDatabaseGuard` 3308 白名单 + 实例指纹校验（库名/`@@port`/`server_uuid`）——**不会连 3306/3307** |
| 是否可能触发 Flyway | 否（纯 JdbcTemplate，无 Spring 上下文、无 Flyway 调用） |
| 是否执行 DDL | 否（只 INSERT/SELECT，无建表改表） |
| 是否启动额外服务 | 否（无 `@SpringBootTest`，纯 JUnit + JdbcTemplate） |
| 清理逻辑 | **无 DELETE / TRUNCATE / DROP**（`@AfterAll` 为空实现，注释明示"清理属用户授权范围"） |
| 是否会删除既有数据 | 否——但**会留下测试数据**（只增不删的设计） |
| Maven 选择器 | `-Dtest=JdbcClaimReviewRepositoryTest` 精确指定，无宽泛选择器 |
| 5 个用例 | `insertAndFindById` / `insertDuplicatePendingRejected` / `submitTransactional` / `concurrentSubmitOnlyOneWins` / `listAndCounts` |

### 1.2 阻断证据：种子 id 与真库父行不匹配（静态可证）

测试种子构造（实测代码 L93-99）：`claimRows = new InMemoryClaimRepository()`、`applications = new InMemoryApplicationRepository()`、`jobs = new InMemoryJobRepository()`、`materials = new ApplicationMaterialStore(CLOCK)`——**全部内存实现，id 从 1 递增**。

`seedTask()` 流程：内存造 fact（`fam-jdbc-ins`/`clm-jdbc-ins`）+ 申请（内存 id 1）+ 材料版本（内存 id 1）+ 引用 → 然后 `repository.insert(...)` 落库到真库 `claim_review_tasks`。

落库瞬间的复合外键检查（V19 实测已生效）：

```
fk_review_user_app          (901, 1) → applications(901, 1)
fk_review_user_app_version  (901, 1, 1) → application_versions(901, 1, 1)
fk_review_user_claim        (901, 'clm-jdbc-ins') → claims(901, 'clm-jdbc-ins')
fk_review_user_claim_family (901, 'clm-jdbc-ins', 'fam-jdbc-ins') → claims(901, 'clm-jdbc-ins', 'fam-jdbc-ins')
```

**真库实测（只读 SQL）**：

| 查询 | 结果 |
|---|---|
| `users WHERE id=901` | 存在（`fixture-approval-901@example.test`，E.19-B2 遗留） |
| `applications WHERE id IN (1,11,21)` | **全部不存在**（全表仅 2 行，id 非 1） |
| `application_versions WHERE id IN (1,2,3)` | **全部不存在**（全表 52 行，id 非 1/2/3） |
| `claims WHERE user_id=901` | **0 行**（全表 4 行，均非 901） |

→ 每条 `insert` 必然在 `fk_review_user_app` 处抛 `DataIntegrityViolationException` → 5 个用例全部 ERROR。

## 二、阶段二：目标数据库只读核验（全部通过）

| 项 | 实测 |
|---|---|
| 容器 | `jobpilot-mysql-test` healthy，RestartCount=0 |
| 端口 | 3308 → 容器 3306（既有配置，E.20-J 已验证） |
| UUID | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（与 E.20-J 一致） |
| Flyway | **19/19 成功，max_v=19** |
| 两张复核表 | 均存在且**当前 0 行**（迁移后无任何写入） |

**阶段二通过，但阶段一的阻断使测试无法进入执行。**

## 三、为什么没有擅自修改测试代码

任务书 §三明确："如果测试依赖未隔离的固定数据，先停止，报告风险，不自行修改测试代码。"修改测试种子属于改变测试的数据库契约（从"内存种子"改为"真库种子"），涉及：
- 需要向真库写入 `users`/`applications`/`application_versions`/`claims` 父行（新数据）
- 需要选择清理策略（定向删除自己创建的行 —— 需授权；不清理 —— 会累积）
- 可能波及既有 4 个 user 的 claims / 2 个申请的命名空间

这些都需要你裁决，不在本阶段授权内。

## 四、修复方案（供裁决，均未实施）

| 方案 | 做法 | 副作用 | 需要授权 |
|---|---|---|---|
| **A（推荐）** | 测试种子改用**真实 JDBC 父仓储**（`JdbcClaimRepository`/`JdbcApplicationRepository`/`JdbcApplicationVersionRepository` 等）创建独立命名空间的父行（如 user 902 + family 前缀 `fam-e20k-*`）；`@AfterAll` 按精确 id **定向删除自己创建的行**（不是全表） | 向真库新增少量父行；清理只触及本测试创建的行 | ①修改测试代码；②允许测试写入父行；③允许定向删除本测试数据 |
| B | 测试内用 SQL 种父行（`INSERT ... users/applications/...`）+ 定向清理 | 同 A，但绕过仓储校验 | 同 A |
| C | 放弃真库覆盖（`JdbcClaimReviewRepositoryTest` 标记 NOT_RUN，改由静态契约 + memory 等价测试充当证据） | 零副作用 | 接受真库行为无实测证据 |

**注意**：方案 A/B 下 5 个用例的断言本身无需改动（它们测的是仓储行为），只需把**种子来源**从内存换成真库——这是修复测试基础设施，不是放宽断言。

## 五、状态汇总

| 类别 | 项 |
|---|---|
| PASS | 阶段一安全检查（连接来源/无 DDL/无 Flyway/无清理/精确选择器）、阶段二数据库身份与版本核验 |
| FAIL / ERROR | 无（未执行测试） |
| BLOCKED | `JdbcClaimReviewRepositoryTest` 5 例——种子与真库外键结构不兼容（静态可证） |
| NOT_RUN | 全部 5 个用例 |
| SKIPPED | 无 |

## 六、副作用

**零**：测试未执行，数据库 `claim_review_tasks` / `claim_review_records` 仍为 0 行；无任何 DDL/DML；容器未重启；仓库零修改；0 commits。

## 七、结论

E.20-K 停在这里。这不是"跑一遍看看会不会失败"——父行缺失是只读 SQL 实测 + 外键定义推导出的确定性结论，跑一遍只会得到 5 个 ERROR 并浪费一次真库写入窗口。

**请裁决**：是否授权按方案 A 修复测试种子（含允许测试向真库写入并定向清理自己创建的数据），然后重跑 E.20-K。

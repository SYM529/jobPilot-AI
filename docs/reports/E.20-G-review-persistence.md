# E.20-G：复核工作流持久化实现

## 最终状态：PASS（授权范围内）/ BLOCKED（真实数据库验证）

V19 迁移文件、JDBC 仓储、DTO、装配全部完成；**静态检查 3/3、SQL 契约 4/4、review 服务 24/24、全量 1198 例 0 FAIL / 0 ERROR / 2 按设计 SKIP**；未执行任何 SQL、未连 MySQL、未操作 Docker、0 commits。

---

## 一、新增文件（5 个）

| 文件 | SHA-256（前 16） | 说明 |
|---|---|---|
| `db/migration/V19__create_claim_reviews.sql` | `4cfd635f…bc53` | 两表 DDL，按 E.20-F-R2 定稿（无 trigger 列、records 带 revision、生成列+待复核唯一）；头部注释含每条 FK/索引→父键映射；**仅静态交付未执行** |
| `review/repository/ClaimReviewJdbcRepository.java` | `eff8db9d…81be` | 端口的 JDBC 实现（312 行） |
| `test/…/V19ClaimReviewMigrationStaticCheckTest.java` | `09a85b75…cd69` | DDL 静态核验（3 例） |
| `test/…/JdbcClaimReviewRepositorySqlContractTest.java` | `53c5c511…3bbf` | SQL 契约（4 例） |
| `test/…/JdbcClaimReviewRepositoryTest.java` | `cc94a07a…f03a6` | 真库集成测试（5 例，**NOT_RUN/BLOCKED**） |

## 二、修改文件（3 个）

| 文件 | BEFORE → AFTER | diff | 说明 |
|---|---|---|---|
| `ClaimReviewController.java` | `6e69b473…15af` → `af9a8b66…c937` | +10 −4 | `RecordView` 增加 `revision`（服务端真实值，客户端不可指定） |
| `ReviewConfiguration.java` | `44f9edcd……` → `ed4bc55e…9e21` | +23 −11 | jdbc 模式装配 JDBC 仓储；service 两种模式共用（仓储由模式决定） |
| `E7CMigrationStaticCheckTest.java` | `0bcd86d8…3510` → `7edf4fc4…b8dd` | 上界 18→19 | 迁移连续性守卫随 V19 演进（守卫意图不变：连续、无缺号、无重复） |

备份：`backups/E20-G-20261204T065004Z/`（2/2 MATCH）+ `backups/E20-G-guard-20261204T065928Z/`（守卫测试 1/1 MATCH）。全部文件 LF / 无 BOM，与修改前一致。

## 三、V19 迁移静态审查结果

- 表结构、生成列（`active_family = IF(status='pending', claim_family_id, NULL) STORED`）、`uk_review_active` 待复核唯一、`uk_record_task_revision (task_id, revision)` 并发兜底、5 条任务复合外键 + 2 条记录外键、2 个 CHECK——全部断言锁定（`V19ClaimReviewMigrationStaticCheckTest` 3 例 PASS）。
- **已裁决约束落盘确认**：`trigger_claim` 不存在（D-1 ✓）；records 带 revision 且 `>=1`（D-2 ✓）；两表创建顺序 tasks → records（外键依赖）。
- **迁移总数 19，V1–V18 哈希未变**（抽查 V13/V17/V18 一致）；守卫测试已更新到 V1–V19。
- **未执行**：本阶段零数据库操作授权；执行需另行授权（备份 → Flyway → 核验）。

## 四、JDBC Repository 实现要点

### 4.1 事务与并发（任务书 §三.C 七项逐条落地）

| 要求 | 实现 |
|---|---|
| 事务内按 user_id+task_id 定位任务 | submit 的条件更新 `WHERE id=? AND user_id=? AND revision=?` |
| revision 条件更新 | 同上；受影响 0 行 = 并发冲突 → `Optional.empty()`（服务层重读重试 ≤3 → 40906） |
| 仅旧 revision 匹配才更新 | 同上 |
| 插入 revision=旧+1 的记录 | record.revision 由服务层推导；仓储再校验 `== expectedRevision+1`（编程错误即拒绝） |
| 两步同事务 | `submit` 标注 `@Transactional(rollbackFor = Exception.class)`——本类是 `ReviewConfiguration` 的 **@Bean 顶层对象**，事务代理生效（与 `JdbcApplicationMaterialRepository` javadoc 所述"内部 new 委托不被代理"不冲突，本类非委托）；任一语句失败整体回滚 |
| 失败回滚全部写入 | 同上；`uk_record_task_revision` 是并发二道兜底 |
| 并发冲突 40906 / 重试 ≤3 | 服务层既有逻辑未动 |
| duplicate key 精确映射 | `DuplicateKeyException` **仅当消息含 `uk_review_active`** → 40912；其他唯一键冲突原样抛出（不伪装成重复任务） |

### 4.2 租户隔离

每条 SQL 均带 `user_id` 条件（`JdbcClaimReviewRepositorySqlContractTest` 逐条断言）；`clear()` 抛 `UnsupportedOperationException`（JDBC 不得提供清空能力）；userId 全部来自服务端认证上下文，客户端无此参数。

### 4.3 装配（fail-closed 保持）

- `persistence=memory`（默认）：内存实现，行为与 E.20-F-S 完全一致（24/24 兼容）。
- `persistence=jdbc`：装配 JDBC 仓储；**缺 JdbcTemplate（缺 DataSource）→ Bean 依赖不满足 → 启动失败**；迁移未执行 → 首次 SQL 报错——两条路都不退回 memory。

## 五、DTO 变化

`RecordView`：`(recordId, revision, status, note, reviewedBy, createdAt)`——`revision` 只回显服务端真实值。API 路径、认证语义、错误码均未变；无 Idempotency-Key（方案 A）。

## 六、测试结果（报告目录归档隔离，全部本轮新鲜生成）

| 层 | 命令 | 退出码 | 结果 |
|---|---|---|---|
| V19 静态检查 | 定向 `test` | 0 | **3/3** |
| SQL 契约 | 同上 | 0 | **4/4**（含 submit revision 不匹配拒绝、唯一键判别常量与 DDL 一致） |
| review 服务（memory） | 同上 | 0 | **24/24**（未受装配改动影响） |
| 装配回归 | PersistenceModeWiringTest | 0 | **6/6** |
| 全量（排除 JDBC 集成类，102 类） | `mvnw test` | 0，40s | **1198 tests / 1196 PASS / 0 FAIL / 0 ERROR / 2 SKIP** |
| SKIP 明细 | — | — | 与前轮相同 2 项（contextLoads 门控、故障注入 NOT_RUN），均按设计 |
| 全量 test-compile | — | 0 | 113 个测试类（110+3 新增） |

### 真实 MySQL 集成测试：NOT_RUN / BLOCKED

`JdbcClaimReviewRepositoryTest`（5 例：insert+判重映射、submit 同事务与回滚、并发恰一胜、列表与族计数、租户隔离）已按既有 `Jdbc*RepositoryTest` 模式编写（probe + assumeTrue）。**因 V19 未执行且本阶段不授权连接 MySQL，全部 NOT_RUN**；该类被全量排除模式覆盖，未混入本轮统计。

### 过程记录：一次预期中的守卫红灯

首次全量 1 FAIL——`E7CMigrationStaticCheckTest` 断言迁移版本连续 1..18，V19 加入后实测 1..19。这是守卫测试**按设计拦截**迁移变更（不是 DDL 缺陷）；按其守卫意图（连续、无缺号、无重复）更新上界至 19（先备份、diff 已提供）。

## 七、真实数据库验证状态（BLOCKED 清单）

| 待验证项 | 说明 |
|---|---|
| V19 执行（备份 → Flyway migrate → 结构核验） | 需单独授权 |
| `JdbcClaimReviewRepositoryTest` 5 例实跑 | 依赖 V19 执行 + 授权连 3308 |
| `uk_review_active` 真实冲突映射、条件更新行锁行为、ENUM 往返 | 真库行为，静态证据不等价 |
| `persistence=jdbc` 启动冒烟 | 需真实库 |

## 八、合规声明

未连接 MySQL；未执行 SQL/Flyway；未启停 Docker；未修改 V1–V18（哈希抽查一致）、ADR、`.env.test`；`persistence=memory` 未动；未实现前端；无幂等键；API 路径与错误码语义未变；Git 0 commits（未跟踪 624→631：1 迁移 + 1 实现 + 3 测试 + 2 报告）。

## 九、下一步（均需单独授权）

1. 授权执行 V19（备份 → Flyway → 核验）
2. 授权连 3308 跑 `JdbcClaimReviewRepositoryTest`（NOT_RUN → 实测）
3. `persistence=jdbc` 启动冒烟
4. 前端复核页面（任务书 §五：后端验收后进行）

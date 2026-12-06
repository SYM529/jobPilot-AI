# E.20-K-R1：真实 JDBC 测试种子修复与五例重跑

## 最终状态：**PASS**

`JdbcClaimReviewRepositoryTest` **5/5 PASS**（exit 0），全部在真实 MySQL（3308 / jobpilot_test / V19）上执行；**定向清理零残留**，数据完全回到测试前基线；实例 UUID、Flyway 19/19、两复核表结构均未变。仅修改 1 个测试文件，生产代码零改动。

---

## 一、改造设计（方案 A 落地）

| 项 | 实现 |
|---|---|
| 父记录创建 | 真实 JDBC 父仓储：`JdbcUserRepository` / `JdbcJobRepository` / `JdbcApplicationRepository` / `JdbcApplicationVersionRepository` / `JdbcClaimRepository`——**所有 id 由数据库生成**，逐条登记进本轮创建清单；零内存 id 冒充 |
| 独立命名空间 | `RUN_ID = yyyyMMddHHmmss(UTC)`；邮箱 `e20k-<RUN_ID>-<method>@example.test`；family/claim `fam-e20k-<RUN_ID>-<method>-<suffix>` / `clm-e20k-…`；dedupeKey `dk-e20k-…` |
| 隔离粒度 | **每个测试方法独立测试用户**（`@BeforeEach` 创建）——方法间零共享，`listAndCounts` 的 `countByUserId(REVIEWED)==1` 等原有断言在无跨方法污染下原样成立（**断言强度未降**） |
| 父子链 | user → job → application → application_version → claim → review_task，全部真实落库，外键字段全部来自真实父记录 |
| 并发测试 | 保持 6 线程同旧 revision 并发提交（真实数据库行为，未改串行模拟） |

## 二、定向清理（`@AfterEach`）

- 逆序：`claim_review_records`（按 task_id+user_id）→ `claim_review_tasks`（id+user_id）→ `claims`（user_id+claim_id）→ `application_versions`（id+user_id+application_id）→ `applications` → `jobs` → `users`
- 每条删除核对 `user_id` 并记录受影响行数；预期不符即断言失败并列出残留（**不扩大删除范围**）
- 无全表 DELETE / TRUNCATE / DROP；不触碰 E.19-B2 fixture（user 901 等）

## 三、执行结果

**命令**：`mvnw -Dtest=JdbcClaimReviewRepositoryTest -DfailIfNoTests=false test`（精确选择器；DB_PORT=3308 + UUID 指纹注入）
**退出码**：**0**，26s（Surefire 4.223s）

| 用例 | 结果 | 耗时 |
|---|---|---|
| `insertAndFindById` | **PASS** | 0.537s |
| `insertDuplicatePendingRejected`（真实 `uk_review_active` → 40912） | **PASS** | 0.445s |
| `submitTransactional`（条件更新+记录同事务、过期回滚） | **PASS** | 0.983s |
| `concurrentSubmitOnlyOneWins`（6 线程恰一胜） | **PASS** | 0.580s |
| `listAndCounts`（分页/过滤/跨用户不可见/findOpen） | **PASS** | 1.056s |

**统计：tests=5 / PASS=5 / FAIL=0 / ERROR=0 / SKIPPED=0。**

### 一次真实的测试数据构造错误（已修正）

首轮 4 PASS + 1 ERROR：`submitTransactional` 的"过期提交"用例构造了 `expectedRevision=0` + `record.revision=2`——违反仓储契约（`record.revision` 必须 = `expected+1`，E.20-F-R2 §二），触发 `IllegalArgumentException`。**这是测试数据构造错误，不是生产缺陷**（服务层永远传同源组合）；修正为 `revision=1` 后通过。首轮的清理已验证有效（ERROR 用例同样清理干净）。

## 四、事后核验（全 PASS）

| 项 | 测试前 | 测试后 | 判定 |
|---|---|---|---|
| e20k 测试用户 | 0 | **0** | 零残留 ✓ |
| users / jobs / applications / versions / claims | 198 / 44 / 2 / 52 / 4 | **198 / 44 / 2 / 52 / 4** | 完全复原 ✓ |
| claim_review_tasks / records | 0 / 0 | **0 / 0** | 零残留 ✓ |
| 实例 UUID | `48ec1b92-…` | **未变** | ✓ |
| Flyway | 19/19，v19 | **19/19，v19** | ✓ |
| 两复核表存在 | ✓ | ✓ | ✓ |
| 容器 | healthy | healthy，RestartCount=0 | ✓ |

## 五、文件变更

| 文件 | BEFORE → AFTER | diff |
|---|---|---|
| `JdbcClaimReviewRepositoryTest.java` | `cc94a07a…f03a6` → `01da8dc5…80b5` | +215 −121（种子/清理重写；5 个用例断言未动，仅过期用例的 record.revision 由 2→1 修正契约违反） |

- 备份：`backups/E20-K-R1-20261204T081753Z/`（1/1 MATCH）
- 行尾/BOM：LF、无 BOM，与修改前一致
- **生产代码零改动**；V1–V19 未动；ADR 未动；`mode: memory` 未变；0 commits

## 六、状态汇总

| 类别 | 项 |
|---|---|
| PASS | 5 个用例实跑全过；定向清理；事后 9 项核验 |
| FAIL / ERROR | 无（首轮 1 ERROR 为测试数据构造错误，已修正并说明） |
| BLOCKED | 无 |
| NOT_RUN | 其他 JDBC 集成测试、`persistence=jdbc` 冒烟、前端真库端到端（授权边界外） |

## 七、遗留风险（如实登记）

1. **内存 vs JDBC 在"过期 + 违反契约组合"上的行为差异**：内存实现先查 revision（返回 empty），JDBC 实现先校验 `record.revision`（抛 IAE）。生产服务层永不产生该组合（`record.revision` 与 `expectedRevision` 同源），故不影响业务；已在报告登记，未修改生产代码。
2. 测试产生的 `RUN_ID` 命名空间复用可能（同秒重跑）——邮箱唯一约束会使其失败于 `@BeforeEach`，届时重跑新 run-id 即可；不污染数据。
3. `application_versions` 清理使用"遍历已登记 applicationId 匹配"的写法（因接口无 version→application 反查记录），已通过"删除后复查 COUNT=0"兜底。

**E.20-K-R1 完成并停止。未进入 `persistence=jdbc` 冒烟或前端真库端到端。**

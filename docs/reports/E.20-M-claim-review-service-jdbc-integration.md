# E.20-M：Claim Review **Service 层**真实数据库集成测试

## 最终状态：**PASS**

新增 1 个测试类（704 行、11 个用例），在真实 MySQL 8.4.13（3308 / `jobpilot_test` / V19）+
`persistence=jdbc` + **真实 Spring 事务代理**下运行：**11/11 PASS，exit 0**，两轮复跑结果一致。
每轮写入约 98 INSERT / 18 UPDATE / 100 DELETE，**恰好 1 次事务回滚**（M-3 的唯一失败事务），
测试后 `claim_review_tasks/records` 归零、核心表逐项回到基线、`flyway_schema_history` 的 `installed_on` 未变。
**生产代码零改动**，仓库仅新增本测试文件与本报告。

---

## 一、第一阶段：只读检查结论

### 1.1 Service 调用链（读自代码，不靠方法名推测）

| 方法 | 调用链 | 写入 |
|---|---|---|
| `create` | `claims.claimTrace(userId,[claimId])` → 校验族归属 → `applications.findByIdAndUserId` → `materials.findVersion` → `materials.findRefs` 校验"该版本确实引用了该事实" → `reviews.insert` | 1 条 `claim_review_tasks` |
| `detail` | `reviews.findByIdAndUserId` → `claims.currentOfFamily`（权威口径，排除软删） → `reviews.findRecords` | 无 |
| `submit` | `reviews.findByIdAndUserId` → `current.withSubmission()`（revision+1） → `reviews.submit(updated, expected, record)` →（成功后）`reviews.findRecords` + `claims.currentOfFamily` | 1 UPDATE + 1 INSERT（同一事务） |
| `list` / `countsForFamily` | 纯查询，带 `userId` | 无 |

### 1.2 事务边界（关键结论）

- **`ClaimReviewService` 本身没有 `@Transactional`**（是 `ReviewConfiguration` 里的普通 `@Bean`）。它不做事务编排，真正的原子边界在**仓储**：
- `ClaimReviewJdbcRepository.submit` 标了 `@Transactional(rollbackFor = Exception.class)`，且该类是**顶层 Spring Bean**（生产由 `ReviewConfiguration` 声明），因此**方法级注解会被代理生效**——这是本阶段与 K-R1 的分水岭：K-R1 手工 `new` 的对象**没有代理**，那里的"回滚"其实无从谈起；
- `submit` 的两条语句（条件 UPDATE → INSERT）在**同一物理事务**；`affected != 1` 时**提前 return empty**（不进入 INSERT），所以"能观察到 INSERT 失败"等价于"UPDATE 已影响 1 行"；
- 全模块**无 `REQUIRES_NEW`**、无嵌套事务、无第二数据源；`ClaimReviewJdbcRepository` 的其余方法（`insert`/`find*`/`updateIfRevision`）无注解，按自动提交运行；
- 并发唯一性有两道：条件更新 `WHERE id=? AND user_id=? AND revision=?`（乐观锁）+ `uk_record_task_revision(task_id, revision)`（库级兜底）；`insert` 的待复核唯一由生成列索引 `uk_review_active(user_id, active_family, application_version_id)` 兜底，且**只有**消息含 `uk_review_active` 时才映射 40912；
- 用户隔离在**每一层都实施**：领域记录带 `userId`、仓储每个方法都以 `userId` 为参数、SQL 每条都带 `user_id`、Service 统一用 `40412/40409/40407` 表达"不存在或不属于你"。

### 1.3 已有测试覆盖（因此本阶段不重复）

| 层次 | 现有测试 | 覆盖内容 |
|---|---|---|
| Service（内存替身） | `ClaimReviewServiceTest`（21 例） | 创建校验/判重/跨用户/提交追加/并发/硬边界——**但仓储是内存实现，事务与唯一键都是假的** |
| Repository（真库） | `JdbcClaimReviewRepositoryTest`（5 例，E.20-K-R1） | SQL 落库、`uk_review_active` → 40912、条件更新 + 记录插入同事务、6 线程恰一胜、分页计数 |
| 静态契约 | `JdbcClaimReviewRepositorySqlContractTest`、`V19ClaimReviewMigrationStaticCheckTest` | SQL 必带 `user_id`、V19 结构 |

**Repository 已覆盖、Service 尚未覆盖的行为**：① Spring 上下文里的**真实装配**（`@ConditionalOnProperty=jdbc` → 只装配 JDBC 实现）；② **事务代理是否真的生效**（回滚）；③ Service 把多个仓储的**校验串联**后的真实错误码；④ Service 推导的 `revision`/`materialVersionNo`/`claimVersionNo` 与**数据库列值**是否一致；⑤ 生成列释放唯一名额后"终态可再发起新一轮"在真库的行为。

### 1.4 本阶段新增清单（落地映射见 §四）

M-1 正常流程 · M-2 拒绝路径（6 条） · M-3 事务回滚 · M-4 并发 revision 契约 · M-5 多租户隔离 · M-6 终态与再次发起。

### 1.5 预期数据写入范围与清理顺序

写入仅 7 张表：`users` → `jobs` → `applications` → `application_versions` → `claims` → `generation_claim_refs` → `claim_review_tasks/records`。
清理严格逆序：`records → tasks → generation_claim_refs → application_versions → applications → jobs → claims → users`，每条限定本轮主键 + `user_id`，最后核对 RUN_ID 残留为 0。

**第一阶段未发现需要修改生产代码的冲突。**

---

## 二、第二阶段：测试安全门

| 检查 | 实测 |
|---|---|
| 容器 `jobpilot-mysql-test` | `healthy`，`restart=no`，`StartedAt=2026-12-04T08:05:48Z`，`RestartCount=0` |
| 端口映射 | `3306/tcp -> 3308`（宿主 3308 唯一） |
| `DATABASE()` | `jobpilot_test` |
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` |
| `@@hostname` / `@@port` | `865b102e5916` / `3306` |
| `VERSION()` / 时区 | `8.4.13` / `+00:00` |
| Flyway | 19 条、`success=1`×19、`MAX(installed_rank)=19` |
| 两张复核表 | `claim_review_tasks`、`claim_review_records` 存在 |
| 测试前两表行数 | **0 / 0** |

**Flyway 防护**：测试类通过 `@SpringBootTest(properties = "spring.flyway.enabled=false")` 关闭自动配置，
并在**每个测试方法开始前**断言 `context.getBeanNamesForType(Flyway.class)` 为空——不是"版本刚好是 V19"，
而是**Flyway Bean 根本不存在**。

**JDBC 地址防护（双重）**：
1. `TestDatabases` 编译期常量锁库名 `jobpilot_test`、端口白名单只允许 **3308**（3306/3307 直接抛 `TEST_DB_PORT_NOT_ALLOWED`）；
2. 本测试 `@BeforeEach` 用一条 SQL **回查实际连接**：`DATABASE()='jobpilot_test'`、`@@server_uuid` 等于环境变量、`@@port=3306`，不符即失败，**早于任何写入**。

**测试前基线**：`users=198, jobs=44, applications=2, application_versions=52, generation_claim_refs=0,
claims=4, claim_evidence=2, approvals=1, action_logs=3, resumes=53, resume_versions=45, user_sessions=45`；`e20m-*` 用户 0。

---

## 三、第三阶段：测试设计要点

| 设计点 | 做法 |
|---|---|
| 装配 | `@SpringBootTest(webEnvironment=NONE, properties={app.persistence.mode=jdbc, spring.flyway.enabled=false})`——**生产装配原样**：`ReviewConfiguration` 只注册 JDBC 实现，内存实现不存在；上下文加载即执行 `DatabaseVersionGuard`（真实版本/时区门禁） |
| 事务 | 通过**被代理的 Bean** 调用，不手工 `new`；`@BeforeEach` 断言 `AopUtils.isAopProxy(reviews)=true`，并断言 `service` 不是代理（如实反映"Service 无事务注解"） |
| 父数据 | 全部真实 JDBC 仓储：`JdbcUserRepository/JdbcJobRepository/JdbcApplicationRepository/ApplicationMaterialRepository/JdbcClaimRepository`，**id 全部由数据库生成** |
| 命名空间 | `RUN_ID = yyyyMMddHHmmss(UTC)-<6位随机>`；`e20m-<RUN_ID>-<suffix>`、`fam-e20m-*`、`clm-e20m-*`、`dk-e20m-*`（均 < 64 字符、纯 ASCII） |
| 断言层次 | 每个用例都**既断言 Service 返回值，又用裸 SQL 读表**；M-4 额外断言"记录数 = 成功数 = 任务 revision = DISTINCT revision" |
| 同步 | 并发用 `CountDownLatch` 起跑闸门 + `Future.get(30s)`，**不使用 sleep** |

---

## 四、第四阶段：测试结果（逐项）

**运行命令**（凭据只经环境变量，不入 argv/日志）：

```
DB_HOST=127.0.0.1 DB_PORT=3308 DB_NAME=jobpilot_test DB_USER=root DB_PASSWORD=<secrets/.env.test>
TEST_DB_SERVER_UUID=48ec1b92-ef01-11f1-9a32-562d3f6e4e06 TEST_DB_HOSTNAME=865b102e5916
./mvnw -Dtest=ClaimReviewServiceJdbcIntegrationTest -DfailIfNoTests=false test
```

**结果：`Tests run: 11, Failures: 0, Errors: 0, Skipped: 0`，`MVN_EXIT=0`（两轮均为 0）。**

| 场景 | 测试方法 | 目标 | 数据库操作 | 关键断言 | 结果 | 耗时 |
|---|---|---|---|---|---|---|
| **M-1** | `m1_createSubmitAndReadBack` | 正常业务流程 | INSERT task → UPDATE task + INSERT record | 绑定关系（family/claim/app/version/两个 versionNo）与列值逐项一致；`pending→reviewed`、`revision 0→1`、note 去空白、`reviewed_by=userId`；历史恰 1 条且 `revision=1`；仓储读回与 Service 返回一致 | **PASS** | 0.363s |
| **M-2** | `m2_duplicateOpenRejectedByRealUniqueIndex` | 重复发起 | 2 次 INSERT（第 2 次撞 `uk_review_active`） | 40912；该用户名下任务**恰 1 行** | **PASS** | 1.350s |
| **M-2** | `m2_claimFamilyMismatchRejected` | 族不匹配 | 0 写 | 40001；任务数 0 | **PASS** | 0.271s |
| **M-2** | `m2_versionDoesNotCiteClaimRejected` | 影响关系不真实 | 0 写 | 40001；任务数 0 | **PASS** | 0.379s |
| **M-2** | `m2_submitPendingRejected` | 非法结论 | 0 写 | 40001；零记录、`revision=0`、`status=pending` | **PASS** | 0.290s |
| **M-2** | `m2_noteTooLongRejected` | 超长说明 | 0 写 | 40001；零记录、任务原状（不写半条） | **PASS** | 0.327s |
| **M-2/M-5** | `m2_crossUserSubmitAndDetailRejected` | 跨用户提交/查询 | 0 写（对方数据不变） | 40412 ×2；owner 的任务 `revision=0`、零记录、`reviewed_by IS NULL` | **PASS** | 0.352s |
| **M-3** | `m3_failedRecordInsertRollsBackTaskUpdate` | 事务回滚 | UPDATE（0→1）后 INSERT 撞 `uk_record_task_revision` | 抛 `DuplicateKeyException`；任务回到 `revision=0`/`pending`/`reviewed_by=NULL`/`note=NULL`；历史仍只有那条"模拟并发写者"，**无 "回滚测试" 记录** | **PASS** | 0.408s |
| **M-4** | `m4_concurrentSubmitKeepsRevisionConsistent` | 并发 revision 契约 | 6 线程并发 UPDATE+INSERT | 成功数 ≥1；失败**只可能是 40906**；`records == 成功数 == task.revision`；revision 严格为 `1..n`；DB 侧 `COUNT(*) = COUNT(DISTINCT revision)` | **PASS** | 0.371s |
| **M-5** | `m5_tenantIsolation` | 多租户隔离 | 2 用户各 1 任务 | A 读/改 B 的任务 → 40412；A 的列表只含自己的；A 用 B 的申请 → 40409；B 的任务 `revision=0`、零记录、计数不变 | **PASS** | 0.756s |
| **M-6** | `m6_resubmitAndNewRoundAfterTerminal` | 终态与再次发起 | UPDATE×2 + INSERT×2 + 新一轮 INSERT | 重复提交=追加（`1,2`），`needs_update` 后 `uk_review_active` 名额释放 → 允许新一轮（新 id、`revision=0`）；第一轮保持 `revision=2`；新一轮再重复 → 40912 | **PASS** | 0.496s |

**统计：tests=11 / PASS=11 / FAIL=0 / ERROR=0 / SKIPPED=0**（套件 8.588s，含上下文启动 2.6s）。

### 覆盖取舍（§五标注）

| 建议场景 | 结论 | 说明 |
|---|---|---|
| M-1 正常流程 | **IMPLEMENTED** | `m1_*` |
| M-2 校验/拒绝 | **IMPLEMENTED**（6 条） | 覆盖 40912/40001×3/40412/40409 |
| M-3 事务回滚 | **IMPLEMENTED** | 以真实 `uk_record_task_revision` 为可控失败点 |
| M-4 并发与 revision | **IMPLEMENTED** | 6 线程 + 闸门 |
| M-5 多租户 | **IMPLEMENTED** | 2 用户 |
| M-6 终态行为 | **IMPLEMENTED** | 追加语义 + 新一轮 |
| 40906 **重试耗尽**（连续 3 次都被推进） | **NOT_RUN** | 需确定性竞争或生产代码钩子；未固定断言（并发中 40906 是否发生取决于调度） |
| 任务**过期（TTL）** | **NOT_APPLICABLE** | 领域无过期概念：V19 无 `expires_at`、代码无定时清理；"过期"在本领域只有 revision 过期（已由 M-3/M-4 覆盖） |
| 仓储 SQL/唯一键/条件更新 | **ALREADY_COVERED** | E.20-K-R1 的 5 例，未重复 |

---

## 五、数据库安全证据

### 5.1 实例身份与迁移状态（测试前后一致）

`jobpilot_test` / `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` / `865b102e5916` / `8.4.13` / `+00:00` /
Flyway **19/19 成功**、`MAX(installed_rank)=19`、`MAX(installed_on)=2026-12-04 08:09:20`（两轮之后仍为此值）。

### 5.2 行数对比（测试前 → 两轮后）

| 表 | 前 | 后 |
|---|---|---|
| `claim_review_tasks` | 0 | **0** |
| `claim_review_records` | 0 | **0** |
| `users` | 198 | **198** |
| `jobs` | 44 | **44** |
| `applications` | 2 | **2** |
| `application_versions` | 52 | **52** |
| `generation_claim_refs` | 0 | **0** |
| `claims` | 4 | **4** |
| `claim_evidence` | 2 | **2** |
| `approvals` | 1 | **1** |
| `action_logs` | 3 | **3** |
| `resumes` / `resume_versions` / `user_sessions` | 53 / 45 / 45 | **53 / 45 / 45** |
| `e20m-*` 用户 | 0 | **0**（RUN_ID 残留 0 由 `@AfterEach` 二次核对） |

### 5.3 写活动规模（第二轮前后的全局计数器增量）

| 计数器 | 增量 | 说明 |
|---|---|---|
| `Com_insert` | **+98** | 用户/职位/申请/版本/引用/事实/任务/记录 |
| `Com_update` | **+18** | 任务条件更新（含并发重试） |
| `Com_delete` | **+100** | 定向清理（含每条记录的核对删除） |
| `Com_commit` | **+29** | 显式事务提交（`materials.save`、`reviews.submit` 等） |
| `Com_rollback` | **+1** | **与 M-3 的唯一失败事务精确吻合** |
| `Com_select` | +262 | 含断言查询与我的只读核验 |

> 口径说明：这些是服务端全局计数器，含失败/重试语句，仅作"写活动规模"证据，不作逐条分解；但 **`Com_rollback` 恰好 +1** 是 M-3 真实回滚的独立佐证（该窗口内没有第二个会抛异常的事务性写）。

### 5.4 连接端口

- 测试进程只导出 `DB_PORT=3308`；`TestDatabases` 对 3306/3307 **静态拒绝**；
- 每个测试方法开始前用 SQL 回查 `DATABASE()=jobpilot_test`、`@@server_uuid`=环境变量值、`@@port=3306`（容器内端口），**3306/3307 宿主库不可能被本次测试写入**；
- 日志 `Database guard passed: MySQL version=8.4.13, time_zone=+00:00` 两轮均出现。

---

## 六、测试分类

| 分类 | 数量 | 明细 |
|---|---|---|
| **PASS** | 11 | §四全部用例 |
| **FAIL** | 0 | — |
| **ERROR** | 0 | — |
| **BLOCKED** | 0 | — |
| **NOT_RUN** | 1 | 40906 重试耗尽路径（无确定性构造手段） |
| **SKIPPED** | 0 | 数据库可达，`@EnabledIf` 未触发跳过 |

首轮即通过，**未修改任何断言**；仅对初始稿修正了两处自身缺陷（未登记 M2c 的额外版本 → 会导致清理失败；`create()` 辅助方法自递归），修正后 `test-compile` 通过再运行。

---

## 七、A. 实现变更

| 文件 | 类型 | 修改前 SHA-256 | 修改后 SHA-256 |
|---|---|---|---|
| `server/src/test/java/com/jobpilot/review/service/ClaimReviewServiceJdbcIntegrationTest.java` | **新增**（704 行） | 不存在 | `4ee45b6d23b08c6d98e432fd23b54ec7f0856c0c1ca59de85b59471afc49fd4b` |

- **备份状态**：不适用（新增文件，未覆盖任何既有文件）；`server/src` 下 16:36 之后仅此 1 个文件被写入（其余 mtime 均 ≤ 16:20，属上一阶段）。
- **diff 摘要**：新增 1 个 `@SpringBootTest(NONE)` 集成测试类（11 用例 + 种子/清理/断言辅助），无 diff 到生产代码。
- **是否修改生产代码**：**否**（`main/` 下零改动；`application.yml` mtime 仍为 `2026-11-29 17:06`）。

---

## 八、E. 环境与 Git

| 项 | 状态 |
|---|---|
| Docker | 容器 `jobpilot-mysql-test` `healthy`，`RestartCount=0`，`StartedAt` 未变（未启停/未重启） |
| 环境变量 | 仅当前 shell 进程；运行后新 shell 中 `DB_PORT/DB_NAME/DB_PASSWORD` 均为空 |
| `.env.test` | 未修改（mtime `2026-12-03 18:23`） |
| 默认 `persistence=memory` | 未改（`application.yml` L38 原样） |
| ADR / V1–V19 | 未修改（ADR-003 mtime `2026-11-23`；V19 mtime `2026-12-04 14:50`，属 E.20-G） |
| Git | 0 commit，11 项未跟踪（与阶段开始一致）；无 commit / push |
| 前端端到端 / 其他业务流程 | 未执行（不在本阶段授权） |

---

## 九、问题与偏差记录

- **Q-1（需要你知晓的设计事实）**：`ClaimReviewService` **没有 `@Transactional`**，事务边界全在 `ClaimReviewJdbcRepository.submit`。所谓"Service 事务回滚"实际验证的是"Service 调用到被代理仓储后整笔回滚"，测试据此设计并在报告中标明，未替生产代码补注解（那属生产变更，需单独授权）。
- **Q-2（M-3 的失败点选择）**：为在**不修改生产代码**的前提下制造"UPDATE 成功、INSERT 失败"，测试预先插入一条 `revision=1` 的记录（模拟"并发写者已写历史"——正是 `uk_record_task_revision` 要兜底的那一幕）。该行属本轮测试数据，随任务清理一并删除，DB 无残留。
- **Q-3（未覆盖）**：40906"三次重试耗尽"无确定性构造手段（需线程调度运气或生产代码钩子），标 **NOT_RUN**，未计入 PASS。
- **Q-4（口径）**：`Com_*` 为全局计数器，增量只作规模证据；逐用例的数据库操作以测试代码与断言为准。

---

## 十、结论

| 验收点 | 结果 |
|---|---|
| 真实 Spring Bean + 真实事务管理器 + 真实 JDBC Repository + 真实 MySQL | **PASS**（`@SpringBootTest(NONE)`，`AopUtils.isAopProxy` 断言） |
| M-1 正常业务流程（双向核对） | **PASS** |
| M-2 拒绝路径与错误码 | **PASS**（6 条） |
| M-3 事务回滚 | **PASS**（1 次真实 rollback） |
| M-4 并发与 revision 契约 | **PASS** |
| M-5 多租户隔离 | **PASS** |
| M-6 终态与再次发起 | **PASS** |
| 零残留、基线复原、Flyway 未迁移、无 DDL | **PASS** |

**状态：PASS。** 已完成本阶段即停止，未进入前端真库端到端，未修改生产代码，未 commit / push。

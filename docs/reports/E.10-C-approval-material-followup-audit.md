# E.10-C 第二阶段补充审计：N-2 锁保护范围与 N-4 错误码语义

- 性质：**只读代码审计**（未修改任何生产代码、测试、配置、前端、迁移；未执行 SQL；未连接数据库；未启停 Docker；未运行 Flyway；未提交 Git）
- 审计对象：E.10-C 第二阶段实施结果（`docs/reports/E.10-C-approval-material-implementation.md`）
- 审计时间：2026-11-30 18:23–18:45（GMT+8）
- 本轮唯一新增文件：本报告
- **总体结论：PARTIAL**
  - N-1（批准非当前版本）：**PASS**
  - N-2（消费快照竞态）：**PARTIAL** —— 原快照缺陷已修，但"父行锁保护并发版本创建"这一命题**不成立**，关键保护退化为索引间隙锁，其覆盖范围**未被证明**（R-1/R-2 均未关闭）
  - N-3（编辑不自动 void）：**PASS**
  - N-4（错误码 42201）：**PARTIAL** —— 可工作、不冲突，但语义不精确，需裁决是否新增专用码
  - N-6（审查字段与界面）：**PASS（静态）** / 浏览器运行时 **NOT_RUN**
  - 冻结边界：**PASS**

---

## 1. 审计范围与只读声明

### 1.1 审计范围

| 项 | 内容 |
|---|---|
| 代码 | `server/src/main/java`、`server/src/test/java`、`web/src` |
| 迁移 | `server/src/main/resources/db/migration`（只读比对哈希） |
| 文档 | `docs/adr/`（只读核对 mtime）、第二阶段实施报告（只读引用） |
| 运行态 | Docker / MySQL / Flyway：**仅查询状态，未启动、未连接、未执行** |

### 1.2 只读证据（本轮）

| 检查 | 结果 |
|---|---|
| 本轮是否修改源码 | **否**：`find server/src web/src -newermt "2026-11-30 18:45"` 无输出；源码最近修改时间为 `2026-11-30 18:17`（`ApplicationDetailView.vue`），早于本轮审计开始时间 18:23 |
| Git 新增提交 | **无**：`git rev-list --count HEAD` → `fatal: ambiguous argument 'HEAD'`（分支 `main` 无任何提交）；`git status --short` 仍为 10 项未跟踪（`.env.example`、`ai/`、`docs/`、`server/`、`web/` 等） |
| SQL 执行 | **无**；未连接任何数据库 |
| Docker | `docker info` → `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine`；未启动 |
| Flyway | 未运行 |
| 迁移文件改动 | **无**（18 个文件哈希与基线一致，见 §9） |
| 备份目录 | 完整（18 个文件，见 §9.3） |

> 说明：仓库自始未提交，`git status` 无法表达 diff。因此"未修改"由 **mtime + SHA-256** 双重核验，而非 Git。

---

## 2. N-2 完整调用链（A1）

### 2.1 入口

| 层 | 文件 | 行号 |
|---|---|---|
| Controller | `approval/web/ApprovalController.java` | `@PostMapping("/api/v1/approvals/{approvalId}/consume")` **L111**；方法 `consume` **L112-121**；`userId` 来自 `currentUserProvider.requireCurrentUserId()` **L116** |
| Service | `approval/service/ApprovalService.java` | `consume(long, long, ConsumeCommand)` **L247-297**（`@Transactional(rollbackFor = Exception.class)` **L247**） |
| Repository（审批） | `approval/repository/JdbcApprovalRepository.java` | `lockApplicationForApproval` **L189-191**；`findByIdAndUserIdForUpdate` **L148-154**；`compareAndConsume` **L194-201** |
| Repository（版本） | `application/repository/JdbcApplicationVersionRepository.java` | `findCurrentForUpdate` **L193-198** |

### 2.2 逐步核对（对照 A1 的 7 项）

| # | 检查项 | 实际代码 | 结论 |
|---|---|---|---|
| **A1-1** | `require()` 是否仅用于取得 applicationId | L251 `Approval located = require(userId, approvalId);` → 唯一使用点是 L253 `located.applicationId()` | **是**（但注意：`require` 会读出整行、并抛出 40411；见 A1-2） |
| **A1-2** | 是否在首次一致性读**之前**锁定 application 父记录 | L251 先执行 `require()`（普通 `SELECT ... WHERE id=? AND user_id=?`，`JdbcApprovalRepository.FIND_BY_ID_SQL` **L61-62**）→ **这是事务内第一次一致性读，会建立 RR 快照**；L253 之后才 `lockApplicationForApproval` | **否** —— **字面要求未满足**。缓解：该读只取不可变的 `application_id`，其后所有**决策性**读取均为当前读（L255、L278）；状态判定不依赖这次快照的旧值（另有 CAS 兜底） |
| **A1-3** | 是否随后锁定 Approval | L255-256 `approvals.findByIdAndUserIdForUpdate(...)` → SQL `FIND_BY_ID_FOR_UPDATE_SQL` **L65** | **是**（当前读） |
| **A1-4** | 是否随后读取当前版本水位 | L278-279 `versions.findCurrentForUpdate(userId, approval.applicationId(), approval.contentType())` | **是**（当前读） |
| **A1-5** | 是否使用当前读而非旧快照 | L255（审批行 `FOR UPDATE`）、L278（版本 `FOR UPDATE`） | **是**（决策读全部当前读） |
| **A1-6** | 最终消费是否仍用条件 UPDATE | L287-288 `compareAndConsume(...)` → `CAS_CONSUME_SQL` **L84-88**：`UPDATE approvals SET status=?, consumed_at=? WHERE id=? AND user_id=? AND status=? AND consumed_at IS NULL AND (expires_at IS NULL OR expires_at > ?)` | **是**（未改成先读后写） |
| **A1-7** | 是否保留 userId / content_hash / expires_at / consumed_at / 状态校验 | 状态+consumedAt **L259-264**（`not_consumable:` 审计 + 40910）；expiresAt **L265-268**（42209）；versionId+contentHash **L270-275**（42208）；userId 由 L251/L255 与 CAS 的 `user_id=?` 三重约束 | **是**（全部保留） |

### 2.3 由此产生的审计发现 F-1 / F-3

- **F-3（文档级，非缺陷）**：A1-2 的字面要求是"锁必须在任何一致性读之前"。实现选择了"先读一次拿 applicationId，再锁"，与字面不一致。**理由成立**（`application_id` 不可变；决策读全为当前读），但必须在验收口径上说清楚，不能声称"完全按 A1-2 实施"。
- 若强行满足字面要求，就得以 `<approvalId → application_id>` 的反向顺序取锁（先锁 approvals 再锁 applications），会与 `approve` 的 applications → approvals 形成**锁顺序反转**，是更差的选择。当前取舍是对的。

---

## 3. 所有版本写入路径与父行锁矩阵（A2）

### 3.1 全仓搜索结果

| 搜索目标 | 命中 |
|---|---|
| `appendVersion(` 调用点（main） | `ApplicationService.java:149`（创建首版本）、`ApplicationService.java:233`（编辑）、`MaterialGenerationService.java:213`（生成）；实现：`ApplicationMaterialStore.java:76`（内存）、`JdbcApplicationMaterialRepository.java:64-68`（组合透传）、`JdbcApplicationVersionRepository.java:108+`（真正 INSERT） |
| `INSERT INTO application_versions`（main） | **仅 1 处**：`JdbcApplicationVersionRepository.java:69`（`INSERT_SQL` 常量，执行点 L136-146） |
| `removeVersion(` 调用点 | `MaterialGenerationService.java:226`（生成失败补偿）→ `JdbcApplicationMaterialRepository.java:95-97` → `JdbcApplicationVersionRepository.java:209-213`；内存 `ApplicationMaterialStore.java:198` |
| `ai/`（FastAPI） | **0 命中**：AI 服务不触碰 `application_versions` |
| `scripts/`、`nginx/` | **0 命中**：无 SQL 脚本直接写版本 |

**结论：生产代码只有 3 条"新增版本"路径 + 1 条"删除版本"路径，全部收敛到同一个端口方法 `ApplicationVersionRepository.appendVersion` / `removeVersion`。不存在绕过 Service 层的第二套写入实现。**

### 3.2 父行锁矩阵

| # | 写入路径 | 入口 | 实现类 | 是否先锁 application | 锁类型 | 是否存在绕过父行锁 |
|---|---|---|---|---|---|---|
| 1 | 创建申请（首个空草稿版本） | `ApplicationService.create` **L101-163**（`@Transactional` L101），插入点 **L149** | 内存 `ApplicationMaterialStore.appendVersion` **L76** / JDBC `JdbcApplicationVersionRepository.appendVersion` **L108** | **否** | 无（同一事务内刚 INSERT 的新 `applications` 行；该行对其他事务尚不可见，无需加锁） | 不适用（新申请不存在并发水位竞争者） |
| 2 | **手动编辑材料** | `ApplicationService.editContent` **L222-235**，插入点 **L233** | 同上 | **否** | **无**。该方法**没有 `@Transactional`**（`ApplicationService` 全文仅 L101 一个 `@Transactional`）；JDBC 下是单条 INSERT、自动提交 | **是** —— 完全绕过父行锁 |
| 3 | **重新生成材料** | `MaterialGenerationService.generate` **L147-232**（`@Transactional` L147），插入点 **L213** | 同上 | **否** | 无（事务内只有版本 INSERT 与引用 INSERT） | **是** —— 完全绕过父行锁 |
| 4 | 生成失败补偿（删除本次版本） | `MaterialGenerationService.generate` 异常分支 **L226** | `JdbcApplicationVersionRepository.removeVersion` **L209** | **否** | 无（先删 refs 再删版本，RESTRICT 外键顺序） | **是** |
| 5 | 内存实现 | `ApplicationMaterialStore.appendVersion` **L76** | — | **否** | `synchronized`（仅本 JVM；无数据库锁，也无跨实例语义） | 不适用（内存模式无 DB） |
| 6 | 直接 INSERT（测试夹具） | `ApprovalJdbcConcurrencyIntegrationTest`（`seed()`、`insertVersion3WithoutCommit`） | `JdbcTemplate` | 否 | 无 | 仅测试，非生产路径 |

### 3.3 关键判定

> **"application 父行锁保护并发版本创建"这一命题不成立。**

理由（三重证据）：

1. 全部 3 条生产写入路径（矩阵 #1/#2/#3）**都没有调用** `lockApplicationForApproval`，也没在 SQL 里 `SELECT ... FROM applications ... FOR UPDATE`（全仓 `LOCK_APPLICATION_SQL` 仅被 `JdbcApprovalRepository.lockApplicationForApproval` 使用，且只有 `approve` / `consume` 调用）。
2. `editContent` 甚至不在事务里（无 `@Transactional`），JDBC 下版本行**立即提交可见**，没有任何串行化。
3. 因此 `consume` 持有的父行锁，对"并发插入新版本"**没有任何阻塞作用**；它只串行化 `approve` ↔ `consume` ↔ `voidApproval`（这些都会取父锁）。

**那么 N-2 的修复现在靠什么成立？** 只剩 `findCurrentForUpdate` 的**索引间隙锁**（若它覆盖了新版本将要插入的位置）。这正是 R-2，见 §5/§6。

### 3.4 当前版本水位递增与 consume 的并发关系

- 递增逻辑：`NEXT_VERSION_NO_SQL`（`JdbcApplicationVersionRepository.java:73-75`）`SELECT COALESCE(MAX(version_no),0)+1 ...` 是**普通一致性读**（不是当前读），随后 INSERT；撞 `UQ(application_id, kind, version_no)` 时捕获 `DuplicateKeyException` 重试（最多 5 次，L120-151）。
- 该"读 MAX + 1"发生在**写路径自己的事务**内，与 `consume` 的 `FOR UPDATE` 唯一可能互相影响的地方就是索引锁，而不是父行锁。
- `editContent` 无事务时，`MAX+1` 与 `INSERT` 是两条自动提交语句，中间窗口理论上可被其他写者插入同号 → 靠 UQ 兜底；此既是既有行为（非本轮引入），也说明"无锁串行化"。

---

## 4. 两条 FOR UPDATE SQL 原文（A3）

### 4.1 `findCurrentForUpdate`（版本水位）

定义：`JdbcApplicationVersionRepository.java:85-97`

```java
public static final String FIND_CURRENT_SQL =
        "SELECT " + SELECT_COLUMNS + " FROM application_versions "
                + "WHERE user_id = ? AND application_id = ? AND kind = ? "
                + "ORDER BY version_no DESC LIMIT 1";

public static final String FIND_CURRENT_FOR_UPDATE_SQL = FIND_CURRENT_SQL + " FOR UPDATE";
```

展开（`SELECT_COLUMNS` = L64-66）：`id, user_id, application_id, version_no, kind, content_json, content_hash, cause, generator, created_at`

```sql
SELECT id, user_id, application_id, version_no, kind, content_json, content_hash,
       cause, generator, created_at
FROM application_versions
WHERE user_id = ? AND application_id = ? AND kind = ?
ORDER BY version_no DESC
LIMIT 1
FOR UPDATE
```

执行点：`findCurrentForUpdate` **L193-198**（`jdbc.query(FIND_CURRENT_FOR_UPDATE_SQL, ...)`）。

语法核对：MySQL 8 要求锁定子句位于语句末尾（`... LIMIT n FOR UPDATE`），此处合法。

### 4.2 `findByIdAndUserIdForUpdate`（审批行）

定义：`JdbcApprovalRepository.java:61-65`

```java
public static final String FIND_BY_ID_SQL =
        "SELECT " + SELECT_COLUMNS + " FROM approvals WHERE id = ? AND user_id = ?";

public static final String FIND_BY_ID_FOR_UPDATE_SQL = FIND_BY_ID_SQL + " FOR UPDATE";
```

展开（`SELECT_COLUMNS` = L51-55）：

```sql
SELECT id, user_id, application_id, application_version_id, content_type, content_hash,
       version_no, status, approved_at, approved_by, consumed_at, expires_at, created_at
FROM approvals
WHERE id = ? AND user_id = ?
FOR UPDATE
```

执行点：`findByIdAndUserIdForUpdate` **L148-154**。

### 4.3 父行锁 SQL（对照用）

`JdbcApprovalRepository.java:90-91`：

```sql
SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE
```

调用点：`lockApplicationForApproval` **L189-191**（`jdbc.query(LOCK_APPLICATION_SQL, rs -> { }, ...)`）。内存实现为 **no-op**（`InMemoryApprovalRepository.java:136-138`，注释 `// no-op by design`）。

---

## 5. 索引静态分析（A3）

### 5.1 相关索引（V16 / V18，未改动）

| 表 | 索引 | 字段顺序 | 来源 |
|---|---|---|---|
| `application_versions` | `uk_appver_app_kind_no` | **(application_id, kind, version_no)** | `V16__create_application_versions.sql` L45 |
| `application_versions` | `uk_appver_user_app_row` | (user_id, application_id, id) | V16 L43 |
| `application_versions` | `uk_appver_user_row` | (user_id, id) | V16 L44 |
| `application_versions` | `idx_app` | (application_id) | V16 L46 |
| `approvals` | `PRIMARY` | (id) | V18 L48 |
| `approvals` | `uk_approvals_app_type_no` | (application_id, content_type, version_no) | V18 L49 |
| `approvals` | `idx_user_status` | (user_id, status) | V18 L50 |

### 5.2 `FIND_CURRENT_FOR_UPDATE_SQL` 与索引匹配度（静态）

| 维度 | 分析 |
|---|---|
| WHERE 前缀匹配 | `application_id`、`kind` 是 `uk_appver_app_kind_no` 的**前两列**（等值）→ 可形成"该 (app, kind) 的全部版本"索引区间 |
| ORDER BY 匹配 | `version_no` 正是该索引第三列 → 在区间内按索引顺序即可满足 `DESC`，**无需 filesort** |
| LIMIT | `LIMIT 1` + 逆序扫描 → 只取区间内最大的 `version_no` 一条 |
| 多余谓词 | `user_id` 不在该索引中 → 作为回表后的残余过滤（本查询需回表取全列，代价不可避免） |
| 可能的替代计划 | 若优化器改用 `uk_appver_user_app_row (user_id, application_id, id)`：`kind` 需过滤、`ORDER BY version_no` 需排序 → 有 `LIMIT 1` 时通常不划算；但**未 EXPLAIN，无法断言** |
| **结论** | **索引层面匹配良好**；但"选哪个索引"与"锁多少间隙"**未实测**（禁止 EXPLAIN / 禁连库） |

### 5.3 锁定范围：关键风险（静态推断，**非实测**）

- 该查询只固定 `(application_id, kind)`，未对 `version_no` 加范围条件，因此 InnoDB 的锁定范围是"该 (app, kind) 前缀区间 + 边界间隙"。
- **风险点**：`ORDER BY version_no DESC LIMIT 1` 允许优化器做**逆序扫描并在第 1 条即停止**。当它停在"当前最大 version_no"那条记录上时，被加的通常是**该记录与其前一条之间的间隙**；而**新版本（version_no = max+1）将插入的"最大记录之后、 supremum 之前"的间隙**是否被锁，取决于执行计划与 InnoDB 具体加锁行为。
- 若后者**未被锁**，则矩阵 #2/#3 的 INSERT 不会被阻塞 → `consume` 的"水位判定 → CAS"窗口仍然存在（窗口从"首次一致性读"缩短为"FOR UPDATE 读到 CAS 之间"，但未闭合）。
- 反之若被锁，则 `consume`/`approve` 与并发编辑之间形成真正的串行化，N-2 成立。

> **本审计禁止 EXPLAIN、禁止连接数据库，因此以上仅为静态推断，不得当作实测结论。**
> 需要 `EXPLAIN` + `performance_schema.data_locks` 或两连接阻塞实验才能定论（见 §10）。

### 5.4 一个正向证据（设计层面的自我验证能力）

第二阶段新增的 `ApprovalJdbcConcurrencyIntegrationTest.consumeWaitsForConcurrentVersionInsert_thenRejects`（及 `approveWaitsForConcurrentVersionInsert_thenRejects`）**恰好就是这个风险的探针**：holder 连接插入 `version_no=3` 不提交，断言 `consume` 必须阻塞（`isDone()==false`）直到提交。若间隙锁不覆盖，这两例会在真实库上**失败**——即"BLOCKED 状态"同时也是"尚未证明"，不能当作已通过。

---

## 6. R-1、R-2 判定

| 编号 | 内容 | 判定 | 依据 |
|---|---|---|---|
| **R-1** | N-2 的真实并发时序是否已验证 | **未关闭（BLOCKED）** | `ApprovalJdbcConcurrencyIntegrationTest` 18 例全部 `Skipped`（`@BeforeEach` L273 `assumeTrue(dbAvailable)`；Docker 未运行）。无任何真实 MySQL 阻塞/拒绝证据；实施报告 §11.2 已如实标注 BLOCKED，未计入 PASS |
| **R-2** | `findCurrentForUpdate` 是否命中目标唯一索引、间隙锁是否覆盖新版本插入位置 | **未关闭（PARTIAL / 未证明）** | §5.2 索引匹配静态成立；§5.3 指出"最大记录之后间隙是否被锁"无法静态确定；未 EXPLAIN、未实测 |

**两者叠加的后果**：N-2 的修复在**代码意图**上正确（把决策读从快照换成当前读），但**"并发编辑无法穿透"这一保证目前只有静态推断支撑**，因此 A 部分不能给 PASS。

---

## 7. N-4 错误码 42201 全仓使用情况（B）

### 7.1 定义

`common/api/ApiErrorCode.java:267-268`：

```java
/** 通用业务失败（由业务层主动抛出，消息面向用户）。422xx / 01 */
BUSINESS_ERROR(42201, "业务处理失败", HttpStatus.UNPROCESSABLE_ENTITY),
```

- 名称：`BUSINESS_ERROR`
- 默认消息：「业务处理失败」
- HTTP：**422 Unprocessable Entity**

### 7.2 全仓使用位置（main，9 处）

| 文件:行 | 消息 | 语义类别 |
|---|---|---|
| `application/service/ApplicationService.java:123` | 匹配记录与申请的职位或简历版本不一致 | 一致性校验 |
| `application/service/ApplicationService.java:280` | 证据与该事实不匹配 | 一致性校验 |
| `application/service/MaterialGenerationService.java:169` | 匹配记录与申请的职位或简历版本不一致 | 一致性校验 |
| `application/repository/JdbcApplicationVersionRepository.java:154` | 并发写入冲突，请稍后重试 | **并发冲突/重试** |
| `application/service/ApplicationMaterialStore.java:96` | **该申请的材料版本数量已达上限（50）…** | **容量上限（本次新增）** |
| `match/service/MatchService.java:89` | 该职位没有职位描述，无法进行匹配 | 前置条件缺失 |
| `match/service/MatchService.java:100` | 该职位描述中未提取到可匹配的要求 | 前置条件缺失 |
| `match/service/MatchService.java:178` | 该简历版本没有可匹配的文本（解析可能失败或内容为空） | 前置条件缺失 |
| `match/service/MatchService.java:205` | 职位描述无法用于提取要求，请补充更完整的 JD | 前置条件缺失 |

> 已有一个既有测试用 42201 表达"名额"语义：`common/exception/GlobalExceptionHandlerTest.java:196` `throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "名额已满")`。说明"配额/名额/上限"用 42201 并非本轮首创。

### 7.3 对照表

| 项目 | 现有定义 | 本次使用 | 是否语义一致 |
|---|---|---|---|
| 错误码编号 | 42201 | 42201 | ✅ |
| 正式名称 | `BUSINESS_ERROR` | `BUSINESS_ERROR` | ✅ |
| 默认消息 | 「业务处理失败」 | 未使用默认值，显式传「该申请的材料版本数量已达上限（50），无法继续新增；历史版本不会被删除或覆盖」 | ✅（该类既有用法均为显式消息） |
| HTTP 状态 | 422 Unprocessable Entity | 422（`BusinessException` 构造时取 `errorCode.httpStatus()`，`BusinessException` L28-30） | ✅ |
| 语义定位 | "语义正确但业务不允许"（泛型） | 容量上限属于"业务不允许" | ⚠️ **一致但过度泛化**：`code=42201` 无法让调用方区分"容量满"与"匹配记录不一致/简历无文本" |
| 冲突风险 | — | 无同名/同码冲突；42201 是泛型兜底码，非某单一业务专用 | ✅ 无冲突 |
| 前端展示 | `ApiError.toDisplayText()`（`web/src/api/errors.ts:59-61`）返回 `message（请求 ID：…）` | 展示后端显式中文消息（`ApplicationDetailView.saveEdit` catch → `error.toDisplayText()`） | ✅ 用户可见"版本数量已达上限（50）" |
| 前端专门映射 | 无 42201 分支（`grep 42201 web/src` = 0 命中） | 不需要：直接透传 message | ✅ |

### 7.4 实际响应示例（静态推导）

请求：`PUT /api/v1/applications/{id}/content`（第 51 个版本）

```
HTTP/1.1 422 Unprocessable Entity
Content-Type: application/json

{
  "code": 42201,
  "message": "该申请的材料版本数量已达上限（50），无法继续新增；历史版本不会被删除或覆盖",
  "data": null,
  "timestamp": "2026-11-30T10:xx:xx.xxxZ",
  "requestId": "<uuid>"
}
```

（结构依据：`GlobalExceptionHandler.handleBusiness` L49-61 → `ApiResponse.error(errorCode, ex.getMessage(), requestId)`；`ApiResponse` L47-56 字段 `code/message/data/timestamp/requestId`。）

### 7.5 结论：**PARTIAL**

- 不会误报成"参数错误"（不是 40001），也不会误报成"资源不存在"（404xx）；用户看到的是**明确的中文容量说明**。
- 但 42201 是泛型业务码，**同一 code 承载了至少 4 类语义**（一致性校验 / 并发冲突 / 前置条件缺失 / 容量上限），调用方无法程序化区分。若要区分，只能解析 message 文本——脆弱。
- 因此：**可以用、不冲突、语义不够精确**；是否引入专用码需你裁决。

### 7.6 若需专用码（候选，仅建议，未实施）

| 候选常量 | code | HTTP | 响应示例 message | 兼容性影响 |
|---|---|---|---|---|
| `APPLICATION_VERSION_LIMIT_EXCEEDED` | 40912（409 段内，接 40911 之后） | 409 Conflict | 「该申请的材料版本数量已达上限（50），请新建申请或等待历史清理」 | 纯新增码：现有消费者按 `code!=0` 判断不受影响；前端如需专门文案需加一条映射；**需同时确认 40912 未被他处占用**（当前 409 段已用 40901–40911） |
| `APPLICATION_VERSION_LIMIT_EXCEEDED` | 42211（422 段内，接 42210 之后） | 422 | 同上 | 同上；语义上"状态受限"更接近 409，但 422 段与现有 42201 家族更近 |

> 两者都需要你裁决；本审计**未新增任何错误码、未修改任何代码**。

---

## 8. N-1、N-3、N-6 代码与测试证据

### 8.1 N-1：批准非当前版本 → 42210

**代码顺序**（`ApprovalService.approve` L131-224）：

| 顺序 | 行号 | 内容 |
|---|---|---|
| ① | **L141** | `approvals.lockApplicationForApproval(userId, applicationId)`（父行锁，最前） |
| ② | L143-146 | 申请 40409 / 版本 40410 |
| ③ | **L162-176** | `findByIdentityForUpdate` → APPROVED 幂等返回（L165-167）；VOIDED/CONSUMED → `recordReapprovalRejected`（L170-172）+ **40911**（L173-175） |
| **④** | **L178-201** | **新增**：`findCurrentForUpdate`（L190-191）→ 非当前版本则 `recordNonCurrentVersionRejected`（L194-195）+ **42210**（L196-199） |
| ⑤ | L203-212 | 作废同 kind 其它 APPROVED（`compareAndVoid` + `approval_void` 审计） |
| ⑥ | L217-221 | `approvals.insert(...)` + `approval_request` 审计 |

**逐项核对**：

| 检查项 | 结论 | 证据 |
|---|---|---|
| 历史终态判断与当前版本判断的顺序 | 40911（③）**先于** 42210（④） | L162-176 vs L178-201 |
| 旧版本是否返回 42210 | 是（且仅当该版本**无**审批行时到达 ④ 分支） | L191-199 |
| 是否在作废/插入前完成拒绝 | 是：④ 在 ⑤（L203）与 ⑥（L217）之前 | 同上 |
| REQUIRES_NEW 拒绝审计是否存在 | 是 | `ApprovalRejectAuditRecorder.recordNonCurrentVersionRejected`，`@Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)` |
| APPROVED 幂等保持 | 是 | L165-167 直接 `return existing`，在 ④ 之前 |
| 40911 规则保持 | 是 | L173-175 未改；且 ③ 先于 ④ |
| consume 是否用水位拒绝过时审批 | 是 | `consume` L278-283（42210 + `superseded_by_newer_version` 审计） |

**测试断言（引用断言本体，不以方法名代替）**：

| 测试 | 断言 |
|---|---|
| `ApprovalServiceTest.approveNonCurrentVersionWithoutHistoryRejected`（⑳b） | `assertThatThrownBy(() -> approve(v1.id())) ... errorCode()).isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED)`；`assertThat(approvals.findApprovedByApplicationAndKind(USER, applicationId, "resume")).singleElement().satisfies(row -> { assertThat(row.id()).isEqualTo(approvedForV2.id()); assertThat(row.versionNo()).isEqualTo(v2.versionNo()); })`；`assertThat(approvals.findByUserId(USER)).hasSize(1)`；`assertThat(...ACTION_APPROVAL_VOID...count()).isZero()`；拒绝审计 `singleElement()` + `assertThat(entry.entityId()).isZero()` + `assertThat(entry.contentHash()).isEqualTo(v1.contentHash())`；末尾 `service.consume(...)` 后 `assertThat(consumed.status()).isEqualTo(ApprovalStatus.CONSUMED)` |
| `ApprovalServiceTest.terminalHistoryStillWinsOverNonCurrentRejection`（⑳c） | `assertThatThrownBy(() -> approve(v1.id())) ... isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL)`；`assertThat(approvals.findByUserId(USER)).hasSize(1)` |
| `ApprovalServiceTest.approveCurrentVersionSucceedsEvenWithOlderVersions`（⑳a） | `assertThat(approval.status()).isEqualTo(ApprovalStatus.APPROVED)`；`applicationVersionId == v3.id()`；`versionNo == v3.versionNo()`；`findByUserId(...).hasSize(1)` |
| `ApprovalServiceTest.concurrentApproveDifferentVersionsLeavesSingleApproved`（⑩a 重写） | `assertThat(unexpected).hasSize(1)` 且 `errorCode == APPROVAL_SUPERSEDED`；`assertThat(approvalIds).hasSize(1)`；`approved` `hasSize(1)` 且 `versionNo == v3.versionNo()`；`findByUserId(...).hasSize(1)`；`void` 审计 `isZero()`；`approval_reject` 且 `reason.startsWith("not_current_version")` 计数 `isEqualTo(1)` |
| `ApprovalEndpointTest.approveNonCurrentVersionRejected` | `status().isUnprocessableEntity()` + `jsonPath("$.code").value(42210)` + `header().string("X-JobPilot-Approval-Persistence","in_memory")` + `header().string("X-JobPilot-Approval-Reliable","false")` + `assertThat(approvals.size(OWNER)).isZero()` |

执行结果（第二阶段全量，18:18）：`ApprovalServiceTest` 23/23 通过、`ApprovalEndpointTest` 15/15 通过。

### 8.2 N-3：编辑/再生成不自动 void 旧审批

| 检查项 | 结论 | 证据 |
|---|---|---|
| `ApplicationService` 是否引用审批 | **否** | `grep -n "approval\|Approval" ApplicationService.java` → 0 命中 |
| `MaterialGenerationService` 是否引用审批 | **否** | 同上 → 0 命中 |
| `editContent` 是否 void 审批 | 否 | L222-235 只有 `requireApplication` + 长度校验 + `store.appendVersion(..., USER_EDIT, "manual-edit")` |
| 再生成是否 void 审批 | 否 | `generate` L147-232 无审批交互 |
| 旧审批的实际行为 | 保持 `approved`，消费时 42210 | `consume` L278-283；`ApplicationApprovalWorkflowTest.fullWorkflow` ⑤（`jsonPath("$.code").value(42210)`）与 ⑥（新批准后旧审批 `jsonPath("$.data.status").value("voided")`） |

**结论：PASS**（与 N-3 裁决一致：不自动 void，靠水位在消费侧 fail-closed）。

### 8.3 N-6：审查字段与界面

| 检查项 | 结论 | 证据 |
|---|---|---|
| `VersionView.cause` 来源是否为 V16 已有列 | 是 | `ApplicationController.VersionView` **L331-340**：`version.cause().dbValue()`；`cause` 列定义于 `V16...sql` L39 `ENUM('create','user_edit','refine','regenerate')` |
| 是否新增 DDL | 否 | 迁移目录仍为 18 个文件（§9.1）；`cause` 无 `ALTER` |
| 完整正文是否由后端返回 | 是 | `VersionView.content` 直接取 `version.content()`（`ApplicationVersion` 全文，内存 Store / JDBC `content_json` 均不截断）；接口未做长度截断 |
| Claim 引用是否对应被查看的具体版本 | 是 | `ApplicationDetailView.openVersion` **L170-186**：`getApplicationVersion(applicationId, version.id)`（L178）+ `listGenerationRefs(applicationId, version.id)`（L179）；后端 `ApplicationService.refs(userId, applicationId, applicationVersionId)` 按该 versionId 查 |
| 审批状态是否区分"当前内容"与"已被取代" | 是 | `approvalHint` **L150-158**：`approved` 且 `versionNo === latestVersionNo(kind)` → 「已批准（当前内容）」，否则 → 「已批准（已被更新版本取代）」；`approvalTagType` **L160-168** 对应 success/warning |
| 旧版本是否没有批准入口 | 是 | 版本表操作列只有「查看正文」（`openVersion`）；批准按钮在 `ApprovalPanel`，仅对 `currentVersion` 渲染且 `:disabled="activeForCurrent !== null"`（`ApprovalPanel.vue` L180-190） |
| 前端是否只传必要参数 | 是 | `approveVersion` 只发 `{ versionId, expiresAt }`（`web/src/api/approvals.ts` L96-107）；`getApplicationVersion` 只发路径参数 |
| 前端是否构造 userId / content_hash | 否 | `grep -rn "userId\|contentHash" web/src`：`userId` 仅出现在注释；`contentHash` 仅出现在展示（`.slice()` / 插值），无写入请求体 |
| 审批成功是否只显示"已批准"、不触发投递 | 是 | `ApprovalPanel.approveCurrent` 只 `approveVersion` → `load()` → `emit('changed')`；文案「已批准 vN … 批准不等于已投递」；全仓无投递/发送调用 |

**验证分层（严格区分）**：

| 层级 | 结果 | 证据 |
|---|---|---|
| TypeScript 检查 | **通过** | 第二阶段 `npx vue-tsc --noEmit` exit 0（18:18 前执行；本轮未重跑） |
| Vite 构建 | **通过** | `npm run build` → `✓ built in 2.00s`，产出 `ApplicationDetailView-*.js` 22.54 kB |
| 浏览器运行时验证 | **NOT_RUN** | 需后端 + MySQL（`applications` 表在库）；Docker 未授权启动；项目无前端测试框架（`package.json` 仅 `dev/build/typecheck/preview`） |

**结论：PASS（静态）／NOT_RUN（运行时）**。不得以构建通过替代页面行为验证。

---

## 9. V1–V18 哈希核验与冻结边界（E）

### 9.1 迁移文件（18 个，无 V19）

| 文件 | SHA-256（本轮实测） | 与第二阶段实施前基线 |
|---|---|---|
| V1__create_users.sql | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` | 一致 |
| V2__create_user_sessions.sql | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` | 一致 |
| V3__create_user_profiles.sql | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` | 一致 |
| V4__create_resumes.sql | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` | 一致 |
| V5__create_resume_versions.sql | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` | 一致 |
| V6__alter_resumes_add_current_version_fk.sql | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` | 一致 |
| V7__create_jobs.sql | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` | 一致 |
| V8__create_job_field_provenance.sql | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` | 一致 |
| V9__create_job_matches.sql | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` | 一致 |
| V10__alter_jobs_add_user_id_unique.sql | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` | 一致 |
| V11__alter_job_matches_decisions.sql | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` | 一致 |
| V12__create_action_logs.sql | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` | 一致 |
| V13__create_claims.sql | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` | 一致 |
| V14__create_claim_evidence.sql | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | 一致 |
| V15__create_applications.sql | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` | 一致 |
| V16__create_application_versions.sql | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` | 一致 |
| V17__create_generation_claim_refs.sql | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` | 一致 |
| V18__create_approvals.sql | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` | 一致 |

- 目录内文件数 = **18**，无 V19。
- 哈希可与基线比较（第一阶段与第二阶段报告均记录同一组值），**故可断言一致**。

### 9.2 其它冻结项

| 项 | 结果 | 证据 |
|---|---|---|
| Accepted ADR 未修改 | **是** | `docs/adr/` mtime 均为 `Nov 23 20:00–20:12`（早于本阶段）；无本轮写入 |
| `persistence=memory` | **是** | `application.yml:38` `mode: memory` |
| `reliable=false` | **是** | `ApprovalController.java` L167-168（`"in_memory"`, `false`）；javadoc L35 仍声明 |
| Git 无新增提交 | **是** | 0 commits；未 `git add` |
| 第二阶段备份完整 | **是** | `backups/E10-C-2-20261130T100634Z/` 共 **18** 个文件（server 10 / test 5 / web 3），与实施报告 §5 清单逐项吻合 |
| 本轮无文件修改 | **是** | 源码最近 mtime `18:17` < 审计开始 `18:23`；见 §1.2 |

### 9.3 备份清单（实测）

```
server/application/  ApplicationController.java, ApplicationMaterialStore.java,
                     ApplicationVersionRepository.java, JdbcApplicationMaterialRepository.java,
                     JdbcApplicationVersionRepository.java        (5)
server/approval/     ApprovalAuditRepository.java, ApprovalRejectAuditRecorder.java,
                     ApprovalRepository.java, ApprovalService.java, JdbcApprovalRepository.java (5)
test/application/    ApplicationConsistencyTest.java, ApplicationEndpointTest.java            (2)
test/approval/       ApprovalEndpointTest.java, ApprovalJdbcConcurrencyIntegrationTest.java,
                     ApprovalServiceTest.java                                                 (3)
web/                 ApplicationDetailView.vue, ApprovalPanel.vue, applications.ts            (3)
                                                                                   合计 18
```

---

## 10. 未验证事项

| # | 未验证 | 原因 | 影响 | 关闭方式 |
|---|---|---|---|---|
| U-1 | `findCurrentForUpdate` 的实际执行计划（是否 `uk_appver_app_kind_no`） | 禁止连接数据库 / 禁止 EXPLAIN | 决定间隙锁范围；影响 R-2 | 真实库 `EXPLAIN` + `EXPLAIN FORMAT=JSON` |
| U-2 | "最大 version_no 之后的间隙"是否被锁 | 同上 | **决定 N-2 是否真正闭合** | 两连接阻塞实验（已有测试探针）或 `performance_schema.data_locks` 观测 |
| U-3 | N-2/N-1 的并发时序断言 | Docker 未运行（24 例 BLOCKED） | 无真实并发证据 | 授权后跑 `ApprovalJdbcConcurrencyIntegrationTest`(18) + `MaterialGenerationJdbcIntegrationTest`(6) |
| U-4 | 前端页面运行时行为（抽屉、审批状态列、42210 文案） | 需后端 + MySQL；无前端测试框架 | 仅静态通过 | 授权启动环境后手工/自动化验证 |
| U-5 | JDBC 模式下第 51 个版本的行为 | 需真实库 | **JDBC 无上限逻辑 → 会成功**；与内存模式不一致 | 真实库验证 + 裁决是否两模式对齐 |
| U-6 | 42201 是否需专用码 | 需你裁决 | 调用方无法程序化区分容量错误 | 裁决后新增码或维持 |

---

## 11. 审计发现汇总（只记录，不修复）

| 编号 | 级别 | 发现 | 位置 |
|---|---|---|---|
| **F-1** | **重要** | **"application 父行锁保护并发版本创建"不成立**：3 条生产写入路径均不取父锁（`editContent` 连事务都没有） | §3.2 / §3.3；`ApplicationService.java:233`、`MaterialGenerationService.java:213` |
| **F-2** | **重要** | `LIMIT 1` + `ORDER BY version_no DESC` 的锁定读是否锁住"新版本插入位置"未证明；若不锁，N-2 的窗口只是缩短而非闭合 | §5.3；`JdbcApplicationVersionRepository.java:85-97` |
| F-3 | 中 | `consume` 首次 `require()`（一致性读）位于父行锁之前，未满足 A1-2 的字面要求（缓解措施成立） | `ApprovalService.java:251` |
| F-4 | 中（文档） | 第二阶段报告 §8.3 与测试注释把 consume 阻塞归因为「父行锁 + 当前读」，措辞不准确：阻塞只能来自版本索引间隙锁（holder 只 INSERT 版本，不取父锁） | `ApprovalJdbcConcurrencyIntegrationTest.consumeWaitsForConcurrentVersionInsert_thenRejects` 注释；实施报告 §8.3 |
| F-5 | 低（文档） | 实施报告 §11.1 记录的执行时间为「18:31」，与 surefire 实际时间戳 **18:18** 不一致（数字 1092/1018/0/0/74 正确） | `target/surefire-reports/*.txt` mtime |
| F-6 | 中 | N-4 的 50 上限**仅内存实现**有此限制；JDBC `appendVersion` 无上限 → 切到 jdbc 后行为改变 | `ApplicationMaterialStore.java:89-99` vs `JdbcApplicationVersionRepository.java:108-170` |
| F-7 | 低 | 42201 是泛型业务码，同码承载 ≥4 类语义，无法程序化区分容量上限 | §7.2 |
| F-8 | 低 | 内存模式 `lockApplicationForApproval` 为 no-op，`consume` 的"父行锁"在内存下不存在（语义由 `synchronized` 提供） | `InMemoryApprovalRepository.java:136-138` |

> 以上均为**记录**。按本轮约束（只读审计），未做任何代码修改。

---

## 12. 最终建议

| 审计项 | 结论 | 一句话理由 |
|---|---|---|
| **A｜N-2 并发锁保护范围** | **PARTIAL** | 快照缺陷已修（决策读全部当前读），但"父行锁保护版本创建"不成立，真正的保护只剩未证明的间隙锁（R-1/R-2 未关闭） |
| **B｜N-4 错误码 42201** | **PARTIAL** | 可用、不冲突、用户可见明确消息；但泛型码无法区分语义，需裁决是否引入专用码 |
| **C｜N-1 + N-3** | **PASS** | 顺序、拒绝点、REQUIRES_NEW、幂等、40911、不自动 void 均有代码与实测断言支撑 |
| **D｜N-6** | **PASS（静态）／NOT_RUN（运行时）** | 字段来源、正文全文、按版本引用、状态区分、无敏感构造均有证据；浏览器未验证 |
| **E｜冻结与文件边界** | **PASS** | V1–V18 哈希一致、无 V19、ADR 未改、persistence/reliable 未改、0 提交、备份 18 文件完整、本轮零改动 |
| **总体** | **PARTIAL** | 阻塞项是 A（R-1/R-2），不是代码错误——需要一次真实 MySQL 验证才能升到 PASS |

### 12.1 若要升到 PASS，最小动作（需你授权）

1. 启动 Docker（授权后）→ `./mvnw -o test -Dtest=ApprovalJdbcConcurrencyIntegrationTest,MaterialGenerationJdbcIntegrationTest`（24 例）。
2. 对 `FIND_CURRENT_FOR_UPDATE_SQL` 跑 `EXPLAIN`，确认命中 `uk_appver_app_kind_no`。
3. 若第 2 步或 §3.4 的阻塞实验显示间隙未覆盖，则 N-2 需要补强（例如去掉 `LIMIT 1`、改为锁定整个 `(app, kind)` 区间；或在写路径也取父行锁）——**这属于新裁决，本审计不建议自行实施**。

### 12.2 建议的裁决事项（不实施）

| 编号 | 事项 | 选项 |
|---|---|---|
| N-7 | 是否补强 N-2 的锁（对照 R-2 结论） | A) 先去锁 `LIMIT 1`（锁定整个 (app,kind) 区间）；B) 写路径也取父行锁（串行化更强但争用更高）；C) 维持现状 + 仅文档登记 |
| N-8 | 是否新增容量专用错误码 | A) 新增 40912/42211（§7.6）；B) 维持 42201 |
| N-9 | JDBC 模式是否也要 50 版本上限 | A) 加（两模式一致）；B) 不加（JDBC 视为无此限制，但需文档明示差异） |

---

## 附：本轮审计的合规自检

| 约束 | 状态 |
|---|---|
| 未修改生产代码 | ✅（mtime 核验：源码最近修改 18:17，早于审计 18:23） |
| 未修改测试 / 断言 | ✅ |
| 未修改配置 / 前端 | ✅ |
| 未修改 V1–V18 / 未创建 V19 | ✅（18 文件哈希一致） |
| 未执行 SQL / 未连接数据库 | ✅ |
| 未启动/停止 Docker、MySQL | ✅ |
| 未运行 Flyway | ✅ |
| 未修改错误码 | ✅（§7.6 仅建议） |
| 未提交 Git | ✅（0 commits） |
| 未开始 E.10-D | ✅ |
| 未把静态推断写成实测 | ✅（§5.3、§6 明确标注"静态推断，非实测"） |

**审计结束，停止。等待验收。**

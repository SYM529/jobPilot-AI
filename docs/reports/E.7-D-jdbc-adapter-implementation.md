# E.7-D 报告二 — MySQL 持久化适配器实施

- 阶段：E.7-D（实际代码实施；**未连接数据库、未执行迁移**）
- 时间：2026-11-29
- 范围：`application_versions`(V16) / `generation_claim_refs`(V17) / `approvals`(V18) / `action_logs`(V12) 的 JDBC 适配器
- 关联：`E.7-D-domain-and-repository-implementation.md`、`E.7-D-test-and-validation-report.md`

---

## 一、总体状态（先看结论）

| 适配器 | 代码 | 编译 | 静态 SQL 契约测试 | 真实 SQL 执行 | 装配 |
|---|---|---|---|---|---|
| `JdbcApplicationVersionRepository` | ✅ 完成 | ✅ | ✅ 5 项断言 | **BLOCKED** | **未装配** |
| `JdbcGenerationClaimRefRepository` | ✅ 完成（`nextRefId` 显式不支持） | ✅ | ✅ 3 项断言 | **BLOCKED** | **未装配** |
| `JdbcApprovalRepository` | ✅ 完成 | ✅ | ✅ 6 项断言 | **BLOCKED** | **未装配** |
| `JdbcApprovalAuditRepository` | ✅ 完成 | ✅ | ✅ 3 项断言 | **BLOCKED** | **未装配** |

**为什么"实现了却不装配"**：
1. V16/V17/V18 迁移**从未执行**，`approvals`/`application_versions` 在真实库中不存在；
2. 无 MySQL 可连（本阶段明令禁止），装配即意味着启动失败或运行期 500；
3. 这些类与内存实现**实现同一接口**，加 `@Repository`/`@Component` 会形成同类型双 Bean → 注入歧义，
   会直接破坏现有 964 例测试中的 `@WebMvcTest` 切片上下文。

因此四个类**均无 Spring 注解**，是"已写好、待验证、待接线"的适配器。
切换需要在配置类中按属性显式选择（届时一并解决 §4 的引用 id 缺口）。

---

## 二、列映射（与迁移逐列对照）

### 2.1 `JdbcApplicationVersionRepository` ↔ V16

| 列（V16） | 类型 | Java 处理 |
|---|---|---|
| `id` | BIGINT AI PK | `GeneratedKeyHolder`（`new String[]{"id"}`） |
| `user_id` / `application_id` | BIGINT | `setLong`；**两列都出现在每条 WHERE** |
| `version_no` | INT | `SELECT COALESCE(MAX(version_no),0)+1`（按 user+app+kind） |
| `kind` | ENUM(4) | `kind.dbValue()` / `fromDbValue`（严格） |
| `content_json` | JSON NOT NULL | `{"text": "..."}` 经 `JsonMapper.writeValueAsString`（**不手拼字符串**，转义由 Jackson 保证） |
| `content_hash` | CHAR(64) ascii_bin | `ContentHash.sha256Hex(content)`（与内存实现同一工具 → 切换后审批哈希比对不失配） |
| `cause` | ENUM(4) | `cause.dbValue()` / `fromDbValue`（严格） |
| `generator` | VARCHAR(64) NULL | 原样（可为 null） |
| `created_at` | DATETIME | `Timestamp.from(clock.instant())` |

读取侧 `readContentJson`：缺 `text` 键或非字符串 → 抛异常（**不给默认空串**，避免"看起来有正文其实是空"）。

### 2.2 `JdbcGenerationClaimRefRepository` ↔ V17

| 列 | Java 处理 |
|---|---|
| `id` | 自增回填（**忽略入参 id**） |
| `user_id` / `application_version_id` | 每条 SQL 均带（查询/计数） |
| `bullet_index` | `setInt` |
| `claim_id` | `setString`（ascii_bin，64 上限由领域校验保证） |
| `evidence_id` | `setString`（**允许 null**：陈述类证据无锚点，V17 MATCH SIMPLE 语义） |
| `claim_role` | `role.dbValue()`（primary/supporting） |
| `created_at` | `Timestamp.from(clock.instant())` |

### 2.3 `JdbcApprovalRepository` ↔ V18

| 列 | Java 处理 |
|---|---|
| `id` | 自增回填 |
| `user_id` / `application_id` / `application_version_id` | `setLong` |
| `content_type` | `contentType.dbValue()`（与 kind 对齐） |
| `content_hash` | `setString`（64 hex，领域校验保证） |
| `version_no` | `setInt` |
| `status` | `status.dbValue()`（approved/voided/consumed 当前只用 3 值，列允许 5 值） |
| `approved_at` | 非空 `Timestamp`（领域强制） |
| **`approved_by`** | `null` → `setNull(Types.BIGINT)`；非空 → `setLong`（**Q-19 的 BIGINT NULL 语义**） |
| `consumed_at` / `expires_at` | 可空 `setNull(Types.TIMESTAMP)` |
| `created_at` | `Timestamp` |

读取侧：`approved_by` 用 `rs.getLong + rs.wasNull()` 还原为 `Long`（不能直接 `getLong` 后当 0 用）。

### 2.4 `JdbcApprovalAuditRepository` ↔ V12

写入列：`user_id, action, entity_type='approval', entity_id, content_hash, after_json`。
`after_json` 仅在 `reason != null` 时写 `{"reason": "..."}`；`ip/user_agent` **留空**
（无可靠来源，编造比留空更糟——与 `JdbcClaimAuditLog` 同口径）。
**不写材料正文 / 简历内容 / 令牌 / 密钥**。

---

## 三、事务与并发控制

| 场景 | 实现 | 是否依赖 JVM 锁 |
|---|---|---|
| 版本号分配 | 读 `MAX+1` → INSERT；撞 `UQ(application_id, kind, version_no)` 捕 `DuplicateKeyException`，重算重试（≤5 次），耗尽 → `BUSINESS_ERROR` | **否**（数据库唯一键兜底） |
| 引用一次定格 | 先 `COUNT` 判存在 → 批量 INSERT；并发重放撞 `UQ(application_version_id, bullet_index, claim_id)` → 40909 | **否** |
| 审批消费 | 单条条件 `UPDATE ... WHERE id=? AND user_id=? AND status=? AND consumed_at IS NULL AND (expires_at IS NULL OR expires_at > ?)`，返回 1/0 | **否** |
| 审批作废 | 单条条件 `UPDATE ... WHERE id=? AND user_id=? AND status=?` | **否** |
| 版本+引用删除（补偿） | `@Transactional`：先删 refs 再删 version（FK 为 RESTRICT，顺序颠倒会被拒） | **否** |

**与内存实现的关键差异（诚实登记）**：
内存 `ApprovalService.approve` 依赖 `synchronized (approveLock)` 保证"作废旧批准 + 插入新批准"的原子性；
JDBC 侧该锁**仍然存在于服务层**（未删除），但它**不是跨实例的保证**。落库后可用的数据库级约束是
`UQ(application_id, content_type, version_no)`（V18），能防"同一版本重复审批"，**不能**单独防
"两个并发请求分别批 v2/v3 各留一条 APPROVED"——后者需 `SELECT ... FOR UPDATE` 或串行化事务，
**本阶段未实现**，登记为切换前必须解决项（BLOCKED）。

---

## 四、已知缺口：引用 id 预分配（切换阻断项）

现状：`ApplicationService.recordRefs` 与 `MaterialGenerationService.buildAndRecordRefs` 用
`store.nextRefId()` 预分配引用主键，然后构造 `GenerationClaimRef(id>0, ...)`（领域强制 `id>0`）。

JDBC 侧主键由数据库自增，`JdbcGenerationClaimRefRepository.nextRefId()` **恒抛**
`UnsupportedOperationException`（写明原因），因此：

> **直接切片到 JDBC 会在第一次记录引用时抛异常。**

正确做法（未做，需单独授权）：把"引用组装"改为不预分配 id，由 `recordRefs` 返回落库后的行。
这要改两个服务的组装签名与相关测试（约 3 处 + 断言），属于**业务路径变更**，
在无数据库验证的条件下改动已验收路径风险高于收益——故本阶段**只实现、不接线**，如实登记为 BLOCKED。

---

## 五、静态 SQL 契约测试（可验证的部分）

`JdbcAdapterSqlContractTest`（4 例，纯字符串断言，**不连库**）：

| 断言 | 目的 |
|---|---|
| 每条读写 SQL 含 `user_id = ?` | 防止将来漏写租户条件 |
| 占位符数量精确匹配（9 / 7 / 12 / 6） | 防止"少绑一个参数"导致错位 |
| `INSERT` 语句不含单引号字面量 | 无字符串拼接注入面 |
| CAS 消费含 `status = ?` + `consumed_at IS NULL` + `expires_at IS NULL OR expires_at > ?` | 单次消费与过期拒绝在 SQL 层成立 |
| 审计 SQL 只 `INSERT`/`SELECT`（无 `UPDATE`/`DELETE`） | 追加式语义 |

**该测试不能替代数据库验证**：它只证明"语句形状正确"，不证明"语句能执行"。

---

## 六、BLOCKED / NOT_RUN 清单

| 项 | 状态 | 原因 |
|---|---|---|
| 四个 JDBC 适配器真实执行 | **BLOCKED** | 无 MySQL（本阶段禁止连接）；V16–V18 未执行 |
| ENUM / JSON / DATETIME 往返 | **BLOCKED** | 同上 |
| 并发撞唯一键重试行为 | **BLOCKED** | 同上（内存替身无法模拟 InnoDB 锁） |
| `approved_by` 外键（→users）校验 | **BLOCKED** | 同上 |
| FK RESTRICT 下的删除顺序 | **BLOCKED** | 同上 |
| 跨实例审批"仅一条 APPROVED" | **BLOCKED** | 需数据库锁方案（§3 末） |
| 迁移执行 / `flyway_schema_history` | **NOT_RUN** | 明令禁止 |
| 引用 id 预分配改造 | **未做（阻断切换）** | §4 |

---

## 七、修改文件（本报告范围）

**新增（4）**

| 文件 | SHA-256（前 16） |
|---|---|
| `application/repository/JdbcApplicationVersionRepository.java` | `7965dc21e88c74ba` |
| `application/repository/JdbcGenerationClaimRefRepository.java` | `d49e68774e397ede` |
| `approval/repository/JdbcApprovalRepository.java` | `3884ad0ef7413a9c` |
| `approval/repository/JdbcApprovalAuditRepository.java` | `5715088b5cff8b3a` |

**未改动**：`V1`–`V18` 全部迁移文件（哈希见报告三 §1）、`pom.xml`、任何 ADR、任何前端文件。

---

## 八、切换检查清单（供后续阶段执行）

1. 备份数据库 → 启动 MySQL → 启动应用触发 Flyway（18 个迁移）；
2. 核对 `flyway_schema_history` 与 V16–V18 表结构（列/索引/FK 与本文档 §2 对账）；
3. 改造引用组装（§4），跑通"生成 → 引用 → 审批 → 消费"；
4. 用 `Jdbc*` 替换 `@Bean` 中的内存实现（一次一个模块，保留回滚开关）；
5. 执行 JDBC 集成测试（当前 47 例 Skipped 中的一部分）；
6. **只有以上全部通过，才可把 `persistence=in_memory` 改为持久化**——本次未改，一行也未改。

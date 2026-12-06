# E.7-D1 报告一 — 代码缺口修复（cause/generator、引用主键、备份核对）

- 阶段：E.7-D1（实际代码实施）
- 时间：2026-11-29
- 关联：`E.7-D1-jdbc-concurrency-readiness.md`、`E.7-D1-test-validation.md`

---

## 一、修改前基线

| 项 | 事实 |
|---|---|
| Git | `main`，**零提交**，全部文件未跟踪（`git diff` 不可用，对账走 SHA-256） |
| 起点 | E.7-D 结束状态：后端 964 运行 / 916 通过 / 48 跳过；三个缺口已登记（自创互斥规则、`nextRefId()` 恒抛、审批仅 JVM 锁） |
| 迁移 | V1–V18 未执行、未修改（V16/V17/V18 哈希 `b6b98e2d`/`c2dd81bc`/`47b1a6eb`，本阶段前后一致） |
| 装配 | 审批仍是 `persistence=in_memory` / `reliable=false`；内存 Store 为唯一装配 |

---

## 二、实施 A：删除 generator 与 cause 的值域互斥（**确认无规格依据**）

### 2.1 冻结规格原文（只读核验）

`docs/phase-d/phase-d-ddl-spec.md` §3.13：

```
| `cause`     | 【待决】              | NOT NULL | — | — | 原文只写 cause(ENUM)，无取值 | 【待决】Q-17 |
| `generator` | `VARCHAR(64)`         | NULL     | NULL | — | DB L391 | 【候选】 |
```

- **全文只有一处** `generator`（上表），没有任何"不得等于 cause 取值"的表述；
- `grep` 结果：spec 中 `generator` 仅此一行；ADR、迁移（V16 只有 `generator VARCHAR(64) NULL`）同样无互斥要求；
- 结论：E.7-D 加的互斥规则是**我自创的**，无冻结依据。

### 2.2 处理

| 项 | 处理 |
|---|---|
| 值域互斥 | **删除**（构造器不再遍历 cause 取值比较） |
| cause 四值校验 | **保留**（`ApplicationVersionCause` 严格解析 + `cause != null`） |
| generator 合法性 | **保留并改为规格口径**：仅长度约束 `<= 64`（VARCHAR(64)），null 允许 |
| 语义分离 | **保留**：cause 描述业务动作、generator 描述实现来源，靠**调用点固定映射**保证，不靠拒绝合法字符串 |
| 错误码/HTTP | 未改 |

代码改动（`ApplicationVersion` 紧凑构造器）：

```java
Objects.requireNonNull(cause, "cause 不能为 null");
// generator 只做长度约束（VARCHAR(64)），不设值域互斥——冻结规格未要求
if (generator != null && generator.length() > 64) {
    throw new IllegalArgumentException("generator 长度不得超过 64（VARCHAR(64)）");
}
```

### 2.3 依赖该规则的其他代码

`grep` 全仓库仅两处，均已处理：

| 位置 | 处理 |
|---|---|
| `ApplicationVersionCauseTest.generatorCannotImpersonateCause` | **反转为** `generatorLiteralEqualToCauseIsAllowed`（现在断言"允许"） |
| `ApplicationService.editContent` 的 `generator`（E.7-D 曾由 `"user_edit"` 改为 `"manual-edit"` 以规避冲突） | **保留 `manual-edit`**：该值不再被任何规则强制，但与 `manual-create` 命名对称、语义更准确；两种取值现在**都合法**。此项在 E.7-D 报告 §五 已登记，本阶段不再变更以免无谓 churn |

### 2.4 新增/调整测试（全部 PASS）

| 用例 | 证明 |
|---|---|
| `generatorLiteralEqualToCauseIsAllowed` | `generator="create"` + `cause=CREATE` 构造成功（不再误拒合法字符串） |
| `generatorLengthEnforced` | 65 字符 → 拒绝（保留规格允许的边界校验） |
| `allFourCausesAreValidAndNullRejected` | 四种 cause 全部可构造；`cause=null` 仍被拒（删除互斥没有放宽 cause） |
| 既有 `unknownCauseRejected` | 未知字符串仍抛异常（"不合法 cause 仍被拒绝"） |
| `ApplicationServiceTest`(18) / `MaterialGenerationServiceTest`(28) | 创建、编辑、生成行为不变 |

---

## 三、实施 B：引用主键由仓储分配（消除 `nextRefId()` 缺口）

### 3.1 问题复述

E.7-D 的 JDBC 实现 `nextRefId()` 恒抛 `UnsupportedOperationException`，因为业务层是
"先预分配 id → 构造 `GenerationClaimRef(id>0)` → 存"。JDBC 主键由数据库生成，
这个流程在 JDBC 下走不通。

### 3.2 最终方案：`save(...) -> List<GenerationClaimRef>`（返回真实主键）

**接口变更**（`GenerationClaimRefRepository`）：

```java
record NewRef(int bulletIndex, String claimId, String evidenceId, GenerationClaimRefRole role) { ... }

List<GenerationClaimRef> save(long userId, long applicationVersionId, List<NewRef> refs);

List<GenerationClaimRef> findRefs(long userId, long applicationVersionId);
```

- `NewRef` **没有 id 组件**——业务层/客户端在结构上无法指定主键（测试用反射锁定）；
- `save` 返回的对象是**落库后的真实记录**（含数据库生成的 id）；
- `nextRefId()` **从接口删除**。

| 实现 | 主键来源 | 返回 |
|---|---|---|
| 内存 `ApplicationMaterialStore` | 进程内 `refSequence`（私有，外部不可见） | 构造好的 `GenerationClaimRef` |
| JDBC `JdbcGenerationClaimRefRepository` | `GeneratedKeyHolder`（`new String[]{"id"}`） | 用返回 key 重建的对象 |
| JDBC 组合 `JdbcApplicationMaterialRepository` | 委托上述两者 | 同上 |

**JDBC 插入语句**（列清单**不含 id**，无 `MAX(id)+1`）：

```sql
INSERT INTO generation_claim_refs
  (user_id, application_version_id, bullet_index, claim_id, evidence_id, claim_role, created_at)
VALUES (?, ?, ?, ?, ?, ?, ?)
```

插入失败：`DuplicateKeyException` → 40909（一次性定格）；其它 `DataAccessException` 原样上抛（**不伪造 id、不吞异常**）。
若 `keys.getKey()` 为空 → `Objects.requireNonNull` 抛异常（宁可失败也不返回假主键）。

### 3.3 调用链改造（仅两处，未动无关业务）

| 位置 | 改前 | 改后 |
|---|---|---|
| `ApplicationService.recordRefs` | `store.nextRefId()` + `buildRef(...)` + `recordRefs(List<GenerationClaimRef>)` | 构造 `List<NewRef>` → `store.save(...)` |
| `MaterialGenerationService.buildAndRecordRefs` | 同上 | 同上 |
| HTTP 响应 | — | **未改**（`GenerationRefView` 字段不变；controller 仍拿 `List<GenerationClaimRef>`） |

同时删除两处死代码：`ApplicationMaterialStore.buildRef(...)`、`newGeneratorTag()`（预分配体系的残留）。

### 3.4 新增测试（`GenerationClaimRefSaveTest` 5 例，全 PASS）

| 用例 | 断言 |
|---|---|
| `newRefHasNoIdComponent` | `NewRef` 组件恰为 `bulletIndex/claimId/evidenceId/role`，无 `id` |
| `memorySaveReturnsRealIds` | 返回 id 均 > 0 且互异；`findRefs` 回读的 id **逐一等于**返回值 |
| `secondSaveRejectedAndSnapshotUnchanged` | 二次保存 40909，原快照 id 不变 |
| `jdbcInsertReliesOnGeneratedKey` | INSERT 列清单不含 `id`、无 `MAX(id)`、7 个占位符 |
| `newRefValidatesBusinessFields` | 负 bulletIndex / 空 claimId / 空 role 被拒 |

> **真实数据库 generated key 的取值**需 MySQL → **BLOCKED**（不得用本测试替代）。

---

## 四、备份与 SHA-256 对账

**备份目录**：`backups/E7-D1-20261129T1650Z/`（16 个文件含 `SHA256SUMS`；未覆盖任何历史备份）

| 文件 | 改前（备份，前 8 位） | 改后（前 8 位） | 判定 |
|---|---|---|---|
| `application/domain/ApplicationVersion.java` | `114312ef` | `a8636cb6` | DIFF |
| `application/repository/GenerationClaimRefRepository.java` | `3b04d406` | `50c9d7e5` | DIFF |
| `application/repository/JdbcGenerationClaimRefRepository.java` | `d49e6877` | `a6d54d7a` | DIFF |
| `application/service/ApplicationMaterialStore.java` | `324396dd` | `2aed1e81` | DIFF |
| `application/service/ApplicationService.java` | `7291b83f` | `935253df` | DIFF |
| `application/service/MaterialGenerationService.java` | `836a24a7` | `9aa97b1b` | DIFF |
| `approval/repository/ApprovalRepository.java` | `aa4ad368` | `b5da445d` | DIFF |
| `approval/repository/InMemoryApprovalRepository.java` | `3bbb9e92` | `c24dd87b` | DIFF |
| `approval/repository/JdbcApprovalRepository.java` | `3884ad0e` | `e691f122` | DIFF |
| `approval/repository/JdbcApprovalAuditRepository.java` | `5715088b` | `f836d743` | DIFF |
| `approval/service/ApprovalService.java` | `42fdd534` | `f32511fc` | DIFF |
| `ApplicationVersionCauseTest.java` | `ff52bcfc` | `9308b4fe` | DIFF |
| `RepositoryTenantIsolationTest.java` | `bed978df` | `24db692d` | DIFF |
| `JdbcAdapterSqlContractTest.java` | `fe682ff4` | `766cebde` | DIFF |
| `ApprovalEndpointTest.java` | `d7036474` | `d7036474` | **SAME（本轮未改）** |

**合计：14 DIFF / 1 SAME**（由脚本逐文件比对备份 `SHA256SUMS` 与当前 `sha256sum` 全值得到，
非人工摘录）。上表"改前"值即 E.7-D 结束时的哈希，与 E.7-D 报告三 §五 的"改后"列一致，
说明本阶段起点未被伪造。

**新增文件（无备份基线）**

| 文件 | SHA-256（前 16） |
|---|---|
| `application/repository/ApplicationMaterialRepository.java` | `8a3a83862e4c4e4e` |
| `application/repository/JdbcApplicationMaterialRepository.java` | `21ca54a2584965d7` |
| `application/repository/GenerationClaimRefSaveTest.java` | `487afeb0a2baa3ab` |

### 4.1 `ApprovalEndpointTest` 备份遗漏（如实说明，不补"假基线"）

- E.7-D **未在修改前备份**该文件；本阶段**未修改**它（哈希与 E.7-D 结束时一致），
  因此本轮只创建了**当前版本**的备份（`d7036474`），**不声称**已补回 E.7-D 修改前的状态；
- E.7-D 对该文件的改动已知且有限：+1 用例（`clientCannotForgeApprover`）+1 行 AssertJ import；
  一次中途尝试（@Import `JacksonStrictnessConfig`）因 Fixture 已定义同名 Bean 触发
  `BeanDefinitionOverrideException`，**已完全回滚**。

### 4.2 `MaterialGenerationServiceTest` 备份遗漏（本轮新增登记）

- 本轮为适配 `recordRefs → save` 修改了该文件的 2 处 `@Override` 签名；
- **修改前未单独备份**：`backups/E7-D1-…` 中不含该文件；`backups/E7-D-…` 中的副本是
  `aaab0164`（E.7-D **改动前**的状态，比本轮基线更早），不能当作本轮基线；
- 改动性质：仅方法签名 + 参数类型（`List<GenerationClaimRef>` → `List<NewRef>`），无断言变更；
- 结论：**如实登记遗漏**，不以更早的备份冒充本轮基线。

---

## 五、修改/新增文件总表（本报告范围）

**新增（3）**：`ApplicationMaterialRepository`、`JdbcApplicationMaterialRepository`、`GenerationClaimRefSaveTest`
**修改（14）**：见 §4 表（11 个主代码 + 3 个测试；`MaterialGenerationServiceTest` 另计 1，共 4 个测试文件）
**未改**：V1–V18、`pom.xml`、任何 ADR、任何前端文件、`.env`（不存在）

---

## 六、遗留

- `REFINE` 仍无调用点（不虚构）；
- 生成路径的 `CREATE / REGENERATE` 口径未变；
- JDBC 侧未装配（见报告二 §五）。

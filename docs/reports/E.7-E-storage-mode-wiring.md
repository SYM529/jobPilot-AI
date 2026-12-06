# E.7-E 报告一 — 存储模式接线实施

- 阶段：E.7-E（实际代码实施：JDBC 持久化接线）
- 时间：2026-11-29
- 结论先行：**两种存储模式已可显式切换，默认仍为 memory；JDBC 模式代码接线完成但未验证（无数据库），
  `persistence=in_memory` / `reliable=false` 一字未改。**

---

## 一、修改前基线与工作区

| 项 | 事实 |
|---|---|
| Git | 分支 `main`，**零提交**（`git log` → "does not have any commits yet"），全部文件未跟踪 |
| 起点 | E.7-D1 结束：后端 979 运行 / 931 通过 / 48 跳过；五个 JDBC 适配器**零注解未装配** |
| 配置现状 | `ApplicationConfiguration` 硬编码 `new ApplicationMaterialStore(...)`；`ApprovalConfiguration` 硬编码两个内存实现；**无存储模式属性** |
| 服务依赖 | E.7-D1 已把三个服务改为依赖端口（`ApplicationMaterialRepository` / `ApplicationVersionRepository` / `ApprovalAuditRepository`），但**配置类仍按具体类型装配** → 这才是接线缺口 |
| 事务设施 | Spring Boot 自动配置：`DataSource`（Hikari，`application.yml`）+ `JdbcTemplate` + `DataSourceTransactionManager`；`@Transactional` 由 Boot 的 `TransactionAutoConfiguration` 启用 |
| 迁移 | V1–V18 未执行、未修改（V16/V17/V18 哈希 `b6b98e2d`/`c2dd81bc`/`47b1a6eb` 前后一致） |

**未发现与 E.7-D1 报告不一致的代码**（唯一差异是报告已登记的 `MaterialGenerationServiceTest` 备份遗漏）。

---

## 二、实施 A：存储模式配置

### 2.1 属性

```yaml
app:
  persistence:
    mode: memory      # memory | jdbc
```

- **前缀用 `app.*`**（项目既有约定：`app.auth` / `app.match` / `app.generation`）；
  任务书建议的 `jobpilot.persistence.mode` 语义等价，但混用两套前缀会让配置分裂——已在
  `PersistenceProperties` javadoc 说明该命名决定。
- **默认 `memory`**：`PersistenceProperties.mode` 字段初值 + `@ConditionalOnProperty(matchIfMissing = true)`
  **双重**保证"未配置即内存"。
- **非法值启动失败**：`setMode` 只接受 `memory` / `jdbc`（去空格后比较），其余抛
  `IllegalArgumentException`，绑定阶段即中断，**不静默回退**（与 `app.generation.generator` 同口径）。

### 2.2 Bean 矩阵（每个端口在每种模式下**只有一个**候选）

| 端口 | `memory`（默认） | `jdbc` |
|---|---|---|
| `ApplicationMaterialRepository` | `ApplicationMaterialStore` | `JdbcApplicationMaterialRepository` |
| `ApprovalRepository` | `InMemoryApprovalRepository` | `JdbcApprovalRepository` |
| `ApprovalAuditRepository` | `ApprovalAuditLog` | `JdbcApprovalAuditRepository` |
| `ClaimAuditLog`（既有，不在本阶段范围） | `JdbcClaimAuditLog`（`@Repository`，始终 JDBC） | 同左 |

装配集中在**一个新类** `PersistenceConfiguration`（`@ConditionalOnProperty` 成对互斥），
不散落在业务配置里；`ApplicationConfiguration` / `ApprovalConfiguration` 只创建服务，参数类型为端口。

### 2.3 失败语义

| 场景 | 行为 | 证据 |
|---|---|---|
| 未配置 mode | 内存三件套 | `defaultModeWiresMemoryOnly` |
| `mode=memory` | 内存三件套；JDBC 适配器**不注册** | `explicitMemoryModeWiresMemoryOnly` |
| `mode=jdbc` + 有 `JdbcTemplate` | JDBC 三件套；内存实现**不注册** | `jdbcModeWiresJdbcOnly` |
| `mode=mysql`（未知） | **启动失败**（`IllegalArgumentException`，消息含允许取值） | `invalidModeFailsFast` |
| `mode=jdbc` 缺 `JdbcTemplate` | **启动失败**（`NoSuchBeanDefinitionException: JdbcTemplate`），不回退内存 | `jdbcModeWithoutJdbcTemplateFails` |

**不硬编码凭据**：`application.yml` 的 DataSource 仍用 `${DB_USER}`/`${DB_PASSWORD}`（无默认值）；
本阶段未创建/修改 `.env`。

---

## 三、实施 B：Repository 正式接线

### 3.1 改动

| 文件 | 改动 |
|---|---|
| `config/PersistenceConfiguration`（新） | 6 个 `@Bean`（3 内存 / 3 JDBC），成对 `@ConditionalOnProperty` |
| `config/PersistenceProperties`（新） | `app.persistence.mode`，严格二值、默认 memory |
| `application/config/ApplicationConfiguration` | 删除 `applicationMaterialStore()` Bean；`materialGenerationService` / `applicationService` 参数改为 `ApplicationMaterialRepository` |
| `approval/config/ApprovalConfiguration` | 删除 `approvalRepository()` / `approvalAuditLog()` Bean；`approvalService` 参数改为 `ApprovalRepository` + `ApprovalAuditRepository`，版本侧改为 `ApplicationVersionRepository` |
| `application/service/ApplicationService` | 构造器参数 `ApplicationMaterialStore` → `ApplicationMaterialRepository`（E.7-D1 遗漏的一处），javadoc 同步 |
| `application/repository/JdbcApplicationMaterialRepository` | `save` / `removeVersion` 加 `@Transactional`（见报告二 §2） |
| `resources/application.yml` | 显式写出 `app.persistence.mode: memory` + 注释说明两种模式 |

### 3.2 三个服务的实际依赖类型（核验结果）

| 服务 | 依赖的存储类型 | 是否含模式分支 |
|---|---|---|
| `ApplicationService` | `ApplicationMaterialRepository`（组合端口） | **无**（`grep persistence.mode` 仅命中 javadoc） |
| `MaterialGenerationService` | `ApplicationMaterialRepository` | **无** |
| `ApprovalService` | `ApprovalRepository` + `ApprovalAuditRepository` + `ApplicationVersionRepository` | **无** |

`PersistenceModeWiringTest.servicesDependOnPortsOnly` 用反射断言：三个服务的**任何**构造参数
都不得是 `ApplicationMaterialStore` / `InMemoryApprovalRepository` / `Jdbc*Repository` 等具体类。

### 3.3 无隐藏内存路径

```
grep -rn "new ApplicationMaterialStore(|new InMemoryApprovalRepository(|new Jdbc*Repository("  server/src/main/java
→ 仅命中 config/PersistenceConfiguration.java（5 处）
```

业务层与服务层**不存在** `new` 存储实现、不存在按 mode 分支的读写、不存在"内存兜底"旁路。
Factory 只在一处，切换只改一行属性。

### 3.4 HTTP 契约未变

- 响应结构与字段**零改动**（Controller 未改）；
- 审批响应头仍为 `X-JobPilot-Approval-Persistence: in_memory`、`X-JobPilot-Approval-Reliable: false`
  （`ApprovalReliabilityHeaderFilter` 未改）；
- 响应体 `persistence=in_memory`、`reliable=false` 仍在（`ApprovalController` L167-168 未改）。

---

## 四、DataSource 与事务管理器关系

```
application.yml → spring.datasource (HikariDataSource, DB_* 环境变量)
        │
        ├── Boot 自动配置 JdbcTemplate（单例）
        │        ├── JdbcApplicationVersionRepository
        │        ├── JdbcGenerationClaimRefRepository
        │        │      └── 由 JdbcApplicationMaterialRepository 内部 new（同一 JdbcTemplate 实例）
        │        ├── JdbcApprovalRepository
        │        ├── JdbcApprovalAuditRepository
        │        └── JdbcClaimAuditLog（既有）
        │
        └── Boot 自动配置 DataSourceTransactionManager（单一 DataSource → 单一事务管理器）
                 └── @Transactional（ApprovalService / Jdbc*Repository / JdbcApplicationMaterialRepository）
                         └── JdbcTemplate 通过 DataSourceUtils 取同一连接 → 参与同一事务
```

**这是"静态可证"的部分**：单一 `DataSource` 自动配置 + `JdbcTemplate` 使用 `DataSourceUtils`
是 Spring 的既定契约；`PersistenceModeWiringTest.jdbcModeWiresJdbcOnly` 断言上下文中
`JdbcTemplate` **只有一个** Bean（审批与审计共用）。

**不能静态证明的部分**（见报告二 §5）：真实连接上的锁等待、提交/回滚、跨实例隔离。

---

## 五、JDBC 字段映射（复核，未改动 DDL）

| 表 | 关键列 | Java 映射 | 结论 |
|---|---|---|---|
| V16 `application_versions` | `id` AI / `version_no` INT / `kind` ENUM / `content_json` JSON / `content_hash` CHAR(64) / `cause` ENUM / `generator` VARCHAR(64) NULL / `created_at` DATETIME | `long` / `int` / `ApplicationVersionKind` / `{"text":…}` / `String` / `ApplicationVersionCause` / `String`（可空，≤64） | 一致 |
| V17 `generation_claim_refs` | `id` AI / `bullet_index` INT / `claim_id` VARCHAR(64) / `evidence_id` VARCHAR(64) NULL / `claim_role` ENUM | generated key 回填 | 一致（第 5 列可空语义 = 陈述类无锚点） |
| V18 `approvals` | `approved_by` BIGINT NULL / `approved_at` NOT NULL / `consumed_at`/`expires_at` NULL / `status` ENUM(5) / `content_hash` CHAR(64) | `Long`（`getLong` + `wasNull`）/ `Instant` / `Instant` 可空 / 3 值实现 | 一致 |
| V12 `action_logs` | `entity_type` VARCHAR(32) / `entity_id` BIGINT / `after_json` JSON NULL | `"approval"` / `long` / `{"reason":…}` | 一致（Q-20 = BIGINT） |

时间：`Timestamp.from(instant)`，依赖连接参数 `connectionTimeZone=SERVER`（服务器 UTC）——
真实时区往返 **BLOCKED**。DDL **零修改**。

---

## 六、备份与 SHA-256

**备份目录**：`backups/E7-E-20261129T1705Z/`（4 个主文件 + 1 个测试 + `SHA256SUMS`，共 6 个条目）

| 文件 | 改前 | 改后 | 判定 |
|---|---|---|---|
| `application/config/ApplicationConfiguration.java` | `bb4635e8` | `e0bcd9a0` | DIFF |
| `approval/config/ApprovalConfiguration.java` | `6d1cbd19` | `47a07aaa` | DIFF |
| `application/repository/JdbcApplicationMaterialRepository.java` | `21ca54a2` | `3cf4edad` | DIFF |
| `resources/application.yml` | `0aa19a99` | `4eb0a647` | DIFF |
| `ApprovalEndpointTest.java`（备份用） | `d7036474` | `d7036474` | **SAME（未改）** |
| `application/service/ApplicationService.java` | **未备份（遗漏）** | `e6f82e87` | — |

**新增文件（无备份基线）**

| 文件 | SHA-256（前 16） |
|---|---|
| `config/PersistenceProperties.java` | `4734da6fc63394f4` |
| `config/PersistenceConfiguration.java` | `e1a7f679dbf8f868` |
| `test/config/PersistenceModeWiringTest.java` | `1e0afa132f6399d6` |

**备份遗漏（如实登记，不补假基线）**：`ApplicationService.java` 本轮修改前未备份。
改动只有两处：构造参数类型 `ApplicationMaterialStore` → `ApplicationMaterialRepository`、
一行 javadoc 措辞；前置状态哈希为 `935253df`（E.7-D1 报告记录），当前 `e6f82e87`。
不以更早的备份冒充本轮基线。

---

## 七、已知边界（不隐瞒）

1. **`memory` 模式不是"无数据库"模式**：`applications`（V15）、`claims`（V13）、`jobs` 等
   自 E.6/E.4 起就是 JDBC 实现；`ClaimAuditLog` 自 E.4-D 起即为 `@Repository JdbcClaimAuditLog`。
   本阶段只隔离了"材料版本 / 引用 / 审批 / 审批审计"四类数据。**未改 claim 审计行为**
   （任务书 B 明确允许保持现状），故 requirement "无库环境不触发 JDBC 连接"只在
   **本阶段新增的适配器**范围内成立——应用整体仍依赖数据库（既有 fail-fast）。
2. **JDBC 模式未验证**：迁移未执行、无数据库，装配成功≠可用。审批 API 仍标注 `in_memory`，
   这是刻意的：**不得**据装配成功声称可靠持久化。
3. **`persistence=in_memory` 在 jdbc 模式下也是固定值**：属于"未验证即不宣称"的保守取值，
   待真实联调通过后由单独阶段修改（本阶段明令禁止）。

---

## 八、Git 工作区

```
分支：main        提交：无        已跟踪文件：0
git status --short：全部未跟踪（?? ai/ docs/ server/ web/ …）
backups/：已被 .gitignore 忽略，未入库
```

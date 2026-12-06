# ADR-003 数据库版本：MySQL 8.4.13 LTS

- Status: Accepted
- Date: 2026-11-23
- Scope: **阶段 D 冻结技术栈的唯一例外**（MySQL 8.0 线 → 8.4 LTS）
- Related: ADR-001（Spring Boot 4.1.3）、ADR-002（user_sessions / 时间基准）
- Supersedes: 无

## 1. Context

冻结设计要求 **`MySQL >= 8.0.16`**（`phase-d-tech-stack.md` §1.2；`phase-d-database-design.md` 文首与通用约定），
并说明 **8.0.16 是 CHECK 约束被真正强制执行的最低版本**——本设计多处依赖 CHECK
（`evidence_type` 与 `resume_version_id` / `confirmation_log_id` / `doc_key` 的联动、禁止 Evidence 自指等），
低于该版本 CHECK 被静默忽略，约束失效。

同时，冻结文档在镜像层面写有"建议 `mysql:8.0.36` 或更新补丁版（仍属 MySQL 8.x，不升级到 MySQL 9）"
（`phase-d-tech-stack.md` L38；`phase-d-mvp-roadmap.md` L65）。

8.0 分支已进入末期维护；**8.4 为 LTS 分支**，支持周期显著更长。为避免在项目周期内被迫跨大版本迁移，
项目所有者批准在 8.4 LTS 线上固定版本。

## 2. Decision

统一使用 **`mysql:8.4.13`**（发布日期 **2026-10-20**，8.4 LTS 分支）。

- 这是对阶段 D 冻结技术栈的**唯一例外**（与 ADR-001 的 Spring Boot 例外并列，互不重叠）。
- **不修改六份冻结设计正文**；本 ADR 为该例外的唯一依据，并**替代**上述"`mysql:8.0.36`"镜像建议。
- **业务语义、字段、约束设计一律不变**：18 张 MVP 表（17 + ADR-002 的 `user_sessions`）、
  字段类型、复合外键、生成列唯一索引、CHECK 约束、字符集声明全部保持原样。
- 8.4.13 满足原设计的 `>= 8.0.16` 前提（CHECK 强制执行），故 CHECK 相关设计不受影响。

## 3. 版本断言（禁止字符串比较）

```
version = SELECT VERSION()                 -- 可能形如 "8.4.13" 或 "8.4.13-log"
m = 正则 ^(\d+)\.(\d+)\.(\d+) 提取 → (major, minor, patch) 整数元组
通过条件：major == 8 && minor == 4 && patch >= 13
否则：启动失败（fail-fast），日志打印实际版本与期望区间
```

- **禁止** `startsWith` / `compareTo` / `equals` 等字符串判定——`8.10.0` 会被误判为小于 `8.4.0`。
- **禁止**放宽为 `>= (8,4,0)` 或 `major >= 8`——那会接受未评估的 8.5 / 9.x / 未来主版本。
- **主版本或次版本变更必须新建 ADR 重新评估**；不得在代码中放宽断言绕过。
- 该断言是**启动门**，任何环境（本地 / CI / 容器）一律生效，不得用 profile 关闭。

**E.1 双向负例（必须验证）**：`8.4.12` 与 `8.3.9` **均须启动失败**（补丁不足 / 分支不符）。

## 4. 认证插件与安全

| 项 | 要求 |
|---|---|
| 认证插件 | 统一 **`caching_sha2_password`**（8.4 默认） |
| `mysql_native_password` | **默认禁用**；**禁止**以 `--mysql-native-password=ON` 兼容旧客户端 |
| 驱动 | `com.mysql:mysql-connector-j`（版本由 ADR-001 的 BOM 管理），支持 caching_sha2 |
| 开发连接 | 非 TLS 本地连接需 `allowPublicKeyRetrieval=true`；**生产环境不得依赖该参数** |
| TLS | 8.4 仅支持 TLS 1.2 / 1.3，弱套件已移除；**本项目的"是否强制应用 ↔ DB TLS"标记为【待决策】**，不在本 ADR 中写成已批准 |
| 旧语法 | `START SLAVE` 等已移除语法本项目未使用，无迁移影响 |

## 5. 服务器时区：固定 UTC（+00:00）

> 该约束与 **ADR-002 §4 的时间基准直接绑定**：ADR-002 规定所有判定以数据库 `NOW(3)` / `db_now`
> 为准，JDBC 使用 `connectionTimeZone=SERVER`。若服务器时区在不同环境漂移，`db_now` 语义即不可比。

1. **Docker Compose 显式配置**：MySQL 服务启动参数加入 `--default-time-zone=+00:00`。
   **不得**依赖镜像默认值或宿主机时区。
2. **JDBC 保持** `connectionTimeZone=SERVER`（或等价 `serverTimezone`），与时区固定策略配套。
3. **E.1 集成测试必须检查**：
   - `SELECT @@global.time_zone, @@session.time_zone`（全局与会话）；
   - **且必须验证"应用实际使用的 JDBC 连接会话"的时区**——即通过应用自身的连接池取一条连接执行
     `SELECT @@session.time_zone`，**不得只检查容器内 `mysql` 客户端的全局配置**（容器全局正确
     不代表应用会话正确）。
4. **期望值必须是字面 `+00:00`**：`@@global.time_zone` 与 `@@session.time_zone` 均须为 `+00:00`。
   **不允许以 `SYSTEM` 代替**——即使镜像或宿主机的 `system_time_zone` 恰为 UTC 也不行：
   `SYSTEM` 的取值随宿主机漂移，无法作为跨环境可比的基准，返回 `SYSTEM` 一律判定失败。
5. **不修改 ADR-002 已冻结的 `DATETIME` 字段精度与 Token 生命周期**（30 天滑动 / 90 天 family 上限 /
   10 秒窗口）；本 ADR 只负责"服务器时区单一化"。

## 6. 字符集与排序规则

- **服务器默认字符集采用 `utf8mb4`**（与 8.4 默认一致），避免依赖客户端/镜像差异。
- **冻结设计中已显式声明的字段级字符集与排序规则保持原样、不得改变**，例如：
  - 业务 ID：`VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin`（`claims.claim_id`、
    `claim_evidence.evidence_id` 等，见 `phase-d-database-design.md` L235 / L340）；
  - ADR-002 的 `family_id` / `refresh_token_hash` / `user_agent_hash` / `ip_hash`：
    `CHARACTER SET ascii COLLATE ascii_bin`。
- 原则：**DDL 显式声明优先于服务器默认**；不得因修改服务器默认而回退已显式声明的列。

## 7. 服务端参数原则（不擅自覆盖）

| 参数类 | 原则 |
|---|---|
| InnoDB 默认值（buffer pool / IO capacity / log buffer 等） | **不强制覆盖**。8.4 已调整其默认值；E.1 先**实测并记录**实际生效值（`SHOW VARIABLES`），**仅在压测证明必要时**调整，且调整须**独立 ADR** 说明依据与回退方案 |
| `sql_mode` | **不新增强制约束**；沿用 8.4 默认（含严格模式），不在本 ADR 中追加自定义模式 |
| `baseline.md` | **暂不创建**；后续依据 E.1 实测情况决定是否沉淀为文档 |
| 连接数 / 慢日志 / 审计插件 | 本 ADR 不规定；属部署期运维配置 |

## 8. E.1 兼容性验证清单（在真实 8.4.13 上执行）

| # | 验证项 | 通过标准 |
|---|---|---|
| 1 | 版本断言 | `8.4.13` 通过；`8.4.12`、`8.3.9` 均启动失败 |
| 2 | 认证插件 | `SELECT plugin FROM mysql.user WHERE user='jp'` → `caching_sha2_password`；无 `mysql_native_password` 用户 |
| 3 | JDBC 连通 | 应用可连接；无 `Public Key Retrieval is not allowed` |
| 4 | 服务器时区（全局/会话） | `@@global.time_zone` 与 `@@session.time_zone` **均为字面 `+00:00`**；返回 `SYSTEM` 判定失败 |
| 5 | **应用连接时区** | 经应用连接池取连接执行 `SELECT @@session.time_zone`，**必须为字面 `+00:00`，不得为 `SYSTEM`**（**非容器客户端检查**） |
| 6 | Flyway 12 + `flyway-mysql` | 18 张表迁移成功；`flyway_schema_history` 正常 |
| 7 | 复合外键（family 域） | `SHOW CREATE TABLE claim_evidence` 中 3 条复合 FK 存在；跨 family / 跨用户插入被拒 |
| 8 | 自引用外键 | `user_sessions.(user_id, family_id, rotated_from_id)` FK 建成；跨 family 指向被拒 |
| 9 | 生成列 + 唯一索引 | 同岗位同字段插入两条 `is_current=1` → 第二条 DuplicateKey |
| 10 | CHECK 生效 | 违规插入（如 `user_statement` 缺 `confirmation_log_id`）被拒，证明 CHECK 真执行 |
| 11 | 字符集/排序规则 | 业务 ID 列 `ascii / ascii_bin`；其余 `utf8mb4`（与冻结 DDL 一致） |
| 12 | 事务与行锁 | 双线程 `FOR UPDATE` 消费审批 → 仅一方成功，无死锁 |
| 13 | DATETIME 精度 | 时间列按冻结设计为秒级；`NOW(3)` 仅作比较基准（ADR-002 已冻结，不改） |

## 9. Rollback

**不自动回退。**

若 E.1 迁移验证发现 8.4 阻塞：**暂停实施 → 记录真实错误（完整报错与失败 DDL）→ 评估仍受支持的
MySQL LTS 分支 → 由项目所有者批准 → 形成新 ADR**。

**不得**自动回退到未经批准的版本，也不得通过放宽版本断言绕过。

## 10. Consequences

- 镜像统一为 `mysql:8.4.13`；替代冻结文档中"建议 `mysql:8.0.36`"的表述（**不改冻结正文**）。
- 连接必须使用 caching_sha2 兼容驱动；生产不得依赖 `allowPublicKeyRetrieval`。
- 服务器时区固定 UTC 后，ADR-002 的 `db_now` / `NOW(3)` 跨环境可比；应用侧不得用 JVM 时钟替代。
- 字符集默认 `utf8mb4` 不改变任何已显式声明的列定义。
- 不改变业务语义、表数量（18 / B7 / C3）、Sprint 划分与安全边界。

## 11. Alternatives

| 方案 | 否决理由 |
|---|---|
| `mysql:8.0.36`（冻结文档建议值） | 8.0 分支末期维护，项目周期内容易被迫跨大版本迁移 |
| 8.4.0 ~ 8.4.12 | 补丁不足，已由版本断言排除 |
| MySQL 9.x | 未评估，且冻结设计明确"不升级到 MySQL 9" |

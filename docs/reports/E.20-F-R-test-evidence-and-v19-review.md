# E.20-F-R：测试证据复核与 V19 迁移提案审查

## F. 最终状态（置于最前）

**PASS（测试证据核验）/ PARTIAL（V19 提案——完整，但含 2 处模型差异需裁决后补齐）**

本阶段未创建 V19、未执行 SQL、未连 MySQL、未操作 Docker、未修改业务代码、未 Git commit。

---

## A. 测试结果（本轮实测，非沿用历史）

### A.0 必须先承认的上一轮统计错误

上一轮报告的"模块回归 271/271"**统计有误**：汇总脚本用 `glob("TEST-*.xml")` 扫描了整个 `target/surefire-reports/` 目录，而该目录当时混着**三轮执行的 25 个 XML**（20:20-21 的 10 个 JDBC 真库报告、21:02/21:21/21:42 各阶段报告）。上轮命令实际只执行了 5 个测试类，10 个 JDBC 报告是 E.19-B2-S1-R-D 的残留，不应计入。本报告 §A 全部以本轮独立执行为准，作废 271/271 口径。

### A.1 报告目录方案

- 原计划用 `-Dsurefire.reportsDirectory=target/e20-f-r-surefire-reports` 命令行参数——**实测无效**（报告仍写入默认目录，pom.xml L132 的 `<configuration>` 只有 argLine，未设 reportsDirectory，原因未深究）。
- 改用零代码修改方案：`mv target/surefire-reports target/surefire-reports-archive-20261204T1420`（25 个历史 XML **移动归档，未删除**），新建空目录后重跑。本轮报告目录 = `target/surefire-reports/`（内容 100% 为本轮生成）。

### A.2 执行记录

| 轮次 | 命令 | 退出码 | 结果 |
|---|---|---|---|
| 第一轮 | `./mvnw -Dtest=ClaimReviewServiceTest -DfailIfNoTests=false test` | 0 | **18 tests / 18 PASS / 0 FAIL / 0 ERROR / 0 SKIP** |
| 第二轮（全量） | `./mvnw -Dtest='!Jdbc*RepositoryTest,!VersionLimitJdbcIntegrationTest,!MaterialGenerationJdbcIntegrationTest,!ApprovalJdbcConcurrencyIntegrationTest' -DfailIfNoTests=false test` | 0，32s | **1185 tests / 1183 PASS / 0 FAIL / 0 ERROR / 2 SKIP** |

第二轮覆盖 **100 个测试类**（全仓 110 − 10 个 JDBC 集成类），每个类的 Surefire XML 均由本轮生成（时间戳 2026-12-04 14:21 前后），无一混入历史。

### A.3 SKIPPED 逐项核验（2 项，均按设计跳过，不是漏测）

| 用例 | 跳过证据 |
|---|---|
| `JobPilotApplicationTests.contextLoads` | `assumeTrue(JOBPILOT_RUN_STARTUP_TEST)`：需真实 MySQL 8.4.13（UTC/utf8mb4）+ 环境门控，本轮授权不连库 → **BLOCKED 性质** |
| `AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess` | 代码注释明示：替身无法注入数据库故障，单测级覆盖在 `AuthServiceTest.repositoryFailure_neverReturnsSuccess`，HTTP 500 兜底在 `GlobalExceptionHandlerTest` → **按设计 NOT_RUN** |

### A.4 BLOCKED：10 个 JDBC 集成类

`Jdbc*RepositoryTest`（8 个）+ `VersionLimitJdbcIntegrationTest` + `MaterialGenerationJdbcIntegrationTest` + `ApprovalJdbcConcurrencyIntegrationTest`（约 77 例）需真实 MySQL 3308。本轮授权禁止连库 → **BLOCKED**，计入方式：从本轮统计中排除并如实登记，未混入 PASS。

**测试证据核验结论：PASS。**

---

## B. V19 完整提案（草案，未执行、未创建）

### B.0 设计原则

全部沿用 V13–V18 已确立的既有模式（本仓惯例，不发明新机制）：

| 模式 | 出处 | V19 应用 |
|---|---|---|
| 复合外键实现租户隔离 | V18 `fk_approvals_user_app_version (user_id, application_id, application_version_id)` | 所有跨表引用一律带 `user_id` |
| 业务 id 用 `VARCHAR(64) ascii_bin` | V13 claims | `claim_family_id` / `claim_id` 同款 |
| 状态列用 ENUM 严格取值 | V18 approvals.status 五值 | 复核状态三值 |
| 可空审批人 FK → users(id) | V18 `approved_by` | `reviewed_by` 同款 |
| 父表先建供复合 FK 的 user-row 唯一键 | V13 `uk_claims_user_row` / V15 `uk_applications_user_row` / V16 `uk_appver_user_app_row` | tasks 自身也要建 `uk_review_user_row (user_id, id)` 供 records 引用 |

### B.1 `claim_review_tasks`

```sql
-- ========== 提案草案（未执行）==========
CREATE TABLE claim_review_tasks (
    id                        BIGINT      NOT NULL AUTO_INCREMENT,
    user_id                   BIGINT      NOT NULL,
    claim_family_id           VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 被材料引用、需要复核的事实版本（任务绑定对象）
    referenced_claim_id       VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    referenced_claim_version_no INT       NOT NULL,
    -- 发起复核时该族的当前版本快照（裁决项 E-2，见 §E；当前模型暂缺，见 §D）
    trigger_claim_id          VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    trigger_claim_version_no  INT         NOT NULL,
    application_id            BIGINT      NOT NULL,
    application_version_id    BIGINT      NOT NULL,
    material_version_no       INT         NOT NULL,
    status                    ENUM('pending','reviewed','needs_update') NOT NULL DEFAULT 'pending',
    note                      VARCHAR(1000) NULL,
    reviewed_by               BIGINT      NULL,
    reviewed_at               DATETIME    NULL,
    revision                  INT         NOT NULL DEFAULT 0,
    created_at                DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP
                                          ON UPDATE CURRENT_TIMESTAMP,
    -- E.20-F 生成列：仅待复核任务参与"同用户+同族+同材料版本"唯一性
    active_family             VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin
                              GENERATED ALWAYS AS (
                                  IF(status = 'pending', claim_family_id, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_review_user_row (user_id, id),
    UNIQUE KEY uk_review_active (user_id, active_family, application_version_id),
    KEY idx_user_status (user_id, status),
    KEY idx_user_family (user_id, claim_family_id),
    CONSTRAINT fk_review_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id),
    CONSTRAINT fk_review_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_review_user_claim
        FOREIGN KEY (user_id, referenced_claim_id) REFERENCES claims (user_id, claim_id),
    -- claimId 必须属于声明的 family（库级强制，V13 uk_claims_user_claim_family 支撑）
    CONSTRAINT fk_review_user_claim_family
        FOREIGN KEY (user_id, referenced_claim_id, claim_family_id)
        REFERENCES claims (user_id, claim_id, claim_family_id),
    CONSTRAINT fk_review_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### B.2 `claim_review_records`

```sql
-- ========== 提案草案（未执行）==========
CREATE TABLE claim_review_records (
    id           BIGINT   NOT NULL AUTO_INCREMENT,
    user_id      BIGINT   NOT NULL,
    task_id      BIGINT   NOT NULL,
    revision     INT      NOT NULL,
    status       ENUM('reviewed','needs_update') NOT NULL,
    note         VARCHAR(1000) NULL,
    reviewed_by  BIGINT   NOT NULL,
    created_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 同一任务同一 revision 只能有一条记录（并发兜底，见 §C.2）
    UNIQUE KEY uk_record_task_revision (task_id, revision),
    KEY idx_task_id (task_id, id),
    -- 记录只能引用同一用户的任务（复合外键，任务书 §四.C 要求）
    CONSTRAINT fk_record_user_task
        FOREIGN KEY (user_id, task_id) REFERENCES claim_review_tasks (user_id, id),
    CONSTRAINT fk_record_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### B.3 MySQL 8.4 生成列唯一索引（"仅待复核唯一"）

- **表达式**：`IF(status='pending', claim_family_id, NULL)`（STORED 生成列）。
- **NULL 行为**：MySQL 唯一索引对多个 NULL 视为互不冲突（NULL ≠ NULL），因此 `reviewed` / `needs_update` 行的 `active_family` 为 NULL，**不占唯一名额**——正确实现"只有 pending 参与判重"。
- **状态改变即释放**：UPDATE status 后该行 `active_family` 自动变 NULL，唯一名额即刻释放，下一个同目标 pending 任务可插入（无需任何清理动作）。
- **并发插入冲突**：两个并发 INSERT 相同 `(user_id, family, version)` 且均 pending → 第二个触发 1062 Duplicate entry；JDBC 实现捕获 `DuplicateKeyException` 映射为既有 `CLAIM_REVIEW_ALREADY_OPEN(40912)`。
- **MySQL 8.4 兼容性**：STORED 生成列 + 唯一索引是 MySQL 5.7+ 标准能力，8.4 完全支持。**不是** PostgreSQL 部分索引语法。

### B.4 业务问题逐项回答（任务书 §四.A.1–6）

1. **一个材料版本引用多个 Claim family**：`generation_claim_refs` 每行一个 `(version_id, bullet, claim_id)`；发起复核时按引用行展开，每个 family 一条任务（V.20-E 的影响面查询已按 family 聚合，创建入口按行遍历即可）。
2. **同一复核对象的唯一身份**：`(user_id, claim_family_id, application_version_id)` 的 pending 状态行（`uk_review_active`）。
3. **待复核唯一约束字段组合**：`(user_id, active_family, application_version_id)`，见 §B.3。
4. **reviewed / needs_update 后可否再次发起**：可以。两者 `isOpen()=false`，释放唯一名额；新一轮是新任务行、新 revision 从 0 开始（测试 `createNewRoundAfterSubmission` 已验证此语义）。
5. **新任务与历史任务区分**：不软删。历史任务 = `status != 'pending'` 的行，`findOpen` 只查 pending；列表可按 status 过滤；records 表完整保留各轮提交。
6. **是否软删除**：**不需要**。任务生命周期由 status 表达（pending → reviewed/needs_update 终态），历史价值由 records 承载；claims 的软删除（V13 `deleted_at`）不影响 tasks/records 的引用完整性（外键指向行，行不会被物理删除）。

---

## C. 并发与事务（任务书 §四.D 七场景）

事务边界统一原则：**JDBC 实现中"任务更新 + 记录追加"在同一事务**（任务书 §四.B.3 硬要求）；内存实现以 `synchronized` + revision 比较等价。

| # | 场景 | 机制 |
|---|---|---|
| 1 | 并发创建相同任务 | `uk_review_active` 数据库层兜底：第二个 INSERT 1062 → 40912。无应用层判重窗口（判重查询+插入在唯一键面前只是优化） |
| 2 | 并发提交复核结论 | 条件更新 `UPDATE … WHERE id=? AND user_id=? AND revision=?`；受影响 0 行 → 重读重试（服务层已实现，最多 3 次）→ 仍冲突抛 `CLAIM_STATE_CONFLICT` |
| 3 | revision 乐观锁冲突 | 同上；records 的 `uk_record_task_revision` 二次兜底——即使两个事务同时过了条件更新，第二条 record INSERT 必撞唯一键回滚 |
| 4 | 任务更新成功但记录插入失败 | 同一事务 → 整体回滚（JDBC 实现 `@Transactional`；内存实现 submit() 是一个 synchronized 方法，天然原子） |
| 5 | 记录插入成功但任务更新失败 | 不可能发生：先 UPDATE 后 INSERT，同事务，UPDATE 失败则 INSERT 根本不执行 |
| 6 | 重复提交同一请求 | 语义 = **追加新历史记录**（revision+2），非幂等去重——这是业务选择：每次提交都是用户的新结论；与 §B.4.4"可再发起"一致。API 层无幂等键，前端提交后禁用按钮即可 |
| 7 | needs_update 后再次复核 | 任务已终态 → 可创建新任务（新行）；旧任务的 records 保留不动 |

**锁定策略**：依赖 InnoDB 行锁 + 条件更新（乐观锁），不引入 `SELECT … FOR UPDATE`（当前并发度不需要）；唯一键是最终一致性兜底。

---

## D. 模型 ↔ 提案一致性核对（逐文件）

### D.1 一致项

| 对照 | 结果 |
|---|---|
| `ClaimReviewTask` 15 字段 ↔ tasks 表 | 除 §D.2 差异外逐一可落库；`note<=1000`、`revision>=0`、业务 id ASCII≤64 与列宽一致 |
| `ClaimReviewRecord` ↔ records 表 | 除 `revision` 缺失（§D.2）外一致 |
| `InMemoryClaimReviewRepository` 判重/乐观锁 ↔ 唯一键/条件更新 | 语义逐条对齐（javadoc 已自证） |
| 错误码覆盖 | 重复 40912 ✓、不存在/跨用户 40412 ✓、族不匹配 40001 ✓、乐观锁耗尽复用既有 `CLAIM_STATE_CONFLICT` ✓ |
| `ReviewConfiguration` fail-closed | jdbc 模式不装配 → 迁移落地后新增装配即可，旧请求 404 行为安全 |

### D.2 差异清单（不擅自改码，待裁决）

| # | 差异 | 影响 | 建议 |
|---|---|---|---|
| D-1 | 任务书 §四.A 要求区分 `trigger_claim_id`（发起时族当前版本）与 `referenced_claim_id`（材料引用版本）；**当前 `ClaimReviewTask` 只有后者**（claimId + claimVersionNo） | 无法保留"发起时看到什么"的快照：若复核期间事实族又更新，历史任务看不出当时的分类依据；E.20-E 的当前/旧分组是查询时实时算的，不落库 | V19 加 `trigger_claim_id` + `trigger_claim_version_no` 两列（FK 同 claims），模型加 2 字段；**或**裁决"不需要快照、实时计算足够"，表里去掉这两列（推荐后者：与 E.20-E 实时口径一致，避免第二套状态） |
| D-2 | 任务书 §四.B 要求记录带"对应 revision"；**当前 `ClaimReviewRecord` 无 revision 字段** | 无法从单条记录定位它对应任务的第几次变更；records 的 `uk_record_task_revision` 防重约束无处落地 | records 加 `revision INT NOT NULL` + 唯一键；领域模型 `ClaimReviewRecord` 加字段；服务层 submit 时写入 current.revision()+1 |
| D-3 | `ClaimReviewRepository.appendRecord` 服务层**未使用**（仅测试直接调用） | 端口冗余；JDBC 实现可省略 | 保留但 javadoc 标注"测试专用"，或直接从端口删除（推荐删除，submit() 已内含追加） |
| D-3 附 | `clear()` 端口 | 仅测试替身用，javadoc 已注明 JDBC 不提供 | 无需处理 |

### D.3 API 层检查

`CreateCommand(familyId, claimId, applicationId, applicationVersionId)` 已含全部必填；`TaskView`/`RecordView` 字段与模型一一对应；若采纳 D-1/D-2，DTO 需同步加字段——当前**无缺失导致的不可实现项**。

---

## E. 待用户裁决事项（独立列出）

| # | 事项 | 选项 |
|---|---|---|
| U-1 | **是否批准 V19 迁移**（两张表 §B.1/§B.2，未执行未创建） | 批准 → 授权创建 V19 文件（仍不执行 SQL，执行另行授权）；不批 → 复核工作流停留在 memory 模式（重启丢失） |
| U-2 | tasks 表是否加 `trigger_claim_*` 两列（差异 D-1） | 加（快照留痕）／不加（与 E.20-E 实时口径一致，推荐） |
| U-3 | records 表是否加 `revision` 列（差异 D-2） | 加（推荐——并发防重 + 追溯都要它）／不加（放弃库级防重兜底） |
| U-4 | `appendRecord` 端口是否删除（差异 D-3） | 删（推荐）／保留标注测试专用 |
| U-5 | 重复提交语义确认为"追加新记录、非幂等" | 确认现语义 / 要求幂等键 |

---

## 附录：执行命令与状态汇总

| 项 | 状态 |
|---|---|
| 测试证据重新核验 | **PASS**（1185/1183 + 2 按设计跳过；18/18 review；残留混入问题已修正并归档） |
| V19 提案完整性 | **完整**（两张表 DDL 草案、唯一约束、复合外键、生成列、并发、回滚） |
| 模型一致性 | **PARTIAL**（2 处差异 U-2/U-3 待裁决） |
| 创建 V19 / 执行 SQL / 连 MySQL / Docker / commit | **全部未执行**（0 commits，未跟踪 620→621 仅本报告） |

回滚要点（§四.F）：纯新增两表，无破坏性 DDL；MySQL 8.4 DDL 隐式提交不可事务回滚，失败需人工检查部分创建（先 `DROP TABLE claim_review_records` 再 `claim_review_tasks`）；若上线后回滚，须先 `mysqldump` 两表防用户数据丢失；新表对既有代码零影响（jdbc 模式当前不装配复核 Bean）。

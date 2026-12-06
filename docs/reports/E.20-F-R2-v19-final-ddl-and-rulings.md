# E.20-F-R2：V19 最终裁决材料

**性质：纯设计文档。零代码修改、零文件修改（除本报告）、未创建 V19、未执行 SQL、未连 MySQL、未操作 Docker、0 commits。**

已接受的裁决输入：D-1 不加 trigger 快照列（✓ 已按此更新 DDL）；D-2 record 加 revision（✓ 已纳入 DDL 与模型修订方案）；D-3 appendRecord 暂不删、两方案待裁决；U-5 幂等需四场景分析。

---

## 一、D-1 裁决落地：referenced_claim 的确定与 E.20-E 口径

### 1.1 任务创建时 referenced_claim 如何确定（服务端回查，不信客户端）

`ClaimReviewService.create()` 四步校验链（实测代码 L150-185）：

| 步骤 | 校验 | 失败码 | referenced 版本从哪来 |
|---|---|---|---|
| 1 | `claims.claimTrace(userId, [claimId])` 回查真实行 → 比对 `claim.claimFamilyId() == 声明族` | 40407 / 40001 | **`claim.versionNo()`** —— 服务端从回查结果取，客户端只传 claimId 字符串 |
| 2 | `applications.findByIdAndUserId` | 40409（跨用户同码，不泄露存在性） | — |
| 3 | `materials.findVersion(userId, applicationId, versionId)` | 40410 | — |
| 4 | `materials.findRefs(...)` 中必须存在 `ref.claimId == claimId` | 40001（影响关系必须真实） | — |

任务落库的 `claimId` + `claimVersionNo` 均来自第 1 步服务端回查，**客户端传错版本号是不可能的**（根本不收 versionNo 参数）。

### 1.2 E.20-E"当前 vs 旧版本"口径如何保持

- 族当前版本始终 = `ClaimService.currentOfFamily()`：`findByFamily` → 过滤软删除 → 取 `versionNo` 最大。**查询时实时计算**。
- tasks 表只存 `referenced_claim_id/version_no`（引用定格的那版）。展示时比较 `referenced.version_no` vs 实时算出的族当前版本 → 得出"引用当前版本 / 引用旧版本"分组。
- **不产生第二套状态**：复核期间事实族再更新，任务不会因此改写（历史任务如实反映发起时的引用关系，分组随查询时刻变化——这正是"实时口径"的含义，与 E.20-E 报告 §B.7 一致）。

## 二、D-2 裁决落地：ClaimReviewRecord.revision

| 项 | 设计 |
|---|---|
| 字段 | `revision INT NOT NULL`（无默认值——必须由服务端显式写入，防漏填） |
| 对应规则 | `record.revision = 提交成功后任务的 revision = current.revision() + 1`。即：第 1 次提交 → record.revision=1（任务 revision 同步变 1）；第 2 次 → 2……严格单调 |
| 唯一约束 | `uk_record_task_revision (task_id, revision)` —— 同一任务的每个 revision 至多一条记录，并发兜底 |
| 模型修订方案（待实施，本阶段不改码） | `ClaimReviewRecord` 构造器加 `int revision` 参数 + `revision >= 1` 校验；`InMemoryClaimReviewRepository.submit()` 的 stored 构造带上 `updated.revision()`；18 个既有测试断言 `records().hasSize(n)` 不受影响 |
| 对应任务书要求 | §四.B"记录对应 revision" ✓；§四.B.5"并发提交不得产生重复 revision" ✓（唯一键强制） |

## 三、D-3 裁决材料：appendRecord 保留 vs 删除

### 3.1 事实核对

| 项 | 实测结果 |
|---|---|
| 端口职责 | 向**已存在**任务追加一条记录；不判重、不校验状态转换、不动任务行——比 `submit()` 更"裸"的写入口 |
| 调用缺口 | **全仓 0 调用**：服务层不用，测试也不用（grep 排除接口/实现后无命中）——纯未使用端口 |
| 与其他方法重复度 | 功能上是 `submit()` 的子集（submit = 条件更新任务 + 判重校验 + 追加记录，三者同事务）；appendRecord 缺前两者，单独使用会破坏"任务状态与记录同事务"不变量（§四.2.3 的风险正源于此） |

### 3.2 两方案

| 方案 | 内容 | 影响 |
|---|---|---|
| **保留** | javadoc 标注"非业务路径：仅运维/数据修复用，服务层不调用；JDBC 实现必须提供" | JDBC 实现多维护一个方法；若被误用会绕过事务不变量（需实现时加防御注释或内部断言） |
| **删除**（推荐） | 从 `ClaimReviewRepository` 移除该方法；InMemory 与测试同步删 | 零调用方 → 删除零成本；JDBC 实现少一个易误用的口子；未来真需要"补历史"时再加（git 历史可找回） |

**推荐删除**：一个未被调用的、绕过事务不变量的写入口，留在端口上只有误用风险没有收益。

## 四、U-5 幂等四场景分析

### 4.1 场景逐一推演

| # | 场景 | 现行语义（无幂等键）下的结果 | 评估 |
|---|---|---|---|
| 1 | **网络超时重试**（同一请求重发） | 第 1 次实际已成功（响应丢失）；重试请求读到新 revision，乐观锁通过 → 追加第 2 条记录（revision+2） | **唯一真实漏洞**：同一次用户意图产生两条历史。频率低（需恰好命中"响应丢失但服务端成功"），后果轻（多一条同内容记录，不改任务状态正确性） |
| 2 | **用户主动再次提交相同结论** | 追加第 2 条（revision+2） | **合法场景**："我又看了一遍，结论没变"——内容相同但语义是新的复核行为 |
| 3 | **两个并发请求提交相同 revision** | 乐观锁：一个成功；另一个条件更新 0 行 → 重读 → revision 已变 → 以新 revision 重试成功（内容相同则追加）或冲突 40906 | 无重复 revision（`uk_record_task_revision` 强制），无丢失 |
| 4 | **两次内容相同但意图不同** | 与 #2 同：无法从内容区分意图，追加两条 | 语义正确的唯一判别依据是请求标识（方案 B），内容级去重不可行（note 可为空，空+空必然"相同"） |

### 4.2 是否需要幂等请求标识：结论——**不需要（方案 A，推荐）**，方案 B 留作备选

**方案 A：不加幂等键，保持追加式语义**（推荐）

- 依据：#2/#4 证明"内容相同"≠"请求相同"，只有请求标识能区分——但引入标识的成本（见下）远大于收益（#1 的低频轻后果）。
- #1 的工程防护放在客户端：提交后立即禁用按钮 + 成功反馈，与项目现有 UI 惯例一致（材料编辑、审批提交同款）。
- 服务端已有两道闸保证**不产生错误状态**：乐观锁串行化 revision；`uk_record_task_revision` 杜绝同 revision 重复。#1 产生的多余记录是"完整、有序、可追溯"的——不违反任务书任何一条硬约束。

**方案 B：加 Idempotency-Key**（备选，需你单独批准，本阶段未实施）

- API：`POST /claim-reviews/{taskId}/records` 增加请求头 `Idempotency-Key: <uuid>`；
- 存储：records 加 `idempotency_key VARCHAR(64) NULL` + `UNIQUE KEY uk_record_idem (user_id, task_id, idempotency_key)`；
- 冲突响应：同 key 重放 → 返回第一次提交的 `DetailView`（200），不追加；不同 key 正常追加；
- 成本：API 契约变更（前端需生成/重用 key）、新列、`uk_record_task_revision` 与幂等键的语义交叉需重新推演——**涉及 API 修改，按本阶段约束未实施**。

**明确否决**：基于"时间窗 + 内容哈希"的服务端自动去重——引入不可靠魔法，误伤 #2 合法场景。

## 五、最终 V19 DDL 草案（未执行、未创建；已按 U-2/U-3 裁决更新）

### 5.1 `claim_review_tasks`（去 trigger 列后）

```sql
-- ======================================================================
-- V19 提案草案（E.20-F-R2 最终版）—— 未执行、未创建，等待正式裁决
-- 父键依据（逐项实测存在）：
--   V15 uk_applications_user_row (user_id, id)
--   V16 uk_appver_user_app_row  (user_id, application_id, id)
--   V13 uk_claims_user_claim        (user_id, claim_id)
--   V13 uk_claims_user_claim_family (user_id, claim_id, claim_family_id)
-- ======================================================================
CREATE TABLE claim_review_tasks (
    id                          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                     BIGINT       NOT NULL,
    claim_family_id             VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    referenced_claim_id         VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    referenced_claim_version_no INT          NOT NULL,
    application_id              BIGINT       NOT NULL,
    application_version_id      BIGINT       NOT NULL,
    material_version_no         INT          NOT NULL,
    status                      ENUM('pending','reviewed','needs_update')
                                             NOT NULL DEFAULT 'pending',
    note                        VARCHAR(1000) NULL,
    reviewed_by                 BIGINT       NULL,
    reviewed_at                 DATETIME     NULL,
    revision                    INT          NOT NULL DEFAULT 0,
    created_at                  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                             ON UPDATE CURRENT_TIMESTAMP,
    -- 生成列：仅 pending 参与唯一性（MySQL 8.4 STORED 生成列，非 PostgreSQL 语法）
    active_family               VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin
                                GENERATED ALWAYS AS (
                                    IF(status = 'pending', claim_family_id, NULL)) STORED,
    PRIMARY KEY (id),
    -- 供 records 复合外键引用（与 V13 uk_claims_user_row 同模式）
    UNIQUE KEY uk_review_user_row (user_id, id),
    -- 待复核唯一：NULL 不占名额；状态变更即释放
    UNIQUE KEY uk_review_active (user_id, active_family, application_version_id),
    KEY idx_user_status (user_id, status),
    KEY idx_user_family (user_id, claim_family_id),
    CONSTRAINT fk_review_user_app
        FOREIGN KEY (user_id, application_id)
        REFERENCES applications (user_id, id),
    CONSTRAINT fk_review_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_review_user_claim
        FOREIGN KEY (user_id, referenced_claim_id)
        REFERENCES claims (user_id, claim_id),
    -- 库级强制：referenced_claim 必须属于声明的 family
    CONSTRAINT fk_review_user_claim_family
        FOREIGN KEY (user_id, referenced_claim_id, claim_family_id)
        REFERENCES claims (user_id, claim_id, claim_family_id),
    CONSTRAINT fk_review_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id),
    CONSTRAINT chk_review_revision_nonneg CHECK (revision >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

字段语义对照：`status` 与 `ClaimReviewStatus.dbValue()` 逐字一致；`note` 领域层 ≤1000（`MAX_NOTE_LENGTH`）；`reviewed_by` 可空 = V18 `approved_by` 同款（pending 时 NULL）。

### 5.2 `claim_review_records`（已含 revision）

```sql
-- ======================================================================
-- V19 提案草案（E.20-F-R2 最终版）—— 未执行、未创建
-- 依赖：claim_review_tasks.uk_review_user_row (user_id, id)
-- ======================================================================
CREATE TABLE claim_review_records (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    user_id      BIGINT        NOT NULL,
    task_id      BIGINT        NOT NULL,
    revision     INT           NOT NULL,
    status       ENUM('reviewed','needs_update') NOT NULL,
    note         VARCHAR(1000) NULL,
    reviewed_by  BIGINT        NOT NULL,
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 同任务同 revision 至多一条记录（并发兜底 + 追溯定位）
    UNIQUE KEY uk_record_task_revision (task_id, revision),
    KEY idx_record_task (task_id, id),
    -- 记录只能引用同一用户的任务（复合外键，防跨用户引用）
    CONSTRAINT fk_record_user_task
        FOREIGN KEY (user_id, task_id)
        REFERENCES claim_review_tasks (user_id, id),
    CONSTRAINT fk_record_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id),
    CONSTRAINT chk_record_revision_positive CHECK (revision >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

`status` ENUM 天然排除 `pending`（领域层 `ClaimReviewRecord` 构造器同款拒绝），无需额外 CHECK。

### 5.3 字段 ↔ 领域模型映射表

**claim_review_tasks ↔ ClaimReviewTask**（15 字段逐一对应，无冗余列）：

| 列 | 模型字段 | 备注 |
|---|---|---|
| id / user_id / claim_family_id / referenced_claim_id(=claimId) / referenced_claim_version_no(=claimVersionNo) / application_id / application_version_id / material_version_no / status / note / reviewed_by / reviewed_at / revision / created_at / updated_at | 同名（claimId→referenced_claim_id，claimVersionNo→referenced_claim_version_no） | `active_family` 是纯库级约束列，模型不需要 |
| `ClaimReviewStatus.dbValue()` | `status` ENUM 三值 | 逐字一致 |

**claim_review_records ↔ ClaimReviewRecord**（7 字段 + 待加 revision）：

| 列 | 模型字段 | 备注 |
|---|---|---|
| id / task_id / user_id / status / note / reviewed_by / created_at | 同名 | — |
| revision | **待加**（§二 D-2 修订方案） | 实施时模型 + 服务层 submit 写入 `current.revision()+1` |

### 5.4 复合外键映射表

| FK | 子列 | 父列（实测存在的父键） | 防住的跨租户风险 |
|---|---|---|---|
| fk_review_user_app | (user_id, application_id) | V15 uk_applications_user_row | 引用他人申请 |
| fk_review_user_app_version | (user_id, application_id, application_version_id) | V16 uk_appver_user_app_row | 版本不属于该申请／属于他人 |
| fk_review_user_claim | (user_id, referenced_claim_id) | V13 uk_claims_user_claim | 引用他人事实 |
| fk_review_user_claim_family | (user_id, referenced_claim_id, claim_family_id) | V13 uk_claims_user_claim_family | claimId 与族不匹配（服务层校验的库级兜底） |
| fk_review_reviewed_by / fk_record_reviewed_by | reviewed_by | users.id | — |
| fk_record_user_task | (user_id, task_id) | 本迁移 uk_review_user_row | 记录引用他人任务 |

**遗留服务层职责**（DB 无法表达，服务端已实现）：影响关系真实性校验（create 第 4 步：版本确实引用了该事实——`generation_claim_refs` 无 (user_id, claim_id, application_version_id) 三列唯一键可作 FK，逐行校验即可）。

### 5.5 迁移执行顺序 / 失败处理 / 回滚

| 阶段 | 动作 | 说明 |
|---|---|---|
| 0 | 授权确认 + `mysqldump` 备份 | 执行前快照（含 schema） |
| 1 | Flyway V19（单文件，顺序：tasks → records） | records 的 FK 依赖 tasks 的 uk_review_user_row，**顺序不可颠倒** |
| 2 | 失败处理 | MySQL 8.4 DDL 隐式提交、**不可事务回滚**：若 tasks 已建 records 未建 → 人工 `DROP TABLE claim_review_tasks` 后重跑 V19；任何失败先保留现场、dump、报告，禁止自动 `flyway repair` |
| 3 | 回滚 | 先 `mysqldump` 两表（防用户数据丢失）→ `DROP TABLE claim_review_records` → `DROP TABLE claim_review_tasks`。新表无既有业务耦合，回滚对 V1–V18 零影响 |
| 4 | 兼容性 | 新表对旧代码零影响；jdbc 模式当前**不装配**复核 Bean（404 fail-closed），迁移落地 + JDBC Repository 实现后才激活。memory 模式（当前默认）完全不触碰数据库 |

## 六、事务与并发伪代码

### 6.1 创建任务（单事务，无并发窗口）

```
createTask(userId, cmd):
  -- 服务层四步校验（§一 1.1）全部通过后：
  BEGIN TRANSACTION;
    INSERT INTO claim_review_tasks (..., status='pending', revision=0) VALUES (...);
    ON DUPLICATE:
      1062 (uk_review_active 冲突) → ROLLBACK → throw 40912 CLAIM_REVIEW_ALREADY_OPEN
  COMMIT;
```

并发语义：两个并发 INSERT 相同 (user, family, version) → 唯一键使一个成功、一个 1062。**不存在部分成功**（单语句原子）。

### 6.2 提交复核（单事务 + 外层重试 ≤3）

```
submitReview(userId, taskId, status, note):
  for attempt in 1..3:                      -- MAX_SUBMIT_ATTEMPTS=3，与现有服务一致
    BEGIN TRANSACTION;
      task = SELECT * FROM claim_review_tasks
             WHERE id=taskId AND user_id=userId;
      IF task 不存在 → ROLLBACK → throw 40412 CLAIM_REVIEW_NOT_FOUND
      IF status == 'pending' → ROLLBACK → throw 40001   -- pending 不是结论
      newRevision = task.revision + 1

      affected = UPDATE claim_review_tasks
                 SET status=?, note=?, reviewed_by=userId,
                     reviewed_at=now, revision=newRevision, updated_at=now
                 WHERE id=taskId AND user_id=userId AND revision=task.revision;
      IF affected == 0:
        ROLLBACK; continue;                 -- 乐观锁冲突：重读最新状态重试

      INSERT INTO claim_review_records
             (task_id, user_id, revision=newRevision, status, note, reviewed_by=userId, created_at=now);
      -- uk_record_task_revision 冲突（理论不可达：条件更新已把 revision 串行化）
      -- → 任何异常 → ROLLBACK（任务状态随事务回滚，revision 还原）

    COMMIT;
    return (task(newRevision), records);
  -- 3 次全部冲突
  throw 40906 CLAIM_STATE_CONFLICT（既有码，不新增）
```

### 6.3 不变量：无"任务已变更但历史缺失"

- **顺序**：先条件 UPDATE 后 INSERT，同一事务。
- UPDATE 成功(affected=1) 且 INSERT 失败 → COMMIT 不执行 → **两步全部回滚**（任务 revision 还原、无记录）。
- INSERT 不可能先于 UPDATE 成功（顺序保证）。
- 并发两提交：UPDATE 的 `WHERE revision=?` 保证只有一个事务能把 revision 推进到 N+1；另一个在下一步 INSERT 时 `uk_record_task_revision` 或重试逻辑兜底。
- 内存实现等价性：`InMemoryClaimReviewRepository.submit()` 是单个 `synchronized` 方法（读 revision → 比对 → 更新任务 + 追加记录一步完成），18/18 测试含并发用例 `concurrentSubmitKeepsHistoryConsistent`（records.size == revision == 成功数）。

### 6.4 复核状态变更规则

| 从 | 到 | 触发 | 语义 |
|---|---|---|---|
| pending | reviewed / needs_update | 用户提交（唯一路径） | 任务状态 = 最后一条 record 的 status |
| reviewed / needs_update | （任何状态） | **不允许原地改** | 终态不可逆；再次复核 = 创建新任务（新行、revision 从 0） |
| pending | （删除/作废） | 无此操作 | 无软删除（§三 D-3 / 上轮 §B.4.6） |

## 七、U-1 至 U-5 最终裁决清单

| # | 事项 | 状态 | 说明 |
|---|---|---|---|
| U-1 | 批准 V19 迁移（§五 DDL，两表） | **待裁决** | 批准后可创建 V19 文件（执行仍需另行授权） |
| U-2 | tasks 加 trigger 快照列 | **已裁决：不加** ✓ | §一 口径说明；DDL 已按此定稿 |
| U-3 | records 加 revision | **已裁决：加** ✓ | §二 设计；DDL/模型修订方案已含 |
| U-4 | appendRecord 删否 | **待裁决** | 推荐删除（§三 两方案对比） |
| U-5 | 幂等请求标识 | **待裁决** | 推荐方案 A 不加（§四）；方案 B 需单独批准（涉 API+DDL） |

### 实施前置依赖（批准后按序）

1. U-4/U-5 裁决 → （若删 appendRecord / 采纳 D-2）修订 `ClaimReviewRecord` 模型 + InMemory + 测试（纯代码，不涉库）
2. 创建 `V19__create_claim_reviews.sql`（内容 = §五 草案；**创建≠执行**）
3. 授权后执行迁移（备份 → Flyway → 核验）
4. JDBC Repository 实现 + 按模式装配
5. 前端复核工作流
6. 真库回归（3308，指纹校验）

---

## 八、本阶段合规声明

未创建 V19 文件；未执行任何 SQL/Flyway；未连接 MySQL；未启停 Docker；未修改任何业务代码/API/DDL（本报告为唯一新增文件）；`persistence=memory` 未动；Git 0 commits。上轮 271/271 口径保持作废；本轮测试结论维持：18/18 + 全量 1183 PASS / 2 按设计 SKIP / 10 JDBC 类 BLOCKED。

# E.7-F 迁移执行事故报告 — V11 失败（Error 1061）

- 时间：2026-11-29 17:22（CST）
- 状态：**已停止**，未修改任何迁移 SQL、未修改代码
- 结论：`V11__alter_job_matches_decisions.sql` 存在**确定性缺陷**，与 MySQL 版本/环境无关

---

## 一、实际执行与结果

| 步 | 动作 | 结果 |
|---|---|---|
| 1 | 检查环境 | Docker 引擎 29.8.0 已就绪；`jobpilot-mysql`（8.4.13）已运行（容器创建于 **11-24**，非本次新建） |
| 2 | 目标库状态 | `jobpilot` 库存在、**0 张表**；服务端容器日志**无任何 Flyway 记录**（旧镜像早于 Flyway 接入） |
| 3 | 凭据对齐 | 从容器自身环境读取账号，写入 `.env`（未回显）；验证 `jobpilot@%` 可连，`8.4.13 / +00:00 / utf8mb4` |
| 4 | 触发迁移 | `mvnw spring-boot:run --server.port=8082`（宿主 8080 被占用）→ **V11 失败，应用启动失败退出** |

**未执行**：dump、`mode=jdbc` 切换、47 个 JDBC 测试、并发/回滚测试（按"迁移失败立即停止"）。

---

## 二、根因

```
java.sql.SQLSyntaxErrorException: Duplicate key name 'fk_matches_resume_version'
SQL State : 42000    Error Code : 1061
Failed to execute script V11__alter_job_matches_decisions.sql
```

V11 原文（`server/src/main/resources/db/migration/V11__alter_job_matches_decisions.sql`）：

```sql
-- L50-51
ALTER TABLE job_matches
    DROP FOREIGN KEY fk_matches_resume_version;

-- L57-60（此处失败）
ALTER TABLE job_matches
    ADD CONSTRAINT fk_matches_resume_version
        FOREIGN KEY (user_id, resume_id, resume_version_id)
        REFERENCES resume_versions (user_id, resume_id, id);
```

**机制**：MySQL 在 `ADD CONSTRAINT ... FOREIGN KEY` 时会为外键创建**同名索引**（若无可用的合适索引）；
`DROP FOREIGN KEY` **只删约束、不删索引**。因此"删约束 → 用同一名字重建"必然撞上残留索引 → 1061。

**这是确定性缺陷**：任何 MySQL 版本都会失败；不是 8.4 的严格化，也不是本次环境特有。

**同一文件还有第二处同类隐患**（尚未执行到）：

```sql
-- L64 / L67：DROP FOREIGN KEY fk_matches_job; → ADD CONSTRAINT fk_matches_job ...
```

即使只修 L58，L67 仍会以相同原因再失败（`fk_matches_job` 索引同样残留）。

---

## 三、当前数据库真实状态（只读核验）

`flyway_schema_history`：

| rank | version | success |
|---|---|---|
| 1–10 | 1–10 | **1**（已成功） |
| 11 | 11 | **0（失败，阻塞后续）** |

已建表（9 张，含历史表）：`users, user_sessions, user_profiles, resumes, resume_versions, jobs, job_field_provenance, job_matches, flyway_schema_history`
（目标 18 张，缺 V11 之后的全部）

`job_matches` 部分变更已生效（V11 非原子）：

| 项 | 状态 |
|---|---|
| `resume_id` 列 + `idx_user_resume` | ✅ 已添加 |
| `fk_matches_resume (user_id, resume_id) → resumes` | ✅ 已添加 |
| 旧 `fk_matches_resume_version` 外键 | ❌ **已删除**（未重建） |
| 索引 `fk_matches_resume_version (resume_version_id)` | ⚠️ **仍存在**（正是冲突源） |
| `fk_matches_job` | 仍是旧单列外键（`(job_id) → jobs`） |
| 索引 `fk_matches_job (job_id)` | ⚠️ 存在（第二处冲突源，未触发） |

即：库现在处于"**1–10 已应用 + V11 半执行**"的中间态，`flyway_schema_history` 有 failed 行，
后续任何迁移都会被 Flyway 拒绝。

---

## 四、修复方案（需你裁决，我未执行任何一项）

### 方案 A（推荐）：修 V11 + 重建空库，全量重跑

1. 修改 V11，两处都补"删索引"（最小改动）：
   ```sql
   ALTER TABLE job_matches DROP FOREIGN KEY fk_matches_resume_version;
   ALTER TABLE job_matches DROP INDEX fk_matches_resume_version;   -- 新增
   ...
   ALTER TABLE job_matches DROP FOREIGN KEY fk_matches_job;
   ALTER TABLE job_matches DROP INDEX fk_matches_job;              -- 新增
   ```
2. `DROP DATABASE jobpilot` 并重建（**当前 0 业务数据**，代价≈0；比"手工清理半执行状态 + `flyway repair`"更干净、更可复现）；
3. 重跑迁移 → 期望 18 行 success=1。

**代价**：修改 V1–V18 中的 V11（需你明确授权）。理由：它从未在任何环境成功执行过，不存在"已发布迁移被篡改"的问题；且不修就无法前进。

### 方案 B：不动 SQL，改用"手工预清理 + repair"

在 V11 之前手工 `DROP INDEX fk_matches_resume_version / fk_matches_job`（直接改库），
再 `flyway repair` 抹掉 failed 行，再重跑 V11。
**问题**：这是"用人工操作绕过迁移缺陷"，下次在干净环境重跑仍会失败，且删索引后 V11 的
`ADD CONSTRAINT` 仍可能与 `idx_user_job` 的复用行为不确定 → **不推荐**。

### 方案 C：暂停联调

保持当前中间态（DB 停在 V1–V10 + 半 V11），JDBC 测试无法进行。
仅当你暂时不想改迁移时可取；库处于不一致状态，**不建议长期停留**。

---

## 五、需要你决定

1. 是否授权**修改 V11**（两处补 `DROP INDEX`）——这是唯一能真正通过的路径；
2. 是否同意 **`DROP DATABASE jobpilot` 重建**（当前无业务数据；若你希望保留现有 9 张空表状态，则改用
   "手工清理 + repair"，但可复现性差）；
3. 修复后是否照原计划继续（迁移 → 只读核验 → dump → `mode=jdbc` → JDBC/并发测试）。

---

## 六、本轮边界确认

- 未修改 V1–V18 任何字节（仅阅读）；
- 未修改 Java/测试/配置（`application.yml` 仍 `mode: memory`）；
- 未执行 dump、未切 jdbc、未跑 JDBC 测试；
- `.env` 已按容器真实凭据生成（值未回显，已被 `.gitignore` 忽略）；
- 未提交 Git。

# CI 失败复盘：PR #1 backend 测试失败（2026-12-19）

- 关联 PR：#1（`feat/p0-p2-complete` → `main`）
- 失败提交：`1ad7b02`（CI run [`50464312071`](https://github.com/SYM529/jobPilot-AI/actions/runs/50464312071)）
- 修复提交：`5c20eb4`、`ff0f1a3`（CI run [`50465170250`](https://github.com/SYM529/jobPilot-AI/actions/runs/50465170250)）
- 影响范围：仅 CI 的 `backend (JDBC test DB)` job；特性分支尚未合并，不影响 `main` 与运行中服务
- 结论：两个**相互独立**的既有测试缺陷被 CI 的「Linux + 全新测试库」环境暴露；均已修复并回归通过

---

## 1. 摘要

| 项 | 结果 |
|---|---|
| 首次 CI | `backend` **fail**，`ai` / `web` / `docker` **pass** |
| 失败用例 | 共 1497 项中 1 Failure + 2 Errors（3 Skipped） |
| 根因一 | `LocalResumeStorage` 路径校验在 Linux 上放过 Windows 风格键，`LocalResumeStorageTest.traversalKeys_rejected` 断言失败 |
| 根因二 | 固定 id 测试夹具在**全新测试库**上与先前测试的自增 id 冲突，`JdbcClaimRepositoryTest` / `JdbcJobMatchRepositoryTest` 的 `@BeforeAll` 外键失败 |
| 修复 | `LocalResumeStorage.resolveInsideRoot` 显式拒绝反斜杠/盘符；`jobpilot_test_seed.sql` 插入前清理冲突固定 id 行 |
| 修复后验证 | 本地定向 21 项全过；本地后端全量 1510 项 0 失败；**CI 重跑 4 个 job 全绿** |

---

## 2. 失败现象

### 2.1 CI job 状态

| job | 结果 |
|---|---|
| `backend (JDBC test DB)` | ❌ fail（1m42s） |
| `ai` | ✅ pass（12s） |
| `web` | ✅ pass（30s） |
| `docker images and compose config` | ✅ pass（32s） |

### 2.2 Maven 失败清单

```
[ERROR] Failures:
[ERROR]   LocalResumeStorageTest.traversalKeys_rejected:72
          Expecting actual throwable to be an instance of:
            java.lang.IllegalArgumentException
          but was:
            com.jobpilot.resume.storage.ResumeStorageException: 简历文件读取失败
[ERROR] Errors:
[ERROR]   JdbcClaimRepositoryTest.seedFixtures:71 » ScriptStatementFailed
          Failed to execute SQL script statement #3 … INSERT INTO resume_versions …
[ERROR]   JdbcJobMatchRepositoryTest.seedFixtures:52 » ScriptStatementFailed
          Failed to execute SQL script statement #3 … INSERT INTO resume_versions …
[ERROR] Tests run: 1497, Failures: 1, Errors: 2, Skipped: 3
[ERROR] BUILD FAILURE
```

两条 Error 的 `Caused by` 相同：

```
java.sql.SQLIntegrityConstraintViolationException: Cannot add or update a child row:
a foreign key constraint fails (`jobpilot_test`.`resume_versions`,
CONSTRAINT `fk_versions_resume` FOREIGN KEY (`user_id`, `resume_id`)
REFERENCES `resumes` (`user_id`, `id`))
```

---

## 3. 根因一：路径遍历校验在 Linux 上的平台差异

**失败用例**：`LocalResumeStorageTest.traversalKeys_rejected`（第 4 条断言）

```java
assertThatThrownBy(() -> storage.load("C:\\Windows\\system.ini"))
        .isInstanceOf(IllegalArgumentException.class);
```

**旧实现**（`LocalResumeStorage.resolveInsideRoot`）：

```java
if (key.startsWith("/") || key.startsWith("\\") || key.contains("..")) {
    throw new IllegalArgumentException("存储键必须是根目录内的相对路径");
}
Path resolved = root.resolve(key).normalize();
if (!resolved.startsWith(root)) {
    throw new IllegalArgumentException("存储键逃逸出存储根目录");
}
```

**机制**：

| 平台 | `root.resolve("C:\\Windows\\system.ini")` | 结果 |
|---|---|---|
| Windows（本机） | 被识别为带盘符的绝对路径，归一化后不在 `root` 前缀内 | 抛 `IllegalArgumentException`，测试通过 |
| Linux（CI） | 反斜杠与盘符只是普通字符，被当作**根目录内的合法文件名** | 前缀校验通过 → `Files.readAllBytes` 因文件不存在抛 `IOException` → 包装为 `ResumeStorageException`，**不是** `IllegalArgumentException` |

即：断言本身没错，是校验逻辑依赖了操作系统的路径语义——在 Linux 上「Windows 绝对路径」被静默降级成了根内相对名。

**修复**（`5c20eb4`，`LocalResumeStorage.java`）：键由服务端生成（`users/{uid}/{uuid}.{ext}`），合法键永不含 `\` 与 `:`，因此显式拒绝，跨平台行为一致：

```java
if (key.startsWith("/") || key.startsWith("\\") || key.contains("\\")
        || key.indexOf(':') >= 0 || key.contains("..")) {
    throw new IllegalArgumentException("存储键必须是根目录内的相对路径");
}
```

**验证**：`LocalResumeStorageTest` 6 项全过；CI 上该断言同样在 IO 前即被拒绝。

---

## 4. 根因二：固定 id 夹具与全新测试库的自增 id 冲突

**失败用例**：`JdbcClaimRepositoryTest`、`JdbcJobMatchRepositoryTest` 的 `@BeforeAll seedFixtures()`，加载 `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql` 时在第 3 条语句（`INSERT INTO resume_versions`）失败。

### 4.1 背景设计

夹具用**固定 id** 提供父行（`user 7/8`、`resume 1/42`、`resume_version 11/12/13`、`job 5/6`），原设计假设：

- CI 每次都是「全新迁移出的 `jobpilot_test`」；
- 固定 id 行不存在，`INSERT ... ON DUPLICATE KEY UPDATE id = id` 只是幂等保护。

### 4.2 实际发生了什么

1. CI 先执行了若干 JDBC 集成测试（`JdbcResumeRepositoryTest` 等），它们用**自增 id** 写入 `resumes` / `resume_versions` 且未清理；在全新库上，第一条 `resumes` 自增 id 就是 **1**。
2. 轮到夹具执行时：
   - 第 2 条语句 `INSERT INTO resumes (id=1, user_id=7, …) ON DUPLICATE KEY UPDATE id = id` 撞上主键 `id=1`；
   - `UPDATE id = id` 是空操作，行仍属于先前的测试用户 → **`(user_id=7, id=1)` 这对父行不存在**；
   - 第 3 条语句插入 `resume_versions (user_id=7, resume_id=1)` 触发 `fk_versions_resume` 外键失败。
3. 两个测试类共用同一夹具，因此同时报 Error。

**为什么本地一直没暴露**：本地 `jobpilot_test` 是长期复用的库，夹具行早就存在（`id=1` 本来就在 `user 7` 名下），后续测试的自增 id 从更大的值继续递增，不会反向占用固定 id；CI 每次从零建库，才出现「自增先占固定 id」的顺序。

### 4.3 修复（`ff0f1a3`）

`jobpilot_test_seed.sql` 顶部新增强制清理：在关闭外键检查的会话内先删除固定 id / 夹具用户的冲突行，恢复外键检查后再执行原有幂等插入（仅测试夹具脚本，不影响业务库）：

```sql
SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM job_matches      WHERE user_id IN (7, 8) OR job_id IN (5, 6);
DELETE FROM claim_evidence   WHERE user_id IN (7, 8);
DELETE FROM claims           WHERE user_id IN (7, 8);
DELETE FROM resume_versions  WHERE user_id IN (7, 8) OR id IN (11, 12, 13) OR resume_id IN (1, 42);
DELETE FROM resumes          WHERE user_id IN (7, 8) OR id IN (1, 42);
DELETE FROM jobs             WHERE user_id IN (7, 8) OR id IN (5, 6);
DELETE FROM users            WHERE id IN (7, 8);
SET FOREIGN_KEY_CHECKS = 1;
-- 之后仍为原来的 INSERT ... ON DUPLICATE KEY UPDATE id = id
```

### 4.4 本地复现与验证（全新库）

在测试库容器内新建 `jobpilot_test_fresh`，按 `sort -V` 应用 V1–V25 全部迁移（22 张表），先写入一条占用自增 `id=1` 的 `resumes` 行模拟 CI 场景：

| 步骤 | 结果 |
|---|---|
| 旧夹具（`HEAD` 版本） | ❌ `ERROR 1452 Cannot add or update a child row … fk_versions_resume`（与 CI 完全一致） |
| 新夹具 | ✅ 成功 |
| 新夹具再次执行 | ✅ 成功（幂等） |
| 夹具行核对 | users 7/8、resumes 1/42（user 7）、resume_versions 11/12/13、jobs 5/6（user 7）均正确归属 |

> 验证完成后临时库已删除。

---

## 5. 修复提交

| commit | 说明 | 文件 |
|---|---|---|
| `5c20eb4` | `fix(resume): 存储键跨平台拒绝反斜杠与盘符，路径遍历校验在 Linux 同样生效` | `server/src/main/java/com/jobpilot/resume/storage/LocalResumeStorage.java` |
| `ff0f1a3` | `fix(test): 夹具插入前清理冲突固定 id 行，兼容全新测试库（CI 外键失败）` | `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql` |

两次提交均已推送到 `feat/p0-p2-complete`，PR #1 提交数更新为 28。

---

## 6. 回归与 CI 结果

### 6.1 本地验证

| 项 | 结果 |
|---|---|
| 定向：`LocalResumeStorageTest`（6）+ `JdbcClaimRepositoryTest`（8）+ `JdbcJobMatchRepositoryTest`（7） | ✅ 21 项全过 |
| 后端全量（真实测试库，JDK 17） | ✅ 1510 项，0 失败 / 0 错误（3 Skipped） |
| 全新库夹具对比 | ✅ 旧夹具复现失败，新夹具通过且幂等 |

### 6.2 CI 重跑（run `50465170250`，head `ff0f1a3`）

| job | 结果 | 耗时 |
|---|---|---|
| `backend (JDBC test DB)` | ✅ pass | 1m31s |
| `ai` | ✅ pass | 14s |
| `web` | ✅ pass | 27s |
| `docker images and compose config` | ✅ pass | 47s |

PR #1 检查全绿，可合并。

---

## 7. 经验与后续建议

1. **CI 用全新库，本地复用脏库，会掩盖固定 id 夹具问题**：凡是用固定 id 的夹具，必须在插入前显式清理冲突行或在隔离 schema 中运行，不能只依赖 `ON DUPLICATE KEY UPDATE id = id`（它会把主键冲突静默变成空操作）。
2. **路径/文件相关安全校验不要依赖操作系统语义**：对输入形状（反斜杠、盘符、冒号）显式校验，测试里同时覆盖 Windows 与 POSIX 风格字符串，才能在两个平台一致。
3. **可选改进（本次未做）**：为以自增 id 写入真实测试库的集成测试补 `@AfterEach/@AfterAll` 清理；或按测试类隔离数据，减少共享库上的顺序依赖。
4. 本次 CI 统计 1497 项（Skipped 3），本机全量 1510 项，属测试运行环境的计数差异；失败原因与修复判断不依赖该差值。

---

## 附：本地验证命令要点（不含密钥）

```powershell
# 1) 后端全量（需 jobpilot-mysql-test 运行、凭据来自 %LOCALAPPDATA%\JobPilot\secrets\.env.test）
#    注入 DB_HOST/DB_PORT/DB_NAME/DB_USER/DB_PASSWORD 与 TEST_DB_SERVER_UUID/TEST_DB_HOSTNAME 后：
cd server
mvn -B test
mvn -B -Dtest=LocalResumeStorageTest,JdbcClaimRepositoryTest,JdbcJobMatchRepositoryTest test
```

```sql
-- 2) 全新库复现根因二（仅 jobpilot_test_fresh）
--    建库 → 按 V1–V25 顺序执行迁移 → 先插入一条自增 resume（占 id=1）→ 执行夹具脚本
--    旧版本：ERROR 1452 fk_versions_resume；新版本：成功且重复执行幂等
```

# E.7-F-F-C：JDBC 测试数据库隔离修复与主库基线恢复

- 执行时间：2026-11-29 21:01–21:22（CST）
- 授权依据：用户批准「修复 5 个 JDBC 仓储测试的库隔离 / 全部集成测试连 jobpilot_test / 用 post-v18 恢复主库 / 恢复前建保护备份 / 保留全部历史备份」
- **结论：隔离已修复并被"反向验证"证明；主库已恢复为干净 V18 基线（15 张业务表全 0、DDL 与基线逐字节一致）**

---

## 一、基线核验（只读）

| 项 | 结果 |
|---|---|
| Git | 分支 `main`，**0 commits**；工作区 10 项未跟踪 |
| 运行中的测试进程 | **无**（`tasklist` 无 java/mvn；808x 为 Docker 端口映射，PID 11160） |
| `jobpilot` | 16 表 / 18 迁移 / 0 failed；`users=38`、`user_sessions=9`、`user_profiles=7`、`resumes=10`、`resume_versions=8`、`jobs=8`、`job_field_provenance=2`，其余 **0** |
| `jobpilot_test` | 16 表 / 18 迁移 / 0 failed（可承接全部集成测试） |
| MySQL | 8.4.13，REPEATABLE-READ |
| post-v18 备份 | 5,367 B，SHA-256 `e76f3cb98fb7e5697276b9373de166c741e37704f2df2f7909d3a57f34ea31e4`（与 E.7-F-E / F-B 报告记录一致） |

### 1.1 仍可能写入主库的测试类：**恰好 5 个**（与预期一致）

| # | 测试类 | 修复前的连接来源 |
|---|---|---|
| 1 | `auth/session/JdbcSessionRepositoryTest` | `env("DB_NAME", "jobpilot")` |
| 2 | `job/repository/JdbcJobRepositoryTest` | 同上 |
| 3 | `resume/repository/JdbcResumeRepositoryTest` | 同上 |
| 4 | `user/repository/JdbcUserProfileRepositoryTest` | 同上 |
| 5 | `user/repository/JdbcUserRepositoryTest` | 同上 |

原因定性：这 5 个类用 `env("DB_NAME", "jobpilot")` 拼连接串，而跑测试时环境恰好设了 `DB_NAME=jobpilot`
→ 集成测试**直接写进了业务库**。这是 E.7-F-B 留下 `users=38` 等残留的**唯一原因**。

### 1.2 已合规的 3 个（只统一到公共配置，不改语义）

`JdbcClaimRepositoryTest` / `JdbcJobMatchRepositoryTest` / `ApprovalJdbcConcurrencyIntegrationTest`
自 E.7-F-D 起已硬编码 `jobpilot_test`，`DB_NAME` 仅出现在注释里。

另：`config/PersistenceModeWiringTest` 里的 `jdbc:mysql://127.0.0.1:3306/jobpilot_unused` 是**惰性哑 URL**
（构造 `JdbcTemplate` 不建立连接），不参与真实访问，本轮未改。

---

## 二、修改文件清单

| # | 文件 | 性质 | 变更行 |
|---|---|---|---|
| 1 | `src/test/java/com/jobpilot/testsupport/TestDatabases.java` | **新增**：JDBC 集成测试唯一连接目标定义 | 新文件 |
| 2 | `.../auth/session/JdbcSessionRepositoryTest.java` | 改用公共配置 | 28 |
| 3 | `.../job/repository/JdbcJobRepositoryTest.java` | 改用公共配置 | 23 |
| 4 | `.../resume/repository/JdbcResumeRepositoryTest.java` | 改用公共配置 | 23 |
| 5 | `.../user/repository/JdbcUserProfileRepositoryTest.java` | 改用公共配置 | 23 |
| 6 | `.../user/repository/JdbcUserRepositoryTest.java` | 改用公共配置 | 38 |
| 7 | `.../claim/repository/JdbcClaimRepositoryTest.java` | 统一到公共配置（原已合规） | 29 |
| 8 | `.../match/repository/JdbcJobMatchRepositoryTest.java` | 统一到公共配置（原已合规） | 29 |
| 9 | `.../approval/service/ApprovalJdbcConcurrencyIntegrationTest.java` | 统一到公共配置（原已合规） | 21 |

**未修改**：任何 `src/main` 生产代码、`application.yml`、V1–V18、前端、审批业务逻辑。

---

## 三、BEFORE / AFTER SHA-256

备份目录：`backups/E7-F-F-C-20261129T130233Z/`（BEFORE 清单为 `SHA256SUMS`，AFTER 为 `AFTER-SHA256SUMS.txt`）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `JdbcSessionRepositoryTest` | `e74fca92e71f3a8979635b28afd08a8dcc24e48e61981a764deae02bcb8ff2f9` | `39de048f17b6326ae573866c5d4e6fb8fd2f349bf14240b875b44fdd026a6b6e` |
| `JdbcJobRepositoryTest` | `3fde5f99bd06c0a437b986e6d9700ac151d1709d2bc2e67a434fa108786f56fa` | `a4f2395377fa5ff7371d11f29bd6c321f67cf5928b73c249c635f917dc43e449` |
| `JdbcResumeRepositoryTest` | `a06186a04667248a68e676700c0590baa3f4f5ebbe05f37e5808c2fb31fbc167` | `c221b985e71a2d37e92da66a566b242ea8a2b3d2d59b6d89bc467bd5e26f0185` |
| `JdbcUserProfileRepositoryTest` | `a2540f7654a4390ecdfdb84d0ee4baa0ae9bb92099e9a98405e0dec8c02c1fcc` | `32da201ec1c679da2062e04e93834719527f517582a7e9d55160899f3e3da77f` |
| `JdbcUserRepositoryTest` | `67ca33ff0d2a46c1c8fd5b3c61e1511a731e6034d874a417d2926a13385476e8` | `28fa0a3543a57877a41518fc06b80b1dca08583e0c853d4e9a50232b66a0a7fc` |
| `JdbcClaimRepositoryTest` | `9f474495f853799060f5299e60c1a8896c51326e0daf68fc8728a2397e91433a` | `71a9a23211c83b92bb8b2953451bc1622ed95d7b4c8e8ddb0d2394951147f52b` |
| `JdbcJobMatchRepositoryTest` | `96bd451b3a63d5a5dc2588fef16c3444178d9f4b2cab19036e8539bebca69936` | `7b8f2eed2d2aaa091dbad1cf2941ce143ca56dbf9d5750126c75b099cd05fd92` |
| `ApprovalJdbcConcurrencyIntegrationTest` | `7655a1d36bb32ef332e52618067be8de450e743985a6ac2d0b456fc0a2f070dd` | `08ae74b5db8be4e8a2c25b5bb90af690160687f55167da1d6a00215c2442164d` |
| `TestDatabases`（新增） | — | `ea81a2b00e73d8286ac668462b3208c92889be1fee000d2acc9689ddd6889026` |

---

## 四、测试隔离 diff 与设计

### 4.1 统一配置（新增 `TestDatabases`）

```java
public final class TestDatabases {

    /** 集成测试专用库（与业务库 jobpilot 物理隔离）。 */
    public static final String SCHEMA = "jobpilot_test";

    static {
        if (!SCHEMA.endsWith("_test") || "jobpilot".equals(SCHEMA)) {
            throw new IllegalStateException("集成测试库名必须以 _test 结尾且不得为业务库，当前为：" + SCHEMA);
        }
    }

    public static String url() {
        return "jdbc:mysql://" + env("DB_HOST", "127.0.0.1") + ":" + env("DB_PORT", "3307")
                + "/" + SCHEMA
                + "?connectionTimeZone=SERVER&useSSL=false&allowPublicKeyRetrieval=true";
    }

    public static String user()     { return env("DB_USER", "root"); }
    public static String password() { return env("DB_PASSWORD", ""); }
    public static DataSource dataSource() { ... }
    public static Connection openConnection() throws SQLException { ... }
    public static boolean reachable() { ... }
}
```

设计要点对应授权条款：

| 条款 | 落实 |
|---|---|
| 3. 统一明确的 jobpilot_test 目标 | 全部 8 个 JDBC 集成测试只经 `TestDatabases` 取连接串 |
| 4. 不依赖可能指向主库的 `DB_NAME` | 连接串中**不再出现** `DB_NAME`（代码搜索已验证，仅 3 处注释提及） |
| 5. 测试类不能覆盖成 jobpilot | 库名是 `public static final` 编译期常量；另有静态自卫检查（非 `_test` 结尾直接抛错） |
| 6. 保留测试环境显式配置、避免误连测试库 | `DB_HOST/DB_PORT/DB_USER/DB_PASSWORD` 仍可用环境变量覆盖；`application.yml` 完全不引用本类，开发/生产配置不受影响 |
| 7. 不改生产数据库配置 | `application.yml` 零改动 |

### 4.2 五个类的最小改造（以 `JdbcUserRepositoryTest` 为例）

```diff
-    private static Connection openConnection() throws Exception {
-        String host = env("DB_HOST", "mysql");
-        String port = env("DB_PORT", "3306");
-        String name = env("DB_NAME", "jobpilot");     // ← 污染主库的根源
-        ...
-        return DriverManager.getConnection(url, user, password);
-    }
-    private static String url() {
-        return "jdbc:mysql://" + env("DB_HOST","mysql") + ":" + env("DB_PORT","3306")
-                + "/" + env("DB_NAME", "jobpilot") + "?...";
-    }
+    private static Connection openConnection() throws Exception {
+        return TestDatabases.openConnection();
+    }
     private static javax.sql.DataSource newDataSource() {
-        DriverManagerDataSource ds = new DriverManagerDataSource();
-        ds.setUrl(url()); ds.setUsername(env("DB_USER","root")); ...
-        return ds;
+        return TestDatabases.dataSource();
     }
```

四个结构相同的类（session / job / resume / userProfile）改造方式完全一致；
claim / match / approval 三个原本已合规的类只把各自的 URL 常量与 user/password 取值改为
`TestDatabases.url()` / `.user()` / `.password()` / `.reachable()`，语义不变。

### 4.3 代码搜索确认（可审计）

```
$ grep -rn "DB_NAME" src/test --include=*.java    → 仅 3 处注释（说明"修复前正是它"），无代码参与连接
$ grep -rn "jdbc:mysql" src/test --include=*.java → 仅 2 处：
      TestDatabases.java:47                       （唯一真实连接串构造点）
      PersistenceModeWiringTest.java:45           （jobpilot_unused 哑 URL，惰性、不建连接）
$ grep -rn '/jobpilot"|/jobpilot?|env("DB_NAME"' src/test → 无匹配（仅注释）
```

**结论：没有任何 JDBC 集成测试仍以 `jobpilot` 为目标，也没有任何测试连接配置回退到 `localhost:3307/jobpilot`；库名固定为 `jobpilot_test` 且集中在单一常量。**

---

## 五、五个 JDBC 测试的真实连接目标

| 测试类 | 连接目标（解析后） | 用例数 |
|---|---|---|
| `JdbcSessionRepositoryTest` | `jdbc:mysql://127.0.0.1:3307/jobpilot_test` | 6 |
| `JdbcJobRepositoryTest` | 同上 | 6 |
| `JdbcResumeRepositoryTest` | 同上 | 10 |
| `JdbcUserProfileRepositoryTest` | 同上 | 6 |
| `JdbcUserRepositoryTest` | 同上 | 5 |
| `JdbcClaimRepositoryTest` | 同上 | 7 |
| `JdbcJobMatchRepositoryTest` | 同上 | 7 |
| `ApprovalJdbcConcurrencyIntegrationTest` | 同上 | 15 |
| **合计** | — | **62** |

> 连接目标由 `TestDatabases.url()` 解析得到；`DB_HOST/DB_PORT` 取自环境（本次为 `127.0.0.1:3307`），库名恒为 `jobpilot_test`。

---

## 六、测试隔离验证结果

### 6.1 关键实验设计：**故意不设 `DB_NAME` 也能跑通**

```
$ unset DB_NAME ; echo "DB_NAME=[${DB_NAME:-<unset>}]"
DB_NAME=[<unset>]
$ ./mvnw -o test -Dtest='JdbcUserRepositoryTest,JdbcUserProfileRepositoryTest,JdbcSessionRepositoryTest,
                         JdbcResumeRepositoryTest,JdbcJobRepositoryTest,JdbcClaimRepositoryTest,
                         JdbcJobMatchRepositoryTest,ApprovalJdbcConcurrencyIntegrationTest'
Tests run: 62, Failures: 0, Errors: 0, Skipped: 0
```

**62/62 PASS、0 Skipped**。修复前这批测试在 `DB_NAME` 缺省时会连 `mysql:3306`（不可达）而全部 Skipped；
现在即便不设 `DB_NAME` 也全部真实执行——证明它们确实不再依赖该变量。

### 6.2 两库行数前后对比（隔离验证）

| 表 | `jobpilot` 前 | `jobpilot` 后 | `jobpilot_test` 前 | `jobpilot_test` 后 |
|---|---|---|---|---|
| users | 38 | **38** | 3 | 41 |
| user_sessions | 9 | **9** | 0 | 9 |
| user_profiles | 7 | **7** | 0 | 7 |
| resumes | 10 | **10** | 2 | 12 |
| resume_versions | 8 | **8** | 3 | 11 |
| jobs | 8 | **8** | 3 | 11 |
| job_field_provenance | 2 | **2** | 0 | 2 |
| job_matches | 0 | 0 | 1 | 1 |
| action_logs | 0 | 0 | 2 | 2 |
| claims | 0 | 0 | 1 | 1 |
| claim_evidence | 0 | 0 | 0 | 0 |
| applications | 0 | 0 | 1 | 1 |
| application_versions | 0 | 0 | 2 | 2 |
| generation_claim_refs | 0 | 0 | 0 | 0 |
| approvals | 0 | 0 | 1 | 1 |

**`jobpilot` 15 张表行数逐个不变（`MAIN_UNCHANGED=YES`）**；
`jobpilot_test` 的增长（users +38、sessions +9、profiles +7、resumes +10、versions +8、jobs +8、provenance +2）
**恰好等于**过去被写进主库的那批数据 —— 同一批写入被导向了正确的库。

`job_matches / claims / approvals` 等在测试库也没涨，因为这些用例自身有清理（`@BeforeEach` 删除夹具用户），属正常。

### 6.3 反向验证（最强证据）：显式设 `DB_NAME=jobpilot` 也不再污染

恢复干净基线后，用**正是当初导致污染的那个条件**跑全量：

```
$ export DB_NAME=jobpilot   # 与 E.7-F-B 时完全相同的环境
$ JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o clean test
Tests run: 1007, Failures: 0, Errors: 0, Skipped: 1      BUILD SUCCESS
```

结果：

| 库 | 结果 |
|---|---|
| `jobpilot` | **15 张业务表全部 0 行**（含 approvals / action_logs） |
| `jobpilot_test` | users=79、sessions=18、resumes=22（全部写入落在这里） |

**同一环境变量、同一批测试、主库零写入** —— 隔离修复成立。

---

## 七、恢复前备份验证

| 项 | 结果 |
|---|---|
| 备份文件 | `backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz`（5,367 B） |
| SHA-256 | `e76f3cb98fb7e5697276b9373de166c741e37704f2df2f7909d3a57f34ea31e4`，`sha256sum -c` **OK** |
| 与历史记录对照 | 与 E.7-F-E / E.7-F-B 报告记录的哈希**完全一致** |
| `gzip -t` | **OK** |
| 内容确认为 V18 干净基线 | 16 个 `CREATE TABLE`；`flyway_schema_history` 一条多值 INSERT 含 **18 行**；除 flyway 外**没有任何业务表 INSERT** |
| 目标库确认 | `target=jobpilot exists=1`、`other=jobpilot_test exists=1`（恢复目标是 `jobpilot`，绝不误操作测试库） |
| 保护备份 | `backups/db/jobpilot-pre-e7ffc-restore-20261129T131216Z.sql.gz`（9,038 B） |
| 保护备份校验 | SHA-256 `66fedb17cea244a3f25f16af4a7032484ea641c091e3ab177c6f37aa40840b34`，`gzip -t` **OK** |

---

## 八、恢复命令与退出码

日志：`backups/E7-F-F-C-20261129T130233Z/restore.log`

```sql
-- 步骤1
DROP DATABASE jobpilot;
CREATE DATABASE jobpilot CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```
```bash
# 步骤2
gzip -dc backups/db/jobpilot-post-v18-migrated-20261129T093629Z.sql.gz \
  | docker exec -i jobpilot-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" jobpilot'
```

| 步骤 | 退出码 | 输出 |
|---|---|---|
| 1 DROP + CREATE | **0** | 无错误（仅过滤掉的密码警告） |
| 2 导入 dump | **0** | 无错误 |
| 是否执行 `flyway repair` | **否** | — |
| 是否额外改表结构 | **否** | 仅导入 dump 自带 DDL |

未操作 `jobpilot_test`。

---

## 九、恢复后只读核验

| # | 检查项 | 期望 | 实测 | 结论 |
|---|---|---|---|---|
| 1 | 表数量 | 16 | **16** | ✅ |
| 2 | Flyway 成功记录 | 18 | **18**（`success=1` 计数 18） | ✅ |
| 3 | failed 记录 | 0 | **0** | ✅ |
| 4 | DDL MD5 | `aff1a11d1d34c7422552a3ee3d585cd8` | **`aff1a11d1d34c7422552a3ee3d585cd8`** | ✅ |
| 5 | 15 张业务表行数 | 全 0 | **全 0** | ✅ |
| 6 | approvals / action_logs 残留 | 0 | **0 / 0** | ✅ |
| 7 | `jobpilot_test` 是否被恢复影响 | 不变 | **逐表行数与恢复前快照一致（`TEST_DB_UNCHANGED=YES`）** | ✅ |
| 8 | V1–V18 文件 SHA-256 | 不变 | V11 `7643f6de…`、V18 `47b1a6eb…`，其余全与 F-B 记录一致 | ✅ |
| 9 | 历史备份是否都在 | 全在 | **6 份 `.sql.gz`**（5 份历史 + 1 份本轮保护） | ✅ |
| 10 | `app.persistence.mode` | memory | **memory** | ✅ |
| 11 | `reliable` | false | `PERSISTENCE_IN_MEMORY="in_memory"`、`RELIABLE_FALSE="false"` | ✅ |

> 说明：本次 DDL MD5 无需剥离 `AUTO_INCREMENT` 即与基线一致 —— 因为恢复到的是"零业务数据"的原点，
> 自增计数器也回到初始值。这是"恢复彻底"的额外印证。

---

## 十、全量测试统计（恢复后）

```
./mvnw -o clean test-compile           → 成功（离线）
./mvnw -o test（DB_NAME=jobpilot）      → BUILD SUCCESS
Tests run: 1007, Failures: 0, Errors: 0, Skipped: 1
```

| 指标 | 数值 |
|---|---|
| 运行 | 1007 |
| PASS | **1006** |
| FAIL | 0 |
| ERROR | 0 |
| SKIPPED | 1 |
| BLOCKED | 0 |
| NOT_RUN | 0（除设计占位） |

唯一 Skipped 仍是 `AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess`（`assumeTrue(false)` 设计占位），**不计入 PASS**。

JDBC 集成测试 62 个全部 PASS、**0 Skipped**（隔离验证那一轮单独跑的结果同样如此）。

---

## 十一、Git 状态

| 项 | 状态 |
|---|---|
| 分支 | `main` |
| 提交 | **0**（仓库仍无首个 commit） |
| 本轮是否 add/commit | **否** |
| 工作区 | 与开工前一致（全部未跟踪） |

---

## 十二、未解决问题

1. **`jobpilot_test` 累积了测试数据**（users=79 等）。属独立测试库的正常状态，用例自带清理（按用户维度），
   但历史 id 会持续增长。若将来需要"测试库也回到空表"，可单独授权重建该库并重跑 V1–V18
   （本轮未做，因为指令明确"不操作 jobpilot_test"）。
2. **`PersistenceModeWiringTest` 的 `jobpilot_unused` 哑 URL** 仍存在于测试代码中。
   它是惰性数据源、不建立连接，不构成污染风险；但字符串里含 `jobpilot` 前缀，
   若将来有人误把它改成真实连接会有风险。本轮按要求"不扩大修改范围"，未改。
3. **测试库名硬编码在 `TestDatabases.SCHEMA`**：若某天需要换库名，必须改这一个常量（设计如此，
   但它不是配置项）。这是刻意的取舍——可审计优先于可配置。
4. **`DB_HOST/DB_PORT` 仍可被环境变量覆盖**：这是保留的开发便利，也意味着"环境变量指错端口"时
   测试会连不上而 Skipped（不会静默连到别处），符合预期。

---

## 十三、阶段边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 修改 V1–V18 | ✅ 零改动（哈希全等） |
| 新增 V19 | ✅ 未新增 |
| `flyway repair` | ✅ 未执行 |
| 修改审批业务代码 | ✅ `src/main` 零改动 |
| 修改 `app.persistence.mode` | ✅ 仍 `memory` |
| 修改 reliable 状态 | ✅ 仍 `false` |
| 修改前端 | ✅ 未动 |
| 删除历史备份 | ✅ 6 份备份全在，另新增 1 份保护备份 |
| 自动提交 Git | ✅ 未提交 |
| 把 `jobpilot_test` 当恢复目标 | ✅ 恢复目标只有 `jobpilot`，且恢复前后测试库行数逐一比对未变 |
| 未完成隔离就恢复 | ✅ 先完成隔离修复与两轮验证，再进入恢复 |

完成报告，停止，等待人工验收。

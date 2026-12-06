# E.19-B2-R1 缺陷 A 修复与缺陷 C 隔离复现

- 阶段：E.19-B2-R1（承接 E.19-B2 的两项授权）
- 执行时间：2026-12-03 19:26–19:34（CST）
- 目标实例：`127.0.0.1:3308` / `jobpilot_test`（容器 `jobpilot-mysql-test`，UUID `48ec1b92-…`）

> 凭据零暴露：全文无明文口令；`MYSQL_PWD` / 进程环境变量传递，未进 argv、日志或报告。

---

## 0. 结论先行

| 项 | 结论 |
|---|---|
| **A. MaterialGen 种子修复** | **PASS** — 7/7 通过，BUILD SUCCESS |
| **C. 审批并发类** | **两类失败均为测试侧缺陷，非产品缺陷**；按授权**未修改**该测试，仅定位 |

- A 的根因：`user_statement` 证据必须引用真实 `action_logs` 行（V14 FK3 + CHK-2），种子传了 `null`。
- C 的根因：① 种子同时建了 V1/V2，V2 才是当前版本，而用例批的是 V1 → 必然 42210；② 用例断言"落败方审计理由必须是 `concurrent_consume_lost`"，但真实行锁下失败方在"③ 锁后当前读"就被判 `not_consumable:consumed`（错误码同为 40910）。

---

## 1. 授权范围与边界

**允许并已执行**：改 `MaterialGenerationJdbcIntegrationTest` 种子、构造真实 `confirmation_log_id`、只改测试代码、运行该类；只读检查审批并发类的事务/线程/审计/清理、单独运行该类、记录行数与审计、分析根因。

**未执行**：改 V14 或其他迁移、放宽/删除 CHECK、伪造确认 id、改生产代码或其他测试类、改断言、建删 schema、重建容器/卷/库、恢复备份覆盖、改 `TestDatabases` 指纹、改并发逻辑、连接 3306/3307、Git 提交、进入 E.19-B3、开启 `JOBPILOT_RUN_STARTUP_TEST`。

---

## 2. 缺陷 A：修复方案与依据

### 2.1 约束事实（只读核对）

| 来源 | 内容 |
|---|---|
| `V14` L100-104 | `FK3 (user_id, confirmation_log_id) → action_logs(user_id, id)` |
| `V14` L108-109 | `CHK-2: CHECK (evidence_type <> 'user_statement' OR confirmation_log_id IS NOT NULL)` |
| `ClaimAuditLog` 端口注释 | "设计规定必须指向一条已存在的 action_logs 行…时序不可颠倒：审计 → 证据 → 状态" |
| 枚举 `ClaimAuditAction` | `CLAIM_CONFIRM("claim_confirm")`（冻结设计列出的形态，未新增动作名） |

→ 因此"构造真实确认记录"= **通过生产端口 `JdbcClaimAuditLog.record(...)` 插入一条 `action_logs` 行**，再把它返回的主键传给证据。**不写裸 SQL、不伪造 id**。

### 2.2 修改内容（仅 1 个文件，+13 行）

`server/src/test/java/com/jobpilot/application/service/MaterialGenerationJdbcIntegrationTest.java`

| 位置 | 变更 |
|---|---|
| imports | 新增 `ClaimAuditAction`、`JdbcClaimAuditLog` |
| `seed()` | 在 `claimB` 之后先 `record(userB, CLAIM_CONFIRM, claimB.id(), null, null)` 取 `confirmationLogIdB`，再把该值作为 `NewEvidence` 的第 11 个参数（原为 `null`） |
| `cleanup()` | 新增 `DELETE FROM action_logs WHERE user_id IN (?,?)`（在删 `users` 之前） |

**关于 `cleanup()` 的必要性（如实说明）**：第一次只改种子后，测试体 7 例全过，但 `@AfterAll` 因 `fk_action_logs_user` 失败（`Run 1: cleanupAndClose:196->cleanup:548`）。原因是种子新产生的审计行引用了 userA/userB，而原 `cleanup()` 不删 `action_logs`。补这一行是让"种子新增的副作用"被对称清理，属同一测试的生命周期，**未改任何断言、未改生产代码**。

### 2.3 完整 diff

```diff
@@ imports
+import com.jobpilot.claim.audit.ClaimAuditAction;
 import com.jobpilot.claim.audit.ClaimAuditLog;
 import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
+import com.jobpilot.claim.audit.JdbcClaimAuditLog;

@@ seed()（claimB 之后）
+        // user_statement 证据必须引用一条<b>真实存在</b>的确认审计：
+        //   V14 FK3 (user_id, confirmation_log_id) → action_logs(user_id, id)
+        //   V14 CHK-2  user_statement → confirmation_log_id IS NOT NULL
+        // 生产路径是"先写审计、再写证据、最后改状态"（ddl-spec §3.7 顺序不可颠倒），
+        // 这里复用同一端口（ClaimAuditLog）按同一顺序构造，不伪造 id、不写裸 SQL。
+        long confirmationLogIdB = new JdbcClaimAuditLog(j).record(
+                userB, ClaimAuditAction.CLAIM_CONFIRM, claimB.id(), null, null);
         evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                 userB, claimB.claimId(), familyB, null, ClaimIds.newEvidenceId(),
                 EvidenceType.USER_STATEMENT, TEXT_SKILL,
-                null, com.jobpilot.claim.domain.StatementSource.MANUAL_EDIT, null, null,
+                null, com.jobpilot.claim.domain.StatementSource.MANUAL_EDIT, null,
+                confirmationLogIdB,
                 null, null, null, null));

@@ cleanup()
         jdbc.update("DELETE FROM jobs WHERE user_id IN (?, ?)", userA, userB);
+        // user_statement 证据现在引用真实确认审计（action_logs），FK fk_action_logs_user
+        // 要求先删审计再删用户——顺序与 ApprovalJdbcConcurrencyIntegrationTest#cleanup 一致。
+        jdbc.update("DELETE FROM action_logs WHERE user_id IN (?, ?)", userA, userB);
         jdbc.update("DELETE FROM users WHERE id IN (?, ?)", userA, userB);
```

### 2.4 文件哈希与格式

| 项 | 值 |
|---|---|
| 备份目录 | `backups/E19-B2-fix-20261203T113047Z/`（含原文件、`SHA256SUMS-BEFORE.txt`、`SHA256SUMS-AFTER.txt`） |
| BEFORE SHA-256 | `f7899e3ade0fc906dec1b3422c76d72d8b7e180359614b4bb80e9f8e8e763e6f` |
| **AFTER SHA-256** | **`7e5be64806c399d8ab5063acbb36343ffafa9f295e71376d9337b3ba10cd4d21`** |
| 行数 / 行尾 | 733 行 → 746 行；CR 733 → 746（**CRLF 保持**，无混行） |
| 编码 / BOM | UTF-8，**无 BOM**（前后一致） |

### 2.5 运行结果

| 次序 | 命令 | 结果 |
|---|---|---|
| 第 1 次（仅改种子） | `mvnw -Dtest=MaterialGenerationJdbcIntegrationTest test` | 测试 7 例全过，但 `Tests run: 8, Errors: 1`（`@AfterAll` 清理 FK 失败），BUILD FAILURE |
| 第 2 次（补 `cleanup` 一行） | 同上 | **`Tests run: 7, Failures: 0, Errors: 0, Skipped: 0`，BUILD SUCCESS，exit 0，4.126 s** |

数据库侧验证：成功运行的 `@AfterAll` 已把该轮创建的 2 个用户及其审计/证据/版本全部删除（库内该轮 `e10b-<本轮TAG>-*` 用户为 **0**）。

---

## 3. 缺陷 C：隔离复现过程与结论

### 3.1 复现矩阵（逐步收敛）

| 步骤 | 范围 | 结果 | 推论 |
|---|---|---|---|
| 1 | 全量 10 类（E.19-B2） | 18 例：1 FAIL / 2 ERROR | 基线 |
| 2 | **仅** `ApprovalJdbcConcurrencyIntegrationTest` | 18 例：**1 FAIL / 1 ERROR** | 少 1 个错误 → 存在跨类影响，但**主体失败不是跨类污染** |
| 3 | 仅 `#concurrentConsume_onlyOneWins` | 1 例：**FAIL**（line 509） | 单例即失败 → 类内/用例内缺陷 |
| 4 | 仅 `#concurrentApprove_sameVersion_singleRow` | 1 例：**ERROR**（42210） | 单例即失败 → 数据假设缺陷 |

**步骤 2 消除了"跨类污染"假设**：单独运行仍失败，说明不是被 MaterialGen 等前一阶段数据带坏。

### 3.2 根因 C-1：`concurrentApprove_sameVersion_singleRow` 批了"非当前版本"

| 证据 | 内容 |
|---|---|
| 种子（`seed()`） | `INSERT INTO application_versions ... VALUES (V1, …, version_no=1, 'cover', …), (V2, …, version_no=2, 'cover', …)` —— **同时建两个版本** |
| 用例（L320） | `new ApproveCommand(V1, null)` —— **批 V1** |
| 产品规则（`ApprovalService.approve` L199） | 锁后当前读：`currentVersion.id() != version.id()` → 抛 `APPROVAL_SUPERSEDED`（42210） |
| 同类其他用例 | L375/L431/L483/L691 等处**全部改批 V2**，并留有注释："N-1 裁决后 V1 是非当前版本，必须被 42210 拒绝" |

**结论**：该用例是本类中**唯一未随 N-1 裁决更新**的残留。它批 V1，而当前版本是 V2（`version_no` 最大者），故**必然** 42210。属**测试数据/假设陈旧**，不是产品缺陷。
（memory 模式下当前版本判定不生效，故此前被掩盖。）

### 3.3 根因 C-2：`concurrentConsume_onlyOneWins` 断言了不确定的竞争时序

失败点在 **L509**：`assertThat(countRejectAudit("concurrent_consume_lost")).isEqualTo(1)`（**不是**成功计数，前两条断言 L503/L504 已通过）。

`consume()` 单例复现后的库内证据：

| 对象 | 值 |
|---|---|
| `approvals#35` | `status=consumed`，`consumed_at=2026-11-29 00:00:00`（测试 CLOCK 基准） |
| `action_logs#81` | `approval_request` |
| `action_logs#82` | `approval_consume`（**成功方**） |
| `action_logs#83` | `approval_reject`，`after_json={"reason":"not_consumable:consumed"}`（**失败方**） |

对照 `ApprovalService.consume`：
- ③ 锁后当前读后即判 `status != APPROVED || consumedAt != null` → 审计 `not_consumable:<status>` + **40910**
- ⑤ CAS 失败 → 审计 `concurrent_consume_lost` + **40910**

**真实行锁下的时序**：胜者先拿锁并提交；败者在 ③ 的 `findByIdAndUserIdForUpdate`（当前读）看到 `consumed`，**在到达 CAS 之前**就返回 40910。因此审计理由必然是 `not_consumable:consumed`，而用例要求 `concurrent_consume_lost`。

**结论**：错误码行为符合契约（都是 40910），变的只是**内部审计理由**；用例把"某个特定交错"当成了稳定契约 → **测试过拟合**，不是产品缺陷。

### 3.4 关于全量运行多出的第 3 个错误（FK cleanup）

| 证据 | 内容 |
|---|---|
| 全量运行 | `reapproveConsumedVersionRejected` 的 `@BeforeEach` → `cleanup()` → `DELETE FROM users` 被 `fk_action_logs_user` 挡住 |
| 单类/单例运行 | **未出现**该错误 |
| 前置用例 | C-1 的失败发生在工作线程内（`future.get` 抛 42210），其拒绝审计由 `REQUIRES_NEW` 写入 |

**最可能机制（推断，未取得时序证据）**：工作线程的独立事务审计提交晚于下一个用例 `@BeforeEach` 的 `DELETE FROM action_logs`，造成"删用户时仍有引用"。之所以只在全量出现，是因为只有"失败用例紧接下一个用例"才触发。

**未定性，故不写入结论级判断**；建议后续以强制串行 + 审计提交后等待 200 ms 的方式验证（需授权改测试）。

---

## 4. 本轮数据库状态

| 表 | 本轮前 | 本轮后 | 说明 |
|---|---|---|---|
| users | 44 | **46** | +2：第一次修种子后 `@AfterAll` 失败留下的 998/999（清理未执行） |
| action_logs | 2 | **4** | +2：上述遗留用户的 `claim_confirm` 等审计；成功那轮已自清 |
| approvals | 1 | 1 | 901 的 `consumed` 行（C 复现残留，未清理） |
| application_versions | 52 | 52 | 含 VersionLimit 设计内 50 条 |
| applications / claims / claim_evidence | 2 / 4 / 2 | 2 / 4 / 2 | — |

**`e10b-*` 用户残留**（历史失败运行遗留，未删除——按共同禁止事项不得清理当前库数据）：
`951 / 952`（E.19-B2 全量那次）、`998 / 999`（本轮第一次修种子、`@AfterAll` 失败那次）。成功那轮（第 2 次）**零残留**。

**实例与容器未变**：UUID `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`；容器 `865b102e…`、`restarts=0`、`healthy`。

---

## 5. 命令与退出码

| 命令 | 退出码 |
|---|---|
| `sha256sum` / `diff -u`（备份与差异） | 0 |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest test`（单类） | **1**（1 FAIL / 1 ERROR） |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest#concurrentConsume_onlyOneWins test` | **1**（FAIL） |
| `mvnw -Dtest=ApprovalJdbcConcurrencyIntegrationTest#concurrentApprove_sameVersion_singleRow test` | **1**（ERROR） |
| `mvnw -Dtest=MaterialGenerationJdbcIntegrationTest test`（第 1 次） | **1**（`@AfterAll` FK） |
| `mvnw -Dtest=MaterialGenerationJdbcIntegrationTest test`（第 2 次） | **0**（BUILD SUCCESS） |
| `mysql -D jobpilot_test -e "SELECT ..."`（多次只读） | 0 |

---

## 6. 未执行事项

| 项 | 状态 |
|---|---|
| 修改 V14 / 其他迁移 / CHECK 约束 | 未执行 |
| 伪造 `confirmation_log_id` | 未执行（用生产端口生成真实审计 id） |
| 修改生产代码 / 其他测试类 / 任何断言 | 未执行 |
| 修改 `ApprovalJdbcConcurrencyIntegrationTest` | 未执行（C 仅允许分析与单跑） |
| 创建/删除 schema、重建容器/卷/库、恢复备份 | 未执行 |
| 修改 `TestDatabases` 指纹校验 | 未执行 |
| 连接 3306 / 3307 | 未执行 |
| 删除库内数据（含 `e10b-*` 残留） | 未执行 |
| `JOBPILOT_RUN_STARTUP_TEST` | 未开启 |
| Git commit / push | 未执行（0 commits） |
| 进入 E.19-B3 | 未进入 |

---

## 7. 残余风险与建议

| ID | 事项 | 建议 |
|---|---|---|
| R-1 | C-1 未修（批 V1） | 需授权把 L320 的 `V1` 改为 `V2`（1 行），与同类其他用例一致；**不得**改断言或产品规则 |
| R-2 | C-2 断言过拟合 | 需授权把 L509 的断言放宽为"审计理由 ∈ {`concurrent_consume_lost`, `not_consumable:consumed`}"，或改为只断言错误码 40910；属**改断言**，须显式批准 |
| R-3 | 全量第 3 错（FK）未定性 | 建议单独一轮"强制串行 + 审计落库等待"验证；需授权改测试等待逻辑 |
| R-4 | `e10b-*` 4 个残留用户 | 未清理。若要干净基线，需授权"按 email 前缀定向删除"或重建 `jobpilot_test` |
| R-5 | 本轮为验证 A 产生了额外写入 | 已在 §4 如实登记，未做任何清理 |
| R-6 | 修复后未重跑全量 76 例 | 本轮授权仅到"运行该测试类"；全量重跑需另行授权（预计 76 例中仅剩 C 的 2 例） |

---

## 8. 状态汇总

| 项 | 状态 |
|---|---|
| A：种子构造真实 `confirmation_log_id` | **PASS** |
| A：测试类 7/7 通过 | **PASS** |
| A：清理顺序补齐（`action_logs`） | **PASS** |
| A：文件哈希/diff/行尾/BOM 记录 | **PASS** |
| C：跨类污染假设 | **排除**（单类仍失败） |
| C：`concurrentApprove` 42210 根因 | **已定位**（批非当前版本） |
| C：`concurrentConsume` 断言失败根因 | **已定位**（审计理由因锁后当前读而异） |
| C：FK cleanup 错误 | **现象已记录，机制未定性**（标记待验证） |
| 未修改生产代码 / V1–V18 / 断言 | **PASS**（合规自证） |
| 保留数据库现场 | **PASS** |

---

## 9. 报告校验值

自引用文件无法在正文自证哈希，校验值见同名 `.sha256` 旁文件。

---

## 10. 停止确认

E.19-B2-R1 已完成并**停止**。未进入 E.19-B3，未 Git 提交，未清理数据库现场。等待人工验收与对 R-1/R-2/R-3/R-4 的单独授权决定。

# E.9-R1/R2 — Evidence `paragraph` 语义纠正（1-based + 可空）

- 阶段：E.9-R1 / E.9-R2（合并实施）
- 性质：冻结字段语义按正式裁决纠正 + 全链路测试回归
- 上游：E.9 只读核验报告 `docs/reports/E.9-claim-and-evidence-core-implementation.md`
- 正式裁决：R-1 `paragraph` 1-based；R-2 `paragraph` 允许 NULL 但键必须存在；G-1 超期提醒**本轮不实施**（TTL / 数据模型 / 迁移方案暂缓设计）
- 结论：**R-1 与 R-2 均已实现并通过真实 MySQL 验证**；迁移零改动、无 DDL 变更、无历史数据迁移、`mode=memory` 与 `reliable=false` 未动、前端未改、Git 未提交

---

## 1. 执行前核验（只读）

### 1.1 Git

```
branch=main   commits=0        （仓库从未提交，无 VCS 基线可比对）
```

### 1.2 paragraph 的产生与消费点（修改前）

| 环节 | 位置 | 修改前语义 |
|---|---|---|
| AI 服务（Python）产生 | `ai/app/services/resume_fact_extractor.py` L247 起 `paragraph = 0` 逐行 `+= 1`；L313 技能扫描 `text.count("\n", 0, start)` | **0-based** |
| AI 服务响应模型 | `ai/app/schemas/resume_facts.py` L61 `paragraph: int = Field(ge=0)` | 0 合法 |
| Spring 反序列化 | `AiServiceResumeFactExtractor.FactItem.paragraph` `int`；校验 `item.paragraph() < 0` 才拒绝 | 0 合法 |
| Spring 校验层 | `FactCandidateValidator.check()`：`expectedParagraph = countNewlines(...)`（统计 `\n` 个数，**不 +1**） | 0-based 期望 |
| 领域对象 | `ClaimLocator.paragraph` `int`，校验仅 `paragraph < 0` 拒绝；注释写"从 0 开始" | 0 合法 |
| 落库编解码 | `LocatorJson`：`paragraph` 用 `requireInt`（null 直接抛） | **不允许 null** |
| 视图层（4 处） | `EvidenceLocationService.LocatorView`、`ClaimEvidenceController.LocatorView`、`FactExtractionController.LocatorView`、`ClaimDtos.Locator` 均 `int paragraph` | 不可空 |

构造点统计：生产 `new ClaimLocator(` 2 处（`LocatorJson.read`、`ResumeFactExtractionService` L210），测试 44 处（15 个文件）。

### 1.3 `claim_evidence.locator` 的数据库约束（只读实测）

```
column: locator | json | nullable=YES | extra=            ← 无生成列
generated_cols=0
checks_on_claim_evidence=6                                ← 6 条 CHECK 全部与 locator 无关
                                                           （excerpt_no_confirmation / statement_needs_confirmation /
                                                             excerpt_needs_version / statement_shape / doc_needs_key /
                                                             no_self_supersede）
```

即：**数据库对 locator 的内部结构没有任何约束**（V14 未采纳 ddl-spec 中的 L-B 方案，只声明 `JSON NULL`）。因此 R-1/R-2 不需要任何 DDL 变更，也不存在数据库侧需要同步的范围校验。

### 1.4 既有 locator 数据（决定是否需要数据迁移）

```
jobpilot.claim_evidence          = 0 行
jobpilot_test.claim_evidence     = 0 行
jobpilot_test 表数 / 迁移        = 16 / 18（failed=0）
```

**结论：两库均无历史 locator 数据，R-1 的语义变更不涉及任何已落库 JSON 的含义改写，无需数据迁移。**（若将来存在历史数据，旧 0-based 值会比真实段落小 1，属于"静默改变含义"，必须走单独迁移方案——本轮不存在该情形。）

---

## 2. 生产代码修改清单（11 个文件）

| # | 文件 | 改动 | 理由 |
|---|---|---|---|
| 1 | `claim/domain/ClaimLocator.java` | `int paragraph` → `Integer paragraph`；校验改为 `paragraph != null && paragraph < 1` 拒绝；重写类注释（1-based + 可空 + 缺键≠null + page/paragraph 独立校验） | R-1 + R-2 的收敛点：所有构造路径都经过这里 |
| 2 | `claim/repository/LocatorJson.java` | `write`：`paragraph` 为 null 时写 `null` 字面量；`read`：`paragraph` 改用 `toInteger`（显式 null 合法），`char_start/char_end` 仍 `requireInt`（null 拒绝）；四键 `containsKey` 检查保留 | R-2：键必须存在、值可为 null、绝不折算 |
| 3 | `resume/extract/FactCandidateValidator.java` | `countNewlines` → `paragraphOf`（换行数 **+1**）；`candidate.paragraph() != null && != 期望值` 才判 `paragraph_mismatch` | R-1 校验基准；R-2 允许未知段落但仍拒绝错误值 |
| 4 | `resume/extract/ResumeFactExtractor.java` | `FactCandidate.paragraph` `int` → `Integer`，补字段注释 | 承载 null |
| 5 | `resume/extract/AiServiceResumeFactExtractor.java` | `FactItem.paragraph` `int` → `Integer`；非法判定 `item.paragraph() < 0` → `item.paragraph() != null && item.paragraph() < 1` | R-1：AI 侧返回 0 视为协议违规（整批 `ai_invalid_response`） |
| 6 | `claim/service/EvidenceLocationService.java` | `LocatorView.paragraph` → `Integer` | R-2：视图层不得把 null 变 0 |
| 7 | `claim/web/ClaimEvidenceController.java` | 同上 | 同上 |
| 8 | `resume/extract/FactExtractionController.java` | 同上 | 同上 |
| 9 | `claim/web/ClaimDtos.java` | `Locator.paragraph` → `Integer` | 同上 |
| 10 | `ai/app/schemas/resume_facts.py` | `paragraph: int = Field(ge=0)` → `paragraph: int \| None = Field(default=None, ge=1)` | R-1（`ge=1`）+ R-2（可空）；字段恒存在，FastAPI 序列化为 `null` |
| 11 | `ai/app/services/resume_fact_extractor.py` | 逐行扫描 `paragraph = 0` → `1`；技能扫描 `count("\n",0,start)` → `+1`；dataclass 字段 `int` → `int \| None`；模块 docstring 同步 | R-1 的真正**产生端**——不改这里，Spring 侧 1-based 校验会把所有候选判为 `paragraph_mismatch` |

> 关键点：`paragraph` 由 AI 服务产生、Spring 只做校验。**单改 Spring 会让全部候选被判不一致**（"改一半"比不改更糟），所以两端必须同一轮改完。

## 3. 测试修改清单（13 个 Java 文件 + 1 个 Python 文件）

| 文件 | 改动 | 类型 |
|---|---|---|
| `claim/repository/LocatorJsonTest.java` | 重写：14 → **22** 例。新增 `paragraph` 写入 null、null 完整往返、`page=null+paragraph=1`、`page=1+paragraph=null`、`paragraph=0` 拒绝、`-1` 拒绝、超 int 拒绝；删除"待裁决"说明 | 语义纠正 + 新增 |
| `claim/domain/ClaimDomainTest.java` | 9 → **11** 例。新增 `locatorParagraphIsOneBased`（1/2 合法、0 与 -3 拒绝）、`locatorParagraphMayBeNull`（page/paragraph 独立） | 新增 |
| `resume/extract/FactCandidateValidatorTest.java` | 12 → **16** 例。夹具段落按 1-based 重算（第 2 行=2）；`paragraphMismatchRejected` 改为"给 0-based 时代的 1 必须被拒"；新增 `firstParagraphIsOne`、`secondParagraphIsTwo`、`zeroParagraphRejected`、`nullParagraphAccepted` | 语义纠正 + 新增 |
| `claim/repository/JdbcClaimRepositoryTest.java` | 7 → **8** 例。新增 `locatorNullParagraphRoundTripsThroughMySql`：插入 `paragraph=null` → 读原始 JSON 断言键存在且为 null → 回读为 null | 新增（真实 MySQL） |
| `resume/extract/ResumeFactExtractionServiceTest.java` | 夹具计数器 `paragraph = 0` → `1` | 语义纠正 |
| `claim/web/ClaimEndpointTest.java` | `ClaimLocator(1, 0, 0, 7)` → `(1, 1, 0, 7)` | 语义纠正 |
| `resume/extract/FactExtractionEndpointTest.java` | 桩候选 `paragraph 1` → `2`（证据在第 2 行） | 语义纠正 |
| `claim/domain/ClaimEvidenceTest.java`<br>`claim/service/ClaimServiceExtractionTest.java`<br>`claim/service/ClaimServiceTest.java`<br>`claim/service/EvidenceLocationServiceTest.java`<br>`claim/service/MatchAdmissionRegressionTest.java`<br>`match/fact/ClaimBackedEvidenceSourceTest.java` | 共 16 处 `new ClaimLocator(..., 0, ...)` 的第二参数 0 → 1（纯夹具取值，断言不变） | 语义纠正 |
| `ai/tests/test_resume_fact_extractor.py` | 段落一致性断言 `count("\n")` → `count("\n")+1`（2 处）；新增 `test_first_line_paragraph_is_one`、`test_second_line_paragraph_is_two` | 语义纠正 + 新增（151 → **153** 例） |

---

## 4. BEFORE / AFTER SHA-256

备份目录：`backups/E9-R1-R2-20261129T134816Z/`（`server-main/`、`server-test/`、`ai/`，BEFORE 清单见 `SHA256SUMS`，AFTER 清单见 `AFTER-SHA256SUMS.txt`）

### 4.1 生产代码

| 文件 | BEFORE | AFTER |
|---|---|---|
| `ClaimLocator.java` | `4d7303d8a5c2d0cbb3395aaafd67cffa93ec8867fc8c35a209ce818efc49af1f` | `86244be4ce0a07f5d92b42dbdd2e39dd826a683793669898bf1fdcef80c3f8ee` |
| `LocatorJson.java` | `1d2c89c350b99999d1f609a77ec5db2664330a31b2845e65690ff2664ff25298` | `a0aebfa39ad4ad5655cec3d280c673fc07012078a2046e6c5781960c601dd06c` |
| `FactCandidateValidator.java` | `8ad7afee7068feb9224691ec3c176f4f833a21573746862fb12fae48313a803b` | `00491d49dbc8f7e6374002feab91c5f2406404868ce869cda80277a789e11d64` |
| `ResumeFactExtractor.java` | `2f0d6fc3b2849246a625dccb97ba309c7c450b5d766e3cced1b8b727a150f234` | `a85bdbf056843c020f979be88f718194c6e9210a50f969ba5d68bc51c868fcfb` |
| `AiServiceResumeFactExtractor.java` | `f1f9f4b79a49eb3c626e217acbe92548f46b119525561eb03de90d85e40b750c` | `d89aa69fa8f427a75b0bbba79ddd591b5720f04a61222ff0178c4c2b912c085e` |
| `EvidenceLocationService.java` | `cc2283354dbe0cf0517b23c321d8fd1a7ff1ce7522eaca5c68ec0b0b5c8f53ed` | `d510e5b6c8a5ec276d002c555814c7982769ac73e9f2f3d59388c4a9aef33520` |
| `ClaimEvidenceController.java` | `814ac029b95fd880ae06f8c2407b1e643510ca6a77e9b864738f01cfc8eb4c3d` | `bf0adbcda77a7091d8213bc613a413aa521578f3274d9020e3f0593076ada75a` |
| `FactExtractionController.java` | `a7bd44396e89d38e3e6cb826c01628d4454116596c5b93f1dd6d7b34819d223c` | `17b1b76928b402ce8b37a6f365e8f6657cfc103b774248c9e25559639075f086` |
| `ClaimDtos.java` | `7f13ffd68ecf94fdbbfb46c526744aef6cc42c4d90ad0cbb5dd549c57a18eb44` | `84fe5465e3f29a9afc1f55e70987d4fe30329f6538553e3044d7fbd17a66f282` |
| `ai/app/schemas/resume_facts.py` | `24cd9deb9202c6980b276ca056c7d797d5432cf5e0e917c24bdfdf9855352087` | `d0a11edd641686c0cb6cc669668e881aa9e0a94eeb67532574fccd209c1150ca` |
| `ai/app/services/resume_fact_extractor.py` | `f48e24f1a98ea1522712208ed6bd7408bd9288adedf5a71edb826b1a84a0c11f` | `8debd67b9e6c806d618e03439695c4f93a48a069cdbdb802172f61208e449002` |

### 4.2 测试代码（AFTER）

| 文件 | AFTER |
|---|---|
| `LocatorJsonTest.java` | `b9b6bdb8b6a3b90fe05b5beb5cdf085a0f0cd0f8950e1c5dab6d1adea9c9a521` |
| `ClaimDomainTest.java` | `89a35e0e81989dae0f3c92e4bfc87cc43cbe3daacded6e8815dd8f09d7cb0066` |
| `FactCandidateValidatorTest.java` | `839bb430bc21425619208cbe03c0cbca41d6fa85c5c8038548d8b079532d998f` |
| `JdbcClaimRepositoryTest.java` | `f563ef86aaef9f3651038811aac303b1ff7a24b574012d222d6e168f4c4e60ca` |
| `ResumeFactExtractionServiceTest.java` | `9523991fb4a6f5174cb2642c8af226878d9bb055045f2532ac14b8c9414f119b` |
| `ClaimEndpointTest.java` | `ea8737e3dc06fbb9e6417cc3404582fcbe628d6445edd1ce1c7afbf45ec46725` |
| `FactExtractionEndpointTest.java` | `de150d2e100548ed99652c5932051a01ee518e355ad81f179f26731f1caa4e72` |
| `ClaimEvidenceTest.java` | `ae1d2f592e282bb16fd11d4e830f17bf786ed95c064d2b4e7bb88bd3031b3fa6` |
| `ClaimServiceExtractionTest.java` | `f6367ea51e7a5e01ce1428512b5f08f3f68a59e2ecf02d030f2d4e69abf4b7cc` |
| `ClaimServiceTest.java` | `1e36a3dc55ce130e13a127a177d76af32a421a7c6c7886c54e97c0c2e9114908` |
| `EvidenceLocationServiceTest.java` | `f5efd7f22dd9450ed9b4a5db8d70d8fd4c082d8f531c572909f508f398d73def` |
| `MatchAdmissionRegressionTest.java` | `62d82e3affe350150ad90141c15f21bfb9f7ebc451ffa7fb0448a687d4960c21` |
| `ClaimBackedEvidenceSourceTest.java` | `20cc5f14f91c2bab2ce794a4cc98ea1a2a0daf406528f6d7f291753a85569cfd` |
| `ai/tests/test_resume_fact_extractor.py` | `a92ccaeb14a2e94d17859f5c68562d0f63403ccc100d0040e34db054c3ca8995` |

> **如实说明（BEFORE 缺失）**：`ClaimEndpointTest.java` 与 `FactExtractionEndpointTest.java` 未被开工前的文件筛选（条件是"含 `new ClaimLocator(` 或 `paragraph`"）命中——前者用的是全限定名 `new com.jobpilot.claim.domain.ClaimLocator(`，后者通过 `new FactCandidate(...)` 间接构造——因此**这两个文件的 BEFORE 哈希未留存**，仓库又无 Git 提交可回溯。它们的改动各只有 1 行（另加 1 行注释），原文逐字记录在 `backups/E9-R1-R2-20261129T134816Z/UNBACKED-EDITS.txt`，含义与其余测试夹具一致，不含生产行为变化。

## 5. 关键 diff 摘要

### 5.1 `ClaimLocator`（语义收敛点）

```diff
-        int paragraph,
+        Integer paragraph,
...
-        if (paragraph < 0) {
-            throw new IllegalArgumentException("paragraph 不能为负");
-        }
+        // E.9-R1：1-based；0 是历史上 0-based 实现的第一段，现已不合法
+        if (paragraph != null && paragraph < 1) {
+            throw new IllegalArgumentException("paragraph 若存在必须从 1 开始（1-based，0 与负数非法）");
+        }
```

### 5.2 `LocatorJson`（null 与缺键的分界线）

```diff
-                + ",\"paragraph\":" + locator.paragraph()
+                + ",\"paragraph\":"
+                + (locator.paragraph() == null ? "null" : locator.paragraph().toString())
...
-                requireInt(map.get("paragraph"), "paragraph"),
+                toInteger(map.get("paragraph"), "paragraph"),
```
`containsKey("paragraph")` 检查保留 → **缺键仍拒绝**；`char_start/char_end` 仍走 `requireInt` → **显式 null 仍拒绝**。

### 5.3 `FactCandidateValidator`（1-based 基准）

```diff
-        int expectedParagraph = countNewlines(resumeText, start);
-        if (candidate.paragraph() != expectedParagraph) {
+        // E.9-R1：1-based；E.9-R2：null = 无法确定段落，跳过一致性判定（不放行任何伪造值）
+        if (candidate.paragraph() != null && candidate.paragraph() != paragraphOf(resumeText, start)) {
             return "paragraph_mismatch";
         }
```
`paragraphOf()` = 起始偏移之前的换行符个数 **+ 1**。

### 5.4 AI 服务产生端

```diff
-    paragraph = 0
+    paragraph = 1
...
-            paragraph=text.count("\n", 0, start),
+            paragraph=text.count("\n", 0, start) + 1,
```
```diff
-    paragraph: int = Field(ge=0)
+    paragraph: int | None = Field(default=None, ge=1)
```

---

## 6. 1-based 实际证据

### 6.1 AI 服务真实执行（产生端）

```
$ .venv/Scripts/python.exe -c "... resume_fact_extractor.extract(text) ..."
text  = '专业技能：\n熟悉 Java\n熟悉 Redis\n'
line=2 start=6  text=熟悉 Java
line=3 start=14 text=熟悉 Redis
---
text  = '熟悉 Python\n'
[(1, 'Python')]
```

第一段 = **1**（历史实现为 0），每遇到一个换行递增。

### 6.2 校验层（Spring 侧）

- `firstParagraphIsOne`：文本 `"熟悉 Java\n熟悉 Redis\n"`，证据在偏移 0，段落 **1** → 通过
- `secondParagraphIsTwo`：同一文本，证据在偏移 6，段落 **2** → 通过；给 **1** → `paragraph_mismatch`
- `zeroParagraphRejected`：段落 **0** → `paragraph_mismatch`（第 0 段不存在）
- `paragraphMismatchRejected`：第 2 行的证据给 0-based 时代的 **1** → 拒绝（证明历史偏移量不再被接受）

### 6.3 全链路"0-based 残留会被抓出"的实证

首次全量回归（`/tmp/e9r-full.log`）暴露 3 处残留夹具，全部由新语义拦下，而非放行：

```
[ERROR] Tests run: 1039, Failures: 2, Errors: 1, Skipped: 1
[ERROR] FactExtractionEndpointTest.startExtractionSucceeds:145  validCount expected:<1> but was:<0>
[ERROR] FactExtractionEndpointTest.statsEndpointAggregates:261  createdCount expected:<1> but was:<0>
[ERROR] ClaimEndpointTest.listByResumeVersion:212  IllegalArgumentException: paragraph 若存在必须从 1 开始（1-based，0 与负数非法）
```

定位为 2 个测试夹具仍用旧取值（桩候选 `paragraph=1` 而证据在第 2 行；端点夹具 `ClaimLocator(1, 0, 0, 7)`），修正后全绿。**这三次失败本身就是"1-based 真正生效"的证据**。

---

## 7. NULL 编解码与落库往返证据

### 7.1 编码（纯 JVM）

```java
LocatorJson.write(new ClaimLocator(1, null, 0, 6))
  == "{\"page\":1,\"paragraph\":null,\"char_start\":0,\"char_end\":6}"     // paragraph 键在，值为 null
LocatorJson.read(JSON, "{\"page\":1,\"paragraph\":null,...}").paragraph() == null
LocatorJson.read(JSON, "{\"page\":1,\"char_start\":0,\"char_end\":4}")    → 抛 "locator 缺少四要素键"   // 缺键拒绝
```

### 7.2 真实 MySQL 落库 → 回读（`jobpilot_test`）

```
$ ./mvnw -o test -Dtest='JdbcClaimRepositoryTest#locatorNullParagraphRoundTripsThroughMySql'
Tests run: 1, Failures: 0, Errors: 0

$ SELECT id, user_id, evidence_id, locator FROM jobpilot_test.claim_evidence ORDER BY id DESC LIMIT 3\G
         id: 59
    user_id: 7
evidence_id: ev_8f2290333abe4b90
    locator: {"page": null, "char_end": 113, "paragraph": null, "char_start": 100}
```

- 四个键齐备；`paragraph` 以 **JSON null** 落库，键**未丢失**
- 回读 `read.locator().paragraph()` 断言为 `null`（未被折算成 0 或 1）
- 同一用例断言原始列文本 `contains("\"paragraph\": null")` 且 `doesNotContain("\"paragraph\": 0")`

---

## 8. 数据库约束核验

| 项 | 实测 | 结论 |
|---|---|---|
| `claim_evidence.locator` 列类型 | `json`，`nullable=YES`，`extra=空` | 无生成列，可存任意结构 |
| 该表生成列 | 0 | 不存在"由 locator 派生 paragraph"的列 |
| 该表 CHECK 数 | 6 | 全部为 evidence_type / version / confirmation_log / doc_key / 自指，**无一涉及 locator** |
| 历史 locator 数据 | `jobpilot`=0、`jobpilot_test`=0 | **无需数据迁移**；不存在"静默改变既有含义"的风险 |
| V14 哈希 | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` | 未改动 |

---

## 9. 测试执行统计

### 9.1 后端全量（`./mvnw -o clean test`，`JOBPILOT_RUN_STARTUP_TEST=true`，真实 MySQL @127.0.0.1:3307）

| 指标 | 数值 |
|---|---|
| 运行 | **1039** |
| PASS | **1038** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **1**（`AuthEndpointTest` 的 `assumeTrue(false)` 设计占位，**不计入 PASS**） |
| BUILD | **SUCCESS**（`FULL_EXIT=0`） |
| 上一轮（E.9） | 1024 / 1023 / 0 / 0 / 1 → 本轮 **+15** |

增量来源：`LocatorJsonTest` 14→22（+8）、`FactCandidateValidatorTest` 12→16（+4）、`ClaimDomainTest` 9→11（+2）、`JdbcClaimRepositoryTest` 7→8（+1）。

### 9.2 与本轮语义直接相关的类

| 测试类 | 数量 | 结果 |
|---|---|---|
| `LocatorJsonTest` | 22 | PASS |
| `ClaimDomainTest` | 11 | PASS |
| `ClaimEvidenceTest` | 5 | PASS |
| `FactCandidateValidatorTest` | 16 | PASS |
| `ResumeFactExtractionServiceTest` | 16 | PASS |
| `FactExtractionEndpointTest` | 8 | PASS |
| `ClaimEndpointTest` | 11 | PASS |
| `ClaimEvidenceEndpointTest` | 6 | PASS |
| `EvidenceLocationServiceTest` | 8 | PASS |
| `JdbcClaimRepositoryTest`（真实 MySQL） | 8 | PASS |

### 9.3 AI 服务

```
$ .venv/Scripts/python.exe -m unittest discover -s tests -t .
Ran 153 tests ... OK        （上一轮 151，本轮 +2）
```

### 9.4 编译

| 项 | 结果 |
|---|---|
| `./mvnw -o -q compile` | EXIT=0 |
| `./mvnw -o -q clean test-compile` | EXIT=0 |

> 未使用 Mock 替代需要验证的真实逻辑：1-based 的端到端语义由 Python 抽取器真实输出 + Spring 校验层 + 真实 MySQL JSON 往返三处共同支撑；NULL 往返走的是真实 `claim_evidence` 表。

---

## 10. 数据库与配置边界

| 项 | 状态 |
|---|---|
| V1–V18 迁移文件 | **零改动**（全部 mtime 仍为 11-27 / 11-28 / 11-29 早些时候；V11 的 11-29 17:34 来自 E.7-F 的既有修复，非本轮） |
| 新增迁移（V19） | **未创建** |
| Flyway repair / clean / migrate | **未执行** |
| `jobpilot`（主库） | **未被写入**：`claims=0 evidence=0 users=0 action_logs=0 history=18` |
| `jobpilot_test` | 结构未动（16 表 / 18 迁移 / failed=0）；本轮真实 MySQL 用例写入的 evidence 行（如 id=59）**按指令保留现场，未清理** |
| `app.persistence.mode` | 仍 `memory` |
| `reliable` | 仍 `false`（`ApprovalReliabilityHeaderFilter` 未改） |
| 前端 | **未修改**（`web/src/api/claims.ts`、`ClaimsView.vue` mtime 仍 11-28 16:42） |
| Git | `main`，**0 commits**，未提交 |

---

## 11. G-1 遗留说明（本轮不实施）

- **要求保留**：`pending_identity` 需"超期提醒 + 人工升级"，**不自动关闭**。
- **本轮状态**：未实施。TTL、数据模型、迁移方案按裁决"暂缓设计"。
- **已知阻断点**（沿用 E.9 结论，本轮未变）：
  1. 没有 `claim_families` 表——族状态存在配置项里，无处记录"进入待定的时间"；
  2. 没有 `pending_since` 之类时间戳列，无法计算超期；
  3. 项目未启用 `@EnableScheduling`，无定时任务基础设施。
- 因此 G-1 需要一次独立的最小迁移（极小 `claim_families` 表 + 只标记升级不自动关闭的定时任务），按边界要求须单独批准。**本轮未改 DDL、未新增迁移。**

## 12. 其他遗留与提示

1. **前端 TS 类型未同步**：`web/src/api/claims.ts`、`web/src/api/factExtraction.ts` 中 `paragraph: number` 未含 `null`。运行时不构成破坏（模板里 null 渲染为空字符串、无算术运算），按"不修改前端"的边界未动。若后续要让"无法确定段落"在前端有明确措辞，需一次前端小改（建议与 G-1 或下一个前端阶段合并）。
2. **AI 边界的"缺键 ≡ null"**：`FactItem.paragraph` 改为 `Integer` 后，AI 响应**缺少该字段**会被当作 `null`（= 无法确定段落）而非协议错误。这是 R-2 的直接推论（AI 侧字段本身可空），但比改动前宽松一点；落库契约不受影响——`LocatorJson.read` 仍要求键必须存在。若希望 AI 边界更严格（缺键即整批失败），需要一个能区分"缺失/null"的解析器，属后续可选加固。
3. **`paragraph` 越界值**：`ClaimLocator` 只保证 `≥ 1`，不校验"是否超过文本次数"；后者由 `FactCandidateValidator` 的一致性判定（与偏移所在行比对）在抽取链路完成。用户手输证据走另一条路径（已有 `chk_evidence_*` 与仓储长度校验），本轮未扩张。

---

## 13. 结论

| 问题 | 结论 |
|---|---|
| R-1 是否真正落地 | **是**——AI 产生端（Python）与 Spring 校验/领域/编解码/视图全部 1-based；`paragraph=0` 在 AI 边界、校验层、`LocatorJson`、`ClaimLocator` 四处均被拒绝 |
| R-2 是否真正落地 | **是**——`Integer` 全链路；`paragraph:null` 可编码、可落 MySQL JSON、可回读仍为 null；缺键拒绝；null 绝不折算 |
| 是否需要历史数据迁移 | **否**——两库 locator 均为 0 行；DB 对 locator 无结构约束 |
| 是否改动冻结 DDL / 迁移 | **否** |
| 是否通过真实 MySQL 验证 | **是**（`JdbcClaimRepositoryTest` 8/8，含 null 段落落库往返） |
| 全量测试 | 1039 运行 / 1038 PASS / 0 FAIL / 0 ERROR / 1 SKIPPED（不计 PASS） |
| `mode` / `reliable` / 前端 / Git | 仍 `memory` / 仍 `false` / 未改 / 0 commits |
| G-1 | 未实施，按裁决暂缓设计 |

**已停止，未开始任何后续阶段，未改变可靠性状态，未提交 Git。**

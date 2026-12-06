# E.9-R1-R2-AI-BOUNDARY-FIX — AI→Spring 边界缺键静默折算修复

- 阶段性质：**最小范围生产代码修复 + 定向测试**（用户已批准方案 A）
- 只修一件事：AI 响应中 **locator 必需键缺失**被静默当作 `null` 接收的问题
- 结论：**已修复**；缺键 → `ai_invalid_response`（整批拒绝、无部分成功、不建任何业务记录）；显式 `null` 的既有语义（`paragraph` / `page` 合法）**未改变**
- 边界：迁移零改动、无 V19、无 DDL、`mode=memory`、`reliable=false`、前端未改、Git 未提交

---

## 1. 修改文件列表

| # | 文件 | 类型 | 说明 |
|---|---|---|---|
| 1 | `server/src/main/java/com/jobpilot/resume/extract/AiServiceResumeFactExtractor.java` | 修改（生产） | `parse()` 改两段式：`readTree` → 键存在性预检 → `treeToValue`；新增 2 个常量 + 1 个私有判定方法；类注释同步纠正 |
| 2 | `server/src/test/java/com/jobpilot/resume/extract/AiServiceResumeFactExtractorParseTest.java` | **新增**（测试） | 16 例，全部走 `parse()` 真实入口 |

未改动：V1–V18、`pom.xml`、前端、`application.yml`、`ApprovalReliabilityHeaderFilter`、任何 DDL/迁移脚本。

## 2. BEFORE / AFTER SHA-256

备份目录：`backups/E9-R1-R2-AI-BOUNDARY-20261129T141044Z/`（`SHA256SUMS` = BEFORE，`AFTER-SHA256SUMS.txt` = AFTER）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `AiServiceResumeFactExtractor.java` | `d89aa69fa8f427a75b0bbba79ddd591b5720f04a61222ff0178c4c2b912c085e` | `3e6b2bb6d53dc43e3441be1bca83ff5f1e1a596a0ee11975da6a668aa759e1ff` |
| `AiServiceResumeFactExtractorParseTest.java` | —（新文件，无 BEFORE） | `3db49cfa2b1d56ede07765814b90233a6b8b438f441daf894231039642c540a3` |

生产文件改动量：**82 行**（含注释/文档），逻辑改动集中在 `parse()` 的 12 行与 1 个 30 行判定方法。

## 3. 生产代码 diff（核心部分）

```diff
+    /**
+     * 每个候选块必须出现的键。
+     * <p>{@code confidence} 不在其列：AI 契约不提供该字段（Spring 侧恒为 null），
+     * 若强制要求存在会把所有正常响应判为非法。
+     */
+    private static final List<String> REQUIRED_CANDIDATE_KEYS = List.of(
+            "category", "factText", "evidenceText", "startOffset", "endOffset", "paragraph", "page");
+
+    /** 字符锚点：键必须存在且不得为 null（显式 null = 无法定位；类型校验仍交给 Jackson）。 */
+    private static final List<String> REQUIRED_NON_NULL_KEYS = List.of("startOffset", "endOffset");
```

```diff
-    private ExtractionOutcome parse(String responseBody) {
+    ExtractionOutcome parse(String responseBody) {
         ...
         ExtractResponse response;
         try {
-            response = mapper.readValue(responseBody, ExtractResponse.class);
+            // ① 成树 + 键存在性预检：必须在 record 反序列化之前（缺键与显式 null 的唯一分界点）
+            JsonNode root = mapper.readTree(responseBody);
+            if (!hasAllRequiredCandidateKeys(root)) {
+                log.warn("resume fact extraction response rejected: missing_required_key");
+                return ExtractionOutcome.failure("ai_invalid_response");
+            }
+            // ② 成对象：未知字段仍由 FAIL_ON_UNKNOWN_PROPERTIES 拒绝（行为不变）
+            response = mapper.treeToValue(root, ExtractResponse.class);
         } catch (RuntimeException ex) {
             log.warn("resume fact extraction response rejected: {}", ex.getClass().getSimpleName());
             return ExtractionOutcome.failure("ai_invalid_response");
         }
```

```java
    private static boolean hasAllRequiredCandidateKeys(JsonNode root) {
        if (root == null) { return false; }
        JsonNode candidates = root.get("candidates");
        if (candidates == null || !candidates.isArray()) {
            return true;                       // 交给既有结构校验统一归为 ai_invalid_response
        }
        for (JsonNode candidate : candidates) {
            if (candidate == null || !candidate.isObject()) { return false; }
            for (String key : REQUIRED_CANDIDATE_KEYS) {
                if (!candidate.has(key)) { return false; }      // has() 对 "k":null 返回 true
            }
            for (String key : REQUIRED_NON_NULL_KEYS) {
                JsonNode value = candidate.get(key);
                if (value == null || value.isNull()) { return false; }
            }
        }
        return true;
    }
```

**关键语义**：`JsonNode.has(key)` 对 `"paragraph": null` 返回 `true`（值是 `NullNode` 而非缺失），对"没有该键"返回 `false`。这就是"缺键 vs 显式 null"的分界线，且**不需要**关闭 `paragraph` 可空、**不需要** `FAIL_ON_MISSING_CREATOR_PROPERTIES`。

`parse` 由 `private` 改为**包内可见**，只为让测试命中真实入口（不改任何运行行为）；这一点已在 javadoc 明确写出。

## 4. A–N 逐项结果（全部经 `parse()` 真实入口）

| 项 | 输入 | 期望 | 实测 | 结论 |
|---|---|---|---|---|
| A | 四键齐备，`paragraph:null` | 接受 | 接受，`paragraph()` 为 `null`（未折算） | **PASS** |
| B | 四键齐备，`paragraph:1` | 接受 | 接受，`paragraph()==1` | **PASS** |
| C | 缺 `paragraph` 键 | `ai_invalid_response` | `ai_invalid_response`，候选为空 | **PASS** |
| D | 缺 `page` 键 | `ai_invalid_response` | 同上 | **PASS** |
| E | 缺 `startOffset` | `ai_invalid_response` | 同上 | **PASS**（见 §4.1 说明） |
| F | 缺 `endOffset` | `ai_invalid_response` | 同上 | **PASS**（同 §4.1） |
| G | `startOffset:null` | `ai_invalid_response` | 同上 | **PASS**（同 §4.1） |
| H | `endOffset:null` | `ai_invalid_response` | 同上 | **PASS**（同 §4.1） |
| I | `paragraph:0` | 按既有规则拒绝 | `ai_invalid_response` | **PASS** |
| J | `paragraph:-1` | 按既有规则拒绝 | `ai_invalid_response` | **PASS** |
| K | `confidence` 缺省 | 不得因预检被拒 | 接受，`confidence()` 为 `null` | **PASS** |
| L | `confidence:null` 显式 | 按现有契约 | 接受，`confidence()` 为 `null` | **PASS** |
| M | 第二项缺 `paragraph` | 整批拒绝、无部分成功 | `ai_invalid_response` 且 `candidates()` 为空 | **PASS** |
| N | 未知字段 | 维持 `FAIL_ON_UNKNOWN_PROPERTIES` | `ai_invalid_response` | **PASS** |
| 附加 | `category` / `factText` / `evidenceText` 缺键 | 拒绝 | 三条均 `ai_invalid_response` | **PASS** |
| 附加 | `candidates` 缺失 / 非 JSON / 空白 / 空数组 | 维持原行为 | 前三条拒绝；空数组为"成功但零候选"（原行为） | **PASS** |

### 4.1 如实说明：E/F/G/H 修复前就已"拒绝"，本轮是**回归护栏**而非新行为

负向对照（用与旧 `FactItem` 同形的 record 直接 `readValue`，旧代码路径）：

```
[NEG-C] 缺 paragraph        -> ACCEPTED paragraph=null      ← 本次真正修复的缺陷
[NEG-E] 缺 startOffset      -> REJECTED MismatchedInputException
[NEG-G] startOffset=null    -> REJECTED MismatchedInputException
```

Jackson 3 对 **primitive `int` 创建器属性**的缺键/显式 `null` 会抛 `MismatchedInputException`（旧代码 `catch (RuntimeException)` 后同样归为 `ai_invalid_response`）。因此：

- **C、D 是本轮实质修复**（`Integer paragraph` / `Integer page` 对缺键与 null 都返回 null，旧代码无法区分）；
- **E、F、G、H 固化的是"当前已成立、但只因字段是 `int` 才成立"的保护**——一旦有人把 `startOffset` 改成 `Integer`（例如为了允许显式 null），保护会立刻消失。新预检把这条保护写成显式约束，不依赖字段类型。

## 5. 测试运行统计

| 套件 | 运行 | 通过 | 失败 | 错误 | 跳过 | 结论 |
|---|---|---|---|---|---|---|
| `AiServiceResumeFactExtractorParseTest`（新增） | 16 | 16 | 0 | 0 | 0 | PASS |
| 相邻三类（`ResumeFactExtractionServiceTest` / `FactCandidateValidatorTest` / 本类） | 48 | 48 | 0 | 0 | 0 | PASS |
| **Spring 全量** `./mvnw -o clean test` | **1055** | **1054** | **0** | **0** | **1** | **BUILD SUCCESS** |
| AI 服务 `.venv/Scripts/python.exe -m unittest discover` | 153 | 153 | 0 | 0 | 0 | OK |

- 全量对比上一轮（E.9-R1/R2）：1039 → **1055**，增量 **+16**（即新测试类），无既有用例被改。
- 唯一 SKIPPED 是 `AuthEndpointTest` 的 `assumeTrue(false)` 设计占位，**未计入 PASS**。
- 未使用 Mock 替代：测试直接调用 `parse()` 真实路径，含真实 `JsonMapper`（`FAIL_ON_UNKNOWN_PROPERTIES` 开启）。

## 6. 实际执行命令与退出码

```bash
# 编译
./mvnw -o -q compile
# → COMPILE_EXIT=0

./mvnw -o -q test-compile
# → COMPILE_EXIT=0

# 定向
./mvnw -o test -Dtest='AiServiceResumeFactExtractorParseTest' -DfailIfNoTests=false
# → Tests run: 16, Failures: 0, Errors: 0, Skipped: 0 ; EXIT=0

./mvnw -o test -Dtest='AiServiceResumeFactExtractorParseTest,ResumeFactExtractionServiceTest,FactCandidateValidatorTest' -DfailIfNoTests=false
# → Tests run: 48, Failures: 0, Errors: 0, Skipped: 0 ; EXIT=0

# 全量（干净构建 + 真实 MySQL）
./mvnw -o -q clean test-compile            # OFFLINE_CLEAN_COMPILE_EXIT=0
JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o test
# → Tests run: 1055, Failures: 0, Errors: 0, Skipped: 1 ; FULL_EXIT=0 ; BUILD SUCCESS

# AI 服务
.venv/Scripts/python.exe -m unittest discover -s tests -t .
# → Ran 153 tests ... OK ; AI_EXIT=0
```

环境：`DB_HOST=127.0.0.1 DB_PORT=3307 DB_NAME=jobpilot`，`JOBPILOT_RUN_STARTUP_TEST=true`（仅进程级，跑完已 unset）。

## 7. 数据库写入情况

| 库 | 结果 |
|---|---|
| `jobpilot`（主库） | `claims=0  claim_evidence=0  users=0  action_logs=0  flyway_schema_history=18` —— **零写入** |
| `jobpilot_test` | `claim_evidence=0  claims=1  表数=16`；行数变化全部来自 JDBC 集成测试自身的 `@BeforeEach` 清理/写入，**未做任何手工清理** |

本轮修复点（`parse()`）在**任何数据库写入之前**：键缺失直接返回 `ai_invalid_response`，`ResumeFactExtractionService` 不会构造 `Claim`/`ClaimEvidence`，也没有"先写一半再失败"的路径（M 用例断言整批候选为空即是该保证的下游表现）。

## 8. `persistence.mode` / `reliable` 状态

```
application.yml → app.persistence.mode: memory     （未改）
ApprovalReliabilityHeaderFilter                  （未改，仍 in_memory / false）
```

## 9. Git 状态

```
branch=main   commits=0    （无提交；本轮未 git add/commit）
```

## 10. 未备份文件与其他审计偏差（如实记录）

1. **`AiServiceResumeFactExtractorTest` 不存在**。任务清单把它列为"需核验的既有文件"，但基线中 `src/test/java/com/jobpilot/resume/extract/` 只有 `FactCandidateValidatorTest`、`FactExtractionEndpointTest`、`ResumeFactExtractionServiceTest`，全仓 `src/test` **没有任何对 `AiServiceResumeFactExtractor` 的引用**。因此本轮是**新建**测试类（`AiServiceResumeFactExtractorParseTest`），而不是扩展既有类。这不是实现缺陷，但属于任务描述与实际基线不一致，按"如基线与已验收版本不一致立即停止并报告"的要求在此明示（该不一致不影响其他一切已验收产物，故未停止）。
2. **`parse()` 的可见性由 `private` 改为包内可见**。目的仅为满足"测试必须经过 `parse()` 真实入口"；无行为变化，已在 javadoc 写明。若验收要求生产签名 100% 不变，替代方案是改用 `MockRestServiceServer` 驱动 `extract()`，需另行批准（不在方案 A 范围内）。
3. **新测试文件无 BEFORE 哈希**（新建）。生产文件 BEFORE 已备份。
4. 类注释中"缺字段立刻失败"的旧表述**与行为不符**（只有未知字段会失败），本轮一并纠正；这是文档修正，不是行为变更。
5. `startOffset`/`endOffset` 的类型校验**仍交给 Jackson**（未在预检里额外收紧），避免把"数字字符串可被强转"这类既有宽松行为一并改掉——即本轮只加"键必须存在且非 null"，不改其他字段语义。

## 11. 结论

| 问题 | 结论 |
|---|---|
| AI 响应缺 `paragraph` 键是否会被静默折算为 null | **不再会**：整批 `ai_invalid_response`，候选为空 |
| 缺 `page` / `startOffset` / `endOffset` 键 | 一律 `ai_invalid_response` |
| `paragraph:null` / `page:null` 是否仍合法 | **是**（未重新禁止） |
| `confidence` 缺省是否被误伤 | **否**（可选、可空，语义未变） |
| 是否启用 `FAIL_ON_MISSING_CREATOR_PROPERTIES` | **未启用**（按指令） |
| 未知字段行为 | 不变（`FAIL_ON_UNKNOWN_PROPERTIES`） |
| 是否产生部分成功 / 半截业务记录 | **否** |
| 全量测试 | 1055 运行 / 1054 通过 / 0 失败 / 0 错误 / 1 跳过 |
| Git / 迁移 / mode / reliable / 前端 | 0 commits / 零改动 / memory / false / 未改 |

**已停止，等待人工验收。**

# E.10-A — 岗位匹配的 Claim 消费链路

- 阶段性质：正式业务代码开发（补齐真实缺口，禁止重复实现）
- 结论：**生产消费链路已接通并修复两处缺陷**（来源标签硬编码、内部查询失败 vs 确无事实不区分）；全量 1071 测试通过
- 边界：迁移零改动、无 V19、无 DDL、`mode=memory`、`reliable=false`、前端未改、Git 未提交

---

## 1. 实际生产消费链路图（核验后的真实接线）

```
MatchController → MatchService.create(userId, jobId, resumeId, resumeVersionId)
      │ ① job 归属校验（jobs.findByIdAndUserId）→ 40405
      ▼
   loadEvidence()
      └─ ResumeEvidenceSource.load(userId, resumeId, resumeVersionId)
            │  装配由 MatchConfiguration 按 app.match.evidence-source 二选一
            │    ├─ resume_text（默认）→ TextResumeEvidenceSource   （E.4-A 原文逐行）
            │    └─ claims           → ClaimBackedEvidenceSource    （★ 事实层）
            ▼
         ClaimBackedEvidenceSource.load()
            │  ① resume 归属（findByIdAndUserId）
            │  ② version 归属（findByIdAndResumeAndUser）
            ▼
         ClaimService.factsForResumeVersion(userId, resumeVersionId)
            │  = evidence.findCurrentByResumeVersion(userId, rvid)     ← 简历摘录
            │  + evidence.findCurrentByType(userId, USER_STATEMENT)    ← 用户陈述画像
            ▼
         admitFacts()（唯一准入判定点，匹配/生成共享）
            │  ① 证据未被替代（superseded_by_evidence_id IS NULL）
            │  ② ClaimAdmissionPolicy：未删除 + verified + family 非 pending_identity
            │  ③ D-1 方案 A：同族只取最新版本；最新未 verified → 整族缺席，不回退
            │  ④ 该版本至少一条当前证据
            ▼
         toExcerpt()：user_statement → 无锚点；resume_excerpt → 逐字校验（失败整份抛错）
            ▼
         ResumeEvidenceBundle(..., SOURCE_CLAIMS)
      │ ② 调 AI 提取要求（HMAC）→ 失败 503/422
      ▼
   MatchingEngine.evaluate() → 报告 evidenceSource = 证据包声明值（★ E.10-A 修正）
      │ ③ 写 job_matches；④ 回读落库形状返回
```

**关键结论**：`MatchService` → `ResumeEvidenceSource` → `ClaimService.factsForResumeVersion` 这条链路**在基线已真实存在并有装配**（`MatchConfiguration` 的 `@ConditionalOnProperty` 二选一，`ClaimBackedEvidenceSource` 有单测）。E.10-A 没有重写它，而是修了两个**链路上的真实缺陷**，并补上"服务级"证据。

## 2. 基线「已有」vs「缺失」（逐条核对，不靠类名推断）

| E.10-A 要求 | 基线状态 | 证据 |
|---|---|---|
| 非最新版本过滤 | ✅ 已有（`admitFacts` ③ D-1 方案 A） | `ClaimService.admitFacts` L503-513 |
| pending_identity 排除 | ✅ 已有（`ClaimAdmissionPolicy`） | `ClaimAdmissionPolicy.evaluate` |
| 未验证/删除排除 | ✅ 已有（`!isVerified` / `isDeleted`） | 同上 |
| 跨用户隔离 | ✅ 已有（所有查询带 `userId`） | `factsForResumeVersion` L438 |
| user_statement 进画像、不伪造锚点 | ✅ 已有（`findCurrentByType` + `ofClaimStatement` 固定 null） | `ClaimBackedEvidenceSource.toExcerpt` |
| user_statement 不冒充简历事实 | ⚠️ **部分缺失**：证据带 `origin=claim_evidence`，但**无 `claimSourceType`**，无法在报告里区分"简历解析"vs"用户填写" | `MatchViews.Evidence` 无来源字段 |
| 追溯 Claim 版本 | ⚠️ **部分缺失**：有 `claimId/claimFamilyId/evidenceId`，但**无 `claimVersionNo`** | `EvidenceExcerpt` 无版本字段 |
| **来源标签** | ❌ **缺陷**：`MatchingEngine.EVIDENCE_SOURCE` 硬编码 `"resume_text"`，claims 模式也会打成 `resume_text` | `MatchingEngine` L71、L170 |
| **内部失败 vs 确无事实** | ❌ **缺陷**：`factsForResumeVersion` 抛 `RuntimeException` 会原样穿透，被当成"证据源异常"而非"依赖故障" | `ClaimBackedEvidenceSource.load` |
| 无事实不伪造 0 分 | ✅ 已有（`scoreTotal=null` + `insufficient_evidence`） | `MatchingEngine` + `OverallVerdictAggregator` |
| claims 模式生产接线 | ✅ 已有 Bean + 条件装配，但**无容器级接线测试**（"代码在、线没接"无法排除） | `MatchConfiguration` |

→ **本轮真实缺口 = 3 处**：① 来源标签硬编码；② 内部查询失败与"确无事实"不区分；③ 追溯信息缺失（claimVersionNo + claimSourceType）。外加 1 处"接线无测试"的验证空白。

## 3. 修改文件（7 生产 + 2 测试）

| # | 文件 | 类型 | 改动 |
|---|---|---|---|
| 1 | `match/fact/ResumeEvidenceBundle.java` | 生产 | 新增 `evidenceSource` 字段 + `SOURCE_RESUME_TEXT`/`SOURCE_CLAIMS` 常量 + 兼容构造 |
| 2 | `match/domain/EvidenceExcerpt.java` | 生产 | 新增 `claimVersionNo`、`claimSourceType` 两个追溯字段 + 校验 |
| 3 | `match/fact/ClaimBackedEvidenceSource.java` | 生产 | ① 返回 `SOURCE_CLAIMS`；② 摘录/陈述均携带版本与来源；③ 包裹 `factsForResumeVersion` 的 `RuntimeException` 为 `facts_query_failed` |
| 4 | `match/fact/EvidenceSourceException.java` | 生产 | 新增带 cause 的 3 参构造器 |
| 5 | `match/engine/MatchingEngine.java` | 生产 | 删除硬编码 `EVIDENCE_SOURCE` 常量，报告改用 `context.evidence().evidenceSource()` |
| 6 | `match/api/MatchViews.java` | 生产 | `Evidence` 增加 `claimVersionNo`、`claimSourceType`（历史报告解码为 null，向后兼容） |
| 7 | `match/service/MatchService.java` | 生产 | `loadEvidence` 映射 `facts_query_failed → 50301 DEPENDENCY_UNAVAILABLE` |
| 8 | `match/service/MatchClaimFactsIntegrationTest.java` | 测试（新） | 13 例服务级验证 |
| 9 | `match/config/MatchEvidenceSourceWiringTest.java` | 测试（新） | 3 例容器接线验证 |

## 4. 生产代码 diff（逻辑要点，非逐行）

**① 来源标签由证据包声明，引擎不再硬编码：**
```diff
-    /** 证据来源标识（本版本无 Claim）。 */
-    public static final String EVIDENCE_SOURCE = "resume_text";
...
-                buildRecommendations(results, summary),
-                EVIDENCE_SOURCE);
+                buildRecommendations(results, summary),
+                context.evidence().evidenceSource());   // claims 模式曾被硬编码成 resume_text
```

**② 追溯字段：**
```diff
 public record EvidenceExcerpt(..., String verificationStatus,
-        ) {
+        Integer claimVersionNo, String claimSourceType) {
```

**③ 内部失败 vs 确无事实：**
```diff
+        try {
+            facts = claimService.factsForResumeVersion(userId, resumeVersionId);
+        } catch (RuntimeException ex) {
+            throw new EvidenceSourceException("facts_query_failed", "读取事实库失败…", ex);
+        }
```

**④ 错误映射：**
```diff
+                case "facts_query_failed" ->
+                        new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, ex);
```

## 5. 测试用例（13 + 3，全部 PASS）

| # | 用例 | 结果 |
|---|---|---|
| 1+5 | 同族多版本只消费最新版本，旧版本不重复进入 | PASS |
| 2 | pending_identity 排除（即使 verified） | PASS |
| 3 | verified user_statement 参与不同岗位匹配 | PASS |
| 4 | user_statement 无锚点、`claimSourceType=user_provided`（不伪装简历解析） | PASS |
| 5b | 最新版本未验证 → 整族缺席，不回退 | PASS |
| 6 | REJECTED 排除（模型无 CONFLICTING 状态，冲突在 verdict 层表达） | PASS |
| 7 | NEEDS_REVIEW 排除 | PASS |
| 8 | 其他用户 Claim 不进入 | PASS |
| 9 | userId 来自认证上下文，换身份只 40405 且不落库 | PASS |
| 10 | 内部查询失败 → 503 依赖不可用，不落库 | PASS |
| 11 | 无事实 → scoreTotal=null（不伪造 0 分）+ insufficient_evidence | PASS |
| 12 | claims 模式报告 `evidenceSource=claims`（修复前为 resume_text） | PASS |
| 13 | resume_text 模式仍 `resume_text`（不漂移） | PASS |
| W1 | 默认装配 TextResumeEvidenceSource | PASS |
| W2 | `evidence-source=claims` 装配 ClaimBackedEvidenceSource | PASS |
| W3 | 非法取值绑定阶段失败 | PASS |

## 6. 命令、退出码与汇总

| 命令 | 结果 |
|---|---|
| `./mvnw -o -q compile` / `test-compile` | EXIT=0 |
| `./mvnw -o test -Dtest='MatchClaimFactsIntegrationTest'` | 13/13，EXIT=0 |
| `./mvnw -o test -Dtest='MatchEvidenceSourceWiringTest'` | 3/3，EXIT=0 |
| `./mvnw -o test -Dtest='com.jobpilot.match.**.*Test'` | 126/126，EXIT=0 |
| `JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o clean test` | **1071 运行 / 1070 通过 / 0 失败 / 0 错误 / 1 跳过**，BUILD SUCCESS |

全量对比上一轮（E.9-R1-R2-AI-BOUNDARY-FIX）：1055 → **1071**，增量 **+16**（13 服务级 + 3 接线）。唯一 SKIPPED 仍为 `AuthEndpointTest` 的 `assumeTrue(false)` 占位，**未计入 PASS**。AI 服务未修改，未运行（如实记录，不声称通过）。

## 7. 多租户隔离验证

- `ClaimBackedEvidenceSource.load` 第一步 `resumes.findByIdAndUserId(resumeId, userId)`，第二步 `versions.findByIdAndResumeAndUser`，第三步 `claimService.factsForResumeVersion(userId, …)` —— **三层 userId 贯穿**。
- 用例 8：同一 `resume_version_id` 下给 OTHER 用户种 verified 事实，当前用户匹配输入为空。
- 用例 9：同一命令换身份执行 → 职位归属校验先 40405，**不泄露资源存在性**，且不落库。

## 8. 数据库写入情况

| 库 | 结果 |
|---|---|
| `jobpilot`（主库） | `jobs=0 matches=0 claims=0 evidence=0 users=0 history=18` —— **零写入** |
| `jobpilot_test` | 仅 JDBC 集成测试自身的写入（jobs=75、matches=1、claims=1），**未手工清理** |

本轮新增测试全部用内存替身（InMemory 仓储 + mock 简历/版本），不写数据库。

## 9. `persistence.mode` / `reliable`

```
application.yml → app.persistence.mode: memory   （未改）
ApprovalReliabilityHeaderFilter                    （未改，仍 in_memory / false）
前端 matches.ts 未改；V1–V18 未改；未建 V19；未执行 migrate/repair
```

## 10. Git 状态与审计偏差（如实记录）

**Git**：`branch=main`、`commits=0`，本轮未提交。

**审计偏差 4 项**：

1. **换行符被改写**：`cp` 备份保留了源文件原有的 LF 行尾（如 `EvidenceExcerpt.java` 本就是 LF），而 `Write` 工具改写时我最初产生了 CRLF/混合。事后发现**项目本身 CRLF 与 LF 混用**（`MatchServiceTest` 是 CRLF、`ClaimBackedEvidenceSourceTest` 是 LF），不存在统一惯例。最终把本轮改动的文件统一为 CRLF（与多数文件一致），并再次 `clean test-compile` + 全量验证通过。**影响**：`SHA256SUMS` 里的 BEFORE 哈希与 AFTER 哈希对换行差异敏感，不能直接相减得出"净改动字节"；逻辑 diff 才是本报告 §4 给出的内容。
2. **`EvidenceSourceException.java` 未备份**：它不在开工前预列的备份清单里（改动是新增一个 3 参构造器，仅此一处）。BEFORE 内容可从当前文件删除 3 参构造器还原，未留存 BEFORE 哈希。
3. **两个新测试文件无 BEFORE**（新建）。
4. **`MatchingEngine.EVIDENCE_SOURCE` 常量被删除**：若外部有引用会编译失败；已 `grep` 确认全仓仅 `MatchingEngine` 自身引用，删除后编译通过（`MatchProperties.EVIDENCE_SOURCE_*` 常量仍在，仅引擎不再硬编码）。

## 11. 冻结设计缺口的如实报告（未擅自处理）

- **「内部验证失败 vs 确无事实」在 `factsForResumeVersion` 层面仍是"空列表"语义**：`admitFacts` 对"查不到任何证据行"与"查到了但都不合格"都返回 `List.of()`。本轮在 `ClaimBackedEvidenceSource` 层用 try/catch 区分了"抛异常（依赖故障→503）"与"空列表（证据不足）"，这是**最小且不侵入 ClaimService 契约**的做法。若未来要在更深层做结构化区分（比如返回 `Result` 而非 `List`），需改 `ClaimService` 公共签名，属更大范围重构，未在本轮擅自进行。
- **匹配结果追溯未落到独立列**：`claimVersionNo/claimSourceType` 现在随 `job_matches.reasons` 的 JSON 证据段落库（`MatchViews.Evidence` 已含这两个字段），**未新增 DDL 列**。这满足"可追溯、可审计"，且历史报告解码为 null 向后兼容。若需要结构化查询（例如"按 claim 查所有匹配"），需新增列/索引，属冻结 DDL 变更，未做。

---

## 结论

| 问题 | 结论 |
|---|---|
| 匹配是否真实消费 Claim 可信事实 | **是**（服务级 13 例端到端验证） |
| 最新版本 / pending_identity / 非 verified / 跨用户过滤 | **均已生效**（复用既有 `admitFacts`，非本轮新增） |
| user_statement 进画像且不伪造锚点、不冒充简历事实 | **是**（新增 `claimSourceType` 显式区分） |
| 匹配结果可追溯 Claim 版本与来源 | **是**（`claimVersionNo` + `claimSourceType` 落 JSON 证据） |
| 来源标签 | **已修复**（claims 不再被打成 resume_text） |
| 内部失败 vs 确无事实 | **已区分**（503 vs 证据不足） |
| 全量测试 | 1071 / 1070 PASS / 0 FAIL / 0 ERROR / 1 SKIP |
| Git / 迁移 / mode / reliable / 前端 | 0 commits / 零改动 / memory / false / 未改 |

**已停止，等待人工验收。**

# E.6-B1-a2 报告 — 生成材料 content 全文事实边界核验（只读）

日期：2026-11-28 ｜ 性质：**只读核验**，未修改任何代码/测试/迁移/配置（mtime 自检：无业务文件晚于 E.6-B1-a1 报告）

## 一、实际代码路径与方法

- `server/src/main/java/com/jobpilot/application/service/MaterialGenerationService.java` → `validateResult(Result, List<FactLine>)`（校验唯一入口）、`generate(...)`、`buildAndRecordRefs(...)`
- `server/src/main/java/com/jobpilot/application/service/LocalTemplateMaterialGenerator.java` → `renderResume/renderCover/renderGreeting/renderReply`（唯一生产实现，服务端源码控制）
- `server/src/main/java/com/jobpilot/application/service/MaterialGenerator.java` → `Result(content, bullets)`、`Bullet(bulletIndex, text, sourceClaimIds)`
- 测试：`server/src/test/java/com/jobpilot/application/service/MaterialGenerationServiceTest.java`（27 例，含 a1 的 12 例绑定测试）

## 二、当前 content 的完整组成结构（按 kind）

| kind | 组成（自上而下） | 受事实约束的部分 |
|---|---|---|
| RESUME | 目标行（模板固定 + job.title/company，均来自服务端 DB）→ 各类别【标题】→ `- {claimText}` 行 → 占位行「（待补充：…）」→ footer | 仅 `- ` 行 |
| COVER | 称谓「尊敬的招聘负责人：」→ 开场段（含目标职位）→ `- {claimText}` 行 → 结尾段 → footer | 仅 `- ` 行 |
| GREETING | 问候语（含目标职位）→ **内联**首条 claimText + 「另有 N 项」计数句 → 结尾句 → footer | **无列表行**；claim 文本经 bullet 包含校验（B7）间接约束 |
| REPLY | 开场段 → `- {claimText}` 行 → 结尾段 → footer | 仅 `- ` 行 |

`validateResult` 现行校验分支（B1–B8）：
- B1 content 非空；B2 bulletIndex 连续；B3 bullet 文本非空；B4 sourceClaimIds 非空；
- B5 每个 claimId ∈ 服务端分配集合；**B6 bullet.text 逐字等于某来源 Claim 原文**；
- B7 content 包含每个 bullet.text；**B8 content 中每个 `"- "` 前缀行 strip 后 ∈ bullet 文本集合**。

## 三、逐反例判定（基于真实代码分支，非理论推断）

以 stub 生成器变换结果模拟恶意/出错生成器，bullets 均合法（如 `熟悉 Java` → 合法 claimId）：

| # | 反例 | 经过的分支 | 结果 |
|---|---|---|---|
| 1 | greeting 开头夹带（"您好，我是 10 年经验的资深架构师，对…很感兴趣。掌握 Go 语言。…"） | B2–B6 过（bullet 未动）；B7 含 "掌握 Go 语言" ✓；GREETING 无 `"- "` 行，B8 空满足 | **PASS（放行）** |
| 2 | 虚构工作年限（额外段落"本人拥有 8 年后端开发经验"） | 同 1；该段落非 `"- "` 行，B8 不触及 | **PASS** |
| 3 | 虚构业绩（"曾主导核心系统优化提升 300%"） | 同 1 | **PASS** |
| 4 | 虚构学历/职位（"毕业于 XX 大学硕士"） | 同 1 | **PASS** |
| 5 | 篡改 footer（"——…使用。另：本人 10 年经验。"） | footer 行不以 `"- "` 开头，B8 不触及；footer 文本无任何校验 | **PASS** |
| 6 | 额外普通段落（无 `"- "` 前缀的任意正文） | 同 1 | **PASS** |
| 7 | 只有合法 bullet + 固定模板文本 | B1–B8 全过 | 正确放行（预期行为） |

**附加（验证现有规则真实拦截的边界）**：
- `- 熟悉 Java（8 年经验）`（列表行内夹带）→ B8 strip 后 ≠ bullet 文本 → **REJECT** ✓
- bullet.text = `精通 Java` → B6 → **REJECT** ✓（a1-4 已测试锁定）
- content 删除已引用事实行 → B7 → **REJECT** ✓（a1-10b 已锁定）

## 四、当前校验真正覆盖的边界

**✅ 已保证**：
1. 事实 bullet 行文本 = 来源 Claim 原文（B6，12 例测试锁定）；
2. `"- "` 列表行 ↔ bullets 双向一致（B7+B8）——列表行不能夹带、引用不能脱节；
3. 引用快照从校验后的 bullets 组装，占位行不进 bullets/引用（a1-8/a1-9 锁定）；
4. bullet 不能引入未知/未准入/pending 的 Claim（B5 + 服务端 factsForGeneration）。

**❌ 未保证（核验发现的真实边界缺口）**：
**content 中不以 `"- "` 开头的自由文本完全不受事实绑定约束**——greeting 开头/称谓/结尾、RESUME/COVER/REPLY 的开场结尾段、标题行（可写"【专业技能——10年经验资深架构师】"）、占位行内容、footer、任何额外段落，均可夹带未经 Claim 支持的经历/技能/年限/业绩/学历/职位。

**缓解事实（当前风险被实现层兜住）**：唯一生产实现 `LocalTemplateMaterialGenerator` 是服务端源码控制的确定性代码——固定文本不含事实性描述（greeting 只内联 claim 文本 + 计数句；标题来自 `sectionLabel` 固定枚举；footer 固定），job.title/company 来自服务端 DB。**当前生产路径实际不会夹带编造事实**；缺口在接口层面：`MaterialGenerator` 是公开接口，未来真实模型实现（B1-b）插入后仅靠 B8 拦不住自由文本编造。

## 五、尚存风险与最小修复建议

**风险定级**：当前低（实现层兜住）；E.6-B1-b 接入真实模型时升为**高危前置项**。

**最小修复建议（不在本阶段实施，供裁决）**：
1. **推荐：结构化组装**——`MaterialGenerator` 只输出事实槽位（bullets），固定结构（标题/称谓/占位/footer）由服务端模板骨架持有；content 由 `MaterialGenerationService` 从骨架 + 校验后 bullets 确定性组装。生成器彻底失去自由文本输出能力，"content 由受信任模板结构组装"由构造保证，B6–B8 继续兜底。改动集中在 Result 结构与 renderer 迁移，测试可复用。
2. 备选：逐 kind 的 content 行 schema 校验（行类型序列白名单：目标行/标题/占位/事实行/footer 逐一匹配）——校验强但较重，模板改动时双处维护。
3. 最小增量：把 footer/标题/占位文本移到服务端拼接、greeting 改列表式（禁止内联自由段）——不改变接口形状，改动最小，但生成器仍能输出额外自由段落（需配合"非模板段落计数校验"）。

**不建议引入** NLP/语义模型/新依赖（与提示词一致）。

## 六、是否建议 E.6-B1-a1 关闭

**建议关闭 a1**：其目标范围（bullet 引用身份与文本绑定、content ↔ refs 同源、占位不产生引用）已全部达成且有 12 例测试锁定，反例 7 与附加项证明其规则在自身范围内有效。

自由文本边界是**新发现**的接口层缺口，不属于 a1 承诺范围；建议作为 **E.6-B1-b 的前置裁决项**（推荐方案 1 结构化组装），在接入真实模型实现之前必须完成——当前模板实现下不构成现实风险。

---

**本阶段零代码改动（自检确认），完成后停止，等待人工验收，不进入 E.6-B1-b。**

# E.6-B1-a1 报告 — 生成内容与 Claim 事实绑定核验与修复

日期：2026-11-28 ｜ 前置：E.6-B1-a 已验收 ｜ 性质：小范围核验 + 必要修复（未重新实施 B1-a）

## 一、核验结论（修复前实际缺口）

对照提示词八项逐条核验真实代码：

| # | 核验项 | 修复前状态 |
|---|---|---|
| 1 | 每条 bullet 有明确 sourceClaimId | ✓ 在位（非空校验） |
| 2 | sourceClaimId ⊆ 服务端分配集合 | ✓ 在位（fail-closed） |
| 3 | bullet 文本与来源 Claim 内容可验证关系 | **✗ 缺口**：只校验"文本非空"，未校验文本与 Claim 原文的关系 |
| 4 | 只校验集合、不校验单条内容 | **✗ 确认存在**（正是 #3 的表现） |
| 5 | 合法 Claim ID 下编造年限/业绩/等级 | **✗ 会被放行**（文本任意但引用合法即可通过） |
| 6 | user_statement 伪造成简历锚点 | **✗ 理论可行**（无等值校验拦截文本包装） |
| 7 | 占位文字语义 | 部分缺失类别直接省略（无占位行）；无"占位不创建引用"测试锁定 |
| 8 | content 与 refs 快照同源 | **✗ 部分脱节**：greeting 的 content 只陈述首条事实但 bullets/refs 含全部事实；且 content 与 bullets 无任何一致性校验（恶意生成器可让 content 写编造内容、bullets 报合法引用） |

**结论：E.6-B1-a 的"独立校验"只覆盖了引用身份（谁被引用），未覆盖内容真实性（说了什么）。生成器在合法 Claim ID 掩护下增加或改写事实不会被拒绝。**

## 二、修复内容（最小改动，不引入 NLP）

### 1. `MaterialGenerationService.validateResult` — 三条新规则（全部 fail-closed，错误码 500 50001）

1. **事实绑定（核心）**：每条 bullet 的文本必须**逐字等于**其某个 `sourceClaimId` 对应的 Claim 原文。模板只允许固定结构（标题/标点/占位/footer），任何编造经历、增加年限、添加业绩数字、改写含义（熟悉→精通）、伪装简历锚点的行为都会使文本偏离原文而被拒绝——不需要语义分析，等值即证明。
2. **content 包含每个 bullet 文本**：引用的事实必须真的被陈述。
3. **content 中每个 "- " 列表行必须逐字等于某个 bullet 文本**：陈述的事实行必须真的被引用（占位行「（待补充…）」、标题、footer 不以 "- " 开头，不受影响）。

规则 2+3 合起来保证 **content 与引用快照来自同一份已校验的结构化结果**。

### 2. `LocalTemplateMaterialGenerator` — 同源收紧

- **greeting 修复脱节**：content 只陈述首条事实 → bullets（及 refs）也只含首条（旧实现引用快照比陈述多）；
- **缺失类别输出占位行**「（待补充：暂无已确认的<章节名>）」——占位行**不进入 bullets、不创建事实引用**（原为静默省略整节）。

### 3. javadoc 契约同步

`MaterialGenerator`（bullet 文本逐字等值、content 与 bullets 双向同源）与 `MaterialGenerationService`（编排顺序第 7 步更新）。

## 三、修复后验证方式

恶意/出错生成器不再能通过合法引用伪装内容：文本必须逐字来自服务端准入的 Claim 原文；content 中陈述的每条事实行都必须有引用、每个引用都必须被陈述。生成器自报的引用与内容全部重新校验，豁免通道不存在。

## 四、新增测试（12 例，全过）

负向（stub 生成器注入恶意结果，断言 500 50001 + 零新版本）：
1. **a1-1** 合法 Claim ID + 编造经历（"主导千亿级分布式系统架构设计"）→ 拒绝；
2. **a1-2** 合法 Claim ID + 增加工作年限（"熟悉 Java（8 年大型项目经验）"）→ 拒绝；
3. **a1-3** 合法 Claim ID + 增加业绩数字（"提升 300%"）→ 拒绝；
4. **a1-4** 合法 Claim ID + 修改含义（熟悉→精通）→ 拒绝；
5. 未知 Claim ID → 既有 ⑪ 保持（a1-6 补多来源变体）；
6. **a1-6** bullet 引用多个 Claim、其一不在服务端集合 → 拒绝；
7. **a1-7** user_statement 被伪造成"简历摘录（字符 0-9）：掌握 Go 语言"→ 等值校验拒绝（且陈述类证据本就无 resumeVersionId/locator）；
8. **a1-10a** content 偷偷插入未引用事实行（"- 精通 Rust"）→ 拒绝；
9. **a1-10b** content 删除已引用事实行 → 拒绝。

正向：
10. **a1-8** 正常模板包装（标题/占位/footer + 原始事实逐字）→ 允许，refs 恰好只含真实 Claim；
11. **a1-9** 缺失类别占位行：允许且不创建事实引用（模板级锁定：bullets 仅含真实事实、占位行不以 "- " 开头）；
12. **a1-10c** greeting 同源：content 只陈述首条事实 → refs 恰好只含首条（修复脱节的回归锁定）。

**生成材料与引用快照是否来自同一份验证结果：是**——refs 从校验后的 bullets 组装，bullets 经等值 + 集合校验，content 经双向一致性校验；三者同源，测试 a1-8/a1-10a/a1-10b/a1-10c 锁定。

## 五、测试统计（真实）

| 范围 | 结果 |
|---|---|
| `MaterialGenerationServiceTest` | **27 = 27 通过 + 0 FAIL**（既有回归保持 + 12 新增；确定性/D6/D-1/pending/锚点/补偿等全部不受收紧影响） |
| 后端全量 `mvnw test` | **878 = 830 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因） |
| 既有 `contextLoads` error | 单列，非本阶段引入 |
| JDBC BLOCKED | 46 例（含 V15 申请仓储 SQL、守卫 CAS 数据库级验证）——如实标 BLOCKED |
| NOT_RUN | 1 例（与既往口径一致） |
| 前端 | 未改动（B1-a 未涉及前端，typecheck/build EXIT=0 保持） |

## 六、工程边界确认

未连 MySQL、未启 Docker、未执行 SQL、未新增依赖、未接入真实 LLM；未修改 ADR、V1–V15、Q-17/Q-18；未修改 Claim 准入、D-1/D-2、申请与匹配业务语义（`factsForGeneration` 复用原样）；未进入 E.6-B1-b。

**执行说明**：修复过程中一次 python 批量写入损坏了测试文件，已从备份恢复并用逐条编辑重做（备份文件本身未受影响）。

## 七、备份与 SHA-256

- 备份：`backups/E6-B1a1-20261128T2145Z/`（4 文件 + SHA256SUMS，未覆盖旧备份）；
- 修改后哈希（前 16 位）：
  - `MaterialGenerator.java` `d6da8844…`（原 `8d6aaaa7…`）
  - `LocalTemplateMaterialGenerator.java` `43fd2b0b…`（原 `aec29745…`）
  - `MaterialGenerationService.java` `bddc9d66…`（原 `3b027267…`）
  - `MaterialGenerationServiceTest.java` `df876c9f…`（原 `381f80db…`）

## 八、剩余风险（如实声明）

1. 等值校验对"合并多条 Claim 为一条 bullet"的合法场景过严（当前模板每 bullet 单来源，不受影响；真实模型阶段若需合并陈述，需新的裁决与校验规则）；
2. content 中不以 "- " 开头、又非模板固定结构的自由文本无法逐行归因（GREETING 内联语句由 bullet 包含校验覆盖；更细粒度需 NLP，本阶段按提示词不引入）；
3. 跨 Store commit 时点风险、JDBC BLOCKED、单实例内存 Store 限制——延续 E.6-A1/E.6-B1-a 声明，未伪装已解决。

**完成后停止，等待人工验收，不进入 E.6-B1-b。**

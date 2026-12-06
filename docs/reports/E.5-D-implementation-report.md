# E.5-D — 抽取质量与业务闭环强化实施报告

日期：2026-11-28 ｜ 状态：代码实施完成，等待人工验收 ｜ 承接：E.5-C（不重做基础设施）

## 一、最小基线核验

E.5-C 交付在位（`resume/extract` 7 类、AI 规则抽取器、42+18 例新增测试）；Git 仍为"main 无历史提交、全文件未跟踪"（与 E.5-C 时一致，diff 不可用，走 backups）；`rules-resume-1`、`FactCandidateValidator`、D-1 方案 A、pending_identity 配置承载、内存任务注册表、前端任务状态处理均按 E.5-C 报告描述工作。

## 二、实际完成的代码功能

### 第一项：抽取质量强化 → `rules-resume-2`
`ai/app/services/resume_fact_extractor.py` 升级（旧版本保留在备份）：
1. **ASCII 别名词边界匹配**：`(?<![A-Za-z0-9])alias(?![A-Za-z0-9])`——`google` 不再命中 `go`、`GoPro` 不再命中；中文别名仍子串匹配。
2. **否定表述跳过**（行级 + 别名扫描窗口级）：`不[熟悉了解掌握会]`、`(无|没有|缺少|尚无|暂无)…经验`、`未掌握/未接触/未使用`、`正在/计划/希望…学习`——否定句不产出正面候选，**宁可漏不可错**。
3. **主观/意向章节忽略**：自我评价、求职意向、兴趣爱好等章节不产出候选。
4. **编号标题归一**：`一、工作经历` `2. 项目经历` `第二章` 识别为标题而非事实。
5. **跨章节去重**：技能别名扫描跳过已被章节行候选覆盖的原文区间（按已接受证据区间重叠判定）。
6. 年限维持双条件（`数字+年` 且含 `经验`）——项目周期/团队规模不当年限；证据逐字保留「参与/主导」等措辞，不升级「了解/熟悉/精通」。

独立校验层 `FactCandidateValidator` **原样保留**（消费侧逐字校验不因抽取器升级而省略）；Spring 侧抽取链路零改动（类别透传）。

### 第二项：Family 重复识别与竞态（回归测试锁定，行为安全）
现有机制本就满足要求——同用户同类型同文本哈希跨版本去重（含并发唯一键兜底按跳过）；不同文本绝不合并（各自建族）；**拒绝/修改状态不会被重复抽取复活或覆盖**（旧文本哈希仍存在于历史行，去重命中即跳过）。新增 16 例回归测试全部锁定（见 §四）。

### 第三项：D-1 / D-2 回归（语义零改动）
未修改五值判定、聚合器、BigDecimal、权重、快照结构。新增 `MatchAdmissionRegressionTest`（16 例）覆盖提示词全部 10 项：
D-1①②③（v1 verified + v2 needs_review/rejected/verified 三态）、D-2①–⑤（user_statement 随本人参与所有版本、最新版本未确认不参与、pending 整族排除、跨用户隔离、陈述不伪造简历锚点）、证据来源展示正确、修改不动旧行（快照引用内容不变）、竞态①–④（拒绝不复活、修改不回滚、相似不合并、同文本跨版本不重建）、拒绝永不创建确认类证据、AI 类无证据确认 42203。

### 第四项：任务可靠性（不建 V15、不连库）
- `ExtractionTaskRegistry` 注释强化：50 条/用户是**内存容量上限而非业务规则**（落库后取消）；重启后历史不可用必须按"可重新发起"呈现，不显示为运行中/成功。
- "任务成功但候选入库失败不得显示整体成功"由现有编排保证（入库异常 → 任务 FAILED + 零落库，`failureLeavesNoPartialClaims` 已锁）；"重复提交不重复建 Claim"由 `createIfAbsent` + 内容去重双重保证（已有测试）。

### 第五项：前端审核体验
- `ResumesView.vue`：任务历史为空时显示**如实提示**（"任务历史保存在服务内存中，服务重启后不可用，可随时重新发起；已创建的事实不会丢失"）——不把丢失历史显示成运行中或成功；「重新抽取」增加 `ElMessageBox` 确认（"可能重新执行；已确认/已拒绝的事实不会被覆盖，重复候选自动跳过"）。
- `ClaimsView.vue`：待确认提示按来源区分——AI 抽取候选明示"请先核对原文摘录与定位，再决定确认或拒绝"。既有能力保持：状态过滤（待确认/已确认/已拒绝）、来源列、定位不可用提示、`acting` 单飞防连续点击、失败保留编辑输入、服务器响应为准、修改走追加版本。

## 三、修改文件清单

**修改（6）**：
| 文件 | 修改后 SHA-256（前 16 位） |
|---|---|
| `ai/app/services/resume_fact_extractor.py` | f48e24f1a98ea152 |
| `ai/tests/test_resume_fact_extractor.py` | 40d23fa7663db4f0 |
| `ai/tests/test_resume_facts_api.py` | 7923b0784d7f26ca |
| `server/.../resume/extract/ExtractionTaskRegistry.java` | 0b80d3f4736bbbe7 |
| `web/src/views/ResumesView.vue` | 4fe28db0241be0e5 |
| `web/src/views/ClaimsView.vue` | 0b080746ecda9079 |

**新增（2）**：`server/src/test/java/com/jobpilot/claim/service/MatchAdmissionRegressionTest.java`（6407b02ffd54c688）、`docs/reports/E.5-D-implementation-report.md`

## 四、新增测试清单
- AI：`test_resume_fact_extractor.py` 新增 `ResumeFactExtractorQualityTest` **18 例**（章节标题不当事实、编号标题、自我评价/求职意向忽略、空章节、仅标题、词边界、公司名不当技能、否定技能/否定年限、程度词不升级、项目周期不当年限、参与措辞保留、中英混排、标点行跳过、空行段落一致性、超长上限、边界样本逐字校验）。
- Spring：`MatchAdmissionRegressionTest` **16 例**（§二第三项所列）。

## 五、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 后端 `mvnw test` | 见下方"最终数字"（以本次运行输出为准：0 FAIL；Skipped 全部为 JDBC BLOCKED/NOT_RUN；既有 `contextLoads` error 单列） |
| 本阶段 E.5-D 相关（4 类 + 回归） | **58 = 58 通过 + 0 FAIL**（validator 12、入库 10、编排 13、HTTP 7、回归 16） |
| AI 服务全量 | **136 OK**（此前 118 + 新增 18） |
| 前端 | `vue-tsc` EXIT=0；`build` EXIT=0 |

（最终全量数字见报告末尾"测试运行记录"——后台运行完成后补记：Tests run 761 = 713 通过 + 0 失败 + 47 Skipped + 1 既有 error。）

## 六、未完成项与真实阻断
1. **任务持久化**：仍为内存承载（不建 V15、不改 SQL 属本阶段边界）；重启丢历史已在前后端如实呈现。
2. **数据库相关测试**：47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN），未伪报。
3. **既有 error**：`JobPilotApplicationTests.contextLoads`（E.5 之前已存在，单列不归因）。
4. **真实模型**：仍未接入（NOT_CONFIGURED），本阶段边界不变。

## 七、下一阶段最值得实现的功能
1. **V15 任务表 + 迁移执行**（待数据库授权）：任务持久化 + 摘要落库，取消 50 条容量上限。
2. **真实模型授权接入**：按同一输出契约替换规则抽取器，`unlocatable` 通道启用（无法定位候选单独人工处理）。
3. **候选批量审核**：抽取结果页"全部确认/全部拒绝"（逐条 CAS 语义不变）。
4. **匹配消费端显示事实证据定位跳转**：从匹配报告直达简历原文位置。

**实施到此停止，等待人工验收，不自动进入下一阶段。**

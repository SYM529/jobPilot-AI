# E.9：Claim 与 Evidence 核心业务实现

- 执行时间：2026-11-29 21:37–21:58（CST）
- 性质：正式业务代码阶段
- **核心结论：E.9 清单内的 Claim / Claim Family / Evidence / 事实确认与验证 / 下游集成的生产实现已在 E.5-C~E.5-E1、E.6-B1 全部落地；本轮按"先核验、不重复创建"逐条对齐，只补齐了唯一一处零测试的真实缺口（`LocatorJson`，锚点 JSON 编解码），并提出 3 项必须裁决的契约/DDL 冲突。**
- 全量回归：**1024 运行 / 1023 通过 / 0 失败 / 0 错误 / 1 跳过**

---

## 一、基线核验结果

| 项 | 结果 |
|---|---|
| Git | 分支 `main`，**0 commits**，工作区全未跟踪 |
| claim 生产类 | 30 个（domain 12 / repository 6 / service 5 / web 4 / audit 3 / config 2） |
| claim 测试类 | 16 个 + extract 侧 4 个 |
| `jobpilot` | claims=0、claim_evidence=0、action_logs=0、applications=0（干净基线） |
| V13/V14 | `d8b6c228…` / `7cd1fe64…`，本轮零改动 |

### 1.1 功能 → 实现位置 → 测试覆盖（核验表）

| E.9 要求 | 生产实现 | 已有测试 | 本轮 |
|---|---|---|---|
| 创建候选 Claim Family | `ClaimService.submitStatement`（新族 v1）/ `submitExtractedCandidates`（AI 候选建族） | `ClaimServiceTest`「提交自述…」、`ClaimServiceExtractionTest`「AI 候选入库…」 | 已有 |
| 创建 Claim（含 version_no / supersedes） | `Claim` 领域构造校验 + `ClaimRepository.insert` | `ClaimDomainTest`「首版 version_no=1 且 supersedesId 必须为 null」「非首版必须指向上一版」 | 已有 |
| 查询 Family 与 Claim | `ClaimService.detail` → `findByFamily` | `ClaimEndpointTest` 列表/详情 | 已有 |
| 查询历史版本 | `ClaimDetail.versions` | 同上 + `ClaimDomainTest` 版本链 | 已有 |
| 创建新版本（纠错） | `ClaimService.modify` | 「修改 = 新版本：旧版保留、新版 needs_review、supersedes 指向旧行」 | 已有 |
| 确认 / 拒绝 / 状态更新 | `confirm` / `reject` + `compareAndSetStatus` CAS | 「确认用户陈述…」「重复确认/已拒绝再确认 → 409」 | 已有 |
| 身份待定 | `ClaimFamilyIdentityRegistry` / `ConfiguredClaimFamilyIdentityRegistry` / `ClaimAdmissionPolicy` | 「身份待定：确认与修改都被拒绝（42204）」「匹配准入：身份待定的族整体消失」 | 已有 |
| 最新版本规则查询 | `factsForGeneration` + `ClaimAdmissionPolicy`（D-1） | 「D-1：最新版本 needs_review → 整族缺席，不回退」×3 | 已有 |
| Evidence 创建 / 绑定 resume_version | `ClaimEvidence` 领域强制 + `JdbcClaimEvidenceRepository` | `ClaimEvidenceTest` 5 例 | 已有 |
| 版本归属校验 | `ResumeFactExtractionService.requireVersion` → 40404 | 「用户隔离：同版本其他用户无法启动抽取」「版本归属校验：resumeId 不匹配 → 404 40404」 | 已有 |
| 证据查询 / 历史追溯 | `findByClaim` / `findCurrentByClaimIds` | `EvidenceLocationServiceTest`「历史版本定位」「历史快照不被当前 Claim 内容覆盖」 | 已有 |
| 超期提醒 | **无实现** | 无 | **缺口 G-1（DDL 阻断）** |
| 下游材料生成（422 / 不建版本 / 异常不误判） | `MaterialGenerationService` + `ApplicationService` | 「C18 Claim 查询内部异常：失败关闭传播原始异常，不伪装为 422」、`NO_ADMISSIBLE_FACTS` 相关 | 已有 |
| **锚点 JSON 编解码** | `LocatorJson`（生产代码） | **无任何测试** | **本轮新增 14 例** |

> 结论：E.9 清单 21 项中，20 项已有生产实现与测试；1 项（超期提醒）受 DDL 阻断；0 项完全缺失。
> 唯一"有生产代码但零测试"的是 `LocatorJson` —— 它恰是"四要素锚点"落库/回读的唯一通道。

---

## 二、已有生产实现与本轮新增实现的区别

| 类别 | 内容 |
|---|---|
| **已有生产实现（本轮未改）** | Claim/Evidence 领域模型、状态机、CAS、身份待定注册表、准入策略、审计、四个 Web 端点、提取链路、材料生成准入 |
| **本轮新增** | 仅 1 个测试类 `LocatorJsonTest`（14 例），把"锚点四要素 JSON 契约"从零覆盖变为可回归 |
| **本轮未实现（阻断）** | pending_identity **超期提醒**（无 family 表、无进入待定的时间戳、无调度框架） |
| **本轮未修改（待裁决）** | `paragraph` 的基数（0 vs 1）与可空性（`int` vs NULL）——见 §九 |

---

## 三、新增和修改文件列表

| # | 文件 | 类型 | 说明 |
|---|---|---|---|
| 1 | `server/src/test/java/com/jobpilot/claim/repository/LocatorJsonTest.java` | **新增** | 锚点 JSON 编解码契约测试，14 例 |

**修改文件：无。生产代码：零改动**（`find server/src/main -newermt` 为空）。未新增迁移。

---

## 四、Claim / Family / Evidence 的实际业务流程

```
① 录入
   POST /api/v1/claims                    → submitStatement：新 family 的 v1，needs_review，无证据
   POST /api/v1/resumes/{id}/versions/{vid}/extract
                                          → 校验版本归属(40404) → AI 候选 → FactCandidateValidator
                                            （逐字校验 / 偏移 / 段落 / 区间长度）→ submitExtractedCandidates
                                            （AI_EXTRACTED + needs_review + 摘录证据含 locator）

② 修改（纠错）
   PUT /api/v1/claims/{claimId}/content   → 同族 version_no+1，supersedesId 指向旧版，旧版保留

③ 确认 / 拒绝
   POST /api/v1/claims/{claimId}/confirmation → 先写审计（approval/confirm）→ user_statement 型事实先建证据
                                                （confirmationLogId 指向审计）→ 最后 CAS 置 verified
   POST /api/v1/claims/{claimId}/rejection    → 只改状态，永不建证据

④ 读取
   GET /api/v1/claims?status=&resumeVersionId=&page=&pageSize=
   GET /api/v1/claims/{claimId}           → claim + 同族全部版本 + 该 claim 的证据 + 身份状态

⑤ 定位回溯
   GET /api/v1/claims/evidence/{evidenceId}/location → 从真实保存的简历版本内容中按 char 区间取原文
   POST /api/v1/claims/batch-review                  → 批量确认/拒绝，逐条汇总

⑥ 下游
   factsForGeneration(userId, resumeVersionId?)
     → 只取 verified + 族内最新 + 非软删 + 非 pending_identity + 有当前证据
     → 无可用 → 42207（NO_ADMISSIBLE_FACTS），不建材料版本
     → 查询内部异常 → 原样抛出（不伪装 422）
```

---

## 五、身份待定（pending_identity）隔离证据

| 环节 | 行为 | 测试 |
|---|---|---|
| 确认 | 族为 pending_identity → **42204**，连 needs_review 也不放行 | `ClaimServiceTest`「身份待定：确认与修改都被拒绝（42204）」 |
| 修改 | 同上 42204 | 同上 |
| 匹配准入 | 整族消失（即使该版本 verified 且有证据） | `ClaimServiceTest`「匹配准入：身份待定的族整体消失」、`ClaimServiceExtractionTest`「pending_identity 整族排除：已确认也进不了匹配」 |
| 材料生成 | 通过 `factsForGeneration` 同一准入策略 → 无可用事实 → 42207 | `MatchAdmissionRegressionTest` 16 例 |
| 落地方式 | `ConfiguredClaimFamilyIdentityRegistry` 读 `app.claims.pending-identity-families` 配置（family 状态无 DDL 列） | `ClaimProperties` |

**隔离未被放宽**：本轮未改任何判定，42204/42207 语义原样。

---

## 六、user_statement（用户口述事实）处理证据

| 规则 | 证据 |
|---|---|
| 确认后参与**通用**事实查询（不锚定简历版本） | `ClaimServiceTest`「E.5-A 闭环：用户手动确认的陈述事实参与匹配（不锚定简历版本）」 |
| 不要求虚构 resume_version | `ClaimEvidenceTest`「user_statement：不得绑定版本、必须有确认记录与来源」 |
| 不伪造简历锚点 | 同上（`user_statement` 无 locator）；`EvidenceLocationServiceTest`「用户陈述定位：无简历锚点，原因如实为 user_statement」 |
| 最新版本规则仍生效 | `MatchAdmissionRegressionTest` D-1 三例 |
| 租户隔离 | 「租户隔离（陈述事实）：他人确认的事实不出现在我的匹配里」 |

---

## 七、最新版本筛选（D-1）证据

规则：**同族只看最新版本**；最新版本非 verified 则整族缺席，**不回退**消费旧版 verified。

| 场景 | 断言 | 测试 |
|---|---|---|
| 最新版 needs_review | 整族缺席 | `ClaimServiceTest`「D-1：最新版本 needs_review → 整族缺席，不回退消费旧的 verified 版本」 |
| 最新版 rejected | 整族缺席 | 「D-1：最新版本 rejected → 同样不回退」 |
| 最新版 verified | 恢复消费，且是 v2 本身 | 「D-1：最新版本 verified 后恢复消费（且是 v2 本身，不是旧版）」 |
| AI 入库不改变规则 | 同上语义 | `ClaimServiceExtractionTest`「D-1 同族最新版本规则保持不变」 |

---

## 八、下游材料生成集成结果

| 要求 | 结果 | 证据 |
|---|---|---|
| 使用当前用户 Claim | ✅ 全部查询带 `userId` | `JdbcClaimRepository` / `JdbcClaimEvidenceRepository` 每条 SQL 带 `user_id` |
| 只读最新版本 | ✅ | §七 |
| 排除 pending_identity | ✅ | §五 |
| 排除未确认/未验证 | ✅ | 准入策略只放 verified |
| 保留 `generation_claim_refs` 来源引用 | ✅（E.6-B1 已实现） | `MaterialGenerationService` + `JdbcGenerationClaimRefRepository` |
| 无可用 verified → 422 | ✅ 42207 | `ApplicationService` / `ApplicationEndpointTest` |
| 不创建空材料版本 | ✅ | `MaterialGenerationServiceTest` |
| 内部异常 vs 真无事实 | ✅ 两条路径 | 「C18 Claim 查询内部异常：失败关闭传播原始异常，不伪装为 422」 |
| 职位匹配 | 未实现（本阶段按指令只交付可信事实查询接口 `factsForGeneration`），**未提前造匹配系统** | — |

---

## 九、本轮新增：锚点 JSON 契约测试（`LocatorJsonTest`，14 例）

`LocatorJson` 是 `claim_evidence.locator` 的唯一编解码通道，此前**零测试**。新增覆盖：

| 分组 | 用例 |
|---|---|
| 正常 | 键名与冻结设计一致（`page/paragraph/char_start/char_end`）；`page=null` 写成 JSON null；`read(write(x))==x`（含 null page） |
| **缺键** | 缺 `page` / `paragraph` / `char_start` / `char_end` 各自拒绝（**不补 0、不补 null**） |
| 显式 NULL | `page:null` 允许；`char_start:null` 拒绝（键在但无值 ≠ 0） |
| 类型/范围 | `paragraph` 为字符串拒绝；超 int 范围拒绝；空文本拒绝 |
| 区间 | `char_end <= char_start` 拒绝；负偏移拒绝 |

**为什么这组测试重要**：如果 JSON 层"缺键补 0"，就会产生"看起来有定位、实际指向第 0 个字符"的**假证据**，
而这正是 E.9 §五"不得通过猜测生成 Evidence 锚点"要防的情形。现有实现是对的（全部拒绝），本轮把它固化为回归。

**刻意未断言的两点**（属未决契约，见 §十一）：
- `paragraph` 的**基数**（当前 0 起算 vs E.9 文本的 1-based）；
- `paragraph` 是否**可为 NULL**（当前 `int` 非空 vs E.9 文本的"可以为 NULL"）。

---

## 十、测试命令与真实执行结果

### 10.1 命令

```bash
./mvnw -o clean test-compile                       # 离线编译
DB_HOST=127.0.0.1 DB_PORT=3307 DB_NAME=jobpilot DB_USER=… DB_PASSWORD=… \
  ./mvnw -o test -Dtest='LocatorJsonTest'          # 本轮新增
DB_HOST=127.0.0.1 DB_PORT=3307 DB_NAME=jobpilot DB_USER=… DB_PASSWORD=… \
JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o test      # 全量
```

### 10.2 结果（分开统计）

**本轮新增目标用例**

| 类 | 运行 | PASS | FAIL | ERROR | SKIPPED |
|---|---|---|---|---|---|
| `LocatorJsonTest` | 14 | **14** | 0 | 0 | 0 |

**全量后端**

| 指标 | 数值 |
|---|---|
| 运行 | 1024 |
| **PASS** | **1023** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **1** |
| BLOCKED | 0 |
| NOT_RUN | 0（除设计占位） |

- 唯一 Skipped：`AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess`（`assumeTrue(false)` 设计占位），**不计入 PASS**。
- 与上一轮（E.8-A：1010/1009/0/0/1）相比：**+14**（本轮新增类）。

**Claim / Evidence 相关类（全部真实执行，0 Skipped）**

| 测试类 | 运行 |
|---|---|
| `ClaimServiceTest` | 19 |
| `ClaimEndpointTest` | 11 |
| `ClaimServiceExtractionTest` | 10 |
| `MatchAdmissionRegressionTest` | 16 |
| `ClaimEvidenceTest` | 5 |
| `ClaimDomainTest` | 9 |
| `ClaimAdmissionPolicyTest` | 4 |
| `ClaimConcurrencySafetyTest` | 6 |
| `ClaimBatchReviewServiceTest` | 9 |
| `EvidenceLocationServiceTest` | 8 |
| `ClaimEvidenceEndpointTest` | 6 |
| `JdbcClaimRepositoryTest`（真实 MySQL） | 7 |
| `ClaimMigrationStaticCheckTest` | 4 |
| `LocatorJsonTest`（本轮新增） | 14 |
| `ResumeFactExtractionServiceTest` | 16 |
| `FactCandidateValidatorTest` | 12 |
| `FactExtractionEndpointTest` | 8 |
| **合计** | **164** |

---

## 十一、真实 MySQL 测试证据

| 项 | 值 |
|---|---|
| 连接目标 | `jdbc:mysql://127.0.0.1:3307/jobpilot_test`（经 `TestDatabases`，库名硬编码，不吃 `DB_NAME`） |
| MySQL | 8.4.13，REPEATABLE-READ |
| 真实执行类 | `JdbcClaimRepositoryTest` 7 例（唯一键冲突、CAS 影响行数、复合外键拒绝跨用户/family、JSON locator 往返、替代链只能前进一次、user_statement CHECK） |
| 缺少锚点仍能建证据？ | 否 —— DB 层 `chk_evidence_excerpt_needs_version` 等 CHECK + 领域层双重拦截（`JdbcClaimRepositoryTest` 覆盖 CHECK） |
| 主库写入 | **零**：全量测试后 `jobpilot.claims=0`、`claim_evidence=0`、`action_logs=0`、`applications=0` |

---

## 十二、BEFORE / AFTER SHA-256

| 文件 | BEFORE | AFTER |
|---|---|---|
| `server/src/test/java/com/jobpilot/claim/repository/LocatorJsonTest.java` | —（新增） | `6132252959c689c99c71064a460723f99280d5b5e8b5a429580ea59aa241d454` |

生产代码、V1–V18：**零改动**（V13 `d8b6c228…`、V14 `7cd1fe64…` 与 E.5 记录一致）。

---

## 十三、数据库及 Git 状态

| 项 | 状态 |
|---|---|
| 迁移 | 未新增 V19；未执行任何迁移 |
| DDL/DML | 未执行 DROP/CREATE/TRUNCATE；未恢复数据库；未清理 `jobpilot_test` |
| `jobpilot` | 16 表 / 18 迁移 / 业务表 0 行（未被本轮写入） |
| `app.persistence.mode` | `memory`（未改） |
| `reliable` | `false`（未改） |
| 前端 | 未修改 |
| Git | 未提交（`main` 0 commits） |

---

## 十四、剩余问题与最小裁决请求

### R-1【契约冲突·需裁决】`paragraph` 的基数：代码 0-based vs E.9 文本 1-based

| 侧 | 现状 |
|---|---|
| 实现 | `FactCandidateValidator.countNewlines(text, start)` = 统计 `start` 之前的 `\n` 数 → 第一段 = **0**（0-based）；`ClaimLocator` 注释也写"从 0 开始" |
| E.9 §二.2 | "paragraph 使用 **1-based**" |
| 影响面 | 生产 2 处构造点（`LocatorJson.read`、`ResumeFactExtractionService`）、**44 处测试构造**、以及**已落库的 locator JSON 语义** |
| 风险 | 若改为 1-based：旧数据（若存在）与 `char` 偏移校验需同步迁移；E.5 已验收的逐字定位行为会改变 |
| 我的处理 | **未改**。改它等于改变已冻结字段含义，超出本阶段授权 |
| 裁决选项 | ① 保持 0-based，把 E.9 文本视为笔误（推荐，零迁移）；② 改为 1-based，则需一次数据/行为迁移 + 44 处测试同步 + E.5 报告修订 |

### R-2【契约冲突·需裁决】`paragraph` 是否可为 NULL

| 侧 | 现状 |
|---|---|
| 实现 | `ClaimLocator.paragraph` 是 **`int`**（非空）；`LocatorJson.read` 遇 `paragraph:null` 直接抛"不能为 null" |
| E.9 §二.2 | "paragraph 可以为 NULL，但四个锚点键必须齐备" |
| 影响面 | 需把 `int` → `Integer`，并改 `EvidenceLocationService.LocatorView`、提取链路、DB CHECK（若涉及）；涉及面比 R-1 小但仍是冻结模型变更 |
| 我的处理 | **未改**（改字段可空性属模型语义变更） |
| 裁决选项 | ① 保持非空（推荐：现有 CHECK 与提取链路都假定有段落号）；② 放开为 `Integer`，需同步 `LocatorView`、校验器与前端 DTO |

### G-1【DDL 缺口·需裁决】pending_identity 超期提醒无法实现

| 项 | 说明 |
|---|---|
| 要求 | E.9 §二.3「超期提醒并升级人工处理，不自动关闭」，§八「超期提醒不自动关闭」 |
| 阻断原因 | ① **没有 family 表**：族状态只存在于 `app.claims.pending-identity-families` 配置里（`ClaimProperties` 注释明确"family 状态尚未进入 DDL 规格"）；② **没有"进入待定"的时间戳**字段；③ 项目**未启用 `@EnableScheduling`**，无调度基础设施 |
| 影响 | 无法计算"超期"，也无法生成提醒 |
| 建议最小迁移（**未实施，仅建议**） | 新增一张极小的 `claim_families(user_id, claim_family_id, identity_status, pending_since, escalated_at, ...)` + 一个定时任务扫描 `pending_since < now()-TTL` 并**只标记升级、不自动关闭**。因为需要新迁移 V19，按 E.9 §九必须单独裁决 |
| 我的处理 | 未实现、未改 DDL、未加调度 |

### 其他（不阻断）

| # | 项 | 说明 |
|---|---|---|
| N-1 | `ClaimProperties` 用配置承载 family 状态 | 属已知临时方案，family 表落地后应替换；E.9 不要求本阶段做 |
| N-2 | 职位匹配未实现 | 按 E.9 §七"只建立稳定的可信事实查询接口，不提前创造整套匹配系统"，已交付 `factsForGeneration` |
| N-3 | `paragraph` 语义未在仓库内找到冻结设计原文 | 仓库 docs 下未检索到 phase-d 设计原文，故 R-1/R-2 只能以"代码现状 vs E.9 文本"对照，无法引证第三方权威源 |

---

## 十五、阶段边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 修改 V1–V18 / 新增 V19 | ✅ 零改动 |
| 执行迁移 / DROP / CREATE / TRUNCATE / 恢复数据库 | ✅ 均未执行 |
| 清理 `jobpilot_test` | ✅ 未清理 |
| 修改持久化模式 | ✅ 仍 `memory` |
| 修改 `reliable` | ✅ 仍 `false` |
| 修改前端 | ✅ 未动 |
| 提交 Git | ✅ 未提交 |
| 重复创建已有实现 | ✅ 未重写任何生产代码 |
| 把 Skipped 当通过 | ✅ 唯一 Skipped 单列说明 |
| 用宽松 Mock 掩盖隔离规则 | ✅ 身份待定/租户隔离用例走真实 Service + 真实策略 |
| 为凑数造无意义测试 | ✅ 仅补 14 例，全部对应 E.9 明确列出的锚点契约点 |

完成报告，停止，等待人工验收。**请就 R-1、R-2、G-1 给出裁决**；裁决前我不会改动冻结语义或新增迁移。

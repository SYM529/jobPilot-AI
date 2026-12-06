# E.10-B — 材料生成消费 Claim 集成：第一阶段只读基线核验

- 阶段性质：**只读调查**。未修改任何生产/测试/迁移/配置文件，未执行任何 SQL（含只读），未启动容器，未提交 Git。
- 核验方式：全部结论来自**现场读取的当前代码**（含行号）与**两次全量测试日志**（`/tmp/e10a-final.log` Docker 正常、`/tmp/e10exc-full.log` Docker 不可用），不沿用旧报告哈希。
- 总体结论：**材料生成链路与 E.9 Claim/Evidence 事实体系已真实集成**，无阻断缺陷。发现 1 处过时注释（低）、1 处追溯字段粒度说明（符合冻结 DDL）、1 条设计内路径需知情（手动版本无引用）。

---

## 1. 基线与 Git 状态

| 项 | 现场实测值 |
|---|---|
| 仓库根 | `E:\WorkBuddy\JobPilot AI\jobpilot` |
| 分支 / 提交数 | `main` / **0 commits**（仓库从未提交） |
| `git status --short` | 全部为 untracked（`ai/ docs/ nginx/ scripts/ server/ web/ docker-compose.yml .env.example .gitattributes .gitignore`）——与"从未提交"一致 |
| `app.persistence.mode` | `memory`（application.yml） |
| 可靠性标记 | `ApprovalReliabilityHeaderFilter`：`PERSISTENCE_IN_MEMORY="in_memory"`、`RELIABLE_FALSE="false"`（未改） |
| 迁移文件 | **18 个**（V1–V18），SHA-256 现场读取：V11=`7643f6de…`（E.7-F 修复版）、V13=`d8b6c228…`、V14=`7cd1fe64…`、V16=`b6b98e2d…`、V17=`c2dd81bc…`、V18=`47b1a6eb…`，其余见现场输出，与历史记录一致，零漂移 |
| Docker | **未运行**（daemon 不可达）——本阶段禁止执行任何 SQL，故全部数据库侧结论标注 NOT_RUN |
| 报告冲突检查 | `docs/reports/` 无 E.10-B 文件，可新建 ✔ |

最近相关报告（现场存在）：`E.9-claim-and-evidence-core-implementation.md`、`E.9-R1-R2-paragraph-semantics-fix.md`、`E.9-R1-R2-AI-BOUNDARY-FIX.md`、`E.10-A-claim-facts-matching-consumption.md`、`E.10-A-exception-classification-fix.md`。

## 2. 材料生成完整调用链（Mermaid）

```mermaid
flowchart TD
    A["POST /api/v1/applications/{id}/generate<br/>ApplicationController.generate<br/>L196-210"] --> B["currentUserProvider.requireCurrentUserId()<br/>userId 只来自认证上下文"]
    B --> C["MaterialGenerationService.generate<br/>@Transactional(rollbackFor=Exception)<br/>L132-217"]
    C --> D["① 上下文加载（全部租户校验）<br/>applications.findByIdAndUserId L138<br/>jobs.findByIdAndUserId L140<br/>resumeVersions.findByIdAndUser L144<br/>jobMatches.findByIdAndUserId + 一致性 L148-157"]
    D --> E["② ClaimService.factsForGeneration<br/>(userId, application.resumeVersionId)<br/>L160-161 → admitFacts（唯一准入点）"]
    E -->|"facts 为空"| F["422 42207 NO_ADMISSIBLE_FACTS<br/>L162-165（D6：在 appendVersion 之前抛出）"]
    E -->|"内部异常"| G["原样传播（失败关闭）<br/>不伪装成 422"]
    E -->|"有事实"| H["③ verifyAnchors 逐字锚点校验<br/>L168/L257-283；user_statement 跳过"]
    H -->|"校验失败"| I["500 50001 INTERNAL_ERROR<br/>数据完整性失败关闭"]
    H -->|"通过"| J["④ 结构化选择：generator.selectFacts<br/>只返回 Claim ID 有序集合（无文本通道）<br/>L171-177"]
    J --> K["validateSelection L224-255<br/>非空/无重复/每个 ID ∈ 服务端分配集合<br/>违规 → 500 fail-closed"]
    K --> L["⑤ 服务端组装：MaterialContentAssembler<br/>文本只来自 Claim 原文 + 固定骨架<br/>L180-188；占位行不进 statedClaimIds"]
    L --> M["⑥ store.appendVersion<br/>cause=CREATE/REGENERATE L193-197<br/>generator=generation:local-template-v1 L198-200"]
    M --> N["⑦ buildAndRecordRefs L290-315<br/>refs 唯一输入=assembler.statedClaimIds（与 content 同源）<br/>store.save(...)"]
    N -->|"失败"| O["补偿：store.removeVersion（精确删本次版本）L209-216<br/>补偿失败 → suppressed 附加、原始异常为主"]
    N -->|"成功"| P["GenerationOutcome(version, refs,<br/>'generation:local-template-v1', notice)<br/>状态保持 drafted（非批准/非投递）"]
```

装配事实：`ApplicationConfiguration` L55-58（默认 `local-template`）、L71-89（`ai-service` 缺配置启动即抛）、L91+（`MaterialGenerationService`）；`PersistenceConfiguration` L66-71+：`ApplicationMaterialRepository` 按 `app.persistence.mode` 互斥装配（memory=`ApplicationMaterialStore` / jdbc=`JdbcApplicationMaterialRepository`），jdbc 缺 DataSource 启动失败不回退。

## 3. 关键方法路径与行号

| 环节 | 文件 | 方法 / 行号 |
|---|---|---|
| HTTP 入口 | `application/web/ApplicationController.java` | `generate` L196-210；请求 DTO `GenerateMaterialRequest(kind, matchId)` L247 |
| 编排服务 | `application/service/MaterialGenerationService.java` | `generate` L132-217（`@Transactional(rollbackFor=Exception.class)` L132） |
| 事实准入 | `claim/service/ClaimService.java` | `factsForGeneration` L456-465 → `admitFacts` L479-521（与匹配共享，E.10-A 已核验） |
| 锚点校验 | `MaterialGenerationService.java` | `verifyAnchors` L257-283 |
| 选择校验 | `MaterialGenerationService.java` | `validateSelection` L224-255 |
| 组装器 | `application/service/MaterialContentAssembler.java` | `assemble` L50+；`Assembled(content, statedClaimIds)` L41；占位不进 stated L81 |
| 生成器 | `application/service/LocalTemplateMaterialGenerator.java` | `generatorId()` L37-38 = `local-template-v1` |
| 版本创建 | `ApplicationMaterialRepository` 端口 | `appendVersion`（memory=`ApplicationMaterialStore` L71；jdbc=`JdbcApplicationMaterialRepository` L64，`@Transactional`） |
| 引用写入 | `GenerationClaimRefRepository.save(userId, versionId, List<NewRef>)` | jdbc 实现列清单无 id、7 占位（`GenerationClaimRefSaveTest` 断言） |
| 补偿 | `MaterialGenerationService` L209-216 | `removeVersion` 精确删本次版本；补偿失败 suppressed |
| 引用查询 | `ApplicationController.generationRefs` L157-170 | `GET /{id}/generation-refs?versionId=`（只读） |

## 4. Claim 消费核验矩阵

| # | 核验项 | 证据（现场代码 + 测试） | 判定 |
|---|---|---|---|
| 1 | 调用 `ClaimService` 正式准入方法 | `generate` L161 直接调 `factsForGeneration` → `admitFacts`（与匹配唯一共享准入点），**本类不另写过滤** | **PASS** |
| 2 | 最新版本筛选真实生效 | `admitFacts` L509-513（D-1 方案 A）；测试 B13、`MatchAdmissionRegressionTest` D-1①②③、`ClaimServiceTest` D-1 两条 | **PASS** |
| 3 | pending_identity 排除 | `ClaimAdmissionPolicy` L27-29；测试 B12 | **PASS** |
| 4 | NEEDS_REVIEW / REJECTED 排除 | `isVerified()=consumable()&&!isDeleted()`，`consumable()` 仅 VERIFIED；测试 C17 链路、`ClaimAdmissionPolicyTest.otherRejections` | **PASS** |
| 5 | user_statement 参与且不伪造锚点 | `factsForGeneration` L463 无条件并入 USER_STATEMENT 当前证据；`verifyAnchors` 对非 RESUME_EXCERPT 跳过（L262-264）；测试 B11、D-2①② | **PASS** |
| 6 | Evidence 的 resume_version_id / locator 保留 | `verifyAnchors` 用 `row.locator()` 与 `resumeVersion.content()` 逐字比对；`NewRef.evidenceId` 取该事实第一条当前证据 L303-304 | **PASS** |
| 7 | 绕过路径（直接用简历文本/历史 Claim/原始候选） | 生成器接口无文本通道（record 类型保证，测试 A1 反射断言）；content 只来自 assembler；未发现第二条生成路径 | **PASS**（见 §8-2 手动路径说明） |
| 8 | Claim 查询异常与空事实区分 | 空列表 → 42207（L162-165）；其余异常自然传播（L163 注释"失败关闭"）；测试 C18 | **PASS** |
| 9 | 客户端不能指定 userId | Controller L199 `requireCurrentUserId()`；请求体只有 kind/matchId | **PASS** |

## 5. 生成引用追溯核验矩阵

| # | 核验项 | 证据 | 判定 |
|---|---|---|---|
| 1 | 写入 `generation_claim_refs` | `store.save(userId, version.id(), refs)` L314；jdbc INSERT 7 业务列无 id（`GenerationClaimRefSaveTest`） | **PASS** |
| 2 | 引用稳定 claim_id（非对象标识） | `NewRef(claimId, evidenceId, bulletIndex, role)`，`claim_id VARCHAR(64) ascii_bin` | **PASS** |
| 3 | 保留 claim_family_id / version_no / 来源类型 | **引用行不含这三项显式字段**（领域 record L21-29 与 V17 DDL 均无）。可追溯性：`claim_id` 按 `ClaimIds.claimId(family, versionNo)` 契约**编码了 family 与版本**（`c_<family>._v<n>`），可确定性推导；来源类型可由 claim_id 回查 `claims` 表。**受冻结 DDL 限制，加列需 V19 裁决** | **PARTIAL** |
| 4 | 引用与版本同事务 | jdbc：Service 层 `@Transactional` 开启外层事务，`appendVersion`/`save` 均 REQUIRED → **同一物理事务**（`JdbcApplicationMaterialRepository` L24 注释明确）；memory：进程内 synchronized Store，补偿 `removeVersion` 保证 | **PASS**（jdbc）；**PARTIAL**（memory，见 §8-1） |
| 5 | 失败不留半成品 | 补偿精确删本次版本（C20）；补偿失败 suppressed（C21）；JDBC 模式下事务回滚 + 补偿双保险；⑧"引用批量中一条非法 → 整体失败，无部分成功"（`ApplicationConsistencyTest`） | **PASS** |
| 6 | 可读取追溯信息的接口 | `GET /{applicationId}/generation-refs?versionId=`（L157-170，只读；无引用=尚未追溯内容）；C22 断言"编辑新版本不继承引用（refs 绑定确切 versionId）"、⑨⑩"历史引用不随 Claim 修改变化" | **PASS** |

## 6. 无事实、异常、版本创建与补偿行为核验

| # | 行为 | 代码证据 | 测试证据 | 判定 |
|---|---|---|---|---|
| 1 | 无 verified Claim → HTTP 422 | L162-165 `NO_ADMISSIBLE_FACTS(42207)`，**抛出点在 `appendVersion` 之前** | C17；端点"无可用事实生成：422 42207 且不产生新版本" | **PASS** |
| 2 | 422 时不创建 ApplicationVersion | 抛出顺序保证 + C17 断言零版本 | 同上 | **PASS** |
| 3 | 内部数据库异常不伪装为 422 | L163 注释"其余异常自然传播"；测试 C18 | **PASS** |
| 4 | 事实查询失败不回退简历原文 | 生成器无文本通道 + 异常传播；B7-B10 逐行来源审计 | **PASS** |
| 5 | 生成器异常不留不完整版本/引用 | 选择为空/异常 fail-closed 零版本（专测两条）；C19 版本失败零 refs；C20/C21 refs 失败精确补偿 | **PASS** |
| 6 | `local-template-v1` 标识正确 | `generatorId()=local-template-v1`；版本 generator 字段 `generation:local-template-v1`；`notice()` L317-320 明示"规则模板生成（非大模型）、草稿、非批准、非投递" | **PASS** |
| 7 | 内容不被标为已批准/已投递 | 状态保持 `drafted`（C24）；端点测试"200 + 草稿语义明示" | **PASS** |

## 7. 测试覆盖矩阵

Docker 正常的最近全量 = E.10-A（1071/1070/0F/1S）；Docker 不可用的最近全量 = E.10-A-EXC（1075/1010/0F/1E/64S）。**两轮中生成链路全部测试均真实执行且全 PASS**（它们是内存替身，不依赖 MySQL）。

| 测试类 | 用例数（两轮一致） | 类型 | 覆盖要点 |
|---|---|---|---|
| `MaterialGenerationServiceTest` | 28 | 内存替身 | A1 反射契约、A3-A6 选择校验、B7-B16 逐行来源/锚点/同源、C17-C25 422/补偿/cause/状态、跨用户、确定性 |
| `ApplicationEndpointTest` | 10 | MockMvc | 生成端点 200 草稿语义、42207、跨用户 40409、匿名 401 |
| `GenerationClaimRefSaveTest` | 5 | 内存 + SQL 契约 | 无客户端主键入口、幂等 40909、列清单契约、NewRef 校验 |
| `ApplicationConsistencyTest` | 14 | 内存替身 | ①申请补偿、⑧引用无部分成功、⑨⑩引用绑定 versionId、补偿失败 suppressed |
| `ApplicationServiceTest` | 18 | 内存替身 | 手动路径、版本号、40909 |
| `RepositoryTenantIsolationTest` / `JdbcAdapterSqlContractTest` | 5 / 6 | SQL 契约 | 租户过滤在 SQL 层 |
| **真实 MySQL 覆盖** | — | — | **未覆盖**：生成链路没有 JDBC 集成测试（版本/引用的 Jdbc 仓储只有 SQL 契约测试，无真库往返用例）→ **NOT_TESTED（真实 MySQL）** |
| 本轮执行状态 | — | — | 上轮全量因 Docker 未运行：63 个 JDBC 类 Skipped；但上述生成链路类**全部真实执行 PASS**（0 Skip） |

## 8. 发现的问题（按阻断级别排序）

**阻断级：无。**

| 级别 | 编号 | 问题 | 证据 |
|---|---|---|---|
| 低（文档漂移） | F-1 | `MaterialGenerationService` javadoc L66-68"跨 Store 边界：申请记录在 DB、版本/引用在内存 Store"在 **E.7-E 之后已过时**——store 现按 `persistence.mode` 互斥装配，jdbc 模式下版本/引用同样在 DB 且与申请同库。注释描述的是 E.6-A1 时的临时状态 | 现场读取 L66-68 vs `PersistenceConfiguration` |
| 信息（设计知情项） | F-2 | **手动路径不经 Claim 准入**：`ApplicationService.create`（cause=CREATE，generator=`manual-create`，L151）与 `editContent`（cause=USER_EDIT，generator=`manual-edit`，L234）允许用户直接提交 content，不消费 Claim、不产生引用快照。这是 E.6-A 设计内"用户手写"路径，非生成链路；`GET generation-refs` 对其返回空（"尚未追溯内容"）。**不属于违规**，但验收方应知情：系统中存在无 Claim 追溯的材料版本（来源标记为 manual-*，可区分） | L151/L234 + C22 |
| 信息（粒度） | F-3 | `NewRef.evidenceId` 只取该事实**第一条**当前证据（L303-304）——一条 Claim 多条证据时引用只锚定第一条。引用粒度是 Claim 级，符合"引用=事实"语义；如需证据级追溯需 DDL 扩展 | L303-304 |
| NOT_RUN | F-4 | **数据库实测未执行**：Docker 未运行 + 本阶段禁止执行任何 SQL。`generation_claim_refs` 的真实落库/回读、FK 约束（`fk_genrefs_user_version` 等）、jdbc 模式同事务回滚，均只有 SQL 契约测试与内存测试证据 | `docker ps` 失败输出 |

## 9. 最小实施方案与预计修改文件

| 编号 | 方案 | 预计修改文件 | 归类 |
|---|---|---|---|
| F-1 | 更新 `MaterialGenerationService` javadoc L66-68：把"跨 Store 边界"描述改为按 `persistence.mode` 分模式的当前事实（memory=内存 Store 非原子、jdbc=同库同事务） | 1 个文件，约 6 行注释 | **可按既有裁决直接实施**（纯文档修正，不改行为），但需在非只读阶段 |
| F-2 | 无需实施（设计内）。可选增强：详情视图标注"该版本为手动录入，无事实引用"——属 API 展示变更，需产品裁决 | `MatchViews`/`ApplicationController` 视图 | **需裁决** |
| F-3 | 无需实施（引用粒度=Claim 级符合设计）。若需证据级追溯需改 V17（新增列），属冻结 DDL 变更 | — | **需裁决（DDL）** |
| F-4 | Docker 恢复后补一轮"生成链路真实 MySQL 验证"：jdbc 模式下 生成→refs→回读→失败回滚；或为 `JdbcApplicationMaterialRepository` 增加 jdbc 集成测试（连 `jobpilot_test`，走 `TestDatabases`） | 新测试 1 个文件 | **可按既有裁决直接实施**（测试新增，非 DDL），需 Docker 运行 |

## 10. 需要用户裁决 vs 可直接实施

**需裁决**：F-2 的可选增强、F-3 的证据级追溯（涉 V17 DDL）、是否为生成链路补 JDBC 集成测试（F-4，涉及新测试文件与 Docker 依赖）。

**可按既有裁决直接实施**：F-1 注释修正（零行为）。

**本阶段未实施任何一项**——性质是只读核验。

## 11. 本阶段未执行的操作清单

- 未修改任何生产/测试/迁移/配置文件；未创建报告之外的任何文件
- 未执行任何 SQL（含只读查询）、Flyway migrate/repair
- 未启动/停止 Docker、MySQL 或任何服务（Docker 保持未运行状态）
- 未连接数据库、未写入 `jobpilot` / `jobpilot_test`
- 未运行任何测试（只读阶段；测试证据引用 `/tmp/e10a-final.log` 与 `/tmp/e10exc-full.log` 两次既有全量日志）
- 未修改 `.env` / `persistence.mode` / reliable 状态 / 前端 / ADR
- 未提交 Git

---

## 结论

材料生成对 Claim/Evidence 的消费**已真实集成**：入口唯一、准入共享、结构化选择无文本通道、content 与 refs 同源、422 语义与失败补偿有 28 个服务级用例锁定。追溯链路可用（refs 表 + 只读端点），唯一粒度限制（无显式 version_no/family_id 列）受冻结 DDL 约束且 claim_id 编码可推导。无阻断项；两项低优先级文档/知情项与两项需裁决项已列出。**未进入第二阶段，等待验收与授权。**

# E.5-E1 — 批量审核并发安全与抽取统计口径核验修复报告

日期：2026-11-28 ｜ 状态：完成，等待人工验收 ｜ 范围：仅两项问题，未扩大

## 一、核验结论（问题 1：批量审核并发安全）

### 核验发现
E.5-E 的并发保护存在**真实缺口**：`ClaimBatchReviewService` 的过期版本检查是"先查询、后更新"——检查（读 versions 最大版本号）与 CAS 写入之间是**普通间隔，非原子**。场景 B 的竞态窗口真实存在：检查时 v1 仍是最新 → 并发事务创建 v2 → CAS（只守卫状态）成功 → 过期版本被确认。场景 C 由既有 CAS（`compareAndSetStatus`）保证；场景 D 与 B 同窗口。

### 修复（不改 D-1/D-2、不绕过 ClaimService、不用前端禁用代替）
- **`ClaimRepository.compareAndSetStatusIfLatestVersion`（新方法）**：状态条件 + 版本新鲜度条件合并为**一次原子操作**——
  - JDBC：单条 `UPDATE claims SET ... WHERE ... AND version_no = (SELECT MAX(version_no) FROM (派生表) ...)`——数据库行锁 + 当前读下，"检查"与"写入"原子完成；并发新版本一旦先提交，本 UPDATE 立即失配返回 0。**不修改 V1–V14**（纯代码新增 SQL，无迁移）。
  - 内存替身：synchronized 块内同轮判定（状态 + family 最大版本号）。
- **`ClaimService.confirm/reject` 切换到该守卫 CAS**：旧版本在任何竞态下都不得成功确认/拒绝；`compareAndSetStatus`（原方法）保留给既有语义。确认/拒绝失败 → 事务回滚审计与证据写入（@Transactional 不变）。
- **`ClaimBatchReviewService`**：前置检查降级为"快速失败的可读错误"（javadoc 明确：它不是并发安全依据），权威保证在 CAS 层；逐条走 ClaimService 的结构不变。

### 四场景验证（新增 `ClaimConcurrencySafetyTest`，6 例全过）
| 场景 | 验证方式 | 结果 |
|---|---|---|
| A 旧版本非最新，批量确认拒绝 | 前置检查测试（既有 + 保留） | PASS |
| **B 检查后、写入前新版本落库** | **竞态注入替身**：在 CAS 执行瞬间先落库 v2 再执行真实守卫 CAS——确认失败 40906、v1 保持 needs_review、v2 原样、族内无 verified（单条与批量双路径） | PASS |
| C 并发确认同一版本 | 双线程 + CountDownLatch：恰好 1 个成功、另一个 40906、状态只翻转一次 | PASS |
| D 拒绝与新版本创建并发 | 竞态注入：拒绝失败 40906、旧版本未复活/未被覆盖性拒绝、新版本原样、全族状态不变 | PASS |
| 正常路径回归 | 最新版本确认/拒绝不受守卫影响 | PASS |

**JDBC BLOCKED 声明**：内存替身验证的是守卫**逻辑**与失败路径；数据库行锁 + 当前读下的真实原子性由新 SQL 承担，其验证需数据库环境，**标 BLOCKED（47 个 Skipped 中包含），不伪报通过**。SQL 采用 MySQL 允许的派生表物化写法规避同表更新限制；正确性经静态审查（列名/隔离条件与既有 SQL 一致），无运行验证。

## 二、核验结论（问题 2：抽取统计口径）

### 核验发现
E.5-E 的漏斗各计数由真实执行产生、时点同一（任务落 SUCCEEDED 时定格），无重复计数；但**精确恒等式未成文、未测试**——批次内重复（`batchDuplicateCount`）是独立分类，恒等式与提示词给出的两条形态略有差异，需要明确说明。

### 固化口径（`FactExtractionTask.Summary` javadoc + 测试锁定）
互斥分类下的精确恒等式（同一时点定格）：
```
① candidateCount = validCount + rejected.size() + batchDuplicateCount
   原始候选 = 证据校验通过 + 证据拒绝 + 批次内重复（三者互斥）
② validCount = createdCount + duplicateSkippedCount   （成功任务内恒等）
   证据校验通过 = 创建 Claim + 事实库同内容去重跳过
③ 失败任务没有 summary：createdCount 视为 0（整批事务回滚零落库）；
   "入库失败"是任务级计数（failedCount / retryFailures），不是候选级
```
与提示词形态的对应：`候选数 = 拒绝数 + 通过数` 在"批次内重复并入拒绝侧"时成立——本实现把**批次内重复单列**（它不是质量问题而是同义候选，与证据拒绝性质不同），故恒等式带第三项并测试锁定。其余语义：任务成功 ≠ 全部候选入库成功（succeeded 表示流程完成，createdCount 才是入库数）；去重跳过不算创建；证据拒绝不算入库失败；retryCount 语义不变（只计失败重试）；无准确率声明；内存历史限制如实展示（stats 端点口径未变）。

### 测试（`ResumeFactExtractionServiceTest` +2 例）
- `statisticalFunnelIdentitiesHold`：混合批次（2 有效 + 1 拒绝 + 1 批次重复）首轮 4=2+1+1、2=2+0；同批重跑 created=0、库内去重=2（2=0+2）、claims 仍为 2。
- `dbFailureIsTaskLevelNotCandidateLevel`：入库阶段抛异常 → 任务 FAILED、无 summary、零落库、failedCount=1。

## 三、修改文件与 SHA-256 对账

备份：`backups/E5-E1-20261128T1648Z/`（7 文件 + SHA256SUMS，未重复备份未修改文件）。

| 文件（修改后前 16 位） | 变更 |
|---|---|
| claim/repository/ClaimRepository.java `1c94a34921f705a9` | +compareAndSetStatusIfLatestVersion |
| claim/repository/JdbcClaimRepository.java `3a4f9a9680acac98` | 实现（单条条件 UPDATE + 最新版本子查询） |
| claim/service/ClaimService.java `45e814e8a49720f0` | confirm/reject 切换守卫 CAS |
| claim/service/ClaimBatchReviewService.java `254cda8e7618424f` | javadoc：前置检查非并发安全依据 |
| resume/extract/FactExtractionTask.java `aec7949203b93f67` | 统计口径恒等式固化 |
| test: InMemoryClaimRepository.java `3bec4c7169d2ad2f` | 守卫 CAS 内存实现 |
| test: ResumeFactExtractionServiceTest.java `df46aee5d34dedf8` | +2 统计口径测试 |
| **新增** test: ClaimConcurrencySafetyTest.java `4b782c07fcdb55f9` | 4 场景 + 正常路径回归，6 例 |

## 四、测试统计（真实）

| 范围 | 结果 |
|---|---|
| E.5-E1 专项 + 全部 claim/抽取回归（9 类） | **90 = 90 通过 + 0 FAIL** |
| 后端全量 `mvnw test` | **Tests run 794 = 746 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads；786 + 本阶段新增 8 例） |
| 前端 | 本阶段未改前端文件，不适用（上一阶段 typecheck/build EXIT=0 仍有效） |
| JDBC 验证 | **BLOCKED**（新 SQL 的数据库原子性验证；46 个 JDBC Skipped 含其内） |
| NOT_RUN | 1（既有） |

业务约束：D-1/D-2 零改动（`MatchAdmissionRegressionTest` 16 例通过）；用户确认仍是唯一 verified 入口；批量仍逐条走 ClaimService。

## 五、是否仍有阻断问题
1. **JDBC BLOCKED（非阻断开发）**：守卫 CAS 的数据库级原子性需 MySQL 环境验证；实现遵循既有 SQL 模式，静态审查通过。
2. 既有 `contextLoads` error 单列，非本阶段引入。
3. 无其他阻断。

**完成后停止，等待人工验收。**

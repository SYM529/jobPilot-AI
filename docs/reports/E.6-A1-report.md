# E.6-A1 — 申请与内存版本 Store 一致性审查及可靠性修复报告

日期：2026-11-28 ｜ 状态：完成，等待人工验收 ｜ 范围：仅一致性/故障处理，不重设计、不动 Q-17/Q-18

## 一、基线核验结论（真实路径）

**创建调用顺序**（`ApplicationService.create`，`@Transactional(rollbackFor=Exception.class)`）：
职位归属 40405 → 简历版本归属 40404 → 匹配一致性 40406/42201 → UQ(user_id, job_id) 前置检查 40908 → `ApplicationRepository.insert`（DB）→ `ApplicationMaterialStore.appendVersion`（内存）。
**发现的问题（修复前）**：
1. 版本写入失败仅靠异常传播回滚 DB，补偿不显式；
2. **commit 时点失败**（方法返回后 DB commit 异常）会留下内存版本残留——该窗口无法跨 Store 原子消除；
3. `appendVersion` 的 `++versionSequence` 在内容构造**之前**，失败会烧掉版本号；
4. 重启后无"历史丢失"信号，前端无法区分"尚未编辑"与"历史丢失"；
5. 引用批量保存本身无部分成功（校验循环先于落库），已有测试覆盖但未按提示词显式验证。

## 二、修复内容

### 1. 创建一致性（`ApplicationService.create`，E.6-A1 策略明文化）
- **DB 失败** → 内存尚未写入，零残留（时序：内存写在 DB 之后）；
- **版本写入失败** → 异常传播使 @Transactional 回滚 DB，**另做显式幂等补偿**（`softDelete`，行不存在返回 0）→ "只有申请、没有首版本"的记录不可达、不返回成功；
- **提交时点失败** → 内存残留但**不可读**：全部读路径先查 DB（404 隔离）；同 (user, job) 重试创建产生新 applicationId，不会误挂残留版本。**该窗口无法跨 Store 原子消除，采用"隔离不可读"策略而非伪装持久化**（javadoc + 报告明示，Q-17/Q-18 落库后消除）。

### 2. Store 可靠性（`ApplicationMaterialStore`）
- `appendVersion` 内容结构校验（null/超长）**前移到版本号分配之前** → 失败不消耗版本号（空白内容不拦：创建时空草稿合法，编辑路径由服务单独拒绝）；
- `synchronized` 覆盖"读最大版本号 → 分配 → 写入"全程（既有），跨申请序号独立（按 applicationId 分桶）；
- **如实声明**：synchronized 只提供当前 JVM 内保护，**不具备跨实例并发安全**（javadoc 已写明，多实例部署需等落库后的数据库唯一键）。

### 3. 重启历史丢失信号
- Store 新增 `startedAt()`；`ApplicationService.detail` 判定 `versionHistoryLostLikely`（申请创建于 Store 启动后却无任何版本）；
- `ApplicationDetail`/`ApplicationView`/前端类型透传；详情页：
  - `versionHistoryLostLikely=true` → **warning 横幅**"版本历史可能已丢失"（不虚构版本）；
  - 引用卡片新增提示"引用快照与版本历史同样保存在服务内存中，服务重启后不可用"；
  - 编辑在丢失提示下仍可用（重启后的 v1 如实呈现，不伪装成连续历史）。

### 4. generation_claim_refs 核验结论（无缺陷，测试补证）
- 引用一次性定格（重放 40909）；校验循环先于落库 → **批量失败零部分成功**（新测试锁定）；
- 绑定确切 applicationVersionId；Claim 修改后历史引用不变；新版本不继承引用；
- 跨用户 40407、pending_identity 42204、D-1 不回退（E.6-A 测试保持通过）。

## 三、测试（新增 `ApplicationConsistencyTest` 10 例，全过）

| # | 用例 | 结果 |
|---|---|---|
| 1 | DB 插入成功、首版本失败 → 补偿移除申请 + 异常抛出，申请总数 0 | PASS |
| 2 | DB 插入失败 → 内存零残留 | PASS |
| 3 | 重复请求 40908 且不产生第二个首版本 | PASS |
| 3b | **提交竞态**：前置检查通过后插入撞 UQ → 40908、内存零残留（竞态注入替身） | PASS |
| 4 | 4 线程 × 3 次并发编辑 → 版本号 2..13 无重复（versionNo=1 为创建首版） | PASS |
| 5 | 空白编辑失败不消耗版本号（下一次成功 = v2 而非 v3） | PASS |
| 6 | 交叉编辑下两申请序号独立（A: 3,2,1 / B: 2,1） | PASS |
| 7 | 重启模拟：store.clear() 后 versions 空 + versionHistoryLostLikely=true + 编辑可用且如实为 v1 | PASS |
| 8 | 引用批量一条非法 → 整体失败、零落库 | PASS |
| 9/10 | 新版本不继承引用；历史引用不随 Claim 修改变化 | PASS |

## 四、修改文件与 SHA-256 对账

备份：`backups/E6-A1-20261128T1742Z/`（5 文件 + SHA256SUMS，未重复备份未修改文件）。

| 文件（修改后前 16 位） | 变更 |
|---|---|
| application/service/ApplicationService.java | 8670fd0272c55ff3 | create 补偿策略 + versionHistoryLostLikely |
| application/service/ApplicationMaterialStore.java | c479d40626758721 | 校验前移 + startedAt + 跨实例限制声明 |
| application/web/ApplicationController.java | eb175527c2af0db2 | ApplicationView 透传丢失信号 |
| web/src/views/ApplicationDetailView.vue | 73c1a8fe14305f4c | 丢失 warning 横幅 + 引用内存提示 |
| web/src/api/applications.ts | d33ddff78d50cd7b | 类型增补 |
| test: ApplicationServiceTest.java | 0bcb52554865efd0 | E.6-A 回归保持通过 |
| **新增** test: ApplicationConsistencyTest.java（10 例） | 见专项结果 |

## 五、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 申请模块专项 | **44 = 34（Service 18 + Consistency 10 + Endpoint 6）+ 迁移静态 3** 全过 |
| 后端全量 | **Tests run 841 = 793 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因；831 + 本阶段新增 10 例一致性测试） |
| 前端 | vue-tsc EXIT=0；build EXIT=0 |
| AI 服务 | 未改动 |

## 六、剩余风险（如实声明，不用临时措施伪装持久化）
1. **提交时点失败窗口**：DB commit 失败时内存版本残留但不可读（隔离策略）；彻底消除需 Q-17/Q-18 落库后的单事务。
2. **内存 Store 单实例限制**：synchronized 不具备跨实例并发安全；重启丢历史（前端已如实提示）。
3. **JDBC BLOCKED**：申请仓储 SQL 与 V15 DDL 无实机验证。

**完成后停止，等待人工验收。**

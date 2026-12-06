# E.6-A1a — 历史丢失信号与事务补偿边界核验报告

日期：2026-11-28 ｜ 状态：完成，等待人工验收 ｜ 范围：仅两项遗留疑点，未扩大

## 一、疑点 1：`versionHistoryLostLikely` 无法识别场景 B —— **确认缺陷，已修复**

**修复前代码证据**（`ApplicationService.versionHistoryLostLikely`）：
```java
return versions.isEmpty()
        && !application.createdAt().isBefore(store.startedAt());
```
场景 B（重启后 DB 中存在**旧申请**，`createdAt` 必然早于本次 `store.startedAt()`）→ 判定 **false** → 前端不显示丢失警告，用户误以为"从未编辑过"。原判定依赖的时间比较在语义上就不成立。

**修复后**（`ApplicationService.java#versionHistoryLostLikely`）：
```java
return versions.isEmpty();
```
判定依据：创建流程（`create`）**总是**产生首个材料版本，因此"当前 Store 无任何版本"即意味着历史不可用——无论申请新旧（重启丢失 / 创建异常 / E.6-A 上线前的旧数据）。javadoc 明确这是**启发式信号**：只表达"历史不可用"，不区分具体丢失原因、不虚构版本、不自动生成替代版本。`startedAt` 字段与 accessor 已从 Store 移除（避免误导后续读者以为时间比较仍是判定依据）。场景 D（时间相等/精度/UTC）随之与时间完全解耦。

## 二、疑点 2：softDelete"补偿"的事务语义 —— **确认误述 + 异常吞没风险，已修复**

**实际代码证据**：`ApplicationService.create` 的 `catch (RuntimeException ex) { applications.softDelete(...); throw ex; }`——`softDelete` 是**同一 @Transactional 方法内的仓储调用**，与 insert 同事务；异常传播时**整体回滚，该标记随回滚一并消除**。

**核验结论**：
- 同一事务整体回滚**已经足够**保证"DB 失败不留可读申请"（生产 JDBC 语义）；
- softDelete 标记的真实作用域是**无事务管理的仓储**（测试替身/未来非事务存储）——两种情形终态一致（行不存在）；
- **已按提示词更正命名**：javadoc 明确"catch 内的 softDelete 是同一事务内的标记，不是独立补偿；事务回滚保证为主"，不再宣称独立补偿；
- **修复异常吞没风险**：补偿自身抛异常会替换原始异常——改为 `ex.addSuppressed(compensationFailure)`，原始失败为主、补偿失败为 suppressed，不返回成功。

## 三、新增测试（`ApplicationConsistencyTest` 10→14 例，全过）

| 新增 | 结果 |
|---|---|
| 场景 B：历史运行期创建的申请（createdAt 早于本次运行，`rowsPutDirect` 构造替身行）无内存版本 → **lostLikely=true**，不虚构历史 | PASS |
| 场景 D：createdAt 与 Store 生命周期同一时点、无版本 → true（判定与时间解耦） | PASS |
| 场景 A/E：本次创建且首版本存在 → false（断言固化） | PASS |
| **补偿失败不吞原始失败**：softDelete 抛异常 + store 写入抛异常 → 主异常为原始 store 失败、补偿异常在 suppressed、不返回成功 | PASS |
| 既有：版本写入失败零残留（事务回滚 + 同事务标记终态一致）、重启判定、竞态 40908 零残留等 10 例 | PASS |

**JDBC BLOCKED 声明**：真实 DB 中 @Transactional 的整体回滚行为（insert + 标记一同消失）无法在无数据库环境验证，标 BLOCKED；内存替身验证的是终态语义（行不存在）。

## 四、修改文件与 SHA-256 对账

备份：`backups/E6-A1a-20261128T1757Z/`（3 文件 + SHA256SUMS）。

| 文件（修改后前 16 位） | 变更 |
|---|---|
| application/service/ApplicationService.java | eed1456898b975a2 | 判定修正 + 补偿语义更正 + suppressed |
| application/service/ApplicationMaterialStore.java | d9e66df1585ddc6a | 移除 startedAt（不再参与判定） |
| test: ApplicationConsistencyTest.java | 52200239b5bc69b2 | +4 场景测试 |
| test: InMemoryApplicationRepository.java | f2dcae38651c5ddb | +rowsPutDirect 测试辅助 |

## 五、全量测试统计（真实）

| 范围 | 结果 |
|---|---|
| 后端全量 | **Tests run 845 = 797 通过 + 0 FAIL + 47 Skipped（46 JDBC BLOCKED + 1 NOT_RUN）+ 1 既有 error**（contextLoads，单列不归因；841 + 新增 4 例） |
| 申请模块 | **41 = 41 通过 + 0 FAIL**（Consistency 14 / Service 18 / Endpoint 6 / Migration 3） |
| 前端 | 本阶段未改前端文件（E.6-A1 的 warning 横幅/提示文案保持，typecheck/build EXIT=0 仍有效） |

## 六、剩余风险（保持如实声明）
1. **commit 时点跨 Store 风险仍须保留**：DB commit 失败时内存版本残留但不可读（隔离策略），彻底消除需 Q-17/Q-18 落库后单事务——未解决，未伪装。
2. **JDBC BLOCKED**：真实事务回滚与守卫 CAS 的数据库级验证。
3. 启发式信号不保证识别所有丢失原因（javadoc 已声明）；单实例内存 Store 限制不变。

**完成后停止，等待人工验收，不自行进入 E.6-B。**

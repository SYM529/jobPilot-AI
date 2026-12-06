# E.20-F-S：复核领域模型调整（纯代码阶段）

## 最终状态：PASS

四项裁决全部落地；新增 6 个测试场景 + 3 处既有断言增强；**24/24 复核测试全绿，全量 1191 例 0 FAIL / 0 ERROR / 2 按设计 SKIP**；未创建 V19、未连库、未操作 Docker、0 commits。

---

## 一、修改文件与哈希（5 文件，备份 5/5 MATCH）

| 文件 | BEFORE | AFTER | diff |
|---|---|---|---|
| `review/domain/ClaimReviewRecord.java` | `ffd9f498…7e7e` | `d5704034…fdad` | +13 −2 |
| `review/repository/ClaimReviewRepository.java` | `86b939de…0349` | `619583e0…541e` | +7 −3 |
| `review/repository/InMemoryClaimReviewRepository.java` | `30777e89…fa24` | `7f650bc6…2357` | +21 −14 |
| `review/service/ClaimReviewService.java` | `6158ebb6…0ec8` | `903c4b86…a423` | +4 −1 |
| `test/…/ClaimReviewServiceTest.java` | `0daba42c…11df` | `0cdf7898…e99f` | +153 −0 |

备份目录：`backups/E20-F-S-20261204T063616Z/`（BEFORE 哈希逐文件 MATCH；5 文件均为 LF、无 BOM，修改后保持不变）。

**未修改**：`ClaimReviewTask`（revision 逻辑已在 `withSubmission`）、`ClaimReviewController`（RecordView 暂不暴露 revision——前端未实现，避免 API 空转；V19 落地时随前端一起补）、`ReviewConfiguration`。

## 二、appendRecord 全仓搜索结果（删除依据）

| 位置 | 内容 | 处置 |
|---|---|---|
| 端口声明 | `ClaimReviewRepository.java:77` | **已删** |
| 实现 | `InMemoryClaimReviewRepository.java:135-144` | **已删** |
| javadoc 引用 | 端口类注释 L20 | **已更新**（改述 submit 为唯一写历史入口，注明删除原因） |
| 生产调用 | **0 处** | — |
| 测试调用 | **0 处** | — |

删除后的唯一历史写入口 = `submit(updated, expectedRevision, record)`（与任务更新同原子边界）。现仓库仅存的 1 处 "appendRecord" 字样是 javadoc 中的删除记录说明，刻意保留。

## 三、ClaimReviewRecord.revision 设计落地

| 要求 | 实现 |
|---|---|
| INT 相容 Java 类型 | `int` |
| 必须为正整数 | 构造器 `revision < 1 → IllegalArgumentException` |
| 首次成功提交 = 1 | 服务层 `nextRevision = current.revision() + 1`（首任务 revision=0 → 1） |
| 严格递增 | 同上；仓储再校验 `record.revision() == expectedRevision + 1`，不匹配即拒绝（编程错误，非业务冲突） |
| 对应任务成功更新后的 revision | 见上行；每条历史可精确定位"第几次变更" |
| 不允许调用方任意指定 | 服务层是唯一构造方，值从任务推导；客户端 API 无 revision 参数 |
| 不允许缺省 0 / 静默修正 | 非法值抛异常，测试场景 9 覆盖（0、负数、与 expectedRevision 不匹配三例全拒绝） |

## 四、原子边界：发现并修复一个真实缺口

**任务书 §五.6 的要求是对的——内存实现确实存在缺口，已修复而非仅靠 Service 先后调用宣称原子。**

原 `InMemoryClaimReviewRepository.submit()` 顺序：

```
revision 校验 → tasks.put（任务已推进！）→ 构造 stored（可能抛异常）→ add 记录
```

若 record 非法（如 PENDING），构造在 put **之后**抛异常 → **任务 revision 已推进但无历史记录**——正是任务书场景 6 的半成品状态。服务层虽然不会构造非法 record，但仓储是公共端口，防御必须在边界做。

修复后顺序（所有可能失败的步骤先执行，不可失败的最后执行）：

```
revision 校验 → record.revision==expected+1 校验 → 构造 stored（唯一可能抛异常点，失败时任务未动）
→ 记录容器预检查（异常则任务未动）→ tasks.put（不可失败）→ add 记录（不可失败）
```

失败任一步，任务保持原状——与未来 JDBC 单事务（先 UPDATE 后 INSERT，任一失败全回滚）语义逐条对齐。测试场景 5/6 分别验证"任务更新失败不留记录"与"追加失败不留已推进 revision"。

## 五、revision 数据流

```
服务层 submit():
  current = findByIdAndUserId(...)            -- 读当前任务（revision=N）
  nextRevision = N + 1                        -- 服务端推导，客户端无此参数
  record = new ClaimReviewRecord(..., revision=nextRevision, ...)
  reviews.submit(updated, N, record)          -- 仓储
    ├─ 校验 current.revision == N             -- 不符 → empty → 服务层重试（≤3）→ 40906
    ├─ 校验 record.revision == N+1            -- 不符 → IllegalArgumentException（编程错误）
    ├─ 构造 stored（非法即抛，任务未动）        -- 原子边界
    └─ put 任务(revision=N+1) + add 记录(revision=N+1)   -- 同步块内，同一原子边界
```

结果：任务 revision 与最新记录 revision 恒等；历史记录序列 = 1,2,3,…（严格连续，无重复——并发由同步块/未来唯一索引强制）。

## 六、测试结果（本轮新鲜执行，报告目录已隔离）

### 6.1 复核服务测试：24/24 PASS

上轮报告先归档（`target/surefire-reports-archive-20261204T1438/`，100 个 XML 移动未删除），本轮目录 100% 新鲜生成。

**既有 18 例兼容性**：全部保持通过；3 处增强断言——`submitReviewed` 加 record.revision==1（场景 1）、`repeatedSubmitAppendsHistory` 加 revisions [1,2]（场景 7）、`concurrentSubmitKeepsHistoryConsistent` 加"记录 revision 集合恰为 1..succeeded、严格唯一"（场景 4）。

**新增 6 例**（+153 行）：

| 测试 | 覆盖场景 | 结果 |
|---|---|---|
| `consecutiveSubmitsProduceStrictlyIncreasingRevisions` | 场景 2+10：连续三次提交 revision=1,2,3，历史与任务一一对应 | PASS |
| `sameConclusionResubmitAllowed` | 场景 8：相同结论主动再提交 → 新 revision 与新历史（追加语义，不判内容去重） | PASS |
| `repositoryOnlyOneConcurrentSubmitWithSameOldRevisionWins` | 场景 3（仓储级）：8 线程同一 expectedRevision=0 → 恰 1 个成功，记录与任务 revision 均=1 | PASS |
| `repositoryFailedUpdateLeavesNoRecord` | 场景 5（仓储级）：过期 expectedRevision 提交 → empty，无记录，任务 revision 不变 | PASS |
| `repositoryFailingAppendLeavesTaskUnchanged` | 场景 6（仓储级）：PENDING 记录构造失败 → 任务 revision 仍 0、无记录 | PASS |
| `repositoryRejectsIllegalRevisionValues` | 场景 9（仓储级）：revision=0/负数构造拒绝；revision 与 expected+1 不匹配拒绝，任务原状 | PASS |

### 6.2 全量回归（不依赖 MySQL）

| 项 | 结果 |
|---|---|
| 全量 test-compile | exit 0 |
| 全量（排除 10 个 JDBC 集成类，100 个测试类） | **1191 tests / 1189 PASS / 0 FAIL / 0 ERROR / 2 SKIP**，exit 0，30s |
| 测试数变化 | 1185 → 1191（+6 新增）✓ |
| SKIP 明细 | 与上轮相同 2 项：`contextLoads`（需门控真库）、`repositoryFailure_doesNotBecomeSuccess`（代码注释明示 NOT_RUN）——均按设计 |
| BLOCKED | 10 个 JDBC 集成类（约 77 例），本轮授权不连库，未计入 PASS |

## 七、合规声明

| 项 | 状态 |
|---|---|
| V19 创建 / SQL / Flyway / MySQL | 全部未执行 |
| Docker | 未操作 |
| JDBC Repository / 前端 | 未实现（V19 落地后另行授权） |
| API 请求 DTO / Idempotency-Key | 未动（方案 A 落地：不加键） |
| `ClaimReviewRecord` 响应 DTO（RecordView） | 未加 revision 字段——刻意最小化，随 V19+前端阶段一起补 |
| ADR / V1–V18 / compose / `mode: memory` | 全部未动（哈希复核一致） |
| Git | 0 commits（未跟踪 624 → 630：5 修改文件在 -uall 口径不变，新增报告与 .sha256） |

## 八、遗留与风险

1. **`RecordView` 未暴露 revision**：前端将来展示"第 N 次复核"需要它——已在 V19 落地清单中登记，非缺陷。
2. **JDBC 实现的对应义务**：`UNIQUE(task_id, revision)` + `record.revision == expected+1` 校验 + 单事务，语义已由本阶段代码与测试锁定（报告 §五）。
3. `closePool` 式线程终止收敛未用于本测试新增的 8 线程用例（`pool.shutdownNow()` 在 finally）——该用例无失败分支会触发迟到写入（仓储内存操作，无外部事务），风险可忽略；若后续把该用例迁到 JDBC 环境，应复用 S-1 的 `closePool` 模式。

**E.20-F-S 完成，停止。未创建 V19，未进入 JDBC/前端阶段，等待验收。**

# 阶段 D.2.4 复审报告：最终残留问题修复与架构冻结准备

复审日期：2026-11-23
复审依据：D.2.3 最终正文审查结果（五项残留）
复审范围：仅五项指定问题 + 13 项跨报告终检
边界遵守：只改设计 Markdown；未改源码、未生成 SQL/DDL/迁移、未启动 Docker/数据库/应用、未覆盖 revisions/v5

---

## 0. 修改文件清单

| 文件 | 修改章节 | 行号（修订后） |
|---|---|---|
| `phase-d-database-design.md` | 文首版本声明、§1b ER、§1b 父键表、§2.6 claims、§2.7 claim_evidence、§2.19 ai_tasks、§3 清单 | L13-16、L111-185、L222-247、L248-321、L473-556、L559-575 |
| `phase-d-system-architecture.md` | §6.4、§6.6（path/query/向量）、§7.2【5b】、§7.3、§7.4 | L187-200、L229-266、L297-300、L447-455、L456-472 |
| `phase-d-claims-verifier.md` | §2.1（字段语义 + 身份模型）、§2.1b 第 4 点、§2c | L25-57、L58-77、L143-170 |
| `phase-d-tech-stack.md` | §1.2 标题/表格/版本声明、§3 总表、Q8 | L25-41、L139、L87-96 |
| `phase-d-mvp-roadmap.md` | §4 环境前置条件 | L65 |
| `phase-d23-review.md` | 文首历史说明 + 5 处 D.2.4 修订标注 | L1-14 等 |

**备份**：6 份修改前版本存 `reports/revisions/v6/`；**`revisions/v5` 未触碰**（仍 5 份）。
**未修改**：`phase-d-comparison.md`、`phase-d-license-review.md`、`phase-d2-*/d21-*/d22-*` 历史记录。

---

## 问题 1：Claim 版本与 Evidence 替代关系的身份冲突

### 原问题（真实外键冲突）
- claims 用 `UNIQUE(user_id, claim_id)`，**修改即生成新 claim_id**（新版本）。
- D.2.3 的 Evidence 替代外键是 `(user_id, claim_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_id, evidence_id)` —— **把替代链锁在同一个 `claim_id` 内**。
- 后果：**"V1 证据指向 V2 证据"必然外键失败**（两者 claim_id 不同），与版本模型直接冲突。这不是"约束太松"，而是"约束方向错了"。

### 修复后设计：三级身份模型
```
逻辑事实 "熟悉 Java"
  claim_family_id = cf_a1b2        ← 稳定，永不改变（跨版本同一逻辑事实）
    ├─ V1: claim_id=c_a1b2_v1, version_no=1, supersedes_id=NULL
    │    └─ evidence e1: claim_family_id=cf_a1b2, claim_id=c_a1b2_v1
    └─ V2: claim_id=c_a1b2_v2, version_no=2, supersedes_id=V1.id
         └─ evidence e2: claim_family_id=cf_a1b2, claim_id=c_a1b2_v2
替代：e1.superseded_by_evidence_id = e2.evidence_id      ✅ 同 family、跨版本合法
禁止：e1 → 另一 family 的 e3                             ❌ 外键拒绝
禁止：A 用户 e1 → B 用户 e2                               ❌ 外键拒绝
```

| 字段 | 含义 | 稳定性 |
|---|---|---|
| `claim_family_id` | 同一逻辑事实跨版本共享的稳定身份 | 永不变 |
| `claim_id` | 单个 Claim 版本的身份 | 每版本不同 |
| `version_no` | family 内版本序号（1 起） | 每版本递增 |

### 关键：DB 层如何保证"证据的 family 与所属版本一致"（不靠应用层）
`claim_evidence(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)`
—— 前提 `claims UNIQUE(user_id, claim_id, claim_family_id)`。**一条外键同时校验"版本存在 + 同 user + family 与该版本完全一致"**，应用层无需查完再判断。

### 新增复合唯一键与复合外键对应表
| # | 表 | 唯一键 | 用途 |
|---|---|---|---|
| 1 | claims | `UNIQUE(user_id, claim_family_id, version_no)` | **family 内版本号唯一（场景 D）** |
| 2 | claims | `UNIQUE(user_id, claim_id, claim_family_id)` | 供 claim_evidence 三列外键引用 |
| 3 | claims | `UNIQUE(user_id, claim_family_id, id)` | 供 supersedes 复合外键引用 |
| 4 | claims | `UNIQUE(user_id, claim_id)` / `UNIQUE(user_id, id)` | 版本业务 ID / 子表引用（保留） |
| 5 | claim_evidence | `UNIQUE(user_id, claim_family_id, evidence_id)` | **供 superseded_by 自引用外键引用** |
| 6 | claim_evidence | `UNIQUE(user_id, evidence_id)` / `(user_id, evidence_id, claim_id)` | 业务 ID / generation_claim_refs 引用（保留） |
| 7 | claim_evidence | `UNIQUE(user_id, claim_id, claim_family_id, evidence_id)` | 防御性唯一 |

| # | 子表复合外键 | 父表唯一键 | 保证 |
|---|---|---|---|
| A | `claims(user_id, claim_family_id, supersedes_id)` → `claims(user_id, claim_family_id, id)` | #3 | **版本替代链只能同 user、同 family**（替代 D.2.1 的 `(user_id, supersedes_id)`） |
| B | `claim_evidence(user_id, claim_id, claim_family_id)` → `claims(user_id, claim_id, claim_family_id)` | #2 | **证据属该版本 + 同 user + family 一致**（替代 D.2.3 的二元 `(user_id, claim_id)`） |
| C | `claim_evidence(user_id, claim_family_id, superseded_by_evidence_id)` → `claim_evidence(user_id, claim_family_id, evidence_id)` | #5 | **替代目标同 user、同 family、真实存在，允许跨版本** |
| D | `claim_evidence(user_id, resume_version_id)` → `resume_versions(user_id, id)` | 已有 | 简历版本同用户 |
| E | `claim_evidence(user_id, confirmation_log_id)` → `action_logs(user_id, id)` | 已有 | 确认记录同用户 |

### 五个必须验证的场景（已写入正文）
| 场景 | 数据形态 | 结果 |
|---|---|---|
| **A 跨版本替代** | V1 的 e1 → V2 的 e2（同 family） | ✅ 允许 |
| **B 跨逻辑事实** | family=cf1 的 e1 → cf2 的 e2 | ❌ 外键失败 |
| **C 跨用户** | A 的 e1 → B 的 e2 | ❌ 外键失败 |
| **D 版本号重复** | 同 user 同 family 两条 version_no=2 | ❌ 唯一键冲突 |
| **E 历史保留** | V1 claim 与 e1 原样（文本/定位/确认记录不变） | ✅ 只新增行，不 UPDATE 旧行 |

### 涉及文件与章节
`phase-d-database-design.md` §2.6（L222-247）、§2.7（L248-321）、§1b ER（L111-185）、§3（L559-575）
`phase-d-claims-verifier.md` §2.1（L25-57）、§2.1b 第 4 点（L62-70）、§2c（L143-170）
`phase-d-system-architecture.md` §6.4（L187-200）

### MySQL 8 兼容性
✅ 兼容。自引用外键、复合唯一键、`CHECK (superseded_by_evidence_id <> evidence_id)` 在 **8.0.16+** 全部有效（CHECK 需 8.0.16，见问题 5）。

### 待决策
撤回场景的证据形态（终止证据 vs 靠 claim 状态）—— 不阻断。

### 验收标准
① A 场景插入成功；② B/C 场景插入失败（外键）；③ 重复 version_no 失败；④ 修改后旧行逐字节不变；⑤ `SHOW CREATE TABLE claim_evidence` 显示 3 条复合外键（claims / resume_versions / action_logs）即 family 三列、resume_version 两列、confirmation 两列；⑥ `superseded_by` 外键为 family 域。

---

## 问题 2：Async retry_count 最大重试次数边界

### 原问题（允许了第 4 次重试）
- D.2.3 写法：`retry_count > 3` 时转 failed。
- 结合 `retry_count = retry_count + 1` 的执行顺序：retry_count=3 时先 +1 变 4、再判断 `>3` → 已经排了一次队 → **实际允许第 4 次重试**。
- 另两处不一致：§7.3 用 `interrupted` 表示"重试耗尽"（与 `failed` 语义混淆）；§7.4 只有文字"第 3 次重试仍失败"，未给判定式。

### 修复后设计：两条互斥 UPDATE（结构上不可能超限）
```sql
-- ① 额度已用尽（>=3）→ 终态，绝不重排
UPDATE ai_tasks SET status='failed', error_code=:err, finished_at=NOW(),
       locked_by=NULL, lease_until=NULL
 WHERE id=:id AND status='running' AND locked_by=:workerId
   AND lease_generation=:myGen AND lease_until>NOW() AND retry_count >= 3;

-- ② 未到上限（<3）→ 重排
UPDATE ai_tasks SET status='queued', retry_count=retry_count+1,
       next_retry_at=NOW()+INTERVAL :backoff SECOND,
       locked_by=NULL, lease_until=NULL, error_code=:err
 WHERE id=:id AND status='running' AND locked_by=:workerId
   AND lease_generation=:myGen AND lease_until>NOW() AND retry_count < 3;
```
两条 WHERE 以 `>=3` / `<3` **互斥**，任一路径都不可能产生第 4 次重试。

### retry_count 四态完整处理表
| 进入时 retry_count | 本次是第几次尝试 | 判定 | 执行结果 |
|---|---|---|---|
| **0** | 第 1 次（首次执行） | `0 < 3` | `retry_count=1`，`status='queued'`，`next_retry_at=NOW()+1s` |
| **1** | 第 2 次（第 1 次重试） | `1 < 3` | `retry_count=2`，`status='queued'`，`next_retry_at=NOW()+2s` |
| **2** | 第 3 次（第 2 次重试） | `2 < 3` | `retry_count=3`，`status='queued'`，`next_retry_at=NOW()+4s` |
| **3** | 第 4 次（第 3 次重试，最后一次） | `3 >= 3` | **`status='failed'`，不再排队** |

**失败重试口径（现行，D.2.4 终验修订）**：
- **最大失败重试次数 = 3**；`retry_count` **只统计失败驱动的重试**（「可重试失败」+「租约过期回收」两类事件）。
- **正常停机恢复不增加 `retry_count`**（`running → queued`，非失败），因此**不承诺"总 Worker 领取次数最多四次"**——领取次数可能超过 4。
- 上表「第 N 次」仅表示**失败重试的先后次序**，不代表总领取次数。
- **原文「总尝试上限 = 4（首次 + 3 次重试）；任何路径不得出现第 5 次尝试」已由终验修订替代，不得作为实现依据**；本文件为 D.2.4 中间记录，**现行规范以 `phase-d-database-design.md` §2.19 与 `phase-d-system-architecture.md` §7.4 为准**。

### 全部失败/回收路径统一规则
| 路径 | 判定 | 终态 |
|---|---|---|
| Worker 显式执行失败 | 两条互斥 UPDATE | `<3`→queued；`>=3`→failed |
| Worker 租约过期回收 | 回收 SQL 同带 `>=3` 判定 | `<3`→queued；`>=3`→**failed（不再用 interrupted）** |
| Worker 崩溃后恢复 | 等价租约过期 → 回收路径 | 同上 |
| 服务重启后恢复 | 不改 retry_count；queued 照常领取；running 且租约过期走回收 | 同上 |
| 达到上限后的终态 | `failed` + error_code，清空 owner/lease，不再被领取条件选中 | — |
| 进程正常停机主动释放 | **不 +1** | queued |
| 重启导致的 `interrupted` | **不 +1**，不占额度 | interrupted |

### 涉及文件与章节
`phase-d-database-design.md` §2.19（L473-556，字段定义 L474、两条 UPDATE L483-500、四态表 L501-508、路径表 L509-516、回收计数表 L537-544）
`phase-d-system-architecture.md` §7.2【5b】（L297-300）、§7.3（L449）、§7.4（L456-472）

### 验收标准
① 连续失败 4 次后 `status='failed'`（尝试序列 1→2→3→4，不再有第 5 次）；② 回收路径在 retry_count=3 时直接 failed；③ `interrupted` 不计入 retry_count；④ 退避实测 1s/2s/4s。

---

## 问题 3：HMAC 两端原始 path 获取方式

### 原问题
原文只写"取 raw path（未解码）"，**未区分发送端与接收端的具体取值 API**；两端容易出现"Spring 取浏览器入站 path、FastAPI 取 `request.url.path`（已解码）"的组合 → `%2F` 被解码为 `/`，签名必然不一致。

### 修复后设计（两端取值来源明确）
| 端 | 取值来源 | 禁止 |
|---|---|---|
| **Spring Boot（发送端）** | `HttpRequest.getURI().getRawPath()`（RestTemplate：`UriComponentsBuilder.build(true)` 保留编码；WebClient：`uri(URI.create(rawUri))`）—— **必须与实际发送给 FastAPI 的请求逐字节一致** | 使用浏览器入站请求的 path（可能带前端前缀 `/api/...`）；使用会重新编码的 `String` 重载 |
| **FastAPI（接收端）** | **ASGI `scope["raw_path"]`（bytes）**，仅 `decode("ascii")` 转字符串 | **`request.url.path`**（Starlette 已解码并可能归一） |

### 配套规则
1. **两端百分号编码处理一致**：path 全程原样字节参与签名，不解码再编码。
2. **`%2F` 不得提前解码为 `/`**：`/ai/%2Fscore` ≠ `/ai//score`（两个不同签名）。
3. **原始 query 必须先按原始 `&` 与第一个 `=` 拆分**（拆分发生在解码之前）。
4. **`%26`、`%3D` 不是分隔符**：`q=a%26b` 是一个参数；`a=b=c` 的 value 为 `b=c` 并重编码为 `b%3Dc`。
5. **name / value 分别独立解码**（各一次，不得先拼接再解码）。
6. **排序规则选定一种：按解码后 name 的 UTF-8 字节序升序**（同名按 value 字节序）。Java 用 `Arrays.compareUnsigned(bytes, UTF_8)`，Python 用 `sorted(..., key=lambda kv: kv[0].encode("utf-8"))`；**禁止 locale 相关比较器**（`Collator`/`localeCompare`）。
7. **反向代理契约**：**Spring → FastAPI 走 Docker 内网直连，不经过 Nginx**（Nginx 只服务浏览器→Spring），故无前缀剥离偏移。若必须经代理：**只允许 TLS 终止**，不得改写 path / 增删尾斜杠 / 解码 `%XX` / 合并 `//`；任何重写导致 401 **属预期，应改配置**。
8. **代理不得在验签前做未定义解码或重写**（同上）。

### 涉及文件与章节
`phase-d-system-architecture.md` §6.6 规则 2（L229-236）、规则 3（L238-262）
`phase-d-tech-stack.md` Q8（L87-96）

### 待决策
无（HMAC-SHA256、nonce 单次使用、验签顺序全部未变）。

### 验收标准
① 同一请求 Spring 签名用的 path 与 FastAPI 校验用的 `raw_path` 逐字节相同；② `%2F` 用例两侧均为 `%2F`（不出现 `/`）；③ 经只做 TLS 终止的代理后签名仍一致；④ 若代理改写 path，FastAPI 返回 401（预期）。

---

## 问题 4：HMAC 测试向量统一为至少 24 条

### 原问题
D.2.3 正文**实际只有 14 条**，但验收要求写"≥24"——数字与内容不一致，且缺少 `%26`/`%3D`/Unicode 参数名/空参数名/多 `=` 等关键边界。

### 修复后设计：27 条实际向量（+2 条附加契约项）
基准 path `/ai/score`。「原始请求」→「规范化 `path_query`」→「接受/拒绝」+ 原因。

| # | 原始请求 | 规范化后的 `path_query` | 结果 | 说明 / 拒绝原因 |
|---|---|---|---|---|
| 1 | `/ai/score` | `/ai/score` | 接受 | 空 query 不加 `?` |
| 2 | `/ai/score?` | `/ai/score` | 接受 | 与 #1 **签名相同**（显式契约） |
| 3 | `/ai/score?a=1&a=2&a=1` | `/ai/score?a=1&a=1&a=2` | 接受 | 重复保留 + 同名按值升序 |
| 4 | `/ai/score?b=&a=` | `/ai/score?a=&b=` | 接受 | 空值保留等号 |
| 5 | `/ai/score?flag` | `/ai/score?flag=` | 接受 | 无等号补 `=` |
| 6 | `/ai/score?q=a+b` | `/ai/score?q=a%2Bb` | 接受 | **原始 `+` → `%2B`** |
| 7 | `/ai/score?q=a%20b` | `/ai/score?q=a%20b` | 接受 | 空格 `%20`，不输出 `+` |
| 8 | `/ai/score?q=%2f` | `/ai/score?q=%2F` | 接受 | hex 大写归一 |
| 9 | `/ai/score?q=%2B` | `/ai/score?q=%2B` | 接受 | `%2B` 编解码幂等 |
| 10 | `/ai/score?q=%zz` | — | **拒绝 400** | 非法百分号编码（非 hex） |
| 11 | `/ai/score?q=%` | — | **拒绝 400** | 非法百分号编码（不足 2 位） |
| 12 | `/ai/score?q=%E4%B8` | — | **拒绝 400** | 截断 UTF-8，禁替换字符 |
| 13 | `/ai/score?q=%E4%B8%AD%E6%96%87` | 原样 | 接受 | 中文 UTF-8 解码再编码 |
| 14 | `/ai/score?q=a%26b` | 原样 | 接受 | **`%26` 不是分隔符** |
| 15 | `/ai/score?q=a%3Db` | 原样 | 接受 | **`%3D` 不是分隔符** |
| 16 | `/ai/score?a=b=c` | `/ai/score?a=b%3Dc` | 接受 | **只按第一个 `=` 拆** |
| 17 | `/ai/score?=v` | — | **拒绝 400** | **空参数名** |
| 18 | `/ai/score?a=1&a=2&b=3` | 同 | 接受 | 基准顺序 |
| 19 | `/ai/score?b=3&a=2&a=1` | `/ai/score?a=1&a=2&b=3` | 接受 | **顺序变化不影响签名**（=#18） |
| 20 | `/ai/score?%61=1` | `/ai/score?a=1` | 接受 | 解码后排序 |
| 21 | `/ai/score?q=1&q=1` | 同 | 接受 | 重复同值**不去重** |
| 22 | `/ai/score?%E4%B8%AD=1&a=2` | `/ai/score?a=2&%E4%B8%AD=1` | 接受 | **Unicode 名按 UTF-8 字节序** |
| 23 | `/ai/score/a/` | 原样 | 接受 | 尾斜杠不归一（≠#24） |
| 24 | `/ai/score/a` | 原样 | 接受 | 尾斜杠缺失保持 |
| 25 | `/ai/%2Fscore` | 原样 | 接受 | **`%2F` 不解码为 `/`** |
| 26 | `/ai/%E4%B8%AD%E6%96%87?v=1` | 原样 | 接受 | **非 ASCII path** 不重编码 |
| 27 | `/ai/sc%zzre` | — | **拒绝 400** | **path 非法百分号编码** |
| 附加 28 | 空 body | `body_hash=SHA256("")`（`e3b0c442...`） | 接受 | 空 body 固定值 |
| 附加 29 | 直连 vs 仅 TLS 终止的代理 | 两者 `path_query` 完全相同 | 接受 | 代理不得改写 path |

**签名值声明**：表中只固定 `path_query` 期望值；**`sig` 的具体十六进制不得在文档中伪称正确**——必须在实现期由两端实算写入 `spec/hmac-vectors.json`，CI 只断言"两侧相同"。

### 涉及文件与章节
`phase-d-system-architecture.md` §6.6 规则 8（L264-296）
`phase-d-tech-stack.md` Q8（L87-96，写"27 条共用向量 + 未实算签名值不写入文档"）
`phase-d23-review.md`（5 处加"D.2.4 已扩至 27 条"标注，保留历史不追改）

### 验收标准
① 向量文件条数 ≥24（当前 27+2）；② 每条在 Spring 与 FastAPI 两侧产出**逐字节相同**的 `path_query`；③ 拒绝项两侧均 400；④ 文档中无任何"看起来像真签名"的硬编码 hex。

---

## 问题 5：MySQL 最低版本

### 原问题
全文只写"MySQL 8"（标题、表格、架构图三处），**未声明最低补丁版本**。本设计大量依赖 CHECK 约束，而 **MySQL 8.0.16 之前 CHECK 被解析但静默忽略** → 约束形同不存在（安全设计失效），且难以察觉。

### 修复后设计
| 位置 | 修订 |
|---|---|
| tech-stack §1.2 标题 | `MySQL 8` → **`MySQL >= 8.0.16`** |
| tech-stack 组件表 | 新增最低版本硬约束说明 + 8.0.16 是 CHECK 强制执行最低版本的理由 |
| tech-stack §1.2 新增声明块 | 5 条：统一要求 8.0.16+ / Docker `mysql:8.0.36`（仍 8.x）/ 启动断言 `SELECT VERSION()` 快速失败 / 与 CHECK 设计对齐 / 不升级 MySQL 9 |
| tech-stack §3 架构图 | `MySQL8` → `MySQL>=8.0.16` |
| database-design 文首 | 新增"数据库最低版本（硬约束）"4 条说明 |
| database-design §2 通用约定 | 补"目标库 MySQL >= 8.0.16" |
| roadmap §4 开头 | 新增"环境前置条件：MySQL >= 8.0.16 + Sprint 1 落地版本断言" |

**不改变技术选型**：仍为 MySQL 8.x；不升级到 MySQL 9。

### 涉及文件与章节
`phase-d-tech-stack.md` L25、L33、L36-41、L139
`phase-d-database-design.md` L13-16、§2 通用约定
`phase-d-mvp-roadmap.md` L65

### 验收标准
① 三份报告无裸"MySQL 8"作为版本要求（仅出现在"MySQL 8 全系不支持部分索引"等解释性语句中）；② 应用启动对 `<8.0.16` 快速失败；③ CI 容器版本 ≥8.0.16；④ Docker 镜像标签为 8.x。

---

## 13 项跨报告一致性终检

| # | 检查项 | 结果 | 证据 |
|---|---|---|---|
| 1 | claims.claim_family_id 身份定义完整 | ✅ | §2.6 三级身份表 + 唯一键 6 项 + ER `VARCHAR claim_family_id UK` |
| 2 | Claim 版本唯一性正确 | ✅ | `UNIQUE(user_id, claim_family_id, version_no)` |
| 3 | Claim supersedes 外键同用户、同 family | ✅ | `(user_id, claim_family_id, supersedes_id) → claims(user_id, claim_family_id, id)` |
| 4 | Evidence 替代外键同用户、同 family | ✅ | `(user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)` |
| 5 | Evidence 仍关联具体 Claim 版本 | ✅ | `(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)` + 字段 claim_id |
| 6 | 旧 Evidence 和 Claim 历史保留 | ✅ | 只新增行；不 UPDATE evidence_text；`superseded_by` 链 + `supersedes_id` 链 |
| 7 | retry_count 最大重试统一为 3 | ✅ | 两条互斥 UPDATE（`>=3`/`<3`）+ 四态表 + 全路径表 |
| 8 | 所有失败/回收路径遵循同一上限 | ✅ | §2.19 路径表 5 行 + §7.3 回收行 + §7.4 统一说明 |
| 9 | Spring/FastAPI raw path 获取一致 | ✅ | Spring `URI.getRawPath()` / FastAPI `scope["raw_path"]`，禁 `url.path` |
| 10 | 测试向量 ≥24 且实际列出 | ✅ | 27 条主表 + 2 条附加（文档内逐条列出） |
| 11 | MySQL 最低版本统一 8.0.16 | ✅ | tech-stack L25/L33/L37-L41/L139、database L13、roadmap L65 |
| 12 | ER/表定义/架构/Claims-Verifier/Roadmap/技术栈无冲突 | ✅ | 抽查 claim_family_id（3 文件 44 处一致）、retry 四态、路径规则、版本号 |
| 13 | MVP 17 / B 7 / C 3 不变 | ✅ | database §4 A 清单 17 行、B 7 行、C 3 表；roadmap L126 同步 |

---

## 五项逐项验收结论

| # | 问题 | 状态 | 关键证据 |
|---|---|---|---|
| 1 | Claim 版本 vs Evidence 替代身份冲突 | **已修复** | claim_family_id 三级身份 + 6 唯一键 + 3 复合外键（含 family 域自引用）+ 5 场景表 |
| 2 | Async retry_count 边界 | **已修复** | `>=3`/`<3` 两条互斥 UPDATE，结构上无第 4 次重试 + 四态表 + 全路径统一 |
| 3 | HMAC raw path 两端来源 | **已修复** | Spring `getRawPath()` / FastAPI `scope["raw_path"]`；8 条配套规则（拆分优先、%26/%3D、UTF-8 排序、代理契约） |
| 4 | 测试向量数量与内容 | **已修复** | 27 条实列（+2 附加），覆盖要求的 16 类边界；签名值不作伪声明 |
| 5 | MySQL 最低版本 | **已修复** | 三份报告统一 `MySQL >= 8.0.16`，并说明 CHECK 依赖与启动断言 |

---

## 未解决问题与是否阻断冻结

| 项 | 内容 | 阻断 | 说明 |
|---|---|---|---|
| 1 | 撤回场景的终止证据形态（终止 evidence vs 靠 claim 状态） | ❌ | 二选一，不影响模型 |
| 2 | 租约 60s / 心跳 30s 具体取值 | ❌ | 调参项 |
| 3 | `ai_tasks.version` 乐观锁是否启用 | ❌ | 可选列 |
| 4 | nonce 表归属（FastAPI 直连 vs Spring 签发） | ❌ | 部署决策 |
| 5 | 密钥存储（env/Vault）与轮换周期、内部 TLS 证书管理 | ❌ | 运维配置 |
| 6 | approval_history 是否独立拆表 | ❌ | MVP 复用 action_logs |
| 7 | 合规保留期限与级联删除 | ❌ | 法务/产品 |
| 8 | Evidence 替代链环检测的跳数上限（20） | ❌ | 实现期可调 |
| 9 | `sig` 具体值需实现期实算写入向量文件 | ❌ | 已在文档声明，不构成设计缺口 |

**结论：五项全部闭环，13 项终检全过，零阻断项。本版可作为阶段 D 的最终冻结版本（D.2.4 FINAL）。**

---

## 附：本轮发现但未处理（仅记录）

| 发现 | 阻断 | 说明 |
|---|---|---|
| `claims` 现共 6 个唯一键，索引写放大略增 | ❌ | 事实表数据量小（单用户千级），可接受；实现期可评估合并 |
| `claim_evidence` 冗余存 `claim_family_id`（可从 claims 联表得到） | ❌ | **这是刻意反范式**：为了让 DB 层一条外键同时校验 family，避免应用层判断；一致性由 FK 保证，不会漂移 |
| `review_queue` 仍为逻辑队列（无独立草稿表） | ❌ | MVP 不引入第 18 张表；二期若需"草稿不落 claims"再评估 |
| `job_description_history` 仍为 B 阶段 | ❌ | B 阶段建表时按 job-pipeline §4.2 实现 |

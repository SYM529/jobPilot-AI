# 阶段 D.2.4 修订日志（逐文件）

修订日期：2026-11-23
修订前备份：`reports/revisions/v6/`（6 份）
未触碰：`reports/revisions/v5/`（仍 5 份）
未生成：SQL / DDL / 迁移脚本
未修改：源代码
未启动：Docker / 数据库 / 应用

---

## 1. `phase-d-database-design.md`（545 → 约 600 行）

| # | 位置 | 修改前 | 修改后 | 问题 |
|---|---|---|---|---|
| 1.1 | 文首设计原则后（新增 L13-16） | 无版本要求 | 新增 **「数据库最低版本（硬约束）：MySQL >= 8.0.16」** 4 条（CHECK 依赖、生成列依赖、统一环境、不升级 9） | 5 |
| 1.2 | §1b ER `CLAIM` 实体 | `VARCHAR claim_id UK`、`INT version` | 加 **`VARCHAR claim_family_id UK`**、`version` → **`version_no`** | 1 |
| 1.3 | §1b ER `CLAIM_EVIDENCE` 实体 | 无 family、无 superseded_by | 加 **`VARCHAR claim_family_id FK`**、**`VARCHAR superseded_by_evidence_id FK`** | 1 |
| 1.4 | §1b 父键对应表 | 5 行（含 claim_id 域替代链） | 6 行：`claim_evidence→claims(user_id,claim_id,claim_family_id)`、`claim_evidence→claim_evidence(user_id,claim_family_id,evidence_id)`、**`claims→claims(user_id,claim_family_id,id)`** | 1 |
| 1.5 | §1b 概念区分表 | `version` | 拆为 **claim_family_id / claim_id / version_no / version history** 四行 | 1 |
| 1.6 | §2 通用约定 | 无版本 | 补 **「目标库 MySQL >= 8.0.16」** | 5 |
| 1.7 | §2.6 claims（整节重写） | 二元 supersedes FK、`version` 字段、3 个 UQ | **三级身份模型表** + 字段（family / version_no / supersedes_id）+ **6 个唯一键**（含 `(user_id,claim_family_id,version_no)`、`(user_id,claim_id,claim_family_id)`、`(user_id,claim_family_id,id)`）+ **supersedes 三列复合外键** + idx_family | 1 |
| 1.8 | §2.7 claim_evidence 抬头与归属约束 | `(user_id, claim_id) → claims(user_id, claim_id)` | **`(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)`**，并说明"一条外键同时校验版本+用户+family"；新增字段 **claim_family_id** | 1 |
| 1.9 | §2.7 superseded_by 约束段（整段重写） | 父键 `UNIQUE(user_id, claim_id, evidence_id)`；外键 claim_id 域 | 父键 **`UNIQUE(user_id, claim_family_id, evidence_id)`**；外键 **family 域**；新增 **「为什么旧方案不成立」** + **5 个必须通过场景表（A/B/C/D/E）** | 1 |
| 1.10 | §2.7 user_statement 时序 SQL | `version=1`，evidence 无 family | `version_no=1` + `claim_family_id=<新 family>`；evidence INSERT 增 `claim_family_id` | 1 |
| 1.11 | §2.7 唯一键段 | 3 项 UQ 文字描述 | **4 项 UQ 表格**（含 `(user_id,claim_family_id,evidence_id)`、防御性四列唯一）+ 5 索引 | 1 |
| 1.12 | §2.19 字段行 | `retry_count(INT，含义=已重试次数…)` | **`retry_count(INT NOT NULL DEFAULT 0，已发生重试次数，取值 0~3；最大失败重试 3 次)`** 【注：本条记录的"总尝试上限 4 次"已被 D.2.4 终验修订移除；现行口径见 db §2.19 —— retry_count 仅统计失败驱动重试，正常停机恢复不计入，不承诺总 Worker 领取次数上限】 | 2 |
| 1.13 | §2.19 显式失败并重试（整段重写） | 单条 UPDATE + "`retry_count>3` 改 failed" | **两条互斥 UPDATE**（`>=3`→failed；`<3`→queued+退避）+ 说明"结构上不可能第 4 次" | 2 |
| 1.14 | §2.19 新增四态表 | 无 | **retry_count 0/1/2/3 完整处理表**（失败重试次序/判定/结果） 【注：原记录的"总尝试上限 4"已由 D.2.4 终验修订移除，现行规则见 db §2.19 / arch §7.4】 | 2 |
| 1.15 | §2.19 新增全路径表 | 无 | **5 条路径统一规则**（显式失败/租约过期/崩溃/重启/达上限） | 2 |
| 1.16 | §2.19 回收计数表 | "是否 +1" 两列表 | 改为 **"retry_count 变化 + 终态"**，加入 `>=3 → failed`、`interrupted 不 +1` | 2 |
| 1.17 | §2.19 延迟重试段 | 无边界 | 引用两条互斥 UPDATE，明确"`>=3` 直接 failed，任何路径不得第 4 次重试" | 2 |
| 1.18 | §3 隔离清单 | 父键列表无 family | 补 **`claims(user_id,claim_id,claim_family_id)`、`claims(user_id,claim_family_id,id)`、`claim_evidence(user_id,claim_family_id,evidence_id)`**；跨用户关联补 family 域替代链与 supersedes | 1 |

---

## 2. `phase-d-system-architecture.md`（449 → 约 490 行）

| # | 位置 | 修改前 | 修改后 | 问题 |
|---|---|---|---|---|
| 2.1 | §6.4 claim_evidence 外键行 | `(user_id, claim_id) → claims(user_id, claim_id)` | **`(user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)`**（说明一条外键校验三项） | 1 |
| 2.2 | §6.4 superseded 外键行 | `(user_id, claim_id, superseded_by_evidence_id)` | **`(user_id, claim_family_id, superseded_by_evidence_id)`**，说明"允许跨版本、禁止跨 family/跨用户"；标注替代 D.2.3 方案 | 1 |
| 2.3 | §6.4 claims supersedes 行 | `(user_id, supersedes_id) → claims(user_id, id)` | **`(user_id, claim_family_id, supersedes_id) → claims(user_id, claim_family_id, id)`**，标注原二元外键"允许跨 family 指向，已废弃" | 1 |
| 2.4 | §6.6 规则 2 path（整段重写） | 笼统"raw path"、Nginx 前缀剥离 | **两端取值来源表**（Spring `getRawPath()` / FastAPI `scope["raw_path"]`，禁 `url.path`）+ `%2F` 不解码 + 尾斜杠不归一 + **代理契约**（内网直连 / 仅 TLS 终止 / 重写致 401 属预期） | 3 |
| 2.5 | §6.6 规则 3 query（新增拆分规则） | 直接"解码再编码" | 新增 **「先按原始 `&` 和第一个 `=` 拆分」**、`%26`/`%3D` 非分隔符、name/value 分别解码、**UTF-8 字节序排序（选定一种）**、空参数名 400、空 query 与仅 `?` 等价 | 3 |
| 2.6 | §6.6 规则 8 向量（整表重写） | 14 条（编号 1-14） | **27 条 + 2 条附加**（含 `%26`、`%3D`、`b=c`、空名、Unicode 名、顺序变化、`%zz` path、`%2F` path、非 ASCII path、代理一致性）+ **签名值不作伪声明** | 4 |
| 2.7 | §7.2【5b】 | 单条 UPDATE + `retry_count > 3` | **两条互斥 UPDATE**（`>=3`→failed 含 finished_at；`<3`→queued+退避），注明"互斥，结构上不可能第 4 次" | 2 |
| 2.8 | §7.3 租约过期行 | 超限 → `interrupted` | **`<3`→queued；`>=3`→failed**（interrupted 不再表示重试耗尽） | 2 |
| 2.9 | §7.4（整节重写） | 文字描述"上限 3 次" | **四态判定表** + 退避落地 + **全路径共用同一上限** + interrupted 不占额度 + 所有权丢失不得重排 + 不自动重试直接终态 | 2 |

---

## 3. `phase-d-claims-verifier.md`（232 → 约 255 行）

| # | 位置 | 修改前 | 修改后 | 问题 |
|---|---|---|---|---|
| 3.1 | §2.1 字段语义表 | `version / supersedes_id` 一行 | 拆为 **claim_family_id / claim_id / version_no / supersedes_id** 四行；标注 `version` 更名为 `version_no` | 1 |
| 3.2 | §2.1 新增身份模型段 | 无 | **三级身份 ASCII 图**（family → V1/V2 → e1/e2 → 替代关系合法）+ 为什么需要 family + DB 层保证说明 | 1 |
| 3.3 | §2.1b 第 4 点 | 父键 `(user_id,claim_id,evidence_id)`、外键 claim_id 域 | 父键 **`(user_id,claim_family_id,evidence_id)`**、外键 **family 域**、**允许跨版本**；新增"为什么不用 claim_id 域" | 1 |
| 3.4 | §2c 追溯链 | `claims(claim_id 业务ID, user_id, …)` | 补 **`claim_family_id[逻辑事实]`、`version_no`** | 1 |

---

## 4. `phase-d-tech-stack.md`（149 → 约 158 行）

| # | 位置 | 修改前 | 修改后 | 问题 |
|---|---|---|---|---|
| 4.1 | §1.2 标题 | `MySQL 8` | **`MySQL >= 8.0.16`** | 5 |
| 4.2 | §1.2 组件表 MySQL 行 | "MySQL 8 \| 保留 \| JSON 列…" | **`MySQL >= 8.0.16`（最低版本硬约束）** + 8.0.16 是 CHECK 强制执行最低版本的理由（列举本设计依赖的 CHECK） | 5 |
| 4.3 | §1.2 新增声明块 | 无 | **5 条版本声明**（统一 8.0.16+ / Docker `mysql:8.0.36` 仍 8.x / 启动断言快速失败 / 与 CHECK 对齐 / 不升级 9） | 5 |
| 4.4 | §3 架构图 | `MySQL8` | **`MySQL>=8.0.16`** | 5 |
| 4.5 | Q8 | 规则 6 条文字 | **拆分优先 / %26 %3D 非分隔符 / 空参数名 400 / UTF-8 字节序 / 两端 raw path 取值 / 代理契约 / 27 条共用向量 / 未实算签名不写入文档** | 3、4 |

---

## 5. `phase-d-mvp-roadmap.md`（148 → 149 行）

| # | 位置 | 修改前 | 修改后 | 问题 |
|---|---|---|---|---|
| 5.1 | §4 开头（新增 L65） | 直接进入 Sprint 1 | 新增 **环境前置条件**：MySQL >= 8.0.16（Docker `mysql:8.0.36`）+ Sprint 1 落地 `SELECT VERSION()` 断言 | 5 |

---

## 6. `phase-d23-review.md`（历史文件，只加标注不追改）

| # | 位置 | 修改 |
|---|---|---|
| 6.1 | 文首（L6-12） | 新增 **「历史文件说明（D.2.4 追加）」**：三处结论已被 D.2.4 修订（替代链归属域 / 向量 14→27 / retry `>3`→`>=3`） |
| 6.2 | 问题 2 第 2 条 | 加 **【D.2.4 修订】claim_id 域与版本模型冲突，已改 family 域** |
| 6.3 | 问题 4 向量段（2 处） | 加 **【D.2.4 实际已扩至 27 条】** |
| 6.4 | 终检表第 5 行 + 验收表第 5 行 | 各加 **【D.2.4 改为 family 域 / 扩至 27 条】** 标注 |

---

## 7. 未改动文件

| 文件 | 原因 |
|---|---|
| `phase-d-comparison.md` | 横向对比结论未变 |
| `phase-d-license-review.md` | 许可证结论未变 |
| `phase-d-review.md` / `phase-d-revision-log.md` | D.1 历史记录 |
| `phase-d2-review.md` / `phase-d2-revision-log.md` | D.2 历史记录 |
| `phase-d21-*` / `phase-d22-*` | D.2.1 / D.2.2 历史记录 |
| `reports/revisions/v3|v4|v5/*` | 历史备份，禁止覆盖 |

---

## 8. 修订统计

| 指标 | 数量 |
|---|---|
| 修改文件 | 6（含 1 个历史文件仅加标注） |
| 修改/新增段落 | 38 处（db 18 / arch 9 / cv 4 / tech 5 / roadmap 1 / d23-review 5 处标注） |
| 新增字段 | 2（`claims.claim_family_id`、`claim_evidence.claim_family_id`） |
| 字段更名 | 1（`claims.version` → `version_no`） |
| 新增唯一键 | 4（claims 3 个 + claim_evidence 2 个，其中 1 个替换旧键） |
| 替换复合外键 | 3（claims supersedes、claim_evidence→claims、claim_evidence 自引用，均改为 family 域） |
| 修改 SQL 语句 | 3（失败重试拆两条、回收判定、SUPERSEDE 外键） |
| 新增测试向量 | 27 + 2 附加（原 14） |
| 表数量变化 | **0**（MVP 17 / B 7 / C 3） |
| 生成 SQL/DDL | **0** |
| 修改源代码 | **0** |

（本文件为修订记录，不含项目代码，不含 SQL 脚本）

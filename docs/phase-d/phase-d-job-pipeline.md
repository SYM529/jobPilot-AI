# 阶段 D：岗位数据与匹配流程设计

调研日期：2026-11-23
证据来源：project-05-bosshunter（能力注册表）、project-04-career-ops（三层去重）、project-07-jobsync（canonical URL+唯一索引）、project-01-openapply（可解释匹配）、project-02-ai-job-search（LLM+程序聚合）、project-06-dossier（信任边界）

---

## 1. 五类岗位数据必须严格区分（用户第六步）

| 类别 | 存储位置（MVP） | 字段来源标记 | 覆盖策略 |
|---|---|---|---|
| ① 平台原始数据 | jobs.raw_payload (JSON) + jobs.source_platform/source_url | source_platform | **MVP 存最新快照**（每次导入覆盖为最新；导入历史第二阶段由 job_description_history 承载） |
| ② 标准化岗位数据 | jobs 标准字段（title/company/location/salary/jd） | provenance source_type=platform | 平台更新按字段冲突策略 |
| ③ 用户个人岗位数据 | **job_field_provenance（source_type=user_edit）** + applications | user_edit | **平台同步不得覆盖**（provenance 单一真相源） |
| ④ AI 分析结果 | job_matches（维度分/reasons/gaps） | model_version + weight_config_version | 可重算，保留历史 |
| ⑤ 用户投递状态 | applications.status | user | 仅用户操作变更 |

**D.2.1 修正**：① 不再写 `+ job_sources`（第二阶段表）；② "永不覆盖"改为"MVP 存最新快照，历史第二阶段"；③ 删除 `user_edited_fields`（已由 provenance 承载）。
**设计原则**：任何字段都可回答"来自哪个平台/是否用户改过/何时改的"。

## 2. 岗位导入与标准化调用链

```
输入方式（MVP）：
  a) 用户粘贴 JD 文本 → 直接进标准化
  b) 用户提供公开招聘 URL → 只读抓取公开页面文本（第二阶段，需合规评估）
  （禁止：模拟登录、绕验证码、私有接口）

JD 文本 → 不可信输入净化（ai-job-search posting_guard 思想）
  → AI 解析（FastAPI）：提取 company/title/location/salary/requirements
  → Java 标准化：
       canonical_url（去 tracking 参数/排序/折 www，借鉴 JobSync urlDedupeKey）
       dedupe_key = url:{canonical} 或 meta:{title|company|location}
       jd_text_hash（SHA256）
  → 保留 raw_payload（原始 JD 文本 + 来源）
  → job 入库（唯一约束 UQ(user_id, dedupe_key)）
```

## 3. 去重策略（借鉴 career-ops 三层 + JobSync 唯一约束）

1. **URL 规范化**：去 tracking 参数、排序、折 www、去 fragment——参考 JobSync `urlDedupeKey` 与 career-ops `normalizeUrl`（剥离 tracking 但保留功能参数 ref/source）。
2. **meta 回退**：无 URL 时用 `title|company|location`（规范化、去法律后缀、大小写折叠）。
3. **内容指纹（第二阶段）**：career-ops 的 SimHash + ATS 三元组强身份；MVP 不做。
4. **DB 兜底**：`UQ(user_id, dedupe_key)` + 捕获 DuplicateKeyException（JobSync P2002 思想）。
5. **已投递保护**：已存在 application 的 job 不参与任何覆盖/合并（显式判断，非 JobSync 的"整条跳过"隐式保护）。

## 4. 冲突处理（用户第六步重点，JobPilot 差异化）

### 4.1 字段级 provenance（D.1 复审四 / D.2 完整化）
**核心原则（D.2 明确）**：
- `jobs` 表保存**当前生效值**（用户看到的、匹配用的值）。
- `job_field_provenance` 保存**字段级来源与历史变更**（追加记录 append-only，不修改旧行）。
- 旧字段 `user_edited_fields(JSON)` 已从 jobs 删除（D.2），来源与"是否用户改过"完全由 provenance 表承载（单一真相源，无重复）。

provenance 表字段（与 database-design §2.7c 一致）：
| 字段 | 含义 |
|---|---|
| field_name | title/company/location/salary/jd/... |
| field_value_text | 该版本的值 |
| source_type | platform / user_edit / ai_inferred（五类数据区分） |
| source_ref | 来源字符串（MVP: source_platform/source_url；B 阶段可指 job_sources.id） |
| version_no / is_current | 字段级版本；**is_current=1 仅一行**（D.2.1：MySQL 8 用生成列 `current_field=IF(is_current=1,field_name,NULL)` + `UNIQUE(job_id,current_field)` 实现，历史行 current_field=NULL 允许多行） |
| changed_at / changed_by | 变更时间与变更人（actor 来自 JWT 或 internal service） |

**如何查询当前有效版本**：`SELECT field_value_text FROM job_field_provenance WHERE job_id=? AND field_name=? AND is_current=true`（或取 max(version_no)）；jobs 表当前值与之一致。
**追加记录模式**：每次字段变更写新行（version_no 递增、旧行 is_current=false），不 UPDATE 旧行内容 → 完整历史可审计。
**MVP ↔ B 阶段衔接**：MVP 用 source_ref 字符串，不依赖 job_sources；B 阶段启用 job_sources 后，source_ref 可平滑指向其 id（迁移回填，本设计不产 SQL）。

五类数据映射：平台原始→raw_payload + source_type=platform；标准化→jobs 标准字段；用户修改→source_type=user_edit；AI 分析→job_matches（独立表）；用户投递→applications（独立表）。

### 4.1b 薪资字段完整三阶段示例（D.2 要求）
| 阶段 | 动作 | jobs.salary_text | job_field_provenance 新增行 | 冲突处理 |
|---|---|---|---|---|
| ① 首次导入 | 平台提供 "20-30K" | 20-30K | {field:salary, value:"20-30K", source_type:platform, source_ref:"greenhouse/acme/123", version_no:1, is_current:true} | 无冲突，直接写入 |
| ② 用户修改 | 用户改为 "25-35K" | 25-35K | 旧行 is_current=false；新增 {value:"25-35K", source_type:user_edit, source_ref:"user", version_no:2, is_current:true, changed_by:uid} | 用户值优先 |
| ③ 平台再更新 | 平台变为 "22-32K" | **仍 25-35K（不变）** | 旧行保持；新增 {value:"22-32K", source_type:platform, version_no:3, **is_current:false**} 仅记录平台新值 | 因当前 is_current 行是 user_edit → **平台更新不覆盖**；UI 提示"平台显示 22-32K，你的记录 25-35K"，用户可裁决（若用户选平台值则手工编辑生成 version_no:4 user_edit 行） |

### 4.2 其他冲突处理示例
| 场景 | 处理 |
|---|---|
| 地点字段，用户未改 | 平台更新 → 更新 jobs + 新 provenance 行 is_current=true；旧行留历史 |
| JD 描述变化 | 全文存 job_description_history（B 阶段）；jd_text_hash 更新，标"建议重新匹配" |
| 同一岗位两平台 | MVP 两条并存标"疑似重复"；B 阶段 canonical 关联 |
| 已投递岗位平台更新 | applications 存在 → 禁止覆盖，仅记 platform 新值提示 |

规则总结：**平台更新不覆盖 user_edit；追加记录保留全部历史；当前值以 is_current 行为准；已投递显式保护**。

### 4.3 岗位下线检测（复审四 Q6）
- 第二阶段：定期只读复查公开 URL，404/明确关闭 → lifecycle_status=closed。
- **不猜测过期**（Dossier 教训：无 stored deadline 不猜）。已投递岗位即使 closed 也不改变 application 状态。

### 4.4 raw_payload 保留策略（复审四 Q8 / D.2.1 修正）
- **MVP 语义（D.2.1 明确）**：jobs.raw_payload 保存**最新一次导入的快照**（覆盖式），非多次导入历史；多次导入历史推迟到第二阶段由 job_description_history 承载。
- **保留**：原始 JD 文本、来源平台、抓取时间、来源 URL、原始字段结构（JSON）——用于追溯、重新标准化、冲突比对。
- **访问权限**：仅该 user 可见（job.user_id 过滤）；不进入 AI 外部请求（只传标准化后的必要字段）；导出需用户主动触发 + 审计。
- **保留期限**：MVP 随 job 生命周期（job 软删则 raw 保留在软删记录中）；彻底删除用户时级联清除【待决策：合规保留期限，需法律/产品确认】。
- **不保留**：平台页面 HTML 全量、无关 Cookie/追踪参数（标准化时已去 tracking，见 §3）。

## 5. 匹配流程（用户第六步 + 阶段 D 决策）

```
job + 当前 resume_version 的 verified claims（须未删除、所属 family 允许正常事实消费；身份待定 Claim 不参与匹配，不得以文本相似或模型置信度绕过；身份核验走独立流程）
 → FastAPI T3：LLM 按 rubric 输出各维度分（Pydantic 结构化）
      维度（借鉴 ai-job-search 04-job-evaluation）：
        技术技能 / 经验 / 行为文化 / 职业方向  (+ 硬 gate: 地点/语言/资格)
 → Java 程序聚合（借鉴 ai-job-search rank_state.py overall_score Fraction）：
      权重可配置（写入 DB weight_config，不硬编码）
      UQ(user_id, job_id, resume_version_id, model_version, weight_config_version)（不同权重配置的评分都保留）
      程序加权 → 总分 → 分档（Strong/Good/Moderate/Weak/Poor）
      硬 gate FAIL → 直接排除（不因高分入选）
 → job_match 输出：score_total + dim_scores + reasons[] + gaps[] + hard_gates
```

**关键**（纠正归因）：程序加权来自 **ai-job-search 的 rank_state.py:291-306**（Fraction 精确加权），**不是 OpenApply**（OpenApply 是整数权重 match.ts）。这一点已在 phase-d-comparison 0.2 记录。

**可解释性**：reasons/gaps 必须输出（OpenApply 01 §3 的 reasons 设计）；低分如实呈现、不美化（ai-job-search 的 honesty 规则）。

## 6. 同步策略（用户第六步 + 第二阶段）

### 6.1 MVP：只支持手动导入
- 手动粘贴 JD / 手动上传 JD 文件；无自动同步、无需 sync_tasks 启用。
- 理由：用户原则"无平台授权不做自动采集"；MVP 控制复杂度。

### 6.2 第二阶段：经授权的平台适配器
- Adapter 接口（借鉴 BossHunter Collector Protocol + 能力注册表）：
  ```
  interface JobAdapter { platform; capabilities: Set<Capability>; collect(request) -> RawJob[] }
  ```
  平台能力注册表：新平台默认只有 `collect`（只读），deliver/monitor 永不授予（对齐用户"不自动发送"原则）。
- 只接入公开、无需登录的 ATS API（Greenhouse/Lever/Ashby 公开端点，借鉴 JobSync 的三平台）；不碰登录墙/验证码/风控。
- 增量：有条件的平台用 since/updated_after 游标（补 JobSync 无增量游标的不足）；无游标则全量+去重收敛。

### 6.3 同步可靠性（第二阶段实现）
- sync_tasks 表（cursor/status/retry/error）+ 幂等键。
- 单 adapter 互斥：MySQL 唯一约束 `UQ(user_id, adapter_name, status=running)` 或简单行锁（MVP 无分布式需求）。
- 部分成功：单条失败记日志继续（JobSync completed_with_errors）。
- 失败恢复：stale task 标 interrupted，用户可重试（JobSync reapStaleRuns 思想）。
- 审计：sync 运行写 action_log。

## 7. 明确禁止（合规红线）
- 模拟登录、绕过验证码、绕过风控、调用未公开私有接口。
- 自动投递简历、自动发送任何消息、自动监听 HR 回复并自动回复。
- 抓取需登录/授权平台的数据（除非用户明确提供授权且合规评估通过）。

## 8. 与七项目对照

| 设计点 | 借鉴 | 规避 |
|---|---|---|
| raw payload 保留 | — | JobSync 无 raw 的教训 |
| 三层去重 | career-ops + JobSync | BossHunter 空 dedup 占位 |
| 字段级冲突+用户修改保护 | 独立设计 | JobSync 整条跳过不更新 |
| 岗位描述历史 | 独立设计 | 四个项目均无字段历史 |
| 能力注册表（只读） | BossHunter | 其 deliver/monitor 不借鉴 |
| 评分程序聚合 | ai-job-search | career-ops 无公式 / JobSync 正则解析 |
| 无自动提交 | career-ops 原则 | BossHunter/jobagent 自动提交 |

## 10. 审核状态机衔接（D.1 复审五交叉引用）
岗位流程产生的定制简历/招呼语进入审核状态机（完整定义见 phase-d-system-architecture.md §5，D.1 已修订）：
- drafted（AI 生成）→ reviewed（用户检查）→ approved（批准特定版本，绑 content_hash）→ user_action_required（用户自行投递）→ completed/failed。
- 内容修改即失效旧审批；审批单次使用（consumed_at）；`completion_source` 区分 user_reported（用户自述，MVP 唯一）与 platform_verified（平台验证，MVP 不实现）。
- 已投递记录写回 applications，与岗位 lifecycle_status 解耦：岗位关闭不改变投递状态。

（本文件为设计，不含项目代码；D.1 复审已更新）

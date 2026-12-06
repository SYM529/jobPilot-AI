# E.12 阶段零：简历管理与版本工作流 — 基线核验报告

- 核验时间：2026-11-30 19:48–20:00（GMT+8）
- 性质：**只读**核验（本轮不修改任何文件）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`

---

## 1. 结论摘要

| 核验项 | 结论 | 说明 |
|---|---|---|
| 简历 CRUD（创建/列表/详情） | **已存在** | `ResumeController` 6 个端点全部可用 |
| 简历版本（列表/详情/编辑追加） | **已存在** | 版本不可变，`source=parse\|user_edit` |
| 文件存储 | **已存在** | `LocalResumeStorage`，键为 `users/{userId}/{uuid}.{ext}` |
| 上传校验 | **已存在** | `ResumeUploadValidator`（扩展名 + 结构 + 大小 + 标题清洗） |
| 解析链路 | **已存在（DOCX 可用 / PDF 不可用）** | Spring → FastAPI `/internal/v1/documents/extract` |
| 解析状态 | **已存在** | `pending / succeeded / failed`（无 `parsing`，同步解析） |
| Claim / Evidence 与 `resume_version_id` | **已存在** | 证据行带版本锚点，定位四要素齐备 |
| 按版本查事实（含证据体） | **缺失** | 仅 `/claims?resumeVersionId=` 列表（不含证据、上限 100） |
| 版本级证据/事实计数 | **缺失** | 无任何聚合接口 |
| 简历列表的版本数 / 最近版本 | **缺失** | DTO 只有 `createdAt` |
| 前端简历详情独立路由 | **缺失** | 仅 `/resumes` 单页内联详情 |
| 前端证据关联展示 | **缺失** | 只有跳转事实库的按钮 |

**无阻断性问题**：文件存储策略、解析链路、认证上下文、Claim 准入均已有明确实现，本轮可继续实施。唯一"字段级"限制是 `resumes` 表**没有 `updated_at`**（V3 冻结），因此"更新时间"不得伪造，只能展示真实的"最近版本时间"。

---

## 2. 简历模块现状（后端）

### 2.1 端点（`server/src/main/java/com/jobpilot/resume/web/ResumeController.java`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/resumes` | multipart（`file` + 可选 `title`）→ 201 详情 |
| GET | `/api/v1/resumes` | 当前用户列表（创建时间倒序） |
| GET | `/api/v1/resumes/{resumeId}` | 详情（含当前版本正文） |
| GET | `/api/v1/resumes/{resumeId}/versions` | 版本列表（`version_no` 升序） |
| GET | `/api/v1/resumes/{resumeId}/versions/{versionId}` | 版本详情（含正文） |
| PUT | `/api/v1/resumes/{resumeId}/versions/{versionId}/content` | 追加 `user_edit` 版本 |

- userId 来源：`currentUserProvider.requireCurrentUserId()`（只信赖认证上下文）。
- 越权/不存在：统一 404 `40403`（RESUME_NOT_FOUND）/ `40404`（RESUME_VERSION_NOT_FOUND），不泄露存在性。

### 2.2 领域模型（与 D.2.4 对照）

**`Resume`**（V3 `resumes`）：`id, user_id, title, original_file_key, file_type, file_sha256, parse_status, current_version_id, created_at, deleted_at`
— **无 `updated_at`**（Q-02 全局待决，V3 未建）。

**`ResumeVersion`**（V5 `resume_versions`）：`id, user_id, resume_id, version_no, content_json, source, content_hash, created_at`
— 版本不可变，无 update/delete 通道；`UNIQUE(resume_id, version_no)`。

**`ResumeParseStatus`**：`pending / succeeded / failed`（Q-09 待决，实现期候选值，已在 E.3-A 报告登记；**刻意不设 `parsing`**——同步解析无中间态）。

**`ResumeSource`**：`parse / user_edit / ai_tailored`（本期只产生前两者）。

### 2.3 仓储

| 端口 | JDBC 实现 | 测试替身 |
|---|---|---|
| `ResumeRepository` | `JdbcResumeRepository`（`@Repository`，全部语句带 `user_id`） | `InMemoryResumeRepository` |
| `ResumeVersionRepository` | `JdbcResumeVersionRepository` | `InMemoryResumeVersionRepository` |

**无聚合/计数端口**（版本数、证据数均无）——本轮需补。

---

## 3. 文件存储现状

- 抽象：`ResumeStorage`（`store(userId, type, bytes) → key` / `delete(key)`）
- 实现：`LocalResumeStorage`，根目录 `app.resume.storage-root`（默认 `var/resumes`，绝对规范化后使用），**不在 Web 静态资源目录内**。
- 存储键：`users/{userId}/{uuid}.{ext}`，**永不含用户原始文件名**；`Resume` 构造器拒绝 `..`、`/`、`\` 开头的键（路径穿越最后一道闸）。
- 大小限制：`ResumeProperties.maxFileSizeBytes` 默认 10 MiB（**冻结设计未规定**，属实现期候选，已在 E.3-A 登记），`maxRequestSizeBytes` 11 MiB；经 `MultipartConfigElement` 下发，不改 `application.yml`。
- 失败清理：存储异常 → 503 不建记录；建记录失败 → 删除刚写文件；解析失败 → 保留原件、状态 `failed`、**不建版本**。

**结论：存储策略已存在且可用，本轮直接复用，不新增任何存储方案。**

---

## 4. 解析链路现状

```
POST /api/v1/resumes ──► ResumeService.upload
   ├─ ResumeUploadValidator.validate    (扩展名/结构/大小/标题/SHA-256)
   ├─ ResumeStorage.store               (原件落盘)
   ├─ ResumeRepository.insert           (pending)
   └─ ResumeTextExtractor.extract
        ├─ AiServiceResumeTextExtractor ──► FastAPI POST /internal/v1/documents/extract
        │      (ai/app/api/routes/documents.py → services/document_extractor.py)
        └─ DisabledResumeTextExtractor   (app.ai.enabled=false 时如实失败)
   成功 → versions.create(source=parse) + parse_status=succeeded + current_version_id
   失败 → parse_status=failed，不建版本
```

- AI 侧现有：`documents.py`（文本抽取）、`resume_facts.py`（事实候选抽取）、`generation.py`、`matches.py`。
- 解析＝同步调用，**无任务队列、无重试、无 `parsing` 状态**；状态机只有三态，本轮不扩展枚举。
- DOCX 可用；PDF 文本抽取在 AI 侧未实现（返回 501 → 服务端记为 `failed`），页面上已如实提示。

**结论：解析链路已存在，本轮不新增第二套解析流程。**

---

## 5. Claim / Evidence 关联现状

- `ClaimEvidence` 字段：`resume_version_id`（`resume_excerpt` 必填、`user_statement` 必为 null）、`locator(page, paragraph, char_start, char_end)`。
- **E.9 规则已落地**：`paragraph` 1-based（0/负数拒绝）、允许 `null` 但**键必须存在**（缺键 ≠ 显式 null）、`charEnd > charStart`、`evidence_text` 必须与原文区间逐字一致。
- 读通道：
  - `ClaimEvidenceRepository.findCurrentByResumeVersion(userId, resumeVersionId)` —— 只返回当前有效（未替代）证据。
  - `ClaimService.list(userId, status, page, pageSize, resumeVersionId)` —— 返回"当前证据锚定该版本"的事实，**分页上限 100，且不含证据体**。
- 准入：`ClaimAdmissionPolicy` + `ClaimFamilyIdentityRegistry`，`pending_identity` 整族排除，AI 不能自行置 verified。

**缺口**：没有"某版本的 事实 + 该版本证据"一次性读接口；版本级计数无任何来源。

---

## 6. 前端现状

| 项 | 现状 |
|---|---|
| 路由 | `/resumes`（单页，列表 + 内联详情）；**无 `/resumes/:resumeId`** |
| API 客户端 | `web/src/api/resumes.ts`（6 个函数，类型完整） |
| 列表列 | 标题 / 类型 / 解析状态（原样英文值）/ 上传时间 / 查看 |
| 版本表 | 版本 / 来源 / 创建时间 / 操作（查看、关联事实→跳转 `/claims?resumeVersionId=`、抽取事实） |
| 证据展示 | 无（只有跳转按钮与抽取对话框内的候选证据） |
| 解析状态文案 | 直接输出 `pending/succeeded/failed` 原值 |

---

## 7. 测试基线（未重跑，取上一轮 surefire 结果）

- 后端全量：**1120 运行 / 1043 PASS / 0 FAIL / 0 ERROR / 77 SKIPPED**（100 个测试类）。
- 简历相关测试类：`ResumeServiceTest`、`ResumeUploadValidatorTest`、`ResumeEndpointTest`、`LocalResumeStorageTest`、`ResumeFileTypeTest`、`ResumeParseStatusTest`、`ResumeMigrationStaticCheckTest`、`JdbcResumeRepositoryTest`、`FactExtraction*` 系列。
- 真实 MySQL 相关（`JdbcResumeRepositoryTest` 等）在 Docker 未运行时为 **BLOCKED**。

---

## 8. 冻结边界核验

| 项 | 结果 |
|---|---|
| V1–V18 文件数 | **18**（`V1__create_users.sql` … `V18__create_approvals.sql`） |
| V19 | **不存在** |
| V1–V18 SHA-256 | 与本轮实施前基线一致（18/18，见 §8.1） |
| ADR-001/002/003 | mtime 仍为 2026-11-23，SHA-256 未变 |
| `app.persistence.mode` | `memory`（`application.yml:38`） |
| `reliable` 标注 | `false`（`ApprovalController:167` 起 `"in_memory"` + reliability 头） |
| Git | 分支 `main`，**0 提交**（`HEAD` 不存在），10 项未跟踪 |
| Docker | **不可达**（`dockerDesktopLinuxEngine` 管道不存在），本轮未启动 |

### 8.1 V1–V18 SHA-256（前 16 位）

```
V1  9c1fbb91c2d4faa4   V10 60cfdfd9df6d9b76
V2  b90002ece85a93df   V11 7643f6def0b8a5c4
V3  604febdb27ef8485   V12 d8d90da19cc3a95f
V4  f53cc1c49b01ff82   V13 d8b6c228da4a401e
V5  2a86579f53a2b2d3   V14 7cd1fe64dcc3193b
V6  9a78bb8652960fd1   V15 f71eada25247629f
V7  cf3c32564868fe22   V16 b6b98e2d3db67776
V8  8f8200e3a7dc4866   V17 c2dd81bc1e09289c
V9  e8b0f9c94deddf98   V18 47b1a6eb12b0ac06
```

ADR：

```
ADR-001 a389d693ae0703db
ADR-002 4891502b55cf0901
ADR-003 8082a60bc71ec7ca
```

---

## 9. 阻断判定

| 潜在阻断 | 判定 | 依据 |
|---|---|---|
| 文件存储策略未定 | **不阻断** | `LocalResumeStorage` 已存在并登记 |
| 解析链路缺失 | **不阻断**（DOCX 可用） | `AiServiceResumeTextExtractor` → FastAPI |
| `resumes.updated_at` 不存在 | **不阻断** | 改用真实的"最近版本时间"，并显式标注口径 |
| 无版本级证据读接口 | **不阻断**（本轮补齐） | 只读聚合，不改表结构 |
| userId 不可信 | **不阻断** | `CurrentUserProvider` 唯一来源 |
| 需改冻结迁移 | **不阻断** | 全部改动落在应用层 |

---

## 10. 本轮计划实施范围（供后续报告对照）

1. **E12-1** 简历列表补：版本数、最近版本号、最近版本时间（真实聚合），解析状态中文化。
2. **E12-3** 版本列表补：`fileType`、`isCurrent`、`evidenceCount`、`claimCount`。
3. **E12-5** 新增只读端点 `GET /api/v1/resumes/{resumeId}/versions/{versionId}/claims`：返回该版本锚定的事实 + 该版本证据（含定位四要素与完整性判定、`pendingIdentity` 标记）。
4. **前端**：`/resumes/:resumeId` 路由、证据面板、匹配入口（带入简历/版本，但匹配仍需用户确认）。
5. **不改**：V1–V18、ADR、表结构、持久化模式、审批语义。

---

## 11. 本报告之外未做的事

- 未连接数据库、未执行 SQL、未运行 Flyway、未启动 Docker。
- 未重跑测试（基线数字取上一轮 surefire 结果）。
- 未修改任何生产代码或测试代码。

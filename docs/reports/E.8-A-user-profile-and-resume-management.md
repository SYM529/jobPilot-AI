# E.8-A：用户资料与简历管理后端实现

- 执行时间：2026-11-29 21:20–21:40（CST）
- 性质：正式业务代码阶段（非设计阶段）
- **核心结论：本阶段清单内的功能在 E.2（用户资料）与 E.3（简历）阶段已完整实现并通过测试。本轮工作是：按契约逐条核验 → 补齐 3 个缺失测试 → 明确 1 个受 DDL 阻断的缺口。未新增生产代码。**
- 全量回归：**1010 运行 / 1009 通过 / 0 失败 / 0 错误 / 1 跳过**

---

## 一、基线核验摘要

| 项 | 结果 |
|---|---|
| Git | 分支 `main`，**0 commits**，工作区全未跟踪 |
| 技术栈 | Spring Boot 4.1.3 / Java 17 / MySQL 8.4.13 / Jackson 3 |
| `user` 包 | 21 个类（domain / repository / service / web / api 五层齐全） |
| `resume` 包 | 21 个类（含 storage / parse / extract 三层） |
| 相关测试类 | 22 个（user 8 + resume 14） |
| 认证与租户 | `CurrentUserProvider`（`SecurityContextCurrentUserProvider`）从 Bearer 令牌解析 userId；控制器不接收 userId 参数 |
| 测试库隔离 | 全部 JDBC 集成测试经 `TestDatabases` 指向 `jobpilot_test`（E.7-F-F-C 已修复） |
| 主库状态 | `jobpilot` 15 张业务表 **0 行**（干净 V18 基线） |

**核验方法**：逐条对照本阶段"用户资料 API 契约"与"简历管理功能清单"，把每一项映射到已有实现位置与已有测试，只对**没有测试证据**的项补测。

---

## 二、实现功能清单（功能 → 实现位置 → 验证方式）

### 2.1 用户资料

| 契约要求 | 实现位置 | 验证 |
|---|---|---|
| `GET /api/v1/users/me/profile` | `UserProfileController#getProfile` | `UserProfileEndpointTest`「GET 有档案 → 200」 |
| `PUT /api/v1/users/me/profile`（upsert） | `UserProfileController#upsertProfile` → `UserProfileService#upsertCurrentProfile` | 「首次创建」「整体替换」 |
| 未建档 GET → `40402 PROFILE_NOT_FOUND` | `UserProfileService.ProfileNotFoundException` → `GlobalExceptionHandler` | 「GET 无档案 → 404 40402」 |
| summary ≤ 2000 字符 | `UserProfileUpdateRequest.summary` `@Size(max=2000)` + 领域层纵深防御 | `UserProfileDtoTest`「2000 通过 / 2001 拒绝 / 2000 个 emoji（4000 码元）拒绝」 |
| targetRoles ≤ 20 项 × ≤ 100 字符 | `@Size(max=20)` + `List<@NotBlank @Size(max=100)>` | 「超 20 项拒绝」「元素超 100 拒绝」「恰 20×100 无违规」 |
| workplacePrefs 同上 | 同上 | 同上（共用校验路径） |
| JSON 字符串数组 | Jackson 反序列化为 `List<String>` | 同上 |
| 不允许客户端传 userId | DTO `@JsonIgnoreProperties(ignoreUnknown = false)` | 「未知字段 userId → 400 40002」+ **本轮新增**「JSON 类型错误」 |
| userId 只来自服务端 | Service 无参 `getCurrentProfile()` / `upsertCurrentProfile(request)`，内部取 `CurrentUserProvider` | `UserProfileServiceTest`「隔离：Provider 给出 8 时看不到 7 的档案」 |
| 更新时间处理 | **无法实现**：`user_profiles` 表无 `updated_at` 列（Q-02 全局待决） | 见 §九 缺口 G-1 |

### 2.2 简历管理

| 功能 | 实现位置 | 验证 |
|---|---|---|
| 1. 创建简历记录 | `ResumeService#upload` → `ResumeRepository.insert` | `ResumeServiceTest`「上传成功：简历 succeeded」 |
| 2. 上传简历文件 | `POST /api/v1/resumes`（multipart）→ `ResumeStorage#store` | `ResumeEndpointTest`「上传 DOCX → 201」 |
| 3. 记录文件元数据 | `original_file_key` / `file_type` / `file_sha256` / `title` / `parse_status` | 同上（响应不含内部字段，见 §六） |
| 4. 建立简历版本 | `ResumeVersionRepository.insert(versionNo=1, source=parse)` + `current_version_id` 指针 | 「生成 version_no=1 的 parse 版本 + 当前版本指针」 |
| 5. 查询当前用户简历列表 | `GET /api/v1/resumes`（内部 `list(userId)`） | 「列表只返回自己的简历」 |
| 6. 简历详情 + 版本列表 | `GET /api/v1/resumes/{id}`、`GET /api/v1/resumes/{id}/versions`、`/{versionId}` | 「版本列表按 version_no 升序」 |
| 7. 严格所有权 | 每个查询/写入都带 `userId`：`requireResume` / `requireVersion` → 404 `40403` / 三元组不符 `40404` | 「用户 A 不能读 B 的简历」「他人版本 id 也不可用」 |
| 文件大小/类型/文件名校验 | `ResumeUploadValidator`（10 MiB；仅 docx/pdf；扩展名与内容一致性） | `ResumeUploadValidatorTest` 10 例 |
| 文件名不当路径 | 文件名只用于推导标题，存储键由服务端生成 | 校验层 + 存储层 + **本轮新增**端到端断言 |
| 路径与 URL 分离 | 响应 DTO 刻意不含 `original_file_key`；无 HTTP 下载端点 | `ResumeDtos` 类注释 + §六 |
| 不把文件内容写日志 | 仅记录 `bytes={length}` | `LocalResumeStorage` L66 核查 |
| 上传失败无虚假版本 | 存储失败 → 零数据库记录；DB 失败 → 清理原件 | `ResumeServiceTest`「存储失败：零数据库记录」「数据库失败：清理刚写入的原件」 |

---

## 三、新增和修改文件列表

**生产代码：零改动**（`find server/src/main -newermt` 为空）。

| # | 文件 | 类型 | 变更行 | 内容 |
|---|---|---|---|---|
| 1 | `server/src/test/java/com/jobpilot/user/web/UserProfileEndpointTest.java` | 修改 | +30 | 新增 2 个用例：JSON 类型错误、JSON 语法错误 |
| 2 | `server/src/test/java/com/jobpilot/resume/web/ResumeEndpointTest.java` | 修改 | +31 | 存储替身加 `stored()` 访问器；新增 1 个端到端路径穿越用例 |

新增文件：**无**。新增 Flyway 迁移：**无**。

---

## 四、BEFORE / AFTER SHA-256

备份目录：`backups/E8-A-20261129T132210Z/`（BEFORE 见 `SHA256SUMS`）

| 文件 | BEFORE | AFTER |
|---|---|---|
| `UserProfileEndpointTest.java` | `3e60efa49e48232dd07d88188849b7dc1d8eb08f846fb71c192c2ac99309f70d` | `a6d192b29ea767c1d45a23faa2562c3e943fea575dc61012f8dabdf0740c4e51` |
| `ResumeEndpointTest.java` | `c58b0897ac89ff2a19067f958612596e2ffde7c96c54fbf1e31f9c31397fece7` | `e5e98b2d3f785a1b60082913a2c71d6642895213a1c77f4542442a6f382fc949` |

---

## 五、关键 API 示例

### 5.1 用户资料

```http
PUT /api/v1/users/me/profile
Authorization: Bearer <token>
Content-Type: application/json

{
  "headline": "后端工程师",
  "summary": "六年 Java/Spring 经验……",
  "location": "重庆",
  "targetRoles": ["后端工程师", "平台工程师"],
  "workplacePrefs": ["远程", "混合"]
}
```
```json
200 OK
{
  "code": 0,
  "message": "ok",
  "data": {
    "headline": "后端工程师",
    "summary": "六年 Java/Spring 经验……",
    "location": "重庆",
    "targetRoles": ["后端工程师", "平台工程师"],
    "workplacePrefs": ["远程", "混合"]
  },
  "timestamp": "…",
  "requestId": "…"
}
```

```http
GET /api/v1/users/me/profile      → 200（有档案）
GET /api/v1/users/me/profile      → 404 {"code":40402,"message":"…"}
PUT  非法 JSON 类型                 → 400 {"code":40002}
PUT  未知字段 userId                → 400 {"code":40002}（拒绝，不静默忽略）
```

**PUT 是整体替换**：字段缺省 / 显式 `null` / 空字符串都表示"清空该字段"（E.2-B1 Q-C 裁决），不是 PATCH。

### 5.2 简历

```http
POST /api/v1/resumes
Authorization: Bearer <token>
Content-Type: multipart/form-data

file=<binary>; title=我的简历（可选）
```
```json
201 Created
{
  "code": 0,
  "data": {
    "id": 12, "title": "我的简历", "fileType": "docx",
    "parseStatus": "succeeded", "currentVersionId": 31,
    "createdAt": "2026-11-29T13:30:00Z",
    "currentVersion": { "id":31, "versionNo":1, "source":"parse", "content":"张三\n后端工程师…" }
  }
}
```

```http
GET  /api/v1/resumes                                   → 200 列表
GET  /api/v1/resumes/{id}                              → 200 详情 / 404 40403（他人简历）
GET  /api/v1/resumes/{id}/versions                     → 200 版本列表
GET  /api/v1/resumes/{id}/versions/{versionId}         → 200 / 404 40404
PUT  /api/v1/resumes/{id}/versions/{versionId}/content  → 200 新版本（source=user_edit）
```

错误码：空文件/超限 `40001`；类型不支持 `41501`；同用户同文件重复 `40903`；他人资源 `40403`；三元组不符 `40404`。

---

## 六、数据隔离实现说明

1. **身份来源唯一**：`CurrentUserProvider`（生产实现读 SecurityContext，令牌由 `JwtCodec` 验签）。控制器方法签名里**没有** userId 参数，请求体也**没有**归属字段。
2. **Service 层不收 userId 入参**（用户资料）：`getCurrentProfile()` / `upsertCurrentProfile(request)` 内部取当前用户——调用方即使想传也无处可传。
3. **纵深防御**：仓储层每条 SQL 都带 `user_id = ?`；跨用户查询返回空 → 服务层转 404（不泄露存在性，而非 403）。
4. **简历三元组校验**：`requireVersion(userId, resumeId, versionId)` 三个条件同时匹配；版本 id 属于他人简历时返回 `40404` 而非命中。
5. **实测证据**：
   - `UserProfileServiceTest`「隔离：Provider 给出 8 时看不到 7 的档案」「upsert 只写 8 自己的行」
   - `UserProfileEndpointTest`「隔离：用户 42 的 PUT 不影响用户 7」
   - `UserProfileEndpointTest`「未知字段 userId → 400 40002」（客户端无法指定归属）
   - `ResumeEndpointTest`「用户 A 不能读取用户 B 的简历（404 40403）」
   - `ResumeServiceTest`「人工编辑：不能改他人简历」「版本 id 不属于该简历 → 404 40404」

---

## 七、文件存储设计与限制

| 项 | 设计 |
|---|---|
| 存储键 | `users/{userId}/{UUID}.{ext}`，**完全由服务端生成**；用户文件名不参与路径 |
| 与 URL 的分离 | 响应 DTO（`Summary` / `Detail` / `VersionSummary` / `VersionDetail`）**刻意不含** `original_file_key`、`file_sha256`、`user_id`；系统**没有** HTTP 下载端点，存储键只在服务端内部使用 |
| 路径穿越 | 双重防护：`ResumeUploadValidator` 只取文件名最后一段作标题（不含分隔符）；`LocalResumeStorage` 对含 `..` 的键在 IO 前直接拒绝（`delete`/`load` 同样） |
| 大小/类型 | 10 MiB 上限（`ResumeProperties.maxFileSizeBytes`，冻结设计未规定，属候选值）；仅 `.docx` / `.pdf`，且**只信内容不信 `Content-Type`/扩展名**（扩展名与内容不一致 → `41501`） |
| 失败一致性 | 存储失败 → 不写任何数据库记录；数据库失败 → 删除刚落的原件（避免孤儿文件） |
| 日志 | 只记 `userId` 与 `bytes` 长度，**不记文件内容、不记文件名正文** |
| 本地开发边界 | `LocalResumeStorage` 落在配置的根目录下（相对路径），仅适用于本地/单机；**未实现**对象存储、加密、多副本、防病毒扫描、访问审计——生产前必须替换实现 |

---

## 八、测试命令与真实执行结果

### 8.1 命令

```bash
# 离线编译
./mvnw -o clean test-compile

# 目标用例（本轮新增测试所在类）
DB_HOST=127.0.0.1 DB_PORT=3307 DB_NAME=jobpilot DB_USER=… DB_PASSWORD=… \
  ./mvnw -o test -Dtest='UserProfileEndpointTest,ResumeEndpointTest'

# 全量
DB_HOST=127.0.0.1 DB_PORT=3307 DB_NAME=jobpilot DB_USER=… DB_PASSWORD=… \
JOBPILOT_RUN_STARTUP_TEST=true ./mvnw -o test
```

### 8.2 结果（分开统计）

**目标用例**

| 类 | 运行 | PASS | FAIL | ERROR | SKIPPED |
|---|---|---|---|---|---|
| `UserProfileEndpointTest` | 11 | 11 | 0 | 0 | 0 |
| `ResumeEndpointTest` | 9 | 9 | 0 | 0 | 0 |
| 合计 | 20 | **20** | 0 | 0 | 0 |

**全量后端**

| 指标 | 数值 |
|---|---|
| 运行 | 1010 |
| **PASS** | **1009** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | **1** |
| BLOCKED | 0 |
| NOT_RUN | 0（除设计占位） |

- 唯一 Skipped：`AuthEndpointTest.repositoryFailure_doesNotBecomeSuccess`（`assumeTrue(false)` 设计占位），**不计入 PASS**。
- 与上一轮（E.7-F-F-C：1007 / 1006 / 0 / 0 / 1）相比：**+3**（本轮新增 2 + 1）。

**本轮新增的 3 个用例**

| 用例 | 断言 |
|---|---|
| JSON 类型错误（`targetRoles` 传字符串） | 400 `40002`，且**原值未被当成"清空"落库**（回读 headline/targetRoles 仍为原值） |
| JSON 语法错误（截断请求体） | 400 `40002`，且 summary 原值保留 |
| 路径穿越文件名端到端 | 上传 `../../etc/passwd.docx` → 201；**存储键** `users/7/{uuid}.docx`，不含 `..`、不含 `etc` |

### 8.3 主库零写入核验

全量测试（含 `DB_NAME=jobpilot` 已设置）后：

```
jobpilot: users=0  user_profiles=0  resumes=0  resume_versions=0  approvals=0  action_logs=0
```

集成测试全部落在 `jobpilot_test`（`JdbcUserProfileRepositoryTest` 6 例、`JdbcResumeRepositoryTest` 10 例均真实执行、0 Skipped）。

---

## 九、尚未实现的功能及阻断原因

| # | 缺口 | 阻断原因 | 影响 | 能否绕过 |
|---|---|---|---|---|
| **G-1** | 用户资料**更新时间**（`updated_at`） | `user_profiles` 表（V3）**没有 `updated_at` 列**；Q-02「可变实体 updated_at 由 DB 维护」在 E.7-F 已对**其它**表裁决，但 V3 未包含该列，本阶段禁止改 DDL/新增迁移 | 无法回答"资料最后修改于何时"；无法做乐观并发控制（ETag/If-Match） | 否。需一次增量迁移（如 V19 给 `user_profiles` 加 `updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP`）——**需单独裁决** |
| G-2 | 简历**下载/预览**端点 | 设计要求"存储路径与公开下载 URL 分离"，但从未批准下载端点；`ResumeStorage#load` 目前**仅服务端内部使用** | 用户上传后无法取回原件 | 否。若需要，须先定授权模型（`Content-Disposition`、审计、限流） |
| G-3 | 简历**标题/元数据修改** | 本阶段功能清单未包含；现有仅 `PUT .../content`（改正文） | 用户不能改标题 | 不阻断（不在清单内） |
| G-4 | 对象存储 / 加密 / 病毒扫描 | 属基础设施范畴，当前 `LocalResumeStorage` 为本地实现 | 只适合本地开发 | 否，需基础设施决策 |

> 说明：G-1 是**唯一**影响本阶段"契约要求"的 DDL 缺口（契约里写了"更新时间处理"）。按指令"如果现有 DDL 没有足够字段支撑某项功能，不得擅自修改 DDL。先实现可由现有结构支持的部分，并将缺口列出"，本轮未改 DDL，仅在此列出。

---

## 十、Git 状态

| 项 | 状态 |
|---|---|
| 分支 | `main` |
| 提交 | **0**（仓库仍无首个 commit） |
| 本轮是否 add/commit | **否** |
| 工作区 | 与开工前一致（全部未跟踪） |

---

## 十一、对"是否需要重复实现"的判断说明

本阶段清单的 12 项功能（资料 5 项 + 简历 7 项）**在 E.2-D2 / E.3-A 阶段已全部落地**，且已有 22 个测试类覆盖。按指令"若发现已存在实现，优先扩展，不重复创建"，本轮**没有重写任何生产代码**，而是：

1. 逐条把契约映射到实现位置与既有测试（§二）；
2. 找出**唯一没有测试证据**的契约项——"JSON 类型错误"——补 2 个用例；
3. 把"路径穿越"从"校验层/存储层双单测"提升为**端到端断言**（新增 1 个用例）；
4. 明确列出 1 个受 DDL 阻断的契约缺口（`updated_at`）。

若验收期望的是"重新实现一遍"，请指出——但按当前仓库状态，重复实现只会产生两套并行逻辑，与本阶段"不重复创建"的约束冲突。

---

## 十二、阶段边界确认

| 禁止项 | 是否遵守 |
|---|---|
| 修改 V1–V18 / 新增 Flyway 迁移 | ✅ 零改动 |
| DROP / CREATE / TRUNCATE | ✅ 未执行 |
| 切换 `app.persistence.mode=jdbc` | ✅ 仍 `memory` |
| 修改 `reliable=false` | ✅ 未动 |
| 自动登录/自动投递/自动发送 | ✅ 未实现也未改 |
| 修改前端 | ✅ 未动 |
| 新增 Redis / MQ / LangGraph | ✅ 未引入 |
| 提交 Git | ✅ 未提交 |
| 测试数据写入 `jobpilot` | ✅ 全量后主库仍全 0 |
| 改变 API 契约 / 错误码 / 字段含义 | ✅ 未改（新增测试只是**验证**既有契约） |
| 用 Mock 掉真实安全逻辑 | ✅ 越权/隔离用例走真实 Service + 真实校验链 |

完成报告，停止，等待人工验收。

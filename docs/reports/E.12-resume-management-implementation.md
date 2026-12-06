# E.12 简历管理与版本工作流 — 实施报告

- 实施时间：2026-11-30 19:48–20:06（GMT+8）
- 仓库：`E:\WorkBuddy\JobPilot AI\jobpilot`（分支 `main`，**0 提交**）
- 环境：Windows / JDK 17 / Maven（离线）/ Node + Vite；**Docker 未启动、未连接任何数据库、未执行任何 SQL**
- 备份目录：`backups/E12-20261130T115053Z/`（10 个文件）

---

## 1. 阶段执行摘要

E.12 的原定范围（简历管理中心、上传、版本管理、解析状态、Claim/Evidence 证据查看、与匹配/材料流程衔接）中，**上传、存储、解析、版本不可变、编辑追加**在 E.3-A 已经实现并验收。本轮因此**没有重写任何已有链路**，只补齐缺失的四块：

| 缺口 | 处理 |
|---|---|
| 列表缺"版本数 / 当前版本 / 最近版本时间" | 新增只读聚合端口 + 服务，两条 GROUP BY 批量查询 |
| 版本列表缺"是否当前版本 / 证据数 / 事实数" | 同上，`current` 取自 `resumes.current_version_id` 而非版本号推断 |
| 无"某版本的事实 + 证据"读接口 | 新增 `GET /resumes/{id}/versions/{vid}/claims`，复用事实层准入数据源 |
| 详情不可深链、证据只能跳转到事实库 | 新增 `/resumes/:resumeId` 路由 + 页面内证据面板 |

**没有**新增表、字段、迁移、依赖；**没有**修改 `persistence=memory` 与 `reliable=false`。

---

## 2. 基线核验结果（详见 `docs/reports/E.12-phase0-baseline.md`）

| 项 | 结论 |
|---|---|
| 简历 CRUD / 版本 / 编辑追加 | 已存在（E.3-A），全部复用 |
| 文件存储 | 已存在：`LocalResumeStorage`，键 `users/{userId}/{uuid}.{ext}` |
| 上传校验 | 已存在：扩展名 + 结构（魔数/ZIP）+ 大小 + 标题清洗 + SHA-256 |
| 解析链路 | 已存在：Spring → FastAPI `/internal/v1/documents/extract`；DOCX 可用、PDF 未实现（如实 `failed`） |
| 解析状态 | 三态 `pending/succeeded/failed`（无 `parsing`，同步解析） |
| Claim/Evidence 与 `resume_version_id` | 已存在，定位四要素 + E.9-R1/R2 规则已落地 |
| 版本级证据读接口 | **缺失**（本轮补齐） |
| `resumes.updated_at` | **不存在**（V3 冻结），因此不展示"更新时间" |
| V1–V18 / V19 / ADR | 18 个文件哈希一致、无 V19、ADR 未变 |

---

## 3. 新增功能清单

### E12-1 简历管理中心
- 列表列：标题、类型、**当前版本**（`vN` / "无版本"）、**版本数**、解析状态（中文化）、**最近版本时间**、上传时间、操作。
- 解析状态映射为中文（`待解析 / 解析成功 / 解析失败`），**不新增状态枚举**。
- 空态、加载态（`v-loading`）、错误态（`el-alert`）、上传中禁用与重复提交保护：沿用既有实现。
- 页面明写：**模型没有 `updated_at`**，展示的是"最近版本创建时间"。

### E12-2 简历上传与创建
- **完全复用**既有 `POST /api/v1/resumes`：文件名安全（存储键永不含原始文件名）、类型按内容校验（不信 `Content-Type`）、大小上限取 `ResumeProperties.maxFileSizeBytes`（默认 10 MiB，既有配置，未新造阈值）、失败不留下虚假记录。
- 本轮**未修改**校验逻辑与阈值，仅扩展响应 DTO 的统计字段。

### E12-3 版本管理
- 版本表列：版本号、来源、文件类型、**是否当前版本**、**事实/证据数**、创建时间、操作。
- `current` 由服务端 `current_version_id` 判定；前端不按 `versionNo` 推断。
- 历史版本永不覆盖（既有 `ResumeVersionRepository` 没有 update/delete 通道，本轮未动）。

### E12-4 解析状态
- 严格映射三态；解析失败时详情页显示"原件已保存、PDF 解析当前不可用、DOCX 可能损坏"，不泄露路径/堆栈。
- **未新增重新解析入口**：当前解析是上传时的同步动作，没有"重新解析"服务；按"没有安全能力就不造第二套流程"处理。

### E12-5 Claim / Evidence 证据查看
- 新增只读端点 `GET /api/v1/resumes/{resumeId}/versions/{versionId}/claims`。
- 返回：事实（`claimId / claimFamilyId / versionNo / claimType / claimText / sourceType / verificationStatus / confidence / identityStatus / pendingIdentity`）+ 该版本证据（`evidenceId / evidenceType / evidenceText / locator{page,paragraph,charStart,charEnd} / resumeVersionId / locatorComplete`）。
- 页面：每条事实显示状态标签；`pendingIdentity=true` 单独标"身份待定（不参与匹配与生成）"；证据显示原文片段、段落（1-based，空则"未标注（允许）"）、字符区间、页码（空则"页码未标注"）、锚定版本。

### E12-6 与匹配/材料流程衔接
- 版本行提供"去匹配"入口，**只做导航**（`/matches`），不通过 URL 带入简历或版本——匹配页仍需用户自己选职位与版本。
- 未自动创建匹配记录、未自动生成材料、未自动批准。

---

## 4. 修改文件清单（10 个既有文件）

| # | 文件 | 改动摘要 | 行变更 |
|---|---|---|---|
| 1 | `server/.../resume/web/ResumeController.java` | 注入 overview/claim 服务；list/detail/versions 改走聚合视图；新增 `/claims` 端点 | 63 |
| 2 | `server/.../resume/web/ResumeDtos.java` | `Summary/Detail` 加统计字段；`VersionSummary` 加 `fileType/current/evidenceCount/claimCount`；新增 `VersionClaimView`/`EvidenceView`/`Locator` | 181 |
| 3 | `server/.../resume/config/ResumeConfiguration.java` | 新增 2 个 Bean（`resumeOverviewService`、`resumeVersionClaimService`） | 25 |
| 4 | `server/.../claim/service/ClaimService.java` | 新增只读方法 `claimsForResumeVersion` + `AnchoredClaim` 记录 | 57 |
| 5 | `server/test/.../resume/web/ResumeEndpointTest.java` | Fixture 装配新 Bean；新增 5 个 E.12 用例 + 种入辅助 | 263 |
| 6 | `server/test/.../claim/service/ClaimServiceTest.java` | 新增 6 个 `claimsForResumeVersion` 用例 | 87 |
| 7 | `server/test/.../auth/web/AuthUnconfiguredHttpTest.java` | Fixture 补 3 个 Bean（该切片显式引入 `ResumeController`，构造器变更必须同步） | 36 |
| 8 | `web/src/api/resumes.ts` | 扩展类型；新增 `listVersionClaims` | 72 |
| 9 | `web/src/views/ResumesView.vue` | 列表/版本列扩展、证据面板、路由深链、匹配入口、时间格式化 | 309 |
| 10 | `web/src/router/index.ts` | 新增 `/resumes/:resumeId` 路由 | 8 |

## 5. 新增文件清单（7 个）

| # | 文件 | 行数 | 作用 |
|---|---|---|---|
| 1 | `server/.../resume/repository/ResumeStatsRepository.java` | 64 | 只读聚合端口（版本统计 / 证据统计） |
| 2 | `server/.../resume/repository/JdbcResumeStatsRepository.java` | 111 | 两条 GROUP BY 批量查询，均带 `user_id` |
| 3 | `server/.../resume/service/ResumeOverviewService.java` | 125 | 组装"简历/版本 + 统计 + 当前版本标记" |
| 4 | `server/.../resume/service/ResumeVersionClaimService.java` | 50 | 三元组归属校验 + 转调事实层 |
| 5 | `server/test/.../resume/repository/InMemoryResumeStatsRepository.java` | 93 | 测试替身（从真实内存数据算统计，不硬编码） |
| 6 | `server/test/.../resume/service/ResumeOverviewServiceTest.java` | 241 | 批量性、如实性、当前版本指针、租户隔离 |
| 7 | `server/test/.../resume/repository/JdbcResumeStatsRepositoryTest.java` | 91 | SQL 静态契约（只读 / 带 user_id / 分组形状 / 空集合不发查询） |

---

## 6. 备份清单与 BEFORE / AFTER SHA-256

备份目录：`backups/E12-20261130T115053Z/`（10 文件，**未覆盖任何历史备份**）。

| 文件 | BEFORE | AFTER | 行变更 |
|---|---|---|---|
| `ResumeController.java` | `726833a8b3b334b8c12be16e14d540e6343d9b321e41007b74efa29086b8723c` | `d7e06c5b5f47f10a793100b441d5936b04e3f5c0792406896eeb24b3dcefbfb3` | 63 |
| `ResumeDtos.java` | `a025e36f6b9e8fde63f9abf66517555c027f5bc08e064317b1bda928388091d1` | `2d25986ea17f030b9c77ec5e25c65fca7bf0ccb5440ce9f6299b7d1113917583` | 181 |
| `ResumeConfiguration.java` | `175a8be6c190a54c8e49d91d455625b91b3770baaf275f2083d72124ec80c58d` | `681d381a85d2bd35ace3640d80fce7ea7d263b3278c8b7cde5ec8c3c216a0dcf` | 25 |
| `ClaimService.java` | `f3fadfc09a6e8168b17d930ab09952dea592590638ee61d552335e9f40effa61` | `4c3c260f79c43490ec476c594fa1e07f76a2ef824bc581812113d6fcd30b03d2` | 57 |
| `ResumeEndpointTest.java` | `e5e98b2d3f785a1b60082913a2c71d6642895213a1c77f4542442a6f382fc949` | `9e7af741765de0ab62212f63025da582601f04f2a4f1f49afa1b54b16412e24e` | 263 |
| `ClaimServiceTest.java` | `1e36a3dc55ce130e13a127a177d76af32a421a7c6c7886c54e97c0c2e9114908` | `78acc200b00f8469fa952c85a5bafa748d5d5cd4515429e5d1ea7cb401b9ccd7` | 87 |
| `AuthUnconfiguredHttpTest.java` | `c46f093d3480d8147c5a401874d8bd5b96e31b029c1b335ca58e713f9c447922` | `07903e2a359bbfec7421e5a97bd2da435274d61151b6bcc890092b4517511dd4` | 36 |
| `resumes.ts` | `84921ff12d5c87f8b4a4202a427ef578f81a5e0d4d644d6826e5e3a8f4393981` | `79dc392a589caf1975c98c298b174e05868f4a5b4de0b9739c582ba44a938f41` | 72 |
| `ResumesView.vue` | `4fe28db0241be0e521529f3b3fdb0436f6b9d2a10485f9c317bc378fd52a34e0` | `70e79e42cce495c75a88aaf098128726a94774de0ae45b8ff7db2e5c739bb58f` | 309 |
| `router/index.ts` | `b9b7872a498a6a32a83c237154326a2c44e77c25273596507851c18ef513c161` | `36103553506c99cc7815742dff4fca6e2de0717c661bd0bf6fdce8ded278b158` | 8 |

新增文件（无 BEFORE，只有 AFTER）：

| 文件 | SHA-256 |
|---|---|
| `ResumeStatsRepository.java` | `8a25410be7121d07c9a40b9e4821a0e2a8a27ea9149ecd76c2932adcdd093bfb` |
| `JdbcResumeStatsRepository.java` | `eb4bc23ad438d8cabad7d9004fc0fa8119a9f56cd3c532fef656cd3ab3a72bd8` |
| `ResumeOverviewService.java` | `4df1610229d95eaec7c41d88d8e74c0a1b43f7f9887112c7f6e3d9d4010e5641` |
| `ResumeVersionClaimService.java` | `a856dfd5b040de30a483bfd7ab5a01ddaa28fb2bdcbb40a85f36a2f87d26aa1b` |
| `InMemoryResumeStatsRepository.java` | `b10a99bda002bb0a489acf1c21edc4d25a956266fa83c50f19efe129cbf0f3c3` |
| `ResumeOverviewServiceTest.java` | `fd219a3f2063d21b586b9561c8f5a1fe31979ff7daf6478042fefdf95f6bba1d` |
| `JdbcResumeStatsRepositoryTest.java` | `c99a70e847b16fb48f4fe6280cc8bc6abbd2ce5847b308f3bd398799369e0511` |

---

## 7. 新增 / 变更 API 清单

统一响应封装 `ApiResponse{code,message,data,requestId}`、前缀 `/api/v1`，全部走 `CurrentUserProvider` 取 userId。

### 7.1 `GET /api/v1/resumes`（加性扩展）

```http
GET /api/v1/resumes
Authorization: Bearer <token>
```

```json
{
  "code": 0,
  "message": "ok",
  "requestId": "…",
  "data": [
    {
      "id": 12,
      "title": "张三-后端-2026",
      "fileType": "docx",
      "parseStatus": "succeeded",
      "currentVersionId": 34,
      "createdAt": "2026-11-30T11:52:03Z",
      "versionCount": 3,
      "latestVersionNo": 3,
      "lastVersionAt": "2026-11-30T11:58:41Z"
    }
  ]
}
```

- `versionCount / latestVersionNo / lastVersionAt` 为**新增加性字段**；无版本时 `versionCount=0` 且后两者为 `null`（不是 0、不是简历创建时间）。

### 7.2 `GET /api/v1/resumes/{resumeId}/versions`（加性扩展）

```json
{
  "data": [
    { "id": 33, "versionNo": 1, "source": "parse", "fileType": "docx",
      "current": false, "evidenceCount": 2, "claimCount": 1,
      "createdAt": "2026-11-30T11:52:04Z" }
  ]
}
```

### 7.3 `GET /api/v1/resumes/{resumeId}/versions/{versionId}/claims`（**本轮新增**）

```http
GET /api/v1/resumes/12/versions/33/claims
Authorization: Bearer <token>
```

```json
{
  "code": 0,
  "data": [
    {
      "claimId": "cl_xxx_1",
      "claimFamilyId": "cf_xxx",
      "versionNo": 1,
      "claimType": "skill",
      "claimText": "六年 Java 后端开发经验",
      "sourceType": "resume_parsed",
      "verificationStatus": "verified",
      "confidence": null,
      "identityStatus": "confirmed",
      "pendingIdentity": false,
      "evidence": [
        {
          "evidenceId": "ev_xxx",
          "evidenceType": "resume_excerpt",
          "evidenceText": "六年 Java 后端开发经验",
          "locator": { "page": 1, "paragraph": 1, "charStart": 0, "charEnd": 12 },
          "resumeVersionId": 33,
          "statementSource": null,
          "statedAt": null,
          "createdAt": "2026-11-30T11:53:00Z",
          "locatorComplete": true
        }
      ]
    }
  ]
}
```

错误码（与既有简历端点一致）：

| 场景 | HTTP | code |
|---|---|---|
| 未认证 | 401 | 40101 |
| 简历不存在 / 不属于当前用户 | 404 | 40403 |
| 版本不存在 / 不属于该简历 | 404 | 40404 |

### 7.4 未新增的端点（有意不做）
- `DELETE /resumes/{id}`：`resumes.deleted_at` 有列但**没有删除规则裁决**（是否影响证据/匹配追溯），不实现。
- 文件下载：既有明确边界（本阶段范围外），不做。
- 重新解析：无异步任务/重试基础设施，不造第二套流程。

---

## 8. 前端路由与页面

| 路由 | 组件 | 说明 |
|---|---|---|
| `/resumes` | `ResumesView.vue` | 列表 + 上传；点击行动进入详情 |
| `/resumes/:resumeId`（新增） | `ResumesView.vue`（同组件） | 深链直达；地址与选中项双向同步（`router.replace` + `watch`） |
| `/matches` | 既有 | 由版本行"去匹配"进入，不带预选参数 |

页面能力：列表统计列、解析状态中文、版本表（当前版本标记 / 事实证据计数）、证据面板（原文片段 + 定位）、抽取事实对话框（既有）、关联事实跳转（既有）、去匹配入口（新增）。

---

## 9. Resume / ResumeVersion 字段映射（D.2.4）

| 表（V3/V5） | 列 | 领域字段 | 本轮用途 |
|---|---|---|---|
| `resumes` | `id, user_id, title, original_file_key, file_type, file_sha256, parse_status, current_version_id, created_at, deleted_at` | `Resume` 同名 | 列表/详情展示；`current_version_id` 判定"当前版本" |
| `resume_versions` | `id, user_id, resume_id, version_no, content_json, source, content_hash, created_at` | `ResumeVersion`（`content_json` → `content` 纯文本） | 版本表、正文、`source` 展示 |
| （无） | **无 `updated_at`** | — | 页面展示"最近版本时间"，不伪造更新时间 |

统计来自聚合查询，不新增任何列：

```sql
-- 版本统计
SELECT resume_id, COUNT(*) AS version_count, MAX(version_no) AS latest_version_no,
       MAX(created_at) AS last_version_at
FROM resume_versions WHERE user_id = ? AND resume_id IN (?, …) GROUP BY resume_id;

-- 证据统计（只算当前有效证据）
SELECT resume_version_id, COUNT(*) AS evidence_count, COUNT(DISTINCT claim_id) AS claim_count
FROM claim_evidence WHERE user_id = ? AND resume_version_id IN (?, …)
  AND superseded_by_evidence_id IS NULL GROUP BY resume_version_id;
```

---

## 10. Claim / Evidence 关联说明

- 数据源：`ClaimEvidenceRepository.findCurrentByResumeVersion(userId, versionId)`（只返回未替代证据），与事实库列表的版本过滤**同一数据源**，没有第二套准入判断。
- 事实按 `claimId` 归组：同一事实在该版本上的多条证据合并为一条记录（页面不重复计数）。
- 身份：`ClaimFamilyIdentityRegistry` 的判定随每条事实下发为 `identityStatus` + `pendingIdentity`；`pending_identity` 在页面上单独标注"不参与匹配与生成"，**不显示成已验证事实**。
- 定位：`paragraph` 1-based、可 `null`；`page` 可 `null`；`charStart/charEnd` 恒定有效；`locatorComplete` 仅在 page 与 paragraph 都有值时 true，并在页面文案中说明"不完整 ≠ 证据无效"。
- 只读：新增路径不写任何表，不改变 `verificationStatus`（解析成功 ≠ 事实已验证）。

---

## 11. 文件存储方案与实际复用

| 项 | 内容 |
|---|---|
| 抽象 | `ResumeStorage`（`store/delete/load`） |
| 实现 | `LocalResumeStorage`（根目录 `app.resume.storage-root`，默认 `var/resumes`，绝对规范化） |
| 键 | `users/{userId}/{uuid}.{ext}`，**不含原始文件名**；`Resume` 构造器拒绝绝对路径与 `..` |
| 大小 | `maxFileSizeBytes` 10 MiB / `maxRequestSizeBytes` 11 MiB（**既有配置，未新造阈值**） |
| 类型校验 | `ResumeFileType.matchesContent`（魔数 / ZIP 结构），**不信 `Content-Type`** |
| 失败清理 | 存储失败 → 503 不建记录；建记录失败 → 删文件；解析失败 → 保留原件、`failed`、不建版本 |
| 本轮改动 | **零**（仅 DTO 增加统计字段） |

---

## 12. 解析链路调用说明

```
POST /api/v1/resumes (multipart)
  └─ ResumeService.upload
       ├─ ResumeUploadValidator.validate   (0 痕迹拒绝非法文件)
       ├─ ResumeStorage.store              (原件落盘)
       ├─ ResumeRepository.insert(pending)
       └─ ResumeTextExtractor.extract
            └─ AiServiceResumeTextExtractor → FastAPI POST /internal/v1/documents/extract
       成功 → ResumeVersion(source=parse, version_no=1) + parse_status=succeeded + current_version_id
       失败 → parse_status=failed（不建版本、不把空文本当成功）
```

- 同步解析、无队列、无 `parsing` 中间态（既有设计，本轮未改）。
- PDF 文本抽取在 AI 侧未实现 → 服务端记为 `failed`，页面如实提示（不伪造成功）。
- 本轮**未修改 AI 服务**任何代码。

---

## 13. 租户隔离证据

| 层 | 证据 |
|---|---|
| 认证 | `CurrentUserProvider.requireCurrentUserId()`；未认证 401（`AuthUnconfiguredHttpTest` 17 例全部通过，含 `listResumes_withoutAuthConfig_is503`） |
| 服务 | `ResumeService.requireResume/requireVersion` 全部按 `(id, userId)` / `(id, resumeId, userId)` 三元组；`ResumeOverviewService` 只吃调用方 userId |
| 新增读接口 | `ResumeVersionClaimService.claimsForVersion` **先** `requireVersion` 三元组校验，**再**取证据（不存在"只凭 versionId 就能读"的路径） |
| SQL | 两条统计语句均带 `user_id = ?`（`JdbcResumeStatsRepositoryTest` 静态守住）；证据查询 `findCurrentByResumeVersion` 带 `user_id = ?` |
| 越权语义 | 404 `40403`/`40404`，不区分"不存在"与"不属于你"（`versionClaims_isolation` 用例断言 404 而非 403） |
| 测试 | `ResumeEndpointTest.versionClaims_isolation`、`ResumeOverviewServiceTest.list_isTenantScoped/detail_rejectsOtherUser/versions_rejectsOtherUser`、`ClaimServiceTest.claimsForResumeVersion_isTenantScoped` |

---

## 14. 测试统计

命令：`cd jobpilot/server && ./mvnw -o test`（2026-11-30 20:03 前后，Docker 未运行）

| 指标 | 数值 |
|---|---|
| 测试类 | 102 |
| 运行 | **1141** |
| **PASS** | **1064** |
| FAIL | **0** |
| ERROR | **0** |
| SKIPPED | 77 |
| BLOCKED（真实库） | **77**（全部为需 MySQL 的 JDBC 用例；Docker 不可达） |
| NOT_RUN | 见 §17 |

与上一轮（1120 / 1043 / 0 / 0 / 77）相比：**+21 运行、+21 通过**，新增用例全部 PASS，跳过数不变。

本轮新增/扩展：

| 测试类 | 用例数 | 结果 | 覆盖点 |
|---|---|---|---|
| `ResumeEndpointTest` | 14（**+5**） | 14 PASS | 列表统计字段与 null 语义、版本 `current` 与证据计数、`/claims` 内容与定位、`paragraph=null` 合法、跨用户 404 |
| `ResumeOverviewServiceTest` | 5（新增） | 5 PASS | 批量一次调用、入参集合、无版本时 0/null、当前版本指针、租户隔离 |
| `JdbcResumeStatsRepositoryTest` | 5（新增） | 5 PASS | 只读、带 `user_id`、分组形状、`COUNT(DISTINCT)`、空集合不发查询（`verifyNoInteractions`） |
| `ClaimServiceTest` | 25（**+6**） | 25 PASS | 版本锚定过滤、替代证据排除、多证据归组、租户隔离、`pendingIdentity` 标记、非法参数 |
| `AuthUnconfiguredHttpTest` | 17 | 17 PASS | 认证未配置下新端点仍 fail-closed 503 |

关键断言摘录（不以方法名代替断言）：

- `versions_carryCurrentFlagAndEvidenceCounts`：`data[0].current == true`、`evidenceCount == 2`、`claimCount == 1`；编辑后 `data[0].current == false`、`data[1].current == true`、`data[1].evidenceCount == 0`。
- `versionClaims_returnsAnchoredFacts`：`evidence[0].resumeVersionId == v1`、`locator.paragraph == 1`、`charStart == 0`、`charEnd == 12`、`locatorComplete == true`。
- `versionClaims_paragraphNullIsLegalNotComplete`：`locator.paragraph` 为 `null`（键存在）、`charEnd == 12`、`locatorComplete == false`。
- `claimsForResumeVersion_excludesSupersededEvidence`：`markSuperseded` 后返回空列表。
- `list_usesSingleBatchAndReportsEmptyHonestly`：`versionQueryCalls == 1`、入参为全部简历 id、无版本项 `latestVersionNo == null`。
- `emptyCollectionsSkipQuery`：`verifyNoInteractions(jdbc)`。

### 前端验证

| 项 | 结果 |
|---|---|
| `npx vue-tsc --noEmit` | **PASS**（无输出 = 无错误） |
| `npm run build` | **PASS**（`✓ built in 1.93s`，产物 `web/dist/index.html` 20:02:20） |
| 前端自动化测试 | **NOT_RUN**（项目无前端测试框架；新增依赖被禁止） |
| 浏览器端实际交互 | **NOT_RUN**（需后端 + MySQL） |

---

## 15. BLOCKED 项目

| 项 | 原因 |
|---|---|
| `JdbcResumeRepositoryTest`、`JdbcClaimRepositoryTest`、`JdbcResumeStatsRepository` 真实执行等 77 例 | Docker 未运行，无数据库；**未将 Skipped 计入 PASS** |
| 新增两条统计 SQL 的索引命中与执行计划 | 需 MySQL `EXPLAIN`；静态只能证明语句形状与租户条件 |
| `claim_evidence(resume_version_id)` 相关索引行为（是否存在覆盖索引） | 同上；未验证，若缺失则为性能问题而非正确性问题 |
| 证据统计在超大版本量下的代价 | 同上 |

---

## 16. NOT_RUN 项目

| 项 | 说明 |
|---|---|
| 浏览器端页面行为（列表/深链/证据面板/去匹配） | 需后端 + MySQL |
| 前端组件/API 自动化测试 | 无框架，未安装 |
| 上传真实 PDF/DOCX 的端到端解析 | 依赖 AI 服务运行（本阶段未启动任何服务） |
| 深链刷新后的状态恢复 | 逻辑实现但未在浏览器验证 |

---

## 17. 冻结边界核验

| 项 | 结果 |
|---|---|
| V1–V18 SHA-256 | **18/18 与基线一致**（前 16 位：`9c1fbb91…, b90002ec…, 604febdb…, f53cc1c4…, 2a86579f…, 9a78bb86…, cf3c3256…, 8f8200e3…, e8b0f9c9…, 60cfdfd9…, 7643f6de…, d8d90da1…, d8b6c228…, 7cd1fe64…, f71eada2…, b6b98e2d…, c2dd81bc…, 47b1a6eb…`） |
| V19 | **不存在**（迁移目录仍 18 个文件） |
| Accepted ADR | **未修改**（`ADR-001 a389d693…`、`ADR-002 4891502b…`、`ADR-003 8082a60b…`，mtime 仍 2026-11-23） |
| `app.persistence.mode` | `memory`（未改） |
| `reliable=false` | 未改（`ApprovalController` 仍以 `in_memory` + reliability 头输出） |
| 新增依赖 | **无**（未引入 Redis / MQ / LangGraph；`pom.xml`、`package.json` 未改） |
| Claim 准入 | 未改：`ClaimAdmissionPolicy` / `ClaimFamilyIdentityRegistry` 一行未动 |
| Evidence 定位语义 | 未改：`ClaimLocator` 校验（1-based、可空、区间长度）零改动 |
| 人工审批 | 未改；简历侧无任何审批/投递动作 |
| 自动登录/投递/发消息 | 无 |
| Git | `.git` 存在但 **HEAD 不存在（0 提交）**，10 项未跟踪；本轮未提交、未推送 |

---

## 18. 未解决问题与风险

| 编号 | 问题 | 影响 | 建议 |
|---|---|---|---|
| R-1 | 两条统计 SQL 未在真实 MySQL 执行 | 正确性依赖静态断言 + InMemory 替身 | 授权 Docker 后在真实库上跑一条含多版本/多证据的夹具，并 `EXPLAIN` 两条语句 |
| R-2 | `resumes` 无 `updated_at` | 无法展示"更新时间"，只能展示"最近版本时间" | 属 D.2.4 决策，不在本阶段扩展 |
| R-3 | PDF 解析不可用（AI 侧未实现） | PDF 上传必 `failed` | 属既知缺口（E.3-A 已登记），需单独立项 |
| R-4 | 无"重新解析"能力 | 解析失败只能重新上传（受 SHA 去重限制，同文件无法重传） | 需异步任务 + 状态机扩展，须先裁决 |
| R-5 | 证据统计口径只算"当前有效证据" | 与事实库列表口径一致；但历史证据不计入，用户可能疑惑 | 页面文案已说明；如需要可加"含历史"开关（需新查询） |
| R-6 | 前端"去匹配"不预选版本 | 用户需重新选版本，多一步 | 有意为之（禁止替用户选择）；若裁决允许预选可加 query 参数 |
| R-7 | `AuthUnconfiguredHttpTest` 需为 `ResumeController` 新依赖补 Bean | 每新增控制器依赖都要同步该 fixture | 已记录，属测试装配成本 |

---

## 19. 下一阶段建议

1. 授权 Docker 后：跑 77 例真实库用例 + 对两条统计 SQL 做 `EXPLAIN`（确认 `(user_id, resume_id)` / `(user_id, resume_version_id)` 索引可用）。
2. 裁决"重新解析"与"简历删除"两条业务规则（当前均无规则，故未实现）。
3. 前端若要覆盖关键路径，需先批准引入测试框架（本轮按禁止项未装）。
4. PDF 解析作为独立议题推进（依赖 AI 侧实现，不属于 UI 阶段）。

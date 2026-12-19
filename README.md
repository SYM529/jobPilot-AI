# JobPilot AI

AI 求职工作台：把简历变成可核验的事实库，再基于事实做职位匹配、材料生成、人工复核和投递跟踪。

**核心原则：AI 只生成草稿，人做最终决定。** 系统不自动投递、不自动给 HR 发消息；所有对外内容必须经过「草稿 → 复核 → 批准」才能使用。

当前状态：MVP 功能已实现（E.0–E.23），本地可完整启动；尚未做生产级加固和真实用户验证。

## 功能范围

- **简历管理**：PDF / DOCX / TXT 上传、文本提取、版本保留
- **事实库（Claims）**：从简历抽取候选事实，逐条人工确认，每条都带原文定位和证据
- **职位管理**：JD 粘贴、文件上传（PDF/DOCX/TXT）或**链接导入**（抓取公开网页正文），字段标准化，保留原始文本；**从公开职位源找职位（RemoteOK）**：关键词搜索 + 粗排 + 一键导入为职位（不自动投递）
- **职位匹配**：规则提取要求 + 确定性加权（当前 `rules-mvp`，非大模型打分），输出匹配理由、覆盖率与差距
- **求职材料**：定制简历、招呼语、HR 回复建议，生成内容强制引用已确认事实；**按 JD 优化简历**（重排已确认事实 + 命中标注 + 匹配摘要，原文逐字不改写）；**导出 ATS 友好 DOCX / PDF**
- **面试准备**：基于已确认事实与匹配报告生成确定性问答（事实支撑题 / 差距题），只读不落库
- **核验（Verifier）**：程序规则 + 可选 LLM 语义审查，三态输出，不伪造通过
- **人工复核与审批**：内容变更后旧审批自动失效，审批单次消费
- **投递跟踪**：用户自行投递后回填状态，记录操作审计；**跟进提醒与状态复盘**（规则派生，7 天未更新 / 待处理提醒）
- **异步任务**：`ai_tasks` 表 + 租约 + fencing token，失败重试与过期回收

## 主要接口（本轮新增）

均以 `/api/v1` 为前缀，需登录态（`Authorization: Bearer <access_token>`），响应为统一信封 `{code, message, data, requestId}`（见 `docs/api-convention.md`）；跨用户访问统一 404。

| 接口 | 说明 |
|---|---|
| `GET /applications/{applicationId}/versions/{versionId}/export?format=docx\|pdf` | 下载该材料版本（附件 `jobpilot-{kind}-v{n}.{ext}`）。DOCX 用 POI、PDF 用 PDFBox + 内嵌 Noto Sans SC；线性纯文本，原文不改写；非法格式 400 |
| `POST /jobs/jd-from-url`，body `{"url":"https://…"}` | 抓取公开网页并提取正文，返回 `{text, sourceUrl, truncated}`；**只提取不创建职位**（核对后仍走 `POST /jobs`）。仅 http/https；拒绝内网/本机地址（SSRF，重定向逐跳重校验）；页面 ≤2MB、文本上限 200000 字符（超出截断）；不执行 JS |
| `GET /applications/{applicationId}/interview-prep` | 面试准备（只读、不落库）：基于该职位**最新匹配报告** + 已确认事实，返回 `questions[]`（`fact_based` 事实支撑题附事实原文与 STAR 提示 / `gap` 差距题）、计数与说明；无匹配报告时 404 |
| `GET /follow-ups` | 跟进提醒 + 结果复盘（只读）：`reminders[]`（`action_required` 待处理优先；非终态且 ≥7 天未更新为 `stale`）、`byStatus` 计数与汇总；不主动外发通知 |
| `GET /job-source/remoteok/search?keywords=java,spring&limit=20` | 从 RemoteOK 公开职位接口搜索候选（**关键词粗排，不是正式匹配分**）：`keywords` 必填（≤3 个、逗号/空格分隔、单个 ≤32 字符）、`limit` 1–50；返回 `candidates[]`（`candidateId`/`title`/`company`/`location`/`salaryText`/`tags`/`excerpt`/`matchedKeywords`/`roughScore`）与 `notice` 声明。服务端只请求硬编码 `remoteok.com`，超时 10s、响应 ≤3MB、内存缓存 5 分钟；外部失败返回 503 不伪造结果；标签检索为空时回退全量列表本地筛选 |
| `POST /job-source/remoteok/import`，body `{"candidateId":"remoteok:123"}` | 把候选导入为当前用户职位（201 返回职位详情，含 provenance）；**复用既有 `JobService` 校验/去重/字段来源**（重复 409 40904）；JD 全文由服务端缓存/回查得到，不信任客户端正文；不自动创建申请/匹配、不自动投递 |

另：`POST /applications/{applicationId}/generate` 新增可选字段 `jdTailored: true`（需 `kind=resume` + `matchId`）→ 生成「按 JD 优化」简历草稿（`generator: generation:jd-tailored-v1`）：重排 + 命中标注 + 匹配摘要，事实原文逐字保留。

## 架构

```text
浏览器
  │  http://localhost
  ▼
Nginx :80 ── 静态资源 ──► web/dist（Vue 3 SPA）
  │
  └── /api/ ──► Spring Boot :8080 ──► MySQL :3306（Flyway 管理迁移）
                        │
                        └── 内部 HMAC ──► FastAPI :8000（AI 能力）
```

- 前端只通过 REST 访问 Spring Boot；FastAPI 不直接暴露给浏览器。
- Spring Boot 负责鉴权、多租户隔离、事务、审批状态机；FastAPI 只做 AI 推理。
- 内部调用使用 HMAC-SHA256 签名 + 时间窗 + nonce，失败一律拒绝。

## 技术栈

| 层 | 技术 |
|---|---|
| 前端 | Vue 3.5 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios |
| 业务后端 | Spring Boot 4.1.3 + Java 17 + Spring Security（仅 core/crypto）+ JDBC + MySQL 8.4 + Flyway |
| AI 服务 | Python 3.12 + FastAPI + Pydantic |
| 基础设施 | Docker Compose + Nginx |

> Spring Boot 版本例外见 `docs/adr/ADR-001-spring-boot-version.md`；MySQL 最低要求 8.0.16（CHECK 约束生效），Compose 固定 8.4.13。

## 目录

```text
jobpilot/
├── server/              # Spring Boot 业务后端（Maven）
├── ai/                  # FastAPI AI 服务
├── web/                 # Vue 3 前端（Vite）
├── nginx/               # 反向代理配置
├── scripts/             # dev-env.ps1 / verify.py
├── docs/                # 架构、ADR、API 约定、变更报告
├── docker-compose.yml   # 本地一键启动
└── docker-compose.test.yml  # 独立测试库（不与开发库共用）
```

## 快速开始（Docker Compose）

### 前置条件

- JDK 17（确保 `JAVA_HOME` 指向 17：`$env:JAVA_HOME`，并用 `.\mvnw.cmd -v` 复核；PATH 上的 `java` 可能仍是旧版本）
- Node.js >= 22.12（`node -v`）
- Docker Desktop（含 Compose v2）
- 80 端口可用（被占用时改 `.env` 的 `NGINX_HTTP_PORT`）

### 1. 准备环境变量

```powershell
Copy-Item .env.example .env
```

生成随机密钥（执行一次，得到 3 个值）：

```powershell
1..3 | ForEach-Object {
  $b = [byte[]]::new(32)
  [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  [Convert]::ToBase64String($b)
}
```

打开 `.env`，至少替换以下 6 处 `__CHANGE_ME__`：

| 变量 | 填什么 |
|---|---|
| `MYSQL_PASSWORD` / `MYSQL_ROOT_PASSWORD` | 各填一个随机字符串（不必与上面 3 个相同） |
| `APP_AUTH_JWT_KEYS_K1` | 第 1 个随机值 |
| `APP_AUTH_ROTATION_KEYS` | `k1:<第 2 个随机值>` |
| `APP_AI_INTERNAL_SECRET` / `AI_INTERNAL_HMAC_SECRET` | **同一个**第 3 个随机值 |

`APP_AUTH_*` 四项缺失时 Compose 会直接拒绝启动（fail-closed），这是有意设计。本地用 http，保持 `APP_AUTH_COOKIE_SECURE=false`；生产 https 必须改为 `true`。

`.env` 里不需要填 `APP_MATCH_AI_*`：`docker-compose.yml` 默认给 server 注入 `APP_MATCH_AI_BASE_URL=http://ai:8000`，`APP_MATCH_AI_INTERNAL_SECRET` 默认继承 `APP_AI_INTERNAL_SECRET`。这两项缺失时「职位匹配」会以 503「未启用提取能力」失败——不是 AI 服务挂了。

### 2. 构建前端与后端产物

镜像只复制已构建好的文件，这一步不能省：

```powershell
cd web
npm ci
npm run build
cd ..

cd server
.\mvnw.cmd -B clean package -DskipTests
cd ..
```

### 3. 启动

```powershell
docker compose up -d --build
docker compose ps
```

首次启动会拉取镜像并等待 MySQL 健康检查，通常需要几分钟。

停止服务：

```powershell
docker compose down        # 停止并删除容器，保留数据库卷
docker compose down -v     # 连同数据库数据一起删除（谨慎）
```

### 4. 验证

```powershell
Invoke-RestMethod http://localhost/api/v1/health   # 进程存活
Invoke-RestMethod http://localhost/api/v1/ready    # 数据库 + AI 均就绪
```

浏览器打开 <http://localhost>，注册账号即可开始使用。

### 端口

| 服务 | 宿主机 | 说明 |
|---|---|---|
| Nginx | 80 | 唯一入口，前端 + `/api/` 代理 |
| Spring Boot | 8081 | 仅本机直连，日常走 Nginx |
| FastAPI | 8000 | 仅本机直连，内部调用走容器网络 |
| MySQL | 3307 | 仅绑定 127.0.0.1，避开本机 3306 |

## 本地开发

- **前端**：`cd web && npm run dev`（5173）。当前 Vite 未配置 `/api` 代理，`npm run dev` 只适合调样式；接口联调请走 Compose + Nginx，或自行配置代理。
- **后端**：推荐直接在 IDE 运行 `JobPilotApplication`，注入 `.env` 里的 `DB_*`、`APP_AUTH_*`、`APP_AI_*` 环境变量；数据库可用 `docker compose up -d mysql` 单独拉起。
- **JDK 切换**：项目根目录执行 `. .\scripts\dev-env.ps1`，仅当前 PowerShell 会话生效。

## 测试与 CI

一键验证（后端全量 + AI + 前端构建）：

```powershell
python scripts/verify.py
python scripts/verify.py --skip-backend   # 没有测试库时
```

> `verify.py` 调用 PATH 中的 `mvn`（不是 `mvnw`），需本机已安装 Maven 3.9+。

后端全量测试需要独立测试库。凭据文件放在 `%LOCALAPPDATA%\JobPilot\secrets\.env.test`，至少包含：

```ini
TEST_MYSQL_ROOT_PASSWORD=换成随机值
TEST_MYSQL_USER=jobpilot
TEST_MYSQL_PASSWORD=换成随机值
TEST_MYSQL_DATABASE=jobpilot_test
TEST_MYSQL_PORT=3308
```

首次启动测试库（Compose 直接读取该凭据文件；端口 3308，与开发库 3307 隔离）：

```powershell
docker compose -f docker-compose.test.yml --env-file "$env:LOCALAPPDATA\JobPilot\secrets\.env.test" up -d
```

`verify.py` 从同一文件读取凭据，必要时自动 `docker start` 已存在的测试库容器，且不会打印密钥。

分开跑（均在仓库根目录）：

```powershell
cd server; .\mvnw.cmd test; cd ..
cd ai; python -m unittest discover -s tests; cd ..
cd web; npm run build; cd ..

# 前端静态回归（纯 Node，无需浏览器；等价于分别跑下面 4 个脚本）
cd web; npm test; cd ..

# 前端组件级单测（P2-5，Vitest + jsdom + 真实 Element Plus；无需浏览器/后端）
cd web; npm run test:unit; cd ..

# 需要本机 Chrome 与 playwright-cli（不进 CI 的本地脚手架）
cd web
node scripts/q4-browser-behavior.test.mjs
node scripts/q4-unload-race.test.mjs
node scripts/e20n-e2e.mjs     # 另需真实后端 + MySQL
cd ..
```

前端 E2E（P2-1，Playwright + 系统已装 Chrome，不下载浏览器；用例对真实后端只读）：

```powershell
cd web
# 账号二选一：环境变量，或复制 .env.e2e.example 为 .env.e2e.local（已 gitignore）后填写
$env:E2E_EMAIL="user@example.com"; $env:E2E_PASSWORD="********"
npm run test:e2e                        # 构建 dist → 起同源静态服务(15250) → 跑 e2e/*.spec.ts
$env:E2E_NO_BUILD="1"; npm run test:e2e # 复用已有 dist，跳过构建
```

- 前置：后端与 MySQL 已启动（`docker compose up -d`，等待 healthy），`GET http://127.0.0.1:8081/api/v1/ready` 返回 200。`E2E_API_TARGET` 可改后端地址，`E2E_PORT` 可改静态服务端口。导出文件内容语义断言还需 `ai/.venv` 的 Python（pypdf 是 `ai/requirements.txt` 正式依赖），或用 `E2E_PYTHON` 指向装了 pypdf 的解释器。
- BYOK 前置：`APP_AI_CREDENTIAL_ENABLED=true` + `APP_AI_CREDENTIAL_ALLOW_HTTP=true`（本地开发开关）且 AI 容器可解析 `host.docker.internal`（Docker Desktop 默认支持）；BYOK 套件自带 mock LLM（`web/e2e/mock-llm.py`，绑定 0.0.0.0，AI 容器经 `host.docker.internal` 访问），用 `E2E_MOCK_PORT` 可改端口（默认 18081）。套件自行保存/删除测试账号的 mock 凭据，结束后账号回到未配置基线。
- 覆盖（13 条）：未登录跳转登录并保留 redirect、UI 登录/退出、凭据不落 localStorage 且 refresh cookie 不可被 JS 读取、申请详情导出 DOCX/PDF（校验真实文件头）、**导出文件内容语义断言**（DOCX 逐段提取后与页面当前版本正文逐字一致；PDF 用 pypdf 提取并断言职位名/公司名/匹配摘要等锚点）、面试准备弹窗（事实支撑/差距题）、投递记录跟进复盘卡片、职位页链接导入 JD 并拦截内网地址（SSRF）、**公开网页链接抓取成功**（真实抓取 example.com → 正文填入 JD + 来源链接自动填充，只提取不保存）、**BYOK 端到端**（设置页保存个人 Key → 测试连接成功且不回显密钥 → 材料核验走用户 Key，语义审查模式为 `LLM` 且结论 `CLEAN`）。
- E2E 依赖运行中的后端与测试账号，**未纳入 CI**（CI 4 个 job 不变）；失败截图与 trace 落在 `web/test-results/`（已 gitignore）。

前端组件级单测（P2-5，Vitest + @vue/test-utils + jsdom + 真实 Element Plus，无需浏览器与后端）：

```powershell
cd web; npm run test:unit
```

- 测试位于 `src/views/__tests__/` 与 `src/components/__tests__/`（共 8 文件 84 项）：`LoginView.spec.ts`（7 项：必填/邮箱格式/缺密码校验、401/503 文案分类、redirect 跳转、提交中禁用态、去注册）；`JobsView.source.spec.ts`（6 项：RemoteOK 面板渲染与空关键词禁用、搜索并渲染候选/粗排分/命中词/声明、空结果、搜索失败降级、导入成功并刷新列表、重复导入 409）；`JobsView.import.spec.ts`（15 项：文件导入成功/超长截断/ApiError 与非 ApiError 失败、链接空值禁用/成功 trim 与来源链接/不覆盖已有来源/truncated 警告/失败文案、插件 `#import=` 预填与无效 JSON 降级、hashchange 触发预填、导入后核对保存、清空重置）；`ApplicationsView.spec.ts`（10 项：未登录跳转、申请列表/材料版本/审批/投递记录与跟进复盘渲染、跟进与材料维度加载失败降级、职位名回退、空态与列表失败、`?createJobId=` 幂等跳转与失败、`/materials` 标题、刷新重拉）；`ApplicationDetailView.spec.ts`（13 项：未登录/非法 id/404、加载成功与当前版本指针/审批/引用/时间线、指针失败降级、无匹配禁用 JD 优化、生成草稿与版本上限、按 JD 优化、保存编辑（空白/成功/上限保留输入）、导出成功与失败、面试准备成功与 404、手动报告进展（撤回二次确认/取消/失败）、版本审查抽屉（对比/追溯/证据定位成功与失败））；`ApprovalPanel.spec.ts`（11 项：当前版本指针判定与不回退最大 versionNo、有效批准禁用/被取代提示/可授权列、空态、批准成功与失败映射（无乐观更新、emit changed、防重复点击）、内存模式未持久化警告、撤销成功与失败、加载失败不伪装空态、刷新失败保留列表、审计弹窗成功/空态/失败、无「消费审批」入口）；`SettingsView.spec.ts`（14 项：运行配置展示、未配置/已配置/无效密钥状态、功能未启用 50101/50103 与加载失败、本地校验（地址/模型/首次必填 Key）、保存成功（trim、密钥不回显、清空输入）/已配置留空沿用/失败提示、连接测试 ok=true/ok=false/异常、删除二次确认取消/成功回到未配置/失败、服务商预设填充 Base URL）；`VerificationPanel.spec.ts`（8 项：passed 无问题 + STRUCTURAL_ONLY 模式、needs_review 的提示/无引用事实行 + LLM UNCERTAIN、failed 阻断性错误 + MUST_FIX 问题表格、加载中态、重新核验刷新、versionId 变化自动重载、失败展示真实错误且不伪装空态/成功后恢复、非 ApiError 兜底文案）。
- 依赖（API 模块/router/auth store）全部替身化、不打网络；已纳入 CI web job 与 `verify.py`。

CI（`.github/workflows/ci.yml`）包含 4 个 job：后端（真实 MySQL 服务容器跑全量测试）、AI（unittest）、前端（typecheck + build + `npm test` 静态回归）、Docker（构建镜像并校验 compose 配置）。

## 可观测性（日志与指标）

**结构化日志（P2-2）**

- **server**：Spring Boot 内置 ECS JSON（每行一个 JSON，`logging.structured.format.console=${APP_LOG_FORMAT:ecs}`）；字段含 `@timestamp`、`log.level`、`service.name`、`message`、`requestId`（MDC）、`http.*`、`event.duration_ms`。`APP_LOG_FORMAT` 可覆盖为 `logstash` / `gelf`。
- **API 访问日志**：`RequestLoggingFilter` 对每个 `/api/**` 请求记录 `http_request`（method / path / status / 耗时 ms），不记录查询串、请求体与凭据；探针与静态资源不记录。
- **nginx**：访问日志为 JSON 行（`time / method / uri / status / bytes_sent / request_time / upstream_status / upstream_time / request_id / referer / user_agent`），并把 `X-Request-Id: $request_id` 传给后端。
- **ai**：uvicorn 与应用日志统一为 JSON 行（`ts / level / logger / service / message`，异常附 `stack`）。
- **排障串联**：响应头 `X-Request-Id` = Nginx 访问日志 `request_id` = server JSON 日志 `requestId`，可对齐同一次请求。

**指标（Actuator + Micrometer/Prometheus）**

| 端点 | 说明 |
|---|---|
| `/actuator/health`（含 `/liveness`、`/readiness`） | 存活/就绪探针（`show-details=never`） |
| `/actuator/info` | 应用信息 |
| `/actuator/metrics` | 指标列表与单项查询 |
| `/actuator/prometheus` | Prometheus 抓取端点：公共标签 `application="jobpilot-server"`；`http_server_requests_seconds` 开启直方图与 SLO 分桶（100ms/500ms/1s/3s）；含 JVM、进程、HikariCP 指标 |

- Nginx 只反代 `/api/`，`/actuator` **不经 Nginx 对外暴露**（落到 SPA 首页）；本机调试/抓取请用 `http://127.0.0.1:8081/actuator/prometheus`。
- 示例查询：`histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket[5m])))`、`sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m]))`。

## 配置与安全

- `.env` 已被 `.gitignore` 忽略，绝不要提交真实密钥；仓库只保留 `.env.example`。
- `APP_AI_INTERNAL_SECRET` 与 `AI_INTERNAL_HMAC_SECRET` 必须完全一致，否则 AI 调用全部 401。
- AI 密钥缺失时，简历解析 / 事实抽取会如实降级为 `not_configured`，不会伪造成功。
- T6 语义审查 `APP_VERIFICATION_SEMANTIC_REVIEWER`：`structural`（默认，规则替代）| `llm`（真实语义审查）。切 `llm` 时必须同时配置 `APP_AI_BASE_URL`、`APP_AI_INTERNAL_SECRET`；语义审查走用户 BYOK 凭据，用户未配且无平台模型时核验结果为 `UNCERTAIN`（不自动放行）。
- 个人模型密钥（BYOK）：`APP_AI_CREDENTIAL_ENABLED` 开关（默认 `false`）；开启后必须配 `APP_AI_CREDENTIAL_KEK_ACTIVE_KID` 与 `APP_AI_CREDENTIAL_KEK_KEYS`（缺失/非法启动失败，fail-closed）。`APP_AI_CREDENTIAL_ALLOW_HTTP`（server）与 `AI_CREDENTIAL_ALLOW_HTTP`（ai）仅本地开发可设 `true`（允许 http 本地 mock/本地模型），生产必须 `false`（仅允许公网 https）。
- 匹配证据源 `APP_MATCH_EVIDENCE_SOURCE`：`resume_text`（默认，纯简历原文）| `claims`（已确认事实层，证据带 `claimId`；仅 `verified` 事实参与）。切到 `claims` 后「按 JD 优化简历」的命中标注才会基于事实证据关联生效。
- PDF 导出内嵌字体 `server/src/main/resources/fonts/NotoSansSC-VF.ttf`（Noto Sans SC，SIL OFL 1.1，约 17.7MB，随 JAR 打包），不依赖容器内系统字体。
- 登录失败限流存储 `APP_AUTH_LOGIN_LIMITER_MODE`：`memory`（默认，单实例内存）| `jdbc`（MySQL `login_attempts` 表 / V25，多实例共享滑动窗口计数；Compose 默认 `jdbc`）。
- 数据库、后端、AI 端口均绑定 `127.0.0.1`，对外只暴露 Nginx。
- 生产 profile（`SPRING_PROFILES_ACTIVE=prod`，`application-prod.yml`）：数据源强制 `sslMode=VERIFY_CA` + `DB_TRUSTSTORE_URL` / `DB_TRUSTSTORE_PASSWORD`；缺失或口令错误启动失败（fail-closed），truststore 生成方式见下节。
- `APP_PERSISTENCE_MODE`：`jdbc` 落库（Compose 默认）；`memory` 仅适合测试，重启丢数据。

## 生产 TLS 验证与压测（P2-3）

**生产数据源 TLS（`SPRING_PROFILES_ACTIVE=prod`）**：`application-prod.yml` 用 `sslMode=VERIFY_CA` + truststore（不含 `allowPublicKeyRetrieval`）。部署时挂载只读信任库并设置：

```powershell
# 由 MySQL 服务端 CA 生成 PKCS12 truststore（口令自行妥善保管，不入库）
docker exec jobpilot-mysql cat /var/lib/mysql/ca.pem > mysql-ca.pem
keytool -importcert -noprompt -alias mysql-ca -file mysql-ca.pem `
  -keystore mysql-truststore.p12 -storetype PKCS12 -storepass <口令>
# 运行时：SPRING_PROFILES_ACTIVE=prod
#        DB_TRUSTSTORE_URL=file:/run/secrets/mysql-truststore.p12
#        DB_TRUSTSTORE_PASSWORD=<口令>
```

本地可重复验证（需 Docker 栈已启动 + JDK `keytool`）：

```powershell
python scripts/verify_prod_tls.py      # JAVA_HOME 指向 JDK17，或 --keytool 指定 keytool
```

脚本动作：导出 MySQL CA → 生成临时 PKCS12 truststore → `docker compose run` 启动 `prod` 临时容器（不占宿主机端口）→ 断言 `/api/v1/ready = READY` → 查询 `performance_schema.status_by_thread` 确认数据库会话走 TLS → 用错误 truststore 口令再启动一次并断言必须失败（fail-closed）。

本机实测（2026-12-19）：正例 READY + profile=prod；应用会话 `jobpilot → TLS_AES_256_GCM_SHA384`（主后端本地非 TLS 连接为空，对照成立）；错误口令 `exit=1`。

**基线压测（标准库脚本，经 Nginx HTTPS → 后端 → MySQL）**：

```powershell
python scripts/loadtest.py --endpoint /api/v1/jobs --requests 300 --concurrency 15 --env-file web/.env.e2e.local
python scripts/loadtest.py --endpoint /api/v1/ready --requests 40 --concurrency 5 --no-auth
```

- Git Bash 下若 `/api/...` 参数被路径转换，前缀 `MSYS_NO_PATHCONV=1`；账号走环境变量或 `--env-file`，密码不走命令行。
- 本机开发环境实测（2026-12-19）：`/api/v1/jobs` 300 请求 / 并发 15 → **657 req/s**，p50 20.3ms / p95 37.9ms / p99 51.1ms，0 失败；`/api/v1/ready` 40 请求 / 并发 5 → **258 req/s**，0 失败；压测流量已计入 `/actuator/prometheus` 的 `http_server_requests_seconds_count`。
- ⚠️ 以上是本地单实例 Docker 基线，不是生产容量/SLA 结论。

## 已知限制

- 不做自动投递、不自动发消息；这是产品边界，不是待补功能。
- 登录失败限流默认 `memory`（单实例内存，重启清零）；Compose 设为 `jdbc`（`login_attempts` 表，V25）实现多实例共享计数——滑动窗口的 `isBlocked` 与 `recordFailure` 为两条独立语句，极端并发在途请求可能略超阈值（不会漏拦持续尝试）；网关层 Nginx `limit_req` 仍建议作为纵深防御。
- AI 服务的 nonce 防重放存储在进程内存，多实例之间不共享。
- 前端已有组件级单测（`npm run test:unit`，Vitest，8 文件 84 项，含 `ApprovalPanel`、`SettingsView`、`VerificationPanel`、`JobsView.import.spec.ts`，已纳入 CI）与 Playwright E2E（`npm run test:e2e`，13 条链路，依赖运行中的后端与测试账号，未纳入 CI）；生成/审批/导出等写链路前端侧已由组件单测覆盖（mock API），真实前后端联调仍以手工 + 只读 E2E 为主。
- 生产数据库 TLS 已在本地 Docker 环境验证（`scripts/verify_prod_tls.py`），Nginx HTTPS 仍为自签证书；真实域名证书、备份恢复演练与生产容量压测仍未做（`scripts/loadtest.py` 仅本机单实例基线）。
- JD 链接导入只抓取服务端直连可访问的公开网页（不执行 JS，脚本渲染页可能无文本）；受 SSRF 防护限制不能访问内网/本机地址。
- 面试准备与跟进提醒均为确定性规则派生（不调用大模型、不主动外发通知）；面试准备需该职位已有匹配报告。
- 导出 PDF/DOCX 仅为 ATS 友好线性排版（非版式设计工具）；PDF 内嵌字体子集，中文可选中、可提取。
- 公开职位源目前仅接 RemoteOK（公开免密钥 API，可能限流/改字段/内容轮换）：标签集有限（如 `spring` 无标签，回退全量最新列表本地筛选，较慢约 10–15s）；列表只覆盖该源当前公开职位；上游描述中的字符编码问题原样保留；搜索缓存与外部调用为单实例内存，不跨实例共享。
- 可观测性为单实例进程内指标 + stdout JSON 日志：未内置集中采集/持久化/告警/链路追踪（需外部 Prometheus + 日志采集器）；AI 日志为独立 JSON 行（未携带后端 requestId）；`/actuator` 在本机 `127.0.0.1:8081` 无鉴权（仅 Docker 回环映射，生产需只在内网暴露或加访问控制）。

## 文档

- `docs/api-convention.md`：API 响应结构、错误码、分页与命名约定
- `docs/adr/`：关键决策（Spring Boot 版本、会话模型、MySQL 版本）
- `docs/phase-d/`：系统架构、数据库设计、DDL 规范、MVP 路线图
- `docs/reports/`：每次改动的实现报告、验证证据与遗留问题

改代码前建议先看对应的 ADR 和最近一份报告；本项目要求改动附带可复核的验证证据。

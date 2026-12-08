# JobPilot AI

AI 求职工作台：把简历变成可核验的事实库，再基于事实做职位匹配、材料生成、人工复核和投递跟踪。

**核心原则：AI 只生成草稿，人做最终决定。** 系统不自动投递、不自动给 HR 发消息；所有对外内容必须经过「草稿 → 复核 → 批准」才能使用。

当前状态：MVP 功能已实现（E.0–E.23），本地可完整启动；尚未做生产级加固和真实用户验证。

## 功能范围

- **简历管理**：PDF / DOCX / TXT 上传、文本提取、版本保留
- **事实库（Claims）**：从简历抽取候选事实，逐条人工确认，每条都带原文定位和证据
- **职位管理**：JD 粘贴或文件上传，字段标准化，保留原始文本
- **职位匹配**：规则提取要求 + 确定性加权（当前 `rules-mvp`，非大模型打分），输出匹配理由、覆盖率与差距
- **求职材料**：定制简历、招呼语、HR 回复建议，生成内容强制引用已确认事实
- **核验（Verifier）**：程序规则 + 可选 LLM 语义审查，三态输出，不伪造通过
- **人工复核与审批**：内容变更后旧审批自动失效，审批单次消费
- **投递跟踪**：用户自行投递后回填状态，记录操作审计
- **异步任务**：`ai_tasks` 表 + 租约 + fencing token，失败重试与过期回收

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

# 需要本机 Chrome 与 playwright-cli（不进 CI 的本地脚手架）
cd web
node scripts/q4-browser-behavior.test.mjs
node scripts/q4-unload-race.test.mjs
node scripts/e20n-e2e.mjs     # 另需真实后端 + MySQL
cd ..
```

CI（`.github/workflows/ci.yml`）包含 4 个 job：后端（真实 MySQL 服务容器跑全量测试）、AI（unittest）、前端（typecheck + build + `npm test` 静态回归）、Docker（构建镜像并校验 compose 配置）。

## 配置与安全

- `.env` 已被 `.gitignore` 忽略，绝不要提交真实密钥；仓库只保留 `.env.example`。
- `APP_AI_INTERNAL_SECRET` 与 `AI_INTERNAL_HMAC_SECRET` 必须完全一致，否则 AI 调用全部 401。
- AI 密钥缺失时，简历解析 / 事实抽取会如实降级为 `not_configured`，不会伪造成功。
- T6 语义审查默认 `structural`；切到 `llm` 时必须同时配置 `APP_AI_BASE_URL`、`APP_AI_INTERNAL_SECRET`、`AI_SEMANTIC_*`，否则启动失败。
- 数据库、后端、AI 端口均绑定 `127.0.0.1`，对外只暴露 Nginx。
- `APP_PERSISTENCE_MODE`：`jdbc` 落库（Compose 默认）；`memory` 仅适合测试，重启丢数据。

## 已知限制

- 不做自动投递、不自动发消息；这是产品边界，不是待补功能。
- 登录失败限流是单实例内存计数，多实例部署需在网关层追加限流。
- AI 服务的 nonce 防重放存储在进程内存，多实例之间不共享。
- 前端没有组件级单元测试，现有回归以静态断言 + 构建 + 少量真实浏览器脚本为主。
- 尚未验证生产环境（TLS、域名、备份恢复、压测）。

## 文档

- `docs/api-convention.md`：API 响应结构、错误码、分页与命名约定
- `docs/adr/`：关键决策（Spring Boot 版本、会话模型、MySQL 版本）
- `docs/phase-d/`：系统架构、数据库设计、DDL 规范、MVP 路线图
- `docs/reports/`：每次改动的实现报告、验证证据与遗留问题

改代码前建议先看对应的 ADR 和最近一份报告；本项目要求改动附带可复核的验证证据。

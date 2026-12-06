# E.19-A 环境就绪核验报告

- 执行时间：2026-12-03 17:40–18:05（CST）
- 核验方式：**只读查询**
- 已执行的命令（全部只读）：`Get-CimInstance`、`Get-Process`、`Get-NetTCPConnection`、`java -version`、`mvnw -v`、`node -v`、`npm -v`、`python --version`、`docker --version`、`docker compose version`、`docker info --format`、`docker ps -a`、`docker volume ls`、`docker inspect`（格式化读取）、`docker logs`、`docker compose config --services`
- **未执行**：`docker compose up/down/start/stop/restart`、`docker run`、`docker build`、任何数据库客户端、任何 SQL、任何服务启停

> 说明：`docker info`/`ps`/`inspect`/`logs` 仅为状态读取，不改变容器生命周期。`docker compose config --services` 仅做静态解析并只输出服务名，未渲染环境变量值。

---

## 1. 工具链（实测版本）

| 组件 | 实测 | 期望（项目约束） | 结论 |
|---|---|---|---|
| 操作系统 | Windows 11 家庭版 10.0.26200（Build 26200），AMD64 | — | PASS |
| PowerShell | 5.1.26100.9818（Desktop） | `scripts/dev-env.ps1` 要求 ≥ 5.1 | PASS |
| `java`（PATH 默认） | **Oracle JDK 11.0.28**（`C:\Program Files\Common Files\Oracle\Java\javapath\java.exe`） | JDK 17 | **不一致（风险 E-1）** |
| `JAVA_HOME` | `E:\jdk-17` → **Temurin 17.0.21.1** | JDK 17 | PASS |
| Maven Wrapper | Apache Maven **3.9.12**，实际使用 Java 17（`E:\jdk-17`），platform encoding **GBK** | JDK 17 | PASS（编码为 GBK，`argLine`/`ENTRYPOINT` 已显式 UTF-8） |
| Node.js | **v22.22.2** | 前端构建（Vite 5 / TS） | PASS |
| npm | **10.9.7** | — | PASS |
| Python（本机） | **3.14.6**（`D:\ai\python.exe`） | AI 镜像 `python:3.12-slim` | **不一致（风险 E-2）**：本机版本高于镜像基线 |
| Docker CLI | **29.8.0**（`C:\Users\22530\AppData\Local\Programs\DockerDesktop\resources\bin\docker.exe`） | ≥ 24 | PASS |
| Docker Compose | **v5.5.1** | Compose V2 语法 | PASS |
| Docker 守护进程 | 可达：`ServerVersion=29.8.0`、`OS=linux`（WSL2 后端）、12 CPU、约 8.17 GB 内存 | — | PASS（**当前已在运行**） |

### 工具链结论
- 唯一硬性不一致：**PATH 上的 `java` 是 11，不是 17**。任何"直接 `java -jar`"或未设置 `JAVA_HOME` 的 Maven 调用都会失败或用错版本。
- 缓解方式（**本阶段未执行**，仅记录）：在 PowerShell 中 `. .\scripts\dev-env.ps1` 点源，或显式使用 `E:\jdk-17\bin\java.exe`；`mvnw` 已正确绑定 `JAVA_HOME`（实测 `mvnw -v` 显示 Java 17）。

---

## 2. Docker 现状（关键差异：环境并非"未启动"）

### 2.1 Docker Desktop
- 进程存在：`Docker Desktop`（5 个进程）、`com.docker.backend`（2 个）、`com.docker.build`（1 个）
- 守护进程信息：`ServerVersion=29.8.0`、`OSType=linux`、`NCPU=12`、`MemTotal=8173268992`
- 未发现名为 `docker` 的 Windows 服务（Docker Desktop 采用用户态后端 + WSL2，属正常现象）

### 2.2 已存在容器（10 个，全部 Up）

| 容器 | 镜像 | 状态 | 端口映射 |
|---|---|---|---|
| `jobpilot-mysql` | `mysql:8.4.13` | Up（healthy） | `0.0.0.0:3307→3306` |
| `jobpilot-server` | `jobpilot-server`（本地构建） | Up（healthy） | `0.0.0.0:8081→8080` |
| `jobpilot-ai` | `jobpilot-ai`（本地构建） | Up（healthy） | `0.0.0.0:8000→8000` |
| `jobpilot-nginx` | `nginx:stable-alpine` | Up（healthy） | `0.0.0.0:80→80` |
| `nlp_verify_4_7_9_20261021-client-1` | 本地构建 | Up | `0.0.0.0:18080→80` |
| `nlp_verify_4_7_9_20261021-server-1` | 本地构建 | Up | 仅容器内 3000 |
| `nlp_verify_4_7_9_20261021-db-1` | `mysql:8.0` | Up（healthy） | 仅容器内 3306/33060 |
| `nlp_verify_4_7_20261021-client-1` | 本地构建 | Up | `0.0.0.0:8080→80` |
| `nlp_verify_4_7_20261021-server-1` | 本地构建 | Up | 仅容器内 3000 |
| `nlp_verify_4_7_20261021-db-1` | `mysql:8.0` | Up（healthy） | 仅容器内 3306/33060 |
| `agent-backend` / `agent-frontend` / `agent-redis` | — | Exited (0)（7 周前） | — |

- **全部 10 个 Up 容器的 `StartedAt` 高度一致**：`jobpilot-server` 为 `2026-12-03T09:38:52Z`（= 17:38:52 CST），与用户下达本阶段任务的时刻几乎重合；`RunningFor` 均显示 "3 minutes"
- **本阶段未启动任何容器**：本阶段首条命令为只读 `git`（17:33 前后），且 `jobpilot-server` 的 `StartedAt` 早于本阶段任何 `docker` 命令
- 推断（不作为结论）：`restart: unless-stopped` 策略 + Docker Desktop 本次启动，导致既有容器被自动拉起；`nlp_verify` 两套项目同名容器存在**重名冲突**（`nlp_verify_4_7_9_20261021-client-1` 出现两次，属异常遗留）

### 2.3 镜像新鲜度（**阻断性观察 R-2**）

| 镜像 | `Created` | 含义 |
|---|---|---|
| `jobpilot-server` | `2026-11-24T13:21:10Z` | 8 天前构建，jar 早于 E.7-E～E.18 全部改动 |
| `jobpilot-ai` | `2026-11-24T06:31:59Z` | 同上 |

证据链：`docker logs jobpilot-server` 本次启动段**无任何 Flyway 输出**，仅见 `HikariDataSource jobpilot-pool - Starting...` 与 `DatabaseVersionGuard: Database guard passed: MySQL version=8.4.13, pool session time_zone=+00:00`——而工作区 `pom.xml` 已含 `spring-boot-starter-flyway`（注释明确写"引入后应用启动会自动执行 db/migration"）。两者矛盾的最简解释是**运行中的 jar 不含当前 Flyway 依赖**。

**结论：当前 healthy 的 `jobpilot-server` 不能作为任何 E.19-B 验证对象；必须重新构建镜像后才有意义。**

### 2.4 数据卷

| 卷名 | 归属 |
|---|---|
| `jobpilot-mysql-data` | JobPilot MySQL（**业务库与测试库共用此卷**） |
| `nlp_verify_4_7_9_20261021_mysql-data`、`nlp_verify_4_7_20261021_mysql-data` | 其他项目 |
| `2_redis_data`、`src_server-data` | 其他项目 |

---

## 3. 端口占用与进程（实测）

| 端口 | 状态 | 占用进程 | 归属 | 影响 |
|---|---|---|---|---|
| **3306** | LISTEN | `mysqld` PID 7752；Windows 服务 **`MySQL80`**（Running / Auto，`C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe`） | **本机已有 MySQL 8.0** | 与 ADR-003 要求的 8.4.13 不符；**严禁任何验证触碰** |
| **3307** | LISTEN | `com.docker.backend` / `wslrelay` | `jobpilot-mysql`（8.4.13） | 测试与宿主侧连接的**唯一正确目标** |
| **8080** | LISTEN | `com.docker.backend` | `nlp_verify_4_7_20261021-client-1` | **已占用**，JobPilot server 无法使用 8080 |
| **8081** | LISTEN | `com.docker.backend` | `jobpilot-server` | 实际映射端口 |
| **8000** | LISTEN | `com.docker.backend` | `jobpilot-ai` | 正常 |
| **80** | LISTEN | `com.docker.backend` | `jobpilot-nginx` | 正常 |

**结论**：`3306` 与 `8080` 均被他方占用，这正是"误连本机 MySQL"与"端口冲突"两类风险的物理来源。

---

## 4. Compose 配置核验（10 项重点）

文件：`docker-compose.yml`（`name: jobpilot`，4 服务）。静态解析 `docker compose config --services` → `mysql / server / nginx / ai`，**exit=0（PASS）**。

| # | 核验点 | 实测 | 判定 |
|---|---|---|---|
| 1 | 服务/网络/卷/端口映射 | 4 服务；`jobpilot-net`（bridge，固定名）；卷 `jobpilot-mysql-data`；映射 3307→3306 / 8081→8080（当前环境）/ 8000→8000 / 80→80 | PASS |
| 2 | MySQL 镜像与字符集/时区 | `mysql:8.4.13`；`--default-time-zone=+00:00`；`--character-set-server=utf8mb4`；`TZ=UTC` | PASS（与 ADR-003 一致） |
| 3 | 数据卷与持久化 | 命名卷 `jobpilot-mysql-data`，未使用 bind mount | PASS（**但测试库与业务库共享该卷，见 §5.3**） |
| 4 | Server→MySQL 地址 | `DB_HOST: mysql`、`DB_PORT: "3306"`（容器网络服务名，非 `localhost:3307`） | PASS |
| 5 | Server→AI 内部地址 | **compose 未向 server 注入 `APP_AI_BASE_URL` / `app.ai.internal-secret`**；`application.yml` 亦无 `app.ai.*` 配置 | **缺口（R-6）**：AI 生成器相关能力在容器内默认不可用（是否启用取决于 `app.generation.generator` 默认值，未在 compose 显式指定） |
| 6 | Nginx 反向代理 | `/api/` → `http://server:8080`（`proxy_pass` 不含 URI，路径不剥离）；`/` → `try_files … /index.html`；`/healthz` 返回 200 | PASS |
| 7 | 健康检查 | mysql：`mysqladmin ping`（10s/5s/10 次/30s 启动期）；server：`bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080'`；ai：Python socket；nginx：`wget /healthz` | PASS |
| 8 | 环境变量缺失/冲突 | **`.env` 与 `.env.example` 键集不一致**（见 §5.1）；`.env` 缺 `SERVER_PORT`，而运行中的 server 映射到 8081 → **启动参数来自会话环境变量，不可从仓库复现** | **FAIL（配置可复现性）** |
| 9 | 明文密码/密钥暴露风险 | 密码仅在 `.env`（已被 `.gitignore` 第 7 行忽略）；compose 通过变量引用，无硬编码；镜像/仓库内未发现硬编码凭据 | PASS（附风险 R-4） |
| 10 | 误连本机已有 MySQL 的可能 | 容器内 `DB_HOST=mysql` 走容器 DNS，不会解析到宿主 `127.0.0.1:3306`；宿主侧 `.env` 的 `DB_HOST=127.0.0.1 / DB_PORT=3307` 也指向 Docker | PASS（条件：不得手工改成 3306） |

附带发现：`docker-compose.yml` 第 8–9 行注释称"server / ai 的 Dockerfile 尚未创建"，但 `server/Dockerfile`、`ai/Dockerfile` 均存在 → **注释陈旧（文档缺陷）**。

---

## 5. 环境变量与配置一致性

### 5.1 `.env` 与 `.env.example`（只记录键名/是否为空，**不记录任何值**）

| 键 | `.env` | `.env.example` | 说明 |
|---|---|---|---|
| `MYSQL_PORT` | 存在（值=3307，非敏感） | 存在（3307） | 一致 |
| `MYSQL_DATABASE` | 存在（`jobpilot`） | 存在（`jobpilot`） | 一致 |
| `MYSQL_USER` | 存在（`jobpilot`） | 存在（`jobpilot`） | 一致 |
| `MYSQL_PASSWORD` | 存在（非空） | 存在 | 一致（值未记录） |
| `MYSQL_ROOT_PASSWORD` | 存在（非空） | 存在 | **与 `MYSQL_PASSWORD` 同值（两键 SHA-256 前 8 位相同）→ 风险 R-4** |
| `SERVER_PORT` | **缺失** | 存在（8081） | **不一致** |
| `AI_PORT` | **缺失** | 存在（8000） | **不一致** |
| `NGINX_HTTP_PORT` | **缺失** | 存在（80） | **不一致** |
| `DB_HOST` | 存在（`127.0.0.1`） | **缺失** | 仅宿主侧运行 server 时需要 |
| `DB_PORT` | 存在（`3307`） | 缺失 | 同上 |
| `DB_NAME` | 存在（`jobpilot`） | 缺失 | 同上 |
| `DB_USER` | 存在（`jobpilot`） | 缺失 | 同上 |
| `DB_PASSWORD` | 存在（非空） | 缺失 | 同上 |

- `.env` 存在且被 `.gitignore` 忽略（第 7 行 `.env`、第 8 行 `.env.*`、第 9 行 `!.env.example`）→ **不会误入库**（PASS）
- `.env` 未包含 `SERVER_PORT` 却出现 8081 映射 → 说明该 stack 的启动命令注入了额外环境变量，**不可由仓库配置复现**
- 结论：`DB_*` 五项属"宿主侧运行用"、`MYSQL_*` 五项属"compose 用"，两套并存但 `.env.example` 未说明 `DB_*`，构成**文档性缺口**

### 5.2 服务端配置（`server/src/main/resources/application.yml`）

| 项 | 实测 | 影响 |
|---|---|---|
| `spring.datasource.url` | `jdbc:mysql://${DB_HOST:mysql}:${DB_PORT:3306}/${DB_NAME:jobpilot}?...connectionTimeZone=SERVER&allowPublicKeyRetrieval=true&useSSL=false` | 默认指向容器服务名 |
| `username` / `password` | `${DB_USER}` / `${DB_PASSWORD}`，**无默认值** | 缺失即启动失败（符合设计，PASS） |
| Hikari | `maximum-pool-size: 10`、`minimum-idle: 2`、`connection-timeout: 10000` | 并发测试需考虑连接上限 |
| `app.persistence.mode` | **`memory`** | 材料版本/引用/审批/审批审计/申请进展审计走内存实现（R-8） |
| `server.port` | `8080` | 容器内固定 8080，宿主映射受 `SERVER_PORT` 控制 |
| actuator | 仅暴露 `health,info`；`show-details: never` | 可用于健康探测，不泄露细节（PASS） |

### 5.3 启动即执行 SQL / 自动迁移（任务书 §九-8 的正面回答）

| 机制 | 是否存在 | 证据 | 可控性 |
|---|---|---|---|
| **Flyway 启动自动迁移** | **是（当前代码）** | `pom.xml` 含 `spring-boot-starter-flyway` + `flyway-mysql`，注释原文："引入后应用启动会自动执行 db/migration（本阶段禁止启动应用，联调时必须先备份再启动）"；全仓库**无** `spring.flyway.enabled=false` | 可用运行时参数 `SPRING_FLYWAY_ENABLED=false` 关闭（**不改文件**），需 E.19-B 授权 |
| **`DatabaseVersionGuard` 启动校验** | **是** | `ApplicationRunner`，执行 `SELECT VERSION()`、`SELECT @@session.time_zone`；MySQL < 8.4.13 或会话时区 ≠ `+00:00` 即抛异常终止启动 | 只读 SQL，无写入；属保护性设计 |
| 启动自动写入业务数据 | **未发现** | 主代码无 `CommandLineRunner`/`ApplicationRunner` 写业务表；仅上述只读守卫 | PASS |
| 测试库自动建库 | **未发现** | 测试代码无 `CREATE DATABASE`；库名 `jobpilot_test` 为编译期常量 | PASS |

**回答 §九-8：存在"启动即自动迁移"风险，且当前无法从配置层确认已关闭——E.19-B 必须先显式声明是否允许迁移，再启动。**

### 5.4 Dockerfile

| 文件 | 关键事实 | 影响 |
|---|---|---|
| `server/Dockerfile` | 单阶段，**复制宿主机预构建 jar** `target/jobpilot-server-0.0.1-SNAPSHOT.jar`；`eclipse-temurin:17-jre`；非 root（10001）；`TZ=UTC`；`ENTRYPOINT java -jar` | **`server/target/*.jar` 当前不存在** → 直接 `docker compose build server` 会失败，必须先 `mvnw package`（E.19-B 授权项） |
| `ai/Dockerfile` | `python:3.12-slim`；按 `requirements.lock` 安装；非 root；`uvicorn --host 0.0.0.0 --port 8000` | 与本机 Python 3.14 不一致（R-3） |

### 5.5 AI 服务配置

- `ai/app/core/config.py`：`env_prefix="JOBPILOT_AI_"`；`internal_hmac_enabled` 默认 **False**；`internal_hmac_secret` 默认 None；**无任何数据库配置键**
- compose 虽向 `ai` 注入 `DB_HOST/DB_PORT/DB_NAME`，但 AI 代码不消费 → **AI 不连库**（降风险）；`ai` 的 `depends_on: mysql healthy` 属**不必要耦合**（若 MySQL 未起，AI 也被阻塞）
- **server 侧未注入 `app.ai.base-url`** → 若 `app.generation.generator` 默认非 `ai-service` 则不受影响，否则容器内 AI 生成不可用（需在 E.19-B/C 前确认默认值）

### 5.6 前端

- `web/src/api/http.ts`：`API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? '/api/v1'`
- `web/vite.config.ts`：dev 端口 5173、`strictPort`，**无 `server.proxy` 配置**
- `web/dist` 存在，`index.html` mtime `2026-11-30 22:56`（E.18 时期构建），已被 nginx 以 **只读** 方式挂载（`docker inspect` 显示 `RW=false`）
- 结论：本地 `npm run dev` 直连会 404（无代理）；E.19-C 建议走 nginx `:80` 或显式设置 `VITE_API_BASE_URL=http://localhost:8081/api/v1`

---

## 6. 隔离能力结论（任务书 §九-3 / §九-4）

### 6.1 能否确保不误连本机已有 MySQL（3306）？

| 路径 | 实际连接目标 | 误连风险 |
|---|---|---|
| 容器内 server | `mysql:3306`（容器 DNS） | 极低（需人为改 `DB_HOST`） |
| 宿主侧运行 server（用 `.env`） | `127.0.0.1:3307` → Docker MySQL | 低（`.env` 已是 3307） |
| 77 例 JDBC 测试 | `127.0.0.1:3307/jobpilot_test`（`TestDatabases` 编译期常量） | **低**：库名硬编码且类加载时自检"必须以 `_test` 结尾且不得为 `jobpilot`" |
| 手工 mysql 客户端 | 取决于命令 | 高（无技术护栏） |

**结论：程序路径可控（PASS，带条件）；人工路径无护栏，须在 E.19-B 以命令白名单约束。**

### 6.2 能否确保测试数据库与其他数据库"完全隔离"？

**不能（BLOCKED）**。实测：

- 测试库 `jobpilot_test` 与业务库 `jobpilot` **位于同一 MySQL 实例、同一容器、同一数据卷** `jobpilot-mysql-data` → **仅 schema 级隔离，非实例级隔离**
- 隔离强度依赖：① 库名编译期常量；② 测试用固定 user id（7/8、901、950 等）；③ 无 `DROP DATABASE` / `TRUNCATE`
- 但共享实例意味着：连接数、buffer pool、`--default-time-zone`、字符集、以及**误用 root 账号的破坏半径**都覆盖业务库

**列为 E.19-B 的决策点**：接受"schema 级隔离"（不改 compose，成本低）或要求"实例级隔离"（需新增独立 mysql 容器/卷 → **属修改 compose，本阶段禁止，需单独授权**）。

### 6.3 77 例 JDBC 测试的启动条件（任务书 §九-6）

| 条件 | 当前状态 |
|---|---|
| Docker MySQL 可达 | **已满足**（3307 监听中） |
| `jobpilot_test` schema 存在 | **UNKNOWN**（禁止查询，无法确认） |
| `jobpilot_test` 已应用 V1–V18 且 16 表齐全 | **UNKNOWN** |
| 种子夹具已加载（users 7/8、resumes 1/42 等固定 id） | **UNKNOWN**（`src/test/resources/db/fixtures/jobpilot_test_seed.sql` 需在迁移后手动加载） |
| `jobpilot` 账号对 `jobpilot_test` 有权限 | **UNKNOWN**（历史上曾 `GRANT ALL ON jobpilot_test.* TO 'jobpilot'@'%'`，见 E.7-F-D §2.1） |
| 测试可跳过条件 | `TestDatabases.reachable()` 失败 → `Assumptions` → SKIPPED（**当前 77 例即因此跳过**） |

> 未执行任何探测：`TestDatabases.reachable()` 本质是 `DriverManager.getConnection`，属"连接数据库"，本阶段禁止。

---

## 7. 就绪度判定

| 维度 | 判定 | 说明 |
|---|---|---|
| 工具链完整性 | **PASS（带 2 项不一致）** | JDK 17 可用但 PATH 默认 11；本机 Python 3.14 ≠ 镜像 3.12 |
| Docker 可用性 | **PASS** | 守护进程可达，CLI/Compose 版本充足 |
| 环境"干净度" | **FAIL（就绪度）** | 已有 10 个容器运行、3306/8080 被他方占用、运行镜像过期 |
| 配置可复现性 | **FAIL** | `.env` 缺 3 个端口键；8081 映射无法从仓库复现；compose 注释陈旧 |
| 数据库隔离 | **BLOCKED** | 仅 schema 级隔离；实例级隔离需改 compose（禁止） |
| 自动迁移可控性 | **条件具备** | 可用 `SPRING_FLYWAY_ENABLED=false` 运行时关闭，需授权 |
| 敏感信息 | **PASS（带风险）** | `.env` 未入库；root 与业务账号同口令；报告未输出任何密钥值 |

**总体：环境"物理上可用"，但"可控性不足"——不能直接进入 E.19-B，必须先取得 §八 列出的 5 项授权与 1 项业务决策（隔离级别）。**

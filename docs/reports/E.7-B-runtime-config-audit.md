# E.7-B 报告三 — 运行时配置一致性核验

日期：2026-11-29 ｜ 性质：**只读核验**（未修改任何配置）

## 一、结论摘要

| 检查项 | 结论 |
|---|---|
| `.env.example` 变量是否被真正读取 | **PASS（全部已绑定，无一悬空）** |
| `server.port` 与 `SERVER_PORT` 的关系 | **PASS（语义不同、有意分离，不是缺陷）** |
| Compose ↔ Nginx ↔ Spring 端口链 | **PASS（容器内 8080 全链一致）** |
| E.7-A 报告 §六 观察项 1 的表述 | **需纠正**（见 §五） |

## 二、变量绑定矩阵（逐个核验）

| 变量（`.env.example`） | 值 | 被谁读取（文件:行） | 作用域 | 状态 |
|---|---|---|---|---|
| `MYSQL_PORT` | 3307 | `docker-compose.yml` L38 `"${MYSQL_PORT:-3307}:3306"` | 宿主机→容器映射 | **PASS** |
| `MYSQL_DATABASE` | jobpilot | compose L30 `MYSQL_DATABASE`；L59 `DB_NAME: ${MYSQL_DATABASE}`；L89（ai 段） | 建库名 + 应用库名 | **PASS** |
| `MYSQL_USER` | jobpilot | compose L31 + L60 `DB_USER: ${MYSQL_USER}` | 建账号 + 应用账号 | **PASS** |
| `MYSQL_PASSWORD` | `__CHANGE_ME__` | compose L32 + L61 `DB_PASSWORD: ${MYSQL_PASSWORD}` | 账号密码 | **PASS**（占位值，禁填真实值） |
| `MYSQL_ROOT_PASSWORD` | `__CHANGE_ME__` | compose L29 | root 密码 | **PASS** |
| `SERVER_PORT` | 8081 | **compose L61 `"${SERVER_PORT:-8080}:8080"`** | **宿主机**映射端（容器内仍 8080） | **PASS（已绑定）** |
| `AI_PORT` | 8000 | compose L95 `"${AI_PORT:-8000}:8000"` | 宿主机映射端 | **PASS** |
| `NGINX_HTTP_PORT` | 80 | compose L114 `"${NGINX_HTTP_PORT:-80}:80"` | 宿主机映射端 | **PASS** |

## 三、端口链一致性（Compose ↔ Nginx ↔ Spring）

| 链路 | 配置 | 值 | 一致 |
|---|---|---|---|
| nginx 监听 | `nginx/nginx.conf` L42 `listen 80;` | 80 | ✓ |
| nginx → server | `nginx.conf` L60 `proxy_pass http://server:8080;`（注释明确禁止带 URI） | **8080** | ✓ |
| server 容器内端口 | `application.yml` L29 `server.port: 8080`（**硬编码**） | **8080** | ✓ |
| server 宿主机映射 | compose L61 `"${SERVER_PORT:-8080}:8080"` | 8081 → **8080** | ✓ |
| server 健康检查 | compose L65 `exec 3<>/dev/tcp/127.0.0.1/8080` | 8080 | ✓ |
| mysql 容器内端口 | compose L38 `:3306`；server `DB_PORT: "3306"`；`DB_HOST: mysql` | 3306 | ✓（**不写 localhost:3307**，注释已强调） |
| ai 容器内端口 | compose L95 `:8000`；healthcheck 127.0.0.1:8000 | 8000 | ✓ |

**结论**：链路自洽。`SERVER_PORT` 是**宿主机端口**，`server.port` 是**容器内端口**，两者不可能相等也不需要相等；`.env.example` 的 8081 正是"宿主机 8081 → 容器 8080"的映射来源。

## 四、必须遵守的配置约束（避免把 PASS 改成 FAIL）

1. **禁止**把 `application.yml` 的 `server.port` 改为 `${SERVER_PORT}`：`SERVER_PORT=8081` 会让容器内监听 8081，而 compose 映射 `8081:8080` 与 nginx `server:8080` 全部失效。
2. 本机直接运行（不进容器）时，应用监听 **8080**；若与本机其他服务冲突，应改 compose 的 `SERVER_PORT`（容器方案）或临时用 `-Dserver.port=xxxx`，不要改配置文件默认值。
3. `DB_HOST`/`DB_PORT` 默认值是 **容器语义**（`mysql:3306`）；本机直跑必须显式覆盖为 `127.0.0.1:3307`。

## 五、对 E.7-A 报告观察项的纠正（如实）

E.7-A `E.7-A-runtime-test-diagnosis-report.md` §六 观察项 1 写：「`application.yml` 硬编码 8080，`.env.example` 声明 `SERVER_PORT=8081`（该变量未被 `application.yml` 引用）→ 当前环境变量无效」。

**该表述不准确**：
- `SERVER_PORT` **不是**给 Spring 用的，而是给 compose 的宿主机端口映射用的（`docker-compose.yml` L61 显式引用）；
- 因此不是"变量无效"，而是"变量作用域不同"。

**已在 E.7-A 报告末尾追加更正注记**（仅文档更正，未改任何代码/配置）。

## 六、其他观察项（记录，不修改）

1. `ai` 服务（compose L86–90）注入了 `DB_HOST/DB_PORT/DB_NAME`，但 AI 服务（FastAPI）当前**不连数据库**（只做文档解析/规则抽取）——属预留配置，无副作用，但易误导"AI 会读库"。
2. `application.yml` 的 datasource 用户名/密码为 `${DB_USER}`/`${DB_PASSWORD}`（**无默认值**）→ 未注入时启动即失败（fail-closed，符合 ADR），这也是无 DB 环境下 `contextLoads` 失败的前置条件之一。
3. `TZ: UTC` 在 mysql/server/ai 三处均设置，与 `connectionTimeZone=SERVER` 一致（ADR-003 §5）。

## 七、逐项结论

| 项 | 状态 |
|---|---|
| `.env.example` 变量全部被读取 | **PASS** |
| `server.port` vs `SERVER_PORT` 语义 | **PASS**（需在文档中持续说明） |
| Compose/Nginx/Spring 端口链 | **PASS** |
| E.7-A 观察项 1 | **FAIL（表述错误）→ 已在本报告纠正并回填注记** |
| 修改配置文件 | **NOT_RUN**（本阶段禁止，且无必要） |

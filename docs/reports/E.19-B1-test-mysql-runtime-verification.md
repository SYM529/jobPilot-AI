# E.19-B1 独立测试 MySQL 启动与实例身份确认报告

- 阶段：E.19-B1
- 执行时间：2026-12-03 18:05–18:12（CST）
- 上游：E.19-B0（安全加固与构建，已验收）
- 报告：`docs/reports/E.19-B1-test-mysql-runtime-verification.md`

> 状态口径：**PASS** = 已执行且通过；**FAIL** = 已执行且失败；**ERROR** = 执行出错；**SKIPPED / BLOCKED / NOT_RUN** 一律不计入 PASS。

---

## 1. 授权范围与实际执行边界

**授权允许**：启动 `jobpilot-test` 项目的 MySQL 服务；只读身份查询；单次重启验证。

**实际执行**：
1. 执行前核验（只读）→ PASS
2. 生成测试凭据并写入 gitignored 的 `.env.test`（用户明确授权）
3. `docker compose -f docker-compose.test.yml --env-file .env.test -p jobpilot-test up -d mysql-test`（仅此一个服务）
4. 容器身份、端口、卷、网络、重启策略核验
5. 经 `127.0.0.1:3308` 用专用账号执行**只读**身份查询
6. 单次重启测试容器并复采指纹

**未执行**：`down -v`、删卷/删容器/删网络、建库建用户、任何写 SQL、Flyway、加载夹具、JDBC 测试、启动 Server/AI/Nginx、改业务代码、改默认 compose、Git 提交。

---

## 2. 启动前环境基线

| 项 | 实测 | 判定 |
|---|---|---|
| Git 根 / 分支 / 提交 | `E:/WorkBuddy/JobPilot AI/jobpilot` / `main` / **0** | PASS |
| 未跟踪（`-uall`） | 576（与 E.19-B0 结束时一致） | PASS |
| `docker-compose.test.yml` | `aa4a17bf1d72b5ff…` | 与 E.19-A-R 交付**一致** |
| `docker-compose.yml` | `4bcc9e581b5a8c2c…` | 与 BEFORE **一致** |
| E.19-B0 安全代码 | `TestDatabaseGuard.java` 存在，`d85c5c915d0235a6…` | 一致 |
| `app.persistence.mode` | `memory`（application.yml:38） | 未变 |
| 端口 3308 | **FREE**（`Get-NetTCPConnection` 无 LISTEN） | PASS |
| `jobpilot-test` 项目既有资源 | 容器/卷/网络**均不存在** | PASS（干净起点） |
| 现有 `jobpilot` 项目 | 4 容器 Up，未触碰 | PASS |
| 测试凭据 | **初始缺失** → 经用户授权生成（见 §2.1） | PASS（授权后） |

### 2.1 凭据生成（授权动作，值不落报告）

- 目标文件：`.env.test`（**已被 `.gitignore` 第 8 行 `.env.*` 忽略**，`git check-ignore -v` 实测命中）
- 随机源：Python `secrets`，字符集 `A-Za-z0-9-_`（避开 shell/compose 需转义的字符），长度均 32
- 账号设计：`MYSQL_USER=jobpilot_test`（**非 root**）、`MYSQL_DATABASE=jobpilot_test`、`MYSQL_PORT=3308`
- 两个口令**互不相同**（`root==app ? False`）
- 仅记录：`root len=32 sha256_8=e8d54829`、`app len=32 sha256_8=30aa43b3`、文件大小 472 B、文件 SHA-256 前 16 位 `015568c317097572`
- **文件内不含任何明文口令进入本报告或终端输出**

> 遗憾：Windows 下 `chmod 600` 未生效（实测 `-rw-r--r--`），依赖"文件不进版本库 + 本机单用户"保护。登记为风险 R-1。

---

## 3. 实际启动命令

```bash
docker compose -f docker-compose.test.yml --env-file .env.test -p jobpilot-test up -d mysql-test
```

- `-f` 明确指定测试 compose 文件（**未**使用默认 `docker-compose.yml`）
- `--env-file .env.test`：凭据从文件注入，**不进入命令行参数**（避免进程列表泄露）
- `-p jobpilot-test`：显式项目名（与文件内 `name:` 一致）
- 服务参数只列 `mysql-test` → **未启动** server / ai / nginx

输出（原文）：`Volume jobpilot-mysql-test-data Created` → `Network jobpilot-test-net Created` → `Container jobpilot-mysql-test Created/Started`，exit=0。

---

## 4. 容器身份（`docker inspect` 实测）

| 项 | 实测值 | 与设计 | 判定 |
|---|---|---|---|
| 容器名 | `jobpilot-mysql-test` | 一致 | PASS |
| 容器 ID | `865b102e591650af77fb6db9ee95a4007d08c3255f7eaa04cd7805f8daadbe02` | — | PASS |
| Compose project | `jobpilot-test` | 一致 | PASS |
| Compose service | `mysql-test` | 一致 | PASS |
| 使用的配置文件 | `E:\WorkBuddy\JobPilot AI\jobpilot\docker-compose.test.yml` | 一致 | PASS |
| 镜像 | `mysql:8.4.13`（ImageId `8c233bad33d5…`，本地既有） | ADR-003 要求 | PASS |
| 状态 / 健康 | `running` / `healthy` | — | PASS |
| 重启策略 | **`no`** | 设计要求"不得自动拉起" | PASS |
| RestartCount | 0 | — | PASS |

---

## 5. 端口映射

```json
{"3306/tcp":[{"HostIp":"0.0.0.0","HostPort":"3308"},{"HostIp":"::","HostPort":"3308"}]}
```

- 宿主 **3308** → 容器 **3306**，与设计一致 → PASS
- 未占用 3306（本机 MySQL80）、未占用 3307（开发库）→ PASS

---

## 6. 数据卷与网络隔离

| 项 | 测试实例 | 开发实例 | 是否重叠 |
|---|---|---|---|
| 数据卷名 | `jobpilot-mysql-test-data` | `jobpilot-mysql-data` | **否** |
| 卷挂载点 | `/var/lib/docker/volumes/jobpilot-mysql-test-data/_data` | `/var/lib/docker/volumes/jobpilot-mysql-data/_data` | **否** |
| 容器内挂载 | `jobpilot-mysql-test-data → /var/lib/mysql`（RW） | 同结构、不同卷 | **否** |
| 网络 | `jobpilot-test-net`（`e09614d1ceaf…`，bridge，IP `172.22.0.2`） | `jobpilot-net` | **否** |
| Compose 项目 | `jobpilot-test` | `jobpilot` | **否** |

`datadir` 内容核验（只读 `ls`，29 个条目，含 `auto.cnf`、`#innodb_redo`、`binlog.000001…`）→ 卷**确实承载数据**，非空挂载点。

---

## 7. MySQL 实际版本

`SELECT VERSION()` → **8.4.13**（与 ADR-003 一致）→ PASS

| 变量 | 实测 | 期望 | 判定 |
|---|---|---|---|
| `@@character_set_server` | `utf8mb4` | utf8mb4 | PASS |
| `@@collation_server` | `utf8mb4_0900_ai_ci` | 与 DDL 一致 | PASS |
| `@@global.time_zone` | `+00:00` | UTC | PASS |
| `@@session.time_zone` | `+00:00` | UTC | PASS |

---

## 8. 实例指纹

经 `127.0.0.1:3308`（`--protocol=TCP`，`--connect-timeout=5`）以 **`jobpilot_test`** 账号采集：

| 项 | 值 |
|---|---|
| `@@server_uuid` | **`48ec1b92-ef01-11f1-9a32-562d3f6e4e06`** |
| `@@hostname` | `865b102e5916`（= 容器 ID 前 12 位，与 §4 容器 ID 自洽） |
| `@@port` | `3306`（容器内监听端口；宿主侧为 3308） |
| `DATABASE()` | `NULL`（未指定默认库——符合预期，未自动选中任何库） |
| `CURRENT_USER()` | `jobpilot_test@%`；`USER()` = `jobpilot_test@172.22.0.1` |
| `SHOW GRANTS` | `USAGE ON *.*` + `GRANT ALL PRIVILEGES ON jobpilot\_test.*` |

**权限判定**：账号仅对 `jobpilot_test` 有全权，对其它库只有 USAGE（无权限）→ 最小权限，PASS。这也解释了 `SHOW DATABASES` 只列出 3 个库（`information_schema`、`jobpilot_test`、`performance_schema`）——`mysql`/`sys` 库因无权限不可见，**并非不存在**。

---

## 9. 数据库列表与已有数据状态

| 检查 | 结果 |
|---|---|
| `SHOW DATABASES` | `information_schema`、`jobpilot_test`、`performance_schema` |
| `jobpilot_test` 是否存在 | **存在**（见下方说明） |
| `jobpilot_test` 表数量 | **0** |
| `flyway_schema_history` | **不存在**（0 行） |
| 业务表 | **0 张** |
| 未知数据 | **无**（空库） |

### 说明：`jobpilot_test` 为何已存在

`docker-compose.test.yml` 声明了 `MYSQL_DATABASE: ${TEST_MYSQL_DATABASE:-jobpilot_test}`，MySQL 镜像在**首次初始化数据卷**时会创建该空库——这是 E.19-A-R 设计文档中已写明的行为（该文件注释原文："首次启动时镜像会创建空的 TEST_MYSQL_DATABASE"）。

**本阶段未执行任何 `CREATE DATABASE` / `CREATE USER` 语句**（全部 SQL 均为 `SELECT` / `SHOW`）。若验收口径要求"数据库由 E.19-B2 显式创建"，则需在后续阶段改为 `MYSQL_DATABASE` 留空并手工建库——**此项提请人工裁决（Q-1）**。

---

## 10. 重启验证结果

| 步骤 | 结果 |
|---|---|
| 重启命令 | `docker restart jobpilot-mysql-test`（**仅此一个容器**） |
| 容器 ID 是否不变 | **不变**（`865b102e…`，是 restart 而非 recreate） |
| StartedAt | `10:07:01Z` → `10:08:29Z` |
| 健康恢复 | `starting` → **`healthy`**（约 3 秒） |
| 数据卷仍挂载 | **是**（`jobpilot-mysql-test-data → /var/lib/mysql`，RW） |
| 网络 | `jobpilot-test-net`，IP 仍 `172.22.0.2` |
| `@@server_uuid` | **一致**：`48ec1b92-ef01-11f1-9a32-562d3f6e4e06` |
| `@@hostname` | 一致：`865b102e5916` |
| 版本 | 一致：`8.4.13` |
| 重启后表数 | 仍 **0** |
| 重启策略 | `no`（手动重启不改变策略） |
| 对默认项目影响 | **无**：`jobpilot-server/nginx/ai/mysql` 仍 Up 30 分钟未中断 |

**结论**：容器重启后身份（uuid/hostname）与数据卷均保持一致，未发生"重启即换实例"的情况 → PASS。

---

## 11. 与开发实例的隔离证据

### 11.1 结构层（可证，PASS）

| 维度 | 测试实例 | 开发实例（`docker inspect` 元数据，未连库） | 差异 |
|---|---|---|---|
| 容器 ID | `865b102e591650af…` | `017ecb14c69f9504…` | 不同 |
| hostname | `865b102e5916` | `017ecb14c69f` | 不同 |
| Compose project | `jobpilot-test` | `jobpilot` | 不同 |
| 数据卷 | `jobpilot-mysql-test-data` | `jobpilot-mysql-data` | 不同 |
| 网络 | `jobpilot-test-net` | `jobpilot-net` | 不同 |
| 宿主端口 | 3308 | 3307 | 不同 |
| 凭据账号 | `jobpilot_test`（本阶段新生成） | `jobpilot`（既有 `.env`） | 不同 |

### 11.2 指纹层（**不可证，如实记为 NOT_APPLICABLE**）

- 测试实例 UUID 已取得：`48ec1b92-ef01-11f1-9a32-562d3f6e4e06`
- **开发实例的 `server_uuid` 无任何可信历史基线**（全仓库报告 `grep server_uuid` 仅命中 E.19-A-R/B0 的"方法设计"，无实测值）
- 按任务书 §五，**不得为了比较而连接 3307**，本阶段未连接
- 因此：**不声称"UUID 比对已通过"**。可比对的只有 §11.1 的容器/卷/网络/端口/账号五个维度

**待 E.19-B2 补强**：若需要 UUID 级隔离证明，可在授权范围内以只读方式采集开发实例 UUID（需明确授权"连接 3307 一次只读查询"），或由用户提供历史记录。

---

## 12. 未执行事项（逐条确认）

| 禁止项 | 状态 | 证据 |
|---|---|---|
| `docker compose down -v` | 未执行 | 仅执行 `up -d mysql-test` |
| 删除卷 / 容器 / 网络 | 未执行 | 卷/网络为 `Created`，容器运行中 |
| 创建数据库 / 用户 | 未执行（`jobpilot_test` 由镜像初始化创建，见 §9） | 所有 SQL 为 SELECT/SHOW |
| 任何写 SQL（INSERT/UPDATE/DELETE/CREATE/ALTER/DROP/TRUNCATE） | 未执行 | 同上 |
| Flyway migrate/repair/clean | 未执行 | 无 `flyway_schema_history` 表 |
| 加载夹具 | 未执行 | 表数为 0 |
| JDBC 集成测试 | 未执行 | 未运行 mvn 测试命令 |
| 启动 JobPilot Server | 未执行 | 仅 mysql-test 服务 |
| 启动 AI / Nginx / 默认项目服务 | 未执行 | `jobpilot` 项目容器 Up 时长未变（30 分钟） |
| 修改业务代码 / 默认 Compose | 未执行 | 哈希复核一致（§13） |
| Git commit / push | 未执行 | 0 commits |

---

## 13. 关键证据与 SHA-256

| 对象 | 值 |
|---|---|
| `docker-compose.test.yml` | `aa4a17bf1d72b5ff…`（与 E.19-A-R 一致，**未修改**） |
| `docker-compose.yml` | `4bcc9e581b5a8c2c…`（**未修改**） |
| `TestDatabaseGuard.java` | `d85c5c915d0235a6…`（E.19-B0 交付，**未修改**） |
| `.env.test`（凭据文件） | 472 B，SHA-256 前 16 位 `015568c317097572`；**gitignored**；内容未输出 |
| 测试卷 | `jobpilot-mysql-test-data`（local driver） |
| 测试网络 | `jobpilot-test-net`（`e09614d1ceaf…`，bridge） |
| 容器 ID | `865b102e591650af77fb6db9ee95a4007d08c3255f7eaa04cd7805f8daadbe02` |
| 镜像 ID | `sha256:8c233bad33d520a7aae1c1e619c3a9775f4a1ba2d463d692fada04ec7f40be00` |
| 实例 UUID | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` |

Git：**0 commits**，未跟踪 576（`.env.test` 被忽略，未计入）。

---

## 14. 失败与风险

| ID | 风险 | 现状 / 建议 |
|---|---|---|
| R-1 | `.env.test` 权限为 `644`（Windows 不支持 chmod 600） | 依赖"不进版本库 + 单机单用户"；如需要可改用 Windows ACL 或凭据管理器 |
| R-2 | 测试凭据由本阶段自动生成，用户未见过明文 | 若后续需人工登录，应授权后用安全方式查看，**不要在聊天中粘贴** |
| R-3 | `jobpilot_test` 已由镜像初始化创建（见 §9 / Q-1） | 若验收要求"库必须由后续阶段显式创建"，需调整 compose 的 `MYSQL_DATABASE` |
| R-4 | 开发实例 UUID 无基线，隔离只到结构层 | 见 §11.2；建议 E.19-B2 授权一次只读采集 |
| R-5 | 容器当前**保持运行**（`restart: no`，不会自启） | 这是 E.19-B2 的前提；若需停机须明确指示 |
| R-6 | 测试实例仅有 8.17 GB 共享内存的 Docker 后端（12 CPU 共享） | 并发用例（60 并发、双连接锁）需关注资源竞争 |

**本阶段无 FAIL / ERROR 项。**

---

## 15. 下一阶段（E.19-B2）前置条件

1. **授权**：在 `jobpilot_test` 上初始化 V1–V18（迁移）+ 校验 16 表
2. **授权**：加载 `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql`
3. 运行 JDBC 测试的显式环境变量（值取自 `.env.test`，不外泄）：
   ```
   DB_PORT=3308
   DB_HOST=127.0.0.1
   DB_USER=jobpilot_test
   DB_PASSWORD=<取自 .env.test>
   TEST_DB_SERVER_UUID=48ec1b92-ef01-11f1-9a32-562d3f6e4e06
   TEST_DB_HOSTNAME=865b102e5916
   ```
4. 迁移期 `SPRING_FLYWAY_ENABLED` 需显式决策（仅指向 3308/jobpilot_test，禁止默认项目）
5. **Q-1 待裁决**：`jobpilot_test` 由镜像自动创建是否可接受（若不可，需改 compose 的 `MYSQL_DATABASE`）
6. 容器已就绪（healthy、uuid 已登记），无需再次启动

---

## 16. 停止确认

E.19-B1 已完成并**停止**。未创建数据库（`jobpilot_test` 系镜像初始化）、未执行 V1–V18、未运行 Flyway、未加载夹具、未运行 JDBC 测试、未启动 Server。未进入 E.19-B2。等待人工验收与单独授权。

**状态汇总**：容器启动 PASS；身份/端口/卷/网络/重启策略 PASS；实例指纹 PASS；数据状态 PASS（空库、无 Flyway 表）；结构隔离 PASS；**UUID 级隔离 NOT_APPLICABLE**（无开发基线）；重启验证 PASS；写操作 0 次。

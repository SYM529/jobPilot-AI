# E.19-A-R 测试数据库隔离配置报告（D-1 方案 B：实例级隔离）

- 阶段：E.19-A-R（仅配置设计与静态校验）
- 执行时间：2026-12-03 17:50–18:10（CST）
- 授权依据：用户对 D-1（方案 B 实例级隔离）、D-2（独立测试环境有条件允许 JDBC）的正式裁决
- 备份目录：`backups/E19AR-20261203T095110Z/`（`docker-compose.yml`、`.env.example`、`SHA256SUMS-BEFORE.txt`、`SHA256SUMS-AFTER.txt`）
- 新增文件：`docker-compose.test.yml`（唯一产品侧新增，见 §5）

> **执行边界**：本阶段未启动/停止任何容器，未执行 `docker compose up/down`，未连接任何 MySQL，未创建数据库或用户，未执行 SQL/Flyway，未加载夹具，未执行 JDBC 测试，未修改业务代码/迁移/ADR，未 commit。

---

## 1. 设计决策：为什么用独立 compose 文件而不是写进 `docker-compose.yml`

### 1.1 先试了"单文件 + profile"，被实测否决

第一版把 `mysql-test` 写进 `docker-compose.yml`，用 `profiles: ["test-db"]` 隔离，凭据用 `${TEST_MYSQL_PASSWORD:?…}` 强制必填。静态校验立即失败：

```
$ docker compose config --services
error while interpolating services.mysql-test.environment.MYSQL_PASSWORD:
required variable TEST_MYSQL_PASSWORD is missing a value
exit=1
```

**原因**：`docker compose config` 对**所有** service 做变量插值，**不区分 profile 是否启用**。后果是：任何未配置测试凭据的开发者，连默认栈的 `config` / `up` 都会失败——这等于**改变了默认开发流程**，违反 D-2「不修改默认生产配置」与本阶段「默认栈不得受影响」的前提。

被否决的三个替代方案：

| 方案 | 否决理由 |
|---|---|
| 给 `TEST_*` 加空默认值 `${TEST_MYSQL_PASSWORD:-}` | 静默降级：测试库可能以空口令启动，且违反"缺失即失败"原则 |
| `env_file: .env.test (required:false)` | 依赖 Compose ≥2.24 特性；且凭据文件缺失时测试库无口令，故障点在启动期而非配置期，排查成本更高 |
| 把服务塞进默认文件但删掉 `:?` | 同上，等于把"必填"降级成"可选"，弱化隔离保证 |

### 1.2 最终方案：独立 compose 项目文件

新增 `docker-compose.test.yml`，`name: jobpilot-test`，**默认 `docker-compose.yml` 保持字节级不变**。三点收益：

1. **默认栈零影响**：`docker compose config` / `up` 的行为、服务数、变量需求全部不变（§5 哈希可证）
2. **项目命名空间隔离**：`docker compose down`（默认项目 `jobpilot`）在语义上不可能删除 `jobpilot-test` 项目的容器/卷/网络
3. **显式性**：测试库必须由执行者主动 `-f docker-compose.test.yml` 才会存在，不存在"忘了关 profile 就起来了"的路径

代价：镜像/命令定义与开发库重复（约 10 行），属可接受的显式重复——隔离优先于 DRY。

---

## 2. 配置清单

文件：`docker-compose.test.yml`（`name: jobpilot-test`）

| 维度 | 配置 | 与开发库的差异 |
|---|---|---|
| 服务名 | `mysql-test` | 开发库为 `mysql` |
| 容器名 | `jobpilot-mysql-test` | `jobpilot-mysql` |
| 镜像 | `mysql:8.4.13`（本地已存在，1.1 GB，无需拉取） | 同版本（ADR-003 要求一致，避免版本差异掩盖问题） |
| 重启策略 | **`restart: "no"`** | 开发库为 `unless-stopped`；测试库**不得**随 Docker Desktop/宿主重启自动拉起 |
| 时区/字符集 | `--default-time-zone=+00:00`、`--character-set-server=utf8mb4`、`TZ=UTC` | 逐字一致 |
| 宿主端口 | **3308** → 容器 3306 | 开发库 3307；本机 MySQL80 3306 |
| 数据卷 | 命名卷 **`jobpilot-mysql-test-data`** | `jobpilot-mysql-data` |
| 网络 | **`jobpilot-test-net`**（独立 bridge，固定名） | `jobpilot-net` |
| 凭据 | `TEST_MYSQL_ROOT_PASSWORD` / `TEST_MYSQL_USER` / `TEST_MYSQL_PASSWORD`（均 `:?` 必填）+ `TEST_MYSQL_DATABASE`（默认 `jobpilot_test`） | `MYSQL_*` 系列；**变量名与取值完全独立** |
| 健康检查 | `mysqladmin ping`，10s/5s/10 次/30s 启动期 | 一致 |
| 依赖 | **无 `depends_on`**，不挂 server/ai/nginx | 开发库被 server/ai 依赖；测试库仅为宿主侧测试进程服务 |

**为什么测试栈里没有 server 服务**：77 例 JDBC 测试由**宿主机 Maven 进程**发起（`TestDatabases` 连 `127.0.0.1:3308`），测试栈只需一个纯 MySQL。少一个容器 = 少一条可能误连的路径。

---

## 3. 隔离度证明（静态解析实测）

命令（凭据用占位值，**不打印任何真实口令**）：
`TEST_MYSQL_ROOT_PASSWORD=placeholder-root TEST_MYSQL_USER=placeholder_user TEST_MYSQL_PASSWORD=placeholder-pass docker compose -f docker-compose.test.yml config --format json`

### 3.1 四项交集判定

| 维度 | 默认项目 `jobpilot` | 测试项目 `jobpilot-test` | 交集 |
|---|---|---|---|
| 容器名 | `jobpilot-ai`、`jobpilot-mysql`、`jobpilot-nginx`、`jobpilot-server` | `jobpilot-mysql-test` | **EMPTY** |
| 数据卷 | `jobpilot-mysql-data` | `jobpilot-mysql-test-data` | **EMPTY** |
| 网络 | `jobpilot-net` | `jobpilot-test-net` | **EMPTY** |
| 宿主端口 | 3307、8080、8000、80 | 3308 | **EMPTY** |

### 3.2 端口占用核对（实测，服务启动前）

| 端口 | 当前持有者 | 本方案是否使用 |
|---|---|---|
| 3306 | 本机 `MySQL80` 服务（Windows，Running/Auto） | **不使用**（明确不连接、不修改、不清理） |
| 3307 | `jobpilot-mysql`（开发库） | **不使用** |
| **3308** | **空闲**（`Get-NetTCPConnection` 无 LISTEN，实测 "3308 FREE"） | **仅测试库使用** |
| 8080 / 8081 / 8000 / 80 | 各自既有服务 | 不使用 |

### 3.3 命名冲突核对

`docker ps -a` / `docker volume ls` / `docker network ls` 实测现有名：容器 `jobpilot-*`、`nlp_verify_*`、`agent-*`；卷 `jobpilot-mysql-data`、`nlp_verify_*`、`2_redis_data`、`src_server-data`；网络 `jobpilot-net`、`2_default`、`nlp_verify_*`、`bridge/host/none`。本方案引入的 `jobpilot-mysql-test` / `jobpilot-mysql-test-data` / `jobpilot-test-net` **均不存在于上述清单**，无重名。

---

## 4. 隔离程度评估（诚实结论）

| 隔离维度 | 是否达成 | 说明 |
|---|---|---|
| 实例隔离 | **达成** | 独立容器、独立 mysqld 进程、独立数据目录 |
| 数据卷隔离 | **达成** | 命名卷独立；删除任一方的卷不影响另一方 |
| 凭据隔离 | **达成** | 独立变量名 `TEST_MYSQL_*`；**不与 `.env` 中 `MYSQL_*` 任何值复用**（需执行者在 `TEST_MYSQL_*` 填写与开发库不同的口令） |
| 网络隔离 | **达成** | 不接入 `jobpilot-net`；默认栈容器无法通过服务名解析到 `jobpilot-test-net` 内的容器 |
| 端口隔离 | **达成** | 3308 独占，且在启动前实测空闲 |
| 进程/项目隔离 | **达成** | compose 项目名不同，`-p jobpilot` 的 down 不触及测试项目 |
| **账号权限隔离** | **部分达成（待执行落实）** | 容器内 `root` 仍存在（镜像固有）；`TEST_MYSQL_USER` 建议建为仅持有 `jobpilot_test` 权限的业务账号。**权限收窄发生在 E.19-B 建库时，本阶段未创建任何用户** |
| **与 3306 本机库隔离** | **达成但不设技术护栏** | 本方案无任何指向 3306 的配置；但人工 `mysql -P 3306` 仍可误连——属操作纪律，非配置可解决 |

---

## 5. 修改前后 diff 与 SHA-256

### 5.1 默认 `docker-compose.yml`：**零改动**

```
$ diff -u backups/E19AR-20261203T095110Z/docker-compose.yml docker-compose.yml
（无输出）
```

| 文件 | BEFORE | AFTER | 结论 |
|---|---|---|---|
| `docker-compose.yml` | `4bcc9e581b5a8c2ca60fe77f764668d1874a9ac0451e2a7f04e901e86ed1ea4f` | `4bcc9e581b5a8c2ca60fe77f764668d1874a9ac0451e2a7f04e901e86ed1ea4f` | **字节级一致** |
| `.env.example` | `665049b5ec5104d8f538da8f598b814aa1263c32aa5f3966b2bf0264bb02d555` | `665049b5ec5104d8f538da8f598b814aa1263c32aa5f3966b2bf0264bb02d555` | **未改动** |

> 说明：本阶段确实按授权对 `docker-compose.yml` 做过一次修改（第一版单文件方案），随后**按备份完整还原**。还原后哈希与 BEFORE 逐字节相同，证明未残留任何改动。备份文件保留，可复核。

### 5.2 新增文件

| 文件 | BEFORE | AFTER |
|---|---|---|
| `docker-compose.test.yml` | **不存在**（不伪造哈希） | `aa4a17bf1d72b5ff3a25b74a676f896f9986c9b3a76ee22cf77b7a4f45d72f8e` |

---

## 6. 静态验证命令与结果（可复现）

| # | 命令 | 预期 | 实测 |
|---|---|---|---|
| V1 | `docker compose config --services`（不提供任何 `TEST_*`） | 4 个服务、exit 0 | `mysql,server,nginx,ai`，**exit=0** |
| V2 | `docker compose -f docker-compose.test.yml config --services`（不提供 `TEST_*`） | **失败**（fail-fast，不静默降级） | exit=1，报缺少 `TEST_MYSQL_PASSWORD/ROOT_PASSWORD/USER` |
| V3 | `TEST_MYSQL_ROOT_PASSWORD=… TEST_MYSQL_USER=… TEST_MYSQL_PASSWORD=… docker compose -f docker-compose.test.yml config --services` | 1 个服务、exit 0 | `mysql-test`，**exit=0** |
| V4 | 两栈 `config --format json` 结构化比对 | 容器/卷/网络/端口交集为空 | 四项均 **EMPTY**（§3.1） |
| V5 | `Get-NetTCPConnection -LocalPort 3308 -State Listen` | 无监听 | **3308 FREE** |
| V6 | `docker image ls mysql:8.4.13` | 本地已存在 | `8c233bad33d5`，1.1 GB |
| V7 | `grep 'mode:' application.yml` | 仍为 `memory` | `38: mode: memory` |
| V8 | ADR / V18 哈希、迁移数 | 不变 | `a389d693…`、`4891502b…`、`8082a60b…`、`47b1a6eb…`；**18 个迁移、无 V19** |

---

## 7. B-3 配套：Schema 初始化责任、V1–V18 完整性、错连防护

D-2/B-3 要求"必须明确"，以下为 E.19-B 的约束设计（**本阶段未执行**）：

### 7.1 Schema 初始化责任

| 项 | 约定 |
|---|---|
| 责任方 | E.19-B 执行者（人工），不存在任何"启动即自动准备好"的隐含路径 |
| 空库来源 | 测试容器首次启动时由镜像创建 `TEST_MYSQL_DATABASE`（默认 `jobpilot_test`）**空库**，仅含系统表 |
| 迁移方式（主选） | 以**宿主侧**一次性进程将 Flyway 指向 `127.0.0.1:3308/jobpilot_test` 完成 V1–V18（沿用 E.7-F-D §2.1 已验证做法），执行完立即确认无残留进程 |
| 迁移方式（备选） | Flyway CLI 显式执行，需单独授权（涉及额外工具获取，不作为默认路径） |
| 自动迁移开关 | 测试环境默认 `SPRING_FLYWAY_ENABLED=false`；仅在"初始化"这一步显式置 `true`，且**同时**把 `DB_HOST/DB_PORT/DB_NAME` 三件套钉死在 3308/jobpilot_test |
| 夹具加载 | 迁移完成并校验后，单独加载 `server/src/test/resources/db/fixtures/jobpilot_test_seed.sql` |
| **不复用旧库** | 现有实例中状态未知的 `jobpilot_test` **不读取、不复用、不作为基线**；新实例从空库重建 |

### 7.2 V1–V18 完整性验证（三道）

| # | 检查 | 判据 |
|---|---|---|
| 1 | 文件层 | 18 个 `V*.sql`，SHA-256 与 `E.19-A-phase0-baseline.md` §3.2 一致；**无 V19** |
| 2 | 迁移记录层 | `flyway_schema_history` 18 行、`success=1`、最高 `version=18`、`success=0` 行数为 0 |
| 3 | 结构层 | 16 张表（15 业务 + `flyway_schema_history`）、全 InnoDB、`utf8mb4_0900_ai_ci`、唯一键/外键齐全 |

### 7.3 错连防护（四道，按强度排序）

| 防线 | 机制 | 触发时机 |
|---|---|---|
| D1 端口白名单 | 测试命令必须显式携带 `DB_PORT=3308`；`TestDatabases` 默认值是 **3307**，**忘记设置就会连到开发库的同名库**——这是本方案最危险的失误路径，必须靠纪律 + 复核拦截 | 执行前人工核对命令行 |
| D2 指纹比对 | 记录开发库与测试库的 `@@hostname`、`@@server_uuid`、`@@version`；断言 `@@server_uuid` **不同**、`@@version` 均为 `8.4.13` | 测试前一次性采集 |
| D3 库名自检 | `TestDatabases` 类加载期断言：库名必须以 `_test` 结尾且 ≠ `jobpilot` | 进程启动即触发 |
| D4 命令白名单 | 禁止出现 `3306`、`3307`、`-P 3306` 等字面量；禁止 `mysql -h 127.0.0.1`（未指定端口时默认 3306） | 执行前审阅脚本 |

> **已知残余风险**：若不修改测试代码（本阶段禁止），`DB_PORT` 缺失时会静默回落到 3307。当前只能以 D1+D2 的人工复核弥补。**建议在 E.19-B 由用户决定是否授权一次"把默认端口改为 3308 或强制必填"的最小测试改动**——本阶段不擅自修改。

---

## 8. 本阶段"未执行"清单（对照授权）

| 禁止项 | 状态 |
|---|---|
| 启动/停止 Docker 容器 | 未执行 |
| `docker compose up/down` | 未执行（仅 `config` 静态解析） |
| 连接任何 MySQL 实例 | 未执行 |
| 创建数据库/用户 | 未执行 |
| 执行 SQL / Flyway | 未执行 |
| 加载测试夹具 | 未执行 |
| 执行真实 JDBC 测试 | 未执行 |
| 修改业务代码/迁移 | 未执行 |
| 修改 ADR / V1–V18 | 未执行（哈希复核一致） |
| 创建 V19 | 未执行（目录内无 V19） |
| Git commit/push | 未执行（0 commits） |

**B-1**（构建）、**B-2**（建测试库/迁移/夹具）按授权保持待批准；**B-3** 仅落为方案（§7），未执行。

---

## 9. 就绪度与残留事项

| 项 | 状态 |
|---|---|
| 实例/卷/网络/端口隔离 | **PASS（静态证明）** |
| 默认栈不受影响 | **PASS（哈希 + 4 服务）** |
| 凭据隔离 | **PASS（变量独立）**，需执行时填写与开发库不同的口令 |
| 测试栈可启动性 | **未验证**（禁止启动）；`config` 解析通过、镜像本地存在 |
| `TEST_*` 变量落点 | **未创建任何文件保存**（避免凭据入库）。`.env.example` 未修改——是否补充 `TEST_*` 说明，留待授权 |
| `DB_PORT` 回落风险 | **存在**（见 §7.3 残余风险），需 E.19-B 决策 |
| 现有 8080 被 `nlp_verify` 占用 | 既有问题（E.19-A R-5），本阶段未改变 |

---

## 10. 停止确认

E.19-A-R 已完成并**停止**。未进入 E.19-B，未因配置完成而启动 Docker 或数据库。等待人工验收与后续单独授权。

冻结项复核：`persistence.mode=memory` 未变；ADR-001/002/003 哈希未变；V1–V18 共 18 个、哈希未变、无 V19；业务代码零改动；Git 仍 0 commits。

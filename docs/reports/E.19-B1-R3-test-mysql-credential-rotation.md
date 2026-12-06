# E.19-B1-R3 测试 MySQL 双账户口令轮换与认证验证

- 阶段：E.19-B1-R3
- 执行时间：2026-12-03 18:22–18:30（CST）
- 目标实例：`127.0.0.1:3308`（容器 `jobpilot-mysql-test`，库 `jobpilot_test`）
- 报告：`docs/reports/E.19-B1-R3-test-mysql-credential-rotation.md`

> **凭据零暴露**：本报告与全部终端输出中不含任何明文口令，也不含可逆编码。口令仅在内存与 MySQL 客户端 stdin/env 之间存在，未落盘于脚本、临时文件、命令行参数或 Git。

---

## 1. 授权范围与执行边界

**授权**：轮换两个测试账户口令、写入仓库外秘密文件、验证新旧口令认证、记录审计证据。

**实际执行**：3 条 `ALTER USER`（见 §5）＋若干 `SELECT`/`SHOW` 只读查询 ＋ 1 次秘密文件原子覆写。

**未执行**：建/删库、建/删/改用户、改权限/角色/Host、V1–V18、Flyway、建改业务表、夹具、JDBC 测试、启动 Server/AI/Nginx、重启/停止容器、删改卷、连接 3306/3307、改 Compose、Git 提交、`FLUSH PRIVILEGES`。

---

## 2. 执行前基线

| 项 | 实测 | 判定 |
|---|---|---|
| 仓库根 | `E:/WorkBuddy/JobPilot AI/jobpilot` | PASS |
| 仓库内 `.env.test` | **不存在**（R2 已迁出） | PASS |
| 秘密文件（重新解析路径，未盲信） | `C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test`（由 `%LOCALAPPDATA%` 解析） | PASS |
| 秘密文件大小 / SHA-256 | **472 B** / `015568c317097572…9352` | PASS |
| 秘密目录 ACL | `protected=True`、Owner `SYM\22530`、3 ACE、`bad=0` | PASS |
| 秘密文件 ACL | 3 ACE（SYSTEM / Administrators / `SYM\22530`，均 FullControl 继承）、`bad=0` | PASS |
| 容器 ID | `865b102e591650af77fb6db9ee95a4007d08c3255f7eaa04cd7805f8daadbe02` | 与 R1/R2 记录**一致** |
| 容器健康 / 重启次数 / StartedAt | `healthy` / **0** / `2026-12-03T10:08:29Z` | 与 R1 结束时一致 |
| 实例 UUID（经 3308 实测） | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` | 与已知值**一致** |
| 版本 / hostname / `@@port` / 全局时区 | `8.4.13` / `865b102e5916` / `3306` / `+00:00` | PASS |
| `jobpilot_test` 业务表数 | **0** | PASS |
| `flyway_schema_history` | **不存在**（计数 0） | PASS |
| 文件内容是否被读取/打印 | **否**（仅 SHA-256 与长度） | PASS |

---

## 3. 账户清单与 Host（不含任何口令）

| user | host | 认证插件（轮换前 = 轮换后） | 处理 |
|---|---|---|---|
| `root` | `%` | `caching_sha2_password` | **轮换** |
| `root` | `localhost` | `caching_sha2_password` | **轮换（同一新口令）** |
| `jobpilot_test` | `%` | `caching_sha2_password` | **轮换** |
| `mysql.sys` / `mysql.session` / `mysql.infoschema` | `localhost` | `caching_sha2_password` | **未触碰** |

**为什么 root 要改两行**：实例内存在 `root@'%'` 与 `root@'localhost'` 两个账户行。若只改 `%`，旧口令仍可通过容器内 socket 以 `root@localhost` 认证成功——即"旧口令已失效"不成立。故两行同步改同一新口令（仍是一个凭据、两个账户行），且**未改 Host、未合并、未删除任何账户**。

> 因此严格表述是：**2 个凭据、3 个账户行**，任务书所述"两个账户"指此二者。

---

## 4. 轮换前后权限对比

| 账户 | 轮换前 | 轮换后 | 差异 |
|---|---|---|---|
| `root@%` | 2 条 GRANT，均含 `WITH GRANT OPTION`（全库全权 + 一批 admin 动态权限） | **2 条，均含 `WITH GRANT OPTION`** | **无** |
| `root@localhost` | 3 条 GRANT，均含 `WITH GRANT OPTION`（同上 + `GRANT PROXY ON ''@''`） | **3 条，均含 `WITH GRANT OPTION`** | **无** |
| `jobpilot_test@%` | `USAGE ON *.*` + `GRANT ALL PRIVILEGES ON \`jobpilot_test\`.*` | **完全相同两行** | **无** |
| 账户总数 | 6 行（含 3 个系统账户） | **6 行** | **无新增/无删除** |

---

## 5. 口令变更执行结果

### 5.1 执行方式（安全要点）

- 生成：Python `secrets`，字符集 `A-Za-z0-9-_`，各 32 位，**两值互不相同**，且与旧值不同（程序内断言）
- 下发：SQL 经 **stdin 管道**传给 `mysql`，**不进入 argv**；认证用 `MYSQL_PWD` 环境变量（**不进入 argv**）
- 未使用：`-p<明文>`、`--password=<明文>`、临时明文文件、shell 历史、日志重定向
- SQL 中仅使用 `IDENTIFIED BY`（**不带 `WITH`**），因此**认证插件保持不变**
- 未执行 `FLUSH PRIVILEGES`（无技术必要：`ALTER USER` 立即生效）
- **每成功一步立即原子落盘**秘密文件，避免"实例已改、文件未改"导致锁死

### 5.2 执行序列与结果

| # | 操作 | 语句（脱敏） | 结果 |
|---|---|---|---|
| 1 | 改 root 两行 | `ALTER USER 'root'@'%' IDENTIFIED BY '<new>';` `ALTER USER 'root'@'localhost' IDENTIFIED BY '<new>';` | **rc=0（成功）** |
| 2 | 落盘（root 新、app 仍旧） | — | 文件 SHA-256 `b1d81d095c8e0984…` |
| 3 | 验证 root 新口令 | `SELECT VERSION(), @@server_uuid;` | **rc=0，`8.4.13` / `48ec1b92-…`** |
| 4 | 验证 root 旧口令 | `SELECT 1;` | **rc=1，`ERROR 1045`（using password: YES）** |
| 5 | 改 app | `ALTER USER 'jobpilot_test'@'%' IDENTIFIED BY '<new>';` | **rc=0（成功）** |
| 6 | 落盘（最终） | — | 文件 SHA-256 `d3206822493205fc…` |
| 7 | 验证 app 新口令 | `SELECT VERSION(), DATABASE();` | **rc=0，`8.4.13` / `NULL`** |
| 8 | 验证 app 旧口令 | `SELECT 1;` | **rc=1，`ERROR 1045`（using password: YES）** |

**无部分成功状态**：两步均成功，无回滚，无遗留不一致。

### 5.3 执行过程中的两处脚本瑕疵（如实记录）

1. **首次运行在拼接 SQL 时崩溃**（Python `%` 格式化与 SQL 中的 `%` 冲突，`ValueError`）。崩溃发生在任何 `ALTER` 之前——已当场用文件 SHA-256 复核确认 `015568c3…` **未变**，实例未被改动，随后修正为 f-string 重跑。
2. 修正版脚本中残留一行占位调用，导致 `verify_root_new` **多执行了一次只读 `SELECT`**（无副作用，未改变任何状态）。

两处均不影响结论，但属于过程质量瑕疵，不隐瞒。

---

## 6. 新旧口令认证验证

### 6.1 新口令

| 账户 | 结果 | 证据 |
|---|---|---|
| `root@%` | **PASS** | 经 `127.0.0.1:3308` 认证成功，返回 `VERSION=8.4.13`、`@@server_uuid=48ec1b92-ef01-11f1-9a32-562d3f6e4e06` |
| `jobpilot_test@%` | **PASS** | 认证成功，返回 `VERSION=8.4.13`、`DATABASE()=NULL`（未指定默认库，符合预期） |

### 6.2 旧口令

| 账户 | 结果 | 客户端错误 |
|---|---|---|
| `root@%`（旧） | **PASS（失效确认）** | `ERROR 1045 (28000): Access denied ... (using password: YES)` |
| `jobpilot_test@%`（旧） | **PASS（失效确认）** | 同上 |

### 6.3 认证失败原因分类（关键：不把连接问题误判为密码失效）

| 可能原因 | 判别依据 | 本次结论 |
|---|---|---|
| 网络/连接失败 | `ERROR 2003`、`Can't connect` | **不是**（同一 host:port 在数秒内用新口令成功连接 4 次） |
| 账户不存在 | 需 `1045` 且新口令亦失败 | **不是**（新口令认证成功，且 `mysql.user` 中账户行仍在、plugin 未变） |
| 权限不足 | `ERROR 1044`/`1049` | **不是**（返回的是 1045 认证错误，非授权错误） |
| **密码错误** | `1045` + `using password: YES` | **是** ← 唯一吻合项 |

失败分类由脚本按错误码自动判定（`AUTH_OK` / `AUTH_FAIL_1045` / `CONNECT_FAIL` / `PRIVILEGE_OR_DB` / `OTHER`），结果为 `AUTH_FAIL_1045`。

### 6.4 旧凭据的内存清理

脚本进程在输出汇总后即退出，旧口令随进程内存释放；**未写入任何文件、未打印、未进历史**。会话内不再持有旧值（后续命令均从已更新的秘密文件读取新值）。

---

## 7. 秘密文件迁移后状态

| 项 | 值 |
|---|---|
| 路径 | `C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test`（仓库外） |
| 大小 | **472 B**（与轮换前一致） |
| SHA-256（轮换前） | `015568c317097572…9352` |
| SHA-256（root 改后中间态） | `b1d81d095c8e0984…` |
| **SHA-256（最终）** | **`D3206822493205FC…`**（完整值见同名 `.sha256` 旁文件不适用——本文件为凭据，未生成旁文件） |
| 写入方式 | 同目录临时文件 + `os.replace` **原子替换**；临时文件创建于受保护目录内（继承同一 ACL），**未产生权限不安全的副本**，替换后无残留（目录内仅 `.env.test`） |
| 内容结构 | 注释与原键顺序保持不变，仅两个口令值被替换；键集合未变 |

### ACL 复核（写入后）

| 对象 | Owner | ACE 数 | 继承 | Users/AU/Everyone |
|---|---|---|---|---|
| `secrets` 目录 | `SYM\22530` | 3 | `protected=True`（显式） | **0** |
| `.env.test` | `SYM\22530` | 3 | 继承自受保护目录 | **0** |

三条 ACE 均为 FullControl：`BUILTIN\Administrators`、`NT AUTHORITY\SYSTEM`、`SYM\22530`。

---

## 8. 轮换后状态核验

| 项 | 轮换前 | 轮换后 | 判定 |
|---|---|---|---|
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06` | 同值 | **PASS（未变）** |
| `@@hostname` | `865b102e5916` | 同值 | PASS |
| 版本 | `8.4.13` | 同值 | PASS |
| `jobpilot_test` 表数 | 0 | **0** | PASS |
| `flyway_schema_history` | 不存在 | **不存在** | PASS |
| 账户定义（user/host/plugin） | 6 行 | **6 行，逐行一致** | PASS |
| 授权 | 见 §4 | **逐条一致** | PASS |
| 容器 ID | `865b102e…` | 同值 | PASS |
| RestartCount | 0 | **0** | PASS（未重启） |
| StartedAt | `10:08:29Z` | **同值** | PASS（未重启） |
| 数据卷 | `jobpilot-mysql-test-data` | 未变（容器未重建） | PASS |
| 仓库内凭据副本 | 无 | **无**（`find . -name .env.test` 空） | PASS |
| `.gitignore` | 忽略 `.env.test` | 仍命中第 8 行 `.env.*` | PASS |
| Compose 冻结 | `test=aa4a17bf…`、`default=4bcc9e58…` | 同值 | PASS |
| ADR / V1–V18 / mode | 3 ADR + 18 迁移 + `memory` | 同值 | PASS |
| Git | 0 commits / 581 未跟踪 | 同值 | PASS |

---

## 9. 命令与退出码（脱敏）

| 命令 | 退出码 |
|---|---|
| `git rev-parse --show-toplevel` | 0 |
| `docker inspect jobpilot-mysql-test` | 0 |
| `Get-Acl` / `Get-FileHash` / `Get-Item` | 成功（cmdlet 无 `$LASTEXITCODE`） |
| `mysql ... -e "SELECT VERSION(), @@server_uuid..."`（root 旧口令） | 0 |
| `mysql`（脚本内，SQL 经 stdin）`ALTER USER` ×3 | 0 / 0 / 0 |
| `mysql`（新口令 SELECT ×2） | 0 / 0 |
| `mysql`（旧口令 SELECT ×2） | **1 / 1**（预期：1045） |
| `python /tmp/e19b1r3_rotate.py`（首次，格式错误） | **1**（未产生任何副作用） |
| `python /tmp/e19b1r3_rotate.py`（修正后） | **0** |
| `git status --porcelain -uall` | 0（581 行） |

---

## 10. 未执行事项

| 项 | 状态 |
|---|---|
| 创建/删除/重建数据库 | 未执行 |
| 创建/删除/修改用户（除 3 条 `ALTER USER ... IDENTIFIED BY`） | 未执行 |
| 修改权限 / 角色 / Host 匹配范围 | 未执行（§4 逐条比对无差异） |
| V1–V18 / Flyway migrate·repair·clean | 未执行 |
| 建/改/删业务表、加载夹具 | 未执行（表数仍 0） |
| JDBC 测试 | 未执行 |
| 启动 Server / AI / Nginx | 未执行 |
| 重启或停止容器 | 未执行（RestartCount=0、StartedAt 未变） |
| 删除/重建/清空数据卷 | 未执行 |
| 连接 3306 / 3307 | 未执行（仅 3308） |
| 修改 Compose / 默认配置 | 未执行（哈希未变） |
| Git commit / push | 未执行（0 commits） |
| `FLUSH PRIVILEGES` | 未执行 |

---

## 11. 遗留风险

| ID | 风险 | 说明 / 建议 |
|---|---|---|
| T-1 | 旧口令在 18:06–18:20 窗口曾可被 `BUILTIN\Users` 读取 | **本次轮换已消除其价值**（旧口令现在认证失败），因此该历史暴露的风险实质关闭 |
| T-2 | 新口令仅在秘密文件与内存中存在 | 若文件丢失，只能通过容器内 `--init-file` 或重建实例恢复；建议在受保护位置另存离线备份（需授权） |
| T-3 | `MYSQL_PWD` 属环境变量传递 | 同用户权限的进程理论上可读取子进程环境；相比"明文进 argv/文件"仍是更优选择，且无磁盘残留。若需更强保证，可改用 `mysql_config_editor` 加密登录路径（会新增 `%APPDATA%\MySQL\.mylogin.cnf`，需另行评估） |
| T-4 | 秘密文件未生成 `.sha256` 旁文件 | 该文件是凭据本体，为其生成散列旁文件无安全收益；完整性以"轮换后 ACL/大小核验 + 启动期指纹校验"保障 |
| T-5 | 脚本瑕疵（格式化崩溃、重复只读调用） | 已在 §5.3 记录；未造成状态变化，但说明脚本未经预演即执行，后续阶段应先在无副作用路径试跑 |

---

## 12. 状态汇总

| 检查项 | 状态 |
|---|---|
| 基线（容器/实例/账户/库表） | PASS |
| 口令轮换（root 两行 + app 一行） | PASS |
| 新口令认证（2/2） | PASS |
| 旧口令失效（2/2，均为 1045） | PASS |
| 用户名 / Host / 插件未变 | PASS |
| 权限未变（逐条比对） | PASS |
| UUID / 库表 / Flyway 状态未变 | PASS |
| 容器未重启（ID、RestartCount、StartedAt） | PASS |
| 秘密文件 ACL / 大小 / 原子写入 | PASS |
| 仓库无凭据副本 | PASS |
| 冻结项（Compose / ADR / V1–V18 / mode） | PASS |
| Git 未提交 | PASS |

**总体：PASS**（无 FAIL / ERROR / SKIPPED / BLOCKED / NOT_RUN）

---

## 13. 报告校验值

自引用文件无法在正文内自证哈希，校验值记录于同名旁文件：

`docs/reports/E.19-B1-R3-test-mysql-credential-rotation.md.sha256`

---

## 14. 停止确认

E.19-B1-R3 已完成并**停止**。未进入 E.19-B2，未执行 V1–V18/Flyway/夹具/JDBC 测试。等待人工验收与下一阶段单独授权。

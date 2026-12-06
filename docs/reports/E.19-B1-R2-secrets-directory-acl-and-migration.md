# E.19-B1-R2 仓库外秘密目录与凭据文件迁移

- 阶段：E.19-B1-R2
- 执行时间：2026-12-03 18:16–18:22（CST）
- 授权依据：用户正式授权（创建仓库外秘密目录、设置最小 ACL、迁移 `.env.test`、核验完整性、更新必要的本地忽略/文档）
- 报告：`docs/reports/E.19-B1-R2-secrets-directory-acl-and-migration.md`

> **凭据零暴露**：本报告、终端输出、日志中均未出现 `.env.test` 的任何明文内容。口令仅在两个环节被程序读取（`Get-FileHash` 与 `docker compose` 插值），二者均不输出内容。

---

## 1. 授权范围与实际执行

**授权允许**：仓库外秘密目录创建、最小权限 ACL、`.env.test` 迁移、ACL/完整性核验、必要时更新忽略规则或文档。

**实际执行**：
1. 迁移前基线（仓库根、源文件元数据/哈希/ACL、目标不存在、Git、容器只读状态）
2. 解析真实 `LOCALAPPDATA` → 创建 `JobPilot\secrets`
3. 对 `JobPilot` 与 `secrets` 两级目录**阻断继承 + 仅授 3 个预期主体**
4. 回读 ACL、探针文件读写自检
5. `Copy-Item` 迁移 → SHA-256/大小比对 → 目标文件 ACL 核验
6. 四项前置条件全满足后**删除仓库内源文件**
7. 仓库残留检查、`.gitignore` 检查
8. `docker compose --env-file <新路径> config` **静态**兼容性验证（未启动）
9. 本报告

**未执行**：改 MySQL 密码、任何 SQL、启停/重启容器、删建库/容器/卷/网络、Flyway/V1–V18/夹具/JDBC 测试、改业务代码或默认 Compose、连 3307、Git commit/push、修改 `.gitignore`（无需改，见 §7）。

---

## 2. 迁移前基线

| 项 | 值 |
|---|---|
| 仓库根（`git rev-parse --show-toplevel`） | `E:/WorkBuddy/JobPilot AI/jobpilot` |
| 源文件 | `E:\WorkBuddy\JobPilot AI\jobpilot\.env.test`（存在） |
| 源文件大小 | **472 字节** |
| 源文件创建/修改（UTC） | `2026-12-03T10:06:45Z` / `2026-12-03T10:06:45Z` |
| **源文件 SHA-256** | `015568C317097572F4B20CBEB4DFC2A51D1761EDCC0BC6BB6051CEE489EF9352` |
| 源文件 Owner | `SYM\22530` |
| 源文件 ACL | `AreAccessRulesProtected=False`；4 条**继承** ACE：Administrators F、SYSTEM F、**Authenticated Users Modify**、**Users ReadAndExecute**（即 E.19-B1-R1 判定的 FAIL 状态） |
| 当前登录用户 | `SYM\22530` |
| **当前用户 SID** | `S-1-5-21-4228134096-2889627101-1659833912-1001` |
| `%LOCALAPPDATA%`（实测解析） | `C:\Users\22530\AppData\Local`（**未假设路径**，由 `$env:LOCALAPPDATA` 取得） |
| 目标目录 | `C:\Users\22530\AppData\Local\JobPilot\secrets` |
| 目标目录 / 同名文件迁移前 | **均不存在**（`Test-Path` = False） → 无冲突、无覆盖 |
| Git | `main`，**0 commits**，未跟踪 579 |
| 测试容器 | `jobpilot-mysql-test` Up 8 分钟 healthy（**仅查询，未操作**） |
| 本阶段是否连库 | **否**（未调用任何 MySQL 客户端） |

**父目录 ACL 预检**（`C:\Users\22530\AppData\Local`）：仅 `SYSTEM F`、`Administrators F`、`sym\22530 F`（+1 条 AppContainer SID 的 ExecuteFile），**不含 Users / Authenticated Users**。即便如此，仍按 §四 要求对自建目录**显式阻断继承**，不依赖父目录现状。

---

## 3. 目录创建与 ACL 设置

### 3.1 实际命令

```powershell
$base    = Join-Path $env:LOCALAPPDATA 'JobPilot'
$secrets = Join-Path $base 'secrets'
New-Item -ItemType Directory -Path $base -Force
icacls "$base" /inheritance:r /grant:r "SYM\22530:(OI)(CI)F" "NT AUTHORITY\SYSTEM:(OI)(CI)F" "BUILTIN\Administrators:(OI)(CI)F"
New-Item -ItemType Directory -Path $secrets -Force
icacls "$secrets" /inheritance:r /grant:r "SYM\22530:(OI)(CI)F" "NT AUTHORITY\SYSTEM:(OI)(CI)F" "BUILTIN\Administrators:(OI)(CI)F"
```

| 命令 | 退出码 | 输出摘要 |
|---|---|---|
| `New-Item ... JobPilot` | 0 | `created base` |
| `icacls JobPilot /inheritance:r /grant:r ...` | **0** | `已成功处理 1 个文件; 处理 0 个文件时失败` |
| `New-Item ... secrets` | 0 | `created secrets` |
| `icacls secrets /inheritance:r /grant:r ...` | **0** | `已成功处理 1 个文件; 处理 0 个文件时失败` |
| 探针文件 `Set-Content` / `Remove-Item` | OK / OK | 证明当前用户仍可创建与删除（**未锁定自己**），探针文件已删除、不含任何凭据 |

**未使用 DENY ACE**：通过"阻断继承 + 只授予 3 个主体"实现最小权限，`bad_principals_present=0`。

### 3.2 目录 ACL 回读（逐条）

**`C:\Users\22530\AppData\Local\JobPilot`**

| IdentityReference | 权限 | 类型 | 继承 | InheritanceFlags | PropagationFlags |
|---|---|---|---|---|---|
| `NT AUTHORITY\SYSTEM` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit | None |
| `BUILTIN\Administrators` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit | None |
| `SYM\22530` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit | None |

`Owner=SYM\22530`、`AreAccessRulesProtected=True`、ACE 数 3、**无 Users/Authenticated Users/Everyone**。

**`C:\Users\22530\AppData\Local\JobPilot\secrets`**

| IdentityReference | 权限 | 类型 | 继承 | InheritanceFlags |
|---|---|---|---|---|
| `NT AUTHORITY\SYSTEM` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit |
| `BUILTIN\Administrators` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit |
| `SYM\22530` | FullControl | Allow | False（显式） | ContainerInherit, ObjectInherit |

`Owner=SYM\22530`、`AreAccessRulesProtected=True`、ACE 数 3、**无 Users/Authenticated Users/Everyone**。

> 说明：`secrets` 同样显式 `/inheritance:r`，而非依赖父目录保护——这样即使将来有人给 `JobPilot` 加宽松 ACE，也不会自动下发到 `secrets`。

---

## 4. 文件迁移与完整性核验

| 步骤 | 命令 | 结果 |
|---|---|---|
| 复制 | `Copy-Item -LiteralPath <源> -Destination <目标> -Force` | 目标存在 = True |
| 源哈希 | `Get-FileHash -Algorithm SHA256` | `015568C317097572F4B20CBEB4DFC2A51D1761EDCC0BC6BB6051CEE489EF9352` |
| 目标哈希 | 同上 | `015568C317097572F4B20CBEB4DFC2A51D1761EDCC0BC6BB6051CEE489EF9352` |
| 哈希一致 | 字符串比较 | **True** |
| 大小 | `Get-Item .Length` | 源 472 / 目标 472 → **一致** |

**复制方式安全说明**：`Copy-Item` 为文件级复制，不经命令行参数传递口令、不回显内容、不写脚本/历史；全程只有哈希与长度被打印。

### 4.1 目标文件 ACL（逐条）

| IdentityReference | 权限 | 类型 | 继承 |
|---|---|---|---|
| `BUILTIN\Administrators` | FullControl | Allow | **True**（继承自 `secrets`） |
| `NT AUTHORITY\SYSTEM` | FullControl | Allow | **True** |
| `SYM\22530` | FullControl | Allow | **True** |

`Owner=SYM\22530`、ACE 数 3、`bad=0`（无 Users / Authenticated Users / Everyone）。

> 文件自身 `AreAccessRulesProtected=False` 属预期：它继承自**已被阻断且已收紧**的父目录 `secrets`，因此有效权限仍是"仅 3 个预期主体"。这比"文件也显式保护"更利于后续轮换口令时直接覆写。

---

## 5. 源文件删除（四项前置条件核验后执行）

| 前置条件 | 结果 |
|---|---|
| 目标文件存在 | True |
| SHA-256 完全一致 | True |
| 目标 ACL 核验通过 | True（仅 3 个预期主体） |
| 文件大小一致 | True（472 = 472） |

`precheck_all_ok=True` → `Remove-Item -LiteralPath <源> -Force` → `deleted=yes`
删除后：`src_exists_after=False`、`tgt_exists_after=True`。

**无长期双副本**：明文副本只在新位置保留 1 份；复制期间短暂并存属必要过渡，且核验在删除前完成。

---

## 6. 仓库残留检查

| 检查 | 命令 | 结果 |
|---|---|---|
| 仓库内 `.env.test` | `ls -la .env.test` | **不存在（已删除）** |
| 全仓同名文件 | `find . -name ".env.test"` | **无结果** |
| 仓库内 `.env*` 现存 | `ls -a \| grep ^\.env` | `.env`（开发用，既有）、`.env.example`（模板） |
| `.env.test.example` | 检查存在性 | **不存在**（本阶段未创建；如需，应只含占位符） |
| `.gitignore` 是否仍忽略 | `git check-ignore -v .env.test` | **命中**：`.gitignore:8:.env.*` |
| `git status` 是否列出真实凭据 | `git status --porcelain -uall \| grep -i env.test` | **未列出任何凭据文件**（仅命中两份报告的**文件名**，无凭据内容） |

`.gitignore` **未修改**（现有 `.env.*` 规则已覆盖，无需变更）：SHA-256 `675435cc0ab1bb023b46039bf2c1a3e32c37b4f1e9c542e2d817d60139955521`。
`.env`（开发库凭据，属既有资产，本阶段未触碰）：`374c927f79d80b3b…`；`.env.example`：`665049b5ec5104d8…`。

> 说明：凭据已不在仓库内，`.gitignore` 规则变为"冗余但有益"（防止未来误把文件放回仓库）。无需修改，故本阶段未产生 `.gitignore` diff。

---

## 7. Compose 配置兼容性（仅静态检查，未启动）

`docker-compose.test.yml` 未做任何修改（哈希仍为 `aa4a17bf1d72b5ff…`）。

| # | 命令 | 退出码 | 结果 |
|---|---|---|---|
| ① | `docker compose -f docker-compose.test.yml --env-file "C:/Users/22530/AppData/Local/JobPilot/secrets/.env.test" config --services` | **0** | `mysql-test`（可解析，凭据从仓库外注入成功） |
| ② | `docker compose -f docker-compose.test.yml config --services`（**不给** env-file） | **1** | `TEST_MYSQL_PASSWORD/ROOT_PASSWORD/USER is required` → **无静默回退**，fail-fast 仍有效 |
| ③ | 同上 ① 但 `config --format json` 后结构化提取（口令掩码） | 0 | `MYSQL_DATABASE=jobpilot_test`、`MYSQL_USER=jobpilot_test`、`MYSQL_ROOT_PASSWORD=<set len=32>`、`MYSQL_PASSWORD=<set len=32>`、`TZ=UTC`、`ports: 3308→3306`、`volumes: test_mysql_data`、`networks: jobpilot-test-net` |

**结论**：现有 Compose **无需修改**即可使用仓库外凭据路径——只需在命令行显式给绝对路径的 `--env-file`。E.19-B2 的启动/测试命令应改为（**本阶段未执行**）：

```bash
docker compose -f docker-compose.test.yml \
  --env-file "C:/Users/22530/AppData/Local/JobPilot/secrets/.env.test" \
  -p jobpilot-test up -d mysql-test
```

---

## 8. 验收标准逐项判定（§九）

| # | 标准 | 判定 | 依据 |
|---|---|---|---|
| 1 | 目标秘密目录位于仓库之外 | **PASS** | `C:\Users\22530\AppData\Local\JobPilot\secrets`，与 `E:\WorkBuddy\JobPilot AI\jobpilot` 不同盘/不同树 |
| 2 | 目录 ACL 不允许普通 Users / Authenticated Users | **PASS** | 两级目录 `bad_principals_present=0`，ACE 仅 SYSTEM/Administrators/当前用户 |
| 3 | 文件 ACL 不允许普通 Users / Authenticated Users 读写 | **PASS** | 文件 ACL 3 条继承 ACE，`bad=0`，来源父目录已 protected |
| 4 | Owner 与允许主体符合预期 | **PASS** | Owner=`SYM\22530`；主体仅 3 个预期项 |
| 5 | 迁移前后 SHA-256 完全一致 | **PASS** | `015568C3…9352` = `015568C3…9352` |
| 6 | 文件大小一致 | **PASS** | 472 = 472 |
| 7 | 仓库内原 `.env.test` 已删除 | **PASS** | `src_exists_after=False`；全仓 `find` 无结果 |
| 8 | `.gitignore` 仍能忽略 `.env.test` | **PASS** | `git check-ignore -v` 命中第 8 行规则 |
| 9 | 未输出或记录任何明文凭据 | **PASS** | 全程仅哈希/长度/掩码；报告 0 命中 |
| 10 | 未操作 Docker 或数据库 | **PASS** | 仅 `docker ps`/`docker compose config`（读/静态）；未连库、未启停 |

**总判定：PASS（10/10）**

---

## 9. 未执行事项

| 项 | 状态 |
|---|---|
| 修改 MySQL 用户密码 | 未执行 |
| 任何 SQL / Flyway / V1–V18 / 夹具 / JDBC 测试 | 未执行 |
| 启动/停止/重启容器（含 `compose up/down/restart`） | 未执行（仅 `ps` 与 `config`） |
| 删除/重建库、容器、卷、网络 | 未执行 |
| 修改业务代码 / 默认 `docker-compose.yml` / `docker-compose.test.yml` | 未执行（哈希未变） |
| 连接开发库 3307 | 未执行 |
| 修改 `.gitignore` / 文档 | 未执行（无必要） |
| Git commit / push | 未执行（0 commits） |

---

## 10. 遗留风险

| ID | 风险 | 说明 / 建议 |
|---|---|---|
| S-1 | 旧口令可能已在"Users 可读"窗口期被读取 | 该文件自 18:06 创建至 18:20 删除期间，`BUILTIN\Users` 具备读权限。若本机存在其他本地账户，应轮换口令（**本阶段未获授权改密码**） |
| S-2 | 备份/回收站残留 | `Remove-Item` 不进回收站（PowerShell 直接删除）。已用 `find` 全仓确认无残留；未扫描磁盘未分配空间（超出授权） |
| S-3 | `%LOCALAPPDATA%` 位于系统盘，随用户配置文件漫游/备份策略可能被复制 | 若启用 OneDrive 同步 `AppData`（默认不同步），需另行评估 |
| S-4 | 报告文件本身记录了绝对路径 | 路径不含凭据；如需更严格脱敏可后续处理 |
| S-5 | E.19-B2 必须显式使用新路径的 `--env-file` | 若沿用旧的相对路径 `.env.test`，compose 会因变量缺失而 **exit=1**（已实测），不会静默用错凭据——属安全失败而非风险 |

---

## 11. 命令与退出码汇总

| 命令 | 退出码 |
|---|---|
| `git rev-parse --show-toplevel` | 0 |
| `git check-ignore -v .env.test` | 0（命中） |
| `Test-Path` / `Get-Item` / `Get-FileHash` / `Get-Acl` | 均成功（cmdlet，无 `$LASTEXITCODE`） |
| `New-Item -ItemType Directory`（×2） | 0 |
| `icacls /inheritance:r /grant:r`（×2） | **0**（"已成功处理 1 个文件"） |
| `Copy-Item` | 成功（目标存在 = True） |
| `Remove-Item`（源文件） | 成功（`deleted=yes`） |
| `docker compose ... --env-file <新路径> config --services` | **0** |
| `docker compose ... config --services`（无 env-file） | **1**（预期 fail-fast） |

---

## 12. 报告校验值

自引用文件无法在正文内自证哈希，校验值记录于同名旁文件：

`docs/reports/E.19-B1-R2-secrets-directory-acl-and-migration.md.sha256`

---

## 13. 停止确认

E.19-B1-R2 已完成并**停止**。未改 MySQL 密码、未连库、未重启容器、未执行 E.19-B2、未 commit。等待人工验收。

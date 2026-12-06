# E.19-B1-R1 `.env.test` NTFS ACL 只读安全检查

- 阶段：E.19-B1-R1
- 执行时间：2026-12-03 18:12–18:16（CST）
- 检查对象（唯一）：`E:\WorkBuddy\JobPilot AI\jobpilot\.env.test`
- 性质：**只读**。未修改 ACL、未改文件内容、未读取文件内容、未连接数据库、未操作容器、未提交 Git

> 状态口径：PASS = 已执行且通过；FAIL = 已执行且**发现安全问题**；ERROR = 查询失败/权限不足；BLOCKED = 文件不存在或路径无法确认；NOT_RUN = 未执行。

---

## 1. 结论（先行）

**总体判定：FAIL**

ACL 查询本身成功（不是 ERROR），但**文件持有明文凭据，却对本机所有普通用户可读、对任意已认证用户可写**：

| 主体 | 权限 | 性质 |
|---|---|---|
| `BUILTIN\Users` | `ReadAndExecute, Synchronize` | **普通用户可读 → 凭据可被同机任意用户读取** |
| `NT AUTHORITY\Authenticated Users` | `Modify, Synchronize` | **任意已认证用户可改写/替换凭据文件** |
| `BUILTIN\Administrators` | `FullControl` | 预期（管理员） |
| `NT AUTHORITY\SYSTEM` | `FullControl` | 预期（系统） |

这 4 条 ACE **全部是继承来的**（`IsInherited=True`），文件级继承**未被阻断**（`AreAccessRulesProtected=False`）。

---

## 2. 路径与文件元数据

| 项 | 值 |
|---|---|
| 仓库根（`git rev-parse --show-toplevel`） | `E:/WorkBuddy/JobPilot AI/jobpilot` |
| 目标文件绝对路径 | `E:\WorkBuddy\JobPilot AI\jobpilot\.env.test` |
| 是否存在 | 是 |
| 大小 | **472 字节** |
| 创建时间（UTC） | `2026-12-03T10:06:45Z` |
| 最后修改时间（UTC） | `2026-12-03T10:06:45Z` |
| 属性 | `Archive`（非 Hidden / 非 ReadOnly / 非 System） |

---

## 3. 检查命令与执行结果

| # | 命令 | 结果 |
|---|---|---|
| 1 | `git rev-parse --show-toplevel`（Git Bash） | exit **0**，输出 `E:/WorkBuddy/JobPilot AI/jobpilot` |
| 2 | `Test-Path -LiteralPath $p` / `Get-Item -LiteralPath $p -Force` | 返回 True 与文件对象；**无异常** |
| 3 | `Get-Acl -LiteralPath $p -ErrorAction Stop` | **GETACL_STATUS: OK**（cmdlet 无 `$LASTEXITCODE`；`catch` 分支未触发，可视为成功） |
| 4 | 遍历 `$acl.Access` 读取逐条 ACE | 4 条，无异常 |
| 5 | 对照读取同级 `docker-compose.yml` 与两级父目录 ACL | 成功（用于判定继承来源） |

**未使用的命令**（按 §二.8 禁止）：`Get-Content`、`type`、`cat`、`Select-String`——全程未读取文件内容，也未做任何字符串匹配。

---

## 4. Owner 与继承状态

| 项 | 值 |
|---|---|
| Owner | `SYM\<当前交互用户>`（本机账户，SID 尾号 `-1001`） |
| Group | `SYM\<当前交互用户>` |
| `AreAccessRulesProtected`（即 AccessRuleProtection） | **False** → **继承未被阻断**，父目录 ACE 会持续下发 |
| `AreAuditRulesProtected` | False |
| 是否存在继承权限 | **是，4/4 条 ACE 全部 `IsInherited=True`** |
| 文件级显式（非继承）ACE | **0 条** |
| SDDL（脱敏） | `O:S-1-5-21-…-1001G:S-1-5-21-…-1001D:(A;ID;FA;;;BA)(A;ID;FA;;;SY)(A;ID;0x1301bf;;;AU)(A;ID;0x1200a9;;;BU)` |

---

## 5. 逐条 ACE（脱敏）

| # | IdentityReference | SID（脱敏） | FileSystemRights | AccessControlType | IsInherited | InheritanceFlags | PropagationFlags |
|---|---|---|---|---|---|---|---|
| 1 | `BUILTIN\Administrators` | `S-1-5-32-544` | `FullControl` | Allow | **True** | None | None |
| 2 | `NT AUTHORITY\SYSTEM` | `S-1-5-18` | `FullControl` | Allow | **True** | None | None |
| 3 | `NT AUTHORITY\Authenticated Users` | `S-1-5-11` | `Modify, Synchronize`（SDDL 掩码 `0x1301bf`） | Allow | **True** | None | None |
| 4 | `BUILTIN\Users` | `S-1-5-32-545` | `ReadAndExecute, Synchronize`（SDDL 掩码 `0x1200a9`） | Allow | **True** | None | None |

`AccessToString` 原文（与上表一致）：

```
BUILTIN\Administrators Allow  FullControl
NT AUTHORITY\SYSTEM Allow  FullControl
NT AUTHORITY\Authenticated Users Allow  Modify, Synchronize
BUILTIN\Users Allow  ReadAndExecute, Synchronize
```

> 说明：`InheritanceFlags=None / PropagationFlags=None` 是**文件上物化后的**取值——继承标志（OI/CI）只存在于父目录的 ACE 上，下发到文件后即为 None。因此"None"不代表"不继承"，实际的继承事实由 `IsInherited=True` 与 `AreAccessRulesProtected=False` 共同确定。

---

## 6. 继承来源（根因）

对照读取结果：

| 路径 | ACE 数 | 与 `.env.test` 的 4 条是否一致 |
|---|---|---|
| `E:\WorkBuddy\JobPilot AI\jobpilot\.env.test`（目标） | 4 | — |
| `E:\WorkBuddy\JobPilot AI\jobpilot\docker-compose.yml`（同级普通文件） | 4 | **完全一致** |
| `E:\WorkBuddy\JobPilot AI\jobpilot`（父目录） | 8 | 前 4 条对应文件的 4 条，另 4 条为目录继承标记（掩码 `268435456`=GENERIC_ALL、`-536805376`、`-1610612736`，即 OI/CI 继承到子对象） |
| `E:\WorkBuddy\JobPilot AI`（祖父目录） | 8 | 同父目录 |

**判定**：`.env.test` 的 ACL **不是本文件特有**，而是 `E:\WorkBuddy\JobPilot AI` 一系的默认继承结果；仓库内**任何**文件（含 `docker-compose.yml`）都具备同等的"Users 可读 / Authenticated Users 可改"。

---

## 7. 风险分析

| ID | 风险 | 影响 | 等级 |
|---|---|---|---|
| A-1 | `BUILTIN\Users` 具备 `ReadAndExecute` | 本机**任意本地用户**可读取 `.env.test`，直接获得测试库 root 与业务账号口令 | **高** |
| A-2 | `NT AUTHORITY\Authenticated Users` 具备 `Modify` | 任意已认证用户可**替换/篡改**该文件（例如把口令改成已知值、或植入错误主机），影响后续测试可信度 | **高** |
| A-3 | 继承未阻断（`AreAccessRulesProtected=False`） | 即使现在手工加 ACE，父目录后续变更仍会下发；无法形成稳定边界 | 中 |
| A-4 | E.19-B1 报告曾记录"`chmod 600` 未生效（644）" | POSIX 模式串在 NTFS 上**不反映真实授权**；以它为安全结论会得出错误判断（本报告已纠正：真实 ACL 为 Users 可读） | 中（认知风险） |
| A-5 | 同级文件同样可读 | 说明这是**仓库级**问题，不只 `.env.test`；若未来在仓库内放其它密钥，同样暴露 | 中 |

**缓解现状（不足以抵消）**：
- `.env.test` 已被 `.gitignore`（第 8 行 `.env.*`）忽略，`git check-ignore -v` 实测命中 → 只能防"误提交"，**不能防本机读取**。
- 文件所在卷为本地磁盘，非共享目录 → 风险限于本机多用户场景；若本机为单人使用，实际暴露面较小，但**不等于 ACL 合规**。

---

## 8. 建议（**仅建议，本阶段未执行任何修改**）

| 优先级 | 建议 | 说明 |
|---|---|---|
| 高 | 对 `.env.test` 阻断继承并只授予当前用户：`icacls "<path>" /inheritance:r /grant:r "<当前用户>:(F)"` | 需单独授权；会改变 ACL，本阶段禁止 |
| 高 | 或把凭据移出仓库（用户目录 + 受保护 ACL / Windows 凭据管理器 / DPAPI），仓库内只留 `.env.test.example` | 从根上消除"仓库目录普遍可读"的暴露面 |
| 中 | 若坚持放在仓库内，至少对 `jobpilot` 目录整体阻断继承（影响面更大，需评估） | 属目录级变更，需明确授权 |
| 低 | 轮换测试口令（当前口令自 18:06 起未变更） | 若认定本机存在他人账户，应视为已泄露 |

---

## 9. 本阶段声明

- **未修改** `.env.test` 的 ACL、Owner、继承标志或任何属性（`Get-Acl` 为只读 cmdlet；未调用 `Set-Acl`/`icacls`/`takeown`）
- **未修改** 文件内容（未 `Get-Content`/`cat`/`type`/`Select-String`，未写入）
- **未输出** 任何明文口令、Token 或密钥（本报告仅含路径、SID、权限枚举与掩码）
- **未连接** 任何 MySQL 实例（未使用 mysql 客户端）
- **未启动/停止/重启** 任何 Docker 容器（测试实例仍为 E.19-B1 结束状态）
- **未执行** SQL / Flyway / 迁移 / JDBC 测试
- **未修改** Compose、`.env.test` 内容或业务代码
- **未 commit / push**（Git 仍 0 commits）

---

## 10. 分级汇总

| 检查项 | 状态 |
|---|---|
| 路径与文件存在性确认 | PASS |
| 文件元数据（大小/时间戳） | PASS |
| `Get-Acl` 查询成功 | PASS |
| Owner / 继承状态读取 | PASS |
| 逐条 ACE 读取 | PASS |
| 不必要主体读取权限判定 | **FAIL**（`BUILTIN\Users` 可读、`Authenticated Users` 可改） |
| ACL 符合"仅预期主体可访问" | **FAIL** |
| 未读内容 / 未改权限 / 未连库 / 未操作容器 | PASS（合规性自证） |

**最终：FAIL** —— 查询链路健康，但文件权限不安全。

---

## 11. 报告校验值

本文件为自引用对象，无法在正文内自证哈希（写入哈希会改变哈希）。校验值记录于同名旁文件：

`docs/reports/E.19-B1-R1-env-test-ntfs-acl.md.sha256`

---

## 12. 停止确认

E.19-B1-R1 已完成并**停止**。未修复任何权限（按 §五：发现不安全只报告与建议）。未进入 E.19-B2。等待人工验收与是否授权"收紧 ACL/迁移凭据"的单独决定。

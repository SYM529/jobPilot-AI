# E.20-J：V19 数据库迁移执行报告

## 最终状态：**PASS**

四阶段全部完成：备份六项验证全过 → 迁移前核验与 E.20-I 证据完全一致 → V19 执行成功（v18 → v19，415ms）→ 结构核验 13 项逐条确认。**V1–V19 全部成功（19/19）**，实例 UUID 未变，V1–V18 记录未动，既有数据零变更。

**未执行**（按授权边界）：`JdbcClaimReviewRepositoryTest`、其他 JDBC 集成测试、`persistence=jdbc` 应用冒烟——全部 NOT_RUN，不计入 PASS。

---

## 一、环境恢复（前置，如实登记）

启动时 Docker Desktop 未运行（跨天关闭）且首次启动尝试被环境问题阻断（wsl.exe 启动失败导致 Linux 引擎不可达，用户侧解除后恢复）。daemon 就绪后：
- 默认 `jobpilot` 项目 4 容器随 Desktop 自动恢复（`unless-stopped` 策略固有行为，Up 状态未触碰）
- `docker start jobpilot-mysql-test`（容器已存在，正常关机退出 Exited(0)，数据卷持久）→ ~6 秒 healthy
- **容器 ID `865b102e5916…` 与 E.19-B1 记录一致**，RestartCount=0

## 二、阶段一：备份 — PASS（六项验证全过）

| 验证项 | 结果 |
|---|---|
| 1. mysqldump exit code | **0**（1s） |
| 2. `Dump completed` 尾标 | ✓ `-- Dump completed on 2026-12-04 16:07:16` |
| 3. CREATE TABLE 数量 | **16**（≥16，即迁移前全部既有表） |
| 4. 文件大小 | **123,317 B** |
| 5. SHA-256 | `5d40e685e44b0615a109da07242ded9b48abead09f4006be5b91652fdfe27fd8`（旁文件 `.sha256` 已存） |
| 6. ACL 与可读性 | 3 条 ACE（SYSTEM / Administrators / 当前用户），**bad=0**（继承 R2 受保护链）；文件可读 |

- 备份路径：`C:\Users\22530\AppData\Local\JobPilot\secrets\backups\E.20-J\pre-v19-jobpilot_test.sql`（仓库外受保护目录）
- 凭据走 `MYSQL_PWD` 环境变量，未进 argv/日志/报告；账户 `jobpilot_test`（非 root）
- 过程记录：首次尝试因 ACL 检查脚本崩溃短路未执行（未产生任何写入），改用 PowerShell Get-Acl 后重跑成功

## 三、阶段二：迁移前只读核验 — PASS（与 E.20-I 证据一致）

| 项 | 实测 |
|---|---|
| 容器 | `jobpilot-mysql-test`（project=jobpilot-test），healthy |
| 端口 | 3308 → 容器 3306 |
| 数据库 | `DATABASE()=jobpilot_test` |
| UUID | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（与 E.19-B1 记录一致） |
| MySQL 版本 | 8.4.13 |
| flyway 历史 | **18 条 / 18 成功 / 0 失败 / max_v=18 / 无 V19 记录**；V1–V18 逐条连续 |
| 表数量 | 16（迁移前基线） |
| V19 文件哈希 | `4cfd635f…`（执行前复核一致） |

**与 E.20-I 历史证据零偏差 → 按授权继续。**

## 四、阶段三：执行 V19 — PASS

执行方式（E.19-B2 模式，脱敏）：

```
MIG_URL=jdbc:mysql://127.0.0.1:3308/jobpilot_test?connectionTimeZone=SERVER&useSSL=false&allowPublicKeyRetrieval=true
MIG_USER=jobpilot_test（非 root；口令经环境变量，不进 argv）
java -cp <项目依赖 classpath + target/classes + 仓库外执行器> Migrate
```

Flyway 日志关键行（脱敏后）：
```
Database: jdbc:mysql://127.0.0.1:3308/jobpilot_test (MySQL 8.4)
Successfully validated 19 migrations
Current version of schema `jobpilot_test`: 18
Migrating schema `jobpilot_test` to version "19 - create claim reviews"
Successfully applied 1 migration to schema `jobpilot_test`, now at version v19 (execution time 00:00.415s)
RESULT=OK success=true executed=1 target=19 elapsedMs=1135
```
- **未启动 Spring Boot、未使用默认 datasource、未连 3306/3307、未用 root、仅执行 V19**（validate 19 = 只补 v19 这一条）
- 无报错，无需进入失败恢复流程

## 五、阶段四：迁移后结构核验 — PASS（13 项逐条）

| # | 核验项 | 实测 |
|---|---|---|
| 1 | V19 成功记录 | `installed_rank=19, version=19, success=1, 415ms` |
| 2 | 当前版本 | max_v = **19** |
| 3 | V1–V18 未变 | `<=18 AND success=1` 计数 = **18** |
| 4 | 原有表仍在 | 表总数 16+2 = **18** |
| 5 | `claim_review_tasks` | 存在，InnoDB / utf8mb4_0900_ai_ci |
| 6 | `claim_review_records` | 存在，InnoDB / utf8mb4_0900_ai_ci |
| 7 | 字段/类型 | 24 列逐一比对 information_schema（tasks 15 + 生成列；records 8），与 DDL 逐字一致；tasks.status default 'pending'、revision default 0、updated_at `ON UPDATE` 均正确 |
| 8 | 生成列 | `active_family` **STORED GENERATED**，表达式 `if(status='pending', claim_family_id, NULL)` |
| 9 | `uk_review_active` | 存在，`(user_id, active_family, application_version_id)` UNIQUE |
| 10 | `uk_record_task_revision` | 存在，`(task_id, revision)` UNIQUE |
| 11 | 两条 CHECK | `chk_review_revision_nonneg (revision>=0)` / `chk_record_revision_positive (revision>=1)` |
| 12 | 外键 | **7 条全部在位**（tasks: user_app / user_app_version / user_claim / user_claim_family / reviewed_by；records: user_task / reviewed_by），列数逐一正确 |
| 13 | 索引完整 | `idx_user_status` / `idx_user_family` / `idx_record_task` + PK + FK 自动索引 |
| 附加 | 实例身份 | UUID 终核未变；容器 RestartCount=0 |

## 六、状态汇总

| 类别 | 项 |
|---|---|
| PASS | 备份六项验证、迁移前核验、V19 执行、结构核验 13 项 |
| FAIL / ERROR | 无 |
| BLOCKED | 无（前次 wsl 阻断已由用户解除） |
| NOT_RUN | JDBC 集成测试（`JdbcClaimReviewRepositoryTest` 5 例等）、`persistence=jdbc` 应用冒烟——**授权边界外，不计 PASS** |
| SKIPPED | 无 |

## 七、环境副作用（如实）

1. Docker Desktop 被启动（执行必需）；默认 `jobpilot` 项目 4 容器随策略自动恢复，未触碰
2. `jobpilot-mysql-test` 被启动（正常关机后的重启，RestartCount=0）
3. 仓库外新增备份文件 2 个（dump + .sha256）
4. **仓库内零文件修改**；0 commits；V1–V18 哈希未动（E.20-I 抽查值仍有效）
5. 前次 wsl 阻断的 Docker Desktop 半启动实例已被干净重启替代

## 八、下一步（均需单独授权）

1. 真实库 JDBC 集成测试（`JdbcClaimReviewRepositoryTest` 5 例，NOT_RUN → 实测）
2. `persistence=jdbc` 应用冒烟（记忆模式默认不变）
3. 前端复核页面真库端到端（依赖 1/2）

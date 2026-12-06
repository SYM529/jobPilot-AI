# E.7-B 报告四 — 数据库备份与恢复方案（待执行授权）

日期：2026-11-29 ｜ 性质：**方案设计，未执行**（未连接数据库、未执行备份/恢复、未创建文件）

## 一、工具与版本

| 项 | 方案 |
|---|---|
| 工具 | 容器内 `mysqldump`（镜像 `mysql:8.4.13` → mysqldump **8.4.13**），与服务端版本一致 |
| 调用方式 | `docker compose exec -T mysql mysqldump ...`（`-T` 关闭 TTY，便于重定向） |
| 为什么不用宿主机 mysqldump | 宿主机版本未知，8.4 客户端与 8.0 客户端在 `--set-gtid-purged`、字符集默认值上行为不同；用同镜像客户端消除版本差异 |

## 二、备份参数（逐项理由）

```bash
docker compose exec -T mysql mysqldump \
  -u root -p"$MYSQL_ROOT_PASSWORD" \
  --single-transaction \
  --routines --triggers --events \
  --set-gtid-purged=OFF \
  --default-character-set=utf8mb4 \
  --no-tablespaces \
  --databases jobpilot
```

| 参数 | 理由 |
|---|---|
| `--single-transaction` | InnoDB 一致性快照，不锁表（本地开发也避免长时间锁） |
| `--routines --triggers --events` | 当前未使用，但带上避免"以后加了却漏备" |
| `--set-gtid-purged=OFF` | 恢复到隔离库/其他实例时避免 GTID 冲突（本地无 GTID，也保持通用） |
| `--default-character-set=utf8mb4` | 与 `--character-set-server=utf8mb4` 一致，防中文/emoji 转义问题 |
| `--no-tablespaces` | 避免非 root 权限下的 PROCESS 权限报错（本地用 root 也保持一致） |
| `--databases jobpilot` | 备份中含 `CREATE DATABASE`，恢复时不依赖手工建库 |

## 三、文件命名与存放

```
backups/db/jobpilot_<YYYYMMDDTHHMMZ>_<phase>.sql.gz
backups/db/jobpilot_<YYYYMMDDTHHMMZ>_<phase>.sql.gz.sha256
```

- `<phase>` 例：`pre-v16`、`post-v15`；
- 目录 `backups/db/` 加入 `.gitignore`（**不得入库**；现有 `.gitignore` 需确认是否已覆盖 `backups/`，若未覆盖则建议追加，属后续小改动）；
- 保留策略（本地）：最近 5 份 + 每次迁移前一份，旧文件手工清理（避免无限增长）。

## 四、完整性校验（三级）

| 级别 | 命令 | 通过标准 |
|---|---|---|
| ① 传输完整性 | `sha256sum jobpilot_*.sql.gz > *.sha256`，恢复前 `sha256sum -c` | 校验通过 |
| ② 压缩完整性 | `gzip -t jobpilot_*.sql.gz` | 无输出（退出码 0） |
| ③ 内容完整性 | 恢复后比对：`SHOW TABLES` 数量、关键表行数、`flyway_schema_history` 行数 | 与备份前快照一致（见 §五 基线表） |

**备份前基线**（每次备份时记录到同名 `.manifest.txt`）：
```sql
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='jobpilot';
SELECT version, COUNT(*) FROM flyway_schema_history GROUP BY version;  -- 若已引入 Flyway
SELECT COUNT(*) FROM users; SELECT COUNT(*) FROM applications;         -- 抽样
```

## 五、恢复到隔离库（不覆盖原库）

```bash
# 1) 建隔离库（不触碰 jobpilot）
docker compose exec -T mysql mysql -u root -p"$MYSQL_ROOT_PASSWORD" \
  -e "CREATE DATABASE IF NOT EXISTS jobpilot_restore_20261129 CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

# 2) 恢复（--databases 备份会带 CREATE DATABASE/USE，需改写库名或用 --one-database 指定）
zcat backups/db/jobpilot_20261129T0900Z_pre-v16.sql.gz \
  | docker compose exec -T mysql mysql -u root -p"$MYSQL_ROOT_PASSWORD" jobpilot_restore_20261129

# 3) 校验
docker compose exec -T mysql mysql -u root -p"$MYSQL_ROOT_PASSWORD" \
  -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='jobpilot_restore_20261129';"
```

> 注意：`--databases` 备份内含 `CREATE DATABASE jobpilot` / `USE jobpilot`。恢复到隔离库时**必须**去掉这两行（`sed`）或改用"逐库导出（不带 `--databases`）+ 指定目标库"的方式。**推荐后者**：备份时用 `mysqldump ... jobpilot > file`（不带 `--databases`），恢复时显式指定目标库，天然隔离。

## 六、恢复验证步骤（可判定通过/失败）

| # | 步骤 | 期望 |
|---|---|---|
| 1 | `sha256sum -c` + `gzip -t` | 全部 OK |
| 2 | 恢复到 `jobpilot_restore_*` | 退出码 0、无 ERROR |
| 3 | 表数量与 §四 基线一致 | 相等 |
| 4 | 关键表行数与基线一致（`users/applications/claims/claim_evidence`） | 相等 |
| 5 | `flyway_schema_history` 行数与备份前一致 | 相等（引入 Flyway 后） |
| 6 | 字符集/时区抽检：`SHOW VARIABLES LIKE 'character_set_database'` = utf8mb4；`SELECT @@session.time_zone` = `+00:00` | 一致 |
| 7 | 抽样业务查询（如 `SELECT id,status FROM applications LIMIT 5`） | 可读、无乱码 |
| 8 | 清理：`DROP DATABASE jobpilot_restore_*`（验证完成后） | 成功 |

## 七、与迁移/启动的时序要求（重要）

加入 Flyway 后 **应用启动会自动执行迁移**（`spring.flyway.enabled` 默认 true）。因此联调时序必须是：

```
备份 → 校验 → （可选）恢复到隔离库演练 → 应用启动（Flyway 迁移）→ 核对 schema_history → 启动冒烟
```

**绝不允许**在无备份的情况下首次启动应用（等于无回滚点建表）。

## 八、风险与待决

| # | 风险/待决 | 说明 |
|---|---|---|
| 1 | **`backups/` 未被 `.gitignore` 覆盖（已核验：`grep backups .gitignore` 无结果，100 行）** | 当前 8 个源码备份目录已是 untracked；一旦 `git add .` 会全部入库，未来 DB dump（含真实数据）同样会入库。**最小修复：`.gitignore` 追加 `backups/`（一行）**——本阶段只读，未执行 |
| 2 | 密码通过 `-p"$VAR"` 传递会在进程列表可见（本地可接受） | 生产禁用；本地可用 `MYSQL_PWD` 或 `--defaults-extra-file` |
| 3 | 迁移前的空库备份"看起来无用" | 仍要执行：验证备份链路本身可用（否则真出问题时才发现备份是坏的） |
| 4 | 隔离库命名冲突 | 用时间戳后缀；验证后立即 DROP |

## 九、结论

| 项 | 状态 |
|---|---|
| 工具与参数方案 | **PASS（设计完成）** |
| 命名/存放/校验/恢复/验证流程 | **PASS（设计完成）** |
| 实际执行备份 | **NOT_RUN**（本阶段禁止连接数据库/启 Docker） |
| 实际恢复演练 | **NOT_RUN**（同上） |
| 备份目录 gitignore 覆盖确认 | **FAIL**：`backups/` **未**被忽略（已核验 `.gitignore` 100 行无 `backups`）；建议授权后追加一行 `backups/` |

**执行前置**：① 用户授权启动 Docker 与连接数据库；② 确认 `backups/db/` 已被 gitignore；③ 迁移机制裁决（Flyway 依赖）已完成。

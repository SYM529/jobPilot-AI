# E.22-A-R3c 真实 MySQL 验证报告（V1/V2/V3/V4/V7）

> 日期：2026-12-06
> 依据：`docs/design/E.22-A-R3b-server-idempotency-v20.md`、`...-addendum.md`、
> `docs/design/E.22-A-R3c-decisions.md`、`docs/reports/E.22-A-R3c-preflight.md`
> 范围：仅数据库层验证；未创建 V20 生产迁移、未修改生产/测试代码、未实现 rotationKey。

---

## 1. 结论摘要

| 项 | 结果 |
|---|---|
| V1 `FOR SHARE` 当前读可见性 | **PASS** |
| V2 新 family 外键与 `fk_session_prev` 兼容 | **PASS** |
| V3 V20 回填结果与基线不变性 | **PASS**（零偏差） |
| V4 `ALTER TABLE ADD FOREIGN KEY` 锁行为 | **PASS**（实测阻塞并发 DML） |
| V7 清理与回放并发 | **PASS**（互斥；回放不可见即回落 40901） |
| V5 / V6 / V8 | **NOT_RUN**：依赖 R3d/R3e 的实现 |
| 死锁 | 全程 0 |

本阶段证明：**R3b 设计所依赖的 MySQL 语义成立**。所有验证在独立草稿库
`jobpilot_r3c` 完成，结束后已删除；`jobpilot_test` 数据与表数量未被改变。

---

## 2. 授权与执行边界

| 授权项 | 执行情况 |
|---|---|
| 启动 Docker / MySQL 测试实例 | 已执行：`docker start jobpilot-mysql-test`，healthy |
| 连接 `127.0.0.1:3308 / jobpilot_test` | 已执行（只读统计 + V1 临时表，表已删除） |
| 测试数据写入与清理 | 已执行（仅草稿库；按探针清单定向清理） |
| 创建独立测试 schema | 已执行：`jobpilot_r3c`（验证后 DROP） |
| 启动两个应用实例 | **未执行**（V5 需要，但实现尚未完成） |

**未做**：未创建 `V20__*.sql`，未改 `server/src`，未改前端，未改 V1–V19，
未执行 Git commit。

---

## 3. 环境与基线

| 项 | 实测值 |
|---|---|
| MySQL | `8.4.13` |
| `@@server_uuid` | `48ec1b92-ef01-11f1-9a32-562d3f6e4e06`（与 E.19-B1 登记一致） |
| 容器内端口 | `3306`（宿主 `3308`） |
| `@@hostname` | `865b102e5916` |
| `jobpilot_test` Flyway | V1–V19，`flyway_schema_history` 19 行 |
| `jobpilot_test` 表数 | 18（17 业务表 + Flyway 历史） |
| `users` | 198 |
| `user_sessions` | 45 行 / 35 个 `family_id` / 25 个未撤销 |
| V20 两表 | 不存在（符合预期） |

凭据来自 `%LOCALAPPDATA%\JobPilot\secrets\.env.test`（未在报告中记录明文）。

---

## 4. 验证方法

1. **草稿库重放**：`CREATE DATABASE jobpilot_r3c` → 按 `V1…V19` 顺序执行迁移文件
   （`sort -V`）→ 从 `jobpilot_test` 复制 `users` 与 `user_sessions`
   （复制会话内临时 `FOREIGN_KEY_CHECKS=0`，仅草稿库）。
2. **V20 草稿结构**：按 R3b §3.1 / D1 / D2 建 `refresh_families` 与
   `refresh_rotation_journal`；`rotation_key_hash` 可空，`key_version VARCHAR(32) ascii_bin NOT NULL`。
3. **V3 回填**：逐字采用 addendum Q6 的回填 SQL（只增不改）。
4. **V4/V2/V7**：临时 JDBC 探针（Java 17 + mysql-connector-j 9.7.0），
   仅连接 `jobpilot_r3c`；探针文件位于系统临时目录，验证后删除。

---

## 5. 逐项结果

### V1：`FOR SHARE` 能否读到另一事务刚提交的行 —— PASS

方法：T2 在 REPEATABLE READ 下先普通 SELECT 建立快照；T1 独立连接插入并提交；
T2 再普通 SELECT 与 `SELECT … FOR SHARE`。

| 观测 | 结果 |
|---|---|
| T2 快照建立 count | 0 |
| T1 插入并提交 | id=1, note=t1 |
| T2 普通 SELECT（旧快照） | **0**（证明快照确实旧） |
| T2 `FOR SHARE`（当前读） | **found=true, note=t1** |

说明：V1 在 `jobpilot_test` 使用临时探针表 `r3c_for_share_probe`，结束时已 DROP；
最终核对表数仍为 18。

### V3：回填结果与基线不变性 —— PASS

| 检查 | 期望 | 实测 |
|---|---|---|
| 回填 family 行数 | = `COUNT(DISTINCT family_id)` | 35 = 35 |
| 无父行 session（LEFT JOIN 空集） | 0 | **0** |
| `rotation_key_hash IS NOT NULL` | 0（迁移前无 key） | **0** |
| `revoked_at` 非空但仍有活跃 session | 0 | **0** |
| 全撤销但 `revoked_at` 为 NULL | 0 | **0** |
| 与 `MIN/MAX` 聚合重算不一致 | 0 | **0** |
| `user_sessions` 校验和（前后） | 不变 | `91079420109` → `91079420109` |
| session 数 / family 数 / 活跃数 | 不变 | 45 / 35 / 25 → 45 / 35 / 25 |
| `MAX(created_at)` | 不变 | `2026-12-03 12:21:07` |

结论：回填覆盖全部 35 个 family（含历史已撤销），**未修改任何 `user_sessions` 行**。

### V4：`ALTER TABLE … ADD FOREIGN KEY` 锁行为 —— PASS

方法：预建 120 个合法 family；4 线程并发向 `user_sessions` 插入（version 0）；
主线程执行 `ALTER TABLE user_sessions ADD CONSTRAINT fk_session_family …`。

| 指标 | 实测 |
|---|---|
| ALTER 总耗时 | **322 ms** |
| ALTER 期间成功插入 | 22 行 |
| 单次插入最大延迟 | **325 ms**（与 ALTER 时长同量级 → 写被阻塞） |
| `fk_session_family` 建成 | 是 |
| 死锁增量 | 0 |

结论：MySQL 8.4 的 `ADD FOREIGN KEY` 会阻塞并发 DML，**不支持 `LOCK=NONE`**；
在 45 行基线上阻塞约 0.3 s。生产窗口需按真实数据量重测（见 §7）。

### V2：新 family 外键与 `fk_session_prev` 兼容 —— PASS

| 用例 | 期望 | 实测 |
|---|---|---|
| 插 family → 插 session(v0) → 插 rotation(v1, `rotated_from_id`=v0) | 全部成功 | **成功** |
| 删除仍有 session 的父 family | 拒绝（1451） | **拒绝** |
| 插入 `rotated_from_id` 不存在（同 user/family） | 拒绝（1452） | **拒绝** |
| 插入 `family_id` 不在 `refresh_families` | 拒绝（1452） | **拒绝** |
| 20 个 family 并发插入 rotation(v1) | 20/20 成功 | **20 成功 / 0 失败** |
| 死锁增量 | 0 | **0** |

结论：两个外键可共存，插入顺序与既有 `fk_session_prev` 不冲突；未观察到死锁。

### V7：清理与回放并发 —— PASS

方法：构造一条已过期 journal 行与一条未过期行；T1 `SELECT … FOR SHARE` 持有过期行；
T2（`innodb_lock_wait_timeout=2`）执行 `DELETE … WHERE expires_at < NOW(3)`；
T1 回滚后 T2 重试删除；再检查未过期行与回放可见性。

| 观测 | 期望 | 实测 |
|---|---|---|
| T2 是否被阻塞 | 是（等待或删除 0 行） | **是，等待 2005 ms 后超时** |
| 释放后删除行数 | 仅过期行 1 行 | **1** |
| 未过期行是否保留 | 是 | **是** |
| 回放 `FOR SHARE` 是否可见 | 否（等价回落 40901） | **否（count=0）** |

结论：清理不会删除正在被回放锁定的过期行；行被删后回放不可见，
服务端应落回既有 40901 语义。

---

## 6. 未执行项

| 项 | 原因 |
|---|---|
| V5 两实例并发（同 token + 同 key） | 需要 `rotationKey` 登录签发、`X-Rotation-Id`、服务端幂等与 V20 生产迁移；均属 R3d/R3e |
| V6 同 token + 不同 key | 同上（需要真实 `/auth/sessions/rotations` 链路） |
| V8 KID / 密文 fail-closed | 同上（需要加密实现与错误映射） |

明确声明：**V5/V6/V8 未运行，不得视为通过**。

---

## 7. 风险与限制

| # | 风险 | 说明 |
|---|---|---|
| 1 | V4 数据量不代表生产 | 草稿库仅 45 行基线；生产 `ALTER` 时长必须按真实行数/IO 重测 |
| 2 | V2 并发规模有限 | 20 路独立 family；同 family 高冲突矩阵留给 R3e 集成测试 |
| 3 | V7 仅 SQL 语义 | “回放不可见”由查询结果代表，HTTP 40901 映射需 R3e 验证 |
| 4 | V1 使用了 `jobpilot_test` 临时表 | 已 DROP；最终核对表数与数据未变 |
| 5 | 测试容器状态 | 本阶段启动后保持运行（`restart: no`，不会自启）；如需停止可显式操作 |
| 6 | 设计假设仍限于 MySQL 8.4.13 | 生产若为其他小版本，锁与 `FOR SHARE` 行为需复测 |

---

## 8. 数据隔离与清理

| 项 | 结果 |
|---|---|
| 草稿库 `jobpilot_r3c` | 验证后 **DROP**（`information_schema` 计数为 0） |
| 探针写入的 session / family | 按 `refresh_token_hash LIKE 'r3c%'` 与创建清单定向删除（64 session / 141 family） |
| `jobpilot_test` | 验证后仍为 **198 用户 / 45 会话 / 35 family / 18 表** |
| 临时探针文件 | 系统临时目录，验证后已删除 |
| 生产迁移文件 | 仍 V1–V19，**无 V20** |

---

## 9. Git 与工作区

| 项 | 值 |
|---|---|
| 最新提交 | `c718617 test: 统一 JDBC 集成测试跳过策略` |
| R3c 对仓库代码/迁移的改动 | **无** |
| 工作区 | 干净（本报告为新增文档） |

---

## 10. 下一步

1. **R3d**：编写 `V20__*.sql`（两表 + 回填 + FK，按 D1 三步顺序），需单独授权。
2. **R3e**：实现登录签发 `rotationKey`、`X-Rotation-Id`、服务端幂等与加密；
   随后补跑 **V5/V6/V8** 与双实例真实链路。
3. 完成后再跑一次全量回归（含 `q4-unload-race`，期望 exit 3 → 0）。

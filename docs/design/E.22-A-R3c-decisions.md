# E.22-A 正式设计裁决登记（R3c-A）

> **状态：APPROVED（用户已批准）**
> 登记时间：2026-12-05
> 依据：`docs/design/E.22-A-R3b-server-idempotency-v20.md`、`docs/design/E.22-A-R3b-server-idempotency-v20-addendum.md`、
> `docs/reports/E.22-A-R3b-design-review.md`、`docs/reports/E.22-A-R3b-D1-review.md`
> 本文件**只登记裁决**，不构成任何实施授权（见 §4）。

---

## 1. D1：Family 关联与 V20 三步顺序（已批准）

**批准的 V20 执行顺序（不得调整）：**

1. 创建 `refresh_families`。
2. 从现有 `user_sessions` 按 `family_id` 回填全部 family，**包括已撤销的历史 family**。
3. 回填完成后，为 `user_sessions.family_id` 添加外键。

**约束（逐条生效）：**

| # | 约束 |
|---|---|
| D1-1 | **不给 `user_sessions` 增加重复的 `family_id` 列**（V2 已有该列） |
| D1-2 | 登录时**提取现有内联生成的 family UUID**，在同一事务中**先插入 family，再插入 session** |
| D1-3 | 刷新时从 `session.familyId()` 定位 family；**journal 不承担 family 定位职责** |
| D1-4 | 历史 `rotation_key_hash` **允许为 `NULL`** |
| D1-5 | 回填**只增不改**：不覆盖既有数据、不复活已撤销 session |
| D1-6 | family 的 `revoked_at` **仅在该 family 所有 session 均已撤销时**，按既有设计规则计算（取该 family `MAX(revoked_at)`；否则为 NULL） |
| D1-7 | 外键**必须在历史 family 回填完成后**添加 |

**裁决效力**：D1 关闭了 R3b-D1 提出的问题 1/5/6/7，并确定了 V20 的三步不可逆顺序。

---

## 2. D2：密钥版本字段（已批准）

**批准字段定义：**

```sql
key_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
```

**约束（逐条生效）：**

| # | 约束 |
|---|---|
| D2-1 | `key_version` 存储 **KID 字符串**（不是数字枚举） |
| D2-2 | 解密时按记录中的 **KID 精确选择**密钥 |
| D2-3 | **缺少 KID 或找不到对应密钥时必须 500 fail closed**，不得降级成 401 或 409 |
| D2-4 | 旧密钥**至少保留 24 小时**；删除前还必须确认没有仍需该密钥解密的 journal 记录 |
| D2-5 | 密钥**不得**写入数据库、Git 或普通明文配置 |

**由 D2 派生的实现前提**：
- `key_version` 长度 32 足够容纳 `<kid>` 形式（建议 `k1`/`k2` 等短标识，但字段容纳更长）；
- `ascii_bin` 排序规则 ⇒ KID 比较**大小写敏感、按字节**，不得用业务侧 `equalsIgnoreCase` 放宽；
- KID 缺失（NULL）在 `NOT NULL` 下不可能出现于新数据；迁移期若需兼容，必须在写入侧保证非空，**不得**放宽为可空。

---

## 3. 与既有文档的关系

| 文档 | 关系 |
|---|---|
| `E.22-A-R3b-server-idempotency-v20.md` | 保留原样；其 §3.1 的 `key_version SMALLINT` 被 **D2 取代**为 `VARCHAR(32)` |
| `...-addendum.md` | 保留原样；其 §8 待决项"`key_version` 用数字还是 kid 字符串"由 **D2 裁定为 KID 字符串** |
| `E.22-A-R3b-D1-review.md` | 保留原样；其 §6 待批准项 2 已由 D2 关闭 |

**登记后的净变化**：
- `key_version` 类型：`SMALLINT` → `VARCHAR(32) ascii_bin NOT NULL`（D2）；
- V20 三步顺序、`rotation_key_hash NULL`、回填规则、FK 时机：定稿（D1）。

---

## 4. 本裁决**不**授权的事项（必须单独申请）

以下操作**未**因本次批准而获得授权：

| # | 未授权操作 |
|---|---|
| 1 | 创建 `V20__*.sql` 迁移文件 |
| 2 | 执行任何 SQL（含 SELECT、DDL、DML） |
| 3 | 连接 MySQL（含 3308 测试库） |
| 4 | 启动/停止 Docker、容器或应用服务 |
| 5 | 修改后端/前端生产代码或测试代码 |
| 6 | 修改 V1–V19 或 ADR-001/002/003 |
| 7 | Git commit / push |

---

## 5. 后续阶段与本次裁决的对应

| 阶段 | 需要 D1 | 需要 D2 | 额外授权 |
|---|---|---|---|
| R3c（真实 MySQL 验证） | ✅ | ✅ | **需要**（见 `E.22-A-R3c-preflight.md` §6） |
| R3d（V20 文件编写） | ✅ | ✅ | 需要（写迁移文件） |
| R3e（后端实现） | ✅ | ✅ | 需要（改生产代码） |

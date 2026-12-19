# E.24-A 用户自带模型密钥（BYOK）设计方案

> 状态：**设计草案，待评审**。本阶段**未修改任何生产代码**。
> 日期：2026-12-09
> 范围：让每个用户配置并使用自己的 AI 模型服务商密钥，平台不承担 token 成本、不转发他人简历数据到平台密钥。
> 关联：`ADR-002`（会话与密钥）、`E.22-A`（AES-256-GCM 凭据加密先例）、`E.23-A`（T6 语义审查现状）、`docs/api-convention.md`（响应与错误码约定）

---

## 1. 结论

采用 **A 方案：服务端集中保管、按请求注入**。

- 密钥经 AES-256-GCM 加密后落库（每用户每供应商一条），主密钥只来自环境变量；
- Spring 在每次调用 AI 服务前解密，把凭据放进**已被 HMAC 签名的请求体**里，FastAPI 只在本次请求内存中使用，用完即弃、不写日志、不落任何状态；
- 用户没配 key 就**明确拒绝**（`42212`），绝不静默回落到平台密钥；
- 平台密钥能力保留但默认关闭，只用于管理员自测。

一句话取舍：**牺牲一点服务端复杂度，换取"密钥永不出现在浏览器、永不出现在日志"**。这是内测阶段最省钱、最不容易出事的一条路。

---

## 2. 现状与差距

| 环节 | 现状 | BYOK 需要的改动 |
|---|---|---|
| 模型配置 | `ai/app/core/config.py` 全局 `semantic_provider / base_url / api_key / model`，进程启动时 `configure_from_env()` 构造单例 provider | 改为「每请求可覆盖」的 provider 工厂 |
| 调用方 | `LlmSemanticReviewer` 用 `InternalCallSigner` 签 `POST /api/v1/verification/semantic`，请求体只有 `kind/content/facts` | 请求体增加可选 `credential` 对象（同样在签名范围内） |
| 用户身份 | 每个内部调用已带可信 `userId`（HMAC 签名包含 userId） | 直接复用，不需要新传身份 |
| 加密 | `RefreshTokenCipher` 已有 KID 多密钥 + AAD + fail-closed 的成熟写法 | 照抄结构，换 AAD 与表 |
| 用户设置 | `SettingsView.vue` + `MeController` 已有个人设置入口 | 加"AI 模型"区块与 4 个端点 |
| 真实 LLM 通路 | **目前只有 T6 语义审查一条**；事实抽取/材料生成是确定性规则与本地模板 | 本期只接 T6；后续 LLM 功能复用同一份凭据 |

> 重要认知：现在接 BYOK，**能立刻兑现的只有"语义核验用上用户自己的模型"**。生成类能力仍是模板，等真正接入模型后才吃这份凭据。设计必须一次做对，避免后面重复改。

### 2.1 为什么不做“用户把 key 存在浏览器里”

- localStorage 里的 key 对任何 XSS 都是明文，而本站渲染用户上传的简历文本；
- key 会随每个请求出现在前端网络层、浏览器插件、代理日志里；
- 用户换设备就丢，体验差。

### 2.2 为什么不做“AI 服务自己回查用户密钥”

多一次内部往返、多一处凭据落点、多一个故障模式，收益为零。请求体内注入是单向的、无状态的。

---

## 3. 数据模型

### 3.1 新增表 `user_ai_credentials`（Flyway `V23`）

```sql
CREATE TABLE user_ai_credentials (
  id                BIGINT       NOT NULL AUTO_INCREMENT,
  user_id           BIGINT       NOT NULL,
  provider          VARCHAR(32)  NOT NULL,           -- 固定 openai_compatible（预留扩展）
  base_url          VARCHAR(512) NOT NULL,
  model             VARCHAR(128) NOT NULL,
  key_ciphertext    VARBINARY(4096) NOT NULL,        -- AES-256-GCM 密文（含 tag）
  key_iv            VARBINARY(16)   NOT NULL,        -- 12 字节 nonce
  key_version       VARCHAR(32)  NOT NULL,           -- KEK 的 KID
  key_fingerprint   CHAR(64)     NOT NULL,           -- SHA-256(密钥)，仅用于变更检测
  key_hint          VARCHAR(16)  NOT NULL,           -- 仅存末 4 位，用于掩码展示
  status            VARCHAR(16)  NOT NULL DEFAULT 'active',  -- active | invalid
  last_verified_at  DATETIME(3)  NULL,
  created_at        DATETIME(3)  NOT NULL,
  updated_at        DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cred_user_provider (user_id, provider),
  CONSTRAINT fk_cred_user FOREIGN KEY (user_id) REFERENCES users (id),
  CONSTRAINT ck_cred_status CHECK (status IN ('active','invalid'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

设计取舍：

- **不存明文、不存前缀**：`key_hint` 只留末 4 位（`…a1b2`），够用户辨认，泄露也无害；
- **一行一供应商**：唯一键 `(user_id, provider)`，用 upsert 实现"覆盖即轮换"；
- **`key_fingerprint` 不是密钥派生**：SHA-256 单向，只用于判断"是否同一把 key"，避免每次保存都重写密文；
- **不建独立审计表**：复用既有 `action_logs`，只记动作与结果，不记任何密钥片段。

### 3.2 迁移与回滚

- 单表、无历史数据回填、无 FK 加列 → 可在业务低峰期直接执行，锁表时间与 `users` 行数无关；
- 回滚脚本：`DROP TABLE user_ai_credentials`（表内只有密文，丢弃不造成业务数据损失，但用户需重新填 key）。

---

## 4. 密钥管理

### 4.1 主密钥（KEK）规格

| 项 | 规定 |
|---|---|
| 来源 | 仅环境变量：`APP_AI_CRED_KEK_ACTIVE_KID` + `APP_AI_CRED_KEK_KEYS` |
| 格式 | `kid:base64,...,kid2:base64`，每个 32 字节，与 `APP_AUTH_ROTATION_KEYS` 同构 |
| 入库/入仓/入日志 | **一律禁止** |
| 缺失时 | 若 `APP_AI_BYOK_ENABLED=true` → **启动失败**（fail-closed）；关闭该特性时允许缺失 |
| 轮换 | 新增 KID 并切 `ACTIVE_KID`；旧 KID 至少保留到所有 `key_version` 行都被重写或删除 |

### 4.2 加密细节（复用 `RefreshTokenCipher` 结构）

- `AES/GCM/NoPadding`，256 位密钥，12 字节随机 IV，128 位 tag；
- **AAD = `userId|provider|keyVersion`**：防止把 A 用户的密文搬到 B 用户行；
- 解密失败（未知 KID / tag 校验失败 / AAD 不符）→ 抛 `IllegalStateException`，对外 `50001`，**绝不降级返回空串或平台 key**；
- 类名：`com.jobpilot.ai.credential.AiCredentialCipher`，独立于 `RefreshTokenCipher`（两者 AAD 语义不同，不共用单例）。

### 4.3 明文生命周期

1. 请求进入 `PUT /me/ai-credential`：明文只存在于该请求的 DTO 中；
2. 服务层立即加密，写入后丢弃引用；
3. 调用 AI 时解密一次，构造请求体字节后立即丢弃引用（不放进任何 `Map` 缓存、不放进 MDC、不放进异常消息）；
4. **禁止**：`toString()` 打印、`log.debug` 打印 DTO、异常堆栈带 DTO、审计表存片段。

实现约束：DTO 的 `apiKey` 字段用重写 `toString()` 的包装类型（参考 `SecretStr` 思路），确保日志误用不会泄密。

---

## 5. 接口契约

统一走既有响应包络 `{code, message, data, timestamp, requestId}`；所有端点需登录，**Controller 方法签名不得出现 userId**（沿用项目约定）。

### 5.1 `GET /api/v1/me/ai-credential`

```json
{"configured": true, "provider": "openai_compatible", "baseUrl": "https://api.deepseek.com/v1",
 "model": "deepseek-chat", "keyHint": "…a1b2", "status": "active",
 "lastVerifiedAt": "2026-12-09T12:00:00Z", "updatedAt": "..."}
```

未配置时返回 `configured:false`，其余字段为 `null`（HTTP 200，不是 404——这不是"资源不存在"，而是"尚未设置"）。

### 5.2 `PUT /api/v1/me/ai-credential`

请求：`{provider, baseUrl, model, apiKey}`；`apiKey` 省略时保留原密文（用于只改 model/baseUrl）。

响应：同 5.1 的掩码视图。**永不回显 apiKey**。

### 5.3 `DELETE /api/v1/me/ai-credential`

删除整行。已生成的核验报告不受影响（报告只存结论，不存 key）。

### 5.4 `POST /api/v1/me/ai-credential/test`

请求：`{provider, baseUrl, model, apiKey?}`（支持"保存前先测"；`apiKey` 为空则用已存的）。
内部转调 AI 服务 `POST /api/v1/providers/test`，用同一套 HMAC 签名。

响应：

```json
{"ok": true, "latencyMs": 412, "model": "deepseek-chat", "message": "连接正常"}
```

失败时 `ok:false`，`message` 只给类别化原因（鉴权失败 / 地址不可达 / 模型不存在 / 超时），**不回显 provider 原始错误体**（可能含 key 片段或内部信息）。

### 5.5 新增错误码（追加到 `ApiErrorCode` 末尾，不复用）

| 码 | HTTP | 语义 |
|---|---|---|
| `42212` | 422 | 未配置个人模型密钥，无法执行需要模型的操作 |
| `42213` | 422 | 模型密钥无效（provider 返回 401/403，已标记 invalid） |
| `42214` | 422 | 模型服务地址不被允许（非 https / 内网地址 / 非白名单） |
| `42215` | 422 | 模型连接测试失败（不可达 / 超时 / 模型不存在） |
| `42902` | 429 | 模型连接测试过于频繁 |

> `42212` 用 422 而不是 503：请求合法、服务也正常，只是缺少用户侧前置条件（与 `42207`「没有可生成的事实」同一家族）。前端据此弹"去配置"引导，而不是"服务不可用"。

### 5.6 AI 侧内部端点的业务码

| 码 | 场景 |
|---|---|
| `9003` | 请求与环境中均无 provider 凭据（NOT_CONFIGURED） |
| `9006`（新增） | 请求携带 `credential` 但 provider 鉴权失败（401/403） |
| `9007`（新增） | `credential` 结构非法或 `base_url` 不被允许 |

`9006/9007` 由 Spring 映射为 `42213/42214`，避免把 provider 细节透给前端。

---

## 6. 调用链改造

### 6.1 请求体增加 `credential`（关键设计）

```json
POST /api/v1/verification/semantic
{
  "kind": "resume",
  "content": "...",
  "facts": [{"claimId": "c1", "claimText": "..."}],
  "credential": {
    "provider": "openai_compatible",
    "baseUrl": "https://api.deepseek.com/v1",
    "model": "deepseek-chat",
    "apiKey": "<明文，仅本次请求>"
  }
}
```

- 放在**请求体**而不是请求头：body 已在 HMAC 签名范围内（`SHA256_HEX(body)`），篡改即验签失败；body 也从不进访问日志，比自定义头更不容易被代理落盘；
- FastAPI 侧 `SemanticReviewRequest` 增加 `credential: AiCredential | None`，仍保持 `extra="forbid"`；
- `AiCredential` 用 Pydantic `SecretStr` 承载 `apiKey`，`model_dump()` 默认脱敏；
- 兼容性：不带 `credential` 的老调用仍按环境配置走（用于管理员自测），行为不变。

### 6.2 AI 侧 provider 工厂

新增 `ai/app/services/provider_factory.py`：

```python
def build_provider(credential: AiCredential | None) -> ReviewProvider | None:
    """credential 优先；否则回落 env；两者都没有返回 None（NOT_CONFIGURED）。"""
```

`semantic_reviewer.review(kind, content, facts, credential=None)` 改为每次构造，**不再依赖模块级 `_provider` 单例**；`configure_from_env` 保留仅作默认回退。

日志约束不变：只记 `kind/content_len/facts`，新增字段一律不记。

### 6.3 Spring 侧组件

| 新类 | 职责 |
|---|---|
| `ai/credential/AiCredentialProperties` | 绑定 `APP_AI_BYOK_ENABLED` / KEK / 允许的地址策略 |
| `ai/credential/AiCredentialCipher` | 加密、解密、KID 选择、AAD 组装 |
| `ai/credential/UserAiCredential`（domain） | 行对象，密文字段不提供 getter |
| `ai/credential/AiCredentialRepository` + `JdbcAiCredentialRepository` + `InMemoryAiCredentialRepository` | 双实现，与 `APP_PERSISTENCE_MODE` 一致 |
| `ai/credential/AiCredentialService` | 保存/读取掩码/删除/校验/失效标记，写 `action_logs` |
| `ai/credential/AiCredentialResolver` | 给调用方提供 `Optional<ResolvedCredential>`，未配置即短路 |
| `ai/credential/web/AiCredentialController` | 5 个端点 |
| `ai/credential/AiCredentialTestClient` | 调 AI `/providers/test`，带 HMAC 与独立超时（10s） |

### 6.4 调用点清单（一处都不能漏）

| # | 调用点 | 现状 | 本期处理 |
|---|---|---|---|
| 1 | `LlmSemanticReviewer` → `/verification/semantic` | 唯一真实 LLM 通路 | **接 `credential`**；无 key 时返回 `UNCERTAIN` 且文案为"未配置个人模型密钥" |
| 2 | `AiServiceResumeTextExtractor` → `/documents/extract` | 纯文本提取，无模型 | 不动（无需凭据） |
| 3 | `AiServiceMaterialSelector` → `/generation/materials` | 结构化选择，端点已就绪但 provider 未配 | 预留 `credential` 字段，待生成能力接入时启用 |
| 4 | JD 解析 / 需求抽取 | 确定性规则 | 不动 |
| 5 | 事实抽取（规则基线） | 无模型 | 不动；将来 LLM 抽取复用同一凭据 |

> 结论：本期**实际接线只有 1 处**，其余是"把口子留好"。这是刻意控制的改动面。

### 6.5 平台密钥的默认策略

- `APP_AI_ALLOW_OPERATOR_KEY=false`（默认）：用户请求一律不得携带平台 key；缺失个人 key 直接 `42212`；
- `=true`（仅管理员自测/演示）：允许回落 env provider，并在响应里标注 `modelSource=operator`，前端显著提示"当前使用平台密钥，仅限演示"。

---

## 7. 安全清单（上线前逐条确认）

1. **强制 HTTPS**：`APP_AUTH_COOKIE_SECURE=true`；没有 TLS 就不许开 BYOK——key 在 http 上等于公开。
2. **禁日志**：DTO 重写 `toString`；全局日志脱敏规则覆盖 `apiKey`/`credential`；异常消息不得拼接请求体。
3. **禁回显**：任何端点都不返回明文；`key_hint` 只 4 位。
4. **禁入库明文**：库里只有密文 + IV + KID + 指纹。
5. **SSRF 防护（必须做）**：`baseUrl` 由用户输入，AI 服务会去请求它。
   - 只允许 `https://`（仅本地开发允许 `http://127.0.0.1`）；
   - 拒绝私网/环回/链路本地/云元数据地址（`10.*`、`172.16-31.*`、`192.168.*`、`169.254.*`、`::1` 等）；
   - 拒绝 Docker 服务名（`mysql`、`server`、`ai`）解析结果；
   - **结构性加固**：`ai` 容器不加入 `mysql` 所在网络，SMTP/网关不互通（见 §10）。
6. **测试端点限流**：5 次/分钟/用户（内存滑动窗口即可，单实例内测够用），超限 `42902`。
7. **删除与注销**：`DELETE` 立即删行；用户注销时同事务删行。
8. **备份**：备份只含密文；恢复演练时确认 `key_version` 用到的 KID 仍在环境变量中，否则数据不可解。
9. **审计**：`action_logs` 记 `ai_credential.set / .delete / .test_failed`，不含 key 片段。
10. **成本边界**：用户 key 的账单一律由用户承担；产品文案明确"模型费用由你在服务商侧结算"。

---

## 8. 前端改动（`SettingsView.vue` 新增"AI 模型"区块）

- 表单：供应商（本期固定 `openai_compatible`）、服务地址、模型名、API Key；
- 常用服务商预设（点击填入 baseUrl）：DeepSeek / 智谱 / 阿里百炼 / 月之暗面 / 自定义；
- 两个按钮：**测试连接**（保存前可用）、**保存**；删除需二次确认；
- 状态区：`已配置 · 模型 deepseek-chat · 密钥 …a1b2 · 上次验证 12-09 20:11`；
- 需求侧引导：核验面板在 `42212` 时显示"去配置个人模型密钥"，而不是报"服务异常"；
- 明确文案："密钥仅用于你本人发起请求，加密保存在服务器，不会回显；模型费用在你与服务商之间结算。"

---

## 9. 配置项汇总

| 变量 | 默认 | 说明 |
|---|---|---|
| `APP_AI_BYOK_ENABLED` | `false` | 总开关；开启且缺 KEK → 启动失败 |
| `APP_AI_CRED_KEK_ACTIVE_KID` | 无 | 当前 KID |
| `APP_AI_CRED_KEK_KEYS` | 无 | `kid:base64` 列表 |
| `APP_AI_ALLOW_OPERATOR_KEY` | `false` | 是否允许平台密钥兜底（仅演示） |
| `APP_AI_CRED_TEST_RATE_LIMIT` | `5` | 每分钟测试次数 |
| `JOBPILOT_AI_CRED_ALLOW_HTTP` | `false` | AI 侧是否允许 http（仅本地开发 true） |

---

## 10. 上线相关（与本方案强绑定）

1. **网络分段**：`server` 同时连 `app-net` 与 `db-net`；`ai` 只连 `app-net`；`mysql` 只在 `db-net`。这样即使 SSRF 成功，AI 也摸不到数据库。
2. **TLS**：域名 + Let's Encrypt（或先 IP + 内测 http 且不开 BYOK）。
3. **密钥重置**：生产 KEK 必须是全新随机值，禁止复用开发环境任何密钥。

---

## 11. 分阶段落地

| 阶段 | 内容 | 可独立验收 | 预估 |
|---|---|---|---|
| P0 | `V23` 迁移 + `AiCredentialCipher` + 仓库与内存实现 | 单测：加解密、AAD 错配拒绝、KID 轮换、非 32 字节拒绝 | 1.5 天 |
| P1 | 服务层 + 5 个端点 + 错误码 + SSRF 校验 | 端点测试：未登录 401、越权隔离、掩码不回显、限流 42902 | 1.5 天 |
| P2 | AI 侧 `credential` 字段 + provider 工厂 + `/providers/test` | 单测：带 credential 走用户 key、不带回落 env、非法地址 9007、鉴权失败 9006 | 1 天 |
| P3 | `LlmSemanticReviewer` 接线 + `42212` 文案 | 集成：无 key → UNCERTAIN + 明确原因；有 key → 真实调用成功 | 1 天 |
| P4 | 前端设置页 + 核验引导 | 手工：保存/测试/删除/换模型；刷新后状态正确 | 1.5 天 |
| P5 | 部署：网络分段、KEK 注入、TLS、开关开启 | 冒烟：真实链路一轮 | 1 天 |

合计约 **7–8 个工作日**（不含上线前的其他生产化项）。

---

## 12. 验收标准

1. 用户 A 保存 key 后，只有 A 的请求携带它；B 的请求绝不出现 A 的密文或明文（越权测试覆盖）。
2. 任何接口响应、日志文件、`action_logs` 中检索不到明文 key（用固定测试 key 做全链路检索）。
3. 未配置 key 的用户触发语义审查 → `42212` 或 `UNCERTAIN + 未配置`，绝不静默用平台 key。
4. `key_version` 轮换后旧行仍可解密；删除旧 KID 后旧行解密失败并 `50001`（fail-closed，不返回垃圾）。
5. `baseUrl` 指向 `http://mysql:3306`、`http://10.0.0.1`、`file:///etc/passwd` 一律 `42214`。
6. 保存后 `GET` 仅返回 `…a1b2`；`PUT` 省略 `apiKey` 时密文不变（指纹一致）。
7. 全量回归：后端 1402+ 例保持全绿，AI 176+ 例保持全绿，前端 `npm run build` 通过。

---

## 13. 非目标

- 不做多供应商并存（一人一把 key，换就是覆盖）；
- 不做 key 池/轮询/自动降级；
- 不做"平台免费额度 + 自带 key"混合计费（内测期只会增加复杂度）；
- 不做浏览器端保存 key；
- 不做用户间共享 key。

---

## 14. 风险与回退

| 风险 | 影响 | 缓解 |
|---|---|---|
| 用户填错 key | 核验一直 UNCERTAIN | 保存前强制"测试连接"，失败不允许保存（可跳过，但标 `invalid`） |
| SSRF | AI 容器被当作内网探测器 | §7.5 三层防护 + 网络分段 |
| KEK 丢失 | 所有已存 key 不可解 | KEK 与数据库备份分开保管，轮换前确认旧 KID 保留 |
| 用户不愿填 key | 功能不可用 | 文案引导 + 预设常用服务商；内测期明确"自带 key"是设计而非收费 |
| 改动扩散 | 后续 LLM 功能各自造轮子 | 所有 AI 调用统一走 `AiCredentialResolver`，禁止直连 env provider |

**回退**：`APP_AI_BYOK_ENABLED=false` 即回到"平台密钥/未配置"的旧行为，`V23` 表保留但不再写入；不需要回滚代码。

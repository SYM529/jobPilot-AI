# E.22-A-R3f 前端 rotationKey 接入与 Q-4 闭环报告

> 日期：2026-12-06
> 前序：`E.22-A-R3e-backend-idempotency.md`（服务端幂等，commit `f811e3e`）
> 本阶段：前端接入（commit `aba94f8`）
> 结论：**Q-4（refresh token 并发轮换）前后端闭环，`q4-unload-race` 退出码 3 → 0。**

---

## 1. 结论摘要

| 项 | 结果 |
|---|---|
| 登录保存 rotationKey | **PASS** |
| 轮换发送 `X-Rotation-Id` | **PASS** |
| 登出 / 会话失效清除 rotationKey | **PASS** |
| localStorage 不可用时安全降级 | **PASS** |
| 前端构建与静态回归 | **36/36 PASS** |
| Chrome 行为回归 | **3/3 PASS** |
| **q4-unload-race** | **PASS，exit 0（原 exit 3）** |
| 服务端真实链路（V5/V6/V8） | 已在 R3e 通过，本阶段不重复 |

---

## 2. 本阶段改动

| 文件 | 内容 |
|---|---|
| `web/src/api/rotationKey.ts`（新增） | localStorage 固定键 `jobpilot:rotation.key`；43 字符格式校验；保存/读取/清除；全部 try/catch |
| `web/src/api/auth.ts` | 登录保存 rotationKey；轮换请求带 `X-Rotation-Id`；登出/全部登出/会话失效清除；40103/40104/42202 清除 |
| `web/src/api/sessionRefresh.ts` | 新增 `onFailure` 回调，轮换最终失败时交给调用方判定 |
| `web/src/router/index.ts` | 注释明确 rotationKey 不是凭据 |
| `web/scripts/q4-unload-race.test.mjs` | 页面脚本发送 `X-Rotation-Id`；测试服务模拟 journal 幂等回放 |
| `web/scripts/rotation-key.test.mjs`（新增） | 8 条静态断言，锁住存储/清除/请求头/回放模拟 |

### 2.1 存储格式

```json
{ "v": 1, "key": "<43 字符 base64url>", "email": "<当前账号>", "savedAt": 1765... }
```

- 使用 **localStorage**（不是 sessionStorage）：同源多标签页共享，新标签页才能命中服务端 journal。
- 读取时校验版本与 `[A-Za-z0-9_-]{43}`；损坏/禁用/配额满一律返回 `null`（不带头）。
- rotationKey **不是凭据**：不进入 `Authorization`、URL、日志或埋点；仅在 localStorage 与一个请求头中出现。

### 2.2 生命周期

| 事件 | 行为 |
|---|---|
| 登录成功且响应含 rotationKey | 写入 localStorage（覆盖旧账号值） |
| 登录成功但响应无 rotationKey | 清除旧值（服务端未启用或账号切换） |
| 轮换请求 | 读取有效值则带 `X-Rotation-Id`，否则不带头 |
| 单设备登出 / 全部登出 | 清除 |
| 会话失效 40103 / 重放 40104 / 停用 42202 | 清除 |
| 503 / 网络错误 | **保留**（服务恢复后仍可继续） |
| localStorage 不可用 | try/catch → 不带头 → 退化为既有 409 行为 |

---

## 3. Q-4 闭环证据

### 3.1 前端竞态测试（真实 Chrome，3 轮）

```text
round 1 [A 卸载时请求挂起] B.lock=4 A.resp=10 B.cookie=old B.result=200/0
        race=true 409=false replay=true cookie=new1
round 2 ... 同上
round 3 ... 同上
```

时间线（每轮一致）：

```text
#1 lock-acquired(A) | #2 rotate-request(A) old | #3 rotate-held(A) pending-release
#4 lock-acquired(B) | #5 rotate-request(B) old
#6 rotate-replay(B) old->new1 | #7 rotate-response(B) 200/old->new1
#8 rotate-result(B) 200/0 | #9 lock-released(B) | #10 rotate-response(A) 200/old->new1
```

判定：

```text
[PASS] A. 每轮均在 A 响应前捕获 B 拿锁                     -> 3/3
[PASS] B. B 用旧 cookie + 同 X-Rotation-Id 命中幂等       -> 3/3
[PASS] C1. 对照：A 先完成后 B 用新 cookie 成功             -> 3/3
[PASS] A2. 真实 30ms 延迟下 A 卸载：B 最终 200             -> 3/3
[PASS] D. 完成全部轮次                                     -> 3+3+3
```

结论：A 卸载后锁先释放、B 仍携带旧 cookie，但同一 `X-Rotation-Id` 使服务端返回
**200 + 同一后继 new1**，不再出现 40901；Q-4 的客户端竞态被结构性消除。

### 3.2 服务端真实链路（R3e 已证）

| 用例 | 结果 |
|---|---|
| V5 双实例同 token + 同 key | 两 200、同一 Set-Cookie、journal=1、后继 session=1、两 access token 均可 `/users/me` |
| V6 同 token + 不同 key | 409 40901，family 未撤销，后继 token 仍可用 |
| V8 未知 KID | 500 50001，无 Set-Cookie、无令牌泄漏 |

前后端证据合并：浏览器端负责“带上同一个 key”，服务端负责“用 key + 旧 token 命中 journal 并回放同一后继”。

---

## 4. 回归结果

| 测试 | 结果 |
|---|---|
| `npm run typecheck` | exit 0 |
| `npm run build` | exit 0（1721 modules） |
| `auth-copy` | 10/10 |
| `check-routes` | 8/8 |
| `session-refresh` | 10/10 |
| `rotation-key`（新增） | 8/8 |
| `q4-browser-behavior` | 3/3 |
| `q4-unload-race` | **PASS，exit 0** |

---

## 5. 已知限制

| # | 项 | 说明 |
|---|---|---|
| 1 | 部署未注入密钥 | compose 仍未传 `APP_AUTH_JWT_*` / `APP_AUTH_ROTATION_*`；未配置时登录不返回 rotationKey，前端自动清除并退化为 409 行为。 |
| 2 | 同浏览器多账号 | localStorage 单键，后登录覆盖前者；另一标签页退化为无幂等（不报错、不锁死）。 |
| 3 | localStorage 禁用 | 不带头 → 既有 409 退避；不会伪造成功。 |
| 4 | 超 10s 重放 | 仍按既有安全语义 40104 + 撤销 family（设计明确不放宽）。 |
| 5 | 测试边界 | `q4-unload-race` 使用内置回环服务模拟幂等；真实服务端行为由 R3e 的 V5/V6/V8 真库测试覆盖。 |

---

## 6. Git

| 项 | 值 |
|---|---|
| 本阶段代码提交 | `aba94f8 feat(web): 接入 rotationKey 与 Q-4 幂等回放` |
| 服务端实现提交 | `f811e3e feat(auth): 实现 refresh token 幂等与 rotationKey` |
| 本报告 | `docs/reports/E.22-A-R3f-q4-closure.md`（+ `.sha256`） |

---

## 7. 后续

1. 部署注入：补齐 JWT / rotation 环境变量（compose 与生产）。
2. 可选：对真实后端做一次浏览器端到端（登录 → 刷新 → 卸载竞态），替代内置回环服务的模拟。
3. 可观测性：如需，增加 `rotation_replay_hit` 的指标聚合（日志已存在，值不记录）。

# E.21-A1：修复登录 / 注册页过时提示文案

## 最终状态：**PASS**

两处过时文案（"当前环境尚未部署数据库…会得到 503"）替换为与真实行为一致的表述；表单校验、请求参数、API 路径、认证流程、错误处理**全部未动**。
改动仅 2 行模板文本 + 1 个新增静态回归测试；`vue-tsc` 与 `vite build` 均 exit 0，构建产物中旧文案 0 命中、新文案已生效。

---

## 一、检查结论

| 项 | 结果 |
|---|---|
| 文案位置 | 两处，均在页面卡片**头部副标题**：`LoginView.vue:110`（`span.login-note`）、`RegisterView.vue:115`（`span.register-note`） |
| 显示条件 | **无条件渲染**（`v-if` 均无），即每次进入页面都会展示，属"环境说明"而非错误提示 |
| 实际用途 | 早期阶段（认证未配置、数据库未接入）用来解释"为什么登录/注册一定失败"；E.20-N 已在真实环境验证注册、登录均返回 **201**，该说明已与事实相反 |
| 相关测试 | 前端**没有**组件级单测（无 vitest/jest，`package.json` 无 test 脚本）；`web/scripts/check-routes.test.mjs` 只校验路由脚本，不含文案断言 → **无既有断言依赖该文案**（改文案不会打破现有测试） |
| 其他引用 | `web/src/views/ProfileView.vue:347` 有一行**代码注释**"…/ 503（服务不可用）分开呈现"，是描述页面对 503 的呈现方式，非用户可见文案、与本次结论无关 → 不改（避免扩大范围） |

---

## 二、实施内容

### 2.1 改动（仅 2 行）

```diff
--- LoginView.vue
-          <span class="login-note">当前环境尚未部署数据库与生产密钥，登录会得到 503（服务不可用）</span>
+          <span class="login-note">登录需要后端认证服务就绪；服务暂不可用时会单独提示，不计为密码错误。</span>

--- RegisterView.vue
-          <span class="register-note">当前环境尚未部署数据库，注册会得到 503（服务不可用）</span>
+          <span class="register-note">注册需要后端数据库服务就绪；服务暂不可用时会单独提示，请稍后重试。</span>
```

**为什么这样改（而不是直接删掉）**：
1. 删掉会留下空的"标题 + 副标题"结构，且丢掉"服务不可用与输入无关"这一有用预期管理；
2. 新文案只陈述**前置条件**与**失败时的提示方式**，不声称当前环境状态、不承诺服务可用；
3. 保留 `login-note` / `register-note` 与原有 CSS（12px 次要色），视觉零变化。

### 2.2 明确**未**改动的内容

| 保持原样 | 证据 |
|---|---|
| 503 运行期提示 | LoginView 仍含"认证服务暂时不可用，请稍后重试（这不是密码错误）"及其补充说明；RegisterView 仍含"服务暂时不可用，请稍后重试" |
| 401 / 40902 / 40001 提示 | "邮箱或密码错误"、"该邮箱已被注册"、字段明细渲染均保留 |
| 表单校验 | 邮箱形态、密码 12~128、展示名 ≤64 原样 |
| 请求与流程 | `auth.signIn(...)`、`register(...)` 调用未变；`api/auth.ts` 的 `/auth/sessions`、`/users`、`/auth/sessions/rotations` 未变 |
| 页面结构/样式 | 未顺带重构；`<style scoped>` 未动 |

---

## 三、变更管理

**改动前（Git）**：`main`（HEAD 无 commit 历史，0 commit），工作区 11 项未跟踪（与阶段开始一致）。

| 文件 | 改动前 SHA-256 | 改动后 SHA-256 |
|---|---|---|
| `web/src/views/LoginView.vue` | `de0f5452dbc8e1cce6e98f87b400678efa27314cf05c06fc2a645992ac9be713` | `4b29617c3e214aee22a151b701962176eac8c88c0ea01ff54e2aaf4d51b88428` |
| `web/src/views/RegisterView.vue` | `56b31b104ed437bd6fabfda0a449d91e3fbb008d29faf3dbd85e5ca812f74051` | `f05d3dd8147625137ccfd1e99802ec93b74f94f8111700060a117c48dd641b59` |
| `web/scripts/auth-copy.test.mjs` | 不存在（新增） | `ad9e097d01792ecc34333f31bb42711dfde89c029fd9e97f54b68dee1ac667af` |

**备份**：`backups/E21-A1-20261205T1910Z/LoginView.vue`、`RegisterView.vue`（哈希与上表"改动前"一致，`backups/` 已在 `.gitignore` 中）。

**完整 diff**：见 §二 2.1（两文件各 1 行增、1 行删；`diff -u` 结果仅此两处 hunk）。

**实际写入的文件**：`find web/src web/scripts -newermt "-40 minutes"` → 仅上述 3 个（`19:11`）。
`web/package.json`、`package-lock.json`、`vite.config.ts` 的 mtime 仍为 2026-11-23 → **未新增/变更依赖，未改构建配置**。

---

## 四、测试执行

| # | 命令 | 退出码 | 结果 |
|---|---|---|---|
| 1 | `node scripts/auth-copy.test.mjs` | **0** | **8/8 PASS**（新增静态回归测试，见下） |
| 2 | `npm run typecheck`（`vue-tsc --noEmit`） | **0** | 无类型错误 |
| 3 | `npm run build`（`vue-tsc --noEmit && vite build`） | **0** | `✓ built in 1.90s` |
| 4 | `node scripts/check-routes.test.mjs`（既有前端测试） | **0** | **8/8 PASS**（无回归） |
| 5 | `grep -rn "尚未部署\|503（服务不可用）" web/src` | — | 仅 `ProfileView.vue:347` 的**代码注释**命中；两个页面 0 命中 |
| 6 | 构建产物核对 `dist/assets/*.js` | — | 旧文案 **0 个文件**命中；`LoginView-DJ23Yc8w.js` / `RegisterView-DVRD27zo.js` 命中新文案 |

### 新增测试 `web/scripts/auth-copy.test.mjs`（8 用例）

沿用 `check-routes.test.mjs` 的零依赖约定（纯 `node:fs` + `node:assert`，`SUMMARY` + 退出码 0/1），覆盖：

1. LoginView 不含"尚未部署"/"503（服务不可用）"；
2. RegisterView 同上；
3. `src/` 全量源码递归扫描，不再出现"尚未部署数据库"（防遗漏）；
4. 两页头部新文案存在，且不含"始终可用/永久可用/不会失败"等过度承诺；
5. `login-note` / `register-note` 容器保留；
6. 登录页 503、401 提示与 `auth.signIn(`、`classifyFailure(` 仍在；
7. 注册页 503、40902、密码长度校验与 `register(` 仍在；
8. `api/auth.ts` 的 `/auth/sessions`、`/users`、`/auth/sessions/rotations` 三个端点常量未被改动。

**分类**：PASS **4/4 项检查**（含 8+8 个用例）；FAIL **0**；ERROR **0**；SKIPPED **0**；
**NOT_RUN 1**：浏览器目视确认（本阶段未启动 dev server / 浏览器；已用构建产物字符串命中和静态测试替代，属可复核的等价证据）。

---

## 五、边界遵守

| 禁止项 | 状态 |
|---|---|
| 修改后端认证代码 / JWT / refresh token / Cookie 轮换 | 未触碰（`server/src` 零改动） |
| 修改 API 契约 | 未触碰（`api/auth.ts` 与测试断言锁定） |
| 修改数据库 / Flyway / SQL / V1–V19 / ADR | 未触碰 |
| 修改 `.env.test` | 未触碰 |
| 新增生产依赖 | 未新增（`package.json` mtime 未变；测试用 Node 内置模块） |
| Git commit / push | 未执行（0 commit，11 项未跟踪） |
| 顺带重构 / 扩大范围 | 未做（仅 2 行文案 + 1 个新测试文件） |

---

## 六、结论与遗留

**E.21-A1 完成**：登录页与注册页不再声称"当前环境尚未部署数据库 / 会得到 503"，改为不承诺可用性的准确表述；必要失败提示全部保留；类型检查、生产构建、新旧测试全绿。

**遗留（不在本阶段范围，未处理）**：
- Q-4：`goto` 后立刻 `reload` 导致两次会话恢复抢同一 refresh token（40901 → 回登录页），需产品决策后单独立项；
- `LoginView` 503 补充说明中仍写"（未配置密钥 / 数据库未部署）"，这是**仅在真实 503 时出现**的成因解释，措辞偏旧但不出现在正常路径，按"只改过时提示、不动错误处理"保留；如要一并润色，建议并入 E.21-A2。
- 浏览器目视回归（NOT_RUN）。

**已停止**，等待人工验收。

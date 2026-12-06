# E.21-A3：注册页真实 503 补充说明文案修正

## 1. 最终状态：**PASS**

`RegisterView.vue` 真实 503 分支的补充说明由「这通常意味着后端数据库未部署，与输入无关。」
改为「注册服务当前暂不可用，与你的输入无关；请稍后重试」。仅 1 行模板文本 + 1 组静态回归断言（新增 16 行）。
四条验证命令全部 exit 0，构建产物中旧成因说明 0 命中；503 主提示、40902/40001 提示、表单校验、`register(...)` 调用与错误分类**全部未动**；
LoginView 的 A2 改动**未被触碰**（前后哈希一致）；Q-4 **未处理**。

---

## 2. 只读检查结果

| 项 | 结果 |
|---|---|
| 仓库 / 分支 | `E:/WorkBuddy/JobPilot AI/jobpilot`；分支 `HEAD`（仓库 **0 commit**，无历史分支）；`git status` 11 项未跟踪（与 A2 结束时一致） |
| 旧文案原文 | `这通常意味着后端数据库未部署，与输入无关。` |
| 代码位置 | `web/src/views/RegisterView.vue:184-186`，即 `<el-alert>` 默认插槽内 `<p v-else-if="errorKind === 'unavailable'" class="register-error-line">` 的文本节点 |
| 显示条件 | 仅当 `errorKind === 'unavailable'`；该值只在 `classifyFailure()` 命中 `error.httpStatus === 503` 时赋值（`RegisterView.vue:56-60`）——即**只在真实 503 时出现** |
| 503 主提示 | `RegisterView.vue:59` `errorMessage.value = '服务暂时不可用，请稍后重试'`（本阶段未改） |
| 是否纯静态 | 是。文本节点无插值、无绑定、无 `v-html`；无任何逻辑读取该字符串 |
| 既有测试断言 | `auth-copy.test.mjs` 中与注册页相关的 6 条断言只覆盖：`尚未部署` / `503（服务不可用）` / 头部新提示 / `register-note` 容器 / 503 主提示 / 40902 / 密码校验 / `await register(`；**没有一条锁定这段补充说明** → 修改不会打破既有断言 |
| LoginView A2 是否需改 | **不需要**。A2 的文案（`LoginView.vue:157`）与断言（`auth-copy.test.mjs` 的第 8 例）与本阶段对象不同，保持原样 |

**与报告一致性**：E.21-A2 报告中记录的 RegisterView 遗留位置为 185 行附近、内容为「这通常意味着后端数据库未部署，与输入无关。」，与实际代码逐字一致 → 无需停止，可继续。

---

## 3. 修改前后准确文案

| 位置 | 修改前 | 修改后 |
|---|---|---|
| `RegisterView.vue:185`（`errorKind === 'unavailable'` 分支） | `这通常意味着后端数据库未部署，与输入无关。` | `注册服务当前暂不可用，与你的输入无关；请稍后重试。` |

**为什么这样改**：旧文案把 503 归因为"数据库未部署"这一具体故障；503 也可能来自连接池耗尽、上游依赖不可用、发布窗口等，前端无从判断。
新文案只陈述"当前不可用 + 与输入无关 + 稍后重试"，与主提示「服务暂时不可用，请稍后重试」语义一致，不含成因推断、不承诺恢复时间。

**未改动**（边界要求，diff 可证）：`classifyFailure()` 全部分支、503 主提示、40902「该邮箱已被注册」、40001 字段明细渲染、重复邮箱提示「请换一个邮箱，或直接用该邮箱登录。」、表单校验、`await register(...)`、DOM 元素与 `class="register-error-line"`、`<style scoped>`。

---

## 4. 修改文件清单与完整 diff

| 文件 | 变更 |
|---|---|
| `web/src/views/RegisterView.vue` | 1 行替换（模板文本） |
| `web/scripts/auth-copy.test.mjs` | 新增 1 个 `check(...)`（16 行，含注释）；既有 9 条断言**未改动** |
| `docs/reports/E.21-A3-register-503-copy-fix.md` | 本报告（新增） |

```diff
--- backups/E21-A3-20261205T1928Z/RegisterView.vue
+++ web/src/views/RegisterView.vue
@@ -182,7 +182,7 @@
             请换一个邮箱，或直接用该邮箱登录。
           </p>
           <p v-else-if="errorKind === 'unavailable'" class="register-error-line">
-            这通常意味着后端数据库未部署，与输入无关。
+            注册服务当前暂不可用，与你的输入无关；请稍后重试。
           </p>
         </template>
       </el-alert>

--- backups/E21-A3-20261205T1928Z/auth-copy.test.mjs
+++ web/scripts/auth-copy.test.mjs
@@ -127,6 +127,22 @@
   )
 })

+// E.21-A3：注册页真实 503 路径的补充说明同样不得臆测成因（"后端数据库未部署"），
+// 只陈述"当前暂不可用、与输入无关、稍后重试"，与主提示语义一致。
+check('注册页 503 补充说明不再臆测成因，且语义与主提示一致', () => {
+  assert.ok(!registerSource.includes('数据库未部署'), '仍含"数据库未部署"成因判断')
+  assert.ok(!registerSource.includes('这通常意味着'), '仍保留"通常意味着"式原因推断')
+  assert.ok(
+    registerSource.includes('注册服务当前暂不可用，与你的输入无关；请稍后重试。'),
+    '503 补充说明文案不符预期'
+  )
+  // 主提示（错误分类里赋值的文案）不得被本阶段改动
+  assert.ok(
+    registerSource.includes("errorMessage.value = '服务暂时不可用，请稍后重试'"),
+    '503 主提示被改动'
+  )
+})
+
 check('API 契约常量未被改动（/auth/sessions、/users）', () => {
```

---

## 5. 备份与 SHA-256

**备份目录**：`backups/E21-A3-20261205T1928Z/`（`backups/` 已在 `.gitignore` 中）

| 文件 | 修改前 SHA-256（= 备份哈希） | 修改后 SHA-256 |
|---|---|---|
| `web/src/views/RegisterView.vue` | `f05d3dd8147625137ccfd1e99802ec93b74f94f8111700060a117c48dd641b59` | `c03a6debefc23718ba54103ff632238703a4a5344b81b6d6a33c4b821d6bf694` |
| `web/scripts/auth-copy.test.mjs` | `f02c143a6377324e070c07465c3d76aeaf74bea00519ad80b87d0bdc78249654` | `d68222fc9fced47316bcd2a8ce9964c4270b18c5231a166951d90c7e63ab4a01` |
| `web/src/views/LoginView.vue`（**未修改**） | `c4dba951cdce929d1366884801da86d46bf00a83c6d7c98efe511e3bc599bd9b` | `c4dba951cdce929d1366884801da86d46bf00a83c6d7c98efe511e3bc599bd9b`（**哈希一致 = 零改动**） |

---

## 6. 测试执行（均在 `web/`，未启动后端 / 数据库 / Docker / 浏览器，未发真实 API 请求）

| # | 命令 | 退出码 | 实际结果 |
|---|---|---|---|
| 1 | `node scripts/auth-copy.test.mjs` | **0** | `SUMMARY total=10 pass=10 fail=0`（A2 后 9 例 + 本阶段新增 1 例） |
| 2 | `npm run typecheck`（`vue-tsc --noEmit`） | **0** | 无类型错误 |
| 3 | `npm run build`（`vue-tsc --noEmit && vite build`） | **0** | `✓ built in 1.67s` |
| 4 | `node scripts/check-routes.test.mjs`（既有） | **0** | `SUMMARY total=8 pass=8 fail=0`（无回归） |

新增第 10 例断言链：不含「数据库未部署」「这通常意味着」 → 含新文案原文 → 含 503 主提示赋值原文（防止主提示被顺带改动）。
**既有 9 条断言（含 A2 的登录页断言）未做任何修改**，diff 中无 `-` 行可证。

---

## 7. 源码与构建产物交叉验证

**源码（`web/src`）**

| 检查 | 结果 |
|---|---|
| `grep -rn "数据库未部署\|未配置密钥\|这通常意味着" web/src` | **0 命中**（两页的成因推断均已清除） |
| 注册页 503 主提示 | `RegisterView.vue:59` `errorMessage.value = '服务暂时不可用，请稍后重试'` **仍在** |
| 注册页 40902 提示 | `RegisterView.vue:65` `error.message \|\| '该邮箱已被注册'` **未变** |
| 注册页 40001 字段明细 | `error.code === 40001 && error.details` 分支 **未变** |
| 密码校验 | `RegisterView.vue:38` `密码长度必须在 12~128 字符之间` **未变** |
| 注册调用 | `await register(form.email, form.password, form.displayName)` **未变**（测试第 7 例锁定 `await register(`） |
| LoginView A2 文案 | `LoginView.vue:157` `认证服务当前暂不可用，与你的输入无关；请稍后重试。` **仍在**（哈希未变） |

**构建产物（`web/dist/assets/*.js`）**

| 检查 | 结果 |
|---|---|
| `grep -l "后端数据库未部署" *.js` | **0 个文件**（旧注册页成因说明已消失） |
| `grep -l "后端认证能力未就绪" *.js` | **0 个文件**（A2 已清除的登录成因说明未回潮） |
| `grep -l "注册服务当前暂不可用，与你的输入无关" *.js` | `RegisterView-C-BxkGO8.js`（新文案已进入产物） |
| `grep -l "认证服务当前暂不可用，与你的输入无关" *.js` | `LoginView-BW2AHCGv.js`（A2 文案仍在产物中） |
| `grep -l "服务暂时不可用，请稍后重试" *.js` | `RegisterView-C-BxkGO8.js`、`LoginView-BW2AHCGv.js`（主提示仍在） |

---

## 8. Git 状态与越界检查

| 项 | 结果 |
|---|---|
| 分支 / 提交 | `HEAD`，**0 commit** |
| `git diff` | **空**。原因必须明确：仓库没有任何 commit、所有文件均为**未跟踪**（`git status` 全为 `??`），`git diff` 对未跟踪文件**恒为空**，**不能**作为"无修改"的证明，仅作为"无已跟踪文件被改"的说明 |
| 替代证据 1：备份 diff | 与 `backups/E21-A3-20261205T1928Z/` 的 `diff -u` 只包含 §4 的 1 行替换 + 1 个新增测试块，无其他 hunk |
| 替代证据 2：SHA-256 | 三份文件修改前后哈希如 §5；`LoginView.vue` 前后一致 → A2 未被触碰 |
| 替代证据 3：文件变更时间 | `find web/src web/scripts server/src -newermt "-15 minutes"` → `19:29 RegisterView.vue`、`19:29 auth-copy.test.mjs`；`LoginView.vue` 的 `19:21` 属 **E.21-A2**，本阶段未写入 |
| 替代证据 4：`git status` | **11 项**未跟踪，与阶段开始完全一致，无新增/删除条目 |
| 越界修改 | **无**。`LoginView.vue`、`ProfileView.vue`、`api/auth.ts`、`api/http.ts`、`stores/auth.ts`、`server/src/**`、`package.json`/`package-lock.json`/`vite.config.ts`、`.env.test` 均未写入 |
| Git commit / push | **未执行** |

---

## 9. NOT_RUN 项及原因

| 项 | 原因 |
|---|---|
| **NOT_RUN**：真实 503 的浏览器端触发与目视验证 | 本阶段明确要求"不启动后端、数据库、Docker 或浏览器，不进行真实 API 请求"；且 503 需要认证/数据库不可用的后端实例。已用「源码静态断言 + 构建产物字符串命中」作为等价的可复核证据 |
| **NOT_RUN**：以 `git diff` 作为越界证据 | 仓库 0 commit、全部文件未跟踪，`git diff` 恒为空（见 §8 说明），改用备份 diff + SHA-256 + mtime + `git status` 四重证据 |

以上两项均**不计入 PASS**；本阶段 4 条验证命令均真实执行且 exit 0。

---

## 10. 边界确认

| 项 | 状态 |
|---|---|
| Q-4（refresh token 并发轮换 → 40901） | **DEFERRED，未处理**：未改动 `api/http.ts`、`api/auth.ts`、`stores/auth.ts`、路由守卫任何一行 |
| LoginView A2 改动 | **未被改动**：源码哈希 `c4dba951…` 与 A2 结束时完全一致；A2 的断言在测试文件中原样保留（diff 无 `-` 行） |
| 其他遗留文案 | 未处理（本阶段只修注册页 503 补充说明） |
| 后端 / 数据库 / Flyway / ADR / `.env.test` / 依赖 / 构建配置 | 未触碰 |
| Git commit / push | 未执行 |

**E.21-A3 完成，已停止，等待人工验收。**

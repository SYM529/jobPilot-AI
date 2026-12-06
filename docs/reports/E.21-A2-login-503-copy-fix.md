# E.21-A2：登录页真实 503 补充说明文案修正

## 1. 最终状态：**PASS**

`LoginView.vue` 真实 503 路径的补充说明由「这通常意味着后端认证能力未就绪（未配置密钥 / 数据库未部署），与输入无关」
改为「认证服务当前暂不可用，与你的输入无关；请稍后重试」。仅 1 行模板文本 + 1 组静态回归断言（新增 17 行）。
`vue-tsc`、`vite build` 均 exit 0，构建产物中旧成因判断 0 命中、新文案已生效；503 主提示、401/40902/40001 提示、错误分类逻辑与登录调用**全部未动**；Q-4 **未处理**。

---

## 2. 修改前后的准确文案

| 位置 | 修改前 | 修改后 |
|---|---|---|
| `LoginView.vue:157`（`errorKind === 'unavailable'` 分支的补充说明） | `这通常意味着后端认证能力未就绪（未配置密钥 / 数据库未部署），与输入无关。` | `认证服务当前暂不可用，与你的输入无关；请稍后重试。` |

**显示条件（未变）**：`el-alert` 的 default slot 中 `v-else-if="errorKind === 'unavailable'"`，
而 `errorKind='unavailable'` 只在 `classifyFailure()` 命中 `error.httpStatus === 503` 时赋值 —— 即**仅在真实 503 时出现**。

**为什么这样改**：旧文案把 503 归因为"密钥未配置 / 数据库未部署"两种具体故障，而 503 还可能来自连接池耗尽、上游依赖不可用、发布窗口等，
前端无从判断；新文案只陈述"当前不可用 + 与输入无关 + 稍后重试"，与主提示
「认证服务暂时不可用，请稍后重试（这不是密码错误）」语义一致，且不承诺恢复时间。

**未同时修改**（按边界要求保持原样）：503 主提示（`LoginView.vue:53`）、401 文案（`LoginView.vue:74`）、
`disabled` 分支提示、`classifyFailure()` 全部分支、`auth.signIn(...)` 调用。

---

## 3. 修改文件清单与完整 diff

| 文件 | 变更 |
|---|---|
| `web/src/views/LoginView.vue` | 1 行替换（模板文本） |
| `web/scripts/auth-copy.test.mjs` | 新增 1 个 `check(...)`（17 行，含注释） |
| `docs/reports/E.21-A2-login-503-copy-fix.md` | 本报告（新增） |

```diff
--- backups/E21-A2-20261205T1920Z/LoginView.vue
+++ web/src/views/LoginView.vue
@@ -154,7 +154,7 @@
           <p v-if="errorKind === 'credentials'" class="login-error-line">请检查邮箱与密码后重试。</p>
           <p v-else-if="errorKind === 'disabled'" class="login-error-line">该账号无法登录；如有疑问请联系管理员。</p>
           <p v-else-if="errorKind === 'unavailable'" class="login-error-line">
-            这通常意味着后端认证能力未就绪（未配置密钥 / 数据库未部署），与输入无关。
+            认证服务当前暂不可用，与你的输入无关；请稍后重试。
           </p>
         </template>
       </el-alert>

--- backups/E21-A2-20261205T1920Z/auth-copy.test.mjs
+++ web/scripts/auth-copy.test.mjs
@@ -110,6 +110,23 @@
   assert.ok(registerSource.includes('await register('), '注册调用被改动')
 })

+// E.21-A2：真实 503 路径的补充说明不得臆测成因（"未配置密钥 / 数据库未部署"），
+// 只陈述"当前暂不可用、与输入无关、稍后重试"，与主提示语义一致。
+check('登录页 503 补充说明不再臆测成因，且语义与主提示一致', () => {
+  assert.ok(!loginSource.includes('未配置密钥'), '仍含"未配置密钥"成因判断')
+  assert.ok(!loginSource.includes('数据库未部署'), '仍含"数据库未部署"成因判断')
+  assert.ok(!loginSource.includes('这通常意味着'), '仍保留"通常意味着"式原因推断')
+  assert.ok(
+    loginSource.includes('认证服务当前暂不可用，与你的输入无关；请稍后重试。'),
+    '503 补充说明文案不符预期'
+  )
+  // 主提示（错误分类里赋值的文案）不得被本阶段改动
+  assert.ok(
+    loginSource.includes('认证服务暂时不可用，请稍后重试（这不是密码错误）'),
+    '503 主提示被改动'
+  )
+})
+
 check('API 契约常量未被改动（/auth/sessions、/users）', () => {
```

**DOM / CSS / 显示条件未变**：`<p>` 元素、`class="login-error-line"`、`v-else-if` 条件、`<style scoped>` 全部原样，diff 可证。

---

## 4. 备份与修改前 SHA-256

备份目录：`backups/E21-A2-20261205T1920Z/`（`backups/` 已在 `.gitignore` 中）

| 文件 | 修改前 SHA-256（= 备份文件哈希） |
|---|---|
| `LoginView.vue` | `4b29617c3e214aee22a151b701962176eac8c88c0ea01ff54e2aaf4d51b88428` |
| `auth-copy.test.mjs` | `ad9e097d01792ecc34333f31bb42711dfde89c029fd9e97f54b68dee1ac667af` |

---

## 5. 修改后 SHA-256

| 文件 | 修改后 SHA-256 |
|---|---|
| `web/src/views/LoginView.vue` | `c4dba951cdce929d1366884801da86d46bf00a83c6d7c98efe511e3bc599bd9b` |
| `web/scripts/auth-copy.test.mjs` | `f02c143a6377324e070c07465c3d76aeaf74bea00519ad80b87d0bdc78249654` |

---

## 6. 测试执行（均在 `web/` 目录，不需要后端 / 数据库 / Docker / 浏览器）

| # | 命令 | 退出码 | 实际结果 |
|---|---|---|---|
| 1 | `node scripts/auth-copy.test.mjs` | **0** | `SUMMARY total=9 pass=9 fail=0`（原 8 例 + 本阶段新增 1 例） |
| 2 | `npm run typecheck`（`vue-tsc --noEmit`） | **0** | 无输出即无类型错误 |
| 3 | `npm run build`（`vue-tsc --noEmit && vite build`） | **0** | `✓ built in 1.70s` |
| 4 | `node scripts/check-routes.test.mjs`（既有前端测试） | **0** | `SUMMARY total=8 pass=8 fail=0`（无回归） |

新增用例（第 9 例）断言链：不含「未配置密钥」「数据库未部署」「这通常意味着」 → 含新文案原文 → 含 503 主提示原文（防止主提示被顺带改动）。

---

## 7. 旧文案搜索与构建产物检查

**源码静态搜索**

| 范围 | 结果 |
|---|---|
| `grep -n "未配置密钥\|数据库未部署" web/src/views/LoginView.vue` | **无匹配** |
| `grep -rn "未配置密钥\|数据库未部署" web/src web/scripts` | 仅剩 `RegisterView.vue:185`（`这通常意味着后端数据库未部署，与输入无关。`）——**本阶段禁止修改 RegisterView**，故未动，见 §9 |
| 503 主提示 | `LoginView.vue:53` `认证服务暂时不可用，请稍后重试（这不是密码错误）` **仍在** |
| 401 文案 | `LoginView.vue:74` `邮箱或密码错误` **未变** |
| 注册页 503 / 40902 / 40001 | `服务暂时不可用，请稍后重试`、`该邮箱已被注册`、字段明细渲染 **未变** |
| 登录调用与错误分类 | `await auth.signIn(`、`classifyFailure(` 均未改（测试第 6 例锁定） |

**构建产物 `web/dist/assets/*.js`**

| 检查 | 结果 |
|---|---|
| `grep -l "这通常意味着后端认证能力未就绪" *.js` | **0 个文件** |
| `grep -l "未配置密钥" *.js` | **0 个文件** |
| `grep -l "认证服务当前暂不可用，与你的输入无关" *.js` | `LoginView-cJ4-jklq.js`（新文案已进入产物） |
| `grep -l "这不是密码错误" *.js` | `LoginView-cJ4-jklq.js`（主提示仍在） |

---

## 8. Git 分支、工作区与越界检查

| 项 | 结果 |
|---|---|
| 分支 | `HEAD`（仓库 **0 commit**，无历史分支） |
| `git diff` | **空**——因为所有文件均未跟踪（`git status` 全为 `??`），`git diff` 对未跟踪文件无输出；因此以「备份 diff + `git status` + mtime」代替 diff 证据 |
| `git status --porcelain` | **11 项**未跟踪，与阶段开始（及 E.21-A1 结束）完全一致，未新增/删除条目 |
| 本轮实际写入的文件（`find web/src web/scripts server/src -newermt "-20 minutes"`） | `web/src/views/LoginView.vue`（19:21）、`web/scripts/auth-copy.test.mjs`（19:21）；`RegisterView.vue` 的 19:11 属 **E.21-A1**，非本轮 |
| 越界修改 | **无**。`RegisterView.vue`、`ProfileView.vue`、`web/src/api/**`、`web/src/stores/auth.ts`、`server/src/**`、`package.json`/`package-lock.json`/`vite.config.ts` 的 mtime 均早于本阶段（11-23 ~ 12-05 19:11），未被写入 |
| Git commit / push | **未执行**（0 commit） |

**关键不变项 mtime 证据**：`web/package.json` 2026-11-23 21:52、`web/src/api/http.ts` 2026-11-27 16:33、`web/src/api/auth.ts` 2026-11-27 17:26、`web/src/stores/auth.ts` 2026-11-27 16:32。

---

## 9. NOT_RUN 项（明确列出）

| 项 | 原因 |
|---|---|
| **NOT_RUN**：真实 503 的浏览器端端到端触发与目视 | 本阶段明确要求"不启动后端、不连数据库、不启 Docker"；且 503 需认证未配置的后端实例。已用「源码静态断言 + 构建产物字符串命中」作为等价证据 |
| **NOT_RUN**：`git diff` 作为越界证据 | 仓库 0 commit、全部文件未跟踪，`git diff` 恒为空；改用备份 diff + `git status` + mtime 三重证据 |

**未标记 PASS 的项**：以上两项均为 NOT_RUN，不计入通过；本轮 4 条测试命令全部真实执行且 exit 0。

---

## 10. 边界与 Q-4 确认

| 禁止项 | 状态 |
|---|---|
| 修改 503 主提示 / 错误分类逻辑 / `classifyFailure()` | 未触碰（测试第 9 例断言主提示原文） |
| 修改 `auth.signIn(...)`、API 路径、请求参数、响应处理 | 未触碰（`api/auth.ts`、`api/http.ts` mtime 未变） |
| JWT / access token / refresh token / Cookie / 轮换与重试 | 未触碰 |
| RegisterView / ProfileView / 其他页面 | 未触碰 |
| 后端 `server/src` | 未触碰 |
| 数据库 / SQL / Flyway / V1–V19 / ADR / `.env.test` | 未触碰 |
| `package.json` / `package-lock.json` / Vite 配置 / 生产依赖 | 未触碰（mtime 未变，未新增依赖） |
| Git commit / push | 未执行 |

**Q-4（连续页面恢复操作竞争同一 refresh token → 40901）：保持 DEFERRED，本阶段未做任何尝试、未改动其间任何代码。**

**遗留（不在本阶段授权范围，供决策）**：`RegisterView.vue:185` 仍有同类成因判断
「这通常意味着后端数据库未部署，与输入无关。」——结构与本阶段修正的 LoginView 完全对应，
但本阶段明确禁止修改 RegisterView，故原样保留；建议作为 E.21-A3 的候选任务，由你决定。

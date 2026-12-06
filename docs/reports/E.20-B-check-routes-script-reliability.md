# E.20-B：前端路由检查脚本可靠性修复

- 阶段：E.20-B
- 执行时间：2026-12-03 20:46–20:50（GMT+8）
- 变更范围：`web/scripts/check-routes.mjs`（修改）+ `web/scripts/check-routes.test.mjs`（新增）
- **验收建议：PASS**（附带 1 项任务书前提更正、1 项既有规则盲区登记）

---

## 1. 缺陷根因

### 1.1 主因：路径依赖调用者的工作目录

原脚本第 18 行：

```js
const webRoot = process.cwd()
```

它把"当前工作目录"当作 web 项目根。从 `web/` 执行正确，从仓库根执行就会去找
`<repo>/src/router/index.ts`（实际在 `<repo>/web/src/router/index.ts`），必然失败。

### 1.2 次因：没有错误处理，失败以裸栈呈现

`fs.readFileSync` 未包 try/catch，失败时抛出 Node 内部堆栈：

```
node:fs:440
    return binding.readFileUtf8(path, stringToFlags(options.flag));
Error: ENOENT: no such file or directory, open 'E:\...\jobpilot\src\router\index.ts'
    at Object.readFileSync (node:fs:440:20)
```

堆栈里没有"脚本认为项目根在哪""脚本应该放在哪"这类可定位信息，读者只能自己反推。

### 1.3 退出码语义未区分

"检查不通过"（业务判定失败）与"环境损坏导致根本没检查"共用同一表现，调用方无法区分
"代码有问题"和"脚本跑错了地方"。

### 1.4 结构性隐患：`indexOf` 切片在标记缺失时会静默产出空片段

原写法 `routerSrc.slice(indexOf('const routes'), indexOf('const router ='))`：若两个标记
任一不存在，`indexOf` 返回 `-1`，切片结果退化，最终只报出"路由表为空"这种误导性结论，
而不是"文件结构无法识别"。

### 1.5 **必须更正的一项前提**

> 任务书称"脚本虽然输出错误，但进程退出码仍然为 0"。

**实测不成立。** 改造前从仓库根执行，真实退出码是 **1**（未捕获异常）：

```
$ node web/scripts/check-routes.mjs ; echo "EXIT=$?"
Error: ENOENT: no such file or directory, open 'E:\...\jobpilot\src\router\index.ts'
EXIT=1
```

E.20-A 阶段记录的 `routes_exit=0` 是**我的测量错误**：那条命令写成了
`node ... 2>&1 | tail -10; echo "routes_exit=$?"`，`$?` 取到的是管道末端 `tail` 的退出码，
不是 node 的。

**因此"修复静默成功"本身无可修之物**——真正的问题是这个缺陷长期没被发现，原因是
**没有任何自动化测试保护**，任何人的测量方式（管道、重定向、`;` 串联）都会左右结论。
本阶段的主要价值因此落在两处：把路径与错误处理做对，以及**补上按退出码断言的测试**。

### 1.6 附带发现（既有规则盲区，未修改）

`matchesRoute` 会把 catch-all `/:pathMatch(.*)*` 归一为 `/[^/]+.*`，**任何路径都能命中**。
后果：检查项 3（导航入口断链）与检查项 4（视图内 `router.push` 断链）**永远不会报错**。

按任务书"保留现有路由检查规则，不擅自改变业务判定标准"，本阶段**未修改该规则**，
仅在此登记，供后续单独裁决（见 §11）。

---

## 2. 修改文件及理由

| 文件 | 类型 | 理由 |
|---|---|---|
| `web/scripts/check-routes.mjs` | 修改 | 根目录改为由脚本自身位置推导；补显式 IO 错误与退出码契约；切片标记缺失改为明确报错；顶层兜底异常也走非零退出 |
| `web/scripts/check-routes.test.mjs` | **新增** | 8 个用例，全部用 `spawnSync` 断言**真实进程退出码**（0/1/2），防止同类问题复发 |

未修改：`package.json`（未新增 npm script，理由见 §9）、`package-lock.json`、任何业务代码。

---

## 3. 修改前后 SHA-256

| 文件 | 修改前 | 修改后 |
|---|---|---|
| `web/scripts/check-routes.mjs` | `d94385ae1746551c5cb4f09f134832c8e31fd80719f07b24e32278f5f82f8341` | `789345387cbacf8c3d9ad1822165ec54f73ff78be5059395340fc4e485515e44` |
| `web/scripts/check-routes.test.mjs` | （新增） | `ee3e80721223054024988a83f5966f98a9b0a963a4bf3058a8de26995198f3bd` |

文件特征（均保持原样）：

| 项 | 修改前 | 修改后 |
|---|---|---|
| 字节数 | 4165 | 8433 |
| 行尾 | 纯 LF（CRLF=0） | 纯 LF（CRLF=0） |
| BOM | 无 | 无 |
| diff 规模 | — | +190 / −82 行 |

新增测试文件：9036 字节，纯 LF，无 BOM。

---

## 4. 备份位置

`backups/E20-B-20261203T124648Z/`

```
web/scripts/check-routes.mjs        ← 修改前原件（-p 保留时间戳）
SHA256SUMS-BEFORE.txt
SHA256SUMS-AFTER.txt
```

备份完整性：备份文件 SHA-256 与 BEFORE 清单 **MATCH**（已逐项复核）。

---

## 5. 关键 diff

### 5.1 根目录推导（核心修复）

```diff
-// 约定从 web/ 目录运行：node scripts/check-routes.mjs
-const webRoot = process.cwd()
+import { fileURLToPath } from 'node:url'
+
+// 以脚本自身位置推导 web 项目根：<web>/scripts/check-routes.mjs → <web>
+// 不读 process.cwd()，因此从仓库根、子目录或任意目录执行都能定位到同一批文件。
+const scriptDir = path.dirname(fileURLToPath(import.meta.url))
+const webRoot = path.resolve(scriptDir, '..')
```

### 5.2 退出码契约（脚本头部已声明）

```diff
+ * 退出码契约（E.20-B，调用方必须按退出码判定，不得只看日志文本）：
+ *   0 —— 全部检查通过；
+ *   1 —— 检查执行完成但存在不通过项（业务判定失败）；
+ *   2 —— 无法完成检查：目标文件缺失、读取异常、结构无法识别（环境/输入问题）。
```

```js
const EXIT_OK = 0
const EXIT_CHECK_FAILED = 1
const EXIT_IO = 2
```

### 5.3 显式 IO 错误 + 终止执行流

```js
class ExitSignal extends Error { /* ... */ }

function exitWith(code, ...lines) {
  for (const line of lines) { ... }
  process.exitCode = code
  throw new ExitSignal()      // 关键：抛出而非 return，避免出错后继续跑完再误报成功
}

function readRequired(absolutePath, label) {
  if (!fs.existsSync(absolutePath)) {
    exitWith(EXIT_IO,
      `ERROR: ${label}不存在：${absolutePath}`,
      `      脚本推导出的项目根为 ${webRoot}`,
      '      请确认脚本位于 <web>/scripts/ 下，且项目结构完整。')
  }
  try { return fs.readFileSync(absolutePath, 'utf8') }
  catch (error) { exitWith(EXIT_IO, `ERROR: ${label}读取失败：${absolutePath}`,
      `      原因：${error.code ?? error.message}`) }
}
```

> 为什么用 `process.exitCode` 而不是 `process.exit()`：管道输出（CI、`| tee`）时立即退出
> 可能截断尚未刷出的日志；`exitCode` 由进程自然结束时返回，父进程仍能正确读到状态码。
>
> 为什么抛 `ExitSignal` 而不是 `return`：调用点在深层函数里，`return` 只退出当前层，
> 后续代码仍会继续执行——那正是"出错后继续跑、最后误报成功"的成因。

### 5.4 切片标记缺失 → 结构错误（而非误导性的"路由表为空"）

```diff
-const routesBlock = routerSrc.slice(
-    routerSrc.indexOf('const routes'), routerSrc.indexOf('const router ='))
+const routesBlock = sliceBetween(routerSrc, 'const routes', 'const router =', '路由表文件')
```

```js
function sliceBetween(source, startMarker, endMarker, label) {
  const start = source.indexOf(startMarker)
  const end = source.indexOf(endMarker)
  if (start < 0) exitWith(EXIT_IO, `ERROR: ${label}结构无法识别：找不到 ${startMarker}`)
  if (end < 0 || end <= start) exitWith(EXIT_IO, `ERROR: ${label}结构无法识别：找不到 ${endMarker}（或位置在 ${startMarker} 之前）`)
  return source.slice(start, end)
}
```

### 5.5 顶层兜底：未预期异常也必须非零

```js
try { main() } catch (error) {
  if (error instanceof ExitSignal) {
    // 退出码与信息已在 exitWith 中设置，这里不再覆盖
  } else {
    console.error('ERROR: 路由检查异常终止（未预期错误）')
    console.error(`      ${error?.stack ?? error}`)
    process.exitCode = EXIT_IO
  }
}
```

### 5.6 判定规则未改动（逐条核对）

五个检查项的判定语句、正则、必需工作区列表与改造前**逐字一致**，仅因移入 `main()`
而改变缩进：

| 判定语句 | 改造前 | 改造后 |
|---|---|---|
| `路由表为空` | 1 | 1 |
| `重复的路由名称` | 1 | 1 |
| `缺少 catch-all 路由` | 1 | 1 |
| `catch-all 路由不在最后` | 1 | 1 |
| `导航入口断链` | 1 | 1 |
| `router.push 断链` | 1 | 1 |
| `缺少 ${label} 导航入口` | 1 | 1 |
| `路由不存在` | 1 | 1 |

七个必需工作区 `['/', 'Dashboard'] … ['/applications', 'Applications']` 用 `diff` 比对
**完全一致**。

---

## 6. 正向测试结果

| 场景 | 命令 | 真实退出码 | 输出 | 状态 |
|---|---|---|---|---|
| A 从 `web/` 执行 | `cd web && node scripts/check-routes.mjs` | **0** | `routes=14 aliases=2 nav=9` + `PASS` | **PASS** |
| B 从仓库根执行 | `node web/scripts/check-routes.mjs` | **0** | 同上，**无 ENOENT** | **PASS** |
| C 从系统临时目录执行 | `cd /tmp && node "<abs>/web/scripts/check-routes.mjs"` | **0** | 同上 | **PASS** |

B 场景改造前 vs 改造后（同一仓库）：

| | 改造前 | 改造后 |
|---|---|---|
| 退出码 | 1（未捕获 ENOENT） | **0** |
| 输出 | 14 行 Node 内部堆栈 | `PASS: 路由静态检查通过` |
| 可定位性 | 只有错误路径，无"脚本认为根在哪" | 成功即通过；失败时会打印 `root=` |

---

## 7. 负向测试结果

全部通过 `spawnSync` 取真实 `status`，不检查日志文本。

| 场景 | 构造方式 | 期望 | 实测退出码 | 关键断言 | 状态 |
|---|---|---|---|---|---|
| D 目标文件缺失 | 临时 fixture：只放脚本，无 `src/` | 2 | **2** | 错误含 `src/router/index.ts`；无 `PASS` | **PASS** |
| E 输入结构无法识别 | fixture：`router` 只有 `export const router`，无 `const routes` | 2 | **2** | 错误含 `结构无法识别`；无 `PASS` | **PASS** |
| F 视图目录缺失 | fixture：有 router + App，无 `src/views` | 2 | **2** | 错误含 `视图目录`；无 `PASS` | **PASS** |
| G 缺少必需导航入口 | fixture：NAV_ITEMS 少 `/materials` | 1 | **1** | 错误含 `缺少 Materials 导航入口`；无 `PASS` | **PASS** |
| H catch-all 不在最后 | fixture：catch-all 放在首位 | 1 | **1** | 错误含 `catch-all 路由不在最后` | **PASS** |

D 场景的真实输出（可直接定位）：

```
EXIT=2
ERROR: 路由表文件不存在：C:\Users\...\Temp\e20b-manual\src\router\index.ts
      脚本推导出的项目根为 C:\Users\...\Temp\e20b-manual
      请确认脚本位于 <web>/scripts/ 下，且项目结构完整。
```

同一 fixture 下改造前的表现：

```
OLD_EXIT=1
node:fs:440
Error: ENOENT: no such file or directory, open 'C:\...\Temp\e20b-manual\src\router\index.ts'
    at Object.readFileSync (node:fs:440:20)
```

### 测试自身的有效性证明（meta-test）

测试脚本第一次运行就**抓到了我写错的一个用例**（当时用"导航断链"构造失败场景，
实际返回 0），输出：

```
[FAIL] G 导航断链：exit 1（不是 0，也不是 2）
       期望退出码 1，实际 0
SUMMARY total=8 pass=7 fail=1
TEST_EXIT=1
```

这说明该测试**确实按退出码判定、且能报出失败**，不是"永远绿的摆设"。
（该用例随后按 §1.6 的发现改为可触发的判定项。）

---

## 8. 每条命令的退出码

| # | 命令 | 退出码 | 说明 |
|---|---|---|---|
| 1 | `cd web && node scripts/check-routes.mjs` | **0** | 正向 A |
| 2 | `node web/scripts/check-routes.mjs`（仓库根） | **0** | 正向 B |
| 3 | `cd /tmp && node "<abs>/check-routes.mjs"` | **0** | 正向 C |
| 4 | `cd web && node scripts/check-routes.test.mjs` | **0** | 8 用例全过（首次为 1，见 §7 meta-test） |
| 5 | `cd web && npm run typecheck` | **0** | `vue-tsc --noEmit` |
| 6 | fixture：无 `src/` | **2** | 负向 D |
| 7 | fixture：无 `const routes` | **2** | 负向 E |
| 8 | fixture：无 `src/views` | **2** | 负向 F |
| 9 | fixture：缺 `/materials` 导航 | **1** | 负向 G |
| 10 | fixture：catch-all 不在最后 | **1** | 负向 H |
| 11 | 改造前脚本 + 无 `src/` fixture | **1** | 对照（裸栈，非 2） |
| 12 | `node web/scripts/check-routes.mjs`（改造前，仓库根） | **1** | 对照（裸栈 ENOENT） |

> 第 12 行是 §1.5 的实测依据：改造前并非"退出码 0"。

---

## 9. TypeScript 检查结果与构建

| 项 | 结果 |
|---|---|
| `npm run typecheck`（`vue-tsc --noEmit`） | **PASS**，退出码 0，7 s |
| `npm run build` | **NOT_RUN**（**刻意不执行**） |

**为什么不构建**：本阶段只改了一个 Node 脚本，不进前端 bundle，构建对验证没有增量价值；
而 `web/dist` 正被运行中的 nginx 容器挂载，重建会实际替换用户可见的静态资源。
按任务书 §四"不要为了普通脚本修复而重复构建"，故不执行。

已验证 `web/dist` 未被本阶段改动（`find web/dist -newermt "2026-12-03 20:47"` 返回空）。

**没有新增 npm script**：`package.json` 原本没有 `check:routes` 之类的入口，新增属于扩大
范围；且任务书明确限制对 `package.json` 的改动为"如确有必要修改**直接调用该脚本的** npm
script"——原本不存在，故未新增。建议（未执行）后续加两行：

```json
"check:routes": "node scripts/check-routes.mjs",
"test:routes": "node scripts/check-routes.test.mjs"
```

---

## 10. 是否触及 E.20-A 业务代码

**未触及。** 哈希复核（与 E.20-A 交付值逐字一致）：

| 文件 | 当前 SHA-256（前 16 位） | E.20-A 交付值 |
|---|---|---|
| `MaterialVersionDiffEngine.java` | `a2c1703a22ce26b8` | `a2c1703a22ce26b8` |
| `ApplicationDetailView.vue` | `6feedf9f8c7328aa` | `6feedf9f8c7328aa` |
| `applications.ts` | `9c81d294437f534e` | `9c81d294437f534e` |

未修改：任何后端 Controller / Service / Repository、任何前端业务页面与 API 契约、
`package.json` / `package-lock.json`（mtime 仍为 2026-11-23 21:52）、迁移、ADR、`.env`。
未执行 `npm install` / `npm update`，未新增依赖。

本阶段窗口内（20:46 之后）的全部改动仅 4 个文件：

```
backups/E20-B-20261203T124648Z/SHA256SUMS-BEFORE.txt
backups/E20-B-20261203T124648Z/SHA256SUMS-AFTER.txt
web/scripts/check-routes.mjs
web/scripts/check-routes.test.mjs
```

---

## 11. Git 状态

| 项 | 值 |
|---|---|
| 分支 | `main` |
| commit 数量 | **0**（未 commit、未 push、未切分支） |
| 未跟踪文件 | 599 → **600**（+1：新增测试脚本；工作区全量未跟踪，因本仓 0 commits） |
| 修改文件 | `web/scripts/check-routes.mjs` |
| 新增文件 | `web/scripts/check-routes.test.mjs` |
| 意外修改 | **无** |

---

## 12. 遗留问题与建议（不擅自处理）

| # | 事项 | 影响 | 建议 |
|---|---|---|---|
| 1 | `matchesRoute` 被 catch-all 屏蔽，"断链"两类判定永不触发 | 路由断链无法被静态检查发现 | 需单独裁决判定标准（例如排除 catch-all 后再匹配）；本阶段按约束未改 |
| 2 | 无 npm script 入口 | 需记住 `node scripts/...` 路径 | 可加 `check:routes` / `test:routes`（见 §9） |
| 3 | 前端无测试框架 | 只能脚本级测试，组件层无覆盖 | 若需组件测试再引入 vitest（新依赖，需单独授权） |

---

## 13. 验收建议

**建议验收结论：PASS**

理由：路径解析、错误处理、退出码契约三项已按要求落地；正向 3 例、负向 5 例全部按
**真实退出码**验证通过；判定规则零改动；未触碰 E.20-A 业务代码与任何冻结项。

同时请知悉两点已如实登记的事实：① 任务书"退出码 0"的前提经实测不成立（真实为 1，
E.20-A 的 0 是管道测量错误）；② 既有"断链"判定因 catch-all 而失效，属规则层盲区，
本阶段按约束未修改。

E.20-B 完成，未进入 E.20-C。

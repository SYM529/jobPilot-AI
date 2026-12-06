# E.20-H：人工复核前端工作流

## 最终状态：PARTIAL

代码全部交付（API 模块 + 2 个新页面 + 2 条路由 + 导航入口 + ClaimsView 影响面发起入口）；typecheck / build / routes / 前后端契约全部通过。**运行时交互测试全部 NOT_RUN**（项目无前端测试框架，本阶段不授权启服务/装依赖）。未执行 V19、未连 MySQL、未操作 Docker、0 commits。

---

## 一、页面与路由清单

| 路由 | 页面 | 说明 |
|---|---|---|
| `/reviews`（新） | `ReviewListView.vue` | 任务列表：状态筛选（全部/待复核/已复核/需要更新）+ 分页（pageSize=20，`total > pageSize` 时显示） |
| `/reviews/:taskId`（新） | `ReviewDetailView.vue` | 详情：任务四 id + revision + 历史 + 提交表单；支持任务 ID 深链（无效 taskId 页面内显式报错，不静默跳列表） |

两条路由均 `requiresAuth: true`（与全站一致：前端守卫只是体验层，真实边界在后端）。

**导航入口**：`App.vue` NAV_ITEMS 新增 `{ path: '/reviews', label: '人工复核' }`（nav=10）；`check-routes` PASS（routes=16 / aliases=2 / nav=10，exit 0）。

**ClaimsView 入口衔接**（任务书 §三.5）：影响面两个引用组（旧版本组 / 当前版本组）的"复核"列（90→150 宽）在"打开材料"下新增"发起复核"——点击调 `createReview`（绑定该行材料版本与该行引用定格的事实版本 `row.claimId`）→ 成功跳 `/reviews/{taskId}`；**40912**（已有待复核任务）→ 确认框引导前往 `/reviews` 列表；其他错误走既有 `describeError`。按钮带行级 loading（`creatingReviewFor`），防重复点击。"打开复核页面"不产生任何"已复核"标记。

## 二、API 调用清单（`web/src/api/reviews.ts`，新增）

| 函数 | 调用 | 对接后端 |
|---|---|---|
| `listReviews(status, page, pageSize)` | GET `/claim-reviews`（params: status/page/pageSize） | list |
| `getReview(taskId)` | GET `/claim-reviews/{taskId}` | detail（task + records） |
| `listReviewRecords(taskId)` | GET `/claim-reviews/{taskId}/records` | records |
| `submitReview(taskId, conclusion, note)` | POST `/claim-reviews/{taskId}/records`，body `{status, note}`（note 空白归一为 null） | submit——**DTO 无 revision 字段**（方案 A），revision 冲突由服务端重试后以 40906 返回 |
| `createReview(input)` | POST `/claim-reviews`，body 四 id | create |

类型 `ReviewTask` / `ReviewRecord` / `ReviewDetail` / `ReviewPage` 与后端 `TaskView` / `RecordView` / `DetailView` / `PageView` 字段一一对应（`RecordView.revision` 已含，E.20-G）。**前后端契约测试 PASS**（1/1）：reviews.ts 的每个 URL 都有后端映射。

## 三、组件与状态流

### ReviewListView
`statusFilter/page/data/loading/error` → `load()` 全量刷新；筛选切换重置 page=1。空态（`el-empty`"没有符合条件的复核任务"）、失败态（`el-alert` 显示 `ApiError.toDisplayText()`）、加载态（`v-loading`）三态齐备。

### ReviewDetailView
- 加载：`getReview` → 任务+历史；`getClaim(task.claimId)` → `ClaimDetail.versions` 取 **max(versionNo) = 族最新版本**（服务端实时口径，前端不推断"是否过期"），与任务引用的 `claimVersionNo` 并列展示。事实详情加载失败不阻塞任务与历史（分开提示，`claimDetail=null` 时显示"事实详情不可用"）。
- 提交（仅 `status === 'pending'` 时显示表单）：结论单选（reviewed / needs_update）+ 可选说明（maxlength=1000）；`submitting` 期间按钮禁用；**只有真实 200 才刷新本地状态**——无"本地先改成已复核"的乐观更新；成功后重载（任务状态 + revision + 历史）。40906 冲突显示服务端文案（"请刷新后重试"）。
- 已完成任务（reviewed/needs_update）：表单替换为信息提示"再次复核请从事实影响面发起新任务；本页仅展示与补充历史"——**不允许对终态任务就地再提交**（与后端语义一致：needs_update 后可再复核 = 新任务）。
- 历史记录只读表格（revision / 结论 / 说明 / 复核人 / 时间），无编辑或删除入口。

### 错误处理覆盖（任务书 §四）
401（ApiError 统一文案）、404（任务不存在/无权——统一 40412 文案不泄露存在性）、409（40912 创建冲突 → 引导列表；40906 提交冲突 → 刷新重试文案）、网络错误（`unexpected` kind → fallback 文案）、重复点击（`submitting` / `creatingReviewFor` 双禁用）、提交成功但刷新失败（`load()` 失败置 error，不回滚已显示的服务端返回值，提供"刷新"按钮重试）。

## 四、测试结果

| 检查 | 命令 | 退出码 | 结果 |
|---|---|---|---|
| TypeScript | `npm run typecheck` | 0 | PASS |
| 路由静态检查 | `node scripts/check-routes.mjs` | 0 | PASS（routes=16 nav=10） |
| 前后端契约 | `FrontendApiContractTest` | 0 | 1/1 PASS |
| 构建 | `npm run build` | 0 | PASS（chunk 大小警告为既有项） |

**运行时交互测试：全部 NOT_RUN**（任务书 §五允许）：项目无 Vitest，不擅自安装依赖、不启服务。未运行清单：列表状态筛选切换、详情/历史渲染、reviewed 与 needs_update 提交、revision 展示、409 冲突路径、加载/失败态、ClaimsView 发起入口与 40912 引导。这些交互的**类型与静态结构**已被 typecheck/契约测试锁定，但行为需浏览器验证。

## 五、文件与哈希

**修改 3 文件**（备份 `backups/E20-H-20261204T070733Z/`，3/3 MATCH）：

| 文件 | BEFORE → AFTER | diff |
|---|---|---|
| `web/src/views/ClaimsView.vue` | `c920d92a…9916` → `c57d685a…5a57` | +43 −2 |
| `web/src/router/index.ts` | `c75b484f…040f` → `6e8f73ca…682f` | +14 −0 |
| `web/src/App.vue` | `eb416e08…f5cd` → `06ea48be…61d2` | +1 −0 |

**新增 3 文件**：`api/reviews.ts`（`87245e7f…bc65`）、`ReviewListView.vue`（`838908ad…39b8`）、`ReviewDetailView.vue`（`7747ef8f…2544`）。

行尾与 BOM：ClaimsView.vue 修改前后均为**纯 CRLF**（1296→1340 行，`loneLF=0`，无混入）；router/App.vue 及新文件均 LF 无 BOM。

## 六、环境副作用（如实）

`npm run build` 更新了 `web/dist`（index `89650472…` → `692e256e…`，文件 42→45——两个新页面 chunk）。**运行中的 nginx 容器挂载该目录，静态资源已更新**；未重启容器，不声称部署验证。

## 七、未完成项与风险

1. **浏览器端到端 NOT_RUN**：全部交互（含提交落库）需真实服务 + 数据。V19 未执行——后端 review API 在 `persistence=memory` 下可用（重启丢失，页面无感知但数据不持久），在 `jdbc` 模式下 V19 执行前不可用。
2. **族最新版本口径**：详情页展示"族最新 vX · 本任务引用 vY"并列，**判断留给用户**（任务书要求不前端推断）——文案已按此措辞。
3. 旧版本引用组的发起复核用 `row.claimId`（该行引用定格的版本级 ID）——创建任务绑定的就是那个被引用版本；后端校验链保证影响关系真实，前端不重复校验。
4. `describeError` 复用既有函数（ClaimsView 内）；两个新页面各自内联实现同语义（项目无共享 error 工具，未为此新增抽象）。

**E.20-H 停止，等待验收。未执行 V19，未进入数据库迁移阶段。**

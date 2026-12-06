# E.2-D1：T-15 个人资料 API 契约最终裁决材料

- 日期：2026-11-27
- 性质：**只读核验 + 裁决材料整理**。零生产代码改动、零数据库操作、零依赖变更。
- 上游材料：`JobPilot-Research/reports/E.2-B1-api-contract-proposal.md`（以下简称 **B1**）、
  `jobpilot/docs/api-convention.md`、`jobpilot/docs/phase-d/phase-d-database-design.md`（**DB**）、
  `jobpilot/docs/phase-d/phase-d-ddl-spec.md`（**DDL**）、C4 两份报告。
- 标记体系：`CONFIRMED`（有正式批准依据）/ `RECOMMENDED`（仅提案建议）/
  `CONFLICT`（与当前实现冲突）/ `UNDEFINED`（提案未定义）/ `NEEDS_USER_DECISION`（需用户明确决定）。

---

## 1. 五项裁决总表

| # | 裁决项 | B1 提案 | 当前代码 | 标记 | 推荐 |
|---|---|---|---|---|---|
| D1 | API 路径 | `GET/PUT /api/v1/users/me/profile`（§2 L30-31） | 无资料端点；A-6 `GET /users/me` 已批准实现（账号资源） | **RECOMMENDED** + **NEEDS_USER_DECISION** | 采用 B1 路径；保留 A-6 为账号资源 |
| D2 | 更新语义 | **upsert**（§4.5 L175；§6 #3 L208） | `UserProfileService` **404 不 upsert**（L63-66） | **CONFLICT** + **NEEDS_USER_DECISION** | upsert（当前 404 语义下新用户**永远无法建档**，见 §3.2） |
| D3 | summary 长度 | ≤ **2000** 字符（§4.3 L140，自标 RECOMMENDED-NEW） | 领域**无上限**（UserProfile L66-68） | **RECOMMENDED** + **NEEDS_USER_DECISION**（值） | 批准 2000（B1 明确值，仅缺人工确认） |
| D4 | 数组上限 | ≤ **20 项 × 100 字符**（§4.3 L142-143，自标 RECOMMENDED-NEW） | 领域无数量/元素长度上限 | **RECOMMENDED** + **NEEDS_USER_DECISION**（值） | 批准 20×100（同上） |
| D5 | 错误码/JSON | 40402/40001/40002/40101/42201/50301（§3.3、§4.5） | 40402 **不存在**于 ApiErrorCode；其余全部已有 | **CONFLICT**（40402）+ **NEEDS_USER_DECISION** | 新增 `40402 PROFILE_NOT_FOUND`；其余复用 |

---

## 2. D1：API 路径

### 2.1 提案原文与位置

> B1 §2 L30-31（端点清单）：
> "E-1 | `GET` | `/api/v1/users/me/profile` | 读取当前用户档案 | 是"
> "E-2 | `PUT` | `/api/v1/users/me/profile` | 整体替换当前用户档案（不存在则创建） | 是"

> B1 §2 L37（**明确排除**的端点）：
> "`GET /api/v1/users/me`（`users` 表字段除 `email`/`displayName` 外均为待决或凭据；无消费方）"

### 2.2 当前代码行为（与 B1 时期的差异）

B1 撰写时认证未实现，"GET /users/me 无消费方"成立。**该前提已失效**：
C1 端点契约 A-6 `GET /api/v1/users/me` 已获批准，C2-c 已实现，C3 前端资料页已在消费它
（返回 `email/displayName/status/createdAt`，不含 id）。即 **`/users/me` 账号资源已存在并被消费**。

### 2.3 两个候选路径对比

| 方案 | 分析 |
|---|---|
| **A：B1 原案** `GET/PUT /users/me/profile` | 账号（users 表 4 字段）与档案（5 内容字段）是两个资源，路径分离与 A-6 已批准形状零冲突；B1 的字段排除表（§7 L224-226：email/display_name 属 users 不属 profile）自洽。 |
| **B：`PUT /users/me`**（本阶段提示词要求优先评估） | 把档案字段并入账号资源：A-6 的响应形状（已批准、前端已消费）必须重定义或让 PUT 与 GET 形状不一致（PUT 请求体含 headline/summary/...，GET 响应含 email/status）；且 `users` 表无这些列，会诱导把 profile 字段写进 users 或产生跨表事务。**B1 L37 明确排除过该形状**（当时理由已部分失效，但资源分离的结构理由仍然成立）。 |

### 2.4 结论

- 推荐 **方案 A**：`GET/PUT /api/v1/users/me/profile`（RECOMMENDED）。
- B1 对 `GET /users/me` 的排除条款中"无消费方"理由已失效，但**不影响** `/profile`
  子资源路径的正确性——A-6 是账号身份查询，E-1 是档案内容查询，二者并存。
- **NEEDS_USER_DECISION**：路径批准（这是 C4 登记的 T15-1）。

---

## 3. D2：更新语义（upsert vs 404）

### 3.1 提案原文与位置

> B1 §4.5 L175："**PUT 为 upsert，故无 404**（档案不存在则创建，HTTP PUT 的标准语义）。"
> B1 §6 #3 L208："`UserProfileService.updateCurrentProfile` | 档案不存在抛 404 | upsert | 增加「不存在则创建」分支"

### 3.2 当前代码行为

- `UserProfileService.updateCurrentProfile`（L63-66 Javadoc）：**不做 upsert**，档案不存在抛
  `ProfileNotFoundException`。当时理由："档案的生命周期依附于用户，创建档案属于注册流程；
  在没有'用户是否存在'的判定能力和主键生成能力之前，本端点不擅自创建。"
- `JdbcUserProfileRepository.save`（L92-124）：**已具备 upsert 能力**（UPDATE→INSERT 分支），
  含隔离闸 `profile.userId() == userId`。
- **关键新事实**：当前**没有任何代码路径创建 profile 行**——注册只写 `users`
  （`UserRegistrationService` 无 profile 依赖；`user_profiles` 迁移 V3 也未生成）。
  即维持 404 语义不变的话，**新用户永远无法创建档案**（首次 PUT 必 404，且无其它入口）——
  这是一条死路，不是保守，是功能缺口。

### 3.3 两方案行为与影响

| 方案 | 首次保存 | 并发首次写入 | 租户隔离 | 对注册流程 |
|---|---|---|---|---|
| **upsert**（提案） | PUT 创建档案行 | 两请求同时 INSERT → 第二个撞 `UNIQUE(user_id)` 抛 `DuplicateKeyException` → **若不处理会 500**；实现时须捕获并按幂等转为重试更新（或 409，二选一需实现期定） | 不变：userId 只来自 Provider，save 闸保留 | **零改动**（推荐，不动已验证的注册链） |
| **404**（现状） | PUT 必失败 → 新用户无法建档（功能缺口） | 不存在该并发面 | 不变 | 需改注册：注册成功后 INSERT 空 profile 行（触碰 C4 已验证链路 + 依赖 V3 迁移先执行） |

### 3.4 结论

- 标记 **CONFLICT**（提案 upsert vs 现状 404，二选一）。
- 推荐 **upsert**：仓库能力已在、注册链零改动、原"不具备用户判定能力"的理由已被 C2-b 的
  `UserRepository.findById` 化解，且避免"新用户永远无法建档"的死路。
- 并发首写冲突的处理方式（幂等重试更新 vs 返回 409）属实现期细节，随裁决一并确认。
- **NEEDS_USER_DECISION**（C4 登记的 T15-2）。按提示词要求，**未修改**当前 404 语义。

---

## 4. D3：summary 长度限制

### 4.1 提案原文与位置

> B1 §4.3 L140："`summary` | `string \| null` | 否 | ≤ **2000** 字符（**新增建议**） | **候选** | 列类型 `TEXT`【候选】；`TEXT` 上限 65,535 **字节**，不设应用层上限等于接受 64 KB 输入（DoS 面）"

> B1 §4.3 L147（诚实标注）："`summary` 的 2000 字符上限、数组的 20×100 上限**都没有上游依据**，
> 是本次新增建议（标记为 `RECOMMENDED-NEW`）。……**上限值本身需要人确认**，否则就是我在替产品定规则。"

**B1 原文明确为 2000** ✓（但 B1 自我声明该值无上游依据、需人工确认）。

### 4.2 Java 字符长度 vs 数据库字段长度

| 层 | 计数方式 | 2000 字符输入的实际占用 | 结论 |
|---|---|---|---|
| Java `String.length()` | UTF-16 码元（增补字符如 emoji 计 2） | 最多 2000 码元 | 校验执行点 |
| MySQL `TEXT`（utf8mb4） | **字节**（上限 65,535） | UTF-8 最多 4 字节/增补字符 → 2000 字符 ≤ **8,000 字节** | 距上限余量 >8 倍，**不存在截断/超列风险** |
| （参照）`VARCHAR(200)` | MySQL 按**字符**计 | Java 计数 ≥ MySQL 字符数（增补字符 Java 计 2、MySQL 计 1）→ Java 校验**等于或严于**数据库 | 无 Unicode 计数漏洞 |

**结论**：存在 Unicode 计数差异（UTF-16 vs 字符 vs 字节），但在 2000/TEXT 组合下所有差异方向
都是"Java 校验更严或相等"，无静默截断、无超列风险。应用层 2000 字符校验是唯一有效执行点。

### 4.3 当前代码行为与超限错误码

- 当前领域 `UserProfile` 构造器 L66-68：summary **刻意不设人为上限**（"字符上限由数据库字节
  长度决定"）——若批准 2000，实现时需在 DTO 加 `@Size(max=2000)`（或领域加常量）。
- **实现期注意**：领域现有 headline/location 超限抛 `IllegalArgumentException`，该异常当前
  **无 HTTP 映射（会 500）**——实现时必须在 DTO 层校验拦截（→ 40001 + `data.errors[]` 字段明细），
  不能依赖领域异常兜底。
- 超限错误码：**400 `40001`**（B1 §4.5 L168 明示"含超长"；api-convention §4 `400xx`=参数/格式错误
  → **CONFIRMED** 映射，无新码）。

### 4.4 结论

- 值 2000：**RECOMMENDED**（B1 明确值，无上游依据）+ **NEEDS_USER_DECISION**（确认或另定）。

---

## 5. D4：数组字段数量限制

### 5.1 提案原文与位置（逐字段）

> B1 §4.3 L142："`targetRoles` | `string[] \| null` | 否 | 元素非空白；**建议** ≤ 20 项、每项 ≤ 100 字符 | 列类型**明确**（JSON），**JSON 结构待决** | `database-design` L211 `target_roles(JSON)`"
> B1 §4.3 L143："`workplacePrefs` | … 同上 |"
> B1 §4.3 L147："数组的 20×100 上限**都没有上游依据**……**上限值本身需要人确认**"

上游列类型核对 ✓：DB L211 "字段 headline, summary, location, years_experience, target_roles(JSON),
workplace_prefs(JSON)"；DDL L188-189 两列 `JSON`【明确】。

### 5.2 逐项明细

| 字段 | 建议上限 | 空数组语义 | null / 缺省语义 | 数据库存储 | 超限错误码 |
|---|---|---|---|---|---|
| `targetRoles` | ≤20 项 × 100 字符（RECOMMENDED-NEW，**无上游依据**） | B1 **未定义**；当前领域归一 `[] → null`（`normalizeList`，避免 NULL 与 `'[]'` 双真相） | B1 §4.2 L132："null 与字段缺省等价，均表示'置空'" ✓（与 Q-C 裁决一致） | `JSON` 列【明确】；内部结构 provisional `List<String>`（G-JSON） | 400 `40001` |
| `workplacePrefs` | 同上 | 同上 | 同上 | 同上 | 同上 |

**一处细节差异（登记，非阻断）**：B1 §4.4 响应示例出现 `"targetRoles": []`，而当前领域把空数组
归一为 `null`——实现时响应体将呈现 `null`（或字段省略，取决于序列化策略），与示例字面不一致。
需在实现期按已批准的归一语义输出（建议响应同步归一呈现），或由用户裁决响应呈现形态。

### 5.3 结论

- 上限值 20×100：**RECOMMENDED** + **NEEDS_USER_DECISION**（B1 自证无上游依据）。
- 元素非空白拒绝：**CONFIRMED**（Q-C/B1 §4.2 与领域 `normalizeList` 一致，已有测试）。
- 空数组语义：**UNDEFINED**（B1 未明说）→ 当前领域行为已定义（归一 null），维持即可。

---

## 6. D5：错误码与 JSON 结构

### 6.1 逐项核对

| 场景 | B1 提案（位置） | 当前 ApiErrorCode | api-convention §4 依据 | 结论 |
|---|---|---|---|---|
| 成功 | 统一包络 `code/message/data/timestamp/requestId`（§3.2 L56-69、§4.4 L150-160） | `ApiResponse` 已实现同形状 | §2 统一响应包络 | **CONFIRMED**（零冲突） |
| 404 资料不存在 | `40402`（§3.3 L78："该用户尚无档案"） | **不存在**（仅 `NOT_FOUND(40401)` 通用） | 404xx=资源不存在；"404 而非 403 表示不属于你"（防探测） | **CONFLICT/UNDEFINED** → 需新增 `40402 PROFILE_NOT_FOUND`（**NEEDS_USER_DECISION**） |
| 400 参数校验 | `40001` 字段校验（含超长/数组空白）、`40002` JSON 语法（§4.5 L168-169） | 两者均已实现 | 400xx | **CONFIRMED**（复用） |
| 401 未认证 | `40101`（§3.3 L79） | 已实现 | 401xx | **CONFIRMED** |
| 403 权限不足 | B1 失败表**不含 403** | 403xx 区间存在（40301 为 CSRF 专用） | 403xx | **CONFIRMED**：资料端点无需 403——userId 只来自 Provider，无跨用户路径，403xx 区间保留不新增码 |
| 503 服务不可用 | `50301`（§3.3 L80："认证能力尚未接入（当前状态）"；§3.4 关键设计点：503 与 401 必须分开） | 已实现（`IdentityUnavailableException` → 50301） | 503xx=依赖不可用/未就绪 | **CONFIRMED**（B1 §3.4 与 C2-c 已实现语义完全一致） |
| 422 业务拒绝 | `42201` 预留（§4.5 L171"如未来加入敏感词/合规校验"） | 已存在 `BUSINESS_ERROR(42201)` | 422xx | **CONFIRMED**（预留即可，本端点不实现 422 逻辑） |
| 500 | `50001`（§3.3 L81、§4.5 L173） | 已实现 | 500xx | **CONFIRMED** |
| 字段级 details | 请求体校验失败给字段明细（§4.3 校验表 + 统一规范） | `data.errors[]` = `FieldViolation{field, reason}`（40001 唯一例外形状，E.2-A/E.2-B 已实现并有契约测试） | §2.3/§3 | **CONFIRMED**（复用，不新建结构） |
| timestamp | UTC ISO-8601 `Z` 结尾、毫秒 3 位（§3.2 L67 示例） | 已实现（UTC 毫秒截断） | §2.1 L41 明文 | **CONFIRMED** |

### 6.2 结论

无新错误码体系；唯一缺口是 **`40402 PROFILE_NOT_FOUND`**（无论 D2 选哪种语义，E-1 GET 都需要它）。
新增码值属 api-convention §4 已批准的 404xx 区间，属"分配值"而非"新区间"，但按本阶段纪律仍列
**NEEDS_USER_DECISION**，不擅自写入枚举。

---

## 7. 尚缺少的最小用户决定（按依赖序）

| # | 决定 | 选项 | 推荐 |
|---|---|---|---|
| U-1 | **路径**（D1） | ① `GET/PUT /users/me/profile`（B1 原案）；② `PUT /users/me`（资源合并，需重定义 A-6 形状） | ① |
| U-2 | **更新语义**（D2） | ① upsert（注册零改动；并发首写需 `DuplicateKeyException` 处理）；② 维持 404（**必须**同时给注册流程加建档，否则新用户无法建档） | ① |
| U-3 | **summary ≤2000**（D3） | 批准 2000 / 另定值 / 不设上限 | 批准 2000 |
| U-4 | **数组 ≤20×100**（D4） | 批准 20×100 / 另定值 / 不设上限 | 批准 20×100 |
| U-5 | **新增 40402 PROFILE_NOT_FOUND**（D5，E-1 GET 必需） | 批准 / 改用其它 404xx 值 | 批准 40402 |
| U-6（遗留） | `target_roles`/`workplace_prefs` JSON 内部结构定稿 | ① 维持 provisional `List<String>`；② 对象数组（DTO/前端改） | ①（先上线，结构变更走新裁决） |
| U-7（细节） | 空数组在**响应体**的呈现 | ① `null`（与领域归一一致）；② `[]`（与 B1 §4.4 示例字面一致） | ① |

## 8. 影响评估（裁决批准后）

| 层 | 影响 |
|---|---|
| **数据库** | 无新表、无新列（5 字段全部落 `user_profiles` 既有设计）。需生成并执行 **V3 迁移**（`user_profiles` DDL，DDL-spec §3.2 已有完整列定义；C4 登记未生成）。upsert 方案下 `UNIQUE(user_id)` 天然是并发首写的最终约束。若 U-2 选 ②，还需注册链路加 INSERT。 |
| **后端** | 新增 `UserProfileController`（2 端点）+ 守卫清单登记 2 路径；DTO 加 `@Size`（按 U-3/U-4）；`ApiErrorCode` +40402（按 U-5）；`UserProfileService` 按 U-2 调整（upsert 分支或保持 404）；领域 `IllegalArgumentException` 必须由 DTO 层校验前置拦截（否则 500）。 |
| **前端** | `ProfileView` 从"只读账号卡"扩展为"账号卡 + 档案编辑表单"（5 字段，PUT 全量回传）；409（若 U-2 选 409 方案）/40001 明细/40402/40101/50301 的错误反馈沿用既有模式；无 localStorage 写入；后端未批准前**不得**虚构保存成功（现状保持）。 |

## 9. 未批准事项清单（维持原状，本阶段一律未实施）

| ID | 事项 | 状态 |
|---|---|---|
| T15-1 | 路径 | RECOMMENDED，待 U-1 |
| T15-2 | upsert vs 404 | CONFLICT，待 U-2 |
| T15-3 | summary/数组上限值 | RECOMMENDED-NEW，待 U-3/U-4 |
| T15-4 | 端点错误码集合 | 除 40402 外 CONFIRMED，40402 待 U-5 |
| T15-5 | JSON 内部结构 | provisional，待 U-6 |
| P-1 | 40301 文案 | 前序遗留，待确认 |
| P-2 | 停用撤销 reason=admin | 前序遗留，冻结值内，待确认 |
| — | ADR-004 | **Draft 保持**，未经批准不作为冻结规范引用 |
| — | `user_profiles` 迁移（V3） | 未生成、未执行（属 T-15 批准后的实施项） |

## 10. 自查记录（对照原始文件）

- B1 §2/§3/§4/§6/§7/§8 逐段重读，引用行号（L30-38/L78-92/L140-148/L175/L202-241）与原文一致；
- 上游依据复核：DB L211（JSON 列）、DDL L184-194（候选类型与缺口）原文一致；
- 当前代码复核：`UserProfileService`（404 语义，L63-66）、`UserProfile`（summary 无上限，
  L66-68；`[] → null` 归一，L144-154）、`UserProfileUpdateRequest`（无 summary/数组上限，
  L36-46）、`UserProfileRepository`（隔离约束）、`JdbcUserProfileRepository`（upsert 能力 +
  隔离闸）、`ApiErrorCode`（无 40402；40001/40002/40101/40901-2/42201-2/50301 存在）；
- `api-convention.md` §2（包络/timestamp）、§4（区间表）、§3（状态码语义）逐条对照；
- **标记纪律**：所有仅出自 B1 的值（路径/2000/20×100/upsert/40402）均为 RECOMMENDED 或
  NEEDS_USER_DECISION，**无一处写成 CONFIRMED**；CONFIRMED 仅用于已有正式批准依据的项
  （Q-C 语义、api-convention 区间、已实现错误码、统一包络）；
- 生产代码 / DDL / 迁移 / 依赖 / .env：**零改动**；未连接数据库；未执行 SQL。

**等待用户对 U-1~U-7 裁决后，方可进入 T-15 实施阶段。**

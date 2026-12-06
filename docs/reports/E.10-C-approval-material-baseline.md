# E.10-C 第一阶段：材料版本审查与审批闭环——只读基线核验

- 阶段：E.10-C 第一阶段（只读；未修改任何生产代码、测试代码、配置、迁移或数据库）
- 核验时间：2026-11-30 17:56–18:10（GMT+8）
- 分支 / 开发容器：Windows 本机 + Git Bash；Docker Desktop **未运行**（仅查询，未启动）
- 结论摘要：既有审批基础设施（E.6-C / E.7-D / E.7-F-E / E.7-F-F-B）**完整可用**，材料版本链路（E.6-A / E.6-B）**已接通生成与版本化**；但"材料版本审查 + 审批闭环"存在 **1 个 P1 语义缺陷、3 个 P2 能力缺口**，另有 5 项 P3 问题与 2 项测试缺口。本轮未修改任何文件。

---

## 1. 工作区基线

### 1.1 仓库与环境

| 项 | 值 |
|---|---|
| 仓库根 | `E:\WorkBuddy\JobPilot AI\jobpilot` |
| 实际 Java 工程 | `jobpilot/server`（Maven Wrapper；Spring Boot 4.1.3 / Java 17） |
| 前端工程 | `jobpilot/web`（Vue 3 + Vite + Element Plus） |
| AI 服务 | `jobpilot/ai`（FastAPI；本阶段未涉及） |
| Git 分支 | `main` |
| **Git commit 数** | **0**（`git rev-list --count HEAD` 报 `fatal: ambiguous argument 'HEAD'`，`your current branch 'main' does not have any commits yet`） |
| `git status --short` | 全部为未跟踪（`?? .env.example`、`?? ai/`、`?? docs/`、`?? server/`、`?? web/` 等），无已跟踪文件被修改——因仓库从未提交，**无法用 Git 证明"零改动"**，故本报告用逐文件 SHA-256 作为基线证据 |
| `app.persistence.mode` | `memory`（`server/src/main/resources/application.yml` L58-60） |
| 可靠性标记 | `persistence=in_memory` / `reliable=false`（`ApprovalController.ApprovalView.from` L167-171 硬编码；响应头由 `ApprovalReliabilityHeaderFilter` 注入，`ApprovalConfiguration` L54-63 注册） |
| Docker | `docker info` → `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine`。**未启动、未连接、未执行任何 SQL/迁移** |
| 真实数据库可用性 | **不可用**；`jobpilot` 主库与 `jobpilot_test` 本轮均未连接 |

### 1.2 V1–V18 迁移清单与 SHA-256（`server/src/main/resources/db/migration/`）

| 文件 | SHA-256 |
|---|---|
| V1__create_users.sql | `9c1fbb91c2d4faa4c5c1e6fbfc0683637fbd4ae9c159851a93ce1a5ab523a502` |
| V2__create_user_sessions.sql | `b90002ece85a93df8b48c00d80725e04e2e0ff2d9431292ec96dbe22af032254` |
| V3__create_user_profiles.sql | `604febdb27ef8485f7cdb977f83522e6a01ac09db5694a379a5e6bdffbc4ce13` |
| V4__create_resumes.sql | `f53cc1c49b01ff82d353e1ec5221132e7f61ade0821892ba88ac89ff81ad6384` |
| V5__create_resume_versions.sql | `2a86579f53a2b2d30992dd302be9eb098dbf576223412b75bfc417bbe011ec5c` |
| V6__alter_resumes_add_current_version_fk.sql | `9a78bb8652960fd11667f87125c3e11657d061e6cf70e7f626b76d7b514c7a9b` |
| V7__create_jobs.sql | `cf3c32564868fe226ba391fc2dc26f9fa1a47076f31ba445500834ccaad8fd0a` |
| V8__create_job_field_provenance.sql | `8f8200e3a7dc4866dbda983a7646107aebfd5ce9d22ab50d323b88ce72b8637b` |
| V9__create_job_matches.sql | `e8b0f9c94deddf98f20983100a66697646e7f9dc4fa364117438e4472b404ec0` |
| V10__alter_jobs_add_user_id_unique.sql | `60cfdfd9df6d9b768a5f54374b69da3d6e3986968fa66186586c65a254f66b33` |
| V11__alter_job_matches_decisions.sql | `7643f6def0b8a5c49fc32cee0e295f1c502027756d62e2c12432ac59886ee654` |
| V12__create_action_logs.sql | `d8d90da19cc3a95fe3764d7fac38489cb9b74d645f173e99303ece34b5a7059d` |
| V13__create_claims.sql | `d8b6c228da4a401e3ddb7f0b9a82feff3e4f7edb449024fb3356451599596121` |
| V14__create_claim_evidence.sql | `7cd1fe64dcc3193b68ef8bfd09c7e308298ec28459f9bbf747d70bbe4a45340d` |
| V15__create_applications.sql | `f71eada25247629f8573fc9c0acb144ab306ebdff1b707cca6c5085f8cb08f6c` |
| V16__create_application_versions.sql | `b6b98e2d3db67776df2c67c5be108a5492ec356c9ea45d0f073e8c678e2b115d` |
| V17__create_generation_claim_refs.sql | `c2dd81bc1e09289cbdb9c02c5633df5faa5d4d67ed8f18ec9dca3de348bc1d2b` |
| V18__create_approvals.sql | `47b1a6eb12b0ac06b59a1e71fb9c973d6b3be9fcbf485474e85f007196fbf5fd` |

- V1–V18 共 18 个文件，**无 V19**。V11 哈希与本会话 E.7-F 修复后记录一致（`7643f6de…`），说明 V11 未被再次触碰。
- `approvals`（V18）冻结关键约束，本轮仅引用、未修改：
  - `UNIQUE KEY uk_approvals_app_type_no (application_id, content_type, version_no)`（V18 L49）——**不含 status**，键位一经占用永久属于该行；
  - `fk_approvals_user_app_version (user_id, application_id, application_version_id) → application_versions(user_id, application_id, id)`（V18 L51-53）；
  - `content_hash CHAR(64) ascii_bin NOT NULL`（V18 L40）；`status ENUM('drafted','reviewed','approved','voided','consumed')`（V18 L42）。

### 1.3 参考报告（已存在，本轮只读引用）

| 报告 | 状态 |
|---|---|
| `docs/reports/E.7-F-E-approval-concurrency-and-audit-fix.md` | 存在（并发批准锁顺序 + F-3 REQUIRES_NEW） |
| `docs/reports/E.7-F-F-A-approval-reapproval-semantics-audit.md` | 存在（重批语义 A–F 场景矩阵） |
| `docs/reports/E.7-F-F-B-approval-reapproval-unification.md` | 存在（方案 A + 40911 落地） |
| `docs/reports/E.10-A-claim-facts-matching-consumption.md` | 存在 |
| `docs/reports/E.10-B-claim-material-generation-baseline.md` | 存在 |
| `docs/reports/E.10-B-jdbc-integration.md` | 存在（7 例中 1 例 PASS / 6 例 BLOCKED） |
| `docs/reports/E.10-C-approval-material-baseline.md` | **本报告（新建）**，此前不存在，无冲突 |

### 1.4 关键源文件基线 SHA-256（第二阶段 diff 基准）

| 文件 | SHA-256 |
|---|---|
| `server/.../approval/web/ApprovalController.java` | `db5ea4fcd5a3958cbf7bed1af96c1bceae1d4e318339406933255d818f036871` |
| `server/.../approval/service/ApprovalService.java` | `fd24214b06eb845a4b8d50cc199f1eb044eca12e5bd7ed93f981de93ab76b026` |
| `server/.../approval/repository/InMemoryApprovalRepository.java` | `c48a66edbe1c1e57ed7ff2f9b1b2852fee494123cd454690f27bb8e45c79aa7f` |
| `server/.../approval/repository/JdbcApprovalRepository.java` | `6735549c964afa733e7ad64f079a0a657ef4a778c9106e8db939f714820c94b4` |
| `server/.../application/web/ApplicationController.java` | `9512cb7144b46cf0327a7954862b5e401bc76d5047bda9636f4cd33512a389d5` |
| `server/.../application/service/ApplicationService.java` | `e6f82e8717d4f9b71b85717794867c42a4c5e65b6b82b40927144cc38116896c` |
| `web/src/components/ApprovalPanel.vue` | `e9042e1d7555005aee0ef78033b5549cb9150662aefb0fc12115ff9b8c3a866c` |
| `web/src/views/ApplicationDetailView.vue` | `cfcaca6970e685108cbcf7545b4f69bf0232f8dd3ba97d6c7a45a4f8fc2d04b9` |
| `web/src/api/applications.ts` | `0443e19083578eb3c6ff4d3a2499805dcaf70efe7ae3c534d47db895d32996ec` |
| `web/src/api/approvals.ts` | `69941909cd43627492edf1dbf4dbd15ca33b57211982ca39a9033a44913c0987` |

---

## 2. 审批完整调用链

```mermaid
flowchart TD
    A["POST /api/v1/applications/{applicationId}/approvals<br/>ApprovalController.approve L54-65"] --> B["CurrentUserProvider.requireCurrentUserId()<br/>userId 仅来自认证上下文"]
    B --> C["ApprovalService.approve L129-201<br/>@Transactional(rollbackFor=Exception)"]
    C --> D["synchronized(approveLock) L132<br/>仅本 JVM"]
    D --> E["① lockApplicationForApproval L140<br/>JDBC: SELECT id FROM applications ... FOR UPDATE<br/>内存: no-op"]
    E --> F["② applications.findByIdAndUserId L143-144<br/>→ 40409"]
    F --> G["versions.findVersion(userId, applicationId, versionId) L146<br/>→ 40410（含 versionId∉该申请 / 跨用户）"]
    G --> H["expiresAt 必须晚于 now L148-150<br/>→ 40001"]
    H --> I{"③ findByIdentityForUpdate<br/>(userId, appId, versionId) L161<br/>当前读 FOR UPDATE"}
    I -->|"APPROVED"| I1["幂等返回既有记录 L165-167<br/>不新建 / 不重复审计"]
    I -->|"VOIDED / CONSUMED / 其它"| I2["rejectAudit.recordReapprovalRejected<br/>REQUIRES_NEW 独立提交 L170-172<br/>→ 40911 L173-175"]
    I -->|"无行"| J["④ findApprovedByApplicationAndKindForUpdate<br/>当前读 L180-189<br/>逐条 compareAndVoid + 审计 approval_void<br/>reason=superseded_by_new_approval"]
    J --> K["insert APPROVED<br/>{versionId, version.contentHash(), version.versionNo(), userId} L193-196"]
    K --> L["auditLog.append(approval_request) L197-198"]
    L --> M["返回 ApprovalView（persistence=in_memory, reliable=false）L158-172"]

    N["POST /api/v1/approvals/{id}/consume<br/>ApprovalController.consume L111-121"] --> O["ApprovalService.consume L209-252<br/>@Transactional"]
    O --> P["require(userId, approvalId) L289-295<br/>→ 40411（跨用户不泄露存在性）"]
    P --> Q{"status!=APPROVED 或 consumedAt!=null<br/>L215-220"}
    Q -->|是| Q1["rejectAudit(REQUIRES_NEW) + 40910"]
    Q -->|否| R{"expiresAt!=null 且 now>=expiresAt<br/>L221-224"}
    R -->|是| R1["rejectAudit + 42209"]
    R -->|否| S{"versionId != approval.applicationVersionId<br/>或 contentHash 不等 L226-231"}
    S -->|是| S1["rejectAudit + 42208"]
    S -->|否| T{"findCurrent(userId, appId, contentType).versionNo<br/>&gt; approval.versionNo L232-239"}
    T -->|是| T1["rejectAudit + 42210"]
    T -->|否| U["compareAndConsume CAS L242-248<br/>status=CONSUMED AND consumed_at IS NULL<br/>AND (expires_at IS NULL OR expires_at &gt; now)"]
    U -->|"affected=0"| U1["rejectAudit + 40910（并发落败）"]
    U -->|"affected=1"| V["auditLog.append(approval_consume) L249-251"]

    W["POST /api/v1/approvals/{id}/void<br/>L98-104"] --> X["voidApproval L255-267<br/>仅 APPROVED 可撤销 → 否则 40910<br/>compareAndVoid CAS"]
    Y["GET /api/v1/applications/{id}/approvals<br/>L68-76"] --> Y1["listForApplication L275-281<br/>先校验申请归属 40409<br/>再 findByUserId 后内存过滤 applicationId"]
    Z["GET /api/v1/approvals/{id}<br/>L79-85  +  /audit L88-95"] --> Z1["detail L270-272 / auditTrail L284-287<br/>均先 require(userId) 40411"]
```

**关于"是否存在自动批准/自动投递入口"**：`ApprovalController` 只有 6 个端点（approve / list / detail / audit / void / consume），**无自动批准**；全仓库 `consume(` 的唯一调用方是 `ApprovalController` L117（`grep -rn "\.consume("` 仅命中此一处），即**当前无执行/投递调用方**；`grep -rniE "deliver|sendEmail|submitApplication|zhipin|lagou"` 在 `src/main/java` 零命中。

---

## 3. 材料版本完整调用链

```mermaid
flowchart TD
    A["POST /api/v1/applications<br/>ApplicationController.create L69-86"] --> A1["ApplicationService.create L101-163<br/>@Transactional"]
    A1 --> A2["校验职位 40405 / 简历版本 40404 / 匹配一致性 42201"]
    A2 --> A3["UQ(user_id, job_id) → 40908"]
    A3 --> A4["applications.insert(drafted, manual)"]
    A4 --> A5["store.appendVersion(kind=resume, cause=CREATE,<br/>generator=manual-create) L149-151"]
    A5 --> A6["失败 → softDelete 同事务标记 + 异常传播 L153-162"]

    B["GET /api/v1/applications/{id}/versions<br/>L122-130"] --> B1["ApplicationService.versions L206-209<br/>requireApplication 40409"]
    B2["GET /api/v1/applications/{id}/versions/{versionId}<br/>L133-141"] --> B3["ApplicationService.version L212-215<br/>requireApplication + store.findVersion → 40410"]

    C["PUT /api/v1/applications/{id}/content<br/>L144-154"] --> C1["ApplicationService.editContent L222-235"]
    C1 --> C2["requireApplication 40409<br/>空白 → 40001；&gt;200000 → 40001"]
    C2 --> C3["store.appendVersion(cause=USER_EDIT,<br/>generator=manual-edit) L233-234<br/>versionNo 按 kind 递增；旧版本原样保留"]

    D["POST /api/v1/applications/{id}/generate<br/>L196-212"] --> D1["MaterialGenerationService.generate L147-232<br/>@Transactional"]
    D1 --> D2["① 申请/职位/简历版本/匹配 全部租户校验"]
    D2 --> D3["② claimService.factsForGeneration<br/>空 → 422 42207（不建版本）"]
    D3 --> D4["③ 摘录证据逐字锚点校验（失败 500 失败关闭）L273-298"]
    D4 --> D5["④ 生成器只返回 Claim ID 有序集合 L190-192<br/>unknown/重复 → 500 fail-closed L239-270"]
    D5 --> D6["⑤ MaterialContentAssembler 服务端组装正文 L202-203"]
    D6 --> D7{"⑥ findCurrent(kind) 是否存在<br/>L208-212"}
    D7 -->|否| D8["cause=CREATE"]
    D7 -->|是| D9["cause=REGENERATE"]
    D8 --> D10["appendVersion(assembled.content(),<br/>generator=generation:local-template-v1)"]
    D9 --> D10
    D10 --> D11["⑦ save refs（一次性定格）L305-330<br/>失败 → removeVersion 精确补偿 L224-231"]

    E["GET/POST /api/v1/applications/{id}/generation-refs<br/>L157-188"] --> E1["ApplicationService.refs / recordRefs L247-298<br/>D-1 最新 verified / D-2 / pending_identity 42204<br/>已定格 40909"]
```

### 3.1 `cause` 取值映射（实际调用点）

| cause | 产生位置 | 是否可达 |
|---|---|---|
| `create` | `ApplicationService.create` L151（`manual-create`）；`MaterialGenerationService` L208-212 当该 kind 无版本 | 可达 |
| `user_edit` | `ApplicationService.editContent` L234（`manual-edit`） | 可达 |
| `regenerate` | `MaterialGenerationService` L211（该 kind 已有版本再生成） | 可达 |
| `refine` | 无任何调用点（`ApplicationVersionCause` L25 自述"预留"；全仓 `grep REFINE` 仅命中定义与文档） | **不可达** |

**结论**：`refine` 是已批准但未实现的取值，**不是缺陷**（枚举四值冻结，不得增删）；但这也意味着"精修"业务动作在当前系统中不存在，任何"refine 版本"的说法都不成立。

### 3.2 版本不可变性与存储形态

- 内存：`ApplicationMaterialStore.appendVersion` L71-96，`synchronized` 内"取 max(versionNo)+1 → put"，**没有任何 update 入口**；仅 `removeVersion` L183-194（生成失败补偿专用，精确按 versionId 删除）。
- JDBC：`JdbcApplicationVersionRepository.appendVersion` L108-151（`MAX+1` + 撞 UQ 重试 5 次）、`findCurrent` L170-175（`ORDER BY version_no DESC LIMIT 1`）、`removeVersion` L186-189（先删 refs 再删版本，RESTRICT 外键顺序）。
- 正文存储：内存为 record 字段；JDBC 为 `content_json = {"text": ...}`（L191-207，JsonMapper 序列化，缺 `text` 键抛异常，**不给默认空正文**）。
- **不可变性的边界（P3）**：`ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION = 50`（L38）且 `trimIfNeeded` L223-233 会**静默删除最旧版本**（不报错、不审计），与本类"历史不可变"的表述冲突。仅内存模式存在；JDBC 无裁剪。

---

## 4. content_hash 计算与验证机制

### 4.1 唯一真相源

`application/domain/ContentHash.java` L21-29：`SHA-256(content.getBytes(UTF_8))` → `HexFormat` 小写十六进制 64 位。内存 Store 的 `sha256Hex`（L236-238）与 JDBC 适配器（L117）**都委托此工具**，因此两种实现哈希逐字节一致。

### 4.2 计算时机（只有两处写入口）

| 写入点 | 位置 | 哈希来源 |
|---|---|---|
| 内存追加版本 | `ApplicationMaterialStore.appendVersion` L90-92 | `sha256Hex(content)`，**同一语句内由正文计算** |
| JDBC 追加版本 | `JdbcApplicationVersionRepository.appendVersion` L117 | `ContentHash.sha256Hex(content)`，写库前计算 |

领域层再校验格式：`ApplicationVersion` L52-54 强制 `[0-9a-f]{64}`。

### 4.3 审批如何取得哈希（客户端不可指定）

- `ApproveRequest` 只有 `versionId` + `expiresAt`（`ApprovalController` L128-131），**没有 contentHash 字段**；
- `ApprovalService.approve` L193-196 从 `version.contentHash()` 取值，连同 `version.kind()`、`version.versionNo()` 一并写入审批行；
- 因此审批的 `{applicationVersionId, contentHash, contentType, versionNo}` 四元组**全部来自服务端版本记录**。

### 4.4 验证时机（仅消费时）

`ApprovalService.consume` L226-231：客户端回传的 `versionId` 必须等于 `approval.applicationVersionId`，且 `contentHash` 必须等于 `approval.contentHash`，否则 42208。前端消费入口**未暴露**（`approvals.ts` L8-9 明确禁止），当前仅 API 级可用。

### 4.5 哈希相关的两个空白（P3，需登记）

1. **批准时不重算哈希**：`approve` 直接信任 `application_versions.content_hash` 列/字段。若该列被带外篡改（直接 SQL），审批会绑定被篡改的哈希，随后只要客户端回传同一篡改值即可通过 42208 校验。属纵深防御缺口，非当前可用攻击面（无 DDL/DML 变更途径）。
2. **JDBC 路径无"列值 == sha256(正文)"断言**：`MaterialGenerationJdbcIntegrationTest` 内 `grep content_hash` 零命中；内存路径有断言（`ApplicationServiceTest` L150、L257；`ApplicationVersionCauseTest` L124）。

---

## 5. 版本与审批的绑定关系

```
approvals (V18)
  ├─ user_id, application_id                     ← 必须属于同一用户与同一申请（FK-C11）
  ├─ application_version_id                       ← 复合外键 (user_id, application_id, id) → application_versions（FK-C10）
  ├─ content_type   = application_versions.kind   ← 服务端取值，客户端不可指定
  ├─ version_no     = application_versions.version_no
  └─ content_hash   = application_versions.content_hash
  UNIQUE (application_id, content_type, version_no)   ← 不含 status；键位永久归属
```

| 绑定问题 | 结论 | 证据 |
|---|---|---|
| 审批是否绑定明确 application？ | 是 | `ApprovalService.approve` L193-196 写入 `application.id()`；`findVersion` 同时以 `applicationId` 过滤（L146） |
| 是否绑定明确 application_version？ | 是 | 同上，`version.id()`；DB 复合外键三重约束 |
| 是否绑定 content_type / version_no / content_hash？ | 是 | 全部取自 `version`（L193-196） |
| 是否可能批准"别的申请的版本"？ | 否 | `versions.findVersion(userId, application.id(), versionId)` → 不匹配即 40410；`ApprovalServiceTest` ④ 覆盖 |
| 是否可能跨用户？ | 否 | 所有查询带 `user_id`；跨用户统一 40411/40409/40410（`require` L289-295） |
| 审批是否只授权精确内容？ | 是 | 消费时版本 + 哈希双校验（L226-231）→ 42208 |
| 旧审批是否会作用于新版本？ | 否 | 版本不匹配 → 42208；即使版本匹配，版本水位更高 → 42210（L232-239） |

---

## 6. 编辑 / 再生成后旧审批的行为

### 6.1 实际行为（如实记录）

| 动作 | 旧 APPROVED 审批的状态 | 旧审批能否消费 | 证据 |
|---|---|---|---|
| 用户编辑 → 新版本 v(N+1) | **仍为 `approved`**（不解绑、不自动作废） | 否 → 42210 | `ApplicationApprovalWorkflowTest` ⑤（L212-219）；`ApprovalServiceTest` ⑥（L214-234） |
| 再生成（regenerate）→ 新版本 | 同上 | 否 → 42210 | `MaterialGenerationService` L208-215 产生更高 versionNo |
| 用户对新版本重新批准 | 旧版 APPROVED **被自动置 VOIDED**，审计 `approval_void` + `reason=superseded_by_new_approval` | 否 → 40910（已作废） | `ApprovalService.approve` ④ L180-189；`ApplicationApprovalWorkflowTest` ⑥（L221-240） |
| 用户主动撤销 | 置 VOIDED，审计 `user_revoked` | 否 → 40910 | `voidApproval` L255-267 |

**语义口径（与冻结约束一致）**：审批是"对某个确切版本内容的最终决定"，因此**编辑不会吊销审批记录本身**，而是让它在消费时因"版本水位更高"失效。这是 fail-closed 的，不是"旧审批能授权新内容"。

### 6.2 由此产生的两个真实问题

**P1（新发现，A–F 矩阵未覆盖）——批准"更旧的、从未审批过的版本"会作废更新版本的有效批准**

`approve(v_old)` 且 `v_old` 此前**没有任何审批行**时：

1. ③ `findByIdentityForUpdate(v_old)` → 空 → 不做 40911 拦截（L161-176）；
2. ④ 无条件按 `(application, kind)` 取全部 APPROVED（**不比较 versionNo 新旧**），把 `v_new` 的 APPROVED 作废（L180-189，reason 写成 `superseded_by_new_approval`——方向恰好相反）；
3. ⑦ 插入 `v_old` 的 APPROVED，唯一键 `(app, kind, version_no_old)` 空闲，**插入成功**。

结果：当前版本 `v_new` 失去唯一有效批准；`v_old` 得到一条**永远无法消费**的 APPROVED（消费必被 42210 拒绝）；且该 `(app, kind, old_version_no)` 键位被永久占用，未来对 `v_old` 的任何批准都会 40911。

- 可达性：后端 API 接受任意 `versionId`（`ApproveRequest.versionId`），**不校验"必须是当前版本"**；前端当前只暴露"批准当前版本"（`ApprovalPanel.vue` L102-123、L180-188），因此正常 UI 不可达，但 API 可达（脚本/旧前端/未来页面）。
- E.7-F-F-A 的场景矩阵 B/D 只覆盖了"旧版本此前 APPROVED 或 VOIDED"两种前置；**"旧版本从无审批行"是矩阵缺口**。
- 置信度：**代码推断，确定路径**（无需运行即可判定；因禁止写测试文件，本轮未加用例）。

**P2——"内容已变化"只有消费时才被发现，编辑路径不做任何标记**

`ApplicationService.editContent`（L222-235）与 `MaterialGenerationService.generate` 不知道审批存在，也不打任何"审批已过期"标记。前端只能靠"审批 versionNo < 当前 versionNo"自行推导（`ApprovalPanel.vue` L67-75、L283-289），且**仅在选中该 kind 时才可见**。

**P2——消费路径的时间窗（RR 快照）**

`consume` 的第一条语句 `require()`（L212 / L289-295）是普通一致性读，在 JDBC（MySQL 默认 REPEATABLE READ）下**此时刻建立读视图**；其后 L232-239 的 `findCurrent` 用的是同一快照。若并发的 `editContent` 在快照建立**之后**提交，`consume` 看不到新版本 → 水位校验通过 → CAS 成功（L242-248）。

- 影响面：不会"授权新内容"（审批绑定的仍是 v_old 的哈希），但会产生"内容已变化、旧审批仍被消费成功"的记录。E.7-F-D 阶段已确认同类根因（锁前建立快照）并修复了 `approve`；**`consume` 未做同样处理**。
- 内存模式不受影响：`findCurrent` 走 `synchronized` 实时读取，能看到并发编辑结果（→ 42210）。
- 验证状态：**代码推断，未实测**（需真实 MySQL 双连接 → Docker 未运行 → BLOCKED）。

---

## 7. 用户隔离与并发安全证据

### 7.1 租户隔离

| 入口 | 隔离手段 | 证据 |
|---|---|---|
| approve | `applications.findByIdAndUserId` 40409；`versions.findVersion(userId, appId, versionId)` 40410；`lockApplicationForApproval(userId, appId)` SQL 带 `user_id` | `ApprovalService` L140-146；`JdbcApprovalRepository.LOCK_APPLICATION_SQL` L87-88 |
| list / detail / audit / void / consume | `require(userId, approvalId)` → 40411（不泄露存在性） | L289-295 |
| 版本列表 / 详情 / 编辑 / 引用 | `requireApplication(userId, applicationId)` 40409；`store.findVersion(userId, ...)` 40410 | `ApplicationService` L206-215、L300-303 |
| 引用查询 | 内存实现非本人版本返回**空列表**（与"尚未追溯"同形） | `ApplicationMaterialStore.findRefs` L169-175 |
| 全部 SQL | 每条 WHERE 均带 `user_id`（`JdbcApprovalRepository` L61-92 六个常量逐一核对） | 见 §2 图 |
| userId 来源 | 仅 `CurrentUserProvider.requireCurrentUserId()`；DTO 中**无 userId 字段** | `ApprovalController` L59/72/82/91/101/116 |

### 7.2 并发保护的真实依赖

| 场景 | 内存模式 | JDBC 模式 |
|---|---|---|
| 并发批准同申请同类材料 | `synchronized(approveLock)`（L132，仅本 JVM）+ 仓储 `synchronized` | `SELECT id FROM applications ... FOR UPDATE`（L87-88）**行锁**；② 之后的所有读取为当前读（`FOR UPDATE`，L72-79）→ **真跨实例** |
| 幂等检查是否看到对方提交 | 内存无快照问题 | ① 锁前置 + ③/④ `FOR UPDATE` 当前读（E.7-F-E 方案 A 修复；L133-140 注释记录根因） |
| 并发消费 | `compareAndConsume` 在 `synchronized` 内判 `status+consumedAt`（`InMemoryApprovalRepository` L84-93） | 单条条件 UPDATE（`CAS_CONSUME_SQL` L81-84），affected∈{0,1} |
| 并发撤销 | 同上 | `CAS_VOID_SQL` L90-92 |
| 跨实例声明 | **不冒充**：`InMemoryApprovalRepository.lockApplicationForApproval` 为 no-op（L136-138），类注释 L21-25 明确"单实例" | 有真实行锁 |

**一处需要如实登记的副作用**：`synchronized(approveLock)` 是**无条件**的（L132），因此即使 `mode=jdbc`，单实例内所有用户的批准仍被同一把 JVM 锁串行化。这不影响正确性（DB 锁仍是跨实例最终保障），但会限制吞吐，属 P3。

---

## 8. 前端现状

### 8.1 已具备

| 能力 | 位置 | 说明 |
|---|---|---|
| 审批区域 | `ApplicationDetailView.vue` L293-298 挂载 `ApprovalPanel`（按当前选中 kind） | 真实 API，无乐观更新 |
| 审批列表 | `ApprovalPanel.vue` L253-306 | 展示 contentType / 绑定 versionNo / 状态 / 哈希前缀 / 有效期 / 批准时间 |
| "是否可授权当前内容" | L283-289 | 用 `versionNo` 与当前版本比较；`当前`/`旧版本` 标签 L262-263 |
| 被取代提示 | L67-75、L208-216 | "有 N 条批准已绑定在旧版本上" |
| 批准当前版本 | L180-188 | 只针对 `currentVersion`；已有有效批准时禁用 |
| 撤销 / 审计 | L290-305、L309-330 | 审计弹窗只展示公开字段 |
| 可靠性提示 | L194-206 | 内存 / 重启丢失 / 不可作为投递依据 / "批准≠已投递" |
| 版本列表 | `ApplicationDetailView.vue` L322-333 | versionNo / 类型 / 正文（tooltip）/ 创建时间 |
| 版本正文编辑 + 保存为新版本 | L264-288 | 只针对**当前版本** |
| 事实引用 | L300-320 | 仅当前版本（`listGenerationRefs(versionId)`） |

### 8.2 缺口（对应第二阶段"1. 材料版本审查接口"）

| 缺口 | 现状 | 影响 |
|---|---|---|
| **看不到 `cause`** | 后端 `VersionView` 无 cause（`ApplicationController` L325-334）；前端 `ApplicationVersionView` 也无（`applications.ts` L25-34） | 用户无法区分"创建/编辑/再生成"——审查看不出这个版本是怎么来的 |
| **历史版本正文无法完整查看** | 版本表仅 `show-overflow-tooltip`（L330）；`GET .../versions/{versionId}` 后端存在（L133-141）但前端**零调用** | 无法核对旧版本全文 → "审查"退化为"看首行" |
| **版本行没有审批状态** | 版本表无 status 列；审批状态只在 `ApprovalPanel` 内、且只对选中 kind | 无法"逐版本"看到"已批准/已作废/已被取代" |
| **无"可消费有效审批"的服务端判定** | 前端自行用 `currentVersion.versionNo` 推导（L56-75） | 三处推导逻辑（`activeForCurrent`/`supersededActive`/`isCurrent`）易与后端语义漂移 |
| 无逐版本"发起审批"入口 | 只能批准当前版本（L102-123） | 后端支持指定任意 versionId，前端未暴露（这与 P1 缺陷互为表里：**不暴露反而降低了误用面**） |
| 无审计"按用户/全局"入口 | 仅按审批 id（`approvals.ts` L118-123） | 后端 `forUser` 未开放 HTTP |

---

## 9. 测试覆盖矩阵

### 9.1 本轮真实执行结果（不是历史数据）

执行命令（**本轮 2026-11-30 17:59 实际运行**）：

```
cd jobpilot/server && ./mvnw -o -q test -Dtest="ApprovalServiceTest,...(12 个类)" -DfailIfNoSpecifiedTests=false
```

实际由 Surefire 执行了**全部 96 个测试类**（`-Dtest` 未收窄），统计取自 `target/surefire-reports/*.txt`：

| 指标 | 数值 |
|---|---|
| 运行 | **1082** |
| 通过 | **1011** |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **71** |
| 测试类 | 96 |

跳过分解（合计 71，**全部不计入 PASS**）：

| 测试类 | 跳过 | 原因 |
|---|---|---|
| `ApprovalJdbcConcurrencyIntegrationTest` | 15 | Docker 未运行 → `assumeTrue(dbAvailable)` L273 → **BLOCKED** |
| `MaterialGenerationJdbcIntegrationTest` | 6（另 1 例 PASS = 装配用例） | 同上 → **BLOCKED** |
| `JdbcClaimRepositoryTest` | 8 | 真实库 → **BLOCKED** |
| `JdbcResumeRepositoryTest` | 10 | 同上 |
| `JdbcJobMatchRepositoryTest` | 7 | 同上 |
| `JdbcSessionRepositoryTest` | 6 | 同上 |
| `JdbcJobRepositoryTest` | 6 | 同上 |
| `JdbcUserProfileRepositoryTest` | 6 | 同上 |
| `JdbcUserRepositoryTest` | 5 | 同上 |
| `AuthEndpointTest` | 1 | 占位/条件用例 |
| `JobPilotApplicationTests` | 1 | 启动门控（`JOBPILOT_RUN_STARTUP_TEST`） |

### 9.2 与 E.10-C 直接相关的 12 个类（本轮实测）

| 测试类 | 运行 | 通过 | 跳过 | 分类 |
|---|---|---|---|---|
| `ApprovalServiceTest` | 20 | 20 | 0 | **PASS** |
| `ApprovalEndpointTest` | 14 | 14 | 0 | **PASS** |
| `ApprovalConcurrencyReadinessTest` | 6 | 6 | 0 | **PASS** |
| `ApprovalApprovedByTest` | 6 | 6 | 0 | **PASS** |
| `ApplicationServiceTest` | 18 | 18 | 0 | **PASS** |
| `ApplicationConsistencyTest` | 14 | 14 | 0 | **PASS** |
| `ApplicationVersionCauseTest` | 8 | 8 | 0 | **PASS** |
| `ApplicationApprovalWorkflowTest` | 2 | 2 | 0 | **PASS** |
| `ApplicationEndpointTest` | 10 | 10 | 0 | **PASS** |
| `MaterialGenerationServiceTest` | 28 | 28 | 0 | **PASS** |
| `ApprovalJdbcConcurrencyIntegrationTest` | 15 | 0 | 15 | **BLOCKED**（真实 MySQL） |
| `MaterialGenerationJdbcIntegrationTest` | 7 | 1（装配） | 6 | **BLOCKED**（真实 MySQL） |

### 9.3 按第四阶段"测试要求"1–12 逐条映射

| # | 要求 | 覆盖用例 | 状态 |
|---|---|---|---|
| 1 | 用户只能读取自己的材料版本 | `ApplicationServiceTest` ⑬⑭（L275，服务层 40409）；`ApplicationEndpointTest` 跨用户详情/编辑（L157-180） | **PASS（服务层）/ NOT_COVERED（HTTP 层 `GET /versions`、`GET /versions/{id}` 无用例）** |
| 2 | 只能对自己的材料版本发起审批 | `ApprovalServiceTest` ④（L166-186，40409 + 40410）、⑤（L188-213，40411）；`ApprovalEndpointTest` 40409/40411 | **PASS** |
| 3 | content_hash 与正文一致 | `ApplicationServiceTest` L150、L257（`isEqualTo(ApplicationMaterialStore.sha256Hex(...))`）；`ApplicationVersionCauseTest` L124；`ApplicationApprovalWorkflowTest` L189（审批哈希 == 生成响应哈希） | **PASS（内存路径）/ NOT_COVERED（JDBC 列值）** |
| 4 | 内容修改后旧审批不能批准新内容 | `ApprovalServiceTest` ⑥（42210）；`ApplicationApprovalWorkflowTest` ⑤（L212-219，42210 经 HTTP） | **PASS** |
| 5 | 不同 version_no 之间审批隔离 | `ApprovalServiceTest` ⑱（L547-567，重批旧版本不得作废新版本）；⑯ 列表按申请 | **PASS（内存）/ BLOCKED（JDBC 场景 B/C）** |
| 6 | APPROVED 幂等返回 | `ApprovalServiceTest` ②（L140-150）；JDBC F（skipped） | **PASS / JDBC BLOCKED** |
| 7 | VOIDED / CONSUMED / REJECTED 重批 → 40911 | `ApprovalServiceTest` ⑮（L480-525）、⑰（L526-546）；`ApprovalEndpointTest` 40911；JDBC A/B/C/D（skipped） | **PASS / JDBC BLOCKED** |
| 8 | 重复消费被拒绝 | `ApprovalServiceTest` ⑨（L275-291）；`ApprovalEndpointTest` 40910 | **PASS** |
| 9 | 并发批准保持唯一有效审批 | `ApprovalServiceTest` ⑩a（L344-402，内存临界区）；JDBC 3 例（skipped） | **部分 PASS / 真实库 BLOCKED** |
| 10 | 并发消费只有一个成功 | `ApprovalServiceTest` ⑩（L292-343）；JDBC（skipped） | **部分 PASS / 真实库 BLOCKED** |
| 11 | 失败审计能扛外层回滚 | JDBC "外层事务回滚：审批业务写入回滚，拒绝审计仍存在"（L525-555）、"E｜重批拒绝审计走独立事务"（L760-786） | **BLOCKED**（内存单测用 5 参构造，**不具备 REQUIRES_NEW 语义**，`ApprovalService` L96-107 已声明） |
| 12 | 审批完成不触发任何投递 | `ApprovalServiceTest` ⑭（L462-479，生命周期字段不变、`appliedAt` 仍空）；代码层：`consume(` 唯一调用方为 Controller | **PASS** |

### 9.4 本轮**未发现**的问题（避免过度报告）

- 无 FAIL、无 ERROR；`JobPilotApplicationTests.contextLoads` 本轮未 ERROR（被门控跳过，非通过）。
- V11–V18 相关静态检查测试（`ApplicationMigrationStaticCheckTest` 3、`E7CMigrationStaticCheckTest` 8）全 PASS，说明本轮未触碰迁移文件。

---

## 10. 发现的问题与优先级

| # | 优先级 | 问题 | 位置 | 证据类型 |
|---|---|---|---|---|
| **I-1** | **P1** | **批准"更旧且从无审批行"的版本会作废旧版本的有效批准**：④ 按 kind 无条件作废，不比较 versionNo 新旧；随后插入一条永远不可消费的 APPROVED（消费必 42210），并永久占用 `(app, kind, old_version_no)` 键位 | `ApprovalService.approve` L161-189（③ 空 → ④ 全量作废 → ⑦ 插入） | **代码推断（确定路径）**；A–F 矩阵缺口 |
| **I-2** | P2 | `consume` 的版本水位校验处于 RR 快照内：并发编辑在 `require()` 之后提交时，旧审批仍可被消费成功 | `ApprovalService.consume` L212、L232-239 | 代码推断（与 E.7-F-D 同类根因）；**需真实库 → BLOCKED** |
| **I-3** | P2 | 编辑/再生成不产生任何"审批已失效"服务端信号；`approved` 状态原样保留，前端靠三处本地推导 | `ApplicationService.editContent` L222-235；`ApprovalPanel.vue` L56-75 | 实测行为（`ApplicationApprovalWorkflowTest` ⑤） |
| **I-4** | P2 | API 契约不含 `cause`：用户无法看到版本是怎么产生的（审查必需字段） | `ApplicationController.VersionView` L325-334；`applications.ts` L25-34 | 静态 |
| **I-5** | P2 | 历史版本正文无完整查看入口（`GET .../versions/{id}` 后端有、前端零调用） | `ApplicationController` L133-141；`ApplicationDetailView.vue` L325-332 | 静态 |
| **I-6** | P3 | 内存 Store 50 版本上限静默裁剪最旧版本，与"历史不可变"表述冲突 | `ApplicationMaterialStore` L38、L223-233 | 静态 |
| **I-7** | P3 | `listForApplication` 先按 user 全量加载再内存过滤（JDBC 同样 `WHERE user_id=?` 全表） | `ApprovalService` L275-281；`JdbcApprovalRepository.FIND_BY_USER_SQL` L64-65 | 静态 |
| **I-8** | P3 | 内存审批仓储不仿真 `uk_approvals_app_type_no`；JDBC 侧重复插入会抛 `DuplicateKeyException`（服务层未捕获 → 500） | `InMemoryApprovalRepository.insert` L38-47；`JdbcApprovalRepository.insert` L104-133 | 静态 |
| **I-9** | P3 | `synchronized(approveLock)` 无条件生效：`mode=jdbc` 时单实例仍全局串行化所有用户批准（吞吐，不影响正确性） | `ApprovalService` L132 | 静态 |
| **I-10** | P3（测试） | HTTP 层缺 `GET /versions`、`GET /versions/{id}` 跨用户隔离用例 | `ApplicationEndpointTest` | 静态 |
| **I-11** | P3（测试） | JDBC 路径无 `content_hash == sha256(正文)` 断言 | `MaterialGenerationJdbcIntegrationTest` | 静态 |
| **I-12** | P3（测试） | I-1 场景（旧版本首次批准）无任何用例 | `ApprovalServiceTest` / JDBC 测试 | 静态 |

---

## 11. 最小实施方案（第二阶段，待验收后执行）

> 原则：不新增迁移、不改冻结唯一键、不改错误码语义、不改 `persistence`/`reliable`、不新增依赖。

### 11.1 必做（修 P1，最小改动）

| 步骤 | 改动 | 文件 | 预估 |
|---|---|---|---|
| S1 | `approve` 增加"必须存在该 kind 的更新版本时拒绝批准旧版本"的前置判断：在 ③ 之前取 `versions.findCurrent(userId, applicationId, version.kind())`，若 `current.versionNo() > version.versionNo()` → 抛既有 `APPROVAL_SUPERSEDED`(42210)（**不新增错误码**，语义即"旧版本审批不能作用于当前材料"） | `ApprovalService.java` | 约 8 行 + 注释 |
| S2 | 为 S1 补 4 例定向测试：①旧版本首次批准 → 42210 且新版本 APPROVED 不变；②旧版本已有 VOIDED 行 → 仍 40911（③ 优先）；③批准当前版本正常；④并发（内存临界区）不回归 | `ApprovalServiceTest.java` | 约 60 行 |
| S3 | 补 HTTP 层用例：`GET /versions`、`GET /versions/{id}` 跨用户 → 40409/40410 | `ApplicationEndpointTest.java` | 约 30 行 |

> S1 若被判定"改变既有行为需裁决"，则本阶段只做 S2/S3 的反向护栏（断言当前（错误）行为），不做逻辑修改——**见 §12 N-2**。

### 11.2 建议做（补审查能力，均为加性改动，无 DDL）

| 步骤 | 改动 | 文件 |
|---|---|---|
| S4 | `VersionView` 增 `cause` 字段（`version.cause().dbValue()`）；前端 `ApplicationVersionView` 同步 `cause: string`，版本表加"来源"列 | `ApplicationController.java`、`applications.ts`、`ApplicationDetailView.vue` |
| S5 | 前端新增"查看版本正文"（调用既有 `GET .../versions/{versionId}`），历史版本可读全文 | `applications.ts`、`ApplicationDetailView.vue` |
| S6 | 版本表增"审批状态"列：以 `approvals` 列表 + 当前 versionNo 推导（服务端不加字段，保持契约最小） | `ApplicationDetailView.vue`、`ApprovalPanel.vue` |
| S7 | 前端把"可授权当前内容"的推导收敛到单一 computed（现在三处重复） | `ApprovalPanel.vue` |

### 11.3 明确不做（本阶段）

- 不新增"待审/发起审批"两段式状态机（`drafted`/`reviewed` 仍闲置；`approve` 即 APPROVED 是 E.6-C 既定语义）。
- 不在 `editContent` 内自动 void 审批（跨模块依赖 + 改变既有语义，见 §12 N-3）。
- 不改 `ApprovalView.persistence/reliable` 硬编码。
- 不给 `consume` 加锁（见 §12 N-1）。
- 不动内存 50 版本上限（见 §12 N-4）。

---

## 12. 需要用户裁决的事项

| 编号 | 事项 | 选项 | 我的建议 |
|---|---|---|---|
| **N-1** | **I-1 的修法**：是否允许在 `approve` 中拒绝"非当前版本"的批准？ | A) 拒绝（42210，fail-closed，最小改动）；B) 保持现状，仅在 ④ 中只作废 `versionNo` 更小的批准（仍会产生永不可消费的行）；C) 不改，仅文档声明 | **A**。B 会留下"永远无法消费的 APPROVED"，C 会让 API 使用者误伤有效审批 |
| **N-2** | **I-2（RR 快照）是否本阶段修**：`consume` 是否加当前读/行锁？ | A) 本阶段修（在 `consume` 起始对 `application_versions` 或 `applications` 加 `FOR UPDATE`，与 `approve` 锁序一致）；B) 本阶段不修，登记为缺陷，等执行层（投递）落地前必修；C) 只加真实库测试暴露问题 | **B**。当前无投递调用方，改动会引入新锁序与死锁面；但必须在报告与代码注释中显式登记，且真实库验证列为 BLOCKED 项 |
| **N-3** | 编辑/再生成后是否**自动作废**旧 APPROVED？ | A) 不作废（现状：靠消费水位拒绝）；B) 编辑时自动 void（需 application→approval 依赖） | **A**（保持现状）。审批是历史事实，"被取代"是推导出的状态；自动作废会让"谁在何时撤销"难以追溯，且改动跨模块 |
| **N-4** | 内存 Store 50 版本静默裁剪是否保留？ | A) 保留但改为"超出即拒绝新增"（40001/409）；B) 保留现状并在前端明示；C) 提高上限 | **B 或 A**（倾向 A，因为静默删历史与"历史不可变"矛盾）。此项仅影响 `mode=memory` |
| **N-5** | 是否向真实 MySQL 复跑 `ApprovalJdbcConcurrencyIntegrationTest`(15) + `MaterialGenerationJdbcIntegrationTest`(6)？ | A) 授权启动 Docker Desktop 后复跑；B) 继续保持 BLOCKED | **A**（但需你明确授权启动 Docker；本轮遵守"不启停容器"未启动） |
| **N-6** | 第二阶段是否包含 S4–S7（前端审查能力）？ | A) 全做；B) 只做后端 S4（cause）+ 前端最小展示；C) 全不做 | **B**（先补契约字段，UI 在 E.10-D 统一做） |

---

## 13. 可依据已有裁决直接实施的事项

以下事项**不需要新裁决**，因为要么是既有裁决的直接推论，要么是纯加性、无 DDL、无规则变更：

1. **S3（补 HTTP 跨用户版本隔离测试）**——冻结约束"所有查询必须 userId 隔离"，代码已实现，仅缺测试；不改变任何行为。
2. **S4 的契约加性字段 `cause`**——`cause` 是 V16 冻结列（Q-17 已批准四值），当前仅未暴露；加字段不改语义、不改 DDL、向后兼容。
3. **S5（前端调用既有 `GET .../versions/{versionId}`）**——接口已存在且已做租户校验，属"接通已有能力"而非新增能力。
4. **I-7（`listForApplication` 优化）**——纯查询方式优化；若改需新增 SQL 变体（`WHERE user_id=? AND application_id=?`），属实现细节。
5. **I-10 / I-11 测试缺口补齐**——Docker 可用时补 JDBC 列值断言。
6. **登记性修正（不改代码）**：在 `ApprovalService` 的 `consume` javadoc 中登记 I-2 时间窗，避免后续误认为"已具备跨版本强一致"。

以下事项**必须等裁决**，不得自行实施：I-1 的修法（N-1）、I-2 的修法（N-2）、编辑时自动作废（N-3）、内存裁剪策略（N-4）、是否启动 Docker（N-5）。

---

## 附：本阶段合规自检

| 约束 | 状态 |
|---|---|
| 未修改 V1–V18 / 未创建 V19 | ✅（18 个文件 SHA-256 已记录，与既有记录一致） |
| 未执行迁移 / repair / clean / DROP / TRUNCATE / 恢复 | ✅（未连接任何数据库） |
| 未启动/停止 Docker | ✅（仅 `docker info` / `docker ps` 查询，均返回 daemon 未运行） |
| 未修改生产代码 / 测试代码 / 配置 | ✅（本阶段唯一新增文件为本报告；`./mvnw test` 仅写 `target/`） |
| 未改 Accepted ADR | ✅（`docs/adr/` 未触碰） |
| 未改 `persistence=memory` / `reliable=false` | ✅ |
| 未提交 Git | ✅（0 commits，且未 `git add`） |
| 未把 Skipped 计入 PASS | ✅（71 跳过单列，BLOCKED 单列） |
| 未把历史测试结果冒充本轮 | ✅（§9.1 数字来自本轮 17:59 的 surefire-reports） |
| 未自动投递/登录/发送 | ✅（未调用任何外部平台；代码层无投递入口） |

**本阶段结束，停止。等待验收；未获准前不进入第二阶段，不开始 E.10-D。**

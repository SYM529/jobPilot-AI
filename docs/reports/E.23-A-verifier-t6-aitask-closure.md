# E.23-A 核验 / T6 / 异步任务阶段总结

> 日期：2026-12-06
> 范围：Verifier 前端 UI、AI T6 语义审查、`ai_tasks` 异步任务、工作台/导航修复、Nginx 缓存策略、标准测试库凭据修复
> 结论：功能与验证完成；真实 T6 模型仍为 `NOT_CONFIGURED`；异步抽取前端已按“一次动作一个幂等键”接入

---

## 1. 结论摘要

| 维度 | 最终状态 |
|---|---|
| Verifier 前端 | 申请详情页展示三态报告、程序检查、语义审查；支持重新核验 |
| AI T6 | FastAPI 端点 + Java 客户端 + 配置开关完成；默认 `structural`，模型 NOT_CONFIGURED |
| `ai_tasks` | V21 表、内存/JDBC 仓储、worker、0..3 重试、租约回收、fencing、异步端点完成；前端异步抽取已接入（显式幂等键） |
| 工作台/导航 | 刷新丢会话、旧 chunk 导致其它页面打不开、失败静默吞掉均已修复 |
| 标准测试库 | 凭据恢复（仓库外 secrets）、迁移到 V21、JDBC 守卫测试实跑通过 |
| 运行栈 | AI 新镜像；server 新 JAR；开发库 V21；健康检查通过 |
| 全量回归 | 后端 1352 例、AI 162 例、前端构建通过；浏览器验收通过 |

---

## 2. 交付与提交

| Commit | 内容 |
|---|---|
| `854c6b4` | `feat(web): 接入材料核验三态面板` |
| `2c2a27c` | `fix(web): 修复工作台刷新丢会话与导航失效` |
| `3a0ac6b` | `feat(verifier): 接入 AI T6 语义审查` |
| `2f8a8d3` | `feat(aitask): 新增 ai_tasks 异步任务基础能力` |
| `cca85af` | `fix(web): 消除复核筛选的 Element Plus 弃用警告` |
| `40956cc` | `feat(aitask): 前端接入异步事实抽取与动作幂等键` |
| `34c2d95` | `fix(ai): 修正内部 HMAC UserId 头名与 Spring 不一致` |
| `cf2ce73` | `fix(resume): 兼容 JDBC DATETIME 的 LocalDateTime 返回` |
| `15c346f` | `fix(deploy): 注入 AI 寻址/HMAC 并创建可写存储目录` |

核心新增：
- `web/src/components/VerificationPanel.vue`
- `server/src/main/java/com/jobpilot/application/verify/LlmSemanticReviewer.java`
- `server/src/main/java/com/jobpilot/aitask/**`
- `server/src/main/resources/db/migration/V21__create_ai_tasks.sql`
- `ai/app/api/routes/verification.py`、`ai/app/services/semantic_reviewer.py`

---

## 3. 验证证据

### 3.1 自动化测试

| 测试 | 结果 |
|---|---|
| 后端 `mvn test`（不配测试库） | **1352 例，0 失败、0 错误、99 跳过** |
| AI `unittest` 全量 | **162 例 OK**（新增 T6 9 例） |
| 前端 `npm run build`（含 `vue-tsc --noEmit`） | 通过 |
| `JdbcAiTaskRepositoryTest`（标准测试库） | **6/6 PASS，Skipped 0** |
| `JdbcUserRepositoryTest` / `JdbcClaimReviewRepositoryTest` | **5/5 + 5/5 PASS，Skipped 0** |

### 3.2 运行栈验收

| 项 | 结果 |
|---|---|
| server `/actuator/health` | 200 |
| AI `/api/v1/health` | `status=ok` |
| 开发库 Flyway | **V21**，`ai_tasks` 表存在 |
| AI 能力清单 | `semantic_verification` 已声明，`implemented=false`、NOT_CONFIGURED |
| `POST /api/v1/verification/semantic` | **503 / 9002**（HMAC 未启用，fail-closed，符合预期） |
| Verifier 端点（无认证） | **401**，路由已生效 |
| `ai_tasks` 端到端 | 登录 201 → 入队 **202**（taskId=1）→ 重试 3 次 → **failed / `RESUME_VERSION_NOT_FOUND`**（预期） |
| 前端浏览器 | 工作台、职位管理、人工复核正常；控制台无错误、无弃用警告 |

### 3.3 标准测试库凭据修复

- 根因：容器 env 仍是**轮换前**口令；E.19-B1-R3 已轮换数据库口令，新凭据在
  `C:\Users\22530\AppData\Local\JobPilot\secrets\.env.test`
- 处理：用 secrets 文件连接 → 验证 `server_uuid=48ec1b92…`、`@@port=3306` → Flyway **V19 → V21**
- 结果：`TestDatabases` 守卫通过（3308 / `jobpilot_test` / 指纹一致），JDBC 测试不再跳过
- 未重置密码、未删除数据卷；测试库原有数据与夹具保留

### 3.4 运行栈固化

- Docker 镜像代理 `127.0.0.1:7890` 不可用，无法正常 `--build server`
- 采用本地基础镜像 + 新 JAR 构建并覆盖 `jobpilot-server:latest`，再用 `--no-build` 重建容器
- 当前容器运行新代码；容器重建不会回退旧 JAR
- 代理恢复后建议执行一次 `docker compose up -d --build server` 生成规范镜像

### 3.5 真实链路验收（异步抽取 UI）

| 步骤 | 结果 |
|---|---|
| 上传 DOCX 简历 | 201，`parse_status=succeeded`，version 1 |
| 异步抽取（API） | 202 taskId=2 → completed；候选 3 / 有效 3 / 创建 3 / 拒绝 0 |
| 前端流程 | 抽取事实 → 重新抽取 → 继续抽取 → “异步任务 #3 已完成”；摘要：候选 3 / 新建 0 / 跳过重复 3（已存在） |
| 浏览器控制台 | 无错误 |

真实链路中发现并修复：
1. 容器内 `app.ai.base-url` 未注入（默认 localhost）→ 文档解析 503；
2. Python `x-jobpilot-user-id` 与 Spring `X-JobPilot-UserId`（小写 `x-jobpilot-userid`）头名不一致 → 事实抽取 503/9002；
3. `/app` 属 root，进程 UID 10001 无法创建 `var/resumes` → 上传 503；
4. `JdbcResumeStatsRepository` 强转 `Timestamp`，MySQL 驱动返回 `LocalDateTime` → 上传响应 500。

---

## 4. 已知边界

1. **T6 真实模型未接入**：`semantic_reviewer` 生产 provider 恒为空，端点返回 503/9003；当前默认 `STRUCTURAL_ONLY`。
2. **T6 HMAC 未在运行容器启用**：直接调用返回 503/9002；启用需同时配置 AI 服务与 Spring 的内部 HMAC 密钥。
3. **`ai_tasks` 默认 memory**：运行栈未切 JDBC；JDBC 路径由标准测试库集成测试覆盖。
4. **异步抽取已按方案 A 接入**：`Idempotency-Key` 由前端一次用户动作生成
   （`fact_extraction:<versionId>:<clientKey>`）；同一动作的网络重试幂等，
   重新抽取生成新键并产生新任务。未提供键时仍按版本幂等（兼容旧调用）。
5. **Q-21 / Q-40**：`ai_tasks.task_type` 取值与 `status` 默认值按实现期候选落地（`fact_extraction` / `queued`），已在 V21 注释登记待最终裁决。

---

## 5. 下一步建议

1. 等外部模型授权后，仅实现 AI 侧 T6 provider，不改契约。
2. 代理恢复后执行 `docker compose up -d --build server` 生成规范镜像（当前镜像由本地基础镜像 + 新 JAR 构建）。
3. 如需生产化 `ai_tasks`，将 `app.persistence.mode` 切 `jdbc` 并完成一轮真实链路回归。
4. 真实链路验收产生的开发库数据（测试简历 / 事实）可按需清理。

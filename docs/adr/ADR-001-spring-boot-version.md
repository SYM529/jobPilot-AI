# ADR-001 后端框架版本：Spring Boot 4.1.3 + Java 17 LTS

- Status: Accepted
- Date: 2026-11-23
- Scope: **阶段 D 冻结技术栈的唯一例外**（Spring Boot 3 → 4.1.3）
- Related: ADR-002（user_sessions / Refresh Token）、ADR-003（MySQL 8.4.13）
- Supersedes: 无

## 1. Context

阶段 D 冻结设计（D.2.4 FINAL）规定的后端技术栈为 **Spring Boot 3 + Java 17 + Spring Security + MySQL + Flyway**
（`phase-d-tech-stack.md` §1.2 / §3）。按 2026-11-23 核对官方支持日历（来源：Spring 官方
`spring.io/projects/spring-boot#support`，执行前请以官方页面复核）：

| 分支 | OSS 支持状态（核对于 2026-11-23） | 判断 |
|---|---|---|
| 3.5.x | 3.x 线末期，3.5.16 为最终补丁；OSS 支持已结束（2026-06-30） | 此后**无安全补丁** |
| 4.0.x | OSS 支持至 2026-12-31 | 距决策约 5 周，随即再次 EOL |
| 4.1.x | OSS 支持至 2027-07-31 | 当期唯一"受支持且生命周期足够"的分支 |

结论：**"受支持的 Spring Boot 3.5.x" 客观不存在**。若严格沿用冻结设计的 "Spring Boot 3"，
将被迫使用一个自 2026-06-30 起不再接收安全补丁的版本。

## 2. Decision

采用 **Spring Boot 4.1.3 + Java 17 LTS**。

- 这是对阶段 D 冻结技术栈的**唯一例外**。
- **其余全部不变**：Jakarta 运行基线以外的业务设计、18 张 MVP 表（含 ADR-002 的 `user_sessions`）、
  六个 Sprint、状态机与审批规则、多租户隔离、安全边界、`/api/v1` 约定。
- **不回写冻结设计正文**；本 ADR 为该例外的唯一依据。
- **依赖版本管理**：以 **Spring Boot 4.1.3 BOM 为唯一版本来源**，
  **不得手工覆盖** BOM 已管理的 Spring Framework / Spring Security / Spring Data /
  Hibernate / Flyway / Jackson / Tomcat / HikariCP 版本；实际解析结果以
  `mvn dependency:tree` 为准（见 §6）。
- **不使用 Lombok，也不引入其他代码生成工具**。DTO / 实体手写访问器或使用 Java `record`。
- **Java 17 toolchain、Maven Wrapper、编译参数（`release=17`）等属 E.0 工程配置**，本 ADR 不展开。

## 3. 依赖基线（BOM 管理，本文不写死第三方版本）

| 组件 | 4.1.x 线参考 | 关键变更 | 本项目用法 |
|---|---|---|---|
| Spring Framework | 7.0.x | Jakarta EE 11 / Servlet 6.1 | 基础 |
| Spring Security | **7.1.x** | 仅 Lambda DSL；`authorizeRequests` / `antMatchers` / `WebSecurityConfigurerAdapter` 已移除；**无隐式默认** | `SecurityFilterChain` + `authorizeHttpRequests` + `requestMatchers`；无状态 API **显式** `csrf(AbstractHttpConfigurer::disable)` |
| Jackson | **3.x**（`tools.jackson.*`）为默认 | 自定义序列化器改用 `SerializationContext` / `JacksonException`；**定义 `ObjectMapper` Bean 不再影响自动配置**，应定义 `JsonMapper` | 统一注入 `JsonMapper`；不手工 `new ObjectMapper()` |
| Hibernate ORM | **7.4.x** | `Session#save/update/delete` 移除 | 统一 JPA `persist` / `merge` / `remove` |
| Hibernate Validator | 9.x | Bean Validation 3.1 | `spring-boot-starter-validation` |
| Spring Data JPA | 2026.0.x | 延迟 bootstrap 需 `AsyncTaskExecutor` | 标准 Repository |
| HikariCP | 7.x | — | 连接池参数走环境变量 |
| Tomcat | 11.0.x | Servlet 6.1 | 内嵌 |
| **Flyway** | **12.x** | 必须 `spring-boot-starter-flyway`；MySQL 另需 **`flyway-mysql`** | Flyway 迁移（E.1） |
| mysql-connector-j | 9.x（BOM 管理） | 支持 caching_sha2_password | JDBC 连接（见 ADR-003） |
| **Testcontainers** | 2.x | **坐标改名（`testcontainers-` 前缀）+ 包路径迁移** | **仅测试依赖**（集成测试起真库），**不是运行时依赖**，不进生产镜像 |
| Actuator | BOM 管理 | liveness / readiness 探针**默认开启** | `/actuator/health/{liveness,readiness}` |
| Spring Retry | **不再由 BOM 管理** | 如需使用须显式声明版本 | 本项目暂不使用 |

> 上表为 4.1.x 线的**参考值**，用于识别 API 变更；**实际版本一律以 4.1.3 BOM 解析结果为准**
> （`mvn dependency:tree`），不得据本表手动固定版本号。

### 3.1 Starter 模块化调整（Boot 4）

| 旧坐标 | 新坐标 |
|---|---|
| `spring-boot-starter-web` | `spring-boot-starter-webmvc` |
| 测试（含 MockMvc） | `spring-boot-starter-webmvc-test`（`@SpringBootTest` **不再自带 MockMvc**，需 `@AutoConfigureMockMvc`） |
| Flyway | `spring-boot-starter-flyway` + `flyway-mysql` |

### 3.2 测试注解迁移

`@MockBean` / `@SpyBean` 已移除 → 使用 `@MockitoBean` / `@MockitoSpyBean`。

## 4. JWT 方案（Spring Security 原生）

- 采用 **Spring Security OAuth2 Resource Server + Nimbus**（`spring-security-oauth2-jose`），
  **不引入第三方 JWT 库**（如 jjwt）。
- 签名算法**优先 RS256 非对称**：私钥仅签发端持有，公钥可分发校验。
- 密钥经**环境变量或文件挂载**注入，**不入库、不入代码、不落日志**。
- access token 有效期 **2h**（沿用冻结设计 `phase-d-system-architecture.md` §6.1）；
  refresh token 有效期 **30 天滑动**、持久化与轮换语义**见 ADR-002**，本 ADR 不重复定义。

## 5. Jackson 3 验收要求（J1–J7，三层证据）

> 原则：**源码 grep 只能证明"没写旧包名"，不能证明"已正确使用 Jackson 3"**。
> 必须以 **依赖解析 + 容器 Bean + 运行时输出** 三层证据共同判定。
> 注意：依赖树中出现 Jackson 2 兼容模块 **≠** 源码仍在使用旧 API；反之 grep 干净 **≠** 运行时配置正确。

| # | 验收项 | 方法 | 通过标准 |
|---|---|---|---|
| J1 | 源码无 Jackson 2 databind 引用（**辅助证据**） | `grep -r "com.fasterxml.jackson.databind" src/` | 0 命中 |
| J2 | Jackson 3 依赖已解析且由 BOM 管理 | `mvn dependency:tree -Dincludes=tools.jackson.core` | 输出 `tools.jackson.core:jackson-databind`；版本与 BOM 一致，**无手动 `<version>` 覆盖** |
| J3 | 兼容模块存在性说明 | `mvn dependency:tree -Dincludes=com.fasterxml.jackson` | 仅 `jackson-annotations`（及可选 `spring-boot-jackson2`）；若存在兼容模块须在此 ADR 备注用途 |
| J4 | 运行时序列化器类型 | 启动应用，检查容器 Bean | 存在 `tools.jackson.databind.ObjectMapper`（或 `JsonMapper`）；**不存在** `com.fasterxml.jackson.databind.ObjectMapper` Bean |
| J5 | 实际配置生效 | 集成测试：对含自定义类型/日期/枚举的 DTO 调接口，断言 JSON 字段名与格式 | 输出符合约定；自定义序列化器走 `tools.jackson` 路径 |
| J6 | 自定义序列化器可编译运行 | 编译 + 单元测试 | 使用 `SerializationContext` / `JacksonException`，无旧签名残留 |
| J7 | 无手工构造 ObjectMapper | `grep -rn "new ObjectMapper()" src/` | 0 命中（应注入 `JsonMapper`） |

## 6. 构建验收门（E.0 通过条件）

1. `mvn -q -DskipTests package` 通过，产物 jar 可启动空上下文。
2. `mvn dependency:tree` 中 Spring Framework = 7.0.x、Security = 7.1.x、Hibernate = 7.4.x、Flyway = 12.x。
3. `grep -r "com.fasterxml.jackson.databind" src/` 为 0（J1）。
4. `grep -rn "unwrap(Session" src/` 为 0（Hibernate 7 迁移完成）。
5. 无 `@MockBean` / `@SpyBean` 残留。
6. J1–J7 全部通过（§5）。

## 7. Rollback

**不设自动回退。**

若 4.1.3 在 E.0 出现阻塞：

1. **立即暂停实施**，保留现场；
2. 记录**真实构建错误**（完整堆栈、失败坐标、`mvn -X` 片段）到 E.0 实施记录；
3. 评估**仍受 OSS 支持**的候选版本（当前为 4.1.x 内更高补丁；4.2.x 需单独评估）；
4. **由项目所有者批准后**方可更换版本，并**形成新 ADR**。

**严禁**自动回退到 3.5.16 等 EOL 版本，也**不得**以"接受无安全补丁"作为回退理由。

## 8. Consequences

- 运行基线变更：Jakarta EE 11 / Servlet 6.1 / JPA 3.2 / Spring Framework 7.0.x / Jackson 3。
- 需按 §3.1 重写依赖坐标，**不得照搬 Boot 3 的依赖配置**。
- 需按 §3.2 迁移测试注解；`@SpringBootTest` 不再自带 MockMvc。
- 探针默认开启，E.0 需核对 `/actuator/health/*` 暴露策略与代理配置。
- 本 ADR 不影响任何业务规则、表结构、表数量（18/7/3）、Sprint 划分与安全边界。

## 9. Alternatives

| 方案 | 否决理由 |
|---|---|
| Spring Boot 3.5.16 | 符合原冻结设计，但 OSS 支持已于 2026-06-30 终止，无安全补丁，生产不可接受 |
| Spring Boot 4.0.x | 2026-12-31 即 EOL，约 5 周后需再次迁移 |
| 3.5.16 + 商业支持 | 成本与本项目场景不匹配 |

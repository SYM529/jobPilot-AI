package com.jobpilot.common.api;

import org.springframework.http.HttpStatus;

/**
 * 业务错误码（E.2-A1 建立，E.2-B2 迁移为五位制）。
 *
 * <p><b>编码规则</b>（见 {@code docs/api-convention.md} §4）：
 * 五位数字，形如 <code>&lt;HTTP 状态码&gt;&lt;两位序号&gt;</code>。
 * <b>前三位等于对应的 HTTP 状态码</b>，后两位是该状态内的序号。
 * 因此可以从 code 直接推断状态类别：{@code 400xx} ⇒ HTTP 400，{@code 404xx} ⇒ HTTP 404。
 *
 * <p><b>为什么不再用"从 1000 起的独立编号"</b>：四位制要求额外记住一套映射，
 * 且无法防止"code 暗示 400、实际返回 422"这类跨状态错配。五位制让两者可以机械校验，
 * 该性质由 {@code ApiErrorCodeContractTest} 强制。
 *
 * <p><b>规则</b>：
 * <ul>
 *   <li>{@link #SUCCESS} 固定为 {@code 0}——成功不是错误，不占用 HTTP 状态段；</li>
 *   <li>序号从 {@code 01} 起，<b>不复用</b>已废弃的号，新码<b>追加到区间末尾</b>
 *       （插到中间会让历史日志里同一个码含义漂移）；</li>
 *   <li><b>不得跨区间</b>：业务规则拒绝必须用 {@code 422xx}，不许借 {@code 400xx}；</li>
 *   <li>{@link #httpStatus()} 仅用于映射，不参与码值运算；</li>
 *   <li>新增错误码只在此处扩展，禁止在控制器里散落魔法数字。</li>
 * </ul>
 */
public enum ApiErrorCode {

    /** 成功。业务码 0，与 HTTP 200 区分。 */
    SUCCESS(0, "OK", HttpStatus.OK),

    /** 请求参数校验失败（如 Bean Validation 未通过）。400xx / 01 */
    INVALID_ARGUMENT(40001, "请求参数校验失败", HttpStatus.BAD_REQUEST),

    /** 请求体无法解析（JSON 语法错误、类型不匹配等）。400xx / 02 */
    MALFORMED_BODY(40002, "请求体格式错误", HttpStatus.BAD_REQUEST),

    /** 参数类型转换失败（如路径变量声明为整数却收到字符串）。400xx / 03 */
    TYPE_MISMATCH(40003, "请求参数类型错误", HttpStatus.BAD_REQUEST),

    /** 缺少必要的请求参数。400xx / 04 */
    MISSING_PARAMETER(40004, "缺少必要请求参数", HttpStatus.BAD_REQUEST),

    /**
     * 请求未认证：access token 缺失 / 格式错 / 签名错 / kid 未知 / 过期 / iss 或 aud 不符 / sub 非法。
     * 401xx / 01
     *
     * <p><b>对外不区分失败原因</b>（ADR-004 §2.2）：所有原因用同一个码与同一句文案，
     * 避免给攻击者调试信号；原因只进服务端日志。
     */
    UNAUTHENTICATED(40101, "凭证无效", HttpStatus.UNAUTHORIZED),

    /**
     * 登录失败：邮箱或密码错误。401xx / 02
     *
     * <p><b>刻意不区分"用户不存在"与"密码错误"</b>：区分即用户枚举接口。
     */
    INVALID_CREDENTIALS(40102, "邮箱或密码错误", HttpStatus.UNAUTHORIZED),

    /**
     * refresh token 无效：过期 / 已撤销 / 无记录。401xx / 03
     *
     * <p>三种情形合并为一个码：对客户端动作相同（跳登录），分开反而泄露"该令牌曾经存在"。
     */
    REFRESH_TOKEN_INVALID(40103, "会话已失效，请重新登录", HttpStatus.UNAUTHORIZED),

    /** 检测到 refresh token 重放，family 已整体撤销。401xx / 04 */
    REFRESH_TOKEN_REUSED(40104, "检测到异常会话活动，已终止该会话", HttpStatus.UNAUTHORIZED),

    /**
     * 请求来源不可信：轮换端点缺少 {@code X-Requested-With} 自定义头（CSRF 防线）。
     * 403xx / 01
     *
     * <p><b>来源</b>：{@code E.2-C1-endpoint-contract.md} §3 预留的两个选项之一
     * （「不带业务码」或「复用 40301，C2 决定」）——统一包络要求 {@code code} 必有值，
     * 且 {@code api-convention.md} §4 已定义 {@code 403xx} 区间，故取 40301。
     * 语义刻意区别于"账号无权限"：本码表示<b>请求本身不可信</b>（跨站请求无法自定义头），
     * 此时 refresh token <b>未被消费</b>（避免攻击者烧掉用户令牌）。
     */
    UNTRUSTED_REQUEST(40301, "请求来源不可信", HttpStatus.FORBIDDEN),

    /** 请求的资源或路由不存在。404xx / 01 */
    NOT_FOUND(40401, "请求的资源不存在", HttpStatus.NOT_FOUND),

    /**
     * 当前用户尚无个人档案（E.2-D1 U-5 裁决）。404xx / 02
     *
     * <p>为什么不是复用 40401：40401 表示"路径不存在"（客户端可能打错了 URL），
     * 40402 表示"资源明确不存在但路由正确"——客户端据此进入"首次建档"流程，
     * 而不是怀疑接口地址。语义分层与 {@code EMAIL_ALREADY_EXISTS(40902)} 同理。
     */
    PROFILE_NOT_FOUND(40402, "个人资料不存在", HttpStatus.NOT_FOUND),

    /** 简历不存在（或不属于当前用户——两者对外不可区分，防探测）。404xx / 03 */
    RESUME_NOT_FOUND(40403, "简历不存在", HttpStatus.NOT_FOUND),

    /** 简历版本不存在（或不属于当前用户/该简历）。404xx / 04 */
    RESUME_VERSION_NOT_FOUND(40404, "简历版本不存在", HttpStatus.NOT_FOUND),

    /** 职位不存在（或不属于当前用户——两者对外不可区分，防探测）。404xx / 05 */
    JOB_NOT_FOUND(40405, "职位不存在", HttpStatus.NOT_FOUND),

    /**
     * 匹配结果不存在（或不属于当前用户）。404xx / 06
     *
     * <p>E.4-A：跨用户读取匹配报告与"记录不存在"返回同一个 404，
     * 因此无法通过 id 枚举他人是否做过匹配。
     */
    MATCH_NOT_FOUND(40406, "匹配结果不存在", HttpStatus.NOT_FOUND),

    /**
     * 事实（Claim）不存在或不属于当前用户。404xx / 07
     *
     * <p>E.4-D：越权与不存在同一响应，无法用 claimId 探测他人事实库。
     */
    CLAIM_NOT_FOUND(40407, "事实不存在", HttpStatus.NOT_FOUND),

    /** HTTP 方法不被支持。405xx / 01 */
    METHOD_NOT_ALLOWED(40501, "HTTP 方法不被支持", HttpStatus.METHOD_NOT_ALLOWED),

    /**
     * 申请不存在（或不属于当前用户）。404xx / 09
     *
     * <p>E.6-A：跨用户读取与"不存在"统一 404，无法用 applicationId 探测他人申请。
     */
    APPLICATION_NOT_FOUND(40409, "申请不存在", HttpStatus.NOT_FOUND),

    /**
     * 申请版本不存在（或不属于当前用户/该申请）。404xx / 10
     *
     * <p>E.6-A：历史版本只读，跨申请/跨用户读取统一 404。
     */
    APPLICATION_VERSION_NOT_FOUND(40410, "申请版本不存在", HttpStatus.NOT_FOUND),

    /** 审批记录不存在（跨用户同样返回本码，不泄露存在性）。404xx / 11 */
    APPROVAL_NOT_FOUND(40411, "审批记录不存在", HttpStatus.NOT_FOUND),

    /**
     * 人工复核任务不存在（跨用户同样返回本码，不泄露存在性）。404xx / 12
     *
     * <p>E.20-F：复核任务按 {@code (userId, taskId)} 查询，跨用户等同于不存在。
     */
    CLAIM_REVIEW_NOT_FOUND(40412, "复核任务不存在", HttpStatus.NOT_FOUND),

    /**
     * 异步任务不存在（跨用户同样返回本码，不泄露存在性）。404xx / 13
     *
     * <p>MVP #13：{@code ai_tasks} 按 {@code (userId, taskId)} 查询，
     * 跨用户等同于不存在。
     */
    AI_TASK_NOT_FOUND(40413, "异步任务不存在", HttpStatus.NOT_FOUND),

    /**
     * 同一材料版本 + 同一事实族已存在待复核任务。409xx / 12
     *
     * <p>E.20-F：待复核任务对 {@code (userId, applicationVersionId, claimFamilyId)}
     * 唯一；已给出结论（reviewed / needs_update）后可以再次发起新一轮复核。
     * 用独立错误码而不是复用 40906/40910——它们分别描述"事实状态冲突"与"审批已消费"，
     * 与本处语义不同（与项目既有"一个业务冲突一个码"的约定一致）。
     */
    CLAIM_REVIEW_ALREADY_OPEN(40912,
            "该材料版本已存在针对同一事实的待复核任务，请先提交复核结论", HttpStatus.CONFLICT),

    /**
     * 同一用户同一岗位已有申请（uk_applications_user_job）。409xx / 08
     *
     * <p>E.6-A：冻结设计业务不变量——同一用户同一岗位仅一条投递记录（DB L386）。
     */
    APPLICATION_ALREADY_EXISTS(40908, "该职位已有申请记录", HttpStatus.CONFLICT),

    /**
     * 该申请版本的事实引用已记录（引用快照不可变）。409xx / 09
     *
     * <p>E.6-A：引用在版本保存时一次性定格，重放不得改写历史引用；
     * 修改申请材料产生新版本后重新记录。
     */
    GENERATION_REFS_ALREADY_RECORDED(40909, "该申请版本的事实引用已记录，不可改写", HttpStatus.CONFLICT),

    /**
     * 事实不可引用（未确认 / 非族内最新版本）。422xx / 06
     *
     * <p>E.6-A：引用必须指向 verified 且为族内最新版本的事实（D-1 不回退）；
     * pending_identity 走 42204。
     */
    CLAIM_NOT_ADMISSIBLE(42206, "该事实不可引用：需为已确认且最新版本的事实", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 没有可用于生成的已确认事实。422xx / 07
     *
     * <p>E.6-B1-a（D6 裁决）：查询成功但过滤后确实无可用事实时返回；
     * 内部异常（证据校验失败/数据库异常）**不得**伪装成本码——失败关闭，
     * 传播原始异常。不创建任何材料版本或引用快照。
     */
    NO_ADMISSIBLE_FACTS(42207, "没有可用于生成的已确认事实，请先在事实库确认", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 审批状态冲突：已消费 / 已作废的审批不得再次消费或作废。409xx / 10
     *
     * <p>E.6-C：审批必须**单次消费**（冻结 DDL {@code consumed_at} 为原子消费条件）；
     * 重复消费返回本码而非静默成功——避免"一份审批被用于多次投递"。
     */
    APPROVAL_STATE_CONFLICT(40910, "该审批已消费或已作废，不能重复使用", HttpStatus.CONFLICT),

    /**
     * 该版本已存在历史审批终态，不能重新批准。409xx / 11
     *
     * <p><b>E.7-F-F-B（D-FF-01 / D-FF-02 裁决）</b>：冻结唯一键
     * {@code uk_approvals_app_type_no (application_id, content_type, version_no)}
     * 不含 {@code status}，因此同一 (申请, 材料类型, 版本号) 的键位一经占用就**永久属于那一行**。
     * 该行一旦进入 VOIDED / CONSUMED 等终态，就不可能再插入第二条审批——
     * 与其让数据库抛 1062 变成 500，不如在业务层明确拒绝。
     *
     * <p>与 {@link #APPROVAL_STATE_CONFLICT}（40910，针对**消费/作废**动作）语义区分：
     * 本码针对**重新批准**动作，且**不泄露**该审批属于谁、内容是什么。
     */
    APPROVAL_VERSION_ALREADY_TERMINAL(40911,
            "该版本的审批已终结（已作废或已消费），不能再次批准；如需修改请生成新版本",
            HttpStatus.CONFLICT),

    /**
     * 审批与目标内容不一致（版本或内容哈希）。422xx / 08
     *
     * <p>E.6-C：审批绑定确切的 applicationVersionId + content_hash（冻结 DDL L414）；
     * 内容被修改后旧审批不得继续授权新内容——该情形在消费时以本码拒绝。
     */
    APPROVAL_CONTENT_MISMATCH(42208,
            "审批绑定的材料版本或内容哈希与当前内容不一致，请重新审批", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 审批已过期。422xx / 09
     *
     * <p>E.6-C：{@code expires_at} 非空且已过时点时，消费必须拒绝（不因"内容没变"而放行）。
     */
    APPROVAL_EXPIRED(42209, "审批已过期，请重新审批", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 审批已被更新的材料版本取代。422xx / 10
     *
     * <p>E.6-C：申请在该材料类型上已存在更新版本时，旧版本的审批不得授权消费——
     * 即使用户拿旧版本/hash 调用（防止"先批准 v2，再改成 v3，用 v2 审批放行"）。
     */
    APPROVAL_SUPERSEDED(42210,
            "已有更新的材料版本，旧审批不能授权当前材料", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 当前版本正文为空，不能批准。422xx / 16
     *
     * <p>空正文没有可绑定的材料内容：批准"空材料"没有意义，也会让核验面板的
     * FAILED（材料正文为空，无法核验）与批准成功并存。服务端拒绝针对空正文新建批准；
     * 同一版本已有 APPROVED 的历史空版本仍按幂等返回（不重复创建）。
     */
    APPROVAL_EMPTY_CONTENT(42216,
            "当前版本正文为空，无法批准；请先生成或填写材料内容",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 材料版本数量已达上限。422xx / 11（E.10-C / N-8）
     *
     * <p><b>为什么单独一个码，而不是复用 {@link #BUSINESS_ERROR}（42201）</b>：
     * 42201 是泛型业务失败，全仓已承载"一致性校验 / 并发冲突 / 前置条件缺失"等 ≥4 类语义；
     * 若容量上限也塞进去，调用方<b>只能解析 message 文本</b>才能区分"版本满了"与"匹配记录不一致"，
     * 前端无法给出针对性引导（例如"请新建申请"）。因此单列一码。
     *
     * <p><b>为什么是 422 而不是 409</b>：请求本身合法、服务端语义也成立，
     * 只是当前状态不允许继续创建（与 42210「旧审批不能授权当前材料」同一家族）；
     * 409 在本项目用于"并发/状态冲突、可重试"（40908/40910/40911），
     * 而版本上限重试无意义。
     *
     * <p><b>上限口径（N-9）</b>：每个 application × 每个 kind 各 50 个版本，
     * memory 与 JDBC 两种持久化一致；达到上限后<b>拒绝新增</b>，不删除、不覆盖历史。
     */
    APPLICATION_VERSION_LIMIT_REACHED(42211,
            "材料版本数量已达上限（50），无法继续创建", HttpStatus.UNPROCESSABLE_ENTITY),

    /** 不支持的 Content-Type。415xx / 01 */
    UNSUPPORTED_MEDIA_TYPE(41501, "不支持的 Content-Type", HttpStatus.UNSUPPORTED_MEDIA_TYPE),

    /**
     * 并发刷新（ADR-002 §6 {@code CONCURRENT_REFRESH}）：10 秒窗口内同一 refresh 被再次使用。
     * 409xx / 01
     *
     * <p><b>此时 family 未被撤销</b>，客户端应<b>串行重试一次</b>。
     * 若把它当 401 处理，多标签页场景会互相把对方踢下线。
     */
    CONCURRENT_REFRESH(40901, "刷新冲突，请重试", HttpStatus.CONFLICT),

    /** 注册时邮箱已存在。409xx / 02 */
    EMAIL_ALREADY_EXISTS(40902, "该邮箱已被注册", HttpStatus.CONFLICT),

    /**
     * 同一用户上传了相同内容（SHA-256 相同）的简历。409xx / 03
     *
     * <p>由 {@code UNIQUE(user_id, file_sha256)}（DB L220）保障；服务层做前置检查，
     * 唯一键是并发下的最终保障。
     */
    RESUME_ALREADY_EXISTS(40903, "该简历文件已上传过", HttpStatus.CONFLICT),

    /**
     * 同一用户已存在相同职位（公司 + 职位名 + 地点 归一后相同）。409xx / 04
     *
     * <p>对应 {@code UNIQUE(user_id, dedupe_key)}（DB §2.9 L368）；
     * 去重键算法为 Q-12 候选实现（见 {@code JobDeduplication}）。
     */
    JOB_ALREADY_EXISTS(40904, "该职位已存在", HttpStatus.CONFLICT),

    /**
     * 同一（用户, 职位, 简历版本, 算法版本, 权重版本）已有匹配结果。409xx / 05
     *
     * <p>对应 {@code job_matches} 的五列唯一键（ddl-spec §3.11 L477）：
     * 换算法或换权重会生成新记录（历史保留），同一组合不重复计算。
     */
    MATCH_ALREADY_EXISTS(40905, "该职位与该简历版本的匹配结果已存在", HttpStatus.CONFLICT),

    /**
     * 事实状态已被其他请求改变（乐观并发失败）。409xx / 06
     *
     * <p>典型场景：两个页面同时点"确认"，或确认时该 Claim 已不是
     * {@code needs_review}。用 409 而不是静默成功——否则用户会以为
     * "我确认了"，而实际生效的是别人的另一次决定。
     */
    CLAIM_STATE_CONFLICT(40906, "事实状态已变更，请刷新后重试", HttpStatus.CONFLICT),

    /** 通用业务失败（由业务层主动抛出，消息面向用户）。422xx / 01 */
    BUSINESS_ERROR(42201, "业务处理失败", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 账号已停用。422xx / 02
     *
     * <p><b>为什么不是 403</b>：{@code api-convention.md} §3 定义 403 为"<b>已认证</b>但无权访问"，
     * 而登录阶段的用户尚未认证。422 表示"语义正确但业务不允许"，正合此意。
     *
     * <p><b>实现前提</b>：只能在<b>密码验证通过之后</b>返回，否则"任意密码都得 422"会变成账号探测接口。
     */
    ACCOUNT_DISABLED(42202, "账号已停用，请联系管理员", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 事实没有可用证据，不能确认。422xx / 03
     *
     * <p>设计明确「无 Evidence 的 Claim 不得 verified」（DB L323）：
     * 确认动作本身不产生证据能力，就必须拒绝，而不是先把状态改掉再补证据。
     */
    CLAIM_EVIDENCE_MISSING(42203, "该事实没有可用证据，无法确认", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 事实所属身份待定，不得进入正常流程。422xx / 04
     *
     * <p>{@code pending_identity} 规则（claims-verifier L109）：整族排除，
     * 不接受"但它已经 verified 了"作为放行理由。
     */
    CLAIM_IDENTITY_PENDING(42204, "该事实的身份待确认，暂不能用于确认、匹配或生成",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 抽取任务不存在（或不属于当前用户）。404xx / 08
     *
     * <p>E.5-C：任务查询带 userId 隔离，越权与不存在统一 404。
     */
    EXTRACTION_TASK_NOT_FOUND(40408, "抽取任务不存在", HttpStatus.NOT_FOUND),

    /**
     * 抽取任务冲突：同一简历版本已有进行中的任务，或任务状态不允许该操作。409xx / 07
     *
     * <p>E.5-C：抽取运行中防重复提交——并发请求只有一个创建成功，
     * 另一个得到 409 而不是静默重复抽取。
     */
    EXTRACTION_TASK_CONFLICT(40907, "抽取任务冲突：已有进行中的任务或当前状态不允许该操作",
            HttpStatus.CONFLICT),

    /**
     * 抽取失败重试次数已达上限。422xx / 05
     *
     * <p>E.5-C：retryCount 只统计失败重试（重试成功不计数），
     * 达到上限后拒绝再试，避免无意义的反复消耗。
     */
    EXTRACTION_RETRY_EXHAUSTED(42205, "抽取失败重试次数已达上限", HttpStatus.UNPROCESSABLE_ENTITY),

    /**
     * 登录失败次数过多（应用层滑动窗口限流）。429xx / 01
     *
     * <p>按「规范化邮箱 + 客户端 IP」计数，窗口内失败达到上限后拒绝新的登录尝试，
     * 防止在线暴力破解。429 表示"当前不允许，稍后可重试"（区别于 401 的凭据错误）。
     *
     * <p><b>边界</b>：计数在单实例内存中，多实例部署时各实例独立计数；
     * 需要跨实例一致限流时应在网关层（Nginx/API Gateway）追加 `limit_req`。
     */
    TOO_MANY_LOGIN_ATTEMPTS(42901, "登录尝试过于频繁，请稍后再试",
            HttpStatus.TOO_MANY_REQUESTS),

    /** 未预期异常：对外只给通用消息，细节仅进服务端日志。500xx / 01 */
    INTERNAL_ERROR(50001, "服务内部错误", HttpStatus.INTERNAL_SERVER_ERROR),

    /** 能力尚未实现：明确拒绝，而不是返回虚假的成功状态。501xx / 01 */
    NOT_IMPLEMENTED(50101, "该能力尚未实现", HttpStatus.NOT_IMPLEMENTED),

    /**
     * 依赖不可用 / 服务尚未就绪。503xx / 01
     *
     * <p>典型场景：数据库不可达；<b>认证能力未装配</b>（缺签名密钥）。
     * 与 401 的区别是"谁的问题"：503 时客户端重试也可能成功（依赖恢复后），
     * 401 时只有重新认证才能解决。
     */
    DEPENDENCY_UNAVAILABLE(50301, "服务暂时不可用，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE),

    /**
     * 生成模型未配置（NOT_CONFIGURED）。503xx / 02
     *
     * <p>E.6-B1-c：显式切换到 AI 生成器（{@code app.generation.generator=ai-service}）
     * 但真实模型尚未配置时，AI 服务返回 503/9003——本服务如实映射，
     * <b>不静默降级为本地模板</b>，也不返回空选择冒充成功。
     * 解决方式：完成模型授权接入，或改回 {@code local-template-v1}。
     */
    GENERATION_MODEL_NOT_CONFIGURED(50302,
            "生成模型未配置（NOT_CONFIGURED）：请改用本地模板生成或完成模型接入后重试",
            HttpStatus.SERVICE_UNAVAILABLE),

    /** 未配置个人模型密钥（BYOK，E.24-A）。422xx / 12
     *
     * <p>用 422 而非 503：请求合法、服务也正常，只是缺少用户侧前置条件
     * （与 {@link #NO_ADMISSIBLE_FACTS} 同一家族）。前端据此引导"去配置"，
     * 而不是提示"服务不可用"。
     */
    AI_CREDENTIAL_NOT_CONFIGURED(42212,
            "尚未配置个人模型密钥，请先在设置中添加你的模型 API Key",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /** 个人模型密钥无效（provider 返回 401/403）。422xx / 13 */
    AI_CREDENTIAL_INVALID(42213,
            "模型密钥无效或没有访问权限，请检查后在设置中更新",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /** 模型服务地址不被允许（非 https / 非公网 / 非白名单）。422xx / 14 */
    AI_CREDENTIAL_BASE_URL_REJECTED(42214,
            "模型服务地址不被允许：仅支持公网 HTTPS 地址",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /** 模型连接测试失败。422xx / 15 */
    AI_CREDENTIAL_TEST_FAILED(42215,
            "模型连接测试失败，请检查服务地址、密钥与模型名",
            HttpStatus.UNPROCESSABLE_ENTITY),

    /** 模型连接测试过于频繁。429xx / 02 */
    AI_CREDENTIAL_TEST_RATE_LIMITED(42902,
            "连接测试过于频繁，请稍后再试",
            HttpStatus.TOO_MANY_REQUESTS);

    private final int code;

    private final String defaultMessage;

    private final HttpStatus httpStatus;

    ApiErrorCode(int code, String defaultMessage, HttpStatus httpStatus) {
        this.code = code;
        this.defaultMessage = defaultMessage;
        this.httpStatus = httpStatus;
    }

    public int code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}

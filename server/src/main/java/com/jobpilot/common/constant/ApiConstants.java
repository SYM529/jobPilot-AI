package com.jobpilot.common.constant;

/**
 * API 层共用常量（E.2-A1）。
 *
 * <p>集中定义版本前缀、请求 ID 相关字面量，避免各层各自硬编码导致不一致。
 */
public final class ApiConstants {

    /** 统一的 API 版本前缀（阶段约束：所有对外接口均使用该前缀）。 */
    public static final String API_V1 = "/api/v1";

    /** 客户端可提供的请求 ID 头；服务端**总是**在同名响应头回写最终生效值。 */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    /** 请求属性键：请求 ID（供控制器/异常处理器读取，避免依赖 MDC 实现细节）。 */
    public static final String REQUEST_ID_ATTRIBUTE = "jobpilot.requestId";

    /** MDC 键：用于把同一请求 ID 打进日志上下文。 */
    public static final String REQUEST_ID_MDC_KEY = "requestId";

    /** 服务名（健康检查等场景展示）。 */
    public static final String SERVICE_NAME = "jobpilot-server";

    /**
     * 请求 ID 允许的最大长度。
     *
     * <p>限制目的：防止日志注入与超长头导致的存储膨胀；不是安全凭证校验。
     */
    public static final int REQUEST_ID_MAX_LENGTH = 64;

    private ApiConstants() {
        // 常量类禁止实例化
    }
}

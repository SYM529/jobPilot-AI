package com.jobpilot.match.parse;

/**
 * 职位要求提取端口（E.4-A）。
 *
 * <p>两个实现：{@link AiServiceRequirementExtractor}（调用内部 FastAPI，需 HMAC 密钥）
 * 与 {@link #disabled()}（未配置密钥时的 fail-closed 实现）。
 * 上层只依赖本接口，因此"AI 不可用"表现为明确的失败结果，而不是空要求列表——
 * 空列表会被误读为"这个 JD 没有要求"，是比失败更危险的谎报。
 *
 * <p>{@code userId} 参与签名：AI 服务侧据此确认"这个请求确实是某个已认证用户的内部调用"，
 * 而不是任何能直连该服务的人构造出来的匿名请求。
 */
public interface RequirementExtractor {

    /**
     * 提取职位要求。
     *
     * @param userId   当前用户（来自认证上下文，参与 HMAC 签名）
     * @param jdText   职位描述（原文）
     * @param jobTitle 职位名称（可空，仅作提示）
     * @return 成功（非空要求列表）或失败（原因码）
     */
    RequirementExtractionResult extract(long userId, String jdText, String jobTitle);

    /**
     * 未配置时的实现：一律失败。
     *
     * <p>失败原因码 {@code requirement_extractor_not_configured} 由服务层映射为
     * 503 50301（服务不可用），从而与"提取到 0 条要求"明确区分。
     */
    static RequirementExtractor disabled() {
        return (userId, jdText, jobTitle) ->
                RequirementExtractionResult.failure("requirement_extractor_not_configured");
    }
}

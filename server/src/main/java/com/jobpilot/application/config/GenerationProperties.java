package com.jobpilot.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 材料生成配置（E.6-B1-c）。
 *
 * <p>前缀 {@code app.generation}。{@code generator} 决定装配哪个
 * {@code MaterialGenerator}：
 * <ul>
 *   <li>{@code local-template-v1}（<b>默认</b>）：服务端确定性模板骨架 +
 *       本地槽位选择，行为与 E.6-B1-a/b 完全一致；</li>
 *   <li>{@code ai-service}：调内部 FastAPI 结构化选择端点
 *       （{@code POST /api/v1/generation/materials}，HMAC 签名）。</li>
 * </ul>
 *
 * <p><b>非法值在绑定阶段抛异常（启动失败）</b>，与 {@code app.match.evidence-source}
 * 同一口径——悄悄回退会让"以为在用 AI 选择"的部署实际使用本地模板，
 * 属于语义降级，必须显式失败。真实模型未配置时切到 {@code ai-service}，
 * 生成请求如实返回 503/50302（NOT_CONFIGURED），同样不静默降级。
 */
@ConfigurationProperties(prefix = "app.generation")
public class GenerationProperties {

    /** 默认生成器：本地确定性模板（非大模型，D8 已批准）。 */
    public static final String GENERATOR_LOCAL_TEMPLATE = "local-template-v1";

    /** 内部 AI 服务结构化选择（当前模型 NOT_CONFIGURED）。 */
    public static final String GENERATOR_AI_SERVICE = "ai-service";

    private String generator = GENERATOR_LOCAL_TEMPLATE;

    public String getGenerator() {
        return generator;
    }

    public void setGenerator(String generator) {
        String value = generator == null ? GENERATOR_LOCAL_TEMPLATE : generator.strip();
        if (!GENERATOR_LOCAL_TEMPLATE.equals(value) && !GENERATOR_AI_SERVICE.equals(value)) {
            throw new IllegalArgumentException(
                    "app.generation.generator 只允许 local-template-v1 或 ai-service，收到："
                            + generator);
        }
        this.generator = value;
    }
}

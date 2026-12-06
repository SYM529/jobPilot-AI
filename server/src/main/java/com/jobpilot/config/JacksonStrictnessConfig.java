package com.jobpilot.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.DeserializationFeature;

/**
 * 严格 JSON 反序列化（E.2-B3 配套）。
 *
 * <p><b>为什么需要</b>：Spring Boot 默认<b>关闭</b> {@code FAIL_ON_UNKNOWN_PROPERTIES}，
 * 请求体里多出的字段会被静默忽略；前端字段名拼错时接口仍返回 200，
 * 问题被推迟到"数据没保存上"才暴露。
 *
 * <p>本配置把未知字段改为<b>拒绝</b>（→ 请求体解析失败 → 统一错误结构 400），
 * 使 DTO 边界明确。
 *
 * <p><b>技术说明</b>：本项目使用 Spring Boot 4，其 JSON 栈已迁移到
 * <b>Jackson 3</b>（{@code tools.jackson.*}），因此自定义器是
 * {@link JsonMapperBuilderCustomizer} 而非 Boot 3 的 {@code Jackson2ObjectMapperBuilderCustomizer}；
 * {@code com.fasterxml.jackson.databind} 包在此版本中<b>不存在</b>。
 *
 * <p><b>影响面提示</b>：这是<b>全局</b>行为变更（对所有 DTO 生效）。
 * 现有 E.2-A 测试均发送精确字段，不受影响；若未来需要宽松兼容，
 * 应在具体 DTO 上显式放宽，而不是关闭全局开关。
 */
@Configuration
public class JacksonStrictnessConfig {

    @Bean
    public JsonMapperBuilderCustomizer failOnUnknownProperties() {
        return builder -> builder.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
}

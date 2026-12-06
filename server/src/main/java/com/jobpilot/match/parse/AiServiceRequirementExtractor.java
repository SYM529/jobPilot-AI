package com.jobpilot.match.parse;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.jobpilot.match.config.MatchProperties;
import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;

/**
 * 通过内部 AI 服务（FastAPI）提取职位要求（E.4-A）。
 *
 * <p><b>调用契约</b>：{@code POST {ai.baseUrl}/api/v1/matches/requirements}
 * （JSON：{@code jdText} + 可选 {@code jobTitle}），带 HMAC 头部。
 *
 * <p><b>失败封闭</b>：
 * <ul>
 *   <li>未配置密钥/地址 → 本 Bean 根本不会被创建（见 {@code MatchConfiguration}），
 *       上层拿到的是 {@link RequirementExtractor#disabled()}；</li>
 *   <li>签名被拒（503）→ {@code extractor_unauthenticated}；</li>
 *   <li>网络/超时/5xx → {@code ai_unavailable}；</li>
 *   <li>响应结构异常、偏移与 JD 原文不一致、要求列表为空 → {@code ai_invalid_response} /
 *       {@code no_requirements_extracted}。</li>
 * </ul>
 * 任何失败都不会被包装成"成功但没有要求"。
 *
 * <p><b>完整性校验</b>：逐条核对 {@code rawText} 是否等于 JD 原文的
 * {@code [startOffset, endOffset)} 区间。AI 若返回原文里不存在的句子，这里直接判为
 * 非法响应——这是"证据必须逐字可回溯"在跨服务边界上的落点。
 */
public class AiServiceRequirementExtractor implements RequirementExtractor {

    private static final Logger log = LoggerFactory.getLogger(AiServiceRequirementExtractor.class);

    private static final String PATH = "/api/v1/matches/requirements";

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    public AiServiceRequirementExtractor(
            MatchProperties properties, RestClient restClient, InternalCallSigner signer) {
        this.baseUrl = trimTrailingSlash(properties.getAi().getBaseUrl());
        this.restClient = restClient;
        this.signer = signer;
    }

    @Override
    public RequirementExtractionResult extract(long userId, String jdText, String jobTitle) {
        if (jdText == null || jdText.isBlank()) {
            return RequirementExtractionResult.failure("jd_text_empty");
        }
        String body = buildBody(jdText, jobTitle);
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = signer.sign("POST", PATH, payload, userId);

        try {
            ExtractResponse response = restClient.post()
                    .uri(baseUrl + PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(httpHeaders -> headers.forEach(httpHeaders::set))
                    .body(payload)
                    .retrieve()
                    .body(ExtractResponse.class);
            return validate(response, jdText);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            String reason = switch (status) {
                case 503 -> "extractor_unauthenticated";
                case 422 -> "invalid_jd";
                default -> "ai_unavailable";
            };
            log.warn("requirement extraction failed: status={} reason={}", status, reason);
            return RequirementExtractionResult.failure(reason);
        } catch (RuntimeException ex) {
            log.warn("requirement extraction failed: reason=ai_unavailable exception={}",
                    ex.getClass().getSimpleName());
            return RequirementExtractionResult.failure("ai_unavailable");
        }
    }

    private RequirementExtractionResult validate(ExtractResponse response, String jdText) {
        if (response == null || response.requirements() == null) {
            return RequirementExtractionResult.failure("ai_invalid_response");
        }
        if (response.requirements().isEmpty()) {
            return RequirementExtractionResult.failure("no_requirements_extracted");
        }
        List<JobRequirement> requirements = new ArrayList<>();
        for (Item item : response.requirements()) {
            if (item.requirementId() == null || item.rawText() == null
                    || item.startOffset() < 0 || item.endOffset() < item.startOffset()
                    || item.endOffset() > jdText.length()) {
                return RequirementExtractionResult.failure("ai_invalid_response");
            }
            String slice = jdText.substring(item.startOffset(), item.endOffset());
            if (!slice.equals(item.rawText())) {
                // 跨服务边界上的逐字校验：不信任 AI 复述的内容
                return RequirementExtractionResult.failure("ai_offset_mismatch");
            }
            try {
                requirements.add(new JobRequirement(
                        item.requirementId(),
                        RequirementCategory.fromApiValue(item.category()),
                        RequirementLevel.fromApiValue(item.level()),
                        item.rawText(),
                        item.normalizedText() == null ? item.rawText() : item.normalizedText(),
                        item.keywords(),
                        item.yearsRequired(),
                        item.educationLevel(),
                        item.startOffset(),
                        item.endOffset(),
                        item.uncertain()));
            } catch (IllegalArgumentException ex) {
                return RequirementExtractionResult.failure("ai_invalid_response");
            }
        }
        return RequirementExtractionResult.success(requirements, response.extractorVersion());
    }

    private static String buildBody(String jdText, String jobTitle) {
        StringBuilder json = new StringBuilder("{\"jdText\":");
        json.append(quote(jdText));
        if (jobTitle != null && !jobTitle.isBlank()) {
            json.append(",\"jobTitle\":").append(quote(jobTitle));
        }
        return json.append('}').toString();
    }

    /** 最小 JSON 字符串转义（只处理 JSON 必需字符，避免引入额外序列化路径）。 */
    private static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append(String.format("\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.strip();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /** AI 服务响应（字段名与 FastAPI 的 camelCase 输出一致）。 */
    record ExtractResponse(String extractorVersion, List<Item> requirements, Integer uncertainCount) {
    }

    /** AI 服务返回的单条要求。 */
    record Item(
            String requirementId,
            String category,
            String level,
            String rawText,
            String normalizedText,
            List<String> keywords,
            Integer yearsRequired,
            String educationLevel,
            int startOffset,
            int endOffset,
            boolean uncertain) {
    }
}

package com.jobpilot.resume.extract;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过内部 AI 服务（FastAPI）抽取简历候选事实（E.5-C）。
 *
 * <p><b>调用契约</b>：{@code POST {ai.baseUrl}/api/v1/resumes/facts/extract}
 * （JSON：{@code resumeText}），带内部 HMAC 签名（沿用
 * {@link InternalCallSigner}：METHOD\nPATH\nTS\nNONCE\nSHA256(body)\nUSER_ID）。
 * userId 只来自已认证上下文，签名覆盖后 AI 服务才把它当可信身份——
 * 不存在"为了方便抽取而绕过身份验证"的通道。
 *
 * <p><b>严格解析</b>：响应使用显式开启 {@code FAIL_ON_UNKNOWN_PROPERTIES} 的
 * {@link JsonMapper} 反序列化——AI 侧<b>多字段（未知字段）立刻失败</b>，而不是带着
 * 未知字段继续走；<b>缺必需字段同样立刻失败</b>，但由独立的键存在性预检判定
 * （{@link #hasAllRequiredCandidateKeys}）——record 反序列化本身无法区分"缺键"与
 * "显式 null"，两者都会得到 {@code null}。因此：
 * <ul>
 *   <li>{@code paragraph} / {@code page}：键必须存在，值可为 {@code null}；</li>
 *   <li>{@code startOffset} / {@code endOffset}：键必须存在且不得为 {@code null}（类型仍由 Jackson 校验）；</li>
 *   <li>{@code confidence}：AI 契约不提供，<b>不要求存在</b>（保持可选且可空）。</li>
 * </ul>
 *
 * <p><b>失败封闭</b>：
 * <ul>
 *   <li>签名被拒（503）→ {@code extractor_unauthenticated}；</li>
 *   <li>请求被拒（422）→ {@code invalid_resume_text}；</li>
 *   <li>网络/超时/其它 5xx → {@code ai_unavailable}；</li>
 *   <li>响应结构异常 → {@code ai_invalid_response}。</li>
 * </ul>
 * 任何失败都不会被包装成"成功但没有候选"。
 *
 * <p><b>不做深度校验</b>：本类只做结构级判空；偏移逐字一致性、段落一致性、
 * 类别合法性等由 {@link FactCandidateValidator} 独立执行——两层分离，
 * 校验层不依赖传输层，传输层不冒充校验层。
 */
public class AiServiceResumeFactExtractor implements ResumeFactExtractor {

    private static final Logger log = LoggerFactory.getLogger(AiServiceResumeFactExtractor.class);

    private static final String PATH = "/api/v1/resumes/facts/extract";

    /**
     * 每个候选块必须出现的键。
     *
     * <p>{@code confidence} <b>不在其列</b>：AI 契约不提供该字段（Spring 侧恒为 null），
     * 若强制要求存在会把所有正常响应判为非法。
     */
    private static final List<String> REQUIRED_CANDIDATE_KEYS = List.of(
            "category", "factText", "evidenceText", "startOffset", "endOffset", "paragraph", "page");

    /** 字符锚点：键必须存在且不得为 null（显式 null = 无法定位；类型校验仍交给 Jackson）。 */
    private static final List<String> REQUIRED_NON_NULL_KEYS = List.of("startOffset", "endOffset");

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public AiServiceResumeFactExtractor(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer) {
        this.baseUrl = trimTrailingSlash(properties.getBaseUrl());
        this.restClient = restClient;
        this.signer = signer;
    }

    @Override
    public ExtractionOutcome extract(long userId, String resumeText) {
        if (resumeText == null || resumeText.isBlank()) {
            return ExtractionOutcome.failure("resume_text_empty");
        }
        byte[] payload = ("{\"resumeText\":" + quote(resumeText) + "}")
                .getBytes(StandardCharsets.UTF_8);
        var headers = signer.sign("POST", PATH, payload, userId);

        try {
            String responseBody = restClient.post()
                    .uri(baseUrl + PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(httpHeaders -> headers.forEach(httpHeaders::set))
                    .body(payload)
                    .retrieve()
                    .body(String.class);
            return parse(responseBody);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            String reason = switch (status) {
                case 503 -> "extractor_unauthenticated";
                case 422 -> "invalid_resume_text";
                default -> "ai_unavailable";
            };
            log.warn("resume fact extraction failed: status={} reason={}", status, reason);
            return ExtractionOutcome.failure(reason);
        } catch (RuntimeException ex) {
            log.warn("resume fact extraction failed: reason=ai_unavailable exception={}",
                    ex.getClass().getSimpleName());
            return ExtractionOutcome.failure("ai_unavailable");
        }
    }

    /**
     * 解析 AI 响应（**包内可见**：让回归测试直接命中"真实解析入口"，而不是测一个旁路 helper）。
     *
     * <p><b>两段式</b>（E.9-R1-R2-AI-BOUNDARY-FIX）：先 {@code readTree} 成树做<b>键存在性预检</b>，
     * 再 {@code treeToValue} 成 record。原因：record 反序列化对"缺键"和"显式 null"都给出
     * {@code null}，两者在此<b>不可区分</b>——若直接反序列化，缺 {@code paragraph} 的响应会被
     * 静默折算成 {@code "paragraph": null} 落库，违反"缺键必须拒绝、显式 null 才合法"。
     */
    ExtractionOutcome parse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return ExtractionOutcome.failure("ai_invalid_response");
        }
        ExtractResponse response;
        try {
            // ① 成树 + 键存在性预检：必须在 record 反序列化之前（缺键与显式 null 的唯一分界点）
            JsonNode root = mapper.readTree(responseBody);
            if (!hasAllRequiredCandidateKeys(root)) {
                log.warn("resume fact extraction response rejected: missing_required_key");
                return ExtractionOutcome.failure("ai_invalid_response");
            }
            // ② 成对象：未知字段仍由 FAIL_ON_UNKNOWN_PROPERTIES 拒绝（行为不变）
            response = mapper.treeToValue(root, ExtractResponse.class);
        } catch (RuntimeException ex) {
            // 结构漂移（未知字段/类型不符）：显式失败，不带着半个响应继续走
            log.warn("resume fact extraction response rejected: {}", ex.getClass().getSimpleName());
            return ExtractionOutcome.failure("ai_invalid_response");
        }
        if (response == null || response.modelStatus() == null
                || response.modelStatus().isBlank()
                || response.candidates() == null) {
            return ExtractionOutcome.failure("ai_invalid_response");
        }
        for (FactItem item : response.candidates()) {
            if (item == null || item.category() == null || item.category().isBlank()
                    || item.factText() == null || item.factText().isBlank()
                    || item.evidenceText() == null || item.evidenceText().isBlank()
                    // E.9-R1：1-based；E.9-R2：null 合法（= 无法确定段落），但 0 与负数非法
                    || (item.paragraph() != null && item.paragraph() < 1)) {
                return ExtractionOutcome.failure("ai_invalid_response");
            }
        }
        List<FactCandidate> candidates = response.candidates().stream()
                .map(item -> new FactCandidate(
                        item.category(), item.factText(), item.evidenceText(),
                        item.startOffset(), item.endOffset(), item.paragraph(),
                        item.page(), item.confidence()))
                .toList();
        return new ExtractionOutcome(
                null, response.extractorVersion(), response.modelStatus(),
                Boolean.TRUE.equals(response.realModel()), candidates);
    }

    /**
     * 键存在性预检：区分"缺键"与"显式 null"（关键语义）。
     *
     * <p>{@code JsonNode.has(key)} 对 {@code "key": null} 返回 {@code true}（因为节点是
     * {@code NullNode} 而非缺失），对"根本没这个键"返回 {@code false}——这正是需要的区分：
     * <ul>
     *   <li>{@code paragraph} 缺键 → 拒绝；{@code paragraph: null} → 允许（= 无法确定段落）；</li>
     *   <li>{@code page} 缺键 → 拒绝；{@code page: null} → 允许（Q-25：PDF 无页码）；</li>
     *   <li>{@code startOffset}/{@code endOffset}（落库为 {@code char_start}/{@code char_end}）—
     *       缺键<b>与</b>显式 null 均拒绝：null 偏移无法定位，也不能当 0 用（类型仍交给 Jackson）；</li>
     * </ul>
     *
     * <p>顶层 {@code candidates} 缺失/非数组时不在此判定，交给既有结构校验统一归为
     * {@code ai_invalid_response}（不改变原有错误分类）。
     */
    private static boolean hasAllRequiredCandidateKeys(JsonNode root) {
        if (root == null) {
            return false;
        }
        JsonNode candidates = root.get("candidates");
        if (candidates == null || !candidates.isArray()) {
            return true;
        }
        for (JsonNode candidate : candidates) {
            if (candidate == null || !candidate.isObject()) {
                return false;
            }
            for (String key : REQUIRED_CANDIDATE_KEYS) {
                if (!candidate.has(key)) {
                    return false;
                }
            }
            for (String key : REQUIRED_NON_NULL_KEYS) {
                JsonNode value = candidate.get(key);
                if (value == null || value.isNull()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String trimTrailingSlash(String value) {
        String v = value == null ? "" : value.trim();
        return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
    }

    /** 最小 JSON 字符串转义（与 {@code AiServiceRequirementExtractor} 同一实现）。 */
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

    /** AI 服务响应（字段名与 FastAPI 的 camelCase 输出一致）。 */
    record ExtractResponse(
            String extractorVersion,
            String modelStatus,
            Boolean realModel,
            List<FactItem> candidates,
            List<java.util.Map<String, Object>> unlocatable) {
    }

    /** AI 服务返回的单条候选。 */
    record FactItem(
            String category,
            String factText,
            String evidenceText,
            int startOffset,
            int endOffset,
            /** 段落序号，1-based（E.9-R1）；{@code null} = 服务端无法确定段落（E.9-R2）。 */
            Integer paragraph,
            Integer page,
            BigDecimal confidence) {
    }
}

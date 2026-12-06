package com.jobpilot.application.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过内部 AI 服务（FastAPI）做结构化事实选择（E.6-B1-c）。
 *
 * <p><b>调用契约</b>：{@code POST {ai.baseUrl}/api/v1/generation/materials}
 * （JSON：{@code kind} + {@code slots[{claimId, category}]}），带内部 HMAC 签名
 * （沿用 {@link InternalCallSigner}：METHOD\nPATH\nTS\nNONCE\nSHA256(body)\nUSER_ID，
 * 协议零改动）。userId 只来自 Spring 已认证上下文且被签名覆盖——
 * AI 服务不信任客户端传入的身份。
 *
 * <p><b>数据最小化</b>：请求<b>不发送简历正文、Claim 原文或任何个人事实文本</b>，
 * 只有材料类型与 Claim 元数据；响应只含 {@code orderedClaimIds}——
 * 正文组装、Claim 准入、引用快照全部留在 Spring 侧。
 *
 * <p><b>失败封闭（映射准确，不静默降级）</b>：
 * <ul>
 *   <li>HTTP 503 + 业务码 9003 → {@link ApiErrorCode#GENERATION_MODEL_NOT_CONFIGURED}
 *       （NOT_CONFIGURED，如实告知，不映射为空选择、不回退本地模板）；</li>
 *   <li>HTTP 503 + 业务码 9002 → {@code DEPENDENCY_UNAVAILABLE}
 *       （内部签名被拒：密钥不一致/未启用，属部署配置问题）；</li>
 *   <li>网络/超时/其它服务端错误 → {@code DEPENDENCY_UNAVAILABLE}；</li>
 *   <li>HTTP 422 / 502 或响应结构违约（未知字段、空选择）→ {@code INTERNAL_ERROR}
 *       （契约漂移，fail-closed）。</li>
 * </ul>
 * 任何失败都发生在 {@code appendVersion} 之前，因此不会创建材料版本或引用快照。
 *
 * <p><b>准入仍由 Spring 裁决</b>：本类只做传输与结构解析；返回的 Claim ID
 * 仍由 {@code MaterialGenerationService.validateSelection} 对照本次服务端
 * 准入集合校验（未知/跨用户/重复一律拒绝）——AI 服务无权决定哪些事实可用。
 */
public class AiServiceMaterialSelector implements MaterialGenerator {

    private static final Logger log = LoggerFactory.getLogger(AiServiceMaterialSelector.class);

    private static final String PATH = "/api/v1/generation/materials";

    /** AI 侧生成器标识（与 FastAPI material_selector.GENERATOR_ID 一致）。 */
    public static final String GENERATOR_ID = "ai-service-structured-v1";

    /** AI 侧业务码：真实模型未配置。 */
    private static final int AI_CODE_MODEL_NOT_CONFIGURED = 9003;

    /** AI 侧业务码：内部鉴权失败。 */
    private static final int AI_CODE_UNAUTHORIZED_CALLER = 9002;

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public AiServiceMaterialSelector(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer) {
        this.baseUrl = trimTrailingSlash(properties.getBaseUrl());
        this.restClient = restClient;
        this.signer = signer;
    }

    @Override
    public String generatorId() {
        return GENERATOR_ID;
    }

    @Override
    public MaterialGenerator.Selection selectFacts(
            long userId, ApplicationVersionKind kind, List<MaterialGenerator.Slot> slots) {
        if (kind == null) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR, "材料类型不能为空");
        }
        if (slots == null || slots.isEmpty()) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                    "没有候选事实可提交选择（已关闭）");
        }
        if (userId <= 0) {
            // 可信身份缺失：拒绝而不是用默认值签名（fail-closed）
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR, "可信用户身份缺失（已关闭）");
        }
        byte[] payload = buildBody(kind, slots);
        // userId 由服务层从认证上下文传入，签名覆盖后 AI 侧才信任该身份
        Map<String, String> headers = signer.sign("POST", PATH, payload, userId);

        String responseBody;
        try {
            responseBody = restClient.post()
                    .uri(baseUrl + PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(httpHeaders -> headers.forEach(httpHeaders::set))
                    .body(payload)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException ex) {
            throw mapHttpFailure(ex);
        } catch (RuntimeException ex) {
            log.warn("material selection failed: reason=ai_unavailable exception={}",
                    ex.getClass().getSimpleName());
            throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                    "AI 生成服务不可用，未创建任何材料版本");
        }
        return parse(responseBody);
    }

    private BusinessException mapHttpFailure(RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        if (status == 503) {
            int aiCode = extractErrorCode(ex.getResponseBodyAsString());
            if (aiCode == AI_CODE_MODEL_NOT_CONFIGURED) {
                log.warn("material selection refused: model NOT_CONFIGURED");
                return new BusinessException(ApiErrorCode.GENERATION_MODEL_NOT_CONFIGURED, null);
            }
            if (aiCode == AI_CODE_UNAUTHORIZED_CALLER) {
                log.warn("material selection refused: internal caller unverified");
                return new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                        "AI 服务拒绝内部调用（签名或密钥不一致）");
            }
            log.warn("material selection failed: status=503 unknown code={}", aiCode);
            return new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                    "AI 生成服务暂不可用，未创建任何材料版本");
        }
        log.warn("material selection failed: status={} reason=contract_mismatch", status);
        return new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                "AI 生成服务响应异常（契约不一致，已关闭）");
    }

    private Selection parse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                    "AI 生成服务返回空响应（已关闭）");
        }
        SelectResponse response;
        try {
            // 严格反序列化：AI 侧若多返回 content/text 等字段，立刻失败
            response = mapper.readValue(responseBody, SelectResponse.class);
        } catch (RuntimeException ex) {
            log.warn("material selection response rejected: {}",
                    ex.getClass().getSimpleName());
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                    "AI 生成服务响应结构非法（已关闭）");
        }
        if (response == null || response.generatorId() == null
                || response.generatorId().isBlank()
                || response.modelStatus() == null || response.modelStatus().isBlank()
                || response.orderedClaimIds() == null
                || response.orderedClaimIds().isEmpty()) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                    "AI 生成服务响应缺少必要字段或选择为空（已关闭）");
        }
        if ("NOT_CONFIGURED".equals(response.modelStatus())) {
            // 双保险：即使上游以 200 返回 NOT_CONFIGURED，也如实拒绝
            throw new BusinessException(ApiErrorCode.GENERATION_MODEL_NOT_CONFIGURED, null);
        }
        return new Selection(new ArrayList<>(response.orderedClaimIds()));
    }

    private static byte[] buildBody(
            ApplicationVersionKind kind, List<MaterialGenerator.Slot> slots) {
        StringBuilder json = new StringBuilder("{\"kind\":");
        json.append(quote(kind.dbValue())).append(",\"slots\":[");
        for (int index = 0; index < slots.size(); index++) {
            MaterialGenerator.Slot slot = slots.get(index);
            if (slot == null || slot.claimId() == null || slot.claimId().isBlank()) {
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "候选事实缺少 Claim 标识（已关闭）");
            }
            if (index > 0) {
                json.append(',');
            }
            json.append("{\"claimId\":").append(quote(slot.claimId()))
                    .append(",\"category\":")
                    .append(quote(slot.category() == null ? "other" : slot.category()))
                    .append('}');
        }
        return json.append("]}").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 从错误响应体提取业务码（只读数值，不回显正文）。 */
    private static int extractErrorCode(String body) {
        if (body == null || body.isBlank()) {
            return -1;
        }
        int marker = body.indexOf("\"code\"");
        if (marker < 0) {
            return -1;
        }
        int colon = body.indexOf(':', marker);
        if (colon < 0) {
            return -1;
        }
        int start = colon + 1;
        while (start < body.length() && Character.isWhitespace(body.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < body.length() && Character.isDigit(body.charAt(end))) {
            end++;
        }
        if (end == start) {
            return -1;
        }
        try {
            return Integer.parseInt(body.substring(start, end));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** 最小 JSON 字符串转义（与既有 AI 客户端一致，避免引入额外序列化路径）。 */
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

    /** AI 服务响应（字段名与 FastAPI 的 camelCase 输出一致；严格模式，多余字段即失败）。 */
    record SelectResponse(String generatorId, String modelStatus, List<String> orderedClaimIds) {
    }
}

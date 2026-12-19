package com.jobpilot.application.verify;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.jobpilot.ai.credential.AiCredentialResolver;
import com.jobpilot.ai.credential.ResolvedCredential;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过内部 AI 服务执行 T6 语义审查（阶段 D 第 7 项 Verifier）。
 *
 * <h2>契约</h2>
 * {@code POST {ai.baseUrl}/api/v1/verification/semantic}，JSON：
 * {@code kind + content + facts[{claimId, claimText}]}，带内部 HMAC 签名
 * （协议与既有内部调用一致）。请求只发送<b>生成正文</b>与<b>被引用事实原文</b>，
 * 不发送证据定位、身份信息或未引用事实。
 *
 * <h2>失败语义（不阻断核验，但绝不冒充通过）</h2>
 * <ul>
 *   <li>T6 模型未配置（503/9003）、内部签名被拒（503/9002）、网络/契约异常 →
 *       返回 {@code mode=LLM, status=UNCERTAIN}，说明“未自动放行”；</li>
 *   <li>审查结果与问题明细自相矛盾（如 MUST_FIX 却无问题）→ 同样 UNCERTAIN；</li>
 *   <li>成功时按 CLEAN / MINOR_ISSUES / MUST_FIX / UNCERTAIN 映射。</li>
 * </ul>
 * 语义审查只是辅助信号：{@link MaterialVerifier} 仍以程序检查为准，
 * MUST_FIX 才会把整份报告判定为 FAILED。
 */
public class LlmSemanticReviewer implements SemanticReviewer {

    private static final Logger log = LoggerFactory.getLogger(LlmSemanticReviewer.class);

    /** 与 FastAPI 路由一致。 */
    static final String PATH = "/api/v1/verification/semantic";

    /** AI 侧业务码：模型未配置。 */
    private static final int AI_CODE_MODEL_NOT_CONFIGURED = 9003;

    /** AI 侧业务码：内部鉴权失败。 */
    private static final int AI_CODE_UNAUTHORIZED_CALLER = 9002;

    /** AI 侧业务码：BYOK 用户密钥被服务商拒绝（E.24-A）。 */
    private static final int AI_CODE_CREDENTIAL_AUTH_FAILED = 9006;

    /** AI 侧业务码：BYOK 凭据地址非法。 */
    private static final int AI_CODE_CREDENTIAL_REJECTED = 9007;

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    /** BYOK 凭据解析器（E.24-A）；未装配时为 null，行为与旧版本一致。 */
    private final AiCredentialResolver credentialResolver;

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public LlmSemanticReviewer(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer) {
        this(properties, restClient, signer, null);
    }

    public LlmSemanticReviewer(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer,
            AiCredentialResolver credentialResolver) {
        this.baseUrl = trimTrailingSlash(properties.getBaseUrl());
        this.restClient = restClient;
        this.signer = signer;
        this.credentialResolver = credentialResolver;
    }

    @Override
    public VerificationReport.SemanticReview review(
            long userId,
            ApplicationVersion version,
            List<GenerationClaimRef> refs,
            List<ClaimService.TraceItem> traceItems,
            boolean hasUnverifiedTokens) {
        if (version == null) {
            return uncertain("缺少待审查版本，未调用语义审查；不自动放行");
        }
        if (userId <= 0) {
            // 可信身份缺失：不构造签名（fail-closed）
            return uncertain("可信用户身份缺失，未调用语义审查；不自动放行");
        }
        List<Fact> facts = collectFacts(refs, traceItems);
        if (facts.isEmpty()) {
            return uncertain("没有可提交语义审查的引用事实；不自动放行");
        }
        ResolvedCredential credential = resolveCredential(userId);
        byte[] payload = buildBody(version, facts, credential);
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
            return uncertain(mapHttpFailure(ex));
        } catch (RuntimeException ex) {
            log.warn("semantic review unavailable: reason={}", ex.getClass().getSimpleName());
            return uncertain("语义审查服务不可用，未自动放行");
        }
        return parse(responseBody);
    }

    /** 只收集被引用且可读的事实原文（按 claimId 去重）。 */
    private static List<Fact> collectFacts(
            List<GenerationClaimRef> refs, List<ClaimService.TraceItem> traceItems) {
        if (refs == null || refs.isEmpty() || traceItems == null || traceItems.isEmpty()) {
            return List.of();
        }
        Map<String, ClaimService.TraceItem> byClaimId = new LinkedHashMap<>();
        for (ClaimService.TraceItem item : traceItems) {
            byClaimId.put(item.claim().claimId(), item);
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Fact> facts = new ArrayList<>();
        for (GenerationClaimRef ref : refs) {
            ClaimService.TraceItem item = byClaimId.get(ref.claimId());
            if (item == null || !seen.add(ref.claimId())) {
                continue;
            }
            facts.add(new Fact(ref.claimId(), item.claim().claimText()));
        }
        return facts;
    }

    /**
     * 解析本次审查应使用的凭据（BYOK）。
     *
     * <p>未配置时返回 null，请求体不含 credential，AI 侧按环境（平台）配置走；
     * 解密失败（KEK 轮换后旧 KID 被删除等）不吞异常也不放行——转为 UNCERTAIN。
     */
    private ResolvedCredential resolveCredential(long userId) {
        if (credentialResolver == null) {
            return null;
        }
        try {
            return credentialResolver.resolve(userId).orElse(null);
        } catch (IllegalStateException ex) {
            log.warn("ai credential decrypt failed; semantic review will not auto-pass");
            return null;
        }
    }

    private String mapHttpFailure(RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        int aiCode = extractErrorCode(ex.getResponseBodyAsString());
        if (status == 503 && aiCode == AI_CODE_UNAUTHORIZED_CALLER) {
            log.warn("semantic review refused: internal caller unverified");
            return "语义审查服务拒绝内部调用（签名或密钥不一致），未自动放行";
        }
        if (status == 503 && aiCode == AI_CODE_MODEL_NOT_CONFIGURED) {
            log.warn("semantic review refused: model NOT_CONFIGURED");
            return "语义审查模型未配置（NOT_CONFIGURED）：请检查是否已在「设置 → AI 模型」中添加个人 API Key，未自动放行";
        }
        if (aiCode == AI_CODE_CREDENTIAL_AUTH_FAILED) {
            log.info("semantic review refused: user credential rejected by provider");
            return "你的模型密钥被服务商拒绝（鉴权失败），请在设置中更新，未自动放行";
        }
        if (aiCode == AI_CODE_CREDENTIAL_REJECTED) {
            log.info("semantic review refused: user credential base url rejected");
            return "你的模型服务地址不被允许，请在设置中修改，未自动放行";
        }
        log.warn("semantic review failed: status={} code={}", status, aiCode);
        return "语义审查服务异常（HTTP " + status + "），未自动放行";
    }

    private VerificationReport.SemanticReview parse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return uncertain("语义审查返回空响应，未自动放行");
        }
        SemanticResponse response;
        try {
            response = mapper.readValue(responseBody, SemanticResponse.class);
        } catch (RuntimeException ex) {
            log.warn("semantic review response rejected: {}", ex.getClass().getSimpleName());
            return uncertain("语义审查响应结构非法，未自动放行");
        }
        if (response == null || response.status() == null
                || !"LLM".equals(response.mode())) {
            return uncertain("语义审查响应缺少必要字段，未自动放行");
        }
        VerificationReport.SemanticReviewStatus status = mapStatus(response.status());
        if (status == null) {
            return uncertain("语义审查返回未知结论，未自动放行");
        }
        List<VerificationReport.Issue> issues = new ArrayList<>();
        if (response.issues() != null) {
            for (IssueDto issue : response.issues()) {
                if (issue == null || blank(issue.location()) || blank(issue.problem())
                        || blank(issue.fix()) || !isKnownSeverity(issue.severity())) {
                    return uncertain("语义审查问题明细不完整，未自动放行");
                }
                issues.add(new VerificationReport.Issue(
                        issue.location(), issue.problem(), issue.severity(), issue.fix()));
            }
        }
        if ((status == VerificationReport.SemanticReviewStatus.MUST_FIX
                || status == VerificationReport.SemanticReviewStatus.MINOR_ISSUES)
                && issues.isEmpty()) {
            return uncertain("语义审查判定存在问题但未给出明细，未自动放行");
        }
        if (status == VerificationReport.SemanticReviewStatus.CLEAN && !issues.isEmpty()) {
            return uncertain("语义审查结论与问题明细矛盾，未自动放行");
        }
        String note = blank(response.note()) ? "LLM 语义审查完成" : response.note();
        return new VerificationReport.SemanticReview(
                VerificationReport.SemanticMode.LLM, status, issues, note);
    }

    private static VerificationReport.SemanticReviewStatus mapStatus(String raw) {
        return switch (raw) {
            case "CLEAN" -> VerificationReport.SemanticReviewStatus.CLEAN;
            case "MINOR_ISSUES" -> VerificationReport.SemanticReviewStatus.MINOR_ISSUES;
            case "MUST_FIX" -> VerificationReport.SemanticReviewStatus.MUST_FIX;
            case "UNCERTAIN" -> VerificationReport.SemanticReviewStatus.UNCERTAIN;
            default -> null;
        };
    }

    private static boolean isKnownSeverity(String value) {
        return "must_fix".equals(value) || "minor".equals(value);
    }

    private static VerificationReport.SemanticReview uncertain(String note) {
        return new VerificationReport.SemanticReview(
                VerificationReport.SemanticMode.LLM,
                VerificationReport.SemanticReviewStatus.UNCERTAIN,
                List.of(), note);
    }

    private static byte[] buildBody(
            ApplicationVersion version, List<Fact> facts, ResolvedCredential credential) {
        StringBuilder json = new StringBuilder("{\"kind\":");
        json.append(quote(version.kind().dbValue()));
        json.append(",\"content\":").append(quote(version.content()));
        json.append(",\"facts\":[");
        for (int index = 0; index < facts.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            Fact fact = facts.get(index);
            json.append("{\"claimId\":").append(quote(fact.claimId()))
                    .append(",\"claimText\":").append(quote(fact.claimText()))
                    .append('}');
        }
        json.append(']');
        if (credential != null) {
            json.append(",\"credential\":{\"provider\":").append(quote(credential.provider()))
                    .append(",\"baseUrl\":").append(quote(credential.baseUrl()))
                    .append(",\"model\":").append(quote(credential.model()))
                    .append(",\"apiKey\":").append(quote(credential.apiKey()))
                    .append('}');
        }
        return json.append("}").toString().getBytes(StandardCharsets.UTF_8);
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

    /** 最小 JSON 字符串转义（与既有内部 AI 客户端一致）。 */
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

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.strip();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /** 待提交的引用事实。 */
    private record Fact(String claimId, String claimText) {
    }

    /** AI 响应（camelCase；严格模式，多余字段即失败）。 */
    record SemanticResponse(
            String reviewerId,
            String modelStatus,
            String mode,
            String status,
            List<IssueDto> issues,
            String note) {
    }

    record IssueDto(String location, String problem, String severity, String fix) {
    }
}

package com.jobpilot.ai.credential;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

import tools.jackson.databind.json.JsonMapper;

/**
 * 转调 AI 服务 {@code POST /api/v1/providers/test}（E.24-A §5.4）。
 *
 * <p>密钥只出现在<b>已被 HMAC 签名的请求体</b>里；响应只取类别化结论。
 * 失败时把 AI 侧业务码映射为面向用户的短语，不回显原始响应体。
 */
public class HttpAiCredentialTestClient implements AiCredentialTestClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAiCredentialTestClient.class);

    static final String PATH = "/api/v1/providers/test";

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    private final JsonMapper mapper = JsonMapper.builder().build();

    public HttpAiCredentialTestClient(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer) {
        this.baseUrl = trimTrailingSlash(properties.getBaseUrl());
        this.restClient = restClient;
        this.signer = signer;
    }

    @Override
    public CredentialTestResult test(
            long userId, String provider, String baseUrl, String model, String apiKey) {
        if (userId <= 0) {
            return CredentialTestResult.failure("可信用户身份缺失，未发起连接测试");
        }
        byte[] payload = buildBody(provider, baseUrl, model, apiKey);
        Map<String, String> headers = signer.sign("POST", PATH, payload, userId);
        String responseBody;
        try {
            responseBody = restClient.post()
                    .uri(this.baseUrl + PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(httpHeaders -> headers.forEach(httpHeaders::set))
                    .body(payload)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException ex) {
            int aiCode = extractErrorCode(ex.getResponseBodyAsString());
            log.info("credential test rejected: httpStatus={} aiCode={}",
                    ex.getStatusCode().value(), aiCode);
            return CredentialTestResult.failure(mapFailure(ex.getResponseBodyAsString(), aiCode));
        } catch (RuntimeException ex) {
            log.warn("credential test unavailable: reason={}", ex.getClass().getSimpleName());
            return CredentialTestResult.failure("连接测试服务不可用，请稍后重试");
        }
        return parse(responseBody);
    }

    private CredentialTestResult parse(String body) {
        if (body == null || body.isBlank()) {
            return CredentialTestResult.failure("连接测试返回空响应");
        }
        try {
            TestResponse response = mapper.readValue(body, TestResponse.class);
            return new CredentialTestResult(
                    response.ok(), response.latencyMs(), response.model(), response.message());
        } catch (RuntimeException ex) {
            return CredentialTestResult.failure("连接测试响应结构非法");
        }
    }

    private static String mapFailure(String body, int aiCode) {
        // AI 侧已把错误归类为面向用户的短语，直接采用其 message；
        // 原始 details / provider 响应体不向前透传。
        String message = extractMessage(body);
        if (message != null && !message.isBlank()) {
            return message;
        }
        return switch (aiCode) {
            case 9006 -> "密钥无效或没有该模型的访问权限";
            case 9007 -> "模型服务地址不被允许";
            case 9008 -> "模型连接测试失败，请检查地址、密钥与模型名";
            default -> "模型连接测试失败，请稍后重试";
        };
    }

    private static String extractMessage(String body) {
        if (body == null) {
            return null;
        }
        int marker = body.indexOf("\"message\"");
        if (marker < 0) {
            return null;
        }
        int colon = body.indexOf(':', marker);
        if (colon < 0) {
            return null;
        }
        int start = body.indexOf('"', colon + 1);
        if (start < 0) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = start + 1; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length()) {
                out.append(body.charAt(++i));
                continue;
            }
            if (c == '"') {
                break;
            }
            out.append(c);
        }
        return out.toString();
    }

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

    private static byte[] buildBody(String provider, String baseUrl, String model, String apiKey) {
        String json = "{\"provider\":" + quote(provider)
                + ",\"baseUrl\":" + quote(baseUrl)
                + ",\"model\":" + quote(model)
                + ",\"apiKey\":" + quote(apiKey) + "}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    /** 最小 JSON 转义（与既有内部 AI 客户端一致）。 */
    static String quote(String value) {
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

    /** AI 侧响应（camelCase）。 */
    record TestResponse(boolean ok, long latencyMs, String model, String message) {
    }
}

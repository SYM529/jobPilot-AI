package com.jobpilot.resume.parse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;
import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 通过内部 AI 服务（FastAPI）提取简历文本（E.3-A）。
 *
 * <p><b>调用路径</b>：{@code POST {ai.baseUrl}/api/v1/documents/extract?fileType=...}
 * （原始字节 body，{@code application/octet-stream}）——AI 服务是<b>内网内部服务</b>，
 * 架构明确授权其做文档解析；不涉及任何外部第三方服务，也无 LLM 调用（第一期只做文本提取）。
 *
 * <p><b>内部鉴权</b>：请求带 {@link InternalCallSigner} 生成的 HMAC 头，签名覆盖
 * 方法/路径/时间戳/nonce/请求体摘要/userId，与事实抽取等内部接口同一套契约。
 * 没有"无签名调用"的旁路。
 *
 * <p><b>失败封闭</b>：
 * <ul>
 *   <li>AI 不可达/超时/其它非 200 → {@code failure("ai_unavailable")}；</li>
 *   <li>签名被拒（503）→ {@code extractor_unauthenticated}；</li>
 *   <li>AI 明确返回失败原因（如 {@code empty_text}/{@code damaged_file}/{@code encrypted_pdf}）→
 *       原样上抛该原因（parse_status 记为 failed，原因入服务端日志）；</li>
 *   <li>AI 返回 501（格式解析器未实现，重试不会成功）→ {@code pdf_parser_unavailable}；
 *       E.3-A1（U-1）后 PDF 由 pypdf 支持，此分支仅对未来未实现格式保留；</li>
 *   <li>响应结构异常 → {@code ai_invalid_response}。</li>
 * </ul>
 * 任何失败都<b>不</b>产生"解析成功"状态；异常栈只记日志（不含简历正文）。
 */
public class AiServiceResumeTextExtractor implements ResumeTextExtractor {

    private static final Logger log = LoggerFactory.getLogger(AiServiceResumeTextExtractor.class);

    /** 签名路径（不含查询串，必须与 AI 侧 {@code request.url.path} 完全一致）。 */
    private static final String PATH = "/api/v1/documents/extract";

    private final RestClient restClient;

    private final String baseUrl;

    private final InternalCallSigner signer;

    public AiServiceResumeTextExtractor(
            AiServiceProperties properties, RestClient restClient, InternalCallSigner signer) {
        this.restClient = restClient;
        this.baseUrl = trimTrailingSlash(properties.getBaseUrl());
        this.signer = signer;
    }

    @Override
    public ExtractionResult extract(long userId, byte[] content, ResumeFileType type) {
        if (content == null || content.length == 0) {
            return ExtractionResult.failure("empty_file");
        }
        var headers = signer.sign("POST", PATH, content, userId);
        try {
            ExtractResponse response = restClient.post()
                    // 内部协议：原始字节 body + fileType 查询参数（AI 侧未安装 python-multipart，
                    // 且本阶段禁止新增依赖——见 AI 服务 documents 路由的模块注释）
                    .uri(baseUrl + PATH + "?fileType=" + type.extension())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .headers(httpHeaders -> headers.forEach(httpHeaders::set))
                    .body(content)
                    .retrieve()
                    .body(ExtractResponse.class);

            if (response == null || response.status() == null) {
                return ExtractionResult.failure("ai_invalid_response");
            }
            if (!"succeeded".equals(response.status())) {
                String reason = (response.reason() == null || response.reason().isBlank())
                        ? "parse_failed"
                        : response.reason();
                return ExtractionResult.failure(reason);
            }
            return ExtractionResult.success(response.text());
        } catch (org.springframework.web.client.RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            String reason = status == 503 ? "extractor_unauthenticated"
                    : status == 501 ? "pdf_parser_unavailable"
                    : status == 422 ? "invalid_document"
                    : "ai_http_" + status;
            log.warn("resume extraction failed status={} reason={}", status, reason);
            return ExtractionResult.failure(reason);
        } catch (RuntimeException ex) {
            // 网络不可达/超时/响应不可解析：失败封闭，不伪装成功、不把正文写进日志
            log.warn("resume extraction unavailable: {}", ex.getClass().getSimpleName());
            return ExtractionResult.failure("ai_unavailable");
        }
    }

    private static String trimTrailingSlash(String value) {
        String v = value == null ? "" : value.trim();
        return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
    }

    /** AI 服务解析响应（只读所需字段，未知字段忽略——跨服务演进友好）。 */
    record ExtractResponse(String status, String text, String reason) {
    }
}

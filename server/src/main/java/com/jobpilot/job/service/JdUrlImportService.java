package com.jobpilot.job.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * JD 网页链接导入（P0-2）：抓取公开网页 HTML 并提取正文文本。
 *
 * <p><b>只提取、不落库</b>：返回文本给前端预览，用户核对后走既有创建/编辑流程保存。
 *
 * <p><b>SSRF 防护（fail-closed）</b>：
 * <ul>
 *   <li>仅允许 {@code http}/{@code https}，拒绝带 userinfo 的链接（{@code user:pass@host}）；</li>
 *   <li>解析域名得到的<b>所有</b> IP 都必须是公网地址——回环、内网、链路本地、组播、
 *       IPv6 唯一本地、IPv4 映射等一律拒绝；</li>
 *   <li>重定向不自动跟随，逐跳重新校验目标（最多 3 跳）——避免 302 到内网的绕过；</li>
 *   <li>响应体上限 2 MB、连接 5s / 请求 10s 超时、只接受 text/html 等文本类 Content-Type。</li>
 * </ul>
 * 说明：与"先校验 IP 再让 HTTP 客户端自行解析域名"之间仍存在 DNS rebinding 的理论窗口，
 * 本类不做 IP 直连重写（本地工具定位，风险与复杂度权衡归档于注释）。
 */
public class JdUrlImportService {

    public static final int MAX_TEXT_LENGTH = 200000;
    private static final int MAX_HTML_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_URL_LENGTH = 2048;

    private final HttpClient client;

    public JdUrlImportService() {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** 导入结果：文本（可截断）、最终来源 URL、是否截断。 */
    public record ImportedText(String text, String sourceUrl, boolean truncated) {
    }

    /**
     * 抓取 URL 并提取正文。
     *
     * @throws BusinessException 400 链接非法/禁止访问目标；422/502 抓取或解析失败
     */
    public ImportedText importFrom(String rawUrl) {
        URI uri = validateUrl(rawUrl);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            ensurePublicHost(uri);
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "JobPilot/1.0 (JD import)")
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9")
                    .GET()
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException ex) {
                throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                        "无法访问该网页（网络错误或超时）");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, "抓取被中断");
            }

            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                closeQuietly(response.body());
                String location = response.headers().firstValue("location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "网页重定向缺少目标地址");
                }
                try {
                    uri = uri.resolve(location.trim());
                } catch (IllegalArgumentException ex) {
                    throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "网页重定向地址非法");
                }
                continue;
            }
            if (status != 200) {
                closeQuietly(response.body());
                throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                        "网页返回 HTTP " + status + "，无法提取 JD");
            }
            String contentType = response.headers().firstValue("content-type").orElse("")
                    .toLowerCase(Locale.ROOT);
            if (!isTextContentType(contentType)) {
                closeQuietly(response.body());
                throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                        "仅支持 HTML 或纯文本网页（收到 " + contentType + "）");
            }
            byte[] body = readLimited(response.body());
            String text = extractText(body, uri.toString());
            if (text.isBlank()) {
                throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                        "未从网页中提取到文本（可能是脚本渲染页面）");
            }
            boolean truncated = text.length() > MAX_TEXT_LENGTH;
            if (truncated) {
                text = text.substring(0, MAX_TEXT_LENGTH);
            }
            return new ImportedText(text, uri.toString(), truncated);
        }
        throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "网页重定向次数过多");
    }

    /** URL 静态校验：格式、协议、长度、userinfo。 */
    static URI validateUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "链接不能为空");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "链接长度不能超过 " + MAX_URL_LENGTH + " 字符");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "链接格式不正确");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "仅支持 http 或 https 链接");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "链接缺少主机名");
        }
        if (uri.getUserInfo() != null) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "链接不能包含用户名或密码");
        }
        return uri;
    }

    /** 主机解析后所有地址必须为公网地址（任一为内网即拒绝）。 */
    private static void ensurePublicHost(URI uri) {
        String host = uri.getHost();
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException ex) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "无法解析域名：" + host);
        }
        for (InetAddress address : addresses) {
            if (isForbiddenAddress(address)) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "不允许访问内网或本机地址");
            }
        }
    }

    /** 非公网地址判定（回环/内网/链路本地/组播/保留等）。 */
    static boolean isForbiddenAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (b.length == 16) {
            // IPv4 映射地址 ::ffff:a.b.c.d —— 转回 IPv4 再判（JVM 可能已归一为 Inet4Address）
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) {
                    mapped = false;
                    break;
                }
            }
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return isForbiddenAddress(InetAddress.getByAddress(
                            new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException ex) {
                    return true;
                }
            }
            // IPv6 唯一本地 fc00::/7
            int first = b[0] & 0xff;
            return (first & 0xfe) == 0xfc;
        }
        if (b.length == 4) {
            int a0 = b[0] & 0xff;
            int a1 = b[1] & 0xff;
            int a2 = b[2] & 0xff;
            if (a0 == 0) {
                return true; // 0.0.0.0/8
            }
            if (a0 == 100 && a1 >= 64 && a1 <= 127) {
                return true; // 100.64.0.0/10 CGNAT
            }
            if (a0 == 192 && a1 == 0 && a2 == 0) {
                return true; // 192.0.0.0/24
            }
            if (a0 == 198 && (a1 == 18 || a1 == 19)) {
                return true; // 198.18.0.0/15
            }
            if (a0 >= 240) {
                return true; // 240.0.0.0/4 保留
            }
            return false;
        }
        return true;
    }

    private static boolean isTextContentType(String contentType) {
        return contentType.startsWith("text/html")
                || contentType.startsWith("application/xhtml+xml")
                || contentType.startsWith("text/plain");
    }

    /** 有上限地读取响应体：超过 2 MB 直接拒绝（不读完整个无限流）。 */
    private static byte[] readLimited(InputStream in) {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > MAX_HTML_BYTES) {
                    throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "网页内容超过 2 MB，请粘贴 JD 文本或改用文件导入");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "读取网页内容失败");
        }
    }

    /** HTML → 线性纯文本：去脚本/样式，块级元素换行，压缩空行。 */
    static String extractText(byte[] body, String baseUri) {
        Document doc;
        try {
            doc = Jsoup.parse(new ByteArrayInputStream(body), null, baseUri);
        } catch (IOException ex) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "解析网页内容失败");
        }
        doc.select("script,style,noscript,svg,iframe,template").remove();
        Element bodyEl = doc.body();
        StringBuilder raw = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode textNode) {
                    String text = textNode.text().replace('\u00a0', ' ');
                    if (!text.isBlank()) {
                        raw.append(text);
                    }
                } else if (node instanceof Element el) {
                    if (isBlock(el.tagName())) {
                        raw.append('\n');
                    } else if (el.tagName().equalsIgnoreCase("br")) {
                        raw.append('\n');
                    }
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element el && isBlock(el.tagName())) {
                    raw.append('\n');
                }
            }
        }, bodyEl);

        StringBuilder normalized = new StringBuilder();
        for (String line : raw.toString().split("\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty()) {
                if (normalized.length() > 0) {
                    normalized.append('\n');
                }
                normalized.append(trimmed);
            }
        }
        return normalized.toString();
    }

    private static boolean isBlock(String tag) {
        return switch (tag.toLowerCase(Locale.ROOT)) {
            case "p", "div", "li", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6",
                 "tr", "table", "section", "article", "header", "footer", "aside",
                 "main", "nav", "blockquote", "pre", "dt", "dd", "figure", "figcaption",
                 "address", "hr" -> true;
            default -> false;
        };
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // ignore
        }
    }
}

package com.jobpilot.ai.credential;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 模型服务地址（{@code baseUrl}）的 SSRF 防护（E.24-A §7.5）。
 *
 * <p>该地址由用户输入、由 AI 服务发起请求，因此它是<b>内网探测的入口</b>。
 * 这里只做"地址是否可接受"的判定；AI 侧在真正请求前再做一次独立校验
 * （两侧都不能只信对方，避免任一侧被绕过后形成旁路）。
 *
 * <p>规则：
 * <ul>
 *   <li>仅允许 {@code https}；本地开发可经 {@code allowHttp} 放开 {@code http}；</li>
 *   <li>拒绝私网 / 环回 / 链路本地 / 组播 / 未指定地址（含云元数据 {@code 169.254.169.254}）；</li>
 *   <li>解析失败、用户不存在的主机名一律拒绝（fail-closed）；</li>
 *   <li>可选白名单 {@code allowedHosts} 非空时，主机名必须精确命中（不做后缀匹配，
 *       避免 {@code evil-api.deepseek.com} 这类绕过）。</li>
 * </ul>
 */
public class BaseUrlPolicy {

    private final AiCredentialProperties properties;

    public BaseUrlPolicy(AiCredentialProperties properties) {
        this.properties = properties;
    }

    /**
     * 校验并返回规范化地址（去尾斜杠）。
     *
     * @throws BaseUrlRejectedException 地址不被允许；消息面向用户、不含内部网络细节
     */
    public String validate(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            throw new BaseUrlRejectedException("模型服务地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawBaseUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new BaseUrlRejectedException("模型服务地址格式不正确");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean https = "https".equals(scheme);
        boolean http = "http".equals(scheme);
        if (!https && !(http && properties.isAllowHttp())) {
            throw new BaseUrlRejectedException("模型服务地址仅允许 HTTPS");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BaseUrlRejectedException("模型服务地址缺少主机名");
        }
        if (uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null) {
            throw new BaseUrlRejectedException("模型服务地址不得包含账号、查询串或片段");
        }
        if (!properties.getAllowedHosts().isEmpty()
                && properties.getAllowedHosts().stream().noneMatch(host::equalsIgnoreCase)) {
            throw new BaseUrlRejectedException("该模型服务商不在允许列表内");
        }
        // allowHttp 是"仅本地开发"开关：同时放开非公网地址（localhost/私网模型）。
        // 生产必须 false，此时只允许公网 HTTPS。
        if (!properties.isAllowHttp() && !isPublicHost(host)) {
            throw new BaseUrlRejectedException("模型服务地址必须是公网地址");
        }
        String normalized = rawBaseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isPublicHost(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException | SecurityException ex) {
            return false;
        }
        if (addresses.length == 0) {
            return false;
        }
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress()
                    || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) {
                return false;
            }
            // IPv4 的 100.64/10（运营商 NAT）与 198.18/15（基准测试）同样不可达公网服务
            byte[] raw = address.getAddress();
            if (raw.length == 4) {
                int first = raw[0] & 0xFF;
                int second = raw[1] & 0xFF;
                if (first == 0 || first == 100 && second >= 64 && second <= 127
                        || first == 198 && (second == 18 || second == 19)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 地址被拒绝（映射为 42214）。 */
    public static class BaseUrlRejectedException extends RuntimeException {
        public BaseUrlRejectedException(String message) {
            super(message);
        }
    }
}

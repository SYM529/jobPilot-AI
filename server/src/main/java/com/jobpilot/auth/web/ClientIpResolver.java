package com.jobpilot.auth.web;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * 登录限流客户端 IP 解析（P1 加固）。
 *
 * <p>{@code X-Real-IP} 是客户端可控头：只有 socket 直连对端命中可信代理 CIDR
 * 时才采信它，否则一律用 {@code getRemoteAddr()}。即便后端被误暴露、攻击者伪造
 * 代理头，也无法绕过限流键。
 *
 * <p>顺序：先判 socket 对端是否可信 → 再读头 → 头缺失/空白回退 socket 地址。
 */
public final class ClientIpResolver {

    private final List<Cidr> trusted;

    public ClientIpResolver(List<String> trustedProxyCidrs) {
        this.trusted = trustedProxyCidrs.stream().map(Cidr::parse).toList();
    }

    /**
     * @param remoteAddr   socket 直连对端 IP
     * @param realIpHeader X-Real-IP 头（可能为 null）
     * @return 用于限流键的客户端 IP；解析不出时返回 "unknown"
     */
    public String resolve(String remoteAddr, String realIpHeader) {
        String socketIp = normalize(remoteAddr);
        if (isTrusted(socketIp) && realIpHeader != null && !realIpHeader.isBlank()) {
            return normalize(realIpHeader.trim());
        }
        return socketIp;
    }

    private boolean isTrusted(String ip) {
        return trusted.stream().anyMatch(c -> c.contains(ip));
    }

    private static String normalize(String ip) {
        if (ip == null || ip.isBlank()) {
            return "unknown";
        }
        // IPv6 回环归一：0:0:0:0:0:0:0:1 与 ::1 视为同一地址
        return ip.startsWith("0:0:0:0:0:0:0:") ? "::1" : ip;
    }

    /** 极简 CIDR：支持 IPv4 网段 / 单 IP；IPv6 仅等值（足够覆盖 ::1 回环）。 */
    private record Cidr(byte[] net, int bits) {

        static Cidr parse(String value) {
            String v = value.trim();
            int slash = v.indexOf('/');
            if (slash < 0) {
                byte[] addr = bytes(v);
                return new Cidr(addr, addr.length * 8);
            }
            byte[] addr = bytes(v.substring(0, slash));
            int bits = Integer.parseInt(v.substring(slash + 1));
            if (bits < 0 || bits > addr.length * 8) {
                throw new IllegalArgumentException("非法 CIDR: " + v);
            }
            return new Cidr(addr, bits);
        }

        boolean contains(String ipText) {
            byte[] ip;
            try {
                ip = bytes(ipText);
            } catch (IllegalArgumentException e) {
                // 运行时非 IP 字符串（如 "unknown"）不命中任何 CIDR；
                // 配置端的非法值由 parse() 抛错，保持启动期 fail-closed。
                return false;
            }
            if (ip.length != net.length) {
                return false;
            }
            int full = bits / 8;
            for (int i = 0; i < full; i++) {
                if (ip[i] != net[i]) {
                    return false;
                }
            }
            int rem = bits % 8;
            if (rem == 0) {
                return true;
            }
            int mask = 0xFF << (8 - rem) & 0xFF;
            return (ip[full] & mask) == (net[full] & mask);
        }

        private static byte[] bytes(String ip) {
            try {
                return InetAddress.getByName(ip).getAddress();
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("非法 IP: " + ip, e);
            }
        }
    }
}

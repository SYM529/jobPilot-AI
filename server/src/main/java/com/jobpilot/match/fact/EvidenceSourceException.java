package com.jobpilot.match.fact;

/**
 * 证据来源不可用（E.4-A）。
 *
 * <p>用**带原因码**的异常而不是"返回空证据"：空证据会让上层把
 * "简历不存在"误当成"简历里没有这项能力"，从而给出错误结论。
 * 服务层据此映射为 404/422，绝不静默降级。
 */
public class EvidenceSourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 原因码（机器可读，写入日志；不含简历正文）。 */
    private final String reasonCode;

    public EvidenceSourceException(String reasonCode, String message) {
        super(message);
        this.reasonCode = reasonCode;
    }

    /** 带原因的构造（E.10-A：依赖故障需要保留原始异常以便排查，同时不泄露给客户端）。 */
    public EvidenceSourceException(String reasonCode, String message, Throwable cause) {
        super(message, cause);
        this.reasonCode = reasonCode;
    }

    public String reasonCode() {
        return reasonCode;
    }
}

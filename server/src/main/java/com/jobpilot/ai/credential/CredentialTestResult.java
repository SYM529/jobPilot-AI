package com.jobpilot.ai.credential;

/**
 * 模型连接测试结果（E.24-A §5.4）。
 *
 * <p>{@code message} 只含类别化原因，不含 provider 原始错误体。
 */
public record CredentialTestResult(boolean ok, long latencyMs, String model, String message) {

    public static CredentialTestResult failure(String message) {
        return new CredentialTestResult(false, 0L, "", message);
    }
}

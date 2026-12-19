package com.jobpilot.ai.credential;

/**
 * 模型连接测试客户端端口（E.24-A）。
 *
 * <p>独立成接口：服务层单测可以用桩替代，不必依赖真实 HTTP 与真实 provider。
 */
public interface AiCredentialTestClient {

    /**
     * 用给定凭据向 AI 服务发起一次最小调用。
     *
     * <p>实现方负责：内部 HMAC 签名、独立超时、错误归类；
     * <b>不得</b>把 provider 原始错误体或密钥写进返回值与日志。
     */
    CredentialTestResult test(long userId, String provider, String baseUrl, String model, String apiKey);
}

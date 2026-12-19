package com.jobpilot.ai.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * 模型服务地址 SSRF 校验（E.24-A §7.5）。
 */
class BaseUrlPolicyTest {

    private BaseUrlPolicy policy(boolean allowHttp, String... allowedHosts) {
        AiCredentialProperties properties = new AiCredentialProperties();
        properties.setAllowHttp(allowHttp);
        properties.setAllowedHosts(java.util.List.of(allowedHosts));
        return new BaseUrlPolicy(properties);
    }

    @Test
    void blankRejected() {
        BaseUrlPolicy policy = policy(false);
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class, () -> policy.validate(null));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class, () -> policy.validate("  "));
    }

    @Test
    void httpRejectedByDefault() {
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy(false).validate("http://api.example.com/v1"));
    }

    @Test
    void httpAllowedOnlyWhenFlagOn() {
        assertEquals("http://127.0.0.1:8000/v1",
                policy(true).validate("http://127.0.0.1:8000/v1/"));
    }

    @Test
    void privateAddressRejectedWhenNotAllowHttp() {
        BaseUrlPolicy policy = policy(false);
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://127.0.0.1/v1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://10.0.0.5/v1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://192.168.1.1/v1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://169.254.169.254/v1"));
    }

    @Test
    void publicHttpsAcceptedAndNormalized() {
        assertEquals("https://api.deepseek.com/v1",
                policy(false).validate("https://api.deepseek.com/v1/"));
    }

    @Test
    void userInfoQueryFragmentRejected() {
        BaseUrlPolicy policy = policy(false);
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://user:pass@api.example.com/v1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://api.example.com/v1?x=1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://api.example.com/v1#frag"));
    }

    @Test
    void allowlistRequiresExactHostMatch() {
        BaseUrlPolicy policy = policy(false, "api.deepseek.com");
        assertEquals("https://api.deepseek.com/v1",
                policy.validate("https://api.deepseek.com/v1"));
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> policy.validate("https://evil-api.deepseek.com/v1"));
    }
}

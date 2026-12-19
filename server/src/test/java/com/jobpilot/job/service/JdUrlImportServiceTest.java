package com.jobpilot.job.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.exception.BusinessException;

/**
 * JD 链接导入测试：URL 校验、内网地址防护（SSRF）、HTML 文本提取。
 */
class JdUrlImportServiceTest {

    private final JdUrlImportService service = new JdUrlImportService();

    // ------------------------------------------------------------------
    // URL 校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("合法 http/https 链接通过；非 http(s)/无主机/userinfo/超长一律 400")
    void validateUrl() {
        assertThat(JdUrlImportService.validateUrl("https://example.com/job/1")).isNotNull();
        assertThat(JdUrlImportService.validateUrl("http://jobs.example.com/?id=3")).isNotNull();

        for (String bad : new String[] {
                null, "  ", "ftp://example.com/x", "file:///etc/passwd",
                "javascript:alert(1)", "https://", "https://user:pass@example.com/x",
                "https://example.com/" + "a".repeat(2100)}) {
            assertThatThrownBy(() -> JdUrlImportService.validateUrl(bad))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().name())
                            .isEqualTo("INVALID_ARGUMENT"));
        }
    }

    // ------------------------------------------------------------------
    // 内网地址防护（SSRF）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("回环/内网/链路本地/组播/IPv6 ULA/IPv4 映射等非公网地址禁止")
    void forbiddenAddresses() throws Exception {
        String[] forbidden = {
                "127.0.0.1", "127.1.2.3", "::1", "0.0.0.0", "10.0.0.1", "172.16.0.1",
                "192.168.1.1", "169.254.1.1", "100.64.0.1", "198.18.0.1",
                "240.0.0.1", "224.0.0.1", "fc00::1", "fd12:3456::1", "fe80::1",
                "::ffff:127.0.0.1", "::ffff:10.0.0.1"
        };
        for (String ip : forbidden) {
            assertThat(JdUrlImportService.isForbiddenAddress(InetAddress.getByName(ip)))
                    .as("应禁止: " + ip).isTrue();
        }
        String[] allowed = {"8.8.8.8", "1.1.1.1", "93.184.216.34", "2606:4700::1111"};
        for (String ip : allowed) {
            assertThat(JdUrlImportService.isForbiddenAddress(InetAddress.getByName(ip)))
                    .as("应允许: " + ip).isFalse();
        }
    }

    @Test
    @DisplayName("localhost 链接直接拒绝（不发请求）：400 INVALID_ARGUMENT")
    void localhostRejected() {
        assertThatThrownBy(() -> service.importFrom("http://localhost:8080/jd"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().name())
                        .isEqualTo("INVALID_ARGUMENT"));
        assertThatThrownBy(() -> service.importFrom("http://127.0.0.1:8080/jd"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().name())
                        .isEqualTo("INVALID_ARGUMENT"));
    }

    // ------------------------------------------------------------------
    // HTML → 文本
    // ------------------------------------------------------------------

    @Test
    @DisplayName("HTML 提取：去 script/style，块级元素换行，保留中文")
    void extractHtmlText() {
        String html = """
                <html><head><title>职位</title><style>.a{color:red}</style>
                <script>var secret = "不该出现";</script></head>
                <body>
                  <h1>高级 Java 后端工程师</h1>
                  <p>公司：云启科技</p>
                  <ul><li>负责核心服务开发</li><li>熟悉 Spring Boot</li></ul>
                  <div>薪资：30-50K</div>
                </body></html>""";

        String text = JdUrlImportService.extractText(
                html.getBytes(StandardCharsets.UTF_8), "https://example.com");

        assertThat(text).contains("高级 Java 后端工程师");
        assertThat(text).contains("公司：云启科技");
        assertThat(text).contains("负责核心服务开发\n熟悉 Spring Boot");
        assertThat(text).contains("薪资：30-50K");
        assertThat(text).doesNotContain("不该出现");
        assertThat(text).doesNotContain("color:red");
    }

    @Test
    @DisplayName("纯文本 HTML 原样提取；空 HTML → 空串")
    void extractPlainText() {
        String text = JdUrlImportService.extractText(
                "<html><body>岗位职责：后端开发</body></html>".getBytes(StandardCharsets.UTF_8),
                "https://example.com");
        assertThat(text).isEqualTo("岗位职责：后端开发");

        String empty = JdUrlImportService.extractText(
                "<html><body><script>x</script></body></html>".getBytes(StandardCharsets.UTF_8),
                "https://example.com");
        assertThat(empty).isEmpty();
    }
}

package com.jobpilot.approval.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 审批可靠性标注随存储模式变化的测试（memory / jdbc）。
 *
 * <p>这些断言只覆盖"标注是否如实"：memory 不得宣称持久化，
 * jdbc 不得继续宣称内存承载；两种模式都必须保留"批准 ≠ 已投递"。
 */
class ApprovalReliabilityTest {

    @Test
    @DisplayName("memory：in_memory / reliable=false，notice 明示重启丢失且批准≠投递")
    void memoryModeIsNotReliable() {
        ApprovalReliability reliability = ApprovalReliability.forMode("memory");

        assertThat(reliability.persistence()).isEqualTo("in_memory");
        assertThat(reliability.reliable()).isFalse();
        assertThat(reliability.notice()).contains("服务内存").contains("批准不等于已投递");
    }

    @Test
    @DisplayName("jdbc：database / reliable=true，notice 明示已落库且批准≠投递")
    void jdbcModeIsReliable() {
        ApprovalReliability reliability = ApprovalReliability.forMode("jdbc");

        assertThat(reliability.persistence()).isEqualTo("database");
        assertThat(reliability.reliable()).isTrue();
        assertThat(reliability.notice()).contains("持久化到数据库").contains("批准不等于已投递");
    }

    @Test
    @DisplayName("响应头随模式变化：memory 与 jdbc 各自如实标注")
    void headerFilterFollowsMode() throws Exception {
        assertThat(headersFor(new ApprovalReliabilityHeaderFilter(false)))
                .containsEntry(ApprovalReliabilityHeaderFilter.HEADER_PERSISTENCE, "in_memory")
                .containsEntry(ApprovalReliabilityHeaderFilter.HEADER_RELIABLE, "false");

        assertThat(headersFor(new ApprovalReliabilityHeaderFilter(true)))
                .containsEntry(ApprovalReliabilityHeaderFilter.HEADER_PERSISTENCE, "database")
                .containsEntry(ApprovalReliabilityHeaderFilter.HEADER_RELIABLE, "true");
    }

    @Test
    @DisplayName("非审批路径不附加可靠性头")
    void nonApprovalPathHasNoHeaders() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/jobs");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ApprovalReliabilityHeaderFilter(true)
                .doFilter(request, response, new MockFilterChain());

        assertThat(response.getHeaderNames()).doesNotContain(
                ApprovalReliabilityHeaderFilter.HEADER_PERSISTENCE,
                ApprovalReliabilityHeaderFilter.HEADER_RELIABLE);
    }

    private static java.util.Map<String, String> headersFor(ApprovalReliabilityHeaderFilter filter)
            throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/applications/1/approvals");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        for (String name : response.getHeaderNames()) {
            headers.put(name, response.getHeaders(name).stream().findFirst().orElse(null));
        }
        return headers;
    }
}

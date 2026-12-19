package com.jobpilot.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * P2-2 API 访问日志过滤器测试：字段完整、非 API 路径不记录。
 */
class RequestLoggingFilterTest {

    private final RequestLoggingFilter filter = new RequestLoggingFilter();

    private Logger logger;

    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        logger = (Logger) LoggerFactory.getLogger(RequestLoggingFilter.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("API 请求：记录 http_request 与结构化字段（method/path/status/duration_ms）")
    void logsApiRequestWithStructuredFields() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/jobs");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(200);

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.get(0);
        assertThat(event.getFormattedMessage())
                .startsWith("http_request GET /api/v1/jobs 200 ");
        assertThat(keyValues(event))
                .containsEntry("http.method", "GET")
                .containsEntry("http.path", "/api/v1/jobs")
                .containsEntry("http.status", 200)
                .containsKey("event.duration_ms");
    }

    @Test
    @DisplayName("下游抛异常：仍记录 500 日志并把异常继续抛出")
    void logsFailureStatusOnException() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/jobs");
        FilterChainThatThrows chain = new FilterChainThatThrows();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> filter.doFilter(request, new MockHttpServletResponse(), chain))
                .isInstanceOf(IllegalStateException.class);

        assertThat(appender.list).hasSize(1);
        assertThat(keyValues(appender.list.get(0))).containsEntry("http.status", 500);
    }

    @Test
    @DisplayName("非 /api 路径（探针/静态资源）不记录，避免刷屏")
    void skipsNonApiPaths() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/actuator/health"),
                new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(new MockHttpServletRequest("GET", "/healthz"),
                new MockHttpServletResponse(), new MockFilterChain());

        assertThat(appender.list).isEmpty();
    }

    private static Map<String, Object> keyValues(ILoggingEvent event) {
        Map<String, Object> map = new HashMap<>();
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs != null) {
            for (KeyValuePair pair : pairs) {
                map.put(pair.key, pair.value);
            }
        }
        return map;
    }

    private static final class FilterChainThatThrows implements jakarta.servlet.FilterChain {
        @Override
        public void doFilter(jakarta.servlet.ServletRequest request,
                jakarta.servlet.ServletResponse response) {
            throw new IllegalStateException("boom");
        }
    }
}

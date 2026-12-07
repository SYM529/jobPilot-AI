package com.jobpilot.resume.extract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.handler.AiTaskFailureException;
import com.jobpilot.aitask.handler.FactExtractionAiTaskHandler;
import com.jobpilot.claim.domain.ClaimLocator;

/**
 * 异步抽取处理器：错误码透传与结果 JSON 落库格式。
 *
 * <p>重点：失败时抛出的异常必须携带抽取层给出的真实原因
 * （{@code not_configured / ai_unavailable} 等），而不是异常类名；
 * 成功时 {@code result_json} 必须带完整 {@code summary}，供重启后回放。
 */
class FactExtractionAiTaskHandlerTest {

    private static final long USER = 7L;

    private static final long RESUME = 55L;

    private static final long VERSION = 66L;

    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    @Test
    @DisplayName("成功：result_json 带 extractionTaskId 与完整 summary")
    void successWritesFullSummary() throws Exception {
        ResumeFactExtractionService service = mock(ResumeFactExtractionService.class);
        FactExtractionTask.Summary summary = new FactExtractionTask.Summary(
                "rules-stub-1", "NOT_CONFIGURED", false, 31, 1, 1, 1, 0, 0,
                List.of(),
                List.of(new FactExtractionTask.CreatedFact(
                        "c1", "cf1", "skill", "熟悉 Java", "needs_review",
                        "e1", "熟悉 Java", new ClaimLocator(null, 2, 6, 13))));
        when(service.start(USER, RESUME, VERSION)).thenReturn(FactExtractionTask.restored(
                "fet_ok", USER, RESUME, VERSION, FactExtractionTask.Status.SUCCEEDED,
                null, 0, NOW, NOW, summary));

        String resultJson = new FactExtractionAiTaskHandler(service).execute(task());

        assertThat(resultJson)
                .contains("\"extractionTaskId\":\"fet_ok\"")
                .contains("\"status\":\"SUCCEEDED\"")
                .contains("\"summary\":")
                .contains("\"createdCount\":1")
                .contains("\"claimText\":\"熟悉 Java\"");
    }

    @Test
    @DisplayName("失败：异常携带真实业务原因，而不是 IllegalStateException")
    void failureCarriesBusinessErrorCode() {
        ResumeFactExtractionService service = mock(ResumeFactExtractionService.class);
        when(service.start(USER, RESUME, VERSION)).thenReturn(FactExtractionTask.restored(
                "fet_bad", USER, RESUME, VERSION, FactExtractionTask.Status.FAILED,
                "ai_unavailable", 0, NOW, NOW, null));

        assertThatThrownBy(() -> new FactExtractionAiTaskHandler(service).execute(task()))
                .isInstanceOfSatisfying(AiTaskFailureException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo("ai_unavailable");
                    assertThat(ex.retryable()).isTrue();
                });
    }

    @Test
    @DisplayName("确定性失败（未配置/输入非法）：标记不可重试")
    void deterministicFailureIsNotRetryable() {
        ResumeFactExtractionService service = mock(ResumeFactExtractionService.class);
        when(service.start(USER, RESUME, VERSION)).thenReturn(FactExtractionTask.restored(
                "fet_bad", USER, RESUME, VERSION, FactExtractionTask.Status.FAILED,
                "not_configured", 0, NOW, NOW, null));

        assertThatThrownBy(() -> new FactExtractionAiTaskHandler(service).execute(task()))
                .isInstanceOfSatisfying(AiTaskFailureException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo("not_configured");
                    assertThat(ex.retryable()).isFalse();
                });
    }

    @Test
    @DisplayName("失败原因为空：兜底 task_failed，不写 null")
    void failureWithoutReasonUsesDefaultCode() {
        ResumeFactExtractionService service = mock(ResumeFactExtractionService.class);
        when(service.start(USER, RESUME, VERSION)).thenReturn(FactExtractionTask.restored(
                "fet_bad", USER, RESUME, VERSION, FactExtractionTask.Status.FAILED,
                null, 0, NOW, NOW, null));

        assertThatThrownBy(() -> new FactExtractionAiTaskHandler(service).execute(task()))
                .isInstanceOf(AiTaskFailureException.class)
                .hasMessage(AiTaskFailureException.DEFAULT_ERROR_CODE);
    }

    private static AiTask task() {
        return new AiTask(
                1L, USER, AiTaskType.FACT_EXTRACTION, AiTaskStatus.RUNNING,
                "fact_extraction:" + VERSION,
                "{\"resumeId\":" + RESUME + ",\"resumeVersionId\":" + VERSION + "}",
                null, 0, null, null, null,
                "worker-1", NOW.plusSeconds(60), 1L, null, NOW);
    }
}

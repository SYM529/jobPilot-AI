package com.jobpilot.resume.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.repository.InMemoryAiTaskRepository;
import com.jobpilot.claim.domain.ClaimLocator;

/**
 * 抽取历史回放（{@link ExtractionHistoryService}）。
 *
 * <p>只验证"从 {@code ai_tasks} 还原到 {@link FactExtractionTask} 快照"的映射语义；
 * 合并去重与可重试标记由端点测试覆盖。
 */
class ExtractionHistoryServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final long USER = 11L;

    private static final long RESUME = 22L;

    private static final long VERSION = 33L;

    private static final String SUCCESS_RESULT = """
            {"extractionTaskId":"fet_x","status":"SUCCEEDED","summary":{
              "extractorVersion":"rules-stub-1","modelStatus":"NOT_CONFIGURED","realModel":false,
              "inputTextLength":31,"candidateCount":2,"validCount":2,"createdCount":1,
              "duplicateSkippedCount":1,"batchDuplicateCount":0,"rejected":[],
              "created":[{"claimId":"c1","claimFamilyId":"cf1","claimType":"skill",
                "claimText":"熟悉 Java","verificationStatus":"needs_review","evidenceId":"e1",
                "evidenceText":"熟悉 Java",
                "locator":{"page":null,"paragraph":2,"charStart":6,"charEnd":13}}]}}
            """;

    private InMemoryAiTaskRepository repository;

    private ExtractionHistoryService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryAiTaskRepository(Clock.fixed(NOW, ZoneOffset.UTC));
        service = new ExtractionHistoryService(repository);
    }

    @Test
    @DisplayName("成功任务：taskId 来自 result_json，摘要与定位可完整回放")
    void restoresCompletedTask() {
        complete(RESUME, VERSION, SUCCESS_RESULT);

        List<ExtractionHistoryService.PersistedTask> tasks = service.listTasks(USER, VERSION);

        assertThat(tasks).hasSize(1);
        ExtractionHistoryService.PersistedTask item = tasks.get(0);
        assertThat(item.syntheticId()).isFalse();
        assertThat(item.task().taskId()).isEqualTo("fet_x");
        assertThat(item.task().status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(item.task().resumeId()).isEqualTo(RESUME);
        assertThat(item.task().resumeVersionId()).isEqualTo(VERSION);
        assertThat(item.task().createdAt()).isEqualTo(NOW);
        assertThat(item.task().summary()).isNotNull();
        assertThat(item.task().summary().createdCount()).isEqualTo(1);
        assertThat(item.task().summary().created().get(0).claimText()).isEqualTo("熟悉 Java");
        assertThat(item.task().summary().created().get(0).locator().charStart()).isEqualTo(6);
    }

    @Test
    @DisplayName("旧格式结果（只有计数）：仍能回放 taskId，摘要如实为空")
    void restoresLegacyResultWithoutSummary() {
        complete(RESUME, VERSION,
                "{\"extractionTaskId\":\"fet_legacy\",\"status\":\"SUCCEEDED\","
                        + "\"candidateCount\":3,\"createdCount\":1}");

        ExtractionHistoryService.PersistedTask item = service.listTasks(USER, VERSION).get(0);

        assertThat(item.task().taskId()).isEqualTo("fet_legacy");
        assertThat(item.task().status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(item.task().summary()).isNull();
    }

    @Test
    @DisplayName("失败任务（无 result_json）：合成 id，状态 FAILED，原因取 error_code")
    void restoresFailedTaskWithSyntheticId() {
        AiTask queued = enqueue(RESUME, VERSION);
        AiTask claimed = repository.claimNext("w", NOW, 60).orElseThrow();
        assertThat(repository.markFailedOrRetried(
                claimed, "w", "ai_unavailable", 0, NOW)).isTrue();

        ExtractionHistoryService.PersistedTask item = service.listTasks(USER, VERSION).get(0);

        assertThat(item.syntheticId()).isTrue();
        assertThat(item.task().taskId()).isEqualTo("ai_" + queued.id());
        assertThat(item.task().status()).isEqualTo(FactExtractionTask.Status.FAILED);
        assertThat(item.task().failureReason()).isEqualTo("ai_unavailable");
        assertThat(item.task().summary()).isNull();
    }

    @Test
    @DisplayName("排队中的任务：回放为进行中，且不串到其它简历版本")
    void treatsQueuedAsRunningAndFiltersByVersion() {
        enqueue(RESUME, VERSION);
        enqueue(RESUME, 44L);

        List<ExtractionHistoryService.PersistedTask> tasks = service.listTasks(USER, VERSION);

        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).task().status()).isEqualTo(FactExtractionTask.Status.RUNNING);
        assertThat(tasks.get(0).syntheticId()).isTrue();
    }

    @Test
    @DisplayName("处理器写入的 summary 能被回放（序列化/反序列化闭环）")
    void handlerStyleSummaryRoundTrips() {
        FactExtractionTask.Summary summary = new FactExtractionTask.Summary(
                "rules-stub-1", "NOT_CONFIGURED", false, 31, 1, 1, 1, 0, 0,
                List.of(),
                List.of(new FactExtractionTask.CreatedFact(
                        "c1", "cf1", "skill", "熟悉 Java", "needs_review",
                        "e1", "熟悉 Java", new ClaimLocator(null, 2, 6, 13))));
        // 与 FactExtractionAiTaskHandler 相同：默认 JsonMapper + 同名字段
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("extractionTaskId", "fet_roundtrip");
        body.put("status", "SUCCEEDED");
        body.put("summary", summary);
        complete(RESUME, VERSION, mapper.writeValueAsString(body));

        ExtractionHistoryService.PersistedTask item = service.listTasks(USER, VERSION).get(0);

        assertThat(item.task().taskId()).isEqualTo("fet_roundtrip");
        assertThat(item.task().summary()).isNotNull();
        assertThat(item.task().summary().created().get(0).claimText()).isEqualTo("熟悉 Java");
        assertThat(item.task().summary().created().get(0).locator())
                .isEqualTo(new ClaimLocator(null, 2, 6, 13));
    }

    @Test
    @DisplayName("按 taskId 查找：跨用户不可达")
    void findTaskIsUserScoped() {
        complete(RESUME, VERSION, SUCCESS_RESULT);

        assertThat(service.findTask(USER, "fet_x")).isPresent();
        assertThat(service.findTask(99L, "fet_x")).isEmpty();
        assertThat(service.findTask(USER, "fet_missing")).isEmpty();
    }

    private AiTask enqueue(long resumeId, long versionId) {
        String payload = "{\"resumeId\":" + resumeId + ",\"resumeVersionId\":" + versionId + "}";
        return repository.enqueue(
                USER, AiTaskType.FACT_EXTRACTION, "k-" + versionId + "-" + resumeId, payload);
    }

    private void complete(long resumeId, long versionId, String resultJson) {
        enqueue(resumeId, versionId);
        AiTask claimed = repository.claimNext("w", NOW, 60).orElseThrow();
        assertThat(repository.markCompleted(
                claimed.id(), "w", claimed.leaseGeneration(), resultJson, NOW)).isTrue();
    }
}

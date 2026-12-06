package com.jobpilot.aitask.handler;

import java.util.Objects;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.resume.extract.FactExtractionTask;
import com.jobpilot.resume.extract.ResumeFactExtractionService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 简历事实抽取的异步处理器（MVP #13 的首个真实任务类型）。
 *
 * <p><b>复用既有同步抽取逻辑</b>：{@link ResumeFactExtractionService#start} 仍然是
 * 唯一的抽取实现与准入裁决点；本处理器只负责从 {@code ai_tasks} 取任务、调用它、
 * 把结果摘要写入 {@code result_json}。同步端点保持不变，异步端点供长任务/后续前端切换。
 *
 * <p><b>身份</b>：userId 只来自 {@code ai_tasks.user_id}；payload 仅含 resumeId /
 * resumeVersionId，不含任何用户身份。
 *
 * <p><b>失败</b>：抽取任务失败时抛出异常，由 worker 按 0..3 预算重试；
 * 抽取实现自身的同内容去重保证重跑不会产生重复事实。
 */
public class FactExtractionAiTaskHandler implements AiTaskHandler {

    private final ResumeFactExtractionService extractionService;

    private final JsonMapper mapper = JsonMapper.builder().build();

    public FactExtractionAiTaskHandler(ResumeFactExtractionService extractionService) {
        this.extractionService = Objects.requireNonNull(
                extractionService, "extractionService 不能为 null");
    }

    @Override
    public AiTaskType type() {
        return AiTaskType.FACT_EXTRACTION;
    }

    @Override
    public String execute(AiTask task) throws Exception {
        Payload payload = parse(task.payloadJson());
        FactExtractionTask extraction = extractionService.start(
                task.userId(), payload.resumeId(), payload.resumeVersionId());
        if (extraction.status() == FactExtractionTask.Status.FAILED) {
            throw new IllegalStateException(
                    extraction.failureReason() == null ? "fact_extraction_failed"
                            : extraction.failureReason());
        }
        return resultJson(extraction);
    }

    private Payload parse(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("异步任务缺少 payload");
        }
        try {
            Payload payload = mapper.readValue(payloadJson, Payload.class);
            if (payload == null || payload.resumeId() <= 0 || payload.resumeVersionId() <= 0) {
                throw new IllegalArgumentException("异步任务 payload 缺少 resumeId/resumeVersionId");
            }
            return payload;
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("异步任务 payload 结构非法", ex);
        }
    }

    private static String resultJson(FactExtractionTask task) {
        FactExtractionTask.Summary summary = task.summary();
        StringBuilder json = new StringBuilder("{");
        json.append("\"extractionTaskId\":").append(quote(task.taskId()));
        json.append(",\"status\":").append(quote(task.status().name()));
        if (summary == null) {
            return json.append('}').toString();
        }
        json.append(",\"modelStatus\":").append(quote(summary.modelStatus()));
        json.append(",\"realModel\":").append(summary.realModel());
        json.append(",\"inputTextLength\":").append(summary.inputTextLength());
        json.append(",\"candidateCount\":").append(summary.candidateCount());
        json.append(",\"validCount\":").append(summary.validCount());
        json.append(",\"createdCount\":").append(summary.createdCount());
        json.append(",\"duplicateSkippedCount\":").append(summary.duplicateSkippedCount());
        json.append(",\"batchDuplicateCount\":").append(summary.batchDuplicateCount());
        json.append(",\"rejectedCount\":").append(summary.rejected() == null
                ? 0 : summary.rejected().size());
        return json.append('}').toString();
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(current);
            }
        }
        return out.append('"').toString();
    }

    /** 任务 payload（只含资源标识，不含身份）。 */
    record Payload(long resumeId, long resumeVersionId) {
    }
}

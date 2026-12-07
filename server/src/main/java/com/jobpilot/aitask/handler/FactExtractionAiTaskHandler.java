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
 * 把结果摘要写入 {@code result_json}。同步端点保持不变；前端已使用异步端点。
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
            // 业务失败：带真实原因（not_configured / ai_unavailable 等）抛给 worker，
            // 由它原样写入 ai_tasks.error_code，避免历史回放显示异常类名。
            String reason = extraction.failureReason();
            throw new AiTaskFailureException(reason, isRetryable(reason));
        }
        return resultJson(extraction);
    }

    /**
     * 确定性失败（配置/输入问题）重试不会成功；其余（网络、响应结构、内部错误）交给 worker 重试。
     */
    private static boolean isRetryable(String reason) {
        if (reason == null) {
            return true;
        }
        return switch (reason) {
            case "not_configured", "extractor_unauthenticated",
                    "invalid_resume_text", "resume_text_empty" -> false;
            default -> true;
        };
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
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("extractionTaskId", task.taskId());
        body.put("status", task.status().name());
        if (summary != null) {
            // 完整摘要（含 created/rejected 明细）随 result_json 持久化，
            // 供重启后的抽取历史回放；不仅是计数。
            body.put("summary", summary);
        }
        return MAPPER.writeValueAsString(body);
    }

    private static final tools.jackson.databind.json.JsonMapper MAPPER =
            tools.jackson.databind.json.JsonMapper.builder().build();

    /** 任务 payload（只含资源标识，不含身份）。 */
    record Payload(long resumeId, long resumeVersionId) {
    }
}

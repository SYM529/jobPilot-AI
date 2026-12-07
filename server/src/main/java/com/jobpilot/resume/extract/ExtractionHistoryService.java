package com.jobpilot.resume.extract;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.repository.AiTaskRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 抽取历史回放（{@code app.persistence.mode=jdbc} 时跨重启可读）。
 *
 * <p><b>来源</b>：只读 {@code ai_tasks}（V21）。异步抽取在成功时把完整
 * {@link FactExtractionTask.Summary}（含 created/rejected 明细）写入
 * {@code result_json}，本服务据此还原 {@link FactExtractionTask}。
 *
 * <p><b>读取上限</b>：只读 {@code fact_extraction} 类型，最多 {@value #HISTORY_LIMIT} 条；
 * 超过部分不进入历史/统计（避免无界读取，且不会被其他任务类型挤占窗口）。
 *
 * <p><b>与内存注册表的关系</b>：{@link ExtractionTaskRegistry} 仍是<b>当前进程</b>的
 * 实时记录（含 RUNNING 与同步端点的任务）；本服务只负责把已经落库的历史补回来，
 * 由控制器按 taskId 合并去重（同 id 以内存为准）。同步端点任务既不排队也没有
 * {@code ai_tasks} 行，因此只有异步抽取具备跨重启历史。
 *
 * <p><b>失败记录</b>：worker 失败时只写 {@code error_code}，没有 {@code result_json}，
 * 因此无法还原抽取任务 id；此时使用合成 id {@code ai_<ai_tasks.id>}，并在合并时
 * 让位于内存中的实时任务，避免同一失败出现两条。
 *
 * <p><b>只读快照</b>：回放出的任务不可重试、不参与防重复提交判定。
 * 解析失败的行（历史格式/脏数据）被跳过，不阻断整条历史。
 */
public class ExtractionHistoryService {

    /** 每次回放的最大条数（只读 {@code fact_extraction} 类型，避免被其他任务类型挤占）。 */
    private static final int HISTORY_LIMIT = 500;

    /** 失败/排队任务没有抽取任务 id 时的合成前缀。 */
    private static final String SYNTHETIC_ID_PREFIX = "ai_";

    private final AiTaskRepository repository;

    /** 独立实例：历史内的 JSON 为服务自身写入，不受请求体严格模式下未知字段的影响。 */
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ExtractionHistoryService(AiTaskRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository 不能为 null");
    }

    /** 该用户该简历版本的持久化历史（新→旧）。 */
    public List<PersistedTask> listTasks(long userId, long resumeVersionId) {
        return listAll(userId).stream()
                .filter(item -> item.task().resumeVersionId() == resumeVersionId)
                .toList();
    }

    /** 该用户全部持久化历史（新→旧，跨简历版本；质量统计与任务查询用）。 */
    public List<PersistedTask> listAll(long userId) {
        List<PersistedTask> tasks = new ArrayList<>();
        for (AiTask row : repository.listByUserIdAndType(
                userId, AiTaskType.FACT_EXTRACTION, HISTORY_LIMIT)) {
            PersistedTask task = map(row);
            if (task != null) {
                tasks.add(task);
            }
        }
        tasks.sort(Comparator.comparing(
                (PersistedTask item) -> item.task().createdAt()).reversed());
        return List.copyOf(tasks);
    }

    /** 按用户查持久化历史（跨用户不可达）。 */
    public Optional<PersistedTask> findTask(long userId, String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return Optional.empty();
        }
        for (AiTask row : repository.listByUserIdAndType(
                userId, AiTaskType.FACT_EXTRACTION, HISTORY_LIMIT)) {
            PersistedTask task = map(row);
            if (task != null && task.task().taskId().equals(taskId)) {
                return Optional.of(task);
            }
        }
        return Optional.empty();
    }

    private PersistedTask map(AiTask row) {
        if (row.taskType() != AiTaskType.FACT_EXTRACTION) {
            return null;
        }
        JsonNode payload = read(row.payloadJson());
        if (payload == null) {
            return null;
        }
        long resumeId = payload.path("resumeId").asLong(0);
        long resumeVersionId = payload.path("resumeVersionId").asLong(0);
        if (resumeId <= 0 || resumeVersionId <= 0) {
            return null;
        }
        JsonNode result = read(row.resultJson());
        String extractionTaskId = textOrNull(
                result == null ? null : result.get("extractionTaskId"));
        FactExtractionTask.Summary summary = summary(
                result == null ? null : result.get("summary"));
        boolean syntheticId = extractionTaskId == null;
        String taskId = syntheticId ? SYNTHETIC_ID_PREFIX + row.id() : extractionTaskId;
        // 失败重试次数来自 ai_tasks.retry_count（worker 预算），与内存任务的
        // “失败重试”口径不同，仅作展示；回放任务本身不可重试。
        FactExtractionTask task = FactExtractionTask.restored(
                taskId, row.userId(), resumeId, resumeVersionId,
                status(row.status()), failureReason(row), row.retryCount(),
                row.createdAt(), row.finishedAt(), summary);
        return new PersistedTask(task, syntheticId);
    }

    private static FactExtractionTask.Status status(AiTaskStatus status) {
        return switch (status) {
            case COMPLETED, COMPLETED_WITH_ERRORS -> FactExtractionTask.Status.SUCCEEDED;
            case FAILED, INTERRUPTED -> FactExtractionTask.Status.FAILED;
            case QUEUED, RUNNING -> FactExtractionTask.Status.RUNNING;
        };
    }

    private static String failureReason(AiTask row) {
        return switch (row.status()) {
            case FAILED -> blankToUnknown(row.errorCode());
            case INTERRUPTED -> row.errorCode() == null || row.errorCode().isBlank()
                    ? "interrupted" : row.errorCode();
            default -> null;
        };
    }

    private static String blankToUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private JsonNode read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(json);
            return node == null || node.isNull() ? null : node;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private FactExtractionTask.Summary summary(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return null;
        }
        try {
            return mapper.treeToValue(node, FactExtractionTask.Summary.class);
        } catch (RuntimeException ex) {
            // 旧格式（只有计数、没有 summary 对象）或脏数据：如实留空，不阻断历史
            return null;
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String value = node.asText();
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 一条持久化历史。
     *
     * @param task        还原出的只读任务快照
     * @param syntheticId 是否因缺少抽取任务 id 而使用合成 id（失败/排队中的异步任务）
     */
    public record PersistedTask(FactExtractionTask task, boolean syntheticId) {
    }
}

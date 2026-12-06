package com.jobpilot.aitask.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.aitask.repository.InMemoryAiTaskRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 异步任务应用服务测试（MVP #13）：客户端幂等键语义。
 *
 * <p>一次用户动作一个键：同键重试复用任务；不同键（重新抽取）产生新任务；
 * 未提供键时退化为按版本幂等（兼容旧调用）。
 */
class AiTaskServiceTest {

    private static final long USER = 7L;

    private static final Instant NOW = Instant.parse("2026-12-06T13:00:00Z");

    private AiTaskService service;

    @BeforeEach
    void setUp() {
        service = new AiTaskService(new InMemoryAiTaskRepository(
                Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    @Test
    @DisplayName("同一客户端键重复提交 → 返回同一任务")
    void sameClientKeyReusesTask() {
        AiTaskService.TaskView first = service.enqueueFactExtraction(USER, 1, 2, "action-1");
        AiTaskService.TaskView second = service.enqueueFactExtraction(USER, 1, 2, "action-1");

        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(first.status()).isEqualTo("queued");
    }

    @Test
    @DisplayName("不同客户端键（重新抽取）→ 产生新任务")
    void differentClientKeysCreateNewTasks() {
        AiTaskService.TaskView first = service.enqueueFactExtraction(USER, 1, 2, "action-1");
        AiTaskService.TaskView second = service.enqueueFactExtraction(USER, 1, 2, "action-2");

        assertThat(second.taskId()).isNotEqualTo(first.taskId());
    }

    @Test
    @DisplayName("未提供键 → 按版本幂等（兼容旧调用）")
    @SuppressWarnings("deprecation")
    void withoutKeyKeepsVersionIdempotency() {
        AiTaskService.TaskView first = service.enqueueFactExtraction(USER, 1, 2);
        AiTaskService.TaskView second = service.enqueueFactExtraction(USER, 1, 2);

        assertThat(second.taskId()).isEqualTo(first.taskId());
    }

    @Test
    @DisplayName("非法客户端键 → 40001，不创建任务")
    void invalidClientKeyRejected() {
        assertThatThrownBy(() -> service.enqueueFactExtraction(USER, 1, 2, "bad key with spaces"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));

        assertThatThrownBy(() -> service.enqueueFactExtraction(USER, 1, 2, "x".repeat(65)))
                .isInstanceOf(BusinessException.class);
    }
}

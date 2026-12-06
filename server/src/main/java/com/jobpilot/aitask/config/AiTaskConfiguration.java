package com.jobpilot.aitask.config;

import java.time.Clock;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.jobpilot.aitask.handler.AiTaskHandler;
import com.jobpilot.aitask.handler.FactExtractionAiTaskHandler;
import com.jobpilot.aitask.repository.AiTaskRepository;
import com.jobpilot.aitask.service.AiTaskService;
import com.jobpilot.aitask.worker.AiTaskExecutionService;
import com.jobpilot.aitask.worker.AiTaskWorker;
import com.jobpilot.resume.extract.ResumeFactExtractionService;

/**
 * 异步任务装配（MVP #13）。
 *
 * <p>仓储实现由 {@code app.persistence.mode} 在
 * {@link com.jobpilot.config.PersistenceConfiguration} 互斥装配；
 * 本类只装配 worker / 执行器 / 处理器 / 应用服务，不含任何模式分支。
 *
 * <p>worker 可用 {@code app.ai-tasks.worker-enabled=false} 关闭（关闭时任务只排队不执行）。
 */
@Configuration
@EnableAsync
@EnableScheduling
@EnableConfigurationProperties(AiTaskProperties.class)
public class AiTaskConfiguration {

    @Bean("aiTaskExecutor")
    public ThreadPoolTaskExecutor aiTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("ai-task-");
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    @Bean
    public AiTaskService aiTaskService(AiTaskRepository aiTaskRepository) {
        return new AiTaskService(aiTaskRepository);
    }

    @Bean
    public FactExtractionAiTaskHandler factExtractionAiTaskHandler(
            ResumeFactExtractionService resumeFactExtractionService) {
        return new FactExtractionAiTaskHandler(resumeFactExtractionService);
    }

    @Bean
    public AiTaskExecutionService aiTaskExecutionService(
            AiTaskRepository aiTaskRepository,
            List<AiTaskHandler> handlers,
            AiTaskProperties properties) {
        return new AiTaskExecutionService(
                aiTaskRepository, handlers, Clock.systemUTC(), properties.getMaxRetries());
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "app.ai-tasks", name = "worker-enabled",
            havingValue = "true", matchIfMissing = true)
    public AiTaskWorker aiTaskWorker(
            AiTaskRepository aiTaskRepository,
            AiTaskExecutionService aiTaskExecutionService,
            AiTaskProperties properties) {
        return new AiTaskWorker(
                aiTaskRepository, aiTaskExecutionService, properties, Clock.systemUTC());
    }
}

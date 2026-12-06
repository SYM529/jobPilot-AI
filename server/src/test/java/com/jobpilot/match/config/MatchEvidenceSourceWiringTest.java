package com.jobpilot.match.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.fact.ClaimBackedEvidenceSource;
import com.jobpilot.match.fact.ResumeEvidenceSource;
import com.jobpilot.match.fact.TextResumeEvidenceSource;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 证据源<b>生产接线</b>测试（E.10-A）。
 *
 * <p>为什么需要它：{@code ClaimBackedEvidenceSource} 有单测、有 Bean 方法，
 * 但如果没有一处验证"切到 claims 时容器里真的换成它"，就无法排除
 * "代码在、线没接"的情况。这里用 {@link ApplicationContextRunner} 只加载
 * {@link MatchConfiguration}（不启动整应用、不连数据库），直接断言容器里的实现类型。
 */
class MatchEvidenceSourceWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(MatchConfiguration.class)
            .withBean(RestClient.class, RestClient::create)
            .withBean(ResumeRepository.class, () -> mock(ResumeRepository.class))
            .withBean(ResumeVersionRepository.class, () -> mock(ResumeVersionRepository.class))
            .withBean(ClaimService.class, () -> mock(ClaimService.class))
            .withBean(JobRepository.class, () -> mock(JobRepository.class))
            .withBean(JobMatchRepository.class, () -> mock(JobMatchRepository.class));

    @Test
    @DisplayName("默认（未配置）→ 简历原文证据源，行为与 E.4-A/B/C1 一致")
    void defaultWiresTextSource() {
        runner.run(context -> assertThat(context.getBean(ResumeEvidenceSource.class))
                .isInstanceOf(TextResumeEvidenceSource.class));
    }

    @Test
    @DisplayName("app.match.evidence-source=claims → 容器里换成事实层证据源")
    void claimsPropertyWiresClaimSource() {
        runner.withPropertyValues("app.match.evidence-source=claims")
                .run(context -> assertThat(context.getBean(ResumeEvidenceSource.class))
                        .isInstanceOf(ClaimBackedEvidenceSource.class));
    }

    @Test
    @DisplayName("非法取值 → 绑定阶段即失败（不静默回退到简历原文）")
    void illegalValueFailsFast() {
        runner.withPropertyValues("app.match.evidence-source=claims_v2")
                .run(context -> assertThat(context).hasFailed());
    }
}

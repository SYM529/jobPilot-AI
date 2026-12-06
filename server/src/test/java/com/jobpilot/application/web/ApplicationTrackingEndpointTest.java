package com.jobpilot.application.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.repository.ApplicationProgressAuditLog;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationProgressAuditLog;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.service.ApplicationTrackingService;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 申请跟踪端点 HTTP 测试（E.16）。
 *
 * <p>真实链路：Controller → ApplicationTrackingService → 内存测试替身仓储。
 * 覆盖匿名 401、跨用户 404、非法 event 400、报告成功 200（来源固定
 * user_reported）、终态保护 422、时间线 200 结构；全程不连数据库。
 */
@WebMvcTest(
        controllers = {ApplicationTrackingController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ApplicationTrackingEndpointTest.Fixture.class)
class ApplicationTrackingEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryApplicationRepository applications;

    @BeforeEach
    void setUp() {
        applications.clear();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private long seedApplication(long userId) {
        return applications.insert(new ApplicationRepository.NewApplication(
                userId, 100 + userId, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
    }

    @Test
    @DisplayName("匿名访问：401 40101（时间线与报告端点）")
    void anonymousRejected() throws Exception {
        mockMvc.perform(get("/api/v1/applications/1/timeline"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        mockMvc.perform(post("/api/v1/applications/1/report")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"delivered\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("E16-4：报告已投递 200，来源固定 user_reported，申请状态不变")
    void reportDeliveredSucceeds() throws Exception {
        long applicationId = seedApplication(OWNER);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"delivered\","
                                + "\"appliedAt\":\"2026-11-30T10:00:00Z\",\"note\":\"已投递\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.event").value("delivered"))
                .andExpect(jsonPath("$.data.before.status").value("drafted"))
                .andExpect(jsonPath("$.data.after.status").value("drafted"))
                .andExpect(jsonPath("$.data.after.appliedAt").value("2026-11-30T10:00:00Z"))
                .andExpect(jsonPath("$.data.after.completionSource").value("user_reported"))
                .andExpect(jsonPath("$.data.notice").exists());
    }

    @Test
    @DisplayName("E16-4：回填终态 200（completed 携带 user_reported 来源）")
    void reportCompletedSucceeds() throws Exception {
        long applicationId = seedApplication(OWNER);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"completed\",\"note\":\"已结束\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.after.status").value("completed"))
                .andExpect(jsonPath("$.data.after.completionSource").value("user_reported"));
    }

    @Test
    @DisplayName("E16-10：非法 event 400；终态后再报告 422；重复投递 422")
    void invalidAndConflictingReportsRejected() throws Exception {
        long applicationId = seedApplication(OWNER);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"offer\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"delivered\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"delivered\"}"))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"completed\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"withdrawn\"}"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("跨用户：报告与时间线一律 404 40409（不泄露存在性）")
    void crossUserRejected() throws Exception {
        long applicationId = seedApplication(OWNER);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/report")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"delivered\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/timeline")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("E16-8：时间线 200，事件含真实时间与来源字段")
    void timelineReturnsStructure() throws Exception {
        long applicationId = seedApplication(OWNER);

        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/timeline")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].type").value("application_created"))
                .andExpect(jsonPath("$.data[0].source").value("system"))
                .andExpect(jsonPath("$.data[0].derived").value(false));
    }

    @TestConfiguration
    static class Fixture {

        @Bean
        public InMemoryApplicationRepository inMemoryApplicationRepository() {
            return new InMemoryApplicationRepository();
        }

        @Bean
        public ApplicationMaterialStore applicationMaterialStore() {
            return new ApplicationMaterialStore(
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public InMemoryApprovalRepository inMemoryApprovalRepository() {
            return new InMemoryApprovalRepository();
        }

        @Bean
        public ApprovalAuditRepository approvalAuditRepository() {
            return new ApprovalAuditLog(
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public ApplicationProgressAuditLog applicationProgressAuditLog() {
            return new InMemoryApplicationProgressAuditLog();
        }

        @Bean
        public ApplicationTrackingService applicationTrackingService(
                ApplicationRepository applicationRepository,
                ApplicationMaterialStore store,
                InMemoryApprovalRepository approvalRepository,
                ApprovalAuditRepository approvalAuditRepository,
                ApplicationProgressAuditLog progressAuditLog) {
            return new ApplicationTrackingService(
                    applicationRepository, store, approvalRepository, approvalAuditRepository,
                    progressAuditLog,
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public AuthProperties authProperties() {
            AuthProperties properties = new AuthProperties();
            properties.getJwt().setPrimaryKid(AuthTestFixtures.PRIMARY_KID);
            properties.getJwt().getKeys().put(
                    AuthTestFixtures.PRIMARY_KID, "ERERERERERERERERERERERERERERERERERERERERERE=");
            return properties;
        }

        @Bean
        public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
            return new JwtKeyRegistry(
                    properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(JwtKeyRegistry registry, AuthProperties properties) {
            return new JwtCodec(registry,
                    properties.getJwt().getIssuer(), properties.getJwt().getAudience(),
                    Clock.systemUTC());
        }

        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
                failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }
    }
}

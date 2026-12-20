package com.jobpilot.approval.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;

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

import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.approval.service.ApprovalService;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 审批端点 HTTP 测试（E.6-C）。
 *
 * <p>真实链路：Controller → ApprovalService → 领域校验（内存替身仓储）。
 * 匿名 401 / 跨用户 404 / 重复消费 40910 / 哈希不一致 42208 /
 * 响应可靠性标注（persistence=in_memory、reliable=false）都是真实行为。
 */
@WebMvcTest(
        controllers = {ApprovalController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ApprovalEndpointTest.Fixture.class)
class ApprovalEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryApplicationRepository applications;

    @Autowired
    private ApplicationMaterialStore store;

    @Autowired
    private InMemoryApprovalRepository approvals;

    @Autowired
    private ApprovalService approvalService;

    private long applicationId;

    private ApplicationVersion version;

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    @BeforeEach
    void setUp() {
        applications.clear();
        store.clear();
        approvals.clear();
        applicationId = applications.insert(new ApplicationRepository.NewApplication(
                OWNER, 1L, null, ApplicationStatus.DRAFTED,
                com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null)).id();
        version = store.appendVersion(OWNER, applicationId, ApplicationVersionKind.RESUME,
                "简历正文内容", ApplicationVersionCause.CREATE, "manual-create");
    }

    private long approveViaHttp() throws Exception {
        String body = mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(body.split("\"id\":")[1].split(",")[0]);
    }

    // ------------------------------------------------------------------
    // 认证与创建
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.7-D 客户端伪造 approvedBy：未知字段被严格拒绝（400），不产生审批")
    void clientCannotForgeApprover() throws Exception {
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + ",\"approvedBy\":999}"))
                .andExpect(status().isBadRequest());
        assertThat(approvals.size(OWNER)).isZero();
    }

    @Test
    @DisplayName("匿名批准：401 40101（审批必须由已认证用户主动提交）")
    void anonymousApproveRejected() throws Exception {
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("批准：200 + 绑定版本与哈希 + 可靠性标注（in_memory / reliable=false / 非投递）")
    void approveReturnsBoundApprovalWithReliabilityNotice() throws Exception {
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + ",\"expiresAt\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.applicationId").value(applicationId))
                .andExpect(jsonPath("$.data.applicationVersionId").value(version.id()))
                .andExpect(jsonPath("$.data.contentType").value("resume"))
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.contentHash").value(version.contentHash()))
                .andExpect(jsonPath("$.data.consumedAt").doesNotExist())
                .andExpect(jsonPath("$.data.persistence").value("in_memory"))
                .andExpect(jsonPath("$.data.reliable").value(false))
                .andExpect(jsonPath("$.data.notice").value(
                        org.hamcrest.Matchers.containsString("不能作为真实投递的可靠依据")))
                // E.6-C1：成功响应同样携带可靠性标注头
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));
    }

    @Test
    @DisplayName("E.10-C / N-1 批准非当前版本：42210，且不产生任何审批记录（可靠性头照常携带）")
    void approveNonCurrentVersionRejected() throws Exception {
        // 追加 v2 后，v1 成为非当前版本；v1 此前没有任何审批行
        store.appendVersion(OWNER, applicationId, ApplicationVersionKind.RESUME,
                "更新的第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42210))
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));

        assertThat(approvals.size(OWNER)).isZero();
    }

    @Test
    @DisplayName("空正文版本批准：422 42216，不产生审批记录")
    void approveBlankContentVersionRejected() throws Exception {
        ApplicationVersion blank = store.appendVersion(OWNER, applicationId,
                ApplicationVersionKind.RESUME, "   ", ApplicationVersionCause.USER_EDIT,
                "manual-edit");

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + blank.id() + "}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42216));

        assertThat(approvals.size(OWNER)).isZero();
    }

    @Test
    @DisplayName("E.6-C1 可靠性标注头覆盖异常响应：401 / 42210 / 40910 均携带")
    void reliabilityHeadersCoverErrorResponses() throws Exception {
        // ① 未认证 401（安全过滤器生成，验证过滤器早于认证链）
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));

        // ② 42210：批准 v1 后追加 v2，再用 v1 消费
        long approvalId = approveViaHttp();
        ApplicationVersion v2 = store.appendVersion(OWNER, applicationId,
                ApplicationVersionKind.RESUME, "更新的第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id()
                                + ",\"contentHash\":\"" + version.contentHash() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42210))
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));

        // ③ 40910：对最新版本（v2）重新批准并消费两次
        String approveBody = "{\"versionId\":" + v2.id() + "}";
        String approveResponse = mockMvc.perform(
                        post("/api/v1/applications/" + applicationId + "/approvals")
                                .header("Authorization", bearer(OWNER))
                                .contentType(MediaType.APPLICATION_JSON).content(approveBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long freshApproval = Long.parseLong(
                approveResponse.split("\"id\":")[1].split(",")[0]);
        String body = "{\"versionId\":" + v2.id()
                + ",\"contentHash\":\"" + v2.contentHash() + "\"}";
        mockMvc.perform(post("/api/v1/approvals/" + freshApproval + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/approvals/" + freshApproval + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40910))
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));

        // ④ 非审批路径不加头（不污染其他模块响应）
        mockMvc.perform(get("/api/v1/not-an-approval-path")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("X-JobPilot-Approval-Persistence"));
    }

    @Test
    @DisplayName("重新批准已作废版本：409 + 40911（E.7-F-F-B 新增错误码，与 40910 语义区分）")
    void reapproveVoidedVersionRejectedWith40911() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/void")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40911))
                .andExpect(jsonPath("$.message",
                        org.hamcrest.Matchers.containsString("已终结")))
                // 可靠性标注头同样覆盖该错误响应（与 40910 一致的过滤器行为）
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andExpect(header().string("X-JobPilot-Approval-Reliable", "false"));

        // 仍然只有一条审批记录，且状态未变
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("voided"));
    }

    @Test
    @DisplayName("缺少 versionId：400 40001（不接受无版本的泛化批准）")
    void missingVersionRejected() throws Exception {
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("跨用户批准：404 40409（不泄露他人申请存在性）")
    void crossUserApproveNotFound() throws Exception {
        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id() + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    // ------------------------------------------------------------------
    // 查询与审计
    // ------------------------------------------------------------------

    @Test
    @DisplayName("列表/详情/审计：真实返回；跨用户详情 404 40411")
    void listDetailAudit() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/approvals")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(approvalId));

        mockMvc.perform(get("/api/v1/approvals/" + approvalId)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"));

        mockMvc.perform(get("/api/v1/approvals/" + approvalId + "/audit")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].action").value("approval_request"))
                .andExpect(jsonPath("$.data[0].contentHash").value(version.contentHash()));

        mockMvc.perform(get("/api/v1/approvals/" + approvalId)
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40411));
    }

    // ------------------------------------------------------------------
    // 消费
    // ------------------------------------------------------------------

    @Test
    @DisplayName("消费：200 + status=consumed + consumedAt 非空")
    void consumeSucceeds() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id()
                                + ",\"contentHash\":\"" + version.contentHash() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("consumed"))
                .andExpect(jsonPath("$.data.consumedAt").isNotEmpty());
    }

    @Test
    @DisplayName("重复消费：409 40910（审批单次消费）")
    void duplicateConsumeRejected() throws Exception {
        long approvalId = approveViaHttp();
        String body = "{\"versionId\":" + version.id()
                + ",\"contentHash\":\"" + version.contentHash() + "\"}";
        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40910));
    }

    @Test
    @DisplayName("哈希不一致：422 42208（审批只授权确切内容）")
    void hashMismatchRejected() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id()
                                + ",\"contentHash\":\"" + "0".repeat(64) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42208));
    }

    @Test
    @DisplayName("作废后消费：409 40910；跨用户消费：404 40411")
    void voidThenConsumeAndCrossUserConsume() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/void")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("voided"));

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id()
                                + ",\"contentHash\":\"" + version.contentHash() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40910));

        // 同一版本重批已被 40911 拒绝（E.7-F-F-B），要拿到第二条审批必须用**新版本**
        ApplicationVersion v2 = store.appendVersion(OWNER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文",
                ApplicationVersionCause.USER_EDIT, "manual-edit");
        String v2Response = mockMvc.perform(
                        post("/api/v1/applications/" + applicationId + "/approvals")
                                .header("Authorization", bearer(OWNER))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"versionId\":" + v2.id() + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long otherApproval = Long.parseLong(v2Response.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(post("/api/v1/approvals/" + otherApproval + "/consume")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + v2.id()
                                + ",\"contentHash\":\"" + v2.contentHash() + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40411));
    }

    @Test
    @DisplayName("不存在的审批：404 40411")
    void unknownApprovalNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/approvals/9999")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40411));
    }

    @Test
    @DisplayName("contentHash 长度非法：400 40001（拒绝非 SHA-256 输入）")
    void malformedHashRejected() throws Exception {
        long approvalId = approveViaHttp();

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + version.id()
                                + ",\"contentHash\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    // ------------------------------------------------------------------
    // 装配
    // ------------------------------------------------------------------

    @TestConfiguration
    static class Fixture {

        @Bean
        public InMemoryApplicationRepository inMemoryApplicationRepository() {
            return new InMemoryApplicationRepository();
        }

        @Bean
        public ApplicationMaterialStore applicationMaterialStore() {
            return new ApplicationMaterialStore(Clock.systemUTC());
        }

        @Bean
        public InMemoryApprovalRepository inMemoryApprovalRepository() {
            return new InMemoryApprovalRepository();
        }

        @Bean
        public ApprovalAuditLog approvalAuditLog() {
            return new ApprovalAuditLog(Clock.systemUTC());
        }

        @Bean
        public ApprovalService approvalService(
                InMemoryApprovalRepository approvalRepository,
                ApprovalAuditLog auditLog,
                ApplicationRepository applicationRepository,
                ApplicationMaterialStore store) {
            return new ApprovalService(approvalRepository, auditLog,
                    applicationRepository, store, Clock.systemUTC());
        }

        @Bean
        public ApprovalReliabilityHeaderFilter approvalReliabilityHeaderFilter() {
            return new ApprovalReliabilityHeaderFilter();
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

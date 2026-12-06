package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * E.7-D 实施 B 的仓储契约测试：<b>userId 是每个读写方法的强制条件</b>。
 *
 * <p>覆盖三项不变量：
 * <ol>
 *   <li>跨用户读取 → 空/404，且不泄露"存在性"差异；</li>
 *   <li>跨用户写入 CAS → 0（不生效）；</li>
 *   <li>引用快照一次定格 → 重放 40909；跨用户读取引用 → 空。</li>
 * </ol>
 *
 * <p>纯内存实现验证（JDBC 侧同一契约需 MySQL 环境，标 BLOCKED）。
 */
class RepositoryTenantIsolationTest {

    private static final long OWNER = 31L;

    private static final long OTHER = 32L;

    private static final long APP = 41L;

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    private ApplicationMaterialStore store;

    private InMemoryApprovalRepository approvals;

    private ApplicationVersion version;

    @BeforeEach
    void setUp() {
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        approvals = new InMemoryApprovalRepository();
        version = store.appendVersion(OWNER, APP, ApplicationVersionKind.RESUME, "本人正文",
                ApplicationVersionCause.CREATE, "manual-create");
    }

    @Test
    @DisplayName("版本读取：跨用户 40410，本人可读")
    void versionReadIsTenantScoped() {
        assertThat(store.findVersion(OWNER, APP, version.id()).content()).isEqualTo("本人正文");
        assertThatThrownBy(() -> store.findVersion(OTHER, APP, version.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("版本列表与当前版本：跨用户为空（不是\"别人的数据\")")
    void versionListsAreTenantScoped() {
        assertThat(store.findVersions(OWNER, APP)).hasSize(1);
        assertThat(store.findVersions(OTHER, APP)).isEmpty();
        assertThat(store.findCurrent(OWNER, APP, ApplicationVersionKind.RESUME)).isPresent();
        assertThat(store.findCurrent(OTHER, APP, ApplicationVersionKind.RESUME)).isEmpty();
    }

    @Test
    @DisplayName("引用快照：跨用户读取为空（不暴露他人版本是否存在）")
    void refsReadIsTenantScoped() {
        store.save(OWNER, version.id(), List.of(new GenerationClaimRefRepository.NewRef(
                0, "c_skill_v1", null, GenerationClaimRefRole.PRIMARY)));

        assertThat(store.findRefs(OWNER, version.id())).hasSize(1);
        assertThat(store.findRefs(OTHER, version.id())).isEmpty();
    }

    @Test
    @DisplayName("引用一次定格：重放 40909，原快照不被覆盖")
    void refsAreRecordedOnce() {
        store.save(OWNER, version.id(), List.of(new GenerationClaimRefRepository.NewRef(
                0, "c_skill_v1", null, GenerationClaimRefRole.PRIMARY)));

        assertThatThrownBy(() -> store.save(OWNER, version.id(),
                List.of(new GenerationClaimRefRepository.NewRef(
                        1, "c_other_v1", null, GenerationClaimRefRole.SUPPORTING))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED));
        assertThat(store.findRefs(OWNER, version.id()))
                .extracting(GenerationClaimRef::claimId)
                .containsExactly("c_skill_v1");
    }

    @Test
    @DisplayName("审批仓储：跨用户查不到、CAS 不生效（消费与作废都返回 0）")
    void approvalRepositoryIsTenantScoped() {
        Approval approval = approvals.insert(new Approval(
                0L, OWNER, APP, version.id(), ApplicationVersionKind.RESUME,
                version.contentHash(), version.versionNo(), ApprovalStatus.APPROVED,
                NOW, OWNER, null, null, NOW));

        assertThat(approvals.findByIdAndUserId(approval.id(), OWNER)).isPresent();
        assertThat(approvals.findByIdAndUserId(approval.id(), OTHER)).isEmpty();
        assertThat(approvals.findByUserId(OTHER)).isEmpty();

        assertThat(approvals.compareAndConsume(approval.id(), OTHER,
                ApprovalStatus.APPROVED, NOW)).isZero();
        assertThat(approvals.compareAndVoid(approval.id(), OTHER,
                ApprovalStatus.APPROVED)).isZero();

        // 他人尝试后，本人记录仍是 approved（未被越权改动）
        assertThat(approvals.findByIdAndUserId(approval.id(), OWNER).orElseThrow().status())
                .isEqualTo(ApprovalStatus.APPROVED);
        // 本人消费成功，且只成功一次
        assertThat(approvals.compareAndConsume(approval.id(), OWNER,
                ApprovalStatus.APPROVED, NOW)).isEqualTo(1);
        assertThat(approvals.compareAndConsume(approval.id(), OWNER,
                ApprovalStatus.APPROVED, NOW)).isZero();
    }
}

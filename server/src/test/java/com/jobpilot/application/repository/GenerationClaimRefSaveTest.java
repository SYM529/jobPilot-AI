package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * E.7-D1 实施 B 的测试：引用主键由<b>仓储</b>分配并真实返回。
 *
 * <p>验证四件事：
 * <ol>
 *   <li>{@code NewRef} 没有 id 组件——客户端/业务层在结构上无法指定主键；</li>
 *   <li>内存 {@code save} 返回的 id 与 {@code findRefs} 回读的一致（不是"编"出来的）；</li>
 *   <li>重复保存 → 40909（一次性定格不被破坏）；</li>
 *   <li>JDBC 插入语句不含 id 列、无 {@code MAX(id)}（主键只能由数据库生成）。</li>
 * </ol>
 * 真实数据库的 generated key 取值需 MySQL 环境 → BLOCKED。
 */
class GenerationClaimRefSaveTest {

    private static final long USER = 51L;

    private static final long APP = 61L;

    private static final Instant NOW = Instant.parse("2026-11-29T11:00:00Z");

    private ApplicationMaterialStore store;

    private ApplicationVersion version;

    @BeforeEach
    void setUp() {
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        version = store.appendVersion(USER, APP, ApplicationVersionKind.RESUME, "正文",
                ApplicationVersionCause.CREATE, "manual-create");
    }

    @Test
    @DisplayName("NewRef 没有 id 组件：不存在\"客户端指定数据库主键\"的入口")
    void newRefHasNoIdComponent() {
        assertThat(Arrays.stream(
                        GenerationClaimRefRepository.NewRef.class.getRecordComponents())
                .map(RecordComponent::getName))
                .containsExactly("bulletIndex", "claimId", "evidenceId", "role")
                .doesNotContain("id");
    }

    @Test
    @DisplayName("内存 save：返回正 ID 且与回读记录逐字段一致（同一主键）")
    void memorySaveReturnsRealIds() {
        List<GenerationClaimRef> saved = store.save(USER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, "c_skill_v1", "e_1", GenerationClaimRefRole.PRIMARY),
                new GenerationClaimRefRepository.NewRef(
                        1, "c_skill_v2", null, GenerationClaimRefRole.SUPPORTING)));

        assertThat(saved).hasSize(2);
        assertThat(saved).allSatisfy(ref -> assertThat(ref.id()).isPositive());
        assertThat(saved.get(0).id()).isNotEqualTo(saved.get(1).id());

        List<GenerationClaimRef> reloaded = store.findRefs(USER, version.id());
        assertThat(reloaded).extracting(GenerationClaimRef::id)
                .containsExactlyElementsOf(saved.stream().map(GenerationClaimRef::id).toList());
        assertThat(reloaded).extracting(GenerationClaimRef::claimId)
                .containsExactly("c_skill_v1", "c_skill_v2");
    }

    @Test
    @DisplayName("内存 save：第二次调用不产生新 ID、原快照不被覆盖（40909）")
    void secondSaveRejectedAndSnapshotUnchanged() {
        List<GenerationClaimRef> first = store.save(USER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, "c_skill_v1", null, GenerationClaimRefRole.PRIMARY)));
        long firstId = first.get(0).id();

        assertThatThrownBy(() -> store.save(USER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        1, "c_other_v1", null, GenerationClaimRefRole.SUPPORTING))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED));

        assertThat(store.findRefs(USER, version.id()))
                .extracting(GenerationClaimRef::id)
                .containsExactly(firstId);
    }

    @Test
    @DisplayName("JDBC 插入语句：列清单无 id、无 MAX(id)，7 个占位符对应 7 个业务列")
    void jdbcInsertReliesOnGeneratedKey() {
        assertThat(JdbcGenerationClaimRefRepository.INSERT_SQL)
                .contains("INSERT INTO generation_claim_refs (user_id")
                .doesNotContain("(id,")
                .doesNotContain("MAX(id)");
        assertThat(JdbcGenerationClaimRefRepository.INSERT_SQL.split("\\?", -1).length - 1)
                .isEqualTo(7);
    }

    @Test
    @DisplayName("NewRef 校验：负 bulletIndex / 空 claimId / 空 role 被拒绝")
    void newRefValidatesBusinessFields() {
        assertThatThrownBy(() -> new GenerationClaimRefRepository.NewRef(
                -1, "c_x_v1", null, GenerationClaimRefRole.PRIMARY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationClaimRefRepository.NewRef(
                0, "  ", null, GenerationClaimRefRole.PRIMARY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationClaimRefRepository.NewRef(
                0, "c_x_v1", null, null))
                .isInstanceOf(NullPointerException.class);
    }
}

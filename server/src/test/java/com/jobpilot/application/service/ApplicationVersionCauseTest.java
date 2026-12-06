package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.ContentHash;

/**
 * E.7-D 实施 A 的领域测试：{@code cause} 四值、{@code cause} 与 {@code generator} 独立、
 * 版本不可变、versionNo 按 kind 独立递增。
 *
 * <p>全部为纯内存测试（不依赖数据库）；JDBC 侧对应行为需 MySQL 环境，标 BLOCKED。
 */
class ApplicationVersionCauseTest {

    private static final long USER = 7L;

    private static final long APP = 11L;

    private static final Instant NOW = Instant.parse("2026-11-29T08:00:00Z");

    private ApplicationMaterialStore store;

    @BeforeEach
    void setUp() {
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("cause 恰好四值且与 Q-17 裁决逐字一致（不得增删）")
    void causeHasExactlyFourApprovedValues() {
        assertThat(ApplicationVersionCause.values())
                .extracting(ApplicationVersionCause::dbValue)
                .containsExactly("create", "user_edit", "refine", "regenerate");
    }

    @Test
    @DisplayName("cause 严格解析：未知取值抛异常，不做兜底")
    void unknownCauseRejected() {
        assertThatThrownBy(() -> ApplicationVersionCause.fromDbValue("ai_magic"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未知的材料版本原因");
        assertThatThrownBy(() -> ApplicationVersionCause.fromDbValue(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("E.7-D1 更正：generator 取值与 cause 字面相同不再被拒绝（规格无值域互斥）")
    void generatorLiteralEqualToCauseIsAllowed() {
        // 冻结规格只有 generator VARCHAR(64) NULL，没有"不得等于 cause 取值"的约束；
        // E.7-D 曾加该互斥，属自创规则，已删除。
        ApplicationVersion version = new ApplicationVersion(
                1L, USER, APP, 1, ApplicationVersionKind.RESUME, "正文",
                ContentHash.sha256Hex("正文"), ApplicationVersionCause.CREATE, "create", NOW);

        assertThat(version.generator()).isEqualTo("create");
        assertThat(version.cause()).isEqualTo(ApplicationVersionCause.CREATE);
    }

    @Test
    @DisplayName("generator 仅受长度约束（VARCHAR(64)），超长被拒")
    void generatorLengthEnforced() {
        String tooLong = "g".repeat(65);
        assertThatThrownBy(() -> new ApplicationVersion(
                1L, USER, APP, 1, ApplicationVersionKind.RESUME, "正文",
                ContentHash.sha256Hex("正文"), ApplicationVersionCause.CREATE, tooLong, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("generator 长度不得超过 64");
    }

    @Test
    @DisplayName("四种 cause 均合法；cause=null 被拒绝（不因删除互斥而放宽）")
    void allFourCausesAreValidAndNullRejected() {
        for (ApplicationVersionCause cause : ApplicationVersionCause.values()) {
            ApplicationVersion version = new ApplicationVersion(
                    1L, USER, APP, 1, ApplicationVersionKind.RESUME, "正文",
                    ContentHash.sha256Hex("正文"), cause, "any-generator", NOW);
            assertThat(version.cause()).isEqualTo(cause);
        }
        assertThatThrownBy(() -> new ApplicationVersion(
                1L, USER, APP, 1, ApplicationVersionKind.RESUME, "正文",
                ContentHash.sha256Hex("正文"), null, "manual-create", NOW))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("创建路径：cause=CREATE，generator=manual-create（两者同时存在且不同）")
    void createAppendUsesCreateCause() {
        ApplicationVersion version = store.appendVersion(
                USER, APP, ApplicationVersionKind.RESUME, "初稿",
                ApplicationVersionCause.CREATE, "manual-create");

        assertThat(version.cause()).isEqualTo(ApplicationVersionCause.CREATE);
        assertThat(version.generator()).isEqualTo("manual-create");
        assertThat(version.cause().dbValue()).isNotEqualTo(version.generator());
    }

    @Test
    @DisplayName("编辑路径：cause=USER_EDIT，且旧版本正文与哈希逐字不变（历史不可变）")
    void editAppendUsesUserEditAndKeepsHistoryImmutable() {
        ApplicationVersion v1 = store.appendVersion(
                USER, APP, ApplicationVersionKind.RESUME, "第一版正文",
                ApplicationVersionCause.CREATE, "manual-create");
        ApplicationVersion v2 = store.appendVersion(
                USER, APP, ApplicationVersionKind.RESUME, "第二版正文",
                ApplicationVersionCause.USER_EDIT, "manual-edit");

        assertThat(v2.cause()).isEqualTo(ApplicationVersionCause.USER_EDIT);
        assertThat(v2.versionNo()).isEqualTo(2);
        // 旧版本原样（正文 / 哈希 / cause 都不被覆盖）
        ApplicationVersion reloadedV1 = store.findVersion(USER, APP, v1.id());
        assertThat(reloadedV1.content()).isEqualTo("第一版正文");
        assertThat(reloadedV1.contentHash()).isEqualTo(ContentHash.sha256Hex("第一版正文"));
        assertThat(reloadedV1.cause()).isEqualTo(ApplicationVersionCause.CREATE);
        assertThat(reloadedV1.versionNo()).isEqualTo(1);
    }

    @Test
    @DisplayName("versionNo 按 kind 独立递增：RESUME 1/2、COVER 1 互不干扰")
    void versionNoIsIndependentPerKind() {
        store.appendVersion(USER, APP, ApplicationVersionKind.RESUME, "r1",
                ApplicationVersionCause.CREATE, "manual-create");
        store.appendVersion(USER, APP, ApplicationVersionKind.RESUME, "r2",
                ApplicationVersionCause.USER_EDIT, "manual-edit");
        ApplicationVersion cover = store.appendVersion(USER, APP, ApplicationVersionKind.COVER, "c1",
                ApplicationVersionCause.CREATE, "generation:local-template-v1");

        assertThat(cover.versionNo()).isEqualTo(1);
        assertThat(store.findCurrent(USER, APP, ApplicationVersionKind.RESUME).orElseThrow()
                .versionNo()).isEqualTo(2);
        assertThat(store.findVersions(USER, APP)).hasSize(3);
    }
}

package com.jobpilot.resume.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * parse_status 取值测试（E.3-A1 U-2 正式裁决）。
 *
 * <p>裁决：字段类型 VARCHAR；<b>只允许</b> {@code pending} / {@code succeeded} / {@code failed}。
 * 本测试锁定三层一致性中"Java 层"的取值集合，并保证未知值被严格拒绝
 * （数据库层由 V4 的 CHECK 约束兜底，见迁移报告）。
 */
class ResumeParseStatusTest {

    @Test
    @DisplayName("U-2：取值恰好三个，取值字符串与数据库 CHECK 完全一致")
    void exactlyThreeApprovedValues() {
        assertThat(Arrays.stream(ResumeParseStatus.values())
                .map(ResumeParseStatus::dbValue))
                .containsExactly("pending", "succeeded", "failed");
        assertThat(ResumeParseStatus.values()).hasSize(3);
    }

    @Test
    @DisplayName("U-2：三个合法值均可由库值严格映射回来")
    void fromDbValue_acceptsApprovedValues() {
        assertThat(ResumeParseStatus.fromDbValue("pending")).isEqualTo(ResumeParseStatus.PENDING);
        assertThat(ResumeParseStatus.fromDbValue("succeeded")).isEqualTo(ResumeParseStatus.SUCCEEDED);
        assertThat(ResumeParseStatus.fromDbValue("failed")).isEqualTo(ResumeParseStatus.FAILED);
    }

    @Test
    @DisplayName("U-2：非法值拒绝（大小写/空白/历史候选值 parsing/未批准值）")
    void fromDbValue_rejectsUnknownValues() {
        for (String invalid : new String[] {"parsing", "SUCCEEDED", " pending", "done", "", null}) {
            assertThatThrownBy(() -> ResumeParseStatus.fromDbValue(invalid))
                    .as(String.valueOf(invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}

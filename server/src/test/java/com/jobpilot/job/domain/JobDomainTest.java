package com.jobpilot.job.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 职位领域测试（E.3-B §八"领域测试"）。
 *
 * <p>覆盖：必填/可空语义（与 DDL 一致）、长度上限、状态枚举严格映射、
 * 去重键归一与稳定性、JD 摘要。
 */
class JobDomainTest {

    private static final Instant NOW = Instant.parse("2026-11-27T00:00:00Z");

    private static Job job(String title, String company, String location) {
        return new Job(1L, 7L, "manual", null, null, "k".repeat(64), title, company,
                JobDeduplication.normalizeCompany(company), location, null, "JD 文本", null,
                JobLifecycleStatus.ACTIVE, NOW, NOW, null, NOW, NOW, null);
    }

    @Test
    @DisplayName("必填：title/company 空白 → 拒绝；可空：location/salary/sourceUrl 可为 null")
    void requiredAndOptional() {
        assertThatThrownBy(() -> job("  ", "公司", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("title");
        assertThatThrownBy(() -> job("职位", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("company");

        Job created = job("后端工程师", "某公司", null);
        assertThat(created.location()).isNull();
        assertThat(created.salaryText()).isNull();
        assertThat(created.sourceUrl()).isNull();
        assertThat(created.jdText()).isEqualTo("JD 文本");
    }

    @Test
    @DisplayName("长度：title 超 255 拒绝；jd_text 超 200000 拒绝（应用层上限）")
    void lengthLimits() {
        assertThatThrownBy(() -> job("标".repeat(256), "公司", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("255");
        assertThatThrownBy(() -> new Job(1L, 7L, "manual", null, null, "k".repeat(64),
                "职位", "公司", null, null, null, "x".repeat(200_001), null,
                JobLifecycleStatus.ACTIVE, NOW, NOW, null, NOW, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("200000");
    }

    @Test
    @DisplayName("状态：仅 active/closed/unknown；未知值严格拒绝（与 DDL ENUM 一致）")
    void lifecycleStatus() {
        assertThat(JobLifecycleStatus.fromDbValue("active")).isEqualTo(JobLifecycleStatus.ACTIVE);
        assertThat(JobLifecycleStatus.fromDbValue("closed")).isEqualTo(JobLifecycleStatus.CLOSED);
        assertThat(JobLifecycleStatus.fromDbValue("unknown")).isEqualTo(JobLifecycleStatus.UNKNOWN);
        for (String invalid : new String[] {"archived", "ACTIVE", "", null}) {
            assertThatThrownBy(() -> JobLifecycleStatus.fromDbValue(invalid))
                    .as(String.valueOf(invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("去重键：首尾空白与大小写归一后稳定；地点/JD 不同则不同；公司/职位不同则不同")
    void dedupeKey() {
        String base = JobDeduplication.dedupeKey("某公司", "后端工程师", "重庆", "JD 内容");
        // 首尾空白 + 大小写（ASCII）归一后应一致；内部空白折叠为单空格，但不删除
        String variant = JobDeduplication.dedupeKey("  某公司  ", " Backend Engineer ", " 重庆 ", "JD 内容");
        String baseAscii = JobDeduplication.dedupeKey("某公司", "Backend Engineer", "重庆", "JD 内容");
        assertThat(base).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(variant).isEqualTo(baseAscii);

        assertThat(JobDeduplication.dedupeKey("某公司", "后端工程师", "成都", "JD 内容")).isNotEqualTo(base);
        assertThat(JobDeduplication.dedupeKey("另一公司", "后端工程师", "重庆", "JD 内容")).isNotEqualTo(base);
        assertThat(JobDeduplication.dedupeKey("某公司", "前端工程师", "重庆", "JD 内容")).isNotEqualTo(base);
        // 同名同公司同地点、但 JD 不同 → 不同去重键（允许保存新的招聘批次/描述）
        assertThat(JobDeduplication.dedupeKey("某公司", "后端工程师", "重庆", "JD 内容·改")).isNotEqualTo(base);
    }

    @Test
    @DisplayName("JD 摘要：非空得 64 位十六进制；空白/null 返回 null")
    void jdHash() {
        assertThat(JobDeduplication.jdTextHash("JD 内容")).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(JobDeduplication.jdTextHash("   ")).isNull();
        assertThat(JobDeduplication.jdTextHash(null)).isNull();
    }

    @Test
    @DisplayName("来源类型：三值固定；本阶段只写 user_edit（绝不 platform/ai_inferred）")
    void provenanceSourceTypes() {
        assertThat(java.util.Arrays.stream(ProvenanceSourceType.values())
                .map(ProvenanceSourceType::dbValue))
                .containsExactly("platform", "user_edit", "ai_inferred");
        assertThat(ProvenanceSourceType.fromDbValue("user_edit"))
                .isEqualTo(ProvenanceSourceType.USER_EDIT);
        assertThatThrownBy(() -> ProvenanceSourceType.fromDbValue("platform_verified"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("可编辑字段白名单：系统字段（id/user_id/dedupe_key/jd_text_hash）不可编辑")
    void editableFields() {
        assertThat(Job.isEditableField("title")).isTrue();
        assertThat(Job.isEditableField("company")).isTrue();
        assertThat(Job.isEditableField("jd_text")).isTrue();
        assertThat(Job.isEditableField("lifecycle_status")).isTrue();
        assertThat(Job.isEditableField("id")).isFalse();
        assertThat(Job.isEditableField("user_id")).isFalse();
        assertThat(Job.isEditableField("dedupe_key")).isFalse();
        assertThat(Job.isEditableField("jd_text_hash")).isFalse();
    }
}

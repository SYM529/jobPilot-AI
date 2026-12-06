package com.jobpilot.job.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 职位（E.3-B，严格对应 {@code phase-d-database-design.md} §2.9 / {@code ddl-spec} §3.9）。
 *
 * <p>字段与 DDL 一一对应（NOT NULL 语义一致）：
 * {@code id, user_id, source_platform, source_job_id, canonical_url, dedupe_key, title,
 * company, company_normalized, location, salary_text, jd_text, jd_text_hash,
 * lifecycle_status, first_seen, last_seen, source_url, created_at, updated_at, deleted_at}。
 *
 * <p><b>不在领域对象中暴露</b>：{@code raw_payload(JSON)} —— 它保存平台原始报文，
 * 手动导入没有原始报文（写 NULL），本期无消费方；不放进领域对象避免把
 * "原始报文"与"业务字段"混在一起。
 *
 * <p><b>必填</b>（DDL NOT NULL）：title、company、source_platform、dedupe_key、
 * lifecycle_status、first_seen、last_seen、created_at、updated_at。
 * <b>可空</b>：source_job_id、canonical_url、company_normalized、location、salary_text、
 * jd_text、jd_text_hash、source_url、deleted_at。
 *
 * <p><b>时间</b>：全部 UTC ({@link Instant})；{@code first_seen}/{@code last_seen}
 * 语义为"首次/最近一次从来源观察"，手动添加时均取创建时刻；编辑不改变 last_seen。
 *
 * @param id                主键
 * @param userId            归属用户（隔离键）
 * @param sourcePlatform    来源平台（手动添加默认 {@code manual}；VARCHAR(32)）
 * @param sourceJobId       平台内职位 ID（手动导入通常为 null）
 * @param canonicalUrl      规范化 URL（可空）
 * @param dedupeKey         去重键（NOT NULL；≤255；算法见 {@code JobDeduplication}，Q-12 候选）
 * @param title             职位名称（NOT NULL，≤255）
 * @param company           公司名（NOT NULL，≤255）
 * @param companyNormalized 归一化公司名（用于去重/索引，可空）
 * @param location          工作地点（可空，≤255）
 * @param salaryText        薪资文本（可空，≤255）
 * @param jdText            原始职位描述（可空；本阶段应用层上限 200000 字符）
 * @param jdTextHash        jd_text 的 SHA-256（可空）
 * @param lifecycleStatus   生命周期状态（active/closed/unknown）
 * @param firstSeen         首次观察时间
 * @param lastSeen          最近观察时间
 * @param sourceUrl         来源链接（可空，≤1024）
 * @param createdAt         创建时间
 * @param updatedAt         最后更新时间（数据库自动维护）
 * @param deletedAt         软删除时间（本期不实现删除端点）
 */
public record Job(
        long id,
        long userId,
        String sourcePlatform,
        String sourceJobId,
        String canonicalUrl,
        String dedupeKey,
        String title,
        String company,
        String companyNormalized,
        String location,
        String salaryText,
        String jdText,
        String jdTextHash,
        JobLifecycleStatus lifecycleStatus,
        Instant firstSeen,
        Instant lastSeen,
        String sourceUrl,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt) {

    /** 字段长度上限（与 DDL-spec §3.9 候选长度一致）。 */
    public static final int TITLE_MAX = 255;

    public static final int COMPANY_MAX = 255;

    public static final int LOCATION_MAX = 255;

    public static final int SALARY_TEXT_MAX = 255;

    public static final int SOURCE_PLATFORM_MAX = 32;

    public static final int URL_MAX = 1024;

    /** 原始 JD 的应用层上限（MEDIUMTEXT 可存更多；与编辑文本同口径 200000 字符，见报告）。 */
    public static final int JD_TEXT_MAX = 200_000;

    public Job {
        if (id <= 0) {
            throw new IllegalArgumentException("job id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        title = requireText(title, TITLE_MAX, "title");
        company = requireText(company, COMPANY_MAX, "company");
        sourcePlatform = requireText(sourcePlatform, SOURCE_PLATFORM_MAX, "source_platform");
        dedupeKey = requireKey(dedupeKey);
        location = optionalText(location, LOCATION_MAX, "location");
        salaryText = optionalText(salaryText, SALARY_TEXT_MAX, "salary_text");
        companyNormalized = optionalText(companyNormalized, COMPANY_MAX, "company_normalized");
        sourceJobId = optionalText(sourceJobId, 128, "source_job_id");
        canonicalUrl = optionalText(canonicalUrl, URL_MAX, "canonical_url");
        sourceUrl = optionalText(sourceUrl, URL_MAX, "source_url");
        jdText = optionalText(jdText, JD_TEXT_MAX, "jd_text");
        jdTextHash = requireOptionalHash(jdTextHash);
        Objects.requireNonNull(lifecycleStatus, "lifecycleStatus 不能为 null");
        Objects.requireNonNull(firstSeen, "first_seen 不能为 null");
        Objects.requireNonNull(lastSeen, "last_seen 不能为 null");
        Objects.requireNonNull(createdAt, "created_at 不能为 null");
        Objects.requireNonNull(updatedAt, "updated_at 不能为 null");
    }

    /** 字段是否可被用户编辑（PUT 整体更新 / 状态更新）。 */
    public static boolean isEditableField(String fieldName) {
        return switch (fieldName) {
            case "title", "company", "location", "salary_text", "jd_text",
                 "source_platform", "source_url", "lifecycle_status" -> true;
            default -> false;
        };
    }

    private static String requireText(String value, int max, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " 不能为 null");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(field + " 长度不得超过 " + max);
        }
        return trimmed;
    }

    private static String optionalText(String value, int max, String field) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(field + " 长度不得超过 " + max);
        }
        return trimmed;
    }

    private static String requireKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("dedupe_key 不能为空白");
        }
        if (value.length() > 255) {
            throw new IllegalArgumentException("dedupe_key 长度不得超过 255");
        }
        return value;
    }

    private static String requireOptionalHash(String value) {
        if (value == null) {
            return null;
        }
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("jd_text_hash 必须是 64 位小写十六进制");
        }
        return value;
    }
}

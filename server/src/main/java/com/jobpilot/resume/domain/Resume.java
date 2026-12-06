package com.jobpilot.resume.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 简历原件（E.3-A，依据 {@code phase-d-database-design.md} §2.4 / {@code ddl-spec} §3.4）。
 *
 * <p>字段与冻结设计一一对应：{@code id, user_id, title, original_file_key, file_type,
 * file_sha256, parse_status, current_version_id, created_at, deleted_at}。
 * <b>无</b> updated_at（Q-02 全局待决，D-2 的 V3 同样未建）。
 *
 * <p><b>隔离键</b>：{@code userId} 是所有查询/更新的必需条件（见仓储接口）。
 *
 * <p><b>original_file_key</b>：服务端生成的存储键（形如 {@code users/{userId}/{uuid}.{ext}}），
 * <b>永不</b>包含用户原始文件名——原始文件名只可能出现在 {@code title}（展示用）里，
 * 且经过安全清洗（见 {@code ResumeTitleSanitizer}）。
 *
 * @param id               主键
 * @param userId           归属用户（隔离键）
 * @param title            展示标题（候选长度 200，来自 DDL-spec §3.4）
 * @param originalFileKey  存储键（对象存储/本地根目录之下的相对路径）
 * @param fileType         文件类型
 * @param fileSha256       原始字节的 SHA-256（同用户同文件去重约束的组成列）
 * @param parseStatus      解析状态（取值见 {@link ResumeParseStatus}，Q-09 待决）
 * @param currentVersionId 当前版本 id；解析失败/尚无版本时为 {@code null}
 * @param createdAt        创建时间（UTC，数据库时钟）
 * @param deletedAt        软删除时间（本期不实现删除接口，保留字段语义）
 */
public record Resume(
        long id,
        long userId,
        String title,
        String originalFileKey,
        ResumeFileType fileType,
        String fileSha256,
        ResumeParseStatus parseStatus,
        Long currentVersionId,
        Instant createdAt,
        Instant deletedAt) {

    public static final int TITLE_MAX_LENGTH = 200;

    public Resume {
        if (id <= 0) {
            throw new IllegalArgumentException("resume id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        title = requireTitle(title);
        originalFileKey = requireKey(originalFileKey);
        Objects.requireNonNull(fileType, "fileType 不能为 null");
        fileSha256 = requireSha256(fileSha256);
        Objects.requireNonNull(parseStatus, "parseStatus 不能为 null");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    /** 是否已有可读版本（解析成功且 current_version_id 已写）。 */
    public boolean hasReadableVersion() {
        return currentVersionId != null;
    }

    /** 新建时的内容校验（供仓储回读后的构造与测试复用）。 */
    static String requireTitle(String value) {
        if (value == null) {
            throw new IllegalArgumentException("title 不能为 null");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("title 不能为空白");
        }
        if (trimmed.length() > TITLE_MAX_LENGTH) {
            throw new IllegalArgumentException("title 长度不得超过 " + TITLE_MAX_LENGTH);
        }
        return trimmed;
    }

    private static String requireKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("original_file_key 不能为空白");
        }
        // 存储键是服务端生成的相对路径；绝对路径/回退路径一律拒绝（路径穿越的最后一道闸）
        if (value.startsWith("/") || value.startsWith("\\") || value.contains("..")) {
            throw new IllegalArgumentException("original_file_key 必须是安全的相对路径");
        }
        return value;
    }

    private static String requireSha256(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("file_sha256 必须是 64 位小写十六进制");
        }
        return value;
    }
}

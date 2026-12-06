package com.jobpilot.resume.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 简历版本（E.3-A，依据 {@code phase-d-database-design.md} §2.5 / {@code ddl-spec} §3.5）。
 *
 * <p>字段与冻结设计一一对应：{@code id, user_id, resume_id, version_no, content_json,
 * source, content_hash, created_at}。版本<b>不可变</b>（软删除：否，L230）——
 * 修改内容 = 追加新版本，永不覆盖历史版本。
 *
 * <p><b>content_json（JSON 列）→ content（纯文本）</b>：第一期只做文本，
 * 仓储层以 {@code {"text": "..."}} 形式序列化；领域对象只持有文本，
 * 不把 JSON 结构泄漏给服务与前端。未来引入结构化简历（education/experience 数组）时，
 * 在 JSON 内扩展字段即可，不改列定义。
 *
 * @param id          主键
 * @param userId      归属用户（隔离键，与 resume 一致）
 * @param resumeId    所属简历
 * @param versionNo   版本号（同一简历内从 1 递增；UNIQUE(resume_id, version_no)）
 * @param content     解析/编辑后的纯文本
 * @param source      来源（parse / user_edit / ai_tailored）
 * @param contentHash content 的 SHA-256（不可变内容的完整性指纹）
 * @param createdAt   创建时间（UTC，数据库时钟）
 */
public record ResumeVersion(
        long id,
        long userId,
        long resumeId,
        int versionNo,
        String content,
        ResumeSource source,
        String contentHash,
        Instant createdAt) {

    public ResumeVersion {
        if (id <= 0) {
            throw new IllegalArgumentException("version id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        if (resumeId <= 0) {
            throw new IllegalArgumentException("resumeId 必须为正整数");
        }
        if (versionNo <= 0) {
            throw new IllegalArgumentException("version_no 必须从 1 开始");
        }
        Objects.requireNonNull(content, "content 不能为 null");
        Objects.requireNonNull(source, "source 不能为 null");
        if (contentHash == null || !contentHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("content_hash 必须是 64 位小写十六进制");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }
}

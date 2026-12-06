package com.jobpilot.resume.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;

/**
 * 简历记录仓储（E.3-A，对应 {@code resumes} 表 / ddl-spec §3.4）。
 *
 * <p><b>隔离约束（强制）</b>：每个方法都必须带 {@code userId}；
 * 不存在"按 id 全局查询"的方法——跨用户读取在接口层面不可达。
 * 找不到（不存在 / 属于他人 / 已删除）一律返回 {@link Optional#empty()}，
 * 上层统一映射为 404 40403，<b>不泄露"存在但不属于你"</b>。
 */
public interface ResumeRepository {

    /** 新建记录（{@code created_at} 由数据库时钟写入；返回带主键的实例）。 */
    Resume insert(NewResume newResume);

    /** 按 id + userId 查询（软删除的记录不返回）。 */
    Optional<Resume> findByIdAndUserId(long id, long userId);

    /** 某用户的全部简历（按创建时间倒序，软删除不返回）。 */
    List<Resume> findByUserId(long userId);

    /** 更新解析状态（不动其他列）。 */
    void updateParseStatus(long userId, long resumeId, ResumeParseStatus status);

    /** 更新当前版本指针。 */
    void updateCurrentVersion(long userId, long resumeId, long versionId);

    /** 同用户同 SHA-256 是否已存在（去重约束的应用层前置检查；数据库唯一键仍是最终保障）。 */
    Optional<Resume> findByUserIdAndSha256(long userId, String fileSha256);

    /**
     * 新建记录的内容（不含 id/created_at：由数据库生成）。
     *
     * @param userId          归属用户
     * @param title           展示标题（已清洗）
     * @param originalFileKey 存储键（服务端生成）
     * @param fileType        文件类型
     * @param fileSha256      原始字节 SHA-256
     * @param parseStatus     初始解析状态
     */
    record NewResume(
            long userId,
            String title,
            String originalFileKey,
            ResumeFileType fileType,
            String fileSha256,
            ResumeParseStatus parseStatus) {
    }
}

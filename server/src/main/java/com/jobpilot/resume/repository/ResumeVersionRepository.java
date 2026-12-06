package com.jobpilot.resume.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;

/**
 * 简历版本仓储（E.3-A，对应 {@code resume_versions} 表 / ddl-spec §3.5）。
 *
 * <p><b>版本不可变</b>：没有 update/delete 方法——修改内容只能追加新版本
 * （{@link #create}），历史版本永久保留（"版本不可删"，DB L230）。
 *
 * <p><b>隔离约束</b>：所有方法带 {@code userId}；另由
 * {@code FOREIGN KEY (user_id, resume_id) → resumes(user_id, id)} 在数据库层兜底
 * （"A 用户版本挂 B 用户简历"不可能发生）。
 */
public interface ResumeVersionRepository {

    /**
     * 追加版本。
     *
     * <p>版本号由 {@link #nextVersionNo} 计算；并发写入同一简历时
     * {@code UNIQUE(resume_id, version_no)} 是最终保障（冲突由服务层翻译为 409 并重试一次）。
     *
     * @param content 纯文本（以 {@code {"text": "..."}} 写入 content_json）
     * @return 带主键与数据库时间的实例
     */
    ResumeVersion create(
            long userId, long resumeId, int versionNo, String content, ResumeSource source);

    /** 按 (id, resumeId, userId) 三元组查询——防止用他人版本 id 越权读取。 */
    Optional<ResumeVersion> findByIdAndResumeAndUser(long id, long resumeId, long userId);

    /**
     * 按主键 + 用户查询（E.5-E：证据定位入口）。
     *
     * <p>证据行只保存 {@code resume_version_id}，没有 resume_id——
     * 从匹配报告/事实详情定位原文时，先按 (id, userId) 查版本，
     * 再由版本携带的 resumeId 找简历。隔离：不属于该用户一律 empty。
     */
    Optional<ResumeVersion> findByIdAndUser(long id, long userId);

    /** 某简历的全部版本（按 version_no 升序）。 */
    List<ResumeVersion> findByResume(long userId, long resumeId);

    /** 下一个版本号（当前最大 + 1；无版本时为 1）。 */
    int nextVersionNo(long userId, long resumeId);
}

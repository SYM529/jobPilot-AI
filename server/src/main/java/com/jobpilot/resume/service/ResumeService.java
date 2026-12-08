package com.jobpilot.resume.service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.resume.storage.ResumeStorage;
import com.jobpilot.resume.storage.ResumeStorageException;

/**
 * 简历业务服务（E.3-A）。
 *
 * <p><b>上传编排顺序</b>（每一步失败都不留下虚假状态）：
 * <ol>
 *   <li>校验（扩展名/内容/大小/标题/SHA-256）——非法文件零痕迹；</li>
 *   <li>去重前置检查（同用户同 SHA）→ 409 40903；</li>
 *   <li>写原件（{@link ResumeStorage}）——失败即终止，不建记录；</li>
 *   <li>建简历记录（pending）——<b>失败则删除刚写的文件</b>（不产生孤立文件）；</li>
 *   <li>调解析（AI 服务，架构规定的归属）：
 *       成功 → 建 {@code source=parse} 版本 + 置 succeeded + 更新当前版本指针；
 *       失败 → 置 failed，<b>不建版本</b>（绝不把空文本当成功）；</li>
 *   <li>回读并返回持久化状态。</li>
 * </ol>
 *
 * <p><b>隔离</b>：userId 只由调用方（Controller → CurrentUserProvider）传入；
 * 所有查询/更新都带 userId；查不到统一 404（不区分"不存在"与"不属于你"）。
 */
public class ResumeService {

    private static final Logger log = LoggerFactory.getLogger(ResumeService.class);

    private final ResumeRepository resumes;

    private final ResumeVersionRepository versions;

    private final ResumeStorage storage;

    private final ResumeTextExtractor extractor;

    private final ResumeUploadValidator validator;

    private final ResumeProperties properties;

    public ResumeService(
            ResumeRepository resumes,
            ResumeVersionRepository versions,
            ResumeStorage storage,
            ResumeTextExtractor extractor,
            ResumeUploadValidator validator,
            ResumeProperties properties) {
        this.resumes = Objects.requireNonNull(resumes);
        this.versions = Objects.requireNonNull(versions);
        this.storage = Objects.requireNonNull(storage);
        this.extractor = Objects.requireNonNull(extractor);
        this.validator = Objects.requireNonNull(validator);
        this.properties = Objects.requireNonNull(properties);
    }

    /**
     * 上传简历：校验 → 存原件 → 建记录 → 解析。
     *
     * @return 上传结果（resume 必有；解析失败时 version 为 null）
     */
    public UploadOutcome upload(long userId, String originalFilename, String requestedTitle, byte[] content) {
        ResumeUploadValidator.ValidatedUpload validated =
                validator.validate(originalFilename, requestedTitle, content);

        // 去重前置检查（唯一键 uk_resumes_user_sha 是并发下的最终保障）
        if (resumes.findByUserIdAndSha256(userId, validated.sha256()).isPresent()) {
            throw new BusinessException(ApiErrorCode.RESUME_ALREADY_EXISTS, null);
        }

        String key;
        try {
            key = storage.store(userId, validated.type(), content);
        } catch (ResumeStorageException ex) {
            // 存储层不可用：服务端依赖问题，明确 503，不建任何记录
            log.error("resume storage unavailable", ex);
            throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, ex);
        }

        Resume resume;
        try {
            resume = resumes.insert(new ResumeRepository.NewResume(
                    userId, validated.title(), key, validated.type(),
                    validated.sha256(), ResumeParseStatus.PENDING));
        } catch (DuplicateKeyException ex) {
            // 并发下的同文件重复上传：清理刚写入的原件，语义与前置检查一致
            storage.delete(key);
            throw new BusinessException(ApiErrorCode.RESUME_ALREADY_EXISTS, null, ex);
        } catch (RuntimeException ex) {
            // 任何数据库失败都必须清理孤立文件（提示词 §A2.7）
            storage.delete(key);
            throw ex;
        }

        return parseNow(userId, resume, content, validated.type());
    }

    /** 解析并落状态：成功建版本，失败只改状态。 */
    private UploadOutcome parseNow(long userId, Resume resume, byte[] content,
            com.jobpilot.resume.domain.ResumeFileType type) {
        ExtractionResult result = extractor.extract(userId, content, type);
        if (!result.succeeded()) {
            // 只记录原因码，不记录解析文本/文件内容
            log.info("resume parse failed resumeId={} reason={}", resume.id(), result.failureReason());
            resumes.updateParseStatus(userId, resume.id(), ResumeParseStatus.FAILED);
            return new UploadOutcome(requireResume(userId, resume.id()), null);
        }
        try {
            ResumeVersion version = versions.create(
                    userId, resume.id(), 1, result.text(), ResumeSource.PARSE);
            resumes.updateParseStatus(userId, resume.id(), ResumeParseStatus.SUCCEEDED);
            resumes.updateCurrentVersion(userId, resume.id(), version.id());
            return new UploadOutcome(requireResume(userId, resume.id()), version);
        } catch (RuntimeException ex) {
            // 版本写入失败：尽力把状态置为 failed（避免"永远 pending"），原异常继续上抛
            log.error("resume version persist failed resumeId={}", resume.id(), ex);
            try {
                resumes.updateParseStatus(userId, resume.id(), ResumeParseStatus.FAILED);
            } catch (RuntimeException ignored) {
                // 状态也写不了：上抛原异常，绝不返回成功
            }
            throw ex;
        }
    }

    /** 简历列表（当前用户，创建时间倒序）。 */
    public List<Resume> list(long userId) {
        return resumes.findByUserId(userId);
    }

    /** 简历详情（不存在/不属于当前用户 → 404 40403）。 */
    public Resume requireResume(long userId, long resumeId) {
        return resumes.findByIdAndUserId(resumeId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.RESUME_NOT_FOUND, null));
    }

    /** 当前版本（可能不存在：解析失败/尚无版本）。调用方须先校验 resume 归属。 */
    public Optional<ResumeVersion> currentVersion(Resume resume) {
        if (resume.currentVersionId() == null) {
            return Optional.empty();
        }
        return versions.findByIdAndResumeAndUser(
                resume.currentVersionId(), resume.id(), resume.userId());
    }

    /** 版本列表（先校验简历归属，再按 version_no 升序返回）。 */
    public List<ResumeVersion> listVersions(long userId, long resumeId) {
        requireResume(userId, resumeId);
        return versions.findByResume(userId, resumeId);
    }

    /** 版本详情（三元组校验：版本 id + 简历 id + userId）。 */
    public ResumeVersion requireVersion(long userId, long resumeId, long versionId) {
        requireResume(userId, resumeId);
        return versions.findByIdAndResumeAndUser(versionId, resumeId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.RESUME_VERSION_NOT_FOUND, null));
    }

    /**
     * 人工修改：<b>追加</b>新版本（{@code source=user_edit}），不覆盖任何历史版本。
     *
     * <p>traceability：新版本与旧版本同属一份简历，version_no 递增；
     * 旧版本永久保留（版本不可删），界面按版本列表可追溯到 {@code source=parse} 的原始版本。
     *
     * @param baseVersionId 用户正在编辑的版本（必须存在且属于该用户/该简历）
     */
    public ResumeVersion createEditedVersion(long userId, long resumeId, long versionId, String newText) {
        requireVersion(userId, resumeId, versionId);
        String text = normalizeEditedText(newText);

        int nextNo = versions.nextVersionNo(userId, resumeId);
        ResumeVersion created;
        try {
            created = versions.create(userId, resumeId, nextNo, text, ResumeSource.USER_EDIT);
        } catch (DuplicateKeyException ex) {
            // 并发编辑：版本号撞唯一键 → 重新取号重试一次；仍失败则如实 409（不伪造成功）
            int retryNo = versions.nextVersionNo(userId, resumeId);
            created = versions.create(userId, resumeId, retryNo, text, ResumeSource.USER_EDIT);
        }
        resumes.updateCurrentVersion(userId, resumeId, created.id());
        return created;
    }

    private String normalizeEditedText(String newText) {
        if (newText == null || newText.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "编辑内容不能为空");
        }
        String text = newText.trim();
        if (text.length() > properties.getMaxEditedTextChars()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "编辑内容不得超过 " + properties.getMaxEditedTextChars() + " 字符");
        }
        return text;
    }

    /** 上传结果（resume 必有；version 仅在解析成功时存在）。 */
    public record UploadOutcome(Resume resume, ResumeVersion version) {
    }
}

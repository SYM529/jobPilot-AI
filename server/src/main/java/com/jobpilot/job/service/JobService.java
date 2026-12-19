package com.jobpilot.job.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobDeduplication;
import com.jobpilot.job.domain.JobFieldProvenance;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.domain.ProvenanceSourceType;
import com.jobpilot.job.repository.JobProvenanceRepository;
import com.jobpilot.job.repository.JobRepository;

/**
 * 职位业务服务（E.3-B）。
 *
 * <p><b>写入编排</b>：
 * <ol>
 *   <li>校验（必填/长度）→ 归一（company_normalized / dedupe_key / jd_text_hash）；</li>
 *   <li>去重前置检查（同用户同 dedupe_key → 409 40904；唯一键是并发兜底）；</li>
 *   <li>写 jobs 行；</li>
 *   <li>写 provenance：<b>每个用户提供的字段</b>一行 {@code source_type=user_edit}，
 *       {@code version_no} 从 1 开始，{@code is_current=1}；</li>
 *   <li>返回数据库回读的真实状态（不返回内存构造值）。</li>
 * </ol>
 *
 * <p><b>编辑</b>：只有值发生变化的字段才追加 provenance 版本（先置旧 current=0，
 * 再插新 current=1，同一事务）。<b>绝不</b>把用户输入标成 platform/ai_inferred。
 *
 * <p><b>隔离</b>：userId 由 Controller 从 {@code CurrentUserProvider} 传入；
 * 所有查询/更新带 userId；找不到统一 404 40405，不泄露存在性。
 */
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);

    /** 排序白名单：接口参数 → 数据库列（避免把用户串直接拼进 ORDER BY）。 */
    private static final java.util.Map<String, String> SORT_COLUMNS = java.util.Map.of(
            "createdAt", "created_at",
            "updatedAt", "updated_at",
            "title", "title");

    private final JobRepository jobs;

    private final JobProvenanceRepository provenance;

    public JobService(JobRepository jobs, JobProvenanceRepository provenance) {
        this.jobs = Objects.requireNonNull(jobs);
        this.provenance = Objects.requireNonNull(provenance);
    }

    /** 新建职位（含 provenance 初始版本）。 */
    @Transactional(rollbackFor = Exception.class)
    public JobDetail create(long userId, CreateJobCommand command) {
        ValidatedJob validated = validate(command.title(), command.company(), command.location(),
                command.salaryText(), command.jdText(), command.sourcePlatform(), command.sourceUrl());

        jobs.findByUserIdAndDedupeKey(userId, validated.dedupeKey()).ifPresent(existing -> {
            throw new BusinessException(ApiErrorCode.JOB_ALREADY_EXISTS, null);
        });

        Job created;
        try {
            created = jobs.insert(new JobRepository.NewJob(
                    userId, validated.sourcePlatform(), null, validated.dedupeKey(),
                    validated.title(), validated.company(), validated.companyNormalized(),
                    validated.location(), validated.salaryText(), validated.jdText(),
                    validated.jdTextHash(), JobLifecycleStatus.ACTIVE, validated.sourceUrl()));
        } catch (DuplicateKeyException ex) {
            // 并发下的同 dedupe_key 冲突：语义与前置检查一致
            throw new BusinessException(ApiErrorCode.JOB_ALREADY_EXISTS, null, ex);
        }

        String sourceRef = sourceRef(validated.sourcePlatform(), validated.sourceUrl());
        recordField(userId, created.id(), "title", validated.title(), sourceRef);
        recordField(userId, created.id(), "company", validated.company(), sourceRef);
        if (validated.location() != null) {
            recordField(userId, created.id(), "location", validated.location(), sourceRef);
        }
        if (validated.salaryText() != null) {
            recordField(userId, created.id(), "salary_text", validated.salaryText(), sourceRef);
        }
        recordField(userId, created.id(), "jd_text", validated.jdText(), sourceRef);
        recordField(userId, created.id(), "lifecycle_status", JobLifecycleStatus.ACTIVE.dbValue(), sourceRef);

        return detail(userId, created.id());
    }

    /** 分页列表（只返回当前用户；软删除不可见）。 */
    public JobPage list(long userId, String statusFilter, int page, int pageSize, String sort) {
        return list(userId, statusFilter, page, pageSize, sort, null);
    }

    /**
     * 分页列表 + 关键词检索（E.11 / E11-2）。
     *
     * <p><b>关键词</b>：在 {@code title} 与 {@code company} 上做包含匹配，由数据库执行
     * （实现层转义 LIKE 通配符）。空白关键词视为"不过滤"；超过
     * {@value #MAX_KEYWORD_LENGTH} 字符直接 400，避免超长串打到数据库。
     *
     * <p><b>不走"前端全量过滤"</b>：{@code total} 是过滤后的真实总数，前端据此分页。
     */
    public JobPage list(long userId, String statusFilter, int page, int pageSize, String sort,
            String keyword) {
        if (page < 1) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "page 必须 ≥ 1");
        }
        int size = Math.min(Math.max(pageSize, 1), 100); // 约定：>100 按 100 处理

        JobLifecycleStatus status = null;
        if (statusFilter != null && !statusFilter.isBlank()) {
            status = parseStatus(statusFilter);
        }
        SortSpec spec = parseSort(sort);

        JobRepository.Page result = jobs.findByUserId(userId,
                new JobRepository.Query(status, page, size, spec.column(), spec.ascending(),
                        normalizeKeyword(keyword)));
        int totalPages = result.total() == 0 ? 0 : (int) ((result.total() + size - 1) / size);
        return new JobPage(result.items(), page, size, result.total(), totalPages);
    }

    /** 关键词上限（防止超长串进入 LIKE；正常职位名/公司名远小于此）。 */
    static final int MAX_KEYWORD_LENGTH = 100;

    /** 空白 → null；超长 → 400；否则去首尾空白原样返回（大小写匹配由库/实现决定）。 */
    private static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return null;
        }
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_KEYWORD_LENGTH) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "关键词长度不得超过 " + MAX_KEYWORD_LENGTH + " 字符");
        }
        return trimmed;
    }

    /** 详情（含当前字段来源）。 */
    public JobDetail detail(long userId, long jobId) {
        Job job = requireJob(userId, jobId);
        return new JobDetail(job, provenance.findCurrentByJob(userId, jobId));
    }

    /** 整体更新（PUT）：只更新发生变化的字段的 provenance。 */
    @Transactional(rollbackFor = Exception.class)
    public JobDetail update(long userId, long jobId, UpdateJobCommand command) {
        Job existing = requireJob(userId, jobId);

        ValidatedJob validated = validate(command.title(), command.company(), command.location(),
                command.salaryText(), command.jdText(), command.sourcePlatform(), command.sourceUrl());
        JobLifecycleStatus newStatus = command.lifecycleStatus() == null
                ? existing.lifecycleStatus()
                : command.lifecycleStatus();

        if (!validated.dedupeKey().equals(existing.dedupeKey())) {
            jobs.findByUserIdAndDedupeKey(userId, validated.dedupeKey()).ifPresent(other -> {
                throw new BusinessException(ApiErrorCode.JOB_ALREADY_EXISTS, null);
            });
        }

        String sourceRef = sourceRef(validated.sourcePlatform(), validated.sourceUrl());
        try {
            jobs.updateContent(userId, jobId, new JobRepository.ContentUpdate(
                    validated.title(), validated.company(), validated.companyNormalized(),
                    validated.dedupeKey(), validated.location(), validated.salaryText(),
                    validated.jdText(), validated.jdTextHash(), validated.sourcePlatform(),
                    validated.sourceUrl()));
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ApiErrorCode.JOB_ALREADY_EXISTS, null, ex);
        }
        if (newStatus != existing.lifecycleStatus()) {
            jobs.updateStatus(userId, jobId, newStatus);
        }

        // provenance：仅值变化的字段追加版本
        updateFieldIfChanged(userId, jobId, "title", existing.title(), validated.title(), sourceRef);
        updateFieldIfChanged(userId, jobId, "company", existing.company(), validated.company(), sourceRef);
        updateFieldIfChanged(userId, jobId, "location", existing.location(), validated.location(), sourceRef);
        updateFieldIfChanged(userId, jobId, "salary_text", existing.salaryText(), validated.salaryText(), sourceRef);
        updateFieldIfChanged(userId, jobId, "jd_text", existing.jdText(), validated.jdText(), sourceRef);
        updateFieldIfChanged(userId, jobId, "source_platform", existing.sourcePlatform(),
                validated.sourcePlatform(), sourceRef);
        updateFieldIfChanged(userId, jobId, "source_url", existing.sourceUrl(), validated.sourceUrl(), sourceRef);
        updateFieldIfChanged(userId, jobId, "lifecycle_status",
                existing.lifecycleStatus().dbValue(), newStatus.dbValue(), sourceRef);

        return detail(userId, jobId);
    }

    /** 独立状态更新（E3-B5 允许的最小状态维护，不做复杂流转）。 */
    @Transactional(rollbackFor = Exception.class)
    public JobDetail updateStatus(long userId, long jobId, JobLifecycleStatus status) {
        Job existing = requireJob(userId, jobId);
        if (existing.lifecycleStatus() != status) {
            jobs.updateStatus(userId, jobId, status);
            String sourceRef = sourceRef(existing.sourcePlatform(), existing.sourceUrl());
            updateFieldIfChanged(userId, jobId, "lifecycle_status",
                    existing.lifecycleStatus().dbValue(), status.dbValue(), sourceRef);
        }
        return detail(userId, jobId);
    }

    // ------------------------------------------------------------------

    /** 校验 + 归一。必填校验失败 → 400 40001；超长由 DTO 前置拦截，这里是纵深防御。 */
    private ValidatedJob validate(String title, String company, String location, String salaryText,
            String jdText, String sourcePlatform, String sourceUrl) {
        String safeTitle = requireText(title, "title", "职位名称不能为空");
        String safeCompany = requireText(company, "company", "公司名称不能为空");
        String safeJd = requireText(jdText, "jd_text", "原始职位描述不能为空");

        String platform = (sourcePlatform == null || sourcePlatform.isBlank())
                ? "manual"
                : sourcePlatform.trim();

        String normalizedCompany = JobDeduplication.normalizeCompany(safeCompany);
        String dedupeKey = JobDeduplication.dedupeKey(safeCompany, safeTitle, location, safeJd);
        try {
            return new ValidatedJob(
                    safeTitle, safeCompany, normalizedCompany, dedupeKey,
                    trimToNull(location), trimToNull(salaryText), safeJd,
                    JobDeduplication.jdTextHash(safeJd), platform, trimToNull(sourceUrl));
        } catch (IllegalArgumentException ex) {
            // 领域长度约束（DTO 已前置，此处为纵深防御）：转为 400 而不是 500
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        }
    }

    private static String requireText(String value, String field, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, message);
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String sourceRef(String sourcePlatform, String sourceUrl) {
        // MVP：provenance.source_ref 存 source_url（有链接时）或 source_platform（DB §2.7c L345）
        return sourceUrl != null && !sourceUrl.isBlank() ? sourceUrl : sourcePlatform;
    }

    private void recordField(long userId, long jobId, String fieldName, String value, String sourceRef) {
        provenance.insert(userId, jobId, fieldName, value, ProvenanceSourceType.USER_EDIT,
                sourceRef, 1, true);
    }

    private void updateFieldIfChanged(long userId, long jobId, String fieldName,
            String oldValue, String newValue, String sourceRef) {
        String before = oldValue == null ? "" : oldValue;
        String after = newValue == null ? "" : newValue;
        if (before.equals(after)) {
            return;
        }
        int nextNo = provenance.nextVersionNo(userId, jobId, fieldName);
        // 同一事务内：先置旧 current=0，再插新 current=1（DB §2.7c L350）
        provenance.deactivateCurrent(userId, jobId, fieldName);
        provenance.insert(userId, jobId, fieldName, after, ProvenanceSourceType.USER_EDIT,
                sourceRef, nextNo, true);
        log.info("job field provenance updated jobId={} field={} version={}", jobId, fieldName, nextNo);
    }

    private Job requireJob(long userId, long jobId) {
        return jobs.findByIdAndUserId(jobId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.JOB_NOT_FOUND, null));
    }

    private static JobLifecycleStatus parseStatus(String value) {
        try {
            return JobLifecycleStatus.fromDbValue(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "status 取值必须是 active / closed / unknown");
        }
    }

    private static SortSpec parseSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return new SortSpec("created_at", false);
        }
        String[] parts = sort.split(",");
        String field = parts[0].trim();
        boolean ascending = parts.length > 1 && "asc".equalsIgnoreCase(parts[1].trim());
        if (parts.length > 2) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "sort 格式应为 field,asc|desc");
        }
        String column = SORT_COLUMNS.get(field);
        if (column == null) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "不支持的排序字段（可用：createdAt / updatedAt / title）");
        }
        return new SortSpec(column, ascending);
    }

    private record SortSpec(String column, boolean ascending) {
    }

    private record ValidatedJob(
            String title,
            String company,
            String companyNormalized,
            String dedupeKey,
            String location,
            String salaryText,
            String jdText,
            String jdTextHash,
            String sourcePlatform,
            String sourceUrl) {
    }

    /** 新建命令。 */
    public record CreateJobCommand(
            String title,
            String company,
            String location,
            String salaryText,
            String jdText,
            String sourcePlatform,
            String sourceUrl) {
    }

    /** 更新命令（PUT 整体替换；lifecycleStatus 为 null 时保持原值）。 */
    public record UpdateJobCommand(
            String title,
            String company,
            String location,
            String salaryText,
            String jdText,
            String sourcePlatform,
            String sourceUrl,
            JobLifecycleStatus lifecycleStatus) {
    }

    /** 详情（职位 + 当前字段来源）。 */
    public record JobDetail(Job job, List<JobFieldProvenance> provenance) {
    }

    /** 分页结果（服务层计算 totalPages，符合 api-convention §6）。 */
    public record JobPage(List<Job> items, int page, int pageSize, long total, int totalPages) {
    }
}

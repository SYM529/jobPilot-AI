package com.jobpilot.match.service;

import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.EvidenceSourceException;
import com.jobpilot.match.fact.ResumeEvidenceBundle;
import com.jobpilot.match.fact.ResumeEvidenceSource;
import com.jobpilot.match.parse.RequirementExtractionResult;
import com.jobpilot.match.parse.RequirementExtractor;
import com.jobpilot.match.repository.JobMatchRepository;

/**
 * 匹配业务服务（E.4-A）。
 *
 * <p><b>编排顺序</b>（任一步失败都不留下记录）：
 * <ol>
 *   <li>职位归属校验（{@code jobId + userId}）→ 404 40405；</li>
 *   <li>JD 非空校验 → 422；</li>
 *   <li>读取简历版本证据（简历/版本归属另有三重校验）→ 404 40403/40404；</li>
 *   <li>调 AI 提取要求（HMAC 签名）→ 失败映射 503/422，<b>不伪造成功</b>；</li>
 *   <li>确定性引擎打分（纯函数，无副作用）；</li>
 *   <li>写 {@code job_matches}，唯一键冲突 → 409 40905；</li>
 *   <li>回读并返回落库结果（返回的是数据库里的形状，不是内存对象）。</li>
 * </ol>
 *
 * <p><b>隔离</b>：userId 只来自调用方（Controller → CurrentUserProvider）；
 * 请求体中的 id 一律视为"资源标识"，必须同时命中 userId 才可见，
 * 因此"用户 A 用自己的 id 猜用户 B 的简历/职位/匹配"只会得到 404。
 */
public class MatchService {

    private static final Logger log = LoggerFactory.getLogger(MatchService.class);

    private static final int MAX_PAGE_SIZE = 100;

    private final JobRepository jobs;

    private final ResumeEvidenceSource evidenceSource;

    private final RequirementExtractor extractor;

    private final JobMatchRepository matches;

    private final MatchingEngine engine;

    private final MatchReportCodec codec;

    private final MatchWeights weights;

    public MatchService(
            JobRepository jobs,
            ResumeEvidenceSource evidenceSource,
            RequirementExtractor extractor,
            JobMatchRepository matches,
            MatchingEngine engine,
            MatchReportCodec codec,
            MatchWeights weights) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.evidenceSource = Objects.requireNonNull(evidenceSource, "evidenceSource");
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        this.matches = Objects.requireNonNull(matches, "matches");
        this.engine = Objects.requireNonNull(engine, "engine");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.weights = Objects.requireNonNull(weights, "weights");
    }

    /** 新建匹配并返回落库后的报告。 */
    public MatchViews.Detail create(long userId, CreateCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");

        Job job = jobs.findByIdAndUserId(command.jobId(), userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.JOB_NOT_FOUND, null));
        String jdText = job.jdText();
        if (jdText == null || jdText.isBlank()) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "该职位没有职位描述，无法进行匹配");
        }

        ResumeEvidenceBundle evidence = loadEvidence(userId, command);
        RequirementExtractionResult extraction =
                extractor.extract(userId, jdText, job.title());
        if (!extraction.succeeded()) {
            throw extractionFailure(extraction.failureReason());
        }
        if (extraction.requirements().isEmpty()) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "该职位描述中未提取到可匹配的要求");
        }

        MatchReport report = engine.evaluate(new MatchingEngine.MatchContext(
                command.resumeId(),
                command.resumeVersionId(),
                evidence.versionNo(),
                job.id(),
                job.updatedAt(),
                job.jdTextHash(),
                evidence,
                extraction.requirements()));

        MatchReportCodec.Parts parts = codec.encode(report);
        JobMatchRepository.NewMatch row = new JobMatchRepository.NewMatch(
                userId,
                job.id(),
                command.resumeId(),
                command.resumeVersionId(),
                report.scoreTotal(),
                report.overallVerdict(),
                parts.dimScores(),
                parts.reasons(),
                parts.gaps(),
                parts.hardGates(),
                report.modelVersion(),
                weights.version());
        try {
            return toDetail(matches.insert(row));
        } catch (DuplicateKeyException ex) {
            // 同一 (职位, 简历版本, 算法版本, 权重版本) 已有结果：不重复计算、不覆盖历史
            throw new BusinessException(ApiErrorCode.MATCH_ALREADY_EXISTS, null, ex);
        }
    }

    /** 查询单条匹配报告。 */
    public MatchViews.Detail detail(long userId, long matchId) {
        JobMatch row = matches.findByIdAndUserId(matchId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.MATCH_NOT_FOUND, null));
        return toDetail(row);
    }

    /** 分页历史。 */
    public MatchViews.Page list(long userId, Long jobId, int page, int pageSize) {
        if (page < 1) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "page 必须从 1 开始");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "pageSize 必须在 1 到 " + MAX_PAGE_SIZE + " 之间");
        }
        JobMatchRepository.Page result =
                matches.findByUserId(userId, new JobMatchRepository.Query(jobId, page, pageSize));
        List<MatchViews.Summary> items = result.items().stream()
                .map(row -> MatchViews.Summary.from(row, codec.scoreOf(row)))
                .toList();
        int totalPages = result.total() == 0
                ? 0
                : (int) Math.ceil((double) result.total() / pageSize);
        return new MatchViews.Page(items, page, pageSize, result.total(), totalPages);
    }

    private ResumeEvidenceBundle loadEvidence(long userId, CreateCommand command) {
        try {
            ResumeEvidenceBundle bundle =
                    evidenceSource.load(userId, command.resumeId(), command.resumeVersionId());
            log.debug("resume evidence loaded: source={} excerpts={}",
                    bundle.evidenceSource(), bundle.excerpts().size());
            return bundle;
        } catch (EvidenceSourceException ex) {
            // 404/422 的业务原因：一条 info 足够，不打堆栈
            log.info("resume evidence unavailable: reason={}", ex.reasonCode());
            throw switch (ex.reasonCode()) {
                case "resume_not_found" -> new BusinessException(ApiErrorCode.RESUME_NOT_FOUND, null);
                case "resume_version_not_found" ->
                        new BusinessException(ApiErrorCode.RESUME_VERSION_NOT_FOUND, null);
                case "resume_version_empty" ->
                        new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                                "该简历版本没有可匹配的文本（解析可能失败或内容为空）");
                // E.10-A：事实层读取失败是依赖故障（503，可重试），
                // 与"确实没有可用事实"（证据不足，业务结论）是两条不同的路径。
                // E.10-A-EXCEPTION-CLASSIFICATION-FIX：依赖故障必须留全堆栈
                // （EvidenceSourceException 的 cause 是底层 DataAccessException），
                // 否则数据库故障无法排查；日志只有原因码与异常链，不含简历正文/事实内容/凭据。
                case "facts_query_failed" -> {
                    log.warn("resume evidence unavailable: reason=facts_query_failed", ex);
                    yield new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, ex);
                }
                default -> new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null);
            };
        }
    }

    /**
     * 提取失败的映射。
     *
     * <p>「未配置/不可用」→ 503（不是 422：不是用户输入的问题，重试或修配置才能解决）；
     * 「JD 本身不可用」→ 422。
     */
    private BusinessException extractionFailure(String reason) {
        String code = reason == null ? "unknown" : reason;
        log.warn("requirement extraction failed: reason={}", code);
        return switch (code) {
            case "invalid_jd", "jd_text_empty" ->
                    new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "职位描述无法用于提取要求，请补充更完整的 JD");
            // E.4-A-FIX：503 的三种成因必须分开说明，否则用户会把"未启用能力"
            // 误判成"密钥配错"，排查方向直接跑偏。消息只描述成因与处置方向，
            // 不含密钥、地址或内部类名。
            case "requirement_extractor_not_configured" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "匹配能力未启用：当前部署未配置职位要求提取（内部 AI 地址或密钥缺失）");
            case "extractor_unauthenticated" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "内部 AI 调用鉴权失败：服务端与 AI 服务的内部密钥不一致");
            case "ai_unavailable" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "无法连接 AI 服务，请稍后重试");
            case "ai_invalid_response", "ai_offset_mismatch" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "AI 服务返回结果异常，未能生成可核验的匹配报告");
            default -> new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null);
        };
    }

    private MatchViews.Detail toDetail(JobMatch row) {
        MatchViews.Report report = codec.decode(row);
        // E.14：名称（职位/简历标题）由 MatchNamingService 在控制器层装配；
        // 这里保持"只给 id"的原样，避免为了展示去改评分/落库链路。
        return new MatchViews.Detail(row.id(), row.jobId(), null, row.resumeVersionId(),
                null, row.createdAt().toString(), report);
    }

    /**
     * 新建命令。
     *
     * <p>{@code resumeId} 用于校验"版本属于该简历"，本身不落库
     * （{@code job_matches} 只存 {@code resume_version_id}）。
     */
    public record CreateCommand(long resumeId, long resumeVersionId, long jobId) {
    }
}

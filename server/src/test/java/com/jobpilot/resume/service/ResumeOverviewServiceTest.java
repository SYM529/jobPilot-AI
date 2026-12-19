package com.jobpilot.resume.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.repository.ResumeStatsRepository;
import com.jobpilot.resume.storage.ResumeStorage;

/**
 * 简历只读视图组装测试（E.12）。
 *
 * <p>重点不是"字段映射对不对"，而是三条容易出错的口径：
 * <ol>
 *   <li><b>批量</b>：一次查询取回全部统计，不做逐条版本查询（断言调用次数与入参集合）；</li>
 *   <li><b>如实</b>：没有版本时 {@code versionCount=0} 且 {@code latestVersionNo=null}，
 *       不把"简历创建时间"冒充成"最近版本时间"；</li>
 *   <li><b>当前版本</b>：以 {@code resumes.current_version_id} 为准，不按版本号推断。</li>
 * </ol>
 */
class ResumeOverviewServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private InMemoryResumeRepository resumes;

    private InMemoryResumeVersionRepository versions;

    private CountingStats stats;

    private ResumeOverviewService service;

    @BeforeEach
    void setUp() {
        resumes = new InMemoryResumeRepository();
        versions = new InMemoryResumeVersionRepository();
        stats = new CountingStats();
        ResumeService resumeService = new ResumeService(
                resumes, versions, new NoopStorage(), new StubExtractor(),
                new ResumeUploadValidator(new ResumeProperties()), new ResumeProperties());
        service = new ResumeOverviewService(resumeService, stats);
    }

    @Test
    @DisplayName("列表：统计一次批量取回（不逐条查询），无版本的简历如实为 0/null")
    void list_usesSingleBatchAndReportsEmptyHonestly() {
        long withVersion = seedResume("有版本的简历", ResumeParseStatus.SUCCEEDED);
        long noVersion = seedResume("解析失败的简历", ResumeParseStatus.FAILED);
        versions.create(USER, withVersion, 1, "文本一", ResumeSource.PARSE);
        versions.create(USER, withVersion, 2, "文本二", ResumeSource.USER_EDIT);
        // 统计替身按预置值返回（真实聚合口径由 JdbcResumeStatsRepository 负责，
        // 本测试只验证"批量调用 + 入参正确 + 缺失时的默认值"）
        stats.versionStats.put(withVersion, new ResumeStatsRepository.VersionStats(
                2, 2, java.time.Instant.parse("2026-11-30T12:00:00Z")));

        List<ResumeOverviewService.ResumeOverview> overviews = service.list(USER);

        assertThat(overviews).hasSize(2);
        // 批量：整批只调用一次，且入参是该用户的全部简历 id
        assertThat(stats.versionQueryCalls).isEqualTo(1);
        assertThat(stats.lastResumeIds).containsExactlyInAnyOrder(withVersion, noVersion);

        ResumeOverviewService.ResumeOverview hasVersions = overviews.stream()
                .filter(item -> item.resume().id() == withVersion).findFirst().orElseThrow();
        assertThat(hasVersions.versionCount()).isEqualTo(2);
        assertThat(hasVersions.latestVersionNo()).isEqualTo(2);
        assertThat(hasVersions.lastVersionAt()).isNotNull();

        ResumeOverviewService.ResumeOverview empty = overviews.stream()
                .filter(item -> item.resume().id() == noVersion).findFirst().orElseThrow();
        assertThat(empty.versionCount()).isZero();
        assertThat(empty.latestVersionNo()).isNull();
        assertThat(empty.lastVersionAt()).isNull();
    }

    @Test
    @DisplayName("列表：只看得到自己的简历；空列表不发起统计查询")
    void list_isTenantScoped() {
        seedResume("我的简历", ResumeParseStatus.SUCCEEDED);

        assertThat(service.list(OTHER)).isEmpty();
        assertThat(stats.versionQueryCalls).isZero();
    }

    @Test
    @DisplayName("详情：跨用户一律 404 40403（不返回空壳对象）")
    void detail_rejectsOtherUser() {
        long resumeId = seedResume("我的简历", ResumeParseStatus.SUCCEEDED);

        assertThatThrownBy(() -> service.detail(OTHER, resumeId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_NOT_FOUND));
    }

    @Test
    @DisplayName("版本列表：current 取自当前版本指针；证据统计一次批量取回")
    void versions_currentFlagAndBatchEvidenceStats() {
        long resumeId = seedResume("简历", ResumeParseStatus.SUCCEEDED);
        ResumeVersion v1 = versions.create(USER, resumeId, 1, "文本一", ResumeSource.PARSE);
        ResumeVersion v2 = versions.create(USER, resumeId, 2, "文本二", ResumeSource.USER_EDIT);
        resumes.updateCurrentVersion(USER, resumeId, v2.id());

        stats.evidence.put(v1.id(), new ResumeStatsRepository.EvidenceStats(2, 1));
        stats.evidence.put(v2.id(), new ResumeStatsRepository.EvidenceStats(0, 0));

        List<ResumeOverviewService.VersionOverview> overviews = service.versions(USER, resumeId);

        assertThat(overviews).hasSize(2);
        assertThat(stats.evidenceQueryCalls).isEqualTo(1);
        assertThat(stats.lastVersionIds).containsExactlyInAnyOrder(v1.id(), v2.id());

        assertThat(overviews.get(0).version().versionNo()).isEqualTo(1);
        assertThat(overviews.get(0).current()).isFalse();
        assertThat(overviews.get(0).evidenceCount()).isEqualTo(2);
        assertThat(overviews.get(0).claimCount()).isEqualTo(1);

        assertThat(overviews.get(1).version().versionNo()).isEqualTo(2);
        assertThat(overviews.get(1).current()).isTrue();
        assertThat(overviews.get(1).evidenceCount()).isZero();
        assertThat(overviews.get(1).claimCount()).isZero();
    }

    @Test
    @DisplayName("版本列表：版本属于他人简历时 404（三元组校验在最外层）")
    void versions_rejectsOtherUser() {
        long resumeId = seedResume("简历", ResumeParseStatus.SUCCEEDED);
        versions.create(USER, resumeId, 1, "文本", ResumeSource.PARSE);

        assertThatThrownBy(() -> service.versions(OTHER, resumeId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_NOT_FOUND));
        assertThat(stats.evidenceQueryCalls).isZero();
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private long seedResume(String title, ResumeParseStatus status) {
        Resume resume = resumes.insert(new ResumeRepository.NewResume(
                USER, title, "users/" + USER + "/" + title.hashCode() + ".docx",
                ResumeFileType.DOCX, "a".repeat(64), status));
        return resume.id();
    }

    /** 统计替身：记录调用次数与入参，返回预置统计（验证"批量"与"入参正确"）。 */
    static class CountingStats implements ResumeStatsRepository {

        int versionQueryCalls;

        int evidenceQueryCalls;

        List<Long> lastResumeIds = List.of();

        List<Long> lastVersionIds = List.of();

        final Map<Long, VersionStats> versionStats = new HashMap<>();

        final Map<Long, EvidenceStats> evidence = new HashMap<>();

        @Override
        public Map<Long, VersionStats> versionStatsByResume(long userId, Collection<Long> resumeIds) {
            versionQueryCalls++;
            lastResumeIds = new ArrayList<>(resumeIds);
            Map<Long, VersionStats> result = new HashMap<>();
            for (Long id : resumeIds) {
                if (versionStats.containsKey(id)) {
                    result.put(id, versionStats.get(id));
                }
            }
            return result;
        }

        @Override
        public Map<Long, EvidenceStats> evidenceStatsByVersion(long userId, Collection<Long> versionIds) {
            evidenceQueryCalls++;
            lastVersionIds = new ArrayList<>(versionIds);
            Map<Long, EvidenceStats> result = new HashMap<>();
            for (Long id : versionIds) {
                if (evidence.containsKey(id)) {
                    result.put(id, evidence.get(id));
                }
            }
            return result;
        }
    }

    /** 存储替身：本测试不涉及文件写入。 */
    static class NoopStorage implements ResumeStorage {

        @Override
        public String store(long userId, ResumeFileType type, byte[] content) {
            return "users/" + userId + "/noop." + type.extension();
        }

        @Override
        public void delete(String key) {
            // 无操作
        }

        @Override
        public byte[] load(String key) {
            throw new UnsupportedOperationException();
        }
    }

    /** 解析器替身：本测试不经上传链路。 */
    static class StubExtractor implements ResumeTextExtractor {

        @Override
        public ExtractionResult extract(long userId, byte[] content, ResumeFileType type) {
            return ExtractionResult.success("文本");
        }
    }
}

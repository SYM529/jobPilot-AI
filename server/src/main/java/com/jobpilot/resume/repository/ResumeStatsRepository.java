package com.jobpilot.resume.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * 简历只读统计聚合（E.12）。
 *
 * <p><b>为什么单独一个端口</b>：版本数与"证据/事实数"分别落在
 * {@code resume_versions} 与 {@code claim_evidence} 两张表上，
 * 而简历模块只持有 {@code ResumeRepository} / {@code ResumeVersionRepository}。
 * 若在服务层逐条版本调用 {@code findByResume(...).size()} 之类，
 * 会退化为 N+1 查询；若在控制器里直接写 SQL，则把 SQL 泄漏到 Web 层。
 * 因此这里提供一个<b>只读</b>聚合端口，一次 GROUP BY 批量取回。
 *
 * <p><b>没有写方法</b>：本端口不承担任何写入职责，统计值永远由真实数据算出，
 * 不存在"缓存计数"这种会与事实漂移的字段。
 *
 * <p><b>隔离</b>：两个方法都必须同时带 {@code user_id} 与主键集合过滤；
 * 传入他人的 id 不会返回任何行（返回的空缺由调用方按 0 处理）。
 */
public interface ResumeStatsRepository {

    /**
     * 版本统计。
     *
     * @param versionCount    版本总数
     * @param latestVersionNo 最大版本号（无版本时为 {@code null}，<b>不是 0</b>）
     * @param lastVersionAt   最近一次版本创建时间（无版本时为 {@code null}）
     */
    record VersionStats(int versionCount, Integer latestVersionNo, Instant lastVersionAt) {

        /** 无版本的简历：0 个版本，且没有任何"最近版本"可展示。 */
        public static final VersionStats EMPTY = new VersionStats(0, null, null);
    }

    /**
     * 某版本的证据/事实统计。
     *
     * @param evidenceCount 当前有效（未被替代）的证据条数
     * @param claimCount    这些证据指向的<b>不同事实</b>数量（一条事实可有多条证据）
     */
    record EvidenceStats(int evidenceCount, int claimCount) {

        public static final EvidenceStats EMPTY = new EvidenceStats(0, 0);
    }

    /**
     * 批量取版本统计。
     *
     * @param resumeIds 简历主键集合（空集合直接返回空 Map，不发起查询）
     * @return resumeId → 统计；没有版本的简历<b>不会</b>出现在 Map 中
     */
    Map<Long, VersionStats> versionStatsByResume(long userId, Collection<Long> resumeIds);

    /**
     * 批量取版本的证据统计。
     *
     * @param versionIds 版本主键集合（空集合直接返回空 Map）
     * @return versionId → 统计；没有任何证据的版本不会出现在 Map 中
     */
    Map<Long, EvidenceStats> evidenceStatsByVersion(long userId, Collection<Long> versionIds);
}

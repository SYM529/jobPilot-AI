package com.jobpilot.match.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;

import com.jobpilot.match.domain.JobMatch;

/**
 * 匹配仓储的**测试替身**（E.4-A）。
 *
 * <p>明确声明：本类位于测试源码，不进入生产包；**不是**持久化实现，
 * 只模拟唯一键语义（五列相同即冲突）以便验证"重复匹配 → 409"，
 * 不提供事务、并发或 JSON 列的数据库行为。真实约束验证属 BLOCKED 的 JDBC 集成测试。
 */
public class InMemoryJobMatchRepository implements JobMatchRepository {

    private final Map<Long, JobMatch> rows = new LinkedHashMap<>();

    private long sequence = 0;

    /** 供故障注入：置 true 后下一次 insert 抛运行时异常。 */
    public boolean failNextInsert;

    @Override
    public JobMatch insert(NewMatch match) {
        if (failNextInsert) {
            failNextInsert = false;
            throw new IllegalStateException("模拟数据库写入失败");
        }
        boolean duplicate = rows.values().stream().anyMatch(row ->
                row.userId() == match.userId()
                        && row.jobId() == match.jobId()
                        && row.resumeVersionId() == match.resumeVersionId()
                        && row.modelVersion().equals(match.modelVersion())
                        && row.weightConfigVersion().equals(match.weightConfigVersion()));
        if (duplicate) {
            throw new DuplicateKeyException("uk_matches_user_job_version_model_weight");
        }
        long id = ++sequence;
        JobMatch row = new JobMatch(id, match.userId(), match.jobId(), match.resumeId(),
                match.resumeVersionId(), match.scoreTotal(), match.verdict(),
                match.dimScores(), match.reasons(),
                match.gaps(), match.hardGates(), match.modelVersion(),
                match.weightConfigVersion(), Instant.parse("2026-11-27T12:00:00Z"));
        rows.put(id, row);
        return row;
    }

    @Override
    public Optional<JobMatch> findByIdAndUserId(long id, long userId) {
        JobMatch row = rows.get(id);
        return row != null && row.userId() == userId ? Optional.of(row) : Optional.empty();
    }

    @Override
    public Optional<JobMatch> findByKey(
            long userId, long jobId, long resumeVersionId, String modelVersion, String weightConfigVersion) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.jobId() == jobId
                        && row.resumeVersionId() == resumeVersionId
                        && row.modelVersion().equals(modelVersion)
                        && row.weightConfigVersion().equals(weightConfigVersion))
                .findFirst();
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        List<JobMatch> items = new ArrayList<>(rows.values().stream()
                .filter(row -> row.userId() == userId)
                .filter(row -> query.jobId() == null || row.jobId() == query.jobId())
                .toList());
        int from = Math.min((query.page() - 1) * query.pageSize(), items.size());
        int to = Math.min(from + query.pageSize(), items.size());
        return new Page(items.subList(from, to), items.size());
    }

    /** 测试辅助：当前行数。 */
    public int size() {
        return rows.size();
    }

    /** 测试辅助：清空（消除用例间状态耦合）。 */
    public void clear() {
        rows.clear();
    }
}

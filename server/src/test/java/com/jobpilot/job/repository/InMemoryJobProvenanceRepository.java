package com.jobpilot.job.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.jobpilot.job.domain.JobFieldProvenance;
import com.jobpilot.job.domain.ProvenanceSourceType;

/**
 * {@link JobProvenanceRepository} 的<b>测试替身</b>（E.3-B）。
 *
 * <p>模拟"同一字段只有一条 current"的业务语义（deactivate 后插入）；
 * <b>不模拟</b>生成列唯一索引的并发拒绝——那属数据库，见 JDBC 集成测试（BLOCKED）。
 */
public class InMemoryJobProvenanceRepository implements JobProvenanceRepository {

    private final Map<Long, JobFieldProvenance> rows = new ConcurrentHashMap<>();

    private long nextId = 1;

    @Override
    public JobFieldProvenance insert(long userId, long jobId, String fieldName,
            String fieldValueText, ProvenanceSourceType sourceType, String sourceRef,
            int versionNo, boolean current) {
        JobFieldProvenance row = new JobFieldProvenance(
                nextId++, userId, jobId, fieldName, fieldValueText, sourceType,
                sourceRef, versionNo, Instant.parse("2026-11-27T01:00:00Z"), current);
        rows.put(row.id(), row);
        return row;
    }

    @Override
    public void deactivateCurrent(long userId, long jobId, String fieldName) {
        for (JobFieldProvenance row : List.copyOf(rows.values())) {
            if (row.userId() == userId && row.jobId() == jobId
                    && row.fieldName().equals(fieldName) && row.current()) {
                rows.put(row.id(), new JobFieldProvenance(row.id(), row.userId(), row.jobId(),
                        row.fieldName(), row.fieldValueText(), row.sourceType(), row.sourceRef(),
                        row.versionNo(), row.changedAt(), false));
            }
        }
    }

    @Override
    public List<JobFieldProvenance> findCurrentByJob(long userId, long jobId) {
        List<JobFieldProvenance> result = new ArrayList<>();
        for (JobFieldProvenance row : rows.values()) {
            if (row.userId() == userId && row.jobId() == jobId && row.current()) {
                result.add(row);
            }
        }
        result.sort(Comparator.comparing(JobFieldProvenance::fieldName));
        return result;
    }

    @Override
    public int nextVersionNo(long userId, long jobId, String fieldName) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.jobId() == jobId
                        && row.fieldName().equals(fieldName))
                .mapToInt(JobFieldProvenance::versionNo)
                .max()
                .orElse(0) + 1;
    }

    @Override
    public Optional<JobFieldProvenance> findCurrentByJobAndField(long userId, long jobId, String fieldName) {
        return findCurrentByJob(userId, jobId).stream()
                .filter(row -> row.fieldName().equals(fieldName))
                .findFirst();
    }

    /** 测试辅助：全部行（含历史）。 */
    public List<JobFieldProvenance> all() {
        return List.copyOf(rows.values());
    }

    /** 测试辅助：条数。 */
    public int size() {
        return rows.size();
    }

    /** 测试辅助：清空。 */
    public void clear() {
        rows.clear();
        nextId = 1;
    }
}

package com.jobpilot.job.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;

/**
 * {@link JobRepository} 的<b>测试替身</b>（E.3-B）。
 *
 * <p>只实现业务语义（隔离、软删除不可见、分页/排序/过滤、去重键查找）；
 * 唯一键、事务、并发语义属数据库，由 JDBC 集成测试（无 MySQL 时 BLOCKED）负责。
 */
public class InMemoryJobRepository implements JobRepository {

    private final Map<Long, Job> rows = new ConcurrentHashMap<>();

    private long nextId = 1;

    private Instant clock = Instant.parse("2026-11-27T00:00:00Z");

    @Override
    public Job insert(NewJob newJob) {
        Instant now = clock.plusSeconds(nextId);
        Job job = new Job(
                nextId++, newJob.userId(), newJob.sourcePlatform(), newJob.sourceJobId(),
                null, newJob.dedupeKey(), newJob.title(), newJob.company(),
                newJob.companyNormalized(), newJob.location(), newJob.salaryText(),
                newJob.jdText(), newJob.jdTextHash(), newJob.lifecycleStatus(),
                now, now, newJob.sourceUrl(), now, now, null);
        rows.put(job.id(), job);
        return job;
    }

    @Override
    public Optional<Job> findByIdAndUserId(long id, long userId) {
        return Optional.ofNullable(rows.get(id))
                .filter(job -> job.userId() == userId && job.deletedAt() == null);
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        String keyword = query.keyword() == null ? null : query.keyword().toLowerCase();
        List<Job> matched = new ArrayList<>();
        for (Job job : rows.values()) {
            if (job.userId() != userId || job.deletedAt() != null) {
                continue;
            }
            if (query.statusFilter() != null && job.lifecycleStatus() != query.statusFilter()) {
                continue;
            }
            // E.11 / E11-2：与 JDBC 同语义——title 或 company 包含关键词（大小写不敏感）
            if (keyword != null
                    && !job.title().toLowerCase().contains(keyword)
                    && !job.company().toLowerCase().contains(keyword)) {
                continue;
            }
            matched.add(job);
        }
        Comparator<Job> comparator = switch (query.sortColumn()) {
            case "title" -> Comparator.comparing(Job::title);
            case "updated_at" -> Comparator.comparing(Job::updatedAt);
            default -> Comparator.comparing(Job::createdAt);
        };
        if (!query.ascending()) {
            comparator = comparator.reversed();
        }
        matched.sort(comparator.thenComparing(Comparator.comparingLong(Job::id).reversed()));

        int from = Math.min((query.page() - 1) * query.pageSize(), matched.size());
        int to = Math.min(from + query.pageSize(), matched.size());
        return new Page(List.copyOf(matched.subList(from, to)), matched.size());
    }

    @Override
    public Optional<Job> findByUserIdAndDedupeKey(long userId, String dedupeKey) {
        return rows.values().stream()
                .filter(job -> job.userId() == userId
                        && job.deletedAt() == null
                        && job.dedupeKey().equals(dedupeKey))
                .findFirst();
    }

    @Override
    public void updateContent(long userId, long jobId, ContentUpdate update) {
        Job current = require(userId, jobId);
        rows.put(jobId, new Job(current.id(), current.userId(), update.sourcePlatform(),
                current.sourceJobId(), current.canonicalUrl(), update.dedupeKey(),
                update.title(), update.company(), update.companyNormalized(), update.location(),
                update.salaryText(), update.jdText(), update.jdTextHash(),
                current.lifecycleStatus(), current.firstSeen(), current.lastSeen(),
                update.sourceUrl(), current.createdAt(), clock, current.deletedAt()));
    }

    @Override
    public void updateStatus(long userId, long jobId, JobLifecycleStatus status) {
        Job current = require(userId, jobId);
        rows.put(jobId, new Job(current.id(), current.userId(), current.sourcePlatform(),
                current.sourceJobId(), current.canonicalUrl(), current.dedupeKey(),
                current.title(), current.company(), current.companyNormalized(), current.location(),
                current.salaryText(), current.jdText(), current.jdTextHash(), status,
                current.firstSeen(), current.lastSeen(), current.sourceUrl(),
                current.createdAt(), clock, current.deletedAt()));
    }

    private Job require(long userId, long jobId) {
        return findByIdAndUserId(jobId, userId)
                .orElseThrow(() -> new IllegalStateException("替身中不存在该职位：id=" + jobId));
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

package com.jobpilot.resume.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeParseStatus;

/**
 * {@link ResumeRepository} 的<b>测试替身</b>（E.3-A）。
 *
 * <p><b>不是持久化实现</b>：无事务、无唯一键、无并发语义——这些由
 * {@code JdbcResumeRepositoryTest}（无 MySQL 时 BLOCKED）负责。
 * 它只实现接口的<b>业务语义</b>（含 user_id 隔离），供服务与 HTTP 层测试使用。
 */
public class InMemoryResumeRepository implements ResumeRepository {

    private final Map<Long, Resume> rows = new ConcurrentHashMap<>();

    private long nextId = 1;

    @Override
    public Resume insert(NewResume newResume) {
        Resume resume = new Resume(
                nextId++,
                newResume.userId(),
                newResume.title(),
                newResume.originalFileKey(),
                newResume.fileType(),
                newResume.fileSha256(),
                newResume.parseStatus(),
                null,
                Instant.now(),
                null);
        rows.put(resume.id(), resume);
        return resume;
    }

    @Override
    public Optional<Resume> findByIdAndUserId(long id, long userId) {
        return Optional.ofNullable(rows.get(id))
                .filter(resume -> resume.userId() == userId && resume.deletedAt() == null);
    }

    @Override
    public List<Resume> findByUserId(long userId) {
        List<Resume> result = new ArrayList<>();
        for (Resume resume : rows.values()) {
            if (resume.userId() == userId && resume.deletedAt() == null) {
                result.add(resume);
            }
        }
        result.sort(Comparator.comparing(Resume::createdAt).reversed()
                .thenComparing(Comparator.comparingLong(Resume::id).reversed()));
        return result;
    }

    @Override
    public void updateParseStatus(long userId, long resumeId, ResumeParseStatus status) {
        Resume current = require(userId, resumeId);
        rows.put(resumeId, replace(current, status, current.currentVersionId()));
    }

    @Override
    public void updateCurrentVersion(long userId, long resumeId, long versionId) {
        Resume current = require(userId, resumeId);
        rows.put(resumeId, replace(current, current.parseStatus(), versionId));
    }

    @Override
    public Optional<Resume> findByUserIdAndSha256(long userId, String fileSha256) {
        return rows.values().stream()
                .filter(resume -> resume.userId() == userId
                        && resume.fileSha256().equals(fileSha256)
                        && resume.deletedAt() == null)
                .findFirst();
    }

    private Resume require(long userId, long resumeId) {
        return findByIdAndUserId(resumeId, userId).orElseThrow(
                () -> new IllegalStateException("替身中不存在该简历：id=" + resumeId));
    }

    private static Resume replace(Resume current, ResumeParseStatus status, Long versionId) {
        return new Resume(current.id(), current.userId(), current.title(),
                current.originalFileKey(), current.fileType(), current.fileSha256(), status,
                versionId, current.createdAt(), current.deletedAt());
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

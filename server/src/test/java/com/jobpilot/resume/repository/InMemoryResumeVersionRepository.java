package com.jobpilot.resume.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;

/**
 * {@link ResumeVersionRepository} 的<b>测试替身</b>（E.3-A）。
 *
 * <p>只实现业务语义（版本不可变、按三元组隔离、版本号递增）；
 * 唯一键冲突、并发等数据库语义<b>不</b>在此模拟。
 */
public class InMemoryResumeVersionRepository implements ResumeVersionRepository {

    private final Map<Long, ResumeVersion> rows = new ConcurrentHashMap<>();

    private long nextId = 1;

    @Override
    public ResumeVersion create(
            long userId, long resumeId, int versionNo, String content, ResumeSource source) {
        long id = nextId++;
        ResumeVersion version = new ResumeVersion(
                id, userId, resumeId, versionNo, content, source, sha256Hex(content), Instant.now());
        rows.put(id, version);
        return version;
    }

    @Override
    public Optional<ResumeVersion> findByIdAndResumeAndUser(long id, long resumeId, long userId) {
        return Optional.ofNullable(rows.get(id))
                .filter(v -> v.resumeId() == resumeId && v.userId() == userId);
    }

    @Override
    public Optional<ResumeVersion> findByIdAndUser(long id, long userId) {
        return Optional.ofNullable(rows.get(id))
                .filter(v -> v.userId() == userId);
    }

    @Override
    public List<ResumeVersion> findByResume(long userId, long resumeId) {
        List<ResumeVersion> result = new ArrayList<>();
        for (ResumeVersion version : rows.values()) {
            if (version.userId() == userId && version.resumeId() == resumeId) {
                result.add(version);
            }
        }
        result.sort(Comparator.comparingInt(ResumeVersion::versionNo));
        return result;
    }

    @Override
    public int nextVersionNo(long userId, long resumeId) {
        return findByResume(userId, resumeId).stream()
                .mapToInt(ResumeVersion::versionNo)
                .max()
                .orElse(0) + 1;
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

    private static String sha256Hex(String text) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}

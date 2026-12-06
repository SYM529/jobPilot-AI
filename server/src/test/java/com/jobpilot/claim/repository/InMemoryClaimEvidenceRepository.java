package com.jobpilot.claim.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.jobpilot.claim.domain.ClaimEvidence;

/**
 * {@link ClaimEvidenceRepository} 的测试替身。
 *
 * <p>保留"历史不可覆盖"的语义：{@code markSuperseded} 只对当前有效的行生效，
 * 已被替代的行再次标记返回 0——与真实实现的
 * {@code AND superseded_by_evidence_id IS NULL} 条件一致。
 */
public class InMemoryClaimEvidenceRepository implements ClaimEvidenceRepository {

    private final Map<Long, ClaimEvidence> rows = new LinkedHashMap<>();

    private long sequence = 0;

    private Instant fixedCreatedAt = Instant.parse("2026-11-27T12:00:00Z");

    public void setFixedCreatedAt(Instant at) {
        this.fixedCreatedAt = at;
    }

    @Override
    public synchronized ClaimEvidence insert(NewEvidence evidence) {
        long id = ++sequence;
        ClaimEvidence row = new ClaimEvidence(
                id, evidence.userId(), evidence.claimId(), evidence.claimFamilyId(),
                evidence.resumeVersionId(), evidence.evidenceId(), evidence.evidenceType(),
                evidence.evidenceText(), evidence.locator(), evidence.statementSource(),
                evidence.statedAt(), evidence.confirmationLogId(), evidence.docKey(),
                evidence.docPage(), evidence.fileSha256(), evidence.excerptHash(),
                fixedCreatedAt, null);
        rows.put(id, row);
        return row;
    }

    @Override
    public synchronized Optional<ClaimEvidence> findByIdAndUserId(long id, long userId) {
        ClaimEvidence row = rows.get(id);
        return row == null || row.userId() != userId ? Optional.empty() : Optional.of(row);
    }

    @Override
    public synchronized Optional<ClaimEvidence> findByEvidenceIdAndUserId(
            String evidenceId, long userId) {
        if (evidenceId == null) {
            return Optional.empty();
        }
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.evidenceId().equals(evidenceId))
                .findFirst();
    }

    @Override
    public synchronized List<ClaimEvidence> findByClaim(long userId, String claimId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.claimId().equals(claimId))
                .sorted(Comparator.comparingLong(ClaimEvidence::id))
                .toList();
    }

    @Override
    public synchronized List<ClaimEvidence> findCurrentByClaimIds(
            long userId, Collection<String> claimIds) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && claimIds.contains(row.claimId()))
                .filter(ClaimEvidence::isCurrent)
                .sorted(Comparator.comparingLong(ClaimEvidence::id))
                .toList();
    }

    @Override
    public synchronized List<ClaimEvidence> findCurrentByResumeVersion(
            long userId, long resumeVersionId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId
                        && row.resumeVersionId() != null
                        && row.resumeVersionId() == resumeVersionId)
                .filter(ClaimEvidence::isCurrent)
                .sorted(Comparator.comparingLong(ClaimEvidence::id))
                .toList();
    }

    @Override
    public synchronized List<ClaimEvidence> findCurrentByType(
            long userId, com.jobpilot.claim.domain.EvidenceType type) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.evidenceType() == type)
                .filter(ClaimEvidence::isCurrent)
                .sorted(Comparator.comparingLong(ClaimEvidence::id))
                .toList();
    }

    @Override
    public synchronized boolean hasCurrentEvidence(long userId, String claimId) {
        return rows.values().stream().anyMatch(row -> row.userId() == userId
                && row.claimId().equals(claimId) && row.isCurrent());
    }

    @Override
    public synchronized int markSuperseded(
            long userId, String evidenceId, String supersededByEvidenceId) {
        for (Map.Entry<Long, ClaimEvidence> entry : rows.entrySet()) {
            ClaimEvidence row = entry.getValue();
            if (row.userId() == userId && row.evidenceId().equals(evidenceId) && row.isCurrent()) {
                rows.put(entry.getKey(), new ClaimEvidence(
                        row.id(), row.userId(), row.claimId(), row.claimFamilyId(),
                        row.resumeVersionId(), row.evidenceId(), row.evidenceType(),
                        row.evidenceText(), row.locator(), row.statementSource(), row.statedAt(),
                        row.confirmationLogId(), row.docKey(), row.docPage(), row.fileSha256(),
                        row.excerptHash(), row.createdAt(), supersededByEvidenceId));
                return 1;
            }
        }
        return 0;
    }

    /** 测试辅助：直接放入证据行。 */
    public synchronized ClaimEvidence seed(ClaimEvidence evidence) {
        long id = ++sequence;
        ClaimEvidence row = new ClaimEvidence(
                id, evidence.userId(), evidence.claimId(), evidence.claimFamilyId(),
                evidence.resumeVersionId(), evidence.evidenceId(), evidence.evidenceType(),
                evidence.evidenceText(), evidence.locator(), evidence.statementSource(),
                evidence.statedAt(), evidence.confirmationLogId(), evidence.docKey(),
                evidence.docPage(), evidence.fileSha256(), evidence.excerptHash(),
                evidence.createdAt(), evidence.supersededByEvidenceId());
        rows.put(id, row);
        return row;
    }

    /** 测试辅助：全部行。 */
    public synchronized List<ClaimEvidence> all() {
        return new ArrayList<>(rows.values());
    }

    /** 测试辅助：清空。 */
    public synchronized void clear() {
        rows.clear();
        sequence = 0;
    }

    /** 测试辅助：行数。 */
    public synchronized int size() {
        return rows.size();
    }
}

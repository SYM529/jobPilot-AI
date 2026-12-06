package com.jobpilot.claim.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;

/**
 * {@link ClaimRepository} 的测试替身。
 *
 * <p><b>明确声明</b>：本类位于测试源码，不进入生产包；它<b>不提供</b>事务、行锁、
 * 唯一键等数据库语义。"并发确认只能成功一次"在这里靠同步块模拟，
 * 真实并发由数据库条件更新保证（对应 JDBC 测试 BLOCKED）。
 *
 * <p>它实现的语义与真实实现一致的地方：CAS 条件更新、family 内版本号、软删除不可见。
 */
public class InMemoryClaimRepository implements ClaimRepository {

    private final Map<Long, Claim> rows = new LinkedHashMap<>();

    private final Map<Long, ClaimVerificationStatus> statuses = new LinkedHashMap<>();

    private long sequence = 0;

    private Instant fixedCreatedAt = Instant.parse("2026-11-27T12:00:00Z");

    public synchronized void setFixedCreatedAt(Instant at) {
        this.fixedCreatedAt = at;
    }

    @Override
    public synchronized Claim insert(NewClaim claim) {
        long id = ++sequence;
        Claim row = new Claim(
                id, claim.userId(), claim.claimFamilyId(), claim.claimId(), claim.versionNo(),
                claim.claimType(), claim.claimText(), claim.claimTextHash(), claim.sourceType(),
                claim.verificationStatus(), claim.confidence(), claim.supersedesId(),
                fixedCreatedAt, fixedCreatedAt, null);
        rows.put(id, row);
        statuses.put(id, row.verificationStatus());
        return row;
    }

    @Override
    public synchronized Optional<Claim> findByIdAndUserId(long id, long userId) {
        Claim row = rows.get(id);
        return row == null || row.userId() != userId ? Optional.empty() : Optional.of(row);
    }

    @Override
    public synchronized Optional<Claim> findByClaimIdAndUserId(String claimId, long userId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.claimId().equals(claimId))
                .findFirst();
    }

    @Override
    public synchronized List<Claim> findByClaimIds(long userId, Collection<String> claimIds) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && claimIds.contains(row.claimId()))
                .sorted(Comparator.comparingLong(Claim::id))
                .toList();
    }

    @Override
    public synchronized List<Claim> findByFamily(long userId, String claimFamilyId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.claimFamilyId().equals(claimFamilyId))
                .sorted(Comparator.comparingInt(Claim::versionNo))
                .toList();
    }

    @Override
    public synchronized Page findByUserId(long userId, Query query) {
        List<Claim> filtered = rows.values().stream()
                .filter(row -> row.userId() == userId && row.deletedAt() == null)
                .filter(row -> query.status() == null
                        || row.verificationStatus() == query.status())
                .sorted(Comparator.comparingLong(Claim::id).reversed())
                .toList();
        int from = Math.min((query.page() - 1) * query.pageSize(), filtered.size());
        int to = Math.min(from + query.pageSize(), filtered.size());
        return new Page(filtered.subList(from, to), filtered.size());
    }

    @Override
    public synchronized int nextVersionNo(long userId, String claimFamilyId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.claimFamilyId().equals(claimFamilyId))
                .mapToInt(Claim::versionNo)
                .max()
                .orElse(0) + 1;
    }

    @Override
    public synchronized boolean existsByTypeAndTextHash(
            long userId, ClaimType type, String claimTextHash) {
        return rows.values().stream().anyMatch(row -> row.userId() == userId
                && row.claimType() == type && row.claimTextHash().equals(claimTextHash));
    }

    @Override
    public synchronized int compareAndSetStatus(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target) {
        for (Map.Entry<Long, Claim> entry : rows.entrySet()) {
            Claim row = entry.getValue();
            if (row.userId() == userId && row.claimId().equals(claimId)
                    && row.verificationStatus() == expected && row.deletedAt() == null) {
                Claim updated = row.transitionTo(target, row.updatedAt().plusSeconds(1));
                rows.put(entry.getKey(), updated);
                statuses.put(entry.getKey(), target);
                return 1;
            }
        }
        return 0;
    }

    @Override
    public synchronized int compareAndSetStatusIfLatestVersion(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target) {
        // 与 JDBC 实现同一语义：状态条件 + 最新版本条件在同一次原子操作内判定
        for (Map.Entry<Long, Claim> entry : rows.entrySet()) {
            Claim row = entry.getValue();
            if (row.userId() == userId && row.claimId().equals(claimId)
                    && row.verificationStatus() == expected && row.deletedAt() == null) {
                int latestVersionNo = rows.values().stream()
                        .filter(other -> other.userId() == userId
                                && other.claimFamilyId().equals(row.claimFamilyId()))
                        .mapToInt(Claim::versionNo)
                        .max()
                        .orElse(row.versionNo());
                if (row.versionNo() < latestVersionNo) {
                    return 0;
                }
                Claim updated = row.transitionTo(target, row.updatedAt().plusSeconds(1));
                rows.put(entry.getKey(), updated);
                statuses.put(entry.getKey(), target);
                return 1;
            }
        }
        return 0;
    }

    @Override
    public synchronized int softDelete(long userId, String claimId) {
        for (Map.Entry<Long, Claim> entry : rows.entrySet()) {
            Claim row = entry.getValue();
            if (row.userId() == userId && row.claimId().equals(claimId) && row.deletedAt() == null) {
                rows.put(entry.getKey(), new Claim(
                        row.id(), row.userId(), row.claimFamilyId(), row.claimId(), row.versionNo(),
                        row.claimType(), row.claimText(), row.claimTextHash(), row.sourceType(),
                        row.verificationStatus(), row.confidence(), row.supersedesId(),
                        row.createdAt(), row.updatedAt(), row.updatedAt()));
                return 1;
            }
        }
        return 0;
    }

    /** 测试辅助：直接放置一条已存在的行（用于构造 parsed 事实）。 */
    public synchronized Claim seed(Claim claim) {
        long id = ++sequence;
        Claim row = new Claim(id, claim.userId(), claim.claimFamilyId(), claim.claimId(),
                claim.versionNo(), claim.claimType(), claim.claimText(), claim.claimTextHash(),
                claim.sourceType(), claim.verificationStatus(), claim.confidence(),
                claim.supersedesId(), claim.createdAt(), claim.updatedAt(), claim.deletedAt());
        rows.put(id, row);
        statuses.put(id, row.verificationStatus());
        return row;
    }

    /** 测试辅助：清空（模拟"每个用例独立数据库"）。 */
    public synchronized void clear() {
        rows.clear();
        statuses.clear();
        sequence = 0;
    }

    /** 测试辅助：行数。 */
    public synchronized int size() {
        return rows.size();
    }

    /** 测试辅助：全部行（插入顺序）。 */
    public synchronized List<Claim> all() {
        return new ArrayList<>(rows.values());
    }
}

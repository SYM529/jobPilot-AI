package com.jobpilot.auth.session;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;

/**
 * {@link SessionRepository} 的<b>测试替身</b>（E.2-C2-b）。
 *
 * <p><b>明确声明</b>：
 * <ul>
 *   <li>位于<b>测试源码</b>，<b>不是</b>持久化实现；</li>
 *   <li>没有行锁、REPEATABLE READ 快照、原子消费的数据库保证——
 *       它只是<b>模拟</b> ADR-002 §5 ④ 的条件语义，让六分类的<b>判定逻辑</b>可被自动化验证；</li>
 *   <li>10 秒窗口、并发竞态、行锁等真实行为<b>只有</b> {@code JdbcSessionRepository} 在
 *       MySQL 8.4.13 实机上才能验证（ADR-002 §11，BLOCKED，见持久化测试报告）。</li>
 * </ul>
 *
 * <p>时间由测试直接控制（{@link #setDbNow}/{@link #advance}），不使用系统时钟。
 */
public class InMemorySessionRepository implements SessionRepository {

    private long sequence = 0;

    private final List<UserSession> rows = new ArrayList<>();

    private final Map<String, RefreshFamily> families = new LinkedHashMap<>();

    private final List<RotationJournalEntry> journal = new ArrayList<>();

    private long journalSequence = 0;

    private Instant dbNow = Instant.parse("2026-01-01T00:00:00Z");

    /** 测试开关：下一次 {@link #consumeByTokenHash} 强制返回 0（模拟协议偏离路径）。 */
    public boolean failNextConsume = false;

    public void setDbNow(Instant instant) {
        this.dbNow = Objects.requireNonNull(instant, "dbNow 不能为 null");
    }

    public Instant dbNow() {
        return dbNow;
    }

    public void advance(Duration duration) {
        dbNow = dbNow.plus(duration);
    }

    @Override
    public Optional<UserSession.Locked> lockByTokenHash(String refreshTokenHash) {
        requireHash(refreshTokenHash);
        return rows.stream()
                .filter(r -> r.refreshTokenHash().equals(refreshTokenHash))
                .findFirst()
                .map(r -> new UserSession.Locked(r, dbNow));
    }

    @Override
    public int consumeByTokenHash(String refreshTokenHash) {
        requireHash(refreshTokenHash);
        if (failNextConsume) {
            failNextConsume = false;
            return 0;
        }
        for (int i = 0; i < rows.size(); i++) {
            UserSession row = rows.get(i);
            // 模拟 ADR-002 §5 ④ 的四条件（仅语义模拟；真实原子性由数据库保证）
            if (row.refreshTokenHash().equals(refreshTokenHash)
                    && !row.isRevoked()
                    && row.expiresAt().isAfter(dbNow)
                    && row.familyExpiresAt().isAfter(dbNow)) {
                rows.set(i, rebind(row, row.familyExpiresAt(), dbNow, "rotated"));
                return 1;
            }
        }
        return 0;
    }

    @Override
    public long insertRotation(
            long userId, String familyId, String refreshTokenHash,
            int nextTokenVersion, long rotatedFromId, Instant inheritedFamilyExpiresAt) {
        requireHash(refreshTokenHash);
        // expires_at = MIN(dbNow + 30d, family 上限)（模拟 SQL LEAST）
        Instant sliding = dbNow.plus(Duration.ofDays(30));
        Instant expiresAt = sliding.isAfter(inheritedFamilyExpiresAt)
                ? inheritedFamilyExpiresAt : sliding;
        UserSession row = new UserSession(
                ++sequence, userId, familyId, refreshTokenHash, nextTokenVersion,
                inheritedFamilyExpiresAt, dbNow, expiresAt, null,
                rotatedFromId, null, null, null, null, null, dbNow);
        rows.add(row);
        return row.id();
    }

    @Override
    public long insertInitialSession(long userId, String familyId, String refreshTokenHash) {
        requireHash(refreshTokenHash);
        UserSession row = new UserSession(
                ++sequence, userId, familyId, refreshTokenHash, 0,
                dbNow.plus(Duration.ofDays(90)), dbNow, dbNow.plus(Duration.ofDays(30)),
                null, null, null, null, null, null, null, dbNow);
        rows.add(row);
        return row.id();
    }

    @Override
    public int revokeFamily(long userId, String familyId, String reason) {
        int changed = 0;
        for (int i = 0; i < rows.size(); i++) {
            UserSession row = rows.get(i);
            if (row.userId() == userId && row.familyId().equals(familyId) && !row.isRevoked()) {
                rows.set(i, rebind(row, row.familyExpiresAt(), dbNow, reason));
                changed++;
            }
        }
        RefreshFamily family = families.get(familyId);
        if (family != null && !family.isRevoked()) {
            families.put(familyId, new RefreshFamily(
                    family.familyId(), family.userId(), family.rotationKeyHash(),
                    family.createdAt(), dbNow));
        }
        return changed;
    }

    @Override
    public int revokeById(long userId, long sessionId, String reason) {
        for (int i = 0; i < rows.size(); i++) {
            UserSession row = rows.get(i);
            if (row.id() == sessionId && row.userId() == userId && !row.isRevoked()) {
                rows.set(i, rebind(row, row.familyExpiresAt(), dbNow, reason));
                return 1;
            }
        }
        return 0;
    }

    @Override
    public int revokeAllForUser(long userId, String reason) {
        int changed = 0;
        for (int i = 0; i < rows.size(); i++) {
            UserSession row = rows.get(i);
            if (row.userId() == userId && !row.isRevoked()) {
                rows.set(i, rebind(row, row.familyExpiresAt(), dbNow, reason));
                changed++;
            }
        }
        families.replaceAll((id, family) -> family.userId() == userId && !family.isRevoked()
                ? new RefreshFamily(family.familyId(), family.userId(), family.rotationKeyHash(),
                        family.createdAt(), dbNow)
                : family);
        return changed;
    }

    @Override
    public void insertFamily(long userId, String familyId, String rotationKeyHash) {
        if (families.containsKey(familyId)) {
            throw new DuplicateKeyException("refresh_families.PRIMARY");
        }
        families.put(familyId, new RefreshFamily(familyId, userId, rotationKeyHash, dbNow, null));
    }

    @Override
    public Optional<RefreshFamily> findFamily(String familyId) {
        return Optional.ofNullable(families.get(familyId));
    }

    @Override
    public void insertJournal(NewRotationJournalEntry entry) {
        boolean duplicate = journal.stream().anyMatch(r ->
                r.oldTokenHash().equals(entry.oldTokenHash())
                        && r.rotationKeyHash().equals(entry.rotationKeyHash()));
        if (duplicate) {
            throw new DuplicateKeyException("refresh_rotation_journal.uk_rotation_idem");
        }
        Instant revokedAt = rows.stream()
                .filter(r -> r.id() == entry.rotatedFromId())
                .map(UserSession::revokedAt)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(dbNow);
        journal.add(new RotationJournalEntry(
                ++journalSequence, entry.userId(), entry.familyId(),
                entry.oldTokenHash(), entry.rotationKeyHash(), entry.newSessionId(),
                entry.successorIv(), entry.successorCt(), entry.keyVersion(),
                dbNow, revokedAt.plus(Duration.ofSeconds(10))));
    }

    @Override
    public Optional<RotationJournalEntry> findJournalForReplay(
            String oldTokenHash, String rotationKeyHash) {
        return journal.stream()
                .filter(r -> r.oldTokenHash().equals(oldTokenHash)
                        && r.rotationKeyHash().equals(rotationKeyHash)
                        && !r.expiresAt().isBefore(dbNow))
                .findFirst();
    }

    @Override
    public Optional<Integer> findTokenVersion(long sessionId) {
        return rows.stream().filter(r -> r.id() == sessionId)
                .map(UserSession::tokenVersion).findFirst();
    }

    @Override
    public int deleteExpiredJournal() {
        int before = journal.size();
        journal.removeIf(r -> r.expiresAt().isBefore(dbNow));
        return before - journal.size();
    }

    // ------------------------------------------------------------------

    /** 测试辅助：直接放置一行会话（模拟既有数据 / 预置撤销态）。 */
    public void seed(UserSession row) {
        rows.add(row);
    }

    public List<UserSession> all() {
        return List.copyOf(rows);
    }

    public int size() {
        return rows.size();
    }

    public Optional<UserSession> byId(long id) {
        return rows.stream().filter(r -> r.id() == id).findFirst();
    }

    private UserSession rebind(UserSession row, Instant familyExpiresAt, Instant revokedAt, String reason) {
        return new UserSession(
                row.id(), row.userId(), row.familyId(), row.refreshTokenHash(), row.tokenVersion(),
                familyExpiresAt, row.issuedAt(), row.expiresAt(), row.lastUsedAt(),
                row.rotatedFromId(), row.deviceLabel(), row.userAgentHash(), row.ipHash(),
                revokedAt, reason, row.createdAt());
    }

    private static void requireHash(String refreshTokenHash) {
        Objects.requireNonNull(refreshTokenHash, "refreshTokenHash 不能为 null");
        if (refreshTokenHash.length() != RefreshTokens.HASH_LENGTH) {
            throw new IllegalArgumentException(
                    "refreshTokenHash 必须是 " + RefreshTokens.HASH_LENGTH + " 字符的 SHA-256 hex");
        }
    }
}

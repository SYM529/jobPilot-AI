package com.jobpilot.claim.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;

/**
 * {@link ClaimRepository} 的 JDBC 生产实现（E.4-D）。
 *
 * <p>列与 ddl-spec §3.6 一一对应：
 * {@code id, user_id, claim_family_id, claim_id, version_no, claim_type, claim_text,
 * claim_text_hash, source_type, verification_status, confidence, supersedes_id,
 * created_at, updated_at, deleted_at}。
 *
 * <p><b>写入不传时间列</b>：{@code created_at}/{@code updated_at} 由数据库默认值
 * 与 {@code ON UPDATE} 维护（与 E.3-A1 U-4 的"数据库自动维护时间"一致），
 * 避免应用时钟与数据库时钟打架。{@code updated_at} 在本表的语义是
 * <b>状态变更时间</b>（ddl-spec Q-02 待决，此处按 U-4 方案落地并留痕）。
 *
 * <p><b>状态流转用 CAS</b>：{@link #compareAndSetStatus} 带
 * {@code AND verification_status = ?} 条件，返回受影响行数。并发重复确认时
 * 只有一个请求拿到 1，另一个拿到 0 → 服务层翻译成 409，而不是双写成功。
 */
@Repository
public class JdbcClaimRepository implements ClaimRepository {

    private static final String SELECT_COLUMNS =
            "id, user_id, claim_family_id, claim_id, version_no, claim_type, claim_text, "
                    + "claim_text_hash, source_type, verification_status, confidence, "
                    + "supersedes_id, created_at, updated_at, deleted_at";

    private final JdbcTemplate jdbc;

    private final RowMapper<Claim> mapper = this::map;

    public JdbcClaimRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public Claim insert(NewClaim claim) {
        String sql = "INSERT INTO claims (user_id, claim_family_id, claim_id, version_no, "
                + "claim_type, claim_text, claim_text_hash, source_type, verification_status, "
                + "confidence, supersedes_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(sql, new String[] {"id"});
            ps.setLong(1, claim.userId());
            ps.setString(2, claim.claimFamilyId());
            ps.setString(3, claim.claimId());
            ps.setInt(4, claim.versionNo());
            ps.setString(5, claim.claimType().dbValue());
            ps.setString(6, claim.claimText());
            ps.setString(7, claim.claimTextHash());
            ps.setString(8, claim.sourceType().dbValue());
            ps.setString(9, claim.verificationStatus().dbValue());
            if (claim.confidence() == null) {
                ps.setNull(10, java.sql.Types.DECIMAL);
            } else {
                ps.setBigDecimal(10, claim.confidence());
            }
            if (claim.supersedesId() == null) {
                ps.setNull(11, java.sql.Types.BIGINT);
            } else {
                ps.setLong(11, claim.supersedesId());
            }
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return findByIdAndUserId(id, claim.userId())
                .orElseThrow(() -> new IllegalStateException("插入后回读 claims 失败：id=" + id));
    }

    @Override
    public Optional<Claim> findByIdAndUserId(long id, long userId) {
        List<Claim> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claims WHERE id = ? AND user_id = ?",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Claim> findByClaimIdAndUserId(String claimId, long userId) {
        List<Claim> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claims WHERE claim_id = ? AND user_id = ?",
                mapper, claimId, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Claim> findByClaimIds(long userId, Collection<String> claimIds) {
        if (claimIds == null || claimIds.isEmpty()) {
            return List.of();
        }
        // IN 占位符按实际数量生成；不拼接任何来自用户的字符串
        String placeholders = String.join(",", java.util.Collections.nCopies(claimIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(claimIds);
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claims WHERE user_id = ? "
                        + "AND claim_id IN (" + placeholders + ") ORDER BY id",
                mapper, args.toArray());
    }

    @Override
    public List<Claim> findByFamily(long userId, String claimFamilyId) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claims WHERE user_id = ? AND claim_family_id = ? "
                        + "ORDER BY version_no",
                mapper, userId, claimFamilyId);
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        Objects.requireNonNull(query, "query 不能为 null");
        String where = "FROM claims WHERE user_id = ? AND deleted_at IS NULL"
                + (query.status() == null ? "" : " AND verification_status = ?");
        Object[] countArgs = query.status() == null
                ? new Object[] {userId}
                : new Object[] {userId, query.status().dbValue()};
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + where, Long.class, countArgs);

        String sql = "SELECT " + SELECT_COLUMNS + " " + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        Object[] args = query.status() == null
                ? new Object[] {userId, query.pageSize(), (long) (query.page() - 1) * query.pageSize()}
                : new Object[] {userId, query.status().dbValue(), query.pageSize(),
                        (long) (query.page() - 1) * query.pageSize()};
        return new Page(jdbc.query(sql, mapper, args), total == null ? 0 : total);
    }

    @Override
    public int nextVersionNo(long userId, String claimFamilyId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) FROM claims WHERE user_id = ? AND claim_family_id = ?",
                Integer.class, userId, claimFamilyId);
        return (max == null ? 0 : max) + 1;
    }

    @Override
    public boolean existsByTypeAndTextHash(long userId, ClaimType type, String claimTextHash) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM claims WHERE user_id = ? AND claim_type = ? AND claim_text_hash = ?",
                Long.class, userId, type.dbValue(), claimTextHash);
        return count != null && count > 0;
    }

    @Override
    public int compareAndSetStatus(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target) {
        return jdbc.update(
                "UPDATE claims SET verification_status = ?, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE user_id = ? AND claim_id = ? AND verification_status = ? "
                        + "AND deleted_at IS NULL",
                target.dbValue(), userId, claimId, expected.dbValue());
    }

    @Override
    public int compareAndSetStatusIfLatestVersion(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target) {
        // 单条 UPDATE 内嵌最新版本子查询：检查与写入原子完成（数据库行锁 + 当前读），
        // 并发的"创建新版本"一旦先提交，本更新立即看不到满足条件的行（返回 0）
        return jdbc.update(
                "UPDATE claims SET verification_status = ?, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE user_id = ? AND claim_id = ? AND verification_status = ? "
                        + "AND deleted_at IS NULL "
                        + "AND version_no = (SELECT MAX(version_no) FROM "
                        + "(SELECT version_no FROM claims c2 WHERE c2.user_id = ? "
                        + "AND c2.claim_family_id = "
                        + "(SELECT claim_family_id FROM (SELECT claim_family_id FROM claims c3 "
                        + "WHERE c3.user_id = ? AND c3.claim_id = ?) x1)) x2)",
                target.dbValue(), userId, claimId, expected.dbValue(), userId, userId, claimId);
    }

    @Override
    public int softDelete(long userId, String claimId) {
        return jdbc.update(
                "UPDATE claims SET deleted_at = CURRENT_TIMESTAMP WHERE user_id = ? AND claim_id = ? "
                        + "AND deleted_at IS NULL",
                userId, claimId);
    }

    private Claim map(ResultSet rs, int rowNum) throws SQLException {
        long supersedesId = rs.getLong("supersedes_id");
        boolean supersedesNull = rs.wasNull();
        BigDecimal confidence = rs.getBigDecimal("confidence");
        Timestamp deletedAt = rs.getTimestamp("deleted_at");
        return new Claim(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("claim_family_id"),
                rs.getString("claim_id"),
                rs.getInt("version_no"),
                ClaimType.fromDbValue(rs.getString("claim_type")),
                rs.getString("claim_text"),
                rs.getString("claim_text_hash"),
                ClaimSourceType.fromDbValue(rs.getString("source_type")),
                ClaimVerificationStatus.fromDbValue(rs.getString("verification_status")),
                confidence,
                supersedesNull ? null : supersedesId,
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")),
                deletedAt == null ? null : deletedAt.toInstant());
    }

    private static Instant toInstant(Timestamp timestamp) {
        if (timestamp == null) {
            throw new IllegalStateException("数据库中 created_at/updated_at 不应为 null");
        }
        return timestamp.toInstant();
    }
}

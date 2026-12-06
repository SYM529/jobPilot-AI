package com.jobpilot.claim.repository;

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

import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ClaimEvidenceRepository} 的 JDBC 生产实现（E.4-D）。
 *
 * <p>列与 ddl-spec §3.7 一一对应。{@code locator} 以 JSON 文本写入
 * {@code JSON} 列（编码见 {@link LocatorJson}）。
 *
 * <p><b>历史不可覆盖</b>：本类没有"改文本"的 SQL；唯一允许的更新是
 * {@link #markSuperseded}，且带 {@code AND superseded_by_evidence_id IS NULL}
 * 条件——已被替代的行改不动，对应设计里的"不允许原地复活"。
 */
@Repository
public class JdbcClaimEvidenceRepository implements ClaimEvidenceRepository {

    private static final String SELECT_COLUMNS =
            "id, user_id, claim_id, claim_family_id, resume_version_id, evidence_id, evidence_type, "
                    + "evidence_text, locator, statement_source, stated_at, confirmation_log_id, "
                    + "doc_key, doc_page, file_sha256, excerpt_hash, created_at, "
                    + "superseded_by_evidence_id";

    private final JdbcTemplate jdbc;

    private final JsonMapper json;

    private final RowMapper<ClaimEvidence> mapper = this::map;

    public JdbcClaimEvidenceRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.json = Objects.requireNonNull(json, "json 不能为 null");
    }

    @Override
    public ClaimEvidence insert(NewEvidence evidence) {
        String sql = "INSERT INTO claim_evidence (user_id, claim_id, claim_family_id, "
                + "resume_version_id, evidence_id, evidence_type, evidence_text, locator, "
                + "statement_source, stated_at, confirmation_log_id, doc_key, doc_page, "
                + "file_sha256, excerpt_hash, superseded_by_evidence_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)";
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(sql, new String[] {"id"});
            ps.setLong(1, evidence.userId());
            ps.setString(2, evidence.claimId());
            ps.setString(3, evidence.claimFamilyId());
            if (evidence.resumeVersionId() == null) {
                ps.setNull(4, java.sql.Types.BIGINT);
            } else {
                ps.setLong(4, evidence.resumeVersionId());
            }
            ps.setString(5, evidence.evidenceId());
            ps.setString(6, evidence.evidenceType().dbValue());
            ps.setString(7, evidence.evidenceText());
            if (evidence.locator() == null) {
                ps.setNull(8, java.sql.Types.VARCHAR);
            } else {
                ps.setString(8, LocatorJson.write(evidence.locator()));
            }
            if (evidence.statementSource() == null) {
                ps.setNull(9, java.sql.Types.VARCHAR);
            } else {
                ps.setString(9, evidence.statementSource().dbValue());
            }
            if (evidence.statedAt() == null) {
                ps.setNull(10, java.sql.Types.TIMESTAMP);
            } else {
                ps.setTimestamp(10, Timestamp.from(evidence.statedAt()));
            }
            if (evidence.confirmationLogId() == null) {
                ps.setNull(11, java.sql.Types.BIGINT);
            } else {
                ps.setLong(11, evidence.confirmationLogId());
            }
            ps.setString(12, evidence.docKey());
            if (evidence.docPage() == null) {
                ps.setNull(13, java.sql.Types.INTEGER);
            } else {
                ps.setInt(13, evidence.docPage());
            }
            ps.setString(14, evidence.fileSha256());
            ps.setString(15, evidence.excerptHash());
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return findByIdAndUserId(id, evidence.userId())
                .orElseThrow(() -> new IllegalStateException("插入后回读 claim_evidence 失败：id=" + id));
    }

    @Override
    public Optional<ClaimEvidence> findByIdAndUserId(long id, long userId) {
        List<ClaimEvidence> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence WHERE id = ? AND user_id = ?",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<ClaimEvidence> findByEvidenceIdAndUserId(String evidenceId, long userId) {
        List<ClaimEvidence> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence "
                        + "WHERE evidence_id = ? AND user_id = ?",
                mapper, evidenceId, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<ClaimEvidence> findByClaim(long userId, String claimId) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence "
                        + "WHERE user_id = ? AND claim_id = ? ORDER BY id",
                mapper, userId, claimId);
    }

    @Override
    public List<ClaimEvidence> findCurrentByClaimIds(long userId, Collection<String> claimIds) {
        if (claimIds == null || claimIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(claimIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(claimIds);
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence WHERE user_id = ? "
                        + "AND superseded_by_evidence_id IS NULL AND claim_id IN ("
                        + placeholders + ") ORDER BY id",
                mapper, args.toArray());
    }

    @Override
    public List<ClaimEvidence> findCurrentByResumeVersion(long userId, long resumeVersionId) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence "
                        + "WHERE user_id = ? AND resume_version_id = ? "
                        + "AND superseded_by_evidence_id IS NULL ORDER BY id",
                mapper, userId, resumeVersionId);
    }

    @Override
    public List<ClaimEvidence> findCurrentByType(long userId, EvidenceType type) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM claim_evidence "
                        + "WHERE user_id = ? AND evidence_type = ? "
                        + "AND superseded_by_evidence_id IS NULL ORDER BY id",
                mapper, userId, type.dbValue());
    }

    @Override
    public boolean hasCurrentEvidence(long userId, String claimId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM claim_evidence WHERE user_id = ? AND claim_id = ? "
                        + "AND superseded_by_evidence_id IS NULL",
                Long.class, userId, claimId);
        return count != null && count > 0;
    }

    @Override
    public int markSuperseded(long userId, String evidenceId, String supersededByEvidenceId) {
        return jdbc.update(
                "UPDATE claim_evidence SET superseded_by_evidence_id = ? "
                        + "WHERE user_id = ? AND evidence_id = ? AND superseded_by_evidence_id IS NULL",
                supersededByEvidenceId, userId, evidenceId);
    }

    private ClaimEvidence map(ResultSet rs, int rowNum) throws SQLException {
        long resumeVersionId = rs.getLong("resume_version_id");
        boolean resumeVersionNull = rs.wasNull();
        long confirmationLogId = rs.getLong("confirmation_log_id");
        boolean confirmationNull = rs.wasNull();
        int docPage = rs.getInt("doc_page");
        boolean docPageNull = rs.wasNull();
        String locatorRaw = rs.getString("locator");
        String statementSource = rs.getString("statement_source");
        Timestamp statedAt = rs.getTimestamp("stated_at");
        return new ClaimEvidence(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("claim_id"),
                rs.getString("claim_family_id"),
                resumeVersionNull ? null : resumeVersionId,
                rs.getString("evidence_id"),
                EvidenceType.fromDbValue(rs.getString("evidence_type")),
                rs.getString("evidence_text"),
                locatorRaw == null ? null : LocatorJson.read(json, locatorRaw),
                statementSource == null ? null : StatementSource.fromDbValue(statementSource),
                statedAt == null ? null : statedAt.toInstant(),
                confirmationNull ? null : confirmationLogId,
                rs.getString("doc_key"),
                docPageNull ? null : docPage,
                rs.getString("file_sha256"),
                rs.getString("excerpt_hash"),
                requireInstant(rs.getTimestamp("created_at")),
                rs.getString("superseded_by_evidence_id"));
    }

    private static Instant requireInstant(Timestamp timestamp) {
        if (timestamp == null) {
            throw new IllegalStateException("数据库中 created_at 不应为 null");
        }
        return timestamp.toInstant();
    }
}

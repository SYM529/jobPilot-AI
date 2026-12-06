package com.jobpilot.application.repository;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * {@code generation_claim_refs}（V17）的 JDBC 适配器（E.7-D 实现，<b>尚未装配</b>）。
 *
 * <p>未装配原因同 {@link JdbcApplicationVersionRepository}：V17 未执行、无数据库可连，
 * 且同一接口已有内存实现——加 Spring 注解会造成注入歧义。本类<b>无任何注解</b>。
 *
 * <h2>与 DDL 的对应（V17）</h2>
 * <pre>
 *   id / user_id / application_version_id / bullet_index INT
 *   claim_id VARCHAR(64) ascii_bin NOT NULL / evidence_id VARCHAR(64) ascii_bin NULL
 *   claim_role ENUM('primary','supporting') / created_at DATETIME
 *   UQ(application_version_id, bullet_index, claim_id)
 * </pre>
 *
 * <h2>一次定格（不可重放）</h2>
 * <p>先查"是否已有引用"，再批量插入；并发重放由唯一键兜底（捕获
 * {@link DuplicateKeyException} → 40909）。两条路径都返回同一业务错误，
 * 使"重复保存引用"在任何交错下都不会产生第二份快照。
 *
 * <p><b>主键分配（E.7-D1 已解决）</b>：入参是 {@link NewRef}（无 id），
 * 本实现逐条 {@code INSERT} 并用 {@link GeneratedKeyHolder} 取数据库生成的主键，
 * 返回的 {@link GenerationClaimRef} 的 id <b>就是落库值</b>——
 * 不维护内存计数器、不做 {@code MAX(id)+1}、冲突时不伪造 id。
 * 业务层已不再有 {@code nextRefId()} 这类预分配入口。
 */
public class JdbcGenerationClaimRefRepository implements GenerationClaimRefRepository {

    public static final String SELECT_COLUMNS =
            "id, user_id, application_version_id, bullet_index, claim_id, evidence_id, "
                    + "claim_role, created_at";

    public static final String COUNT_SQL =
            "SELECT COUNT(*) FROM generation_claim_refs "
                    + "WHERE user_id = ? AND application_version_id = ?";

    public static final String INSERT_SQL =
            "INSERT INTO generation_claim_refs (user_id, application_version_id, bullet_index, "
                    + "claim_id, evidence_id, claim_role, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)";

    public static final String FIND_REFS_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM generation_claim_refs "
                    + "WHERE user_id = ? AND application_version_id = ? "
                    + "ORDER BY bullet_index ASC, id ASC";

    private final JdbcTemplate jdbc;

    private final Clock clock;

    public JdbcGenerationClaimRefRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<GenerationClaimRef> save(
            long userId, long applicationVersionId, List<NewRef> refs) {
        Objects.requireNonNull(refs, "refs 不能为 null");
        Integer existing = jdbc.queryForObject(COUNT_SQL, Integer.class, userId, applicationVersionId);
        if (existing != null && existing > 0) {
            throw new BusinessException(ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED, null);
        }
        Instant now = clock.instant();
        List<GenerationClaimRef> stored = new ArrayList<>();
        for (NewRef ref : refs) {
            try {
                KeyHolder keys = new GeneratedKeyHolder();
                jdbc.update(connection -> {
                    PreparedStatement ps = connection.prepareStatement(INSERT_SQL, new String[] {"id"});
                    ps.setLong(1, userId);
                    ps.setLong(2, applicationVersionId);
                    ps.setInt(3, ref.bulletIndex());
                    ps.setString(4, ref.claimId());
                    ps.setString(5, ref.evidenceId());
                    ps.setString(6, ref.role().dbValue());
                    ps.setTimestamp(7, Timestamp.from(now));
                    return ps;
                }, keys);
                long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
                stored.add(new GenerationClaimRef(id, userId, applicationVersionId,
                        ref.bulletIndex(), ref.claimId(), ref.evidenceId(), ref.role(), now));
            } catch (DuplicateKeyException ex) {
                // 并发重放：唯一键 UQ(version, bullet_index, claim_id) 生效 → 与串行重放同一错误
                throw new BusinessException(ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED, null);
            }
        }
        return List.copyOf(stored);
    }

    @Override
    public List<GenerationClaimRef> findRefs(long userId, long applicationVersionId) {
        return List.copyOf(jdbc.query(FIND_REFS_SQL, (rs, rowNum) -> new GenerationClaimRef(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("application_version_id"),
                rs.getInt("bullet_index"),
                rs.getString("claim_id"),
                rs.getString("evidence_id"),
                GenerationClaimRefRole.fromDbValue(rs.getString("claim_role")),
                rs.getTimestamp("created_at").toInstant()),
                userId, applicationVersionId));
    }

}

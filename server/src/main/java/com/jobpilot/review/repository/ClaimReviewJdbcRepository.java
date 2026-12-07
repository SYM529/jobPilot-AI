package com.jobpilot.review.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;

/**
 * {@code claim_review_tasks} / {@code claim_review_records}（V19）的 JDBC 适配器（E.20-G）。
 *
 * <p><b>本类由 {@code ReviewConfiguration} 以 {@code @Bean} 声明</b>（仅
 * {@code app.persistence.mode=jdbc} 时装配）——作为顶层 Spring Bean，方法上的
 * {@code @Transactional} 会被事务代理生效（与 {@code JdbcApplicationMaterialRepository}
 * javadoc 描述的"内部 new 委托不被代理"不冲突：本类不是任何组合类的内部委托）。
 *
 * <h2>事务与并发（E.20-F-R2 §六设计的落地）</h2>
 * <ul>
 *   <li><b>submit（任务条件更新 + 记录插入）</b>：两条语句在同一
 *       {@code @Transactional} 事务内，任一失败整体回滚——不存在
 *       "任务已推进但历史缺失"的半成品；</li>
 *   <li>条件更新 {@code WHERE id=? AND user_id=? AND revision=?}：
 *       受影响 0 行 = 并发冲突 → empty（服务层重读重试 ≤3 → 40906）；</li>
 *   <li>记录唯一键 {@code uk_record_task_revision (task_id, revision)} 是并发兜底：
 *       即使条件更新竞态通过，第二条 INSERT 也撞唯一键并随事务回滚；</li>
 *   <li>insert 的待复核唯一 {@code uk_review_active}（生成列 + 唯一索引）由数据库兜底：
 *       {@code DuplicateKeyException} 仅当消息含 {@code uk_review_active} 时映射 409 12，
 *       <b>其他唯一键冲突原样抛出</b>——不把无关冲突伪装成"重复任务"。</li>
 * </ul>
 *
 * <h2>租户隔离</h2>
 * <p>每条 SQL 都带 {@code user_id} 条件（静态契约测试锁定）；不存在"只按 taskId 读写"的入口。
 *
 * <h2>状态（如实声明）</h2>
 * <p>V19 已随迁移执行（当前 V22）；真库行为由 {@code JdbcClaimReviewRepositoryTest} 与
 * {@code ClaimReviewServiceJdbcIntegrationTest} 覆盖（需真实 MySQL，未配置时跳过）。
 */
public class ClaimReviewJdbcRepository implements ClaimReviewRepository {

    public static final String TASK_COLUMNS =
            "id, user_id, claim_family_id, referenced_claim_id, referenced_claim_version_no, "
                    + "application_id, application_version_id, material_version_no, status, "
                    + "note, reviewed_by, reviewed_at, revision, created_at, updated_at";

    public static final String RECORD_COLUMNS =
            "id, task_id, user_id, revision, status, note, reviewed_by, created_at";

    public static final String INSERT_TASK_SQL =
            "INSERT INTO claim_review_tasks (user_id, claim_family_id, referenced_claim_id, "
                    + "referenced_claim_version_no, application_id, application_version_id, "
                    + "material_version_no, status, note, reviewed_by, reviewed_at, revision, "
                    + "created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    public static final String FIND_BY_ID_SQL =
            "SELECT " + TASK_COLUMNS + " FROM claim_review_tasks "
                    + "WHERE id = ? AND user_id = ?";

    public static final String FIND_OPEN_SQL =
            "SELECT " + TASK_COLUMNS + " FROM claim_review_tasks "
                    + "WHERE user_id = ? AND application_version_id = ? AND claim_family_id = ? "
                    + "AND status = 'pending' ORDER BY id DESC LIMIT 1";

    public static final String FIND_BY_USER_SQL =
            "SELECT " + TASK_COLUMNS + " FROM claim_review_tasks "
                    + "WHERE user_id = ? %s ORDER BY id DESC LIMIT ? OFFSET ?";

    public static final String COUNT_BY_USER_SQL =
            "SELECT COUNT(*) FROM claim_review_tasks WHERE user_id = ? %s";

    public static final String UPDATE_TASK_IF_REVISION_SQL =
            "UPDATE claim_review_tasks SET status = ?, note = ?, reviewed_by = ?, reviewed_at = ?, "
                    + "revision = ?, updated_at = ? "
                    + "WHERE id = ? AND user_id = ? AND revision = ?";

    public static final String INSERT_RECORD_SQL =
            "INSERT INTO claim_review_records (task_id, user_id, revision, status, note, "
                    + "reviewed_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)";

    public static final String FIND_RECORDS_SQL =
            "SELECT " + RECORD_COLUMNS + " FROM claim_review_records "
                    + "WHERE task_id = ? AND user_id = ? ORDER BY id ASC";

    public static final String COUNT_BY_USER_FAMILY_SQL =
            "SELECT COUNT(*) FROM claim_review_tasks "
                    + "WHERE user_id = ? AND claim_family_id = ? AND status = ?";

    /** 生成列唯一键名：insert 冲突时仅此键映射 409 12，其他唯一键冲突原样抛出。 */
    public static final String ACTIVE_UNIQUE_KEY_NAME = "uk_review_active";

    private static final RowMapper<ClaimReviewTask> TASK_MAPPER = (ResultSet rs, int rowNum) ->
            new ClaimReviewTask(
                    rs.getLong("id"),
                    rs.getLong("user_id"),
                    rs.getString("claim_family_id"),
                    rs.getString("referenced_claim_id"),
                    rs.getInt("referenced_claim_version_no"),
                    rs.getLong("application_id"),
                    rs.getLong("application_version_id"),
                    rs.getInt("material_version_no"),
                    ClaimReviewStatus.fromDbValue(rs.getString("status")),
                    rs.getString("note"),
                    rs.getObject("reviewed_by") == null ? null : rs.getLong("reviewed_by"),
                    rs.getTimestamp("reviewed_at") == null
                            ? null : rs.getTimestamp("reviewed_at").toInstant(),
                    rs.getInt("revision"),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("updated_at").toInstant());

    private static final RowMapper<ClaimReviewRecord> RECORD_MAPPER = (ResultSet rs, int rowNum) ->
            new ClaimReviewRecord(
                    rs.getLong("id"),
                    rs.getLong("task_id"),
                    rs.getLong("user_id"),
                    ClaimReviewStatus.fromDbValue(rs.getString("status")),
                    rs.getInt("revision"),
                    rs.getString("note"),
                    rs.getLong("reviewed_by"),
                    rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    private final Clock clock;

    public ClaimReviewJdbcRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public ClaimReviewTask insert(ClaimReviewTask task) {
        Instant now = clock.instant();
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(INSERT_TASK_SQL,
                        new String[] {"id"});
                ps.setLong(1, task.userId());
                ps.setString(2, task.claimFamilyId());
                ps.setString(3, task.claimId());
                ps.setInt(4, task.claimVersionNo());
                ps.setLong(5, task.applicationId());
                ps.setLong(6, task.applicationVersionId());
                ps.setInt(7, task.materialVersionNo());
                ps.setString(8, task.status().dbValue());
                if (task.note() == null) {
                    ps.setNull(9, Types.VARCHAR);
                } else {
                    ps.setString(9, task.note());
                }
                if (task.reviewedBy() == null) {
                    ps.setNull(10, Types.BIGINT);
                } else {
                    ps.setLong(10, task.reviewedBy());
                }
                if (task.reviewedAt() == null) {
                    ps.setNull(11, Types.TIMESTAMP);
                } else {
                    ps.setTimestamp(11, Timestamp.from(task.reviewedAt()));
                }
                ps.setInt(12, task.revision());
                ps.setTimestamp(13, Timestamp.from(now));
                ps.setTimestamp(14, Timestamp.from(now));
                return ps;
            }, keys);
        } catch (DuplicateKeyException ex) {
            // 仅"待复核唯一"冲突映射为 409 12；其他唯一键冲突（uk_review_user_row 等）
            // 属意外状态，原样抛出，不伪装成重复任务（任务书 §三.C）。
            if (String.valueOf(ex.getMessage()).contains(ACTIVE_UNIQUE_KEY_NAME)) {
                throw new BusinessException(ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN, null);
            }
            throw ex;
        }
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return new ClaimReviewTask(id, task.userId(), task.claimFamilyId(), task.claimId(),
                task.claimVersionNo(), task.applicationId(), task.applicationVersionId(),
                task.materialVersionNo(), task.status(), task.note(), task.reviewedBy(),
                task.reviewedAt(), task.revision(), now, now);
    }

    @Override
    public Optional<ClaimReviewTask> findByIdAndUserId(long taskId, long userId) {
        return jdbc.query(FIND_BY_ID_SQL, TASK_MAPPER, taskId, userId).stream().findFirst();
    }

    @Override
    public Optional<ClaimReviewTask> findOpen(
            long userId, long applicationVersionId, String claimFamilyId) {
        return jdbc.query(FIND_OPEN_SQL, TASK_MAPPER,
                userId, applicationVersionId, claimFamilyId).stream().findFirst();
    }

    @Override
    public List<ClaimReviewTask> findByUserId(
            long userId, ClaimReviewStatus status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        String sql = FIND_BY_USER_SQL.formatted(
                status == null ? "" : " AND status = ?");
        return status == null
                ? jdbc.query(sql, TASK_MAPPER, userId, safeSize, (long) (safePage - 1) * safeSize)
                : jdbc.query(sql, TASK_MAPPER, userId, status.dbValue(),
                        safeSize, (long) (safePage - 1) * safeSize);
    }

    @Override
    public long countByUserId(long userId, ClaimReviewStatus status) {
        String sql = COUNT_BY_USER_SQL.formatted(
                status == null ? "" : " AND status = ?");
        Integer count = status == null
                ? jdbc.queryForObject(sql, Integer.class, userId)
                : jdbc.queryForObject(sql, Integer.class, userId, status.dbValue());
        return count == null ? 0 : count;
    }

    @Override
    public boolean updateIfRevision(ClaimReviewTask task, int expectedRevision) {
        Instant now = clock.instant();
        int affected = jdbc.update(UPDATE_TASK_IF_REVISION_SQL,
                task.status().dbValue(), task.note(),
                task.reviewedBy() == null ? null : task.reviewedBy(),
                task.reviewedAt() == null ? null : Timestamp.from(task.reviewedAt()),
                task.revision(), Timestamp.from(now),
                task.id(), task.userId(), expectedRevision);
        return affected == 1;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Optional<ClaimReviewRecord> submit(
            ClaimReviewTask updated, int expectedRevision, ClaimReviewRecord record) {
        // 与内存实现同一条不变量：record.revision 必须等于提交后的任务 revision。
        if (record.revision() != expectedRevision + 1) {
            throw new IllegalArgumentException(
                    "record.revision(" + record.revision() + ") 必须等于 expectedRevision+1("
                            + (expectedRevision + 1) + ")");
        }
        Instant now = clock.instant();
        // 1) 条件更新任务（revision 乐观锁；0 行 = 并发冲突 → empty，服务层重试）
        int affected = jdbc.update(UPDATE_TASK_IF_REVISION_SQL,
                updated.status().dbValue(), updated.note(),
                updated.reviewedBy() == null ? null : updated.reviewedBy(),
                updated.reviewedAt() == null ? null : Timestamp.from(updated.reviewedAt()),
                updated.revision(), Timestamp.from(now),
                updated.id(), updated.userId(), expectedRevision);
        if (affected != 1) {
            return Optional.empty();
        }
        // 2) 插入历史记录（同一事务；uk_record_task_revision 兜底并发）
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(INSERT_RECORD_SQL,
                    new String[] {"id"});
            ps.setLong(1, record.taskId());
            ps.setLong(2, record.userId());
            ps.setInt(3, record.revision());
            ps.setString(4, record.status().dbValue());
            if (record.note() == null) {
                ps.setNull(5, Types.VARCHAR);
            } else {
                ps.setString(5, record.note());
            }
            ps.setLong(6, record.reviewedBy());
            ps.setTimestamp(7, Timestamp.from(now));
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        ClaimReviewRecord stored = new ClaimReviewRecord(id, record.taskId(), record.userId(),
                record.status(), record.revision(), record.note(), record.reviewedBy(), now);
        return Optional.of(stored);
    }

    @Override
    public List<ClaimReviewRecord> findRecords(long userId, long taskId) {
        return List.copyOf(jdbc.query(FIND_RECORDS_SQL, RECORD_MAPPER, taskId, userId));
    }

    @Override
    public long countByUserIdAndClaimFamily(
            long userId, String claimFamilyId, ClaimReviewStatus status) {
        Integer count = jdbc.queryForObject(COUNT_BY_USER_FAMILY_SQL, Integer.class,
                userId, claimFamilyId, status.dbValue());
        return count == null ? 0 : count;
    }

    /**
     * 测试替身专用（端口约定）；JDBC 实现不提供——误调用即显式失败，
     * 不允许通过清表"重置"真实数据。
     */
    @Override
    public void clear() {
        throw new UnsupportedOperationException(
                "clear() 仅内存测试替身使用；JDBC 实现不提供清空能力");
    }
}

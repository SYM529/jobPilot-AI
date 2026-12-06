package com.jobpilot.resume.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;

/**
 * {@link ResumeRepository} 的 JDBC 生产实现（E.3-A）。
 *
 * <p><b>SQL 与冻结设计的对应</b>：列清单 = ddl-spec §3.4
 * （{@code id, user_id, title, original_file_key, file_type, file_sha256,
 * parse_status, current_version_id, created_at, deleted_at}）。
 * <b>未生成迁移文件</b>：{@code parse_status} 取值与类型仍是【待决】Q-09
 * （见 E.3-A 未实现边界报告）——本实现按候选值绑定字符串，
 * 迁移获批后无需改代码。
 *
 * <p><b>隔离</b>：所有语句都带 {@code user_id} 条件；无按 id 全局查询的路径。
 * 软删除记录（{@code deleted_at IS NOT NULL}）对所有读路径不可见。
 */
@Repository
public class JdbcResumeRepository implements ResumeRepository {

    private static final String SELECT_COLUMNS = "id, user_id, title, original_file_key, file_type, "
            + "file_sha256, parse_status, current_version_id, created_at, deleted_at";

    private final JdbcTemplate jdbc;

    private final RowMapper<Resume> mapper = this::map;

    public JdbcResumeRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public Resume insert(NewResume newResume) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO resumes "
                            + "(user_id, title, original_file_key, file_type, file_sha256, parse_status, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, newResume.userId());
            ps.setString(2, newResume.title());
            ps.setString(3, newResume.originalFileKey());
            ps.setString(4, newResume.fileType().extension());
            ps.setString(5, newResume.fileSha256());
            ps.setString(6, newResume.parseStatus().dbValue());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("resumes 插入后未取回自增主键");
        }
        // 回读：返回数据库写入的真实状态（含 created_at），不返回内存构造值
        return findByIdAndUserId(key.longValue(), newResume.userId())
                .orElseThrow(() -> new IllegalStateException("resumes 插入后回读失败"));
    }

    @Override
    public Optional<Resume> findByIdAndUserId(long id, long userId) {
        requirePositive(id, "id");
        requirePositive(userId, "userId");
        List<Resume> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resumes "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Resume> findByUserId(long userId) {
        requirePositive(userId, "userId");
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resumes "
                        + "WHERE user_id = ? AND deleted_at IS NULL "
                        + "ORDER BY created_at DESC, id DESC",
                mapper, userId);
    }

    @Override
    public void updateParseStatus(long userId, long resumeId, ResumeParseStatus status) {
        jdbc.update("UPDATE resumes SET parse_status = ? WHERE user_id = ? AND id = ?",
                status.dbValue(), userId, resumeId);
    }

    @Override
    public void updateCurrentVersion(long userId, long resumeId, long versionId) {
        jdbc.update("UPDATE resumes SET current_version_id = ? WHERE user_id = ? AND id = ?",
                versionId, userId, resumeId);
    }

    @Override
    public Optional<Resume> findByUserIdAndSha256(long userId, String fileSha256) {
        List<Resume> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resumes "
                        + "WHERE user_id = ? AND file_sha256 = ? AND deleted_at IS NULL",
                mapper, userId, fileSha256);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " 必须为正整数");
        }
    }

    private Resume map(ResultSet rs, int rowNum) throws SQLException {
        Long currentVersionId = rs.getObject("current_version_id") == null
                ? null
                : rs.getLong("current_version_id");
        String fileTypeValue = rs.getString("file_type");
        ResumeFileType fileType = ResumeFileType.fromExtension("x." + fileTypeValue)
                .orElseThrow(() -> new IllegalStateException(
                        "未知的 file_type 库值：" + fileTypeValue));
        return new Resume(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("title"),
                rs.getString("original_file_key"),
                fileType,
                rs.getString("file_sha256"),
                ResumeParseStatus.fromDbValue(rs.getString("parse_status")),
                currentVersionId,
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("deleted_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}

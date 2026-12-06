package com.jobpilot.resume.repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;

import tools.jackson.databind.ObjectMapper;

/**
 * {@link ResumeVersionRepository} 的 JDBC 生产实现（E.3-A）。
 *
 * <p><b>content_json 承载纯文本</b>：第一期只存 {@code {"text": "..."}}；
 * 领域对象只暴露文本，JSON 结构不外泄。将来扩展结构化字段（education/experience 数组）
 * 时在同一 JSON 内加键即可，不改列。
 *
 * <p><b>content_hash</b>：服务端对文本 UTF-8 字节求 SHA-256（不依赖数据库函数，
 * 保证跨环境一致）。
 *
 * <p><b>版本号</b>：{@code MAX(version_no)+1}；并发冲突由
 * {@code UNIQUE(resume_id, version_no)} 兜底（服务层捕获后重试一次）。
 */
@Repository
public class JdbcResumeVersionRepository implements ResumeVersionRepository {

    private static final String SELECT_COLUMNS =
            "id, user_id, resume_id, version_no, content_json, source, content_hash, created_at";

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final RowMapper<ResumeVersion> mapper = this::map;

    public JdbcResumeVersionRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为 null");
    }

    @Override
    public ResumeVersion create(
            long userId, long resumeId, int versionNo, String content, ResumeSource source) {
        Objects.requireNonNull(content, "content 不能为 null");
        String contentJson = objectMapper.writeValueAsString(new ContentPayload(content));
        String hash = sha256Hex(content);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO resume_versions "
                            + "(user_id, resume_id, version_no, content_json, source, content_hash, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setLong(2, resumeId);
            ps.setInt(3, versionNo);
            ps.setString(4, contentJson);
            ps.setString(5, source.dbValue());
            ps.setString(6, hash);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("resume_versions 插入后未取回自增主键");
        }
        return findByIdAndResumeAndUser(key.longValue(), resumeId, userId)
                .orElseThrow(() -> new IllegalStateException("resume_versions 插入后回读失败"));
    }

    @Override
    public Optional<ResumeVersion> findByIdAndResumeAndUser(long id, long resumeId, long userId) {
        List<ResumeVersion> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resume_versions "
                        + "WHERE id = ? AND resume_id = ? AND user_id = ?",
                mapper, id, resumeId, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<ResumeVersion> findByIdAndUser(long id, long userId) {
        List<ResumeVersion> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resume_versions "
                        + "WHERE id = ? AND user_id = ?",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<ResumeVersion> findByResume(long userId, long resumeId) {
        if (userId <= 0 || resumeId <= 0) {
            throw new IllegalArgumentException("userId / resumeId 必须为正整数");
        }
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM resume_versions "
                        + "WHERE user_id = ? AND resume_id = ? ORDER BY version_no ASC",
                mapper, userId, resumeId);
    }

    @Override
    public int nextVersionNo(long userId, long resumeId) {
        Integer next = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) + 1 FROM resume_versions "
                        + "WHERE user_id = ? AND resume_id = ?",
                Integer.class, userId, resumeId);
        return next == null ? 1 : next;
    }

    private ResumeVersion map(ResultSet rs, int rowNum) throws SQLException {
        String contentJson = rs.getString("content_json");
        String text;
        try {
            ContentPayload payload = objectMapper.readValue(contentJson, ContentPayload.class);
            text = payload == null || payload.text() == null ? "" : payload.text();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("content_json 结构损坏（期望 {\"text\": ...}）", ex);
        }
        return new ResumeVersion(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("resume_id"),
                rs.getInt("version_no"),
                text,
                ResumeSource.fromDbValue(rs.getString("source")),
                rs.getString("content_hash"),
                toInstant(rs.getTimestamp("created_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** content_json 的最小结构（第一期）。 */
    record ContentPayload(String text) {
    }

    /** 文本 UTF-8 字节的 SHA-256（小写十六进制）。 */
    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }
}

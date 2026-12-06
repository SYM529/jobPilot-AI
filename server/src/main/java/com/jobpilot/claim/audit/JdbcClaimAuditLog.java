package com.jobpilot.claim.audit;

import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * {@link ClaimAuditLog} 的 JDBC 实现（写 {@code action_logs}）。
 *
 * <p><b>只写必要列</b>：{@code user_id, action, entity_type, entity_id, before_json,
 * after_json, created_at}。{@code ip/user_agent/content_hash} 留空——当前调用链
 * 没有可靠来源，编造一个值比留空更糟（审计的价值在于"记录真实发生过什么"）。
 *
 * <p><b>不记录正文</b>：{@code before_json/after_json} 只放状态与业务 ID，
 * 不放 {@code claim_text} 正文。审计表是长期保留的，简历正文属于敏感个人数据，
 * 不该为了"方便排查"复制一份到这里。
 */
@Repository
public class JdbcClaimAuditLog implements ClaimAuditLog {

    private final JdbcTemplate jdbc;

    public JdbcClaimAuditLog(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public long record(
            long userId, ClaimAuditAction action, long claimRowId,
            String beforeJson, String afterJson) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO action_logs (user_id, action, entity_type, entity_id, "
                            + "before_json, after_json) VALUES (?, ?, 'claim', ?, ?, ?)",
                    new String[] {"id"});
            ps.setLong(1, userId);
            ps.setString(2, action.dbValue());
            ps.setLong(3, claimRowId);
            ps.setString(4, beforeJson);
            ps.setString(5, afterJson);
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
    }
}

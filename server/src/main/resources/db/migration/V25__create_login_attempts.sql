-- ============================================================================
-- V25: login_attempts（P2-4 登录失败限流共享存储 / 多实例一致）
-- ============================================================================
-- 语义（JdbcLoginAttemptLimiter）：
--   1. 每次登录失败写入一行 (limiter_key, failed_at_ms)；
--   2. isBlocked = 统计 failed_at_ms > now - window 的行数 ≥ 阈值（滑动窗口，默认 5 次/5 分钟）；
--   3. reset = 删除该 key 全部行（登录成功清零）；
--   4. 记录失败时先删该 key 过期行；每 64 次写入额外清理一批全局过期行。
--
-- limiter_key = 规范化邮箱 + '|' + 客户端 IP（最大约 254 + 1 + 45 = 300 字符）。
-- 时间用毫秒时间戳（BIGINT），与服务器时区解耦。
--
-- 回滚：移除 login_attempts 表（仅丢失短期限流计数，不影响业务数据）。
-- ============================================================================

CREATE TABLE login_attempts (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    limiter_key  VARCHAR(320) NOT NULL,
    failed_at_ms BIGINT       NOT NULL,
    PRIMARY KEY (id),
    KEY idx_login_attempts_key_time (limiter_key, failed_at_ms),
    KEY idx_login_attempts_time (failed_at_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

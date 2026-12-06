-- ============================================================================
-- V2: 创建 user_sessions 表（E.2-C2-b 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：ADR-002-user-sessions.md §2（Status: Accepted, r3）——该 ADR 是本表的唯一依据。
-- 下表语句与 ADR-002 §2 的 CREATE TABLE 逐字一致（列、类型、字符集、键、外键、ENGINE），
-- 除本注释块外不做任何修改；列级约束的语义解释以 ADR-002 为准。
--
-- 建表顺序：users（V1）→ user_sessions（本文件）（ADR-002 §12 / ddl-spec §8）
--
-- 类型约束（ADR-002 §2）：users.id 为有符号 BIGINT，user_id 与 rotated_from_id 必须同为
-- 有符号 BIGINT；BIGINT UNSIGNED 会导致外键建立失败。
-- ============================================================================

CREATE TABLE user_sessions (
  id                 BIGINT      NOT NULL AUTO_INCREMENT,   -- 与 users.id 同为有符号 BIGINT
  user_id            BIGINT      NOT NULL,                  -- 同 users.id，禁止 UNSIGNED
  family_id          CHAR(36)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  refresh_token_hash CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  token_version      INT         NOT NULL DEFAULT 0,
  family_expires_at  DATETIME    NOT NULL,                  -- family 绝对上限，轮换时继承不变
  issued_at          DATETIME    NOT NULL,
  expires_at         DATETIME    NOT NULL,                  -- 单令牌滑动过期
  last_used_at       DATETIME    NULL,
  rotated_from_id    BIGINT      NULL,
  device_label       VARCHAR(64) NULL,
  user_agent_hash    CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NULL,
  ip_hash            CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NULL,
  revoked_at         DATETIME    NULL,
  revoke_reason      VARCHAR(32) NULL,   -- rotated/logout/reuse_detected/admin
  created_at         DATETIME    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_session_hash    (refresh_token_hash),
  UNIQUE KEY uk_session_scope   (user_id, family_id, id),            -- 供自引用复合外键
  UNIQUE KEY uk_session_version (user_id, family_id, token_version),
  KEY idx_session_user        (user_id, revoked_at),
  KEY idx_session_user_family (user_id, family_id, expires_at),      -- 清理与范围锁定的访问路径
  CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES users(id),
  CONSTRAINT fk_session_prev FOREIGN KEY (user_id, family_id, rotated_from_id)
    REFERENCES user_sessions (user_id, family_id, id)
    ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB;

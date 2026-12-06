package com.jobpilot.auth.session;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;
import com.jobpilot.user.repository.UserRepository;

/**
 * 会话服务（E.2-C2-b）：ADR-002 §5 轮换协议的服务端编排 + 会话创建/撤销。
 *
 * <p><b>事务边界（ADR-002 §9.3）</b>：{@code rotate} 的「锁定读 → 校验 → 原子消费 → 插入新令牌」
 * 必须在<b>同一个事务</b>内完成——拆开会让"消费成功但新令牌未落库"成为可能，
 * 用户下次刷新即 401。任何异常都触发整体回滚；本类<b>不</b>捕获异常后继续执行。
 *
 * <p><b>六分类判定顺序</b>（ADR-002 §6，全部以 {@code db_now} 为基准）：
 * 无记录 → INVALID；已撤销 → 按 reason 分（'rotated' 走 10 秒窗口的并发/重放二分，
 * 其余一律 REVOKED）；过期 → EXPIRED；有效 → 原子消费，affected != 1 属实现偏离，
 * 抛异常回滚（绝不伪造成功）。
 *
 * <p><b>不得做的事</b>：不引入 Redis/黑名单；不缩放 10 秒窗口；不在 ACCESS_TOKEN 侧
 * 添加查库校验；未认知的 {@code revoke_reason} 按 REVOKED 处理（fail-closed）。
 */
public class SessionService {

    /** ADR-002 §6：'rotated' 后的并发宽限窗口，原样保留，不得调整。 */
    public static final Duration CONCURRENT_WINDOW = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final SessionRepository repository;

    /**
     * 用户仓储（E.2-C2-c 增量引入）：轮换时的账号状态检查（C1 契约 A-3 / 测试矩阵 C-08）
     * 需要读取 {@code users.status} 与 {@code deleted_at}。
     * 只做只读查询，不写用户表。
     */
    private final UserRepository userRepository;

    /** 幂等暂存加解密；未配置 rotation 密钥时为 {@code null}（幂等能力关闭）。 */
    private final RefreshTokenCipher cipher;

    public SessionService(SessionRepository repository, UserRepository userRepository) {
        this(repository, userRepository, null);
    }

    public SessionService(
            SessionRepository repository, UserRepository userRepository, RefreshTokenCipher cipher) {
        this.repository = Objects.requireNonNull(repository, "repository 不能为 null");
        this.userRepository = Objects.requireNonNull(userRepository, "userRepository 不能为 null");
        this.cipher = cipher;
    }

    /**
     * 轮换 refresh token。
     *
     * @param presentedRefreshToken 客户端提交的<b>明文</b>令牌；只用一次即丢弃，不落任何存储
     * @return 分类结果；{@code ROTATED} 时携带<b>新的明文令牌</b>（仅内存，供 HTTP 层写 cookie）
     */
    @Transactional(rollbackFor = Exception.class)
    public RotationOutcome rotate(String presentedRefreshToken) {
        return rotate(presentedRefreshToken, null);
    }

    /**
     * 轮换 refresh token（E.22-A-R3e：可选 {@code X-Rotation-Id} 幂等回放）。
     *
     * @param presentedRefreshToken 客户端提交的明文 refresh token
     * @param rawRotationKey        {@code X-Rotation-Id} 原值；缺失/非法格式按无头处理
     */
    @Transactional(rollbackFor = Exception.class)
    public RotationOutcome rotate(String presentedRefreshToken, String rawRotationKey) {
        if (presentedRefreshToken == null || presentedRefreshToken.isBlank()) {
            return RotationOutcome.invalid();
        }

        // 四态判定：absent/malformed → null（malformed 已记 WARN，不记值）
        String rotationKey = RotationKeyHeader.sanitize(rawRotationKey);

        // 服务端按 hash 查找，不信任客户端传入的任何会话 id（ADR-002 §5）
        String hash = RefreshTokens.sha256Hex(presentedRefreshToken);
        var locked = repository.lockByTokenHash(hash);
        if (locked.isEmpty()) {
            // ② 无记录 → TOKEN_INVALID，不撤销任何会话（未知令牌不得误伤他人）
            return RotationOutcome.invalid();
        }

        UserSession session = locked.get().session();
        java.time.Instant dbNow = locked.get().dbNow();

        if (session.isRevoked()) {
            return classifyRevoked(session, dbNow, rotationKey);
        }

        // ③ 有效性校验（全基于 db_now）
        if (!session.expiresAt().isAfter(dbNow) || !session.familyExpiresAt().isAfter(dbNow)) {
            return RotationOutcome.expired(session);
        }

        // ③.5 账号状态检查（E.2-C2-c，C1 契约 A-3 / 测试矩阵 C-08）：
        //   已删除/行缺失 ⇒ 视为无效（401 40103，ADR-004 §2.9），不撤销不误伤；
        //   已停用 ⇒ 422 42202：不签发、不消费本令牌，family 整体撤销（reason=admin）。
        //   必须在原子消费之前判定——消费后再撤销会让"停用后短窗内仍能轮换一次"。
        Optional<User> account = userRepository.findById(session.userId());
        if (account.isEmpty() || account.get().isDeleted()) {
            return RotationOutcome.invalid();
        }
        if (account.get().status() == UserStatus.DISABLED) {
            repository.revokeFamily(session.userId(), session.familyId(), "admin");
            return RotationOutcome.accountDisabled(session);
        }

        // ④ 原子消费：affected 必须 == 1 才签发（⑤）
        int affected = repository.consumeByTokenHash(hash);
        if (affected != 1) {
            // 到这里说明 ③ 与 ④ 之间出现了协议外的状态变化（持有行锁时不该发生）。
            // 绝不按"成功"处理，整体回滚；真实并发场景在 ③ 已被分类拦截。
            throw new IllegalStateException(
                    "轮换原子消费未命中（affected=" + affected + "），事务回滚");
        }

        // ⑥ 插入新令牌：同 user/family，version+1，family_expires_at 原样继承
        String newRefreshToken = RefreshTokens.generate();
        long newId = repository.insertRotation(
                session.userId(), session.familyId(),
                RefreshTokens.sha256Hex(newRefreshToken),
                session.tokenVersion() + 1, session.id(), session.familyExpiresAt());

        // ⑦ 幂等流水：仅当请求头合法且与 family key 匹配时写入；
        //    缺头/格式非法/不匹配/历史 family（hash NULL）都保持既有行为，不写 journal。
        if (rotationKey != null) {
            writeJournalIfMatched(session, hash, rotationKey, newId, newRefreshToken);
        }

        // ⑧ 机会式清理：只删已过期行（V7 已验证与回放互斥）
        repository.deleteExpiredJournal();

        return RotationOutcome.rotated(session.userId(), session.familyId(),
                newRefreshToken, newId, session.tokenVersion() + 1);
    }

    private void writeJournalIfMatched(
            UserSession session, String oldHash, String rotationKey,
            long newSessionId, String newRefreshToken) {
        String keyHash = RefreshTokens.sha256Hex(rotationKey);
        Optional<RefreshFamily> family = repository.findFamily(session.familyId());
        boolean matched = family.isPresent()
                && !family.get().isRevoked()
                && family.get().rotationKeyHash() != null
                && family.get().rotationKeyHash().equals(keyHash);
        if (!matched) {
            if (family.isPresent() && family.get().rotationKeyHash() != null) {
                log.info("rotation_key_mismatch=true");
            }
            return;
        }
        if (cipher == null) {
            // family 有 key 但本实例无密钥表：无法加密 → fail closed（500）
            throw new IllegalStateException("rotation cipher unavailable");
        }
        RefreshTokenCipher.EncryptedSuccessor encrypted = cipher.encrypt(
                newRefreshToken, session.userId(), session.familyId(), oldHash, keyHash);
        try {
            repository.insertJournal(new NewRotationJournalEntry(
                    session.userId(), session.familyId(), oldHash, keyHash,
                    session.id(), newSessionId,
                    encrypted.iv(), encrypted.ciphertext(), encrypted.keyVersion()));
        } catch (DuplicateKeyException ex) {
            // 兜底：另一事务已写入同一逻辑轮换；让当前事务回滚，由 AuthService 重读回放
            throw new RotationJournalConflictException(oldHash, keyHash);
        }
    }

    /**
     * journal 唯一键冲突后的重放（新事务）：按 {@code (old_hash, key_hash)} 读取未过期流水，
     * 解密并返回同一后继。找不到/已过期时抛异常（500），绝不伪造成功。
     */
    @Transactional(rollbackFor = Exception.class)
    public RotationOutcome replayAfterJournalConflict(String oldTokenHash, String rotationKeyHash) {
        if (cipher == null) {
            throw new IllegalStateException("rotation cipher unavailable");
        }
        RotationJournalEntry row = repository.findJournalForReplay(oldTokenHash, rotationKeyHash)
                .orElseThrow(() -> new IllegalStateException("rotation journal replay failed"));
        String plain = cipher.decrypt(
                row.successorIv(), row.successorCt(), row.keyVersion(),
                row.userId(), row.familyId(), row.oldTokenHash(), row.rotationKeyHash());
        int version = repository.findTokenVersion(row.newSessionId())
                .orElseThrow(() -> new IllegalStateException("rotation successor missing"));
        return RotationOutcome.rotated(
                row.userId(), row.familyId(), plain, row.newSessionId(), version);
    }

    /**
     * 登录成功后创建首个会话（family_id = 新 UUID，version = 0）。
     *
     * @return 会话 id 与<b>明文</b> refresh token（只允许流向 HTTP cookie，不落日志）
     */
    @Transactional(rollbackFor = Exception.class)
    public CreatedSession createSession(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        String refreshToken = RefreshTokens.generate();
        String familyId = UUID.randomUUID().toString();
        // V20：family 行必须先于 session 行（同事务）；无密钥时 rotation_key_hash 为 NULL
        String rotationKey = cipher == null ? null : RefreshTokens.generate();
        String rotationKeyHash = rotationKey == null ? null : RefreshTokens.sha256Hex(rotationKey);
        repository.insertFamily(userId, familyId, rotationKeyHash);
        long sessionId = repository.insertInitialSession(
                userId, familyId, RefreshTokens.sha256Hex(refreshToken));
        return new CreatedSession(sessionId, refreshToken, rotationKey);
    }

    /** 单设备登出（幂等：已撤销/不存在都返回 0 行，不报错）。 */
    @Transactional(rollbackFor = Exception.class)
    public int revokeCurrent(long userId, long sessionId) {
        return repository.revokeById(userId, sessionId, "logout");
    }

    /**
     * 按客户端提交的 refresh token 登出当前设备（E.2-C2-c，端点契约 A-4）。
     *
     * <p>幂等契约：token 为空白、无记录、已撤销 ⇒ 一律静默返回（登出的目标是
     * "确保已登出"，不报错）。撤销 SQL 与 ADR-002 §7「单设备退出」逐字一致
     * （{@code WHERE id AND user_id AND revoked_at IS NULL}），绝不动其它用户的行。
     */
    @Transactional(rollbackFor = Exception.class)
    public void logoutByRefreshToken(String presentedRefreshToken) {
        if (presentedRefreshToken == null || presentedRefreshToken.isBlank()) {
            return;
        }
        String hash = RefreshTokens.sha256Hex(presentedRefreshToken);
        Optional<UserSession.Locked> locked = repository.lockByTokenHash(hash);
        if (locked.isEmpty()) {
            return;
        }
        UserSession session = locked.get().session();
        repository.revokeById(session.userId(), session.id(), "logout");
    }

    /** 撤销某用户某 family（复用检测 / 指定设备组）。 */
    @Transactional(rollbackFor = Exception.class)
    public int revokeFamily(long userId, String familyId) {
        return repository.revokeFamily(userId, familyId, "logout");
    }

    /** 全部设备登出：只影响该 userId（其它用户不受影响）。 */
    @Transactional(rollbackFor = Exception.class)
    public int revokeAllForUser(long userId) {
        return repository.revokeAllForUser(userId, "logout");
    }

    // ------------------------------------------------------------------

    /**
     * 已撤销行的分类（ADR-002 §6 的 CONCURRENT/REUSED/REVOKED 三分支）。
     */
    private RotationOutcome classifyRevoked(
            UserSession session, java.time.Instant dbNow, String rotationKey) {
        String reason = session.revokeReason();
        if ("rotated".equals(reason)) {
            // db_now - revoked_at ≤ 10s → 并发刷新／幂等回放；超窗 → 重放（401，撤销 family）
            Duration sinceRevocation = Duration.between(session.revokedAt(), dbNow);
            if (sinceRevocation.compareTo(CONCURRENT_WINDOW) <= 0) {
                return tryReplay(session, dbNow, rotationKey)
                        .orElseGet(() -> RotationOutcome.concurrent(session));
            }
            repository.revokeFamily(session.userId(), session.familyId(), "reuse_detected");
            return RotationOutcome.reused(session);
        }
        // logout / admin / reuse_detected / 未认知原因：一律按 REVOKED（fail-closed），不重复撤销
        return RotationOutcome.revoked(session);
    }

    /**
     * 幂等回放（R3b §2.4 matched 分支）：仅当请求头合法、family 未撤销且 key hash 匹配、
     * journal 未过期时命中；任一不满足即返回 empty，落回既有分类。
     */
    private Optional<RotationOutcome> tryReplay(
            UserSession session, java.time.Instant dbNow, String rotationKey) {
        if (rotationKey == null) {
            return Optional.empty();
        }
        String keyHash = RefreshTokens.sha256Hex(rotationKey);
        Optional<RefreshFamily> familyOpt = repository.findFamily(session.familyId());
        if (familyOpt.isEmpty()) {
            return Optional.empty();
        }
        RefreshFamily family = familyOpt.get();
        if (family.isRevoked() || family.rotationKeyHash() == null) {
            return Optional.empty();
        }
        if (!family.rotationKeyHash().equals(keyHash)) {
            // 不同 key：不进入幂等分支，不撤销 family，退回既有 10s 分类
            log.info("rotation_key_mismatch=true");
            return Optional.empty();
        }
        Optional<RotationJournalEntry> journal = repository.findJournalForReplay(
                session.refreshTokenHash(), keyHash);
        if (journal.isEmpty() || dbNow.isAfter(journal.get().expiresAt())) {
            return Optional.empty();
        }
        if (cipher == null) {
            // family 有 key 但本实例无密钥表：fail closed（500），不得回退为 409/401
            throw new IllegalStateException("rotation cipher unavailable");
        }
        RotationJournalEntry row = journal.get();
        String plain = cipher.decrypt(
                row.successorIv(), row.successorCt(), row.keyVersion(),
                row.userId(), row.familyId(), row.oldTokenHash(), row.rotationKeyHash());
        int version = repository.findTokenVersion(row.newSessionId())
                .orElse(session.tokenVersion() + 1);
        log.info("rotation_replay_hit=true");
        return Optional.of(RotationOutcome.rotated(
                row.userId(), row.familyId(), plain, row.newSessionId(), version));
    }

    /** 登录产出的会话凭据。 */
    public record CreatedSession(long sessionId, String refreshToken, String rotationKey) {

        @Override
        public String toString() {
            // 明文 refresh token / rotationKey 不进日志
            return "CreatedSession{sessionId=" + sessionId
                    + ", refreshToken=<withheld>"
                    + ", rotationKey=" + (rotationKey == null ? "null" : "<withheld>") + "}";
        }
    }
}

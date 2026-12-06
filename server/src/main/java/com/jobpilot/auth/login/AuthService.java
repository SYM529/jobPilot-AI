package com.jobpilot.auth.login;

import java.util.Objects;
import java.util.Optional;

import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.auth.session.RotationJournalConflictException;
import com.jobpilot.auth.session.RotationOutcome;
import com.jobpilot.auth.session.SessionService;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.user.domain.Emails;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;
import com.jobpilot.user.repository.UserRepository;

/**
 * 登录服务（E.2-C2-b）：对持久化层的正式接入，流程顺序为提示词 §三.4 的硬性要求。
 *
 * <p><b>登录顺序（不可调整）</b>：
 * <ol>
 *   <li>按<b>规范化</b>邮箱查询用户（密码哈希先行查询，见下）；</li>
 *   <li>用户不存在 → 对一段真实 Argon2id 编码串执行等量验证后再失败
 *       ——<b>防账户枚举</b>：若"不存在"路径跳过 Argon2 计算，响应耗时的差异
 *       （Argon2 ≈ 数十 ms）会让攻击者用计时法枚举邮箱；</li>
 *   <li>验证 Argon2id 密码；</li>
 *   <li><b>密码正确后</b>才检查账户状态（顺序颠倒会把"任意密码 + 停用账号"变成探测接口）；</li>
 *   <li>已删除 ⇒ 等同不存在（401 {@code 40102}，ADR-004 §2.9：不返回"已注销"这一枚举信号）；
 *       已停用 ⇒ 422 {@code 42202}；</li>
 *   <li>签发 access token + 会话持久化<b>全部成功</b>后才返回登录成功
 *       ——任何一步异常都向上冒泡，绝不返回半成品凭据。</li>
 * </ol>
 *
 * <p><b>fail-closed</b>：本类不在未配置 JWT 密钥时注册为 Bean
 * （{@code AuthConfiguration} 的 {@code @ConditionalOnProperty}），未配置认证即不存在登录能力，
 * 而不是靠默认密钥硬撑。本类也<b>不是</b> HTTP 端点——端点注册待下一阶段授权。
 *
 * <p><b>响应一致性</b>：「用户不存在」「密码错误」「已删除」对外统一为
 * {@code 401 40102 INVALID_CREDENTIALS}（文案"邮箱或密码错误"），与 E.2-C2-a 错误码语义一致。
 */
public class AuthService {

    /**
     * 防枚举计时靶：一段<b>合法但无关</b>的 Argon2id 编码串。
     * 在类首次使用时用当前参数生成一次（约数十毫秒，一次性成本）。
     * 它不是任何真实用户的凭据，攻击者无法用它登录任何账号。
     */
    private static final class DummyHash {
        private static final String VALUE = new Argon2PasswordHasher()
                .hash("jobpilot-timing-normalization-dummy-01");
    }

    private final UserRepository userRepository;

    private final PasswordHasher passwordHasher;

    private final JwtCodec jwtCodec;

    private final SessionService sessionService;

    public AuthService(
            UserRepository userRepository,
            PasswordHasher passwordHasher,
            JwtCodec jwtCodec,
            SessionService sessionService) {
        this.userRepository = Objects.requireNonNull(userRepository, "userRepository 不能为 null");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher 不能为 null");
        this.jwtCodec = Objects.requireNonNull(jwtCodec, "jwtCodec 不能为 null");
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为 null");
    }

    /**
     * 登录。
     *
     * @param rawEmail    原始邮箱输入（内部先 {@code Emails.normalize}）
     * @param rawPassword 原始密码；不做 trim / 归一（密码语义见 {@code PasswordHasher}）
     * @return 登录结果（含 access token 与明文 refresh token，均不进日志）
     * @throws BusinessException 401 {@code 40102}（不存在 / 密码错 / 已删除）
     *                           或 422 {@code 42202}（已停用且密码正确）
     */
    public LoginResult login(String rawEmail, CharSequence rawPassword) {
        Objects.requireNonNull(rawPassword, "rawPassword 不能为 null");
        String email = Emails.normalize(rawEmail);

        // ①/② 按规范化邮箱查询存储的哈希；不存在用户也执行等量 Argon2 验证（防计时枚举）
        Optional<String> storedHash = userRepository.findPasswordHashByEmail(email);
        if (storedHash.isEmpty()) {
            passwordHasher.verify(rawPassword, DummyHash.VALUE);
            throw new BusinessException(ApiErrorCode.INVALID_CREDENTIALS, null);
        }

        // ③ 验证密码（损坏/陌生编码串在 verify 内返回 false，登录失败即可）
        if (!passwordHasher.verify(rawPassword, storedHash.get())) {
            throw new BusinessException(ApiErrorCode.INVALID_CREDENTIALS, null);
        }

        // ④ 密码正确后才检查账户状态
        Optional<User> user = userRepository.findByEmail(email);
        if (user.isEmpty()) {
            // 哈希存在但行不可读 = 数据不一致；对外仍按"凭据错误"处理，不暴露内部状态
            throw new BusinessException(ApiErrorCode.INVALID_CREDENTIALS, null);
        }
        User account = user.get();
        // 删除态优先于停用态：已删除用户的任何状态都不应成为枚举信号（ADR-004 §2.9）
        if (account.isDeleted()) {
            throw new BusinessException(ApiErrorCode.INVALID_CREDENTIALS, null);
        }
        if (account.status() == UserStatus.DISABLED) {
            // ⑤ 停用：既定 422 语义（只有真正输对密码的人才会看到这条）
            throw new BusinessException(ApiErrorCode.ACCOUNT_DISABLED, null);
        }

        // 登录成功后的无感参数升级（ADR-004 §2.5 ⑥）：旧参数哈希立即按新参数重算写回
        if (passwordHasher.needsUpgrade(storedHash.get())) {
            userRepository.updatePasswordHash(account.id(), passwordHasher.hash(rawPassword));
        }

        // ⑥ 签发 + 会话持久化；任一步异常向上冒泡（事务回滚），LoginResult 不会半成品返回
        String accessToken = jwtCodec.issue(account.id());
        SessionService.CreatedSession session = sessionService.createSession(account.id());
        return new LoginResult(
                account.id(), accessToken, jwtCodec.accessTokenTtlSeconds(),
                session.refreshToken(), session.rotationKey());
    }

    /**
     * 轮换 refresh token（E.2-C2-c，端点契约 A-3 的服务层编排）。
     *
     * <p><b>编排而非复制</b>：轮换事务、六分类、10 秒窗口全部在 {@link SessionService}
     * 内完成，本方法只做「分类 → HTTP 语义」的映射并签发新 access token——
     * HTTP 层不接触任何轮换逻辑。
     *
     * <p><b>映射（契约 §3 失败表）</b>：
     * ROTATED → 结果；CONCURRENT_REFRESH → 409 {@code 40901}（family 未撤销，客户端串行重试）；
     * TOKEN_REUSED → 401 {@code 40104}（family 已整体撤销）；
     * EXPIRED / REVOKED / INVALID → 401 {@code 40103}；ACCOUNT_DISABLED → 422 {@code 42202}
     * （family 已撤销，由 {@code SessionService} 在事务内完成）。
     *
     * @param presentedRefreshToken 客户端提交的明文 refresh token（来自 HttpOnly cookie）
     * @return 登录结果形状（新 access token + 新 refresh token；refresh 只在内存流向 cookie）
     * @throws BusinessException 上表中的各失败语义
     */
    public LoginResult refresh(String presentedRefreshToken) {
        return refresh(presentedRefreshToken, null);
    }

    /**
     * 轮换 refresh token（E.22-A-R3e：可选 {@code X-Rotation-Id}）。
     *
     * <p>幂等回放命中时返回与首次轮换<b>相同的 refresh token</b>（新 access token 照常签发）。
     * 唯一键冲突兜底：{@link SessionService#rotate} 回滚后，本方法在新事务中重读 journal 回放；
     * 仍失败则冒泡 500（绝不伪造成功）。
     */
    public LoginResult refresh(String presentedRefreshToken, String rotationKey) {
        RotationOutcome outcome;
        try {
            outcome = sessionService.rotate(presentedRefreshToken, rotationKey);
        } catch (RotationJournalConflictException conflict) {
            outcome = sessionService.replayAfterJournalConflict(
                    conflict.oldTokenHash(), conflict.rotationKeyHash());
        }
        return switch (outcome.classification()) {
            case ROTATED -> new LoginResult(
                    outcome.userId(),
                    jwtCodec.issue(outcome.userId()),
                    jwtCodec.accessTokenTtlSeconds(),
                    outcome.newRefreshToken(),
                    null);
            case ACCOUNT_DISABLED -> throw new BusinessException(ApiErrorCode.ACCOUNT_DISABLED, null);
            case CONCURRENT_REFRESH -> throw new BusinessException(ApiErrorCode.CONCURRENT_REFRESH, null);
            case TOKEN_REUSED -> throw new BusinessException(ApiErrorCode.REFRESH_TOKEN_REUSED, null);
            case TOKEN_EXPIRED, TOKEN_REVOKED, TOKEN_INVALID ->
                    throw new BusinessException(ApiErrorCode.REFRESH_TOKEN_INVALID, null);
        };
    }

    /**
     * 登出当前设备（E.2-C2-c，端点契约 A-4）：幂等——token 空白 / 无记录 / 已撤销都静默完成。
     * 轮换/撤销逻辑全部在 {@link SessionService}，本方法只是登出编排入口。
     */
    public void logout(String presentedRefreshToken) {
        sessionService.logoutByRefreshToken(presentedRefreshToken);
    }

    /**
     * 登出全部设备（端点契约 A-5）：只撤销该 userId 下的会话，其它用户不受影响。
     */
    public void logoutAll(long userId) {
        sessionService.revokeAllForUser(userId);
    }
}

package com.jobpilot.auth.session;

/**
 * journal 唯一键冲突（{@code uk_rotation_idem}）的内部信号。
 *
 * <p>由 {@link SessionService#rotate(String, String)} 在插入流水命中 1062 时抛出，
 * 使当前事务整体回滚；由 {@code AuthService} 捕获后在<b>新事务</b>中重读流水并回放同一后继。
 * 本异常只携带两个 SHA-256 摘要，不含任何明文令牌或 rotationKey。
 */
public class RotationJournalConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String oldTokenHash;

    private final String rotationKeyHash;

    public RotationJournalConflictException(String oldTokenHash, String rotationKeyHash) {
        super("rotation journal conflict");
        this.oldTokenHash = oldTokenHash;
        this.rotationKeyHash = rotationKeyHash;
    }

    public String oldTokenHash() {
        return oldTokenHash;
    }

    public String rotationKeyHash() {
        return rotationKeyHash;
    }
}

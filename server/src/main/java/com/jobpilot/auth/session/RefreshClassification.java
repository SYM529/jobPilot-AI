package com.jobpilot.auth.session;

/**
 * 轮换结果六分类（E.2-C2-b，逐条对应 ADR-002 §6；映射 E.2-C2-a 已定的错误码）。
 *
 * <p><b>family 是否被撤销</b>是本分类的关键安全语义：
 * {@code CONCURRENT_REFRESH} 与 {@code TOKEN_INVALID} <b>不</b>撤销任何会话——
 * 把正常并发误判为攻击会让多标签页用户互相踢下线；把未知令牌当作重放去撤销，
 * 会产生"随机串也能撤销他人会话"的探测面。
 *
 * <p><b>10 秒窗口的性质（ADR-002 §6，原样保留）</b>：它是降低误伤的启发式折中，
 * 不是身份判定机制，双向误判均存在且已接受；不因此引入 Redis / 新表 / 黑名单。
 */
public enum RefreshClassification {

    /** ④ 条件更新 affected=1：正常续期。HTTP 200，业务码 0。 */
    ROTATED,

    /**
     * 10 秒窗口内的再次使用：HTTP 409 {@code 40901}（CONCURRENT_REFRESH）。
     * <b>family 未被撤销</b>，客户端应串行重试一次。
     */
    CONCURRENT_REFRESH,

    /**
     * 超 10 秒的 'rotated' 令牌再使用：HTTP 401 {@code 40104}（REFRESH_TOKEN_REUSED）。
     * <b>family 整体撤销</b>（{@code reuse_detected}）。
     */
    TOKEN_REUSED,

    /** 单令牌或 family 已过期：HTTP 401 {@code 40103}；不撤销。 */
    TOKEN_EXPIRED,

    /** revoke_reason ∈ {logout, admin, reuse_detected} 或未认知的撤销原因：HTTP 401 {@code 40103}；不重复撤销。 */
    TOKEN_REVOKED,

    /** 按哈希无记录：HTTP 401 {@code 40103}；<b>不撤销任何会话</b>（未知令牌不得误伤他人）。 */
    TOKEN_INVALID,

    /**
     * 账号已停用：HTTP 422 {@code 42202}；family 撤销（{@code admin}），<b>不签发、不消费</b>。
     *
     * <p>来源：C1 端点契约 §3 / 测试矩阵 C-08（ADR-002 §6 的六分类之外，
     * 这是<b>账号维度</b>的分支，不是 refresh 令牌维度的分类）。
     */
    ACCOUNT_DISABLED
}

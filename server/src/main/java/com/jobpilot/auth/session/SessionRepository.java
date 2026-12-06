package com.jobpilot.auth.session;

import java.util.Optional;

/**
 * 会话数据访问边界（E.2-C2-b；SQL 形态逐条对应 ADR-002 §5/§7）。
 *
 * <p><b>协议分工</b>：本接口只提供 ADR-002 §5 轮换协议所需的<b>原语</b>
 * （锁定读 / 条件消费 / 插入 / 撤销）；「锁定读 → 校验 → 原子消费 → 插入」的
 * <b>顺序与事务边界由 {@code SessionService} 的单个事务负责</b>，仓储不做协议编排。
 *
 * <p><b>隔离约束（强制，与 {@code UserProfileRepository} 同源）</b>：
 * <ul>
 *   <li>所有撤销方法<b>必须</b>同时带 {@code userId}（与 family/session 限定），禁止跨用户撤销；</li>
 *   <li>按哈希定位是唯一例外（轮换请求只有 cookie，没有用户上下文），
 *       但其结果只服务于该哈希对应的行，不可能触及其他用户。</li>
 * </ul>
 *
 * <p><b>时间基准</b>：判定与写入一律用数据库时间（{@code NOW(3)}）；本接口的方法
 * <b>不接受应用传入的"当前时间"</b>，{@code db_now} 由 {@code lockByTokenHash} 随行返回。
 */
public interface SessionRepository {

    /**
     * 轮换协议 ①：按哈希锁定读取（{@code SELECT … FOR UPDATE}），
     * 附带 {@code NOW(3) AS db_now} 作为全部判定的基准。
     *
     * @param refreshTokenHash 64 字符 SHA-256 hex（非明文）
     * @return 会话行 + db_now；无记录时为 {@link Optional#empty()}（分类 TOKEN_INVALID）
     */
    Optional<UserSession.Locked> lockByTokenHash(String refreshTokenHash);

    /**
     * 轮换协议 ④：原子消费。WHERE 条件含「哈希 + 未撤销 + 未过期 + family 未到期」
     * （ADR-002 §5 ④ 原文）， affected==1 才允许签发新令牌。
     *
     * @return 受影响行数（1 = 消费成功；0 = 条件不满足，调用方必须回滚并分类，不得继续）
     */
    int consumeByTokenHash(String refreshTokenHash);

    /**
     * 轮换协议 ⑥：插入轮换产生的新令牌（同 user、同 family，version+1）。
     *
     * <p>{@code expires_at} 由 SQL 计算：{@code LEAST(NOW(3)+30d, familyExpiresAt)}——
     * 传入的 {@code familyExpiresAt} 必须是<b>从库中读到的继承值</b>，不是应用发明的值。
     *
     * @return 新行的 id
     */
    long insertRotation(
            long userId, String familyId, String refreshTokenHash,
            int nextTokenVersion, long rotatedFromId, java.time.Instant inheritedFamilyExpiresAt);

    /**
     * 登录创建首个会话：{@code token_version=0}、{@code family_expires_at=NOW(3)+90d}、
     * {@code expires_at=NOW(3)+30d}（均由 SQL 计算，ADR-002 §3/§4）。
     *
     * @return 新行的 id
     */
    long insertInitialSession(long userId, String familyId, String refreshTokenHash);

    /**
     * 复用撤销（ADR-002 §7）：撤销该 user + family 下所有未撤销令牌，原因 {@code reuse_detected}。
     *
     * @return 撤销的行数
     */
    int revokeFamily(long userId, String familyId, String reason);

    /**
     * 单设备登出（ADR-002 §7）：{@code WHERE id=:id AND user_id=:uid AND revoked_at IS NULL}。
     *
     * @return 撤销的行数（0 = 已撤销或不存在，幂等）
     */
    int revokeById(long userId, long sessionId, String reason);

    /**
     * 全部设备登出（ADR-002 §7）：按 {@code user_id} 批量，其它用户不受影响。
     *
     * @return 撤销的行数
     */
    int revokeAllForUser(long userId, String reason);

    // ------------------------------------------------------------------
    // E.22-A-R3e：V20 family 与幂等流水
    // ------------------------------------------------------------------

    /**
     * 登录时插入 family 行（必须与 {@link #insertInitialSession} 同一事务，且在它之前）。
     *
     * @param rotationKeyHash {@code SHA-256(rotationKey)}；加密未启用或迁移前为 {@code null}
     */
    void insertFamily(long userId, String familyId, String rotationKeyHash);

    /** 按 family_id 读取 family（用于幂等分支的 key 比对与撤销判定）。 */
    Optional<RefreshFamily> findFamily(String familyId);

    /**
     * 插入一条幂等流水。时间列由数据库计算（{@code created_at=NOW(3)}，
     * {@code expires_at=revoked_at+10s}）。
     *
     * @throws org.springframework.dao.DuplicateKeyException 命中 {@code uk_rotation_idem}
     */
    void insertJournal(NewRotationJournalEntry entry);

    /**
     * 幂等回放读取：按 {@code (old_token_hash, rotation_key_hash)} 且未过期，
     * 使用当前读（{@code FOR SHARE}）。
     */
    Optional<RotationJournalEntry> findJournalForReplay(String oldTokenHash, String rotationKeyHash);

    /** 读取后继 session 的 token_version（回放响应需要版本号）。 */
    Optional<Integer> findTokenVersion(long sessionId);

    /**
     * 机会式清理：删除已过期流水（{@code expires_at < NOW(3)}），最多 200 行。
     *
     * @return 删除行数
     */
    int deleteExpiredJournal();
}

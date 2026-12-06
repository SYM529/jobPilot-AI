package com.jobpilot.claim.service;

import java.util.List;

import com.jobpilot.claim.domain.ClaimIdentityStatus;

/**
 * 事实族身份状态来源（{@code pending_identity} 的唯一查询入口）。
 *
 * <p><b>为什么是端口</b>：冻结设计明确 family 状态"尚未进入 DDL 规格"
 * （system-architecture L327）。本阶段不新增列、不发明表，因此状态由本端口提供；
 * 未来 family 表落地后，只需换一个实现，调用方（准入策略、匹配、生成）全部不动。
 *
 * <p><b>实现必须遵守的两条</b>：
 * <ol>
 *   <li>未知 family 的默认值必须是"已确认"，否则整个事实库默认不可用——
 *       设计只要求"处于身份待定的族被排除"，并未要求"未登记的族被排除"；</li>
 *   <li>不得根据 claimText 的内容、模型置信度或调用参数推断身份——
 *       那是绕过规则（claims-verifier L109 明令禁止）。</li>
 * </ol>
 */
public interface ClaimFamilyIdentityRegistry {

    /**
     * 查询某用户某事实族的身份状态。
     *
     * @param userId        归属用户
     * @param claimFamilyId 逻辑事实 ID
     * @return 身份状态；实现不得返回 null
     */
    ClaimIdentityStatus statusOf(long userId, String claimFamilyId);

    /**
     * 列出该用户当前处于<b>身份待定</b>的事实族（E.13：身份待定工作区）。
     *
     * <p><b>为什么需要它</b>：{@link #statusOf} 只能"给定族问状态"，
     * 无法回答"我有哪些族待定"。工作区如果靠"把列表逐页拉下来在内存里筛"，
     * 结果会随分页变化而不完整——那等于给用户一个会骗人的界面。
     *
     * <p><b>默认实现返回空列表的理由</b>：该接口是端口，未来可能换成数据库实现；
     * 给默认值是为了让"不掌握配置/存储的旧实现"仍能编译。但<b>掌握该信息的实现
     * 必须覆盖</b>，否则工作区会恒为空——这是"静默为空"的风险，已在
     * {@link ConfiguredClaimFamilyIdentityRegistry} 中实现，并由测试守住。
     * 任何实现都<b>不得</b>据此推断或合并族（只列举，不改状态）。
     *
     * @param userId 归属用户（仅影响形如 {@code 42:cf_xxx} 的作用域条目）
     * @return 该用户的待定族 id（去重、保持配置顺序）；无待定时为空列表
     */
    default List<String> pendingFamiliesForUser(long userId) {
        return List.of();
    }
}

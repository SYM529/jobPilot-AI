package com.jobpilot.user.repository;

import java.util.Optional;

import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;

/**
 * 个人资料数据访问边界（E.2-B4；E.2-D2 按 E.2-D1 U-2 裁决改为 <b>upsert</b>）。
 *
 * <p><b>隔离约束（强制，不因 upsert 改变）</b>：
 * <ul>
 *   <li>所有方法<b>必须</b>带 {@code userId}；不提供无用户条件的查询/写入；</li>
 *   <li>{@link #upsert(long, UserProfileDraft)} 的写入范围<b>仅限</b>该 {@code userId}
 *       自己的那一行（1:1，由 {@code uk_profiles_user} 唯一键保证）——
 *       draft 不携带 userId/归属字段，"用 A 的身份写 B 的档案"在结构上不可达；</li>
 *   <li>返回值只能是该 {@code userId} 自己的数据（保存后回读）。</li>
 * </ul>
 *
 * <p><b>upsert 语义（E.2-D1 U-2，正式裁决）</b>：档案不存在则创建，存在则整体替换
 * 内容字段——这是 HTTP PUT 的标准语义，也是 E.2-D1 的裁决结论。
 * 实现必须<b>并发安全</b>：两个请求同时首次建档，最多一个 INSERT 生效，
 * 另一个必须落在"更新自己那行"的分支上，<b>不得返回 500 或创建第二行</b>。
 */
public interface UserProfileRepository {

    /**
     * 按用户查询档案（1:1）。
     *
     * @param userId 归属用户；必须为正
     * @return 档案；用户尚无档案时为 {@link Optional#empty()}
     */
    Optional<UserProfile> findByUserId(long userId);

    /**
     * 原子 upsert：不存在则创建（含 {@code created_at} 由数据库时钟写入），
     * 存在则整体替换内容字段（{@code created_at} 不变）。
     *
     * <p><b>并发安全要求</b>：实现不得采用"先查后写"（应用层判定存在性）——
     * 那在并发首写下有唯一键竞态。必须使用数据库原子语句
     * （如 {@code INSERT ... ON DUPLICATE KEY UPDATE}，其 UPDATE 分支仅命中本 userId 行），
     * 或等价的并发安全机制。
     *
     * <p><b>返回值</b>：保存后<b>回读</b>的持久化状态（含数据库生成的 id 与 created_at）——
     * 调用方不得把未持久化的内存对象当作成功响应返回。
     *
     * @param userId 归属用户（隔离键）；必须为正
     * @param draft  待写入内容（已按领域规则归一）
     * @return 持久化后的档案（回读）
     * @throws IllegalArgumentException 当 {@code userId} 非正
     */
    UserProfile upsert(long userId, UserProfileDraft draft);
}

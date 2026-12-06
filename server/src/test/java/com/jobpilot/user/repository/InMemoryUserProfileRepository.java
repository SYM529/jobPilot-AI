package com.jobpilot.user.repository;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;

/**
 * 个人资料仓库的<b>测试替身</b>（E.2-B4；E.2-D2 随接口改为 upsert 语义）。
 *
 * <p><b>明确声明</b>：
 * <ul>
 *   <li>本类位于<b>测试源码</b>，不会进入生产包；</li>
 *   <li>它<b>不是</b>持久化实现，不提供事务、行级锁、唯一键并发等任何数据库语义——
 *       并发首写的数据库级验证属 {@code JdbcUserProfileRepositoryTest}（无 MySQL 时 BLOCKED）；</li>
 *   <li>它的 upsert 与生产实现的<b>业务语义</b>一致（不存在→创建、存在→内容替换、
 *       回读持久化状态），使 Service/HTTP 层测试覆盖到 U-2 裁决的行为。</li>
 * </ul>
 */
public class InMemoryUserProfileRepository implements UserProfileRepository {

    private final Map<Long, UserProfile> byUserId = new HashMap<>();

    private long nextId = 1;

    @Override
    public Optional<UserProfile> findByUserId(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        return Optional.ofNullable(byUserId.get(userId));
    }

    @Override
    public UserProfile upsert(long userId, UserProfileDraft draft) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        UserProfile existing = byUserId.get(userId);
        UserProfile saved;
        if (existing == null) {
            // 创建：id 自增、createdAt 用固定时钟（替身无数据库时钟）
            saved = new UserProfile(nextId++, userId, draft.headline(), draft.summary(),
                    draft.location(), draft.targetRoles(), draft.workplacePrefs(),
                    java.time.Instant.parse("2026-11-27T00:00:00Z"));
        } else {
            // 替换：id/userId/createdAt 不可变（与生产 ODKU 的 UPDATE 分支一致）
            saved = existing.replace(draft.headline(), draft.summary(), draft.location(),
                    draft.targetRoles(), draft.workplacePrefs());
        }
        byUserId.put(userId, saved);
        return saved;
    }

    /** 测试辅助：直接放置一条档案。 */
    public void seed(UserProfile profile) {
        byUserId.put(profile.userId(), profile);
    }

    /** 测试辅助：清空全部档案（测试间隔离用，避免用例顺序耦合）。 */
    public void clear() {
        byUserId.clear();
        nextId = 1;
    }

    /** 测试辅助：当前档案数量。 */
    public int size() {
        return byUserId.size();
    }
}

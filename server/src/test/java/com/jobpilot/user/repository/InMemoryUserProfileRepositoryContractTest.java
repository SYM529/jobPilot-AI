package com.jobpilot.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.user.domain.UserProfile;

/**
 * {@link InMemoryUserProfileRepository} 对
 * {@link UserProfileRepositoryContract 仓储契约} 的符合性验证。
 *
 * <p><b>再次声明</b>：被测对象是<b>测试替身</b>，不是生产持久化实现。
 * 本测试证明的是"替身符合接口契约"，<b>不能</b>据此宣称持久化已完成——
 * 事务、并发、唯一键冲突、JSON 列编码等数据库语义，替身一律不覆盖。
 */
class InMemoryUserProfileRepositoryContractTest extends UserProfileRepositoryContract {

    @Override
    protected UserProfileRepository newRepository() {
        return new InMemoryUserProfileRepository();
    }

    @Test
    @DisplayName("替身内部：多个用户各一条，条数等于用户数（辅助断言，非契约）")
    void size_equalsUserCount() {
        InMemoryUserProfileRepository repo = new InMemoryUserProfileRepository();

        repo.upsert(7L, new com.jobpilot.user.domain.UserProfileDraft("a", null, null, null, null));
        repo.upsert(8L, new com.jobpilot.user.domain.UserProfileDraft("b", null, null, null, null));
        repo.upsert(7L, new com.jobpilot.user.domain.UserProfileDraft("a2", null, null, null, null));

        assertThat(repo.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("替身内部：seed 放置的数据可被 findByUserId 读到（辅助方法自身可用）")
    void seed_isReadable() {
        InMemoryUserProfileRepository repo = new InMemoryUserProfileRepository();
        repo.seed(new UserProfile(1L, 7L, "seeded", null, null, List.of("x"), null, Instant.now()));

        assertThat(repo.findByUserId(7L).orElseThrow().headline()).isEqualTo("seeded");
    }
}

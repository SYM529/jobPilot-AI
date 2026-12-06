package com.jobpilot.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;

/**
 * {@link UserProfileRepository} 的<b>契约测试基类</b>（E.2-D2 按 U-2 upsert 裁决重写）。
 *
 * <p>这份断言描述"任何实现都必须满足的行为"；内存替身与 JDBC 实现（BLOCKED 时跳过）
 * 共享同一套断言。
 *
 * <p><b>与旧版（save 语义）的差异</b>：upsert 语义下 draft 不携带归属字段，
 * "用 A 的身份写 B 的档案"在接口层面<b>结构上不可达</b>——隔离由此前的
 * "显式拒绝不匹配"变为"写入范围被 userId 参数唯一限定"。本契约相应验证：
 * 写入只影响目标 userId 的行，且其它用户的行不被触碰。
 *
 * <p><b>覆盖五类约束</b>：
 * <ol>
 *   <li><b>隔离</b>：写入/读取都只落在目标 userId 的行；</li>
 *   <li><b>upsert 基数</b>：首次创建、再次替换都不产生第二行（uk_profiles_user）；</li>
 *   <li><b>回读</b>：返回值与再查询一致（持久化状态，不是内存对象）；</li>
 *   <li><b>空值保真</b>：null 往返仍是 null，不被静默转成空串或空数组；</li>
 *   <li><b>参数防御</b>：非正 userId 拒绝。</li>
 * </ol>
 */
abstract class UserProfileRepositoryContract {

    /** 由子类提供被测实现。每次调用应返回一个<b>空</b>仓库。 */
    protected abstract UserProfileRepository newRepository();

    private static UserProfileDraft draftOf(String headline) {
        return new UserProfileDraft(headline, "描述", "重庆",
                List.of("Backend"), List.of("remote"));
    }

    // ------------------------------------------------------------------
    // 一、基本读写
    // ------------------------------------------------------------------

    @Test
    @DisplayName("查询：不存在的用户返回 empty（而非 null 或抛异常）")
    void find_unknownUser_returnsEmpty() {
        UserProfileRepository repo = newRepository();

        assertThat(repo.findByUserId(999L)).isEmpty();
    }

    @Test
    @DisplayName("upsert 首次创建：可读回，字段一致，且获得数据库生成的 id")
    void upsert_firstTime_creates() {
        UserProfileRepository repo = newRepository();

        UserProfile saved = repo.upsert(7L, draftOf("后端工程师"));

        assertThat(saved.headline()).isEqualTo("后端工程师");
        assertThat(saved.userId()).isEqualTo(7L);
        assertThat(saved.id()).isPositive();
        assertThat(saved.createdAt()).isNotNull();

        UserProfile loaded = repo.findByUserId(7L).orElseThrow();
        assertThat(loaded.headline()).isEqualTo("后端工程师");
        assertThat(loaded.targetRoles()).containsExactly("Backend");
    }

    @Test
    @DisplayName("回读语义：返回值与再次查询到的一致（持久化状态，不是内存对象）")
    void upsert_returnsPersistedState() {
        UserProfileRepository repo = newRepository();

        UserProfile returned = repo.upsert(7L, draftOf("架构师"));

        assertThat(repo.findByUserId(7L).orElseThrow().headline())
                .isEqualTo(returned.headline());
        assertThat(repo.findByUserId(7L).orElseThrow().id())
                .isEqualTo(returned.id());
    }

    @Test
    @DisplayName("空值保真：null 字段往返仍是 null（不被转成空串或空数组）")
    void upsert_preservesNulls() {
        UserProfileRepository repo = newRepository();
        UserProfileDraft cleared = new UserProfileDraft(null, null, null, null, null);

        UserProfile saved = repo.upsert(7L, cleared);
        UserProfile loaded = repo.findByUserId(7L).orElseThrow();

        assertThat(saved.headline()).isNull();
        assertThat(loaded.headline()).isNull();
        assertThat(loaded.summary()).isNull();
        assertThat(loaded.location()).isNull();
        assertThat(loaded.targetRoles()).isNull();
        assertThat(loaded.workplacePrefs()).isNull();
    }

    // ------------------------------------------------------------------
    // 二、隔离（本模块最重要的约束）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("隔离：A 的档案对 B 不可见；B 写入不影响 A 的行")
    void upsert_isolatedPerUser() {
        UserProfileRepository repo = newRepository();
        repo.upsert(7L, draftOf("用户7的标题"));
        repo.upsert(8L, draftOf("用户8的标题"));
        repo.upsert(8L, draftOf("用户8改过的标题"));

        assertThat(repo.findByUserId(7L).orElseThrow().headline()).isEqualTo("用户7的标题");
        assertThat(repo.findByUserId(8L).orElseThrow().headline()).isEqualTo("用户8改过的标题");
        assertThat(repo.findByUserId(9L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 三、upsert 基数（1:1，对应 uk_profiles_user）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("1:1：同一 userId 重复 upsert 是替换，不产生第二条档案")
    void upsert_twiceForSameUser_replaces() {
        UserProfileRepository repo = newRepository();
        UserProfile first = repo.upsert(7L, draftOf("第一次"));
        UserProfile second = repo.upsert(7L, draftOf("第二次"));

        assertThat(repo.findByUserId(7L).orElseThrow().headline()).isEqualTo("第二次");
        assertThat(repo.findByUserId(7L).orElseThrow().id()).isEqualTo(first.id());
        assertThat(second.id()).isEqualTo(first.id());
    }

    @Test
    @DisplayName("1:1：替换后可把字段清空，且查询结果反映清空（created_at 语义由实现负责）")
    void upsert_twice_canClearFields() {
        UserProfileRepository repo = newRepository();
        repo.upsert(7L, draftOf("有标题"));
        repo.upsert(7L, new UserProfileDraft(null, null, null, null, null));

        assertThat(repo.findByUserId(7L).orElseThrow().headline()).isNull();
    }

    // ------------------------------------------------------------------
    // 四、参数防御
    // ------------------------------------------------------------------

    @Test
    @DisplayName("非正 userId 拒绝（隔离键不允许缺失或越界）")
    void nonPositiveUserId_isRejected() {
        UserProfileRepository repo = newRepository();

        assertThatThrownBy(() -> repo.findByUserId(0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.upsert(0L, draftOf("x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.upsert(-1L, draftOf("x")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

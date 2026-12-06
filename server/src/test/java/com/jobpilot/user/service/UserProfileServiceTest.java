package com.jobpilot.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.user.api.UserProfileResponse;
import com.jobpilot.user.api.UserProfileUpdateRequest;
import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.repository.InMemoryUserProfileRepository;

/**
 * 个人资料服务测试（E.2-B4 / E.2-B7；E.2-D2 按 E.2-D1 U-2 upsert 裁决更新）。
 *
 * <p>不启动 Spring、不连库：身份由测试内联的 {@link CurrentUserProvider} 提供，
 * 仓储使用<b>测试替身</b> {@link InMemoryUserProfileRepository}。
 *
 * <p>重点验证：
 * <ol>
 *   <li>userId 只来自 Provider，不来自请求；</li>
 *   <li>PUT 整体替换 + upsert（U-2）：存在→替换、不存在→创建；</li>
 *   <li>跨用户读取/写入不可达；</li>
 *   <li>身份不可用时<b>必须失败</b>，不得返回任何数据；仓储故障不得伪装成功。</li>
 * </ol>
 */
class UserProfileServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-26T14:00:00Z");

    private static final long OWNER_ID = 7L;

    private InMemoryUserProfileRepository repository;

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserProfileRepository();
        repository.seed(profileOf(OWNER_ID, "后端工程师"));
    }

    private static UserProfile profileOf(long userId, String headline) {
        return new UserProfile(
                100L + userId, userId, headline, "十年经验", "重庆",
                List.of("Backend"), List.of("remote"), NOW);
    }

    /** 固定返回给定 userId 的 Provider（仅测试用）。 */
    private static CurrentUserProvider providerReturning(long userId) {
        return () -> userId;
    }

    /** 认证能力未装配的 Provider（仅测试用）：恒抛 IdentityUnavailableException，对应 503 语义。 */
    private static CurrentUserProvider unavailableProvider() {
        return () -> {
            throw new IdentityUnavailableException("认证组件未配置（缺少 JWT 签名密钥）");
        };
    }

    /** 仓储写入即抛异常的替身（模拟数据库故障）：验证"故障不得伪装成成功"。 */
    private static class FailingRepository extends InMemoryUserProfileRepository {
        @Override
        public UserProfile upsert(long userId, com.jobpilot.user.domain.UserProfileDraft draft) {
            throw new IllegalStateException("模拟数据库故障");
        }
    }

    private UserProfileService serviceFor(long userId) {
        return new UserProfileService(providerReturning(userId), repository);
    }

    // ------------------------------------------------------------------
    // 读取（GET 语义：不存在 → ProfileNotFoundException → HTTP 404 40402，U-5）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("读取：返回当前用户自己的档案")
    void getCurrentProfile_returnsOwnProfile() {
        UserProfileResponse response = serviceFor(OWNER_ID).getCurrentProfile();

        assertThat(response.headline()).isEqualTo("后端工程师");
        assertThat(response.location()).isEqualTo("重庆");
        assertThat(response.targetRoles()).containsExactly("Backend");
    }

    @Test
    @DisplayName("读取：当前用户无档案时抛 ProfileNotFoundException（HTTP 层映射为 40402，U-5）")
    void getCurrentProfile_missingProfile_throws() {
        UserProfileService service = serviceFor(999L);

        assertThatThrownBy(service::getCurrentProfile)
                .isInstanceOf(UserProfileService.ProfileNotFoundException.class)
                .hasMessage("个人资料不存在");
    }

    @Test
    @DisplayName("隔离：Provider 给出 8 时看不到 7 的档案")
    void getCurrentProfile_cannotReadOtherUsersProfile() {
        UserProfileService service = serviceFor(8L);

        assertThatThrownBy(service::getCurrentProfile)
                .isInstanceOf(UserProfileService.ProfileNotFoundException.class);
    }

    // ------------------------------------------------------------------
    // 更新（E.2-D1 U-2：upsert——存在替换、不存在创建）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("upsert 已存在：PUT 整体替换——未提交的字段被清空，不是保持原值")
    void upsertCurrentProfile_replacesWholeProfile() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest("架构师", null, null, null, null);

        UserProfileResponse response = serviceFor(OWNER_ID).upsertCurrentProfile(request);

        assertThat(response.headline()).isEqualTo("架构师");
        // 与"部分更新"相反：未提交字段被清空
        assertThat(response.summary()).isNull();
        assertThat(response.location()).isNull();
        // U-7：空数组/清空后的列表在响应中呈现 null（不再是 []）
        assertThat(response.targetRoles()).isNull();
        assertThat(response.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("upsert 不存在（U-2 核心）：首次 PUT 直接创建档案——新用户建档死路已解除")
    void upsertCurrentProfile_missingProfile_creates() {
        long freshUserId = 42L;

        UserProfileResponse response = serviceFor(freshUserId).upsertCurrentProfile(
                new UserProfileUpdateRequest("首次建档", "简介", null, List.of("Dev"), null));

        assertThat(response.headline()).isEqualTo("首次建档");
        assertThat(response.targetRoles()).containsExactly("Dev");
        assertThat(response.workplacePrefs()).isNull();
        // 持久化确实发生（不是内存假成功）
        assertThat(repository.findByUserId(freshUserId).orElseThrow().headline())
                .isEqualTo("首次建档");
    }

    @Test
    @DisplayName("upsert 返回持久化状态：与再次读取一致（回读语义）")
    void upsertCurrentProfile_returnsPersistedState() {
        UserProfileResponse response = serviceFor(OWNER_ID).upsertCurrentProfile(
                new UserProfileUpdateRequest("架构师", "新描述", null, null, null));

        UserProfileResponse reloaded = serviceFor(OWNER_ID).getCurrentProfile();
        assertThat(reloaded.headline()).isEqualTo(response.headline());
        assertThat(reloaded.summary()).isEqualTo(response.summary());
    }

    @Test
    @DisplayName("更新：字段可被真正清空（Q-C 的核心修复，upsert 后保持）")
    void upsertCurrentProfile_canClearField() {
        assertThat(serviceFor(OWNER_ID).getCurrentProfile().headline()).isEqualTo("后端工程师");

        serviceFor(OWNER_ID).upsertCurrentProfile(
                new UserProfileUpdateRequest(null, null, null, null, null));

        UserProfileResponse after = serviceFor(OWNER_ID).getCurrentProfile();
        assertThat(after.headline()).isNull();
        assertThat(after.summary()).isNull();
        assertThat(after.location()).isNull();
    }

    @Test
    @DisplayName("更新：清空后可重新填值（清空不是单向破坏）")
    void upsertCurrentProfile_canRefillAfterClear() {
        serviceFor(OWNER_ID).upsertCurrentProfile(
                new UserProfileUpdateRequest(null, null, null, null, null));
        serviceFor(OWNER_ID).upsertCurrentProfile(
                new UserProfileUpdateRequest("架构师", "新描述", "成都", List.of("Arch"), List.of("hybrid")));

        UserProfileResponse after = serviceFor(OWNER_ID).getCurrentProfile();
        assertThat(after.headline()).isEqualTo("架构师");
        assertThat(after.location()).isEqualTo("成都");
        assertThat(after.targetRoles()).containsExactly("Arch");
    }

    @Test
    @DisplayName("隔离：身份为 8 时 upsert 只写 8 自己的行，7 的档案不受影响")
    void upsertCurrentProfile_cannotWriteOtherUsersProfile() {
        UserProfileService service = serviceFor(8L);
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest("用户8的档案", null, null, null, null);

        // upsert 语义：8 没有档案 → 为 8 创建；7 的档案结构上不可达（draft 不携带归属）
        UserProfileResponse response = service.upsertCurrentProfile(request);

        assertThat(response.headline()).isEqualTo("用户8的档案");
        assertThat(repository.findByUserId(8L).orElseThrow().headline()).isEqualTo("用户8的档案");
        // 原档案未被修改
        assertThat(repository.findByUserId(OWNER_ID).orElseThrow().headline())
                .isEqualTo("后端工程师");
        assertThat(repository.size()).isEqualTo(2); // 7 与 8 各一行
    }

    @Test
    @DisplayName("更新：request 为 null 时拒绝（不静默当作空更新）")
    void upsertCurrentProfile_nullRequest_isRejected() {
        UserProfileService service = serviceFor(OWNER_ID);

        assertThatThrownBy(() -> service.upsertCurrentProfile(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("领域上限（U-3/U-4 纵深防御）：非 HTTP 调用方同样被约束")
    void upsertCurrentProfile_domainCaps_enforced() {
        UserProfileService service = serviceFor(OWNER_ID);

        // summary 2001 字符（U-3）
        assertThatThrownBy(() -> service.upsertCurrentProfile(
                new UserProfileUpdateRequest(null, "长".repeat(2001), null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2000");
        // 21 项数组（U-4）
        assertThatThrownBy(() -> service.upsertCurrentProfile(
                new UserProfileUpdateRequest(null, null, null,
                        java.util.stream.IntStream.rangeClosed(1, 21)
                                .mapToObj(i -> "r" + i).toList(), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("20");
        // 101 字符元素（U-4）
        assertThatThrownBy(() -> service.upsertCurrentProfile(
                new UserProfileUpdateRequest(null, null, null,
                        List.of("长".repeat(101)), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("100");
    }

    // ------------------------------------------------------------------
    // 身份边界与故障路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("身份不可用：读取必须失败，不得返回数据")
    void identityUnavailable_getFails() {
        UserProfileService service =
                new UserProfileService(unavailableProvider(), repository);

        assertThatThrownBy(service::getCurrentProfile)
                .isInstanceOf(IdentityUnavailableException.class)
                .hasMessageContaining("认证组件未配置");
    }

    @Test
    @DisplayName("身份不可用：更新必须失败，且仓储零写入")
    void identityUnavailable_updateFailsWithoutWriting() {
        UserProfileService service =
                new UserProfileService(unavailableProvider(), repository);
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest("架构师", null, null, null, null);

        assertThatThrownBy(() -> service.upsertCurrentProfile(request))
                .isInstanceOf(IdentityUnavailableException.class);

        assertThat(repository.findByUserId(OWNER_ID).orElseThrow().headline())
                .isEqualTo("后端工程师");
    }

    @Test
    @DisplayName("数据库故障：异常向上传播，不转换为成功响应（提示词 §4.2.9）")
    void repositoryFailure_propagates_notFakedSuccess() {
        UserProfileService service =
                new UserProfileService(providerReturning(OWNER_ID), new FailingRepository());

        assertThatThrownBy(() -> service.upsertCurrentProfile(
                new UserProfileUpdateRequest("架构师", null, null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模拟数据库故障");
    }
}

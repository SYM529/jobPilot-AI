package com.jobpilot.user.service;

import java.util.Objects;

import org.springframework.stereotype.Service;

import com.jobpilot.user.api.UserProfileResponse;
import com.jobpilot.user.api.UserProfileUpdateRequest;
import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;
import com.jobpilot.user.repository.UserProfileRepository;

/**
 * 个人资料业务服务（E.2-B4）。
 *
 * <p><b>分层约束</b>：
 * <ul>
 *   <li>不依赖任何 HTTP 对象（无 {@code HttpServletRequest}、无 {@code ResponseEntity}）；</li>
 *   <li>不直接操作数据库，只经 {@link UserProfileRepository}；</li>
 *   <li>用户 ID <b>只</b>来自 {@link CurrentUserProvider}，从不来自请求 DTO。</li>
 * </ul>
 *
 * <p><b>本阶段行为</b>：由于 {@link CurrentUserProvider} 的唯一实现恒抛，
 * 本服务的两个方法在运行期都会以 {@link IdentityUnavailableException} 失败。
 * 这是<b>预期</b>行为：在没有可信身份时返回数据，只能靠伪造。
 *
 * <p><b>异常与 HTTP 的映射</b>尚未落地（业务端点未定义，见阶段报告 BLOCKED-2）；
 * 接入端点时必须把 {@link IdentityUnavailableException} 映射为 401/503，
 * 不得映射为 200。
 */
@Service
public class UserProfileService {

    private final CurrentUserProvider currentUserProvider;

    private final UserProfileRepository profileRepository;

    public UserProfileService(
            CurrentUserProvider currentUserProvider, UserProfileRepository profileRepository) {
        this.currentUserProvider = Objects.requireNonNull(currentUserProvider);
        this.profileRepository = Objects.requireNonNull(profileRepository);
    }

    /**
     * 读取当前用户档案。
     *
     * @throws IdentityUnavailableException 身份来源未接入
     * @throws ProfileNotFoundException     当前用户尚无档案
     */
    public UserProfileResponse getCurrentProfile() {
        long userId = currentUserProvider.requireCurrentUserId();
        UserProfile profile = profileRepository.findByUserId(userId)
                .orElseThrow(() -> new ProfileNotFoundException(userId));
        return UserProfileResponse.from(profile);
    }

    /**
     * 整体替换当前用户档案（<b>PUT 整体替换 + upsert</b>，E.2-D1 U-2 正式裁决）。
     *
     * <p>请求体中<b>缺省、显式 {@code null}、空字符串</b>三者都表示"清空该字段"，
     * 见 {@link UserProfile#replace} 与 {@link UserProfileDraft}。列表（含空数组）统一归一
     * 为 {@code null}（U-7：响应呈现 {@code null}）。
     *
     * <p><b>upsert（E.2-D1 U-2，取代本方法原先的 404 语义）</b>：档案不存在则创建。
     * 原先"不擅自创建"的理由（E.2-B1 L1：缺少用户存在性判定与主键生成能力）已被
     * C2-b 的 {@code UserRepository} 与 C4 的生产仓储化解；且当前无任何建档入口，
     * 维持 404 意味着新用户永远无法建档。并发首写由仓储的原子 upsert 保证
     * （见 {@link UserProfileRepository#upsert}），本方法不做应用层存在性判定。
     *
     * <p><b>写入范围</b>：只有 {@link UserProfileDraft} 的 5 个内容字段；
     * {@code email/status/password_hash} 等账号字段不可达（不同的表与仓储）。
     * {@code userId} 不来自请求，因此不存在"改别人档案"的路径。
     *
     * @return 数据库回读的持久化状态（不含未落库的内存修改）
     * @throws IdentityUnavailableException 身份来源未接入
     */
    public UserProfileResponse upsertCurrentProfile(UserProfileUpdateRequest request) {
        Objects.requireNonNull(request, "request 不能为 null");
        long userId = currentUserProvider.requireCurrentUserId();

        // 领域归一 + D1 上限（U-3/U-4）在此完成；DTO 校验已前置拦截超限输入（40001），
        // 这里的领域校验是纵深防御——非 HTTP 调用方同样被约束
        UserProfileDraft draft = new UserProfileDraft(
                request.headline(),
                request.summary(),
                request.location(),
                request.targetRoles(),
                request.workplacePrefs());

        UserProfile saved = profileRepository.upsert(userId, draft);
        return UserProfileResponse.from(saved);
    }

    /** 当前用户尚无档案（GET 语义；upsert 后不会出现）。HTTP 映射：404 40402（U-5）。 */
    public static class ProfileNotFoundException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public ProfileNotFoundException(long userId) {
            // 不把 userId 拼进面向用户的消息：避免通过错误信息枚举用户
            super("个人资料不存在");
        }
    }
}

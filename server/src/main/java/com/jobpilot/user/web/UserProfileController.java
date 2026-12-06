package com.jobpilot.user.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.api.UserProfileResponse;
import com.jobpilot.user.api.UserProfileUpdateRequest;
import com.jobpilot.user.service.UserProfileService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 个人资料端点（E.2-D2，依据 E.2-D1 正式裁决 U-1~U-7）。
 *
 * <p><b>已实现端点</b>（B1 §2 端点清单，U-1 裁决批准）：
 * <ul>
 *   <li>E-1 {@code GET /api/v1/users/me/profile}：读取当前用户档案；
 *       尚无档案 → 404 {@code 40402}（U-5）；</li>
 *   <li>E-2 {@code PUT /api/v1/users/me/profile}：整体替换 + upsert（U-2）；
 *       成功 200 返回<b>数据库回读</b>的持久化状态；无 404 语义。</li>
 * </ul>
 *
 * <p><b>身份边界</b>：userId 只来自 {@code CurrentUserProvider}（守卫拦截器清单已登记本路径）；
 * 请求体不得携带 {@code userId/id} 等归属字段（DTO {@code ignoreUnknown=false} 拒绝未知字段）；
 * 不实现 PATCH/POST/DELETE（B1 明确排除，U-1 未批准其它方法）。
 *
 * <p><b>与 A-6 的关系</b>：本控制器是<b>档案</b>资源（5 内容字段）；
 * {@code MeController} 是<b>账号</b>资源（email/displayName/status/createdAt）。
 * 两者路径、DTO、响应结构互不影响（提示词 §七"不得合并或改变 A-6"）。
 *
 * <p><b>认证未配置</b>：端点恒注册（同 E.2-C5 的 404→503 修复原则），
 * 守卫 Provider 未就绪 → 503 50301，绝不匿名放行。
 */
@RestController
@RequestMapping("/api/v1/users/me/profile")
public class UserProfileController {

    private final UserProfileService profileService;

    public UserProfileController(UserProfileService profileService) {
        this.profileService = profileService;
    }

    /** E-1 读取档案：200；尚无档案 → 404 40402（U-5）。 */
    @GetMapping
    public ApiResponse<UserProfileResponse> getProfile(HttpServletRequest httpRequest) {
        return ApiResponse.ok(
                profileService.getCurrentProfile(),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** E-2 整体替换 + upsert（U-2）：200 + 数据库回读的持久化状态。 */
    @PutMapping
    public ApiResponse<UserProfileResponse> upsertProfile(
            @Valid @RequestBody UserProfileUpdateRequest request,
            HttpServletRequest httpRequest) {
        return ApiResponse.ok(
                profileService.upsertCurrentProfile(request),
                RequestIdFilter.currentRequestId(httpRequest));
    }
}

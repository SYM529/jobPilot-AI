package com.jobpilot.user.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.repository.UserRepository;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前用户身份查询（E.2-C2-c，端点契约 A-6）。
 *
 * <p>这是认证链路的<b>验收锚点</b>：同时证明「令牌可解析（过滤器）→ 身份可注入
 * （SecurityContext / Provider）→ 无请求参数也能取到用户」。userId 只来自已验签的
 * {@code sub}，请求体 / 请求头 / 查询参数全部不参与（E-01/E-02）。
 *
 * <p>受保护判定由 {@code AuthenticationRequiredInterceptor} 完成（fail-closed 三层）；
 * 端点内再次经 {@link CurrentUserProvider} 取身份是同一来源的显式确认，不是重复校验。
 * 行缺失（令牌有效但用户行不可读）按数据不一致处理：统一 401 {@code 40101}，
 * 不暴露内部状态。
 */
@RestController
public class MeController {

    private final CurrentUserProvider currentUserProvider;

    private final UserRepository userRepository;

    public MeController(CurrentUserProvider currentUserProvider, UserRepository userRepository) {
        this.currentUserProvider = currentUserProvider;
        this.userRepository = userRepository;
    }

    /** A-6：{@code GET /api/v1/users/me}，200 返回身份（不含 id）。 */
    @GetMapping("/api/v1/users/me")
    public ResponseEntity<ApiResponse<MeResponse>> me(HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.UNAUTHENTICATED, null));
        return ResponseEntity.ok(ApiResponse.ok(MeResponse.from(user),
                RequestIdFilter.currentRequestId(request)));
    }
}

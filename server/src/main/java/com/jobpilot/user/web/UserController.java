package com.jobpilot.user.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.service.UserRegistrationService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 用户注册端点（E.2-C4，端点契约 A-1：已明确且获批准）。
 *
 * <p>{@code POST /api/v1/users}，公开（无需认证）。注册成功返回 <b>201</b> +
 * {@code {email, displayName, status, createdAt}}——<b>不含 id、不含令牌、不自动登录</b>
 * （契约 A-1 明文：注册与发令牌是两个职责）。客户端随后调用 A-2 登录。
 *
 * <p>失败：40001（字段校验，`data.errors[]`）/ 40002（JSON 语法）/ 40902（邮箱已存在，
 * 由数据库唯一键保障）/ 50301（数据库不可达）/ 50001（未预期）。
 * 响应不含 password_hash、令牌摘要或任何内部信息。
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserRegistrationService registrationService;

    public UserController(UserRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    /** A-1 注册：201 + 用户基本信息（不含 id / 不自动登录）。 */
    @PostMapping
    public ResponseEntity<ApiResponse<MeResponse>> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest) {
        User user = registrationService.register(
                request.email(), request.password(), request.displayName());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(MeResponse.from(user),
                        RequestIdFilter.currentRequestId(httpRequest)));
    }
}

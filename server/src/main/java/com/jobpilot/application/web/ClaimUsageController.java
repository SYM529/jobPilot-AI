package com.jobpilot.application.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.service.MaterialsOverviewService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 事实影响面端点（E.20-C）：{@code GET /api/v1/claims/{claimId}/usages}。
 *
 * <h2>为什么放在 application 模块而不是 claim 模块</h2>
 * <p>这个视图要读"材料版本 + 引用快照"，本质是材料的<b>反向索引</b>。而模块依赖方向是
 * {@code application → claim}（材料引用事实），不是反过来。若把它放进
 * {@code claim.web} + {@code claim.service}，claim 模块就要反向依赖 application 模块，
 * 形成包级循环依赖。因此服务与端点都留在 application 侧，路径仍按资源语义挂在
 * {@code /claims/{claimId}/usages}。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>userId 只来自 {@link CurrentUserProvider}，客户端不可传；</li>
 *   <li>只读：不写状态、不改引用、不触发审批、不生成任何东西；</li>
 *   <li>事实不存在 / 不属于当前用户 / 已软删除 → 一律 404 {@code 40407}（不泄露存在性）；</li>
 *   <li>{@code claimId} 为空白 → 400 {@code 40001}（既有参数校验码，不新增业务错误码）。</li>
 * </ul>
 */
@RestController
public class ClaimUsageController {

    private final MaterialsOverviewService service;

    private final CurrentUserProvider currentUserProvider;

    public ClaimUsageController(
            MaterialsOverviewService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 某条事实被哪些材料引用过（按事实族匹配，含历史版本引用）。
     *
     * <p>返回统计（引用行数 / 涉及版本数 / 涉及申请数 / 当前版本引用数 / 不可读引用数）
     * 与逐条明细；无引用时返回空列表并在 {@code note} 中说明，
     * <b>不</b>伪造"已被使用"。
     */
    @GetMapping("/api/v1/claims/{claimId}/usages")
    public ApiResponse<MaterialsOverviewService.ClaimUsageReport> usages(
            @PathVariable("claimId") String claimId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.claimUsages(userId, claimId),
                RequestIdFilter.currentRequestId(httpRequest));
    }
}

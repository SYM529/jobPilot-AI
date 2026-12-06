package com.jobpilot.application.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.service.MaterialsOverviewService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 求职材料工作区只读端点（E.15）。
 *
 * <p><b>为什么单独一个 Controller</b>：三个端点都是只读聚合，不改动
 * {@link ApplicationController} 的既有构造契约（其端点测试 Fixture 保持稳定），
 * 也不触碰任何写路径（生成 / 编辑 / 审批 / 消费）的语义。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>userId 只来自 {@link CurrentUserProvider}，客户端不可传；</li>
 *   <li>全部只读，不写状态、不批准、不投递、不发送任何消息；</li>
 *   <li>跨用户申请统一 404（不泄露存在性）；版本不存在由仓储抛 40410；</li>
 *   <li>{@code /materials/overview} 的 status 过滤与 {@code GET /applications}
 *       同一口径；非法值映射既有 {@code INVALID_ARGUMENT}。</li>
 * </ul>
 */
@RestController
public class MaterialsController {

    private final MaterialsOverviewService service;

    private final CurrentUserProvider currentUserProvider;

    public MaterialsController(
            MaterialsOverviewService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 材料工作区列表（E15-2）：职位名称 / 公司 / 各材料类型当前版本号 /
     * 当前版本审批状态 / 最近版本时间。
     *
     * <p>字段取不到一律为 {@code null}（或空列表），不编造、不伪装成已批准。
     */
    @GetMapping("/api/v1/materials/overview")
    public ApiResponse<List<MaterialsOverviewService.MaterialOverview>> overview(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(name = "status", required = false) String status,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationStatus statusFilter = parseStatus(status);
        return ApiResponse.ok(
                service.overview(userId, statusFilter, page, pageSize),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 服务端当前版本指针（E15-4）：前端据此判定"当前版本"，不得自行按最大
     * versionNo 推断。与审批的 42210 判定口径同源。
     */
    @GetMapping("/api/v1/applications/{applicationId}/current-versions")
    public ApiResponse<List<MaterialsOverviewService.CurrentVersionPointer>> currentVersions(
            @PathVariable("applicationId") long applicationId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.currentVersions(userId, applicationId),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 材料版本引用追溯（E15-6）：版本自己的引用快照 + 事实原文 / 验证状态 /
     * 来源类型 / 证据定位；历史版本读历史引用，不拿当前 Claim 集合替代。
     *
     * <p>定位失败的真实原因由前端按需调用 E.13
     * {@code GET /api/v1/claims/evidence/{id}/location} 获取；本端点不猜测、不伪造。
     */
    @GetMapping("/api/v1/applications/{applicationId}/versions/{versionId}/trace")
    public ApiResponse<MaterialsOverviewService.MaterialTrace> trace(
            @PathVariable("applicationId") long applicationId,
            @PathVariable("versionId") long versionId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.trace(userId, applicationId, versionId),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 材料版本对比（E.20-A）：正文行级差异 + 引用集合差异。
     *
     * <p><b>为什么只读</b>：审批绑定 {@code content_hash}，用户批准前需要看清
     * "这一版相对上一版改了什么"。本端点只读取既有不可变版本，不写状态、不改版本、
     * 不触发审批，因此不改变任何既有写路径语义。
     *
     * <p><b>基准解析</b>：{@code baseVersionId} 省略时取同类型上一版；再没有则返回
     * {@code base=null} + {@code note}，<b>不</b>把整篇正文当作新增。
     *
     * <p><b>错误口径</b>：申请跨用户 404 {@code 40409}（不泄露存在性）；版本不存在
     * {@code 40410}；与自身对比、跨材料类型对比 → 既有 {@code 40001 INVALID_ARGUMENT}，
     * 不新增业务错误码。
     */
    @GetMapping("/api/v1/applications/{applicationId}/versions/{versionId}/diff")
    public ApiResponse<MaterialsOverviewService.MaterialDiff> diff(
            @PathVariable("applicationId") long applicationId,
            @PathVariable("versionId") long versionId,
            @RequestParam(name = "baseVersionId", required = false) Long baseVersionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        if (baseVersionId != null && baseVersionId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "baseVersionId 必须为正整数");
        }
        return ApiResponse.ok(
                service.diff(userId, applicationId, versionId, baseVersionId),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static ApplicationStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ApplicationStatus.fromDbValue(raw);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        }
    }
}

package com.jobpilot.approval.web;

import java.time.Instant;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.service.ApprovalService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 人工审批 API（E.6-C）。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>userId 只来自 {@link CurrentUserProvider}（认证上下文），不接受客户端传入；</li>
 *   <li><b>无自动批准入口</b>：只有 {@code POST .../approvals}（用户主动提交）产生 APPROVED；</li>
 *   <li><b>无执行入口</b>：本控制器不投递、不发送、不改 application 生命周期；
 *       {@code consume} 仅供后续执行流程调用（当前无调用方），并明确标注
 *       "批准 ≠ 已投递"；</li>
 *   <li><b>可靠性标注</b>：随 {@code app.persistence.mode} 如实变化——
 *       内存模式为 {@code persistence=in_memory / reliable=false}，
 *       JDBC 模式为 {@code persistence=database / reliable=true}；
 *       任何模式下都明确"批准 ≠ 已投递"。</li>
 * </ul>
 */
@RestController
public class ApprovalController {

    private final ApprovalService approvalService;

    private final CurrentUserProvider currentUserProvider;

    private final ApprovalReliability reliability;

    public ApprovalController(
            ApprovalService approvalService,
            CurrentUserProvider currentUserProvider,
            @Value("${app.persistence.mode:memory}") String persistenceMode) {
        this.approvalService = approvalService;
        this.currentUserProvider = currentUserProvider;
        this.reliability = ApprovalReliability.forMode(persistenceMode);
    }

    /** 用户主动批准某材料版本。 */
    @PostMapping("/api/v1/applications/{applicationId}/approvals")
    public ApiResponse<ApprovalView> approve(
            @PathVariable("applicationId") long applicationId,
            @Valid @RequestBody ApproveRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Approval approval = approvalService.approve(
                userId, applicationId,
                new ApprovalService.ApproveCommand(request.versionId(), request.expiresAt()));
        return ApiResponse.ok(ApprovalView.from(approval, reliability),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 某申请的审批列表（新→旧）。 */
    @GetMapping("/api/v1/applications/{applicationId}/approvals")
    public ApiResponse<List<ApprovalView>> list(
            @PathVariable("applicationId") long applicationId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<ApprovalView> items = approvalService.listForApplication(userId, applicationId)
                .stream().map(item -> ApprovalView.from(item, reliability)).toList();
        return ApiResponse.ok(items, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 单条审批详情。 */
    @GetMapping("/api/v1/approvals/{approvalId}")
    public ApiResponse<ApprovalView> detail(
            @PathVariable("approvalId") long approvalId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                ApprovalView.from(approvalService.detail(userId, approvalId), reliability),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 审计轨迹（完整留痕）。 */
    @GetMapping("/api/v1/approvals/{approvalId}/audit")
    public ApiResponse<List<AuditEntryView>> audit(
            @PathVariable("approvalId") long approvalId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<AuditEntryView> entries = approvalService.auditTrail(userId, approvalId)
                .stream().map(AuditEntryView::from).toList();
        return ApiResponse.ok(entries, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 用户撤销审批。 */
    @PostMapping("/api/v1/approvals/{approvalId}/void")
    public ApiResponse<ApprovalView> voidApproval(
            @PathVariable("approvalId") long approvalId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                ApprovalView.from(approvalService.voidApproval(userId, approvalId), reliability),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 单次消费审批（供后续执行流程使用；<b>本阶段无投递/发送能力</b>）。
     *
     * <p>必须回传审批时绑定的 versionId + contentHash——内容变更后旧审批在此被拒绝。
     */
    @PostMapping("/api/v1/approvals/{approvalId}/consume")
    public ApiResponse<ApprovalView> consume(
            @PathVariable("approvalId") long approvalId,
            @Valid @RequestBody ConsumeRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Approval approval = approvalService.consume(userId, approvalId,
                new ApprovalService.ConsumeCommand(request.versionId(), request.contentHash()));
        return ApiResponse.ok(ApprovalView.from(approval, reliability),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    // ------------------------------------------------------------------
    // DTO
    // ------------------------------------------------------------------

    /** 批准请求（哈希不由客户端提供——取服务端版本记录）。 */
    public record ApproveRequest(
            @NotNull(message = "缺少材料版本") Long versionId,
            Instant expiresAt) {
    }

    /** 消费请求（必须与审批绑定的版本与哈希一致）。 */
    public record ConsumeRequest(
            @NotNull(message = "缺少材料版本") Long versionId,
            @NotBlank(message = "缺少内容哈希")
            @Size(min = 64, max = 64, message = "内容哈希必须是 64 位十六进制")
            String contentHash) {
    }

    /** 审批视图（可靠性标注随存储模式变化；任何模式都明确批准 ≠ 已投递）。 */
    public record ApprovalView(
            long id,
            long applicationId,
            long applicationVersionId,
            String contentType,
            int versionNo,
            String contentHash,
            String status,
            String approvedAt,
            String consumedAt,
            String expiresAt,
            String createdAt,
            String persistence,
            boolean reliable,
            String notice) {

        static ApprovalView from(Approval approval, ApprovalReliability reliability) {
            return new ApprovalView(
                    approval.id(), approval.applicationId(), approval.applicationVersionId(),
                    approval.contentType().dbValue(), approval.versionNo(), approval.contentHash(),
                    approval.status().dbValue(),
                    approval.approvedAt().toString(),
                    approval.consumedAt() == null ? null : approval.consumedAt().toString(),
                    approval.expiresAt() == null ? null : approval.expiresAt().toString(),
                    approval.createdAt().toString(),
                    reliability.persistence(),
                    reliability.reliable(),
                    reliability.notice());
        }
    }

    /** 审计条目视图。 */
    public record AuditEntryView(
            long sequence,
            String action,
            String entityType,
            long entityId,
            String contentHash,
            String at,
            String reason) {

        static AuditEntryView from(ApprovalAuditRepository.Entry entry) {
            return new AuditEntryView(entry.sequence(), entry.action(), entry.entityType(),
                    entry.entityId(), entry.contentHash(), entry.at().toString(), entry.reason());
        }
    }
}

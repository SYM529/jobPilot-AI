package com.jobpilot.claim.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 事实批量审核服务（E.5-E）。
 *
 * <h2>实现边界（提示词硬约束）</h2>
 * <ul>
 *   <li><b>不重写状态机</b>：逐条调用 {@link ClaimService#confirm}/{@link #reject}
 *       ——审计、证据、CAS 语义与单条完全一致；本类是<b>独立 Bean</b>，
 *       经 Spring 代理调用，每条各自持有事务；</li>
 *   <li><b>逐条隔离与校验</b>：每条 Claim 独立做存在性（40407）、
 *       身份待定（42204）、状态冲突（40906）检查；单条失败不影响其他条目；</li>
 *   <li><b>过期版本防护（双层）</b>：前置检查（目标非族内最新版本即快速失败，
 *       {@code superseded_by_new_version}）<b>不是</b>并发安全的依据——真正的
 *       保证在 {@code ClaimRepository.compareAndSetStatusIfLatestVersion}：
 *       状态条件与最新版本条件在同一条原子 UPDATE 内判定，封闭
 *       "检查后、写入前出现新版本"的竞态窗口（E.5-E1）。前置检查只是
 *       尽早给出可读的错误信息；</li>
 *   <li><b>部分成功如实反馈</b>：结果逐条列出成功/失败及原因；
 *       失败条目保持原状态，可重新处理；</li>
 *   <li><b>重复请求防护</b>：同一请求内重复 claimId 去重；已确认的条目再确认
 *       会得到 40906 失败项（CAS），不产生重复确认记录。</li>
 * </ul>
 */
public class ClaimBatchReviewService {

    /** 单次批量上限（防止一次请求拖垮状态机与审计）。 */
    public static final int MAX_BATCH_SIZE = 50;

    /** 审核动作。 */
    public enum Action {
        CONFIRM, REJECT
    }

    private final ClaimService claimService;

    public ClaimBatchReviewService(ClaimService claimService) {
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
    }

    /**
     * 批量审核。
     *
     * @return 逐条结果（requested = 去重后的条数）
     * @throws BusinessException 400 40001 列表为空或超上限
     */
    public BatchResult review(long userId, Action action, List<String> claimIds) {
        if (action == null) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "审核动作不能为空");
        }
        // 去重保序：同一请求内重复 id 只处理一次（重复确认防护的第一层）
        Map<String, Boolean> unique = new LinkedHashMap<>();
        for (String id : claimIds == null ? List.<String>of() : claimIds) {
            if (id == null || id.isBlank()) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "claimId 不能为空白");
            }
            unique.putIfAbsent(id.trim(), Boolean.TRUE);
        }
        if (unique.isEmpty()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "claimIds 不能为空");
        }
        if (unique.size() > MAX_BATCH_SIZE) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "单次批量审核不能超过 " + MAX_BATCH_SIZE + " 条");
        }

        List<Item> results = new ArrayList<>();
        int succeeded = 0;
        for (String claimId : unique.keySet()) {
            Item item = reviewOne(userId, action, claimId);
            if (item.success()) {
                succeeded++;
            }
            results.add(item);
        }
        return new BatchResult(action, results.size(), succeeded,
                results.size() - succeeded, List.copyOf(results));
    }

    /** 单条处理：所有失败都收敛为失败项，不抛出、不中断批次。 */
    private Item reviewOne(long userId, Action action, String claimId) {
        try {
            Optional<Claim> claim = claimService.find(userId, claimId);
            if (claim.isEmpty() || claim.get().isDeleted()) {
                return Item.failed(claimId, ApiErrorCode.CLAIM_NOT_FOUND.code(), null);
            }
            // 过期版本防护：目标必须是族内最新版本
            List<Claim> versions = claimService.detail(userId, claimId).versions();
            int latestVersionNo = versions.stream()
                    .mapToInt(Claim::versionNo).max().orElse(claim.get().versionNo());
            if (claim.get().versionNo() < latestVersionNo) {
                return Item.failed(claimId, ApiErrorCode.CLAIM_STATE_CONFLICT.code(),
                        "superseded_by_new_version");
            }
            Claim updated = action == Action.CONFIRM
                    ? claimService.confirm(userId, claimId)
                    : claimService.reject(userId, claimId);
            return new Item(claimId, true, null, null, updated.verificationStatus().dbValue());
        } catch (BusinessException ex) {
            // 逐条失败：身份待定 42204 / 状态冲突 40906 / 无证据 42203 等，如实记录
            return Item.failed(claimId, ex.errorCode().code(), ex.getMessage());
        }
    }

    /** 逐条结果。 */
    public record Item(
            String claimId,
            boolean success,
            Integer errorCode,
            String message,
            String verificationStatus) {

        static Item failed(String claimId, int errorCode, String message) {
            return new Item(claimId, false, errorCode, message, null);
        }
    }

    /** 批量结果（部分成功如实呈现，不把失败包装成成功）。 */
    public record BatchResult(
            Action action,
            int requested,
            int succeeded,
            int failed,
            List<Item> results) {
    }
}

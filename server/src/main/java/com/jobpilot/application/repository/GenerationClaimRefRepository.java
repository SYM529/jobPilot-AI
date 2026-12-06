package com.jobpilot.application.repository;

import java.util.List;
import java.util.Objects;

import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;

/**
 * 生成引用快照仓储端口（E.7-D 引入；E.7-D1 改为"保存并返回真实主键"语义）。
 *
 * <h2>契约</h2>
 * <ul>
 *   <li><b>一次定格</b>：{@link #save} 对同一 {@code applicationVersionId} 只允许成功一次，
 *       重放抛 40909（{@code GENERATION_REFS_ALREADY_RECORDED}）；</li>
 *   <li><b>主键由仓储分配</b>：调用方只提供业务字段（{@link NewRef}，<b>没有 id 组件</b>），
 *       返回的对象才是含真实主键的 {@link GenerationClaimRef}——内存实现用进程内序列，
 *       JDBC 实现用数据库自增（generated key）。这样"JDBC 无法预分配 id"的结构性缺口消失，
 *       且业务层不再有任何"自己编主键"的入口；</li>
 *   <li><b>只读追溯</b>：{@link #findRefs} 原样返回保存时快照，<b>不得</b>动态解析
 *       Claim 最新内容——否则历史材料会被后续事实修改污染；</li>
 *   <li><b>租户隔离</b>：查询同时要求 {@code userId}（V17 复合外键把"用户 + 版本 + 事实"绑定）。</li>
 * </ul>
 *
 * <p>实现：{@code app.persistence.mode=memory} 时为 {@code ApplicationMaterialStore}；
 * {@code jdbc} 时为 {@link JdbcGenerationClaimRefRepository}（V17，重启保留）。
 */
public interface GenerationClaimRefRepository {

    /**
     * 待保存的引用（<b>无 id</b>）：主键由仓储/数据库生成，业务层不得指定。
     *
     * @param bulletIndex 材料中的事实槽位序号（从 0 起）
     * @param claimId     Claim <b>版本级</b>业务 ID（不得是 family ID）
     * @param evidenceId  证据业务 ID；陈述类证据无锚点时为 null（V17 允许 NULL）
     * @param role        primary / supporting
     */
    record NewRef(int bulletIndex, String claimId, String evidenceId,
                  GenerationClaimRefRole role) {

        public NewRef {
            if (bulletIndex < 0) {
                throw new IllegalArgumentException("bulletIndex 不能为负");
            }
            if (claimId == null || claimId.isBlank()) {
                throw new IllegalArgumentException("claimId 不能为空白");
            }
            Objects.requireNonNull(role, "role 不能为 null");
        }
    }

    /**
     * 保存引用快照（一次性），返回<b>含数据库/序列真实主键</b>的记录。
     *
     * @throws com.jobpilot.common.exception.BusinessException 已存在引用时 40909
     */
    List<GenerationClaimRef> save(
            long userId, long applicationVersionId, List<NewRef> refs);

    /** 某版本的引用快照（原样返回）。 */
    List<GenerationClaimRef> findRefs(long userId, long applicationVersionId);
}

package com.jobpilot.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationVersionRepository;
import com.jobpilot.common.exception.BusinessException;

/**
 * 材料版本与事实引用仓储的<b>内存实现</b>（E.6-A 起承载；E.7-D 抽出端口后作为临时适配）。
 *
 * <p><b>非持久化（如实声明）</b>：本实现把版本与引用保存在进程内 Map，
 * <b>重启即丢失</b>。它现在只用于业务逻辑与回归验证；JDBC 适配器
 * （{@code JdbcApplicationVersionRepository} / {@code JdbcGenerationClaimRefRepository}）
 * 已实现但<b>未装配</b>——需先执行 V16/V17 迁移、完成联调验证后才可切换。
 * 在切换并验证之前，前端与服务<b>不得</b>把材料历史描述为持久化。
 *
 * <h2>并发语义</h2>
 * <p>追加版本在 {@code synchronized} 内完成"取最大版本号 + 写入"，
 * 同一申请同一 kind 的并发修改不会产生两个相同版本号
 * （对应冻结 UQ(application_id, kind, version_no) 的内存等价物）。
 * <b>该保证仅限当前 JVM</b>，不冒充跨实例安全。
 *
 * <h2>容量上限（E.10-C / N-9）</h2>
 * <p>每个 {@code (application, kind)} 最多
 * {@value com.jobpilot.application.repository.ApplicationVersionRepository#MAX_VERSIONS_PER_KIND}
 * 个版本；达到上限后<b>拒绝新增</b>（42211），不再静默删除最旧版本。
 * 历史一旦写入就不会被本类删除（{@link #removeVersion} 只服务生成失败补偿，且只作用于指定 versionId）。
 *
 * <p><b>锁粒度（如实说明）</b>：本类所有写操作都在<b>方法级 {@code synchronized}</b> 内，
 * 即同一 Store 实例上的写操作跨 application 串行。选择粗锁而非"每 application 一把锁"的原因：
 * ① 本类共享 {@code versionSequence} / {@code refSequence} 两个全局序列，细粒度锁仍需对序列加锁；
 * ② 每应用锁对象需要淘汰策略，否则随申请数无限增长（易引入生命周期缺陷）；
 * ③ 内存模式本身是单实例开发态（重启丢失），写并发极低。
 * 若未来内存模式承载真实并发或切换为持久化的进程内缓存，应改为分段/每申请锁并配套淘汰。
 */
public class ApplicationMaterialStore implements ApplicationMaterialRepository {

    /**
     * 材料版本上限（E.10-C / N-9：<b>每个 application × 每个 kind</b> 各 50 个）。
     *
     * <p>保留此公开常量是为了兼容既有测试与调用点；权威定义在
     * {@link com.jobpilot.application.repository.ApplicationVersionRepository#MAX_VERSIONS_PER_KIND}，
     * 两条持久化实现共用同一数字，避免漂移。
     */
    public static final int MAX_VERSIONS_PER_APPLICATION =
            ApplicationVersionRepository.MAX_VERSIONS_PER_KIND;

    /** 材料正文长度上限（Store 层防御；与 ApplicationService.MAX_CONTENT_LENGTH 一致）。 */
    public static final int MAX_CONTENT_LENGTH = 200_000;

    private final Clock clock;

    /** applicationId → (versionId → version)。 */
    private final Map<Long, Map<Long, ApplicationVersion>> versionsByApplication =
            new LinkedHashMap<>();

    /** versionId → refs（引用快照；一次定格后不可改写）。 */
    private final Map<Long, List<GenerationClaimRef>> refsByVersion = new LinkedHashMap<>();

    private long versionSequence = 0;

    private long refSequence = 0;

    public ApplicationMaterialStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    /**
     * 追加新版本（versionNo 按 (applicationId, kind) 独立递增）。
     *
     * <p><b>失败不消耗版本号</b>：结构校验（null/超长）在版本号分配<b>之前</b>完成
     * ——校验失败不递增序列（E.6-A1）。空白内容不在 Store 拦截：创建时的空草稿
     * 是合法首版本（编辑路径由 ApplicationService 单独拒绝空白）。
     *
     * <p><b>cause（E.7-D）</b>：业务动作必填（Q-17 四值），与 {@code generator}
     * 独立；{@link ApplicationVersion} 的构造校验会拒绝"generator 直接等于 cause 取值"。
     */
    @Override
    public synchronized ApplicationVersion appendVersion(
            long userId, long applicationId, ApplicationVersionKind kind,
            String content, ApplicationVersionCause cause, String generator) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为 null");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(
                    com.jobpilot.common.api.ApiErrorCode.INVALID_ARGUMENT,
                    "材料内容不得超过 " + MAX_CONTENT_LENGTH + " 字符");
        }
        Map<Long, ApplicationVersion> versions =
                versionsByApplication.computeIfAbsent(applicationId, key -> new LinkedHashMap<>());
        // E.10-C / N-9：上限口径 = 每个 (application, kind) 各 50 个，memory 与 JDBC 一致。
        // 计数、判上限、分配 versionNo/id、写入 全部在同一个 synchronized 临界区内完成
        // （本方法整体 synchronized），因此并发创建不可能越过上限；
        // 失败发生在分配 id/versionNo 之前 —— 不消耗号、不留任何写入。
        long sameKind = versions.values().stream()
                .filter(version -> version.userId() == userId && version.kind() == kind)
                .count();
        if (sameKind >= ApplicationVersionRepository.MAX_VERSIONS_PER_KIND) {
            throw new BusinessException(
                    com.jobpilot.common.api.ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED,
                    com.jobpilot.common.api.ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED
                            .defaultMessage());
        }
        int nextVersionNo = versions.values().stream()
                .filter(version -> version.userId() == userId && version.kind() == kind)
                .mapToInt(ApplicationVersion::versionNo)
                .max()
                .orElse(0) + 1;
        long id = ++versionSequence;
        ApplicationVersion version = new ApplicationVersion(
                id, userId, applicationId, nextVersionNo, kind, content, sha256Hex(content),
                cause, generator, clock.instant());
        versions.put(id, version);
        return version;
    }

    /** 某申请的全部版本（新→旧；跨 kind 混排）。 */
    @Override
    public synchronized List<ApplicationVersion> findVersions(long userId, long applicationId) {
        Map<Long, ApplicationVersion> versions = versionsByApplication.get(applicationId);
        if (versions == null) {
            return List.of();
        }
        List<ApplicationVersion> matched = versions.values().stream()
                .filter(version -> version.userId() == userId)
                .sorted(Comparator.comparingLong(ApplicationVersion::id).reversed())
                .toList();
        return List.copyOf(matched);
    }

    /** 按版本 ID 读版本（校验 applicationId 与 userId 归属）。 */
    @Override
    public synchronized ApplicationVersion findVersion(
            long userId, long applicationId, long versionId) {
        ApplicationVersion version = findVersionInternal(userId, applicationId, versionId);
        if (version == null) {
            throw new BusinessException(
                    com.jobpilot.common.api.ApiErrorCode.APPLICATION_VERSION_NOT_FOUND, null);
        }
        return version;
    }

    /** 某申请某 kind 的当前版本（最大 versionNo；无则 empty）。 */
    @Override
    public synchronized Optional<ApplicationVersion> findCurrent(
            long userId, long applicationId, ApplicationVersionKind kind) {
        return findVersions(userId, applicationId).stream()
                .filter(version -> version.kind() == kind)
                .findFirst();
    }

    /**
     * 保存引用快照（<b>一次性定格</b>；已有引用的版本重放即 409 40909）。
     *
     * <p><b>主键分配（E.7-D1）</b>：调用方只给业务字段（{@link NewRef}，无 id）；
     * 本实现的 id 来自进程内序列 {@code refSequence}，并把生成的完整记录返回。
     * 这样与 JDBC 实现（数据库自增 + generated key）拥有<b>同一语义</b>，
     * 业务层不再需要 {@code nextRefId()} 这种"提前编主键"的泄漏 API。
     *
     * <p>调用方必须已完成全部 D-1/D-2/租户校验（见 {@code ApplicationService}）；
     * 本方法只负责"不可改写"与存储。
     */
    @Override
    public synchronized List<GenerationClaimRef> save(
            long userId, long applicationVersionId, List<NewRef> refs) {
        if (refsByVersion.containsKey(applicationVersionId)) {
            throw new BusinessException(
                    com.jobpilot.common.api.ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED, null);
        }
        Instant now = clock.instant();
        List<GenerationClaimRef> stored = new ArrayList<>();
        for (NewRef ref : refs) {
            stored.add(new GenerationClaimRef(
                    ++refSequence, userId, applicationVersionId, ref.bulletIndex(),
                    ref.claimId(), ref.evidenceId(), ref.role(), now));
        }
        refsByVersion.put(applicationVersionId, List.copyOf(stored));
        return List.copyOf(stored);
    }

    /**
     * 某版本的引用快照（原样返回，不动态解析最新 Claim 内容）。
     *
     * <p><b>租户校验</b>：只有该版本确实属于 {@code userId} 时才返回内容；
     * 否则返回空列表（与"尚未追溯内容"同形）——不通过异常暴露他人版本是否存在。
     */
    @Override
    public synchronized List<GenerationClaimRef> findRefs(long userId, long applicationVersionId) {
        if (!isVersionOwnedBy(userId, applicationVersionId)) {
            return List.of();
        }
        List<GenerationClaimRef> refs = refsByVersion.get(applicationVersionId);
        return refs == null ? List.of() : refs;
    }

    /**
     * 精确移除指定版本及其引用快照（E.6-B1-a：生成失败补偿的<b>内部能力</b>，
     * 不开放公开业务语义；只作用于给定的 applicationVersionId——
     * 其他历史版本与引用快照不受影响；不存在/不属于该用户时静默返回）。
     */
    @Override
    public synchronized void removeVersion(long userId, long applicationId, long versionId) {
        Map<Long, ApplicationVersion> versions = versionsByApplication.get(applicationId);
        if (versions == null) {
            return;
        }
        ApplicationVersion version = versions.get(versionId);
        if (version == null || version.userId() != userId) {
            return;
        }
        versions.remove(versionId);
        refsByVersion.remove(versionId);
    }

    /** 测试支持：清空。 */
    public synchronized void clear() {
        versionsByApplication.clear();
        refsByVersion.clear();
        versionSequence = 0;
        refSequence = 0;
    }

    private boolean isVersionOwnedBy(long userId, long applicationVersionId) {
        for (Map<Long, ApplicationVersion> versions : versionsByApplication.values()) {
            ApplicationVersion version = versions.get(applicationVersionId);
            if (version != null) {
                return version.userId() == userId;
            }
        }
        return false;
    }

    private ApplicationVersion findVersionInternal(long userId, long applicationId, long versionId) {
        Map<Long, ApplicationVersion> versions = versionsByApplication.get(applicationId);
        if (versions == null) {
            return null;
        }
        ApplicationVersion version = versions.get(versionId);
        return version == null || version.userId() != userId ? null : version;
    }

    /** content 的 SHA-256（委托 {@link com.jobpilot.application.domain.ContentHash}，保证双实现一致）。 */
    public static String sha256Hex(String content) {
        return com.jobpilot.application.domain.ContentHash.sha256Hex(content);
    }

}

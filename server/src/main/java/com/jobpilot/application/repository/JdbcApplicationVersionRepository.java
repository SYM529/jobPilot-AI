package com.jobpilot.application.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.ContentHash;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@code application_versions}（V16）的 JDBC 适配器（E.7-D 实现，<b>尚未装配</b>）。
 *
 * <h2>为什么未装配</h2>
 * <p>V16 迁移尚未在任何环境执行，也没有可连的 MySQL——直接切换会让应用启动即失败。
 * 因此本类<b>不带任何 Spring 注解</b>（避免与内存实现形成同类型双 Bean 造成注入歧义），
 * 待"迁移已执行 + 联调验证通过"后再由配置类按属性显式启用。
 * 在此之前，运行期仍是内存 Store：<b>重启丢历史，审批仍是 persistence=in_memory</b>。
 *
 * <h2>与 DDL 的对应（V16）</h2>
 * <pre>
 *   id BIGINT AI PK / user_id / application_id / version_no INT
 *   kind ENUM(4) / content_json JSON / content_hash CHAR(64) ascii_bin
 *   cause ENUM(4) / generator VARCHAR(64) NULL / created_at DATETIME
 * </pre>
 * {@code content_json} 第一期承载 {@code {"text": "..."}}（与 resume_versions 约定一致），
 * 用 JsonMapper 序列化以保证转义正确（不手工拼字符串）。
 *
 * <h2>并发与事务（E.10-C / N-7、N-9 起）</h2>
 * <ul>
 *   <li><b>互斥由父行锁提供</b>：所有会改变版本水位的调用方都在同一事务内先取
 *       {@code applications} 父行排他锁（{@code ApplicationRepository#lockByIdAndUserId}），
 *       因此"读组内 version_no → 判 50 上限 → 分配下一个版本号 → INSERT"整体串行，
 *       <b>不依赖 JVM 锁，也不依赖版本表的间隙锁范围是否恰好覆盖插入位置</b>；</li>
 *   <li><b>本类仍做纵深防御</b>：{@code VERSION_NOS_FOR_UPDATE_SQL} 是当前读（{@code FOR UPDATE}），
 *       即使调用方的快照早于父行锁建立，也不会读到旧水位；
 *       {@code UQ(application_id, kind, version_no)} 仍是最终兜底，
 *       并发撞键时捕获 {@link DuplicateKeyException} 重试（最多
 *       {@value #MAX_ALLOCATE_ATTEMPTS} 次，重算时同样走当前读）；</li>
 *   <li><b>上限</b>：每个 {@code (application, kind)} 最多
 *       {@value ApplicationVersionRepository#MAX_VERSIONS_PER_KIND} 个，超出抛 42211；</li>
 *   <li>每条 SQL 都带 {@code user_id}（除业务唯一键查询由调用方保证 applicationId 属于该用户）。</li>
 * </ul>
 *
 * <p><b>未验证项（BLOCKED）</b>：真实 SQL 执行、ENUM/JSON 往返、并发撞键重试、
 * 父行锁与当前读的真实阻塞行为、外键 RESTRICT 行为——均需 MySQL 环境，本阶段禁止连接。
 */
public class JdbcApplicationVersionRepository implements ApplicationVersionRepository {

    /** 版本号分配的最大重试次数（并发撞 UQ 时重算）。 */
    static final int MAX_ALLOCATE_ATTEMPTS = 5;

    public static final String SELECT_COLUMNS =
            "id, user_id, application_id, version_no, kind, content_json, content_hash, "
                    + "cause, generator, created_at";

    public static final String INSERT_SQL =
            "INSERT INTO application_versions (user_id, application_id, version_no, kind, "
                    + "content_json, content_hash, cause, generator, created_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /**
     * 该 {@code (application, kind)} 全部 version_no 的<b>当前读</b>（E.10-C / N-7、N-9）。
     *
     * <p><b>为什么不用 {@code SELECT MAX(version_no)+1}</b>：
     * <ol>
     *   <li>MySQL 不允许在聚合查询上直接加锁定子句（{@code MAX(...) ... FOR UPDATE} 不可用），
     *       而普通聚合读在 REPEATABLE READ 下走事务快照——生成/编辑事务往往在取锁之前
     *       就已发生过一致性读（如加载申请、职位、事实），快照一旦建立，
     *       {@code MAX} 会一直返回旧值，导致重复 version_no 与"重试 5 次仍撞键"；</li>
     *   <li>上限（N-9）需要<b>数量</b>，{@code MAX} 在有历史删除（生成失败补偿）时与数量不等。</li>
     * </ol>
     * 该语句一次返回该组全部 version_no（≤50 行、单列 int），在 Java 侧同时得到
     * "数量"与"下一个版本号"，且是当前读、不受快照影响。
     *
     * <p>锁定范围：在 {@code uk_appver_app_kind_no (application_id, kind, version_no)} 的
     * {@code (application_id, kind)} 前缀区间上加记录锁与间隙锁，覆盖该组全部行；
     * 但<b>上限与互斥的正确性不依赖</b>这里的间隙锁——那是调用方
     * {@code applications} 父行锁的职责（所有写者共用同一父行，与索引选择无关）。
     */
    public static final String VERSION_NOS_FOR_UPDATE_SQL =
            "SELECT version_no FROM application_versions "
                    + "WHERE user_id = ? AND application_id = ? AND kind = ? FOR UPDATE";

    public static final String FIND_VERSIONS_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM application_versions "
                    + "WHERE user_id = ? AND application_id = ? ORDER BY id DESC";

    public static final String FIND_VERSION_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM application_versions "
                    + "WHERE user_id = ? AND application_id = ? AND id = ?";

    public static final String FIND_CURRENT_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM application_versions "
                    + "WHERE user_id = ? AND application_id = ? AND kind = ? "
                    + "ORDER BY version_no DESC LIMIT 1";

    /**
     * 当前版本的<b>锁定读</b>（E.10-C / N-1、N-2）。
     *
     * <p>在 {@code uk_appver_app_kind_no (application_id, kind, version_no)} 上取
     * 记录锁 + 间隙锁：并发 {@code INSERT} 更高 version_no 会阻塞到本事务结束，
     * 使"审批/消费时的版本水位判定"在同一事务内保持成立。
     */
    public static final String FIND_CURRENT_FOR_UPDATE_SQL = FIND_CURRENT_SQL + " FOR UPDATE";

    public static final String DELETE_REFS_SQL =
            "DELETE FROM generation_claim_refs WHERE user_id = ? AND application_version_id = ?";

    public static final String DELETE_VERSION_SQL =
            "DELETE FROM application_versions WHERE user_id = ? AND application_id = ? AND id = ?";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;

    private final Clock clock;

    public JdbcApplicationVersionRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public ApplicationVersion appendVersion(
            long userId, long applicationId, ApplicationVersionKind kind,
            String content, ApplicationVersionCause cause, String generator) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为 null");
        }
        Objects.requireNonNull(kind, "kind 不能为 null");
        Objects.requireNonNull(cause, "cause 不能为 null");
        String contentJson = writeContentJson(content);
        String contentHash = ContentHash.sha256Hex(content);
        Instant now = clock.instant();

        for (int attempt = 1; attempt <= MAX_ALLOCATE_ATTEMPTS; attempt++) {
            // 当前读：一次拿到该 (application, kind) 的全部 version_no
            // —— 同时用于「上限判定（N-9）」与「下一个版本号分配」，两者基于同一份最新数据。
            // 锁语义：调用方已持有 applications 父行锁（N-7），此处 FOR UPDATE 是纵深防御，
            // 也让"快照比父行锁更早建立"的场景（如生成本事务先读了申请/事实）不再读到旧水位。
            List<Integer> existing = jdbc.query(VERSION_NOS_FOR_UPDATE_SQL,
                    (rs, rowNum) -> rs.getInt(1), userId, applicationId, kind.dbValue());
            if (existing.size() >= MAX_VERSIONS_PER_KIND) {
                // N-9：memory 与 JDBC 同一口径；拒绝发生在分配版本号/写库之前
                throw new BusinessException(ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED,
                        ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED.defaultMessage());
            }
            int versionNo = existing.stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
            try {
                KeyHolder keys = new GeneratedKeyHolder();
                jdbc.update(connection -> {
                    PreparedStatement ps = connection.prepareStatement(INSERT_SQL, new String[] {"id"});
                    ps.setLong(1, userId);
                    ps.setLong(2, applicationId);
                    ps.setInt(3, versionNo);
                    ps.setString(4, kind.dbValue());
                    ps.setString(5, contentJson);
                    ps.setString(6, contentHash);
                    ps.setString(7, cause.dbValue());
                    ps.setString(8, generator);
                    ps.setTimestamp(9, Timestamp.from(now));
                    return ps;
                }, keys);
                long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
                return new ApplicationVersion(id, userId, applicationId, versionNo, kind,
                        content, contentHash, cause, generator, now);
            } catch (DuplicateKeyException ex) {
                // 并发分配撞 UQ(application_id, kind, version_no)：重算后重试
                if (attempt == MAX_ALLOCATE_ATTEMPTS) {
                    throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "并发写入冲突，请稍后重试");
                }
            }
        }
        throw new IllegalStateException("版本号分配重试耗尽");
    }

    @Override
    public List<ApplicationVersion> findVersions(long userId, long applicationId) {
        return List.copyOf(jdbc.query(
                FIND_VERSIONS_SQL, mapper(), userId, applicationId));
    }

    @Override
    public ApplicationVersion findVersion(long userId, long applicationId, long versionId) {
        List<ApplicationVersion> rows = jdbc.query(
                FIND_VERSION_SQL, mapper(), userId, applicationId, versionId);
        if (rows.isEmpty()) {
            throw new BusinessException(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND, null);
        }
        return rows.get(0);
    }

    @Override
    public Optional<ApplicationVersion> findCurrent(
            long userId, long applicationId, ApplicationVersionKind kind) {
        List<ApplicationVersion> rows = jdbc.query(
                FIND_CURRENT_SQL, mapper(), userId, applicationId, kind.dbValue());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * 当前版本的<b>当前读</b>（{@code FOR UPDATE}；E.10-C / N-1、N-2）。
     *
     * <p>必须在持有 {@code applications} 父行锁之后调用，保持
     * applications → application_versions 的固定加锁顺序。
     */
    @Override
    public Optional<ApplicationVersion> findCurrentForUpdate(
            long userId, long applicationId, ApplicationVersionKind kind) {
        List<ApplicationVersion> rows = jdbc.query(
                FIND_CURRENT_FOR_UPDATE_SQL, mapper(), userId, applicationId, kind.dbValue());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * 精确移除本次刚创建的版本（生成失败补偿）。
     *
     * <p>先删引用再删版本：{@code generation_claim_refs → application_versions} 是
     * RESTRICT 外键（G-01 未裁决，默认行为），顺序颠倒会被数据库拒绝。
     * 两条语句同一事务，避免留下"无版本的引用"。
     *
     * <p><b>与上限/锁协议的关系（E.10-C / N-7、N-9）</b>：
     * <ul>
     *   <li>删除会<b>降低</b>该组版本数量，因此同样属于"改变版本水位"的操作；
     *       唯一调用方 {@code MaterialGenerationService} 处在已持有父行锁的同一事务内，
     *       锁覆盖到本次删除，不存在"边删边判上限"的竞态；</li>
     *   <li>删除按<b>精确 versionId</b>（且带 {@code user_id} + {@code application_id}）执行，
     *       不是"删最新一条"，因此不可能误删并发请求创建的其它版本；</li>
     *   <li>本方法自身用 {@code REQUIRED} 事务，加入调用方事务；若被独立调用（无外层事务），
     *       则自成一个事务——此时<b>不满足</b> N-7 的锁协议，属使用方缺陷。</li>
     * </ul>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeVersion(long userId, long applicationId, long versionId) {
        jdbc.update(DELETE_REFS_SQL, userId, versionId);
        jdbc.update(DELETE_VERSION_SQL, userId, applicationId, versionId);
    }

    /** {@code content_json} 写入：{"text": 正文}（JsonMapper 负责转义）。 */
    static String writeContentJson(String content) {
        return JSON.writeValueAsString(Map.of("text", content));
    }

    /** {@code content_json} 读取：缺 text 键即抛异常（不给默认值，避免静默空正文）。 */
    @SuppressWarnings("unchecked")
    static String readContentJson(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("content_json 为空");
        }
        Object parsed = JSON.readValue(raw, Map.class);
        if (!(parsed instanceof Map<?, ?> map) || !(map.get("text") instanceof String text)) {
            throw new IllegalStateException("content_json 缺少 text 字段");
        }
        return text;
    }

    private RowMapper<ApplicationVersion> mapper() {
        return (ResultSet rs, int rowNum) -> new ApplicationVersion(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("application_id"),
                rs.getInt("version_no"),
                ApplicationVersionKind.fromDbValue(rs.getString("kind")),
                readContentJson(rs.getString("content_json")),
                rs.getString("content_hash"),
                ApplicationVersionCause.fromDbValue(rs.getString("cause")),
                rs.getString("generator"),
                toInstant(rs.getTimestamp("created_at")));
    }

    static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}

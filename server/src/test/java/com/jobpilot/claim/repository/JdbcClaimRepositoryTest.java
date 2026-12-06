package com.jobpilot.claim.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.testsupport.TestDatabases;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@code claims} / {@code claim_evidence} 的真实 JDBC 集成测试（E.4-D）。
 *
 * <p><b>状态 BLOCKED</b>：本机无 MySQL，且本阶段未授权连接数据库。
 * 用例用 {@link org.junit.jupiter.api.Assumptions} 探测连接，不可达即 Skipped——
 * 如实标记，不冒充通过。数据库可用（且 V12–V14 已执行）时可直接运行。
 *
 * <p>覆盖的是"只有真实数据库才能验证"的部分：
 * 唯一键冲突、CAS 影响行数、复合外键拒绝跨用户/跨 family、JSON locator 往返、
 * 替代链只能前进一次。
 */
class JdbcClaimRepositoryTest {

    /**
     * 独立测试库连接串（E.7-F-C 起统一由 {@link TestDatabases} 提供）。
     *
     * <p>库名为编译期常量 {@code jobpilot_test}，不读取 {@code JOBPILOT_TEST_DB_URL}，
     * 也不从 {@code DB_NAME} 取值——这两条路都可能把用例指向主库 {@code jobpilot}。
     */
    private static final String URL = TestDatabases.url();

    private static final long USER = 7L;

    private static final long OTHER_USER = 8L;

    private static final long RESUME_VERSION = 11L;

    private JdbcTemplate jdbc;

    private JdbcClaimRepository claims;

    private JdbcClaimEvidenceRepository evidence;

    /**
     * 夹具装载（E.7-F-D）：本类用固定 id（user 7/8、resume_version 11）断言，
     * 全新迁移出来的 jobpilot_test 里没有这些父行。夹具脚本幂等，只动 jobpilot_test。
     */
    @BeforeAll
    static void seedFixtures() throws Exception {
        if (!probe()) {
            return; // 数据库不可达：交给 @BeforeEach 的 assumeTrue 记为 Skipped
        }
        try (Connection con = TestDatabases.openConnection()) {
            ScriptUtils.executeSqlScript(
                    con, new ClassPathResource("db/fixtures/jobpilot_test_seed.sql"));
        }
    }

    @BeforeEach
    void setUp() {
        assumeTrue(probe(),
                "BLOCKED：MySQL 不可达——本用例需要真实数据库（不得以 Mock 冒充集成测试）");
        jdbc = new JdbcTemplate(dataSource());
        // 【E.7-F-D】测试隔离：本类多处使用固定文本（"熟悉 Java" 等），
        // uk_claims_user_type_hash 会让第二次运行/用例间互相踩唯一键。
        // 先解除 evidence 的自引用（superseded_by），再清 fixture 用户 7/8 的数据。
        jdbc.update("UPDATE claim_evidence SET superseded_by_evidence_id = NULL "
                + "WHERE user_id IN (7, 8)");
        jdbc.update("DELETE FROM claim_evidence WHERE user_id IN (7, 8)");
        jdbc.update("DELETE FROM claims WHERE user_id IN (7, 8)");
        claims = new JdbcClaimRepository(jdbc);
        evidence = new JdbcClaimEvidenceRepository(jdbc, JsonMapper.builder().build());
    }

    @Test
    @DisplayName("插入回读：三列身份、状态、confidence、时间由数据库生成")
    void insertAndRead() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 Java", ClaimIds.sha256Hex("熟悉 Java"),
                ClaimSourceType.USER_PROVIDED, ClaimVerificationStatus.NEEDS_REVIEW, null, null));

        Claim read = claims.findByClaimIdAndUserId(row.claimId(), USER).orElseThrow();
        assertThat(read.claimFamilyId()).isEqualTo(family);
        assertThat(read.versionNo()).isEqualTo(1);
        assertThat(read.confidence()).isNull();
        assertThat(read.createdAt()).isNotNull();
        assertThat(claims.findByClaimIdAndUserId(row.claimId(), OTHER_USER)).isEmpty();
    }

    @Test
    @DisplayName("UQ(user_id, claim_type, claim_text_hash)：同用户同类型同文本重复插入失败")
    void duplicateTextIsRejectedByDatabase() {
        String family = "cf_it_" + System.nanoTime();
        String text = "熟悉 Kotlin";
        ClaimRepository.NewClaim row = new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null);
        claims.insert(row);

        String otherFamily = "cf_it_" + System.nanoTime();
        ClaimRepository.NewClaim duplicate = new ClaimRepository.NewClaim(
                USER, otherFamily, ClaimIds.claimId(otherFamily, 1), 1, ClaimType.SKILL,
                text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null);

        assertThrows(DuplicateKeyException.class, () -> claims.insert(duplicate));
    }

    @Test
    @DisplayName("CAS 状态更新：第一次 1 行，第二次 0 行（并发确认只能成功一次）")
    void compareAndSetIsSingleWinner() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 Rust", ClaimIds.sha256Hex("熟悉 Rust"),
                ClaimSourceType.USER_PROVIDED, ClaimVerificationStatus.NEEDS_REVIEW, null, null));

        assertThat(claims.compareAndSetStatus(USER, row.claimId(),
                ClaimVerificationStatus.NEEDS_REVIEW, ClaimVerificationStatus.VERIFIED)).isEqualTo(1);
        assertThat(claims.compareAndSetStatus(USER, row.claimId(),
                ClaimVerificationStatus.NEEDS_REVIEW, ClaimVerificationStatus.VERIFIED)).isZero();
    }

    @Test
    @DisplayName("复合外键：证据的 family 与 Claim 版本不一致时数据库拒绝")
    void evidenceFamilyMismatchIsRejected() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 Scala", ClaimIds.sha256Hex("熟悉 Scala"),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));

        ClaimEvidenceRepository.NewEvidence mismatched = new ClaimEvidenceRepository.NewEvidence(
                USER, row.claimId(), "cf_other_" + System.nanoTime(), RESUME_VERSION,
                ClaimIds.newEvidenceId(), EvidenceType.RESUME_EXCERPT, "熟悉 Scala",
                new ClaimLocator(1, 1, 0, 5), null, null, null, null, null, null, null);

        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> evidence.insert(mismatched));
    }

    @Test
    @DisplayName("locator JSON 往返：解析后四要素不变")
    void locatorRoundTrips() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 TypeScript", ClaimIds.sha256Hex("熟悉 TypeScript"),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));

        // 【E.7-F-D】char_end - char_start 必须等于证据文本长度（仓储层用
        // ClaimLocator.matchesLengthOf 校验）；"熟悉 TypeScript" = 13 字符，
        // 原用例写成 111-100=11 → 自相矛盾的数据，必然抛 IllegalArgumentException。
        ClaimEvidence inserted = evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                USER, row.claimId(), family, RESUME_VERSION, ClaimIds.newEvidenceId(),
                EvidenceType.RESUME_EXCERPT, "熟悉 TypeScript",
                new ClaimLocator(2, 5, 100, 113), null, null, null, null, null, null, null));

        ClaimEvidence read = evidence.findByIdAndUserId(inserted.id(), USER).orElseThrow();
        assertThat(read.locator()).isEqualTo(new ClaimLocator(2, 5, 100, 113));
        assertThat(read.isCurrent()).isTrue();
    }

    @Test
    @DisplayName("locator JSON 往返：paragraph=null 真实落库后仍为 null（不折算成 0/1，E.9-R2）")
    void locatorNullParagraphRoundTripsThroughMySql() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 TypeScript", ClaimIds.sha256Hex("熟悉 TypeScript"),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));

        ClaimEvidence inserted = evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                USER, row.claimId(), family, RESUME_VERSION, ClaimIds.newEvidenceId(),
                EvidenceType.RESUME_EXCERPT, "熟悉 TypeScript",
                new ClaimLocator(null, null, 100, 113), null, null, null, null, null, null, null));

        // 原始 JSON 中键必须存在且值为 null —— 这是"缺键"与"显式 null"的分界线
        String rawLocator = jdbc.queryForObject(
                "SELECT locator FROM claim_evidence WHERE user_id = ? AND evidence_id = ?",
                String.class, USER, inserted.evidenceId());
        assertThat(rawLocator)
                .contains("\"paragraph\"")
                .contains("\"paragraph\": null");
        assertThat(rawLocator).doesNotContain("\"paragraph\": 0");

        ClaimEvidence read = evidence.findByIdAndUserId(inserted.id(), USER).orElseThrow();
        assertThat(read.locator().paragraph()).isNull();
        assertThat(read.locator().page()).isNull();
        assertThat(read.locator().charStart()).isEqualTo(100);
        assertThat(read.locator().charEnd()).isEqualTo(113);
    }

    @Test
    @DisplayName("替代链：只能标记一次，第二次 0 行（不允许原地复活/重复替代）")
    void markSupersededIsOnceOnly() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 Vue", ClaimIds.sha256Hex("熟悉 Vue"),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));
        ClaimEvidence first = evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                USER, row.claimId(), family, RESUME_VERSION, ClaimIds.newEvidenceId(),
                EvidenceType.RESUME_EXCERPT, "熟悉 Vue", new ClaimLocator(1, 1, 0, 6),
                null, null, null, null, null, null, null));
        ClaimEvidence second = evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                USER, row.claimId(), family, RESUME_VERSION, ClaimIds.newEvidenceId(),
                EvidenceType.RESUME_EXCERPT, "熟悉 Vue 3", new ClaimLocator(1, 1, 0, 8),
                null, null, null, null, null, null, null));

        assertThat(evidence.markSuperseded(USER, first.evidenceId(), second.evidenceId()))
                .isEqualTo(1);
        assertThat(evidence.markSuperseded(USER, first.evidenceId(), second.evidenceId()))
                .isZero();
        List<ClaimEvidence> current = evidence.findCurrentByResumeVersion(USER, RESUME_VERSION);
        assertThat(current).extracting(ClaimEvidence::evidenceId)
                .contains(second.evidenceId())
                .doesNotContain(first.evidenceId());
    }

    @Test
    @DisplayName("user_statement 证据：没有确认记录时数据库 CHECK 拒绝")
    void statementWithoutConfirmationIsRejected() {
        String family = "cf_it_" + System.nanoTime();
        Claim row = claims.insert(new ClaimRepository.NewClaim(
                USER, family, ClaimIds.claimId(family, 1), 1, ClaimType.SKILL,
                "熟悉 Go", ClaimIds.sha256Hex("熟悉 Go"),
                ClaimSourceType.USER_PROVIDED, ClaimVerificationStatus.NEEDS_REVIEW, null, null));

        // 领域层已禁止，这里绕过领域构造直接写 SQL，验证数据库 CHECK 也挡住了。
        // 【E.7-F-D】MySQL CHECK 违反返回 error 3819 / SQLState HY000，Connector/J 抛的是
        // 通用 SQLException，Spring 因此归入 UncategorizedSQLException 而非
        // DataIntegrityViolationException；断言底层 SQL 错误码才是稳定契约。
        org.springframework.dao.DataAccessException ex =
                assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                        "INSERT INTO claim_evidence (user_id, claim_id, claim_family_id, evidence_id, "
                                + "evidence_type, evidence_text, statement_source) "
                                + "VALUES (?, ?, ?, ?, 'user_statement', ?, 'review_queue')",
                        USER, row.claimId(), family, ClaimIds.newEvidenceId(), "熟悉 Go"));

        java.sql.SQLException sql = findSqlException(ex);
        org.junit.jupiter.api.Assertions.assertNotNull(sql, "异常链中必须能找到底层 SQLException");
        assertThat(sql.getErrorCode()).as("MySQL CHECK 违反错误码").isEqualTo(3819);
        assertThat(sql.getSQLState()).isEqualTo("HY000");
        assertThat(sql.getMessage()).contains("chk_evidence_statement_needs_confirmation");
    }

    /** 在异常 cause 链中定位底层 {@link java.sql.SQLException}（E.7-F-D）。 */
    private static java.sql.SQLException findSqlException(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql) {
                return sql;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------

    /**
     * 数据源：连接串来自 {@link TestDatabases#url()}（库名固定、端口必须显式为 3308），
     * 并包装为"取连接即校验实例指纹"的形式（E.19-B0）。
     */
    private static DataSource dataSource() {
        try {
            return TestDatabases.verified(new SimpleDriverDataSource(
                    new com.mysql.cj.jdbc.Driver(), URL,
                    TestDatabases.user(),
                    TestDatabases.password()));
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("MySQL 驱动初始化失败", ex);
        }
    }

    private static boolean probe() {
        return TestDatabases.reachable();
    }
}
